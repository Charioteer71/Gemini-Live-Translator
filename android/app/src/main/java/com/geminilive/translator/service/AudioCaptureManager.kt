package com.geminilive.translator.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.geminilive.translator.engine.AudioResampler
import com.geminilive.translator.model.AudioSourceMode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/**
 * Captures strictly single-app internal playback audio (Android 10-17 / HyperOS 4 / ColorOS /
 * OriginOS via MediaProjection AudioPlaybackCapture with `.addMatchingUid(targetAppUid)`) or
 * device microphone audio, resampling into exact 16kHz / 16-bit LE mono 100ms (3200-byte) PCM
 * chunks via [AudioResampler].
 *
 * Android 14-17 compliance guarantees:
 * 1. Caller ([TranslatorForegroundService]) MUST invoke startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
 *    before calling [startScreenAudio].
 * 2. Registers [MediaProjection.Callback] BEFORE creating AudioPlaybackCapture or starting recording.
 * 3. Strictly audio-only, single-app UID-isolated capture: never creates a VirtualDisplay/video
 *    encoder and never performs unfiltered global audio mixing.
 */
class AudioCaptureManager(
    context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onPcmChunk(pcm16LeBytes: ByteArray, rms: Float, isSpeech: Boolean)
        fun onAudioLevel(level: Float)
        fun onZeroAudioWarningChanged(isZeroAudio: Boolean)
        fun onProjectionStopped()
        fun onCaptureError(message: String)
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateLock = Any()
    private val projectionGen = AtomicInteger(0)
    private val loopGen = AtomicInteger(0)
    private val pausedFlag = AtomicBoolean(false)

    @Volatile
    private var activeMode: AudioSourceMode? = null

    @Volatile
    private var activeTargetUid: Int = -1

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var mediaProjection: MediaProjection? = null

    @Volatile
    private var projectionCallback: MediaProjection.Callback? = null

    @Volatile
    private var activeAudioRecord: AudioRecord? = null

    @Volatile
    private var captureThread: Thread? = null

    @Volatile
    private var lastReportedZeroAudio: Boolean = false

    val isCapturing: Boolean
        get() = running

    val currentMode: AudioSourceMode?
        get() = activeMode

    val currentTargetUid: Int
        get() = activeTargetUid

    val isPaused: Boolean
        get() = pausedFlag.get()

    fun setPaused(paused: Boolean) {
        val prev = pausedFlag.getAndSet(paused)
        if (prev != paused) {
            if (paused) {
                listener.onAudioLevel(0f)
                updateZeroAudioState(false)
            }
        }
    }

    /**
     * Starts strictly single-app audio-only internal playback capture using a freshly consented
     * MediaProjection result and a valid target app UID (`targetAppUid > 0`).
     * Must only be invoked AFTER startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION).
     */
    fun startScreenAudio(
        resultCode: Int,
        projectionData: Intent,
        targetAppUid: Int
    ): Boolean {
        stop()

        if (targetAppUid <= 0) {
            listener.onCaptureError("未选择有效的目标翻译应用，请先选择一个应用")
            return false
        }

        if (!hasRecordAudioPermission()) {
            listener.onCaptureError("缺少录音权限（Android 内部音频采集需要 RECORD_AUDIO 权限）")
            return false
        }

        val pGen = projectionGen.incrementAndGet()
        val lGen = loopGen.incrementAndGet()
        val projectionManager = appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as? MediaProjectionManager
        if (projectionManager == null) {
            listener.onCaptureError("系统不支持 MediaProjection 媒体投射服务")
            return false
        }

        val projection = try {
            projectionManager.getMediaProjection(resultCode, projectionData)
        } catch (t: Throwable) {
            listener.onCaptureError("获取屏幕音频投射授权失败：${t.message ?: t.javaClass.simpleName}")
            return false
        }

        if (projection == null) {
            listener.onCaptureError("屏幕音频投射授权无效或已取消")
            return false
        }

        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                if (projectionGen.get() != pGen) return
                stopInternal(notifyProjectionStopped = true)
            }
        }

        // CRITICAL Android 14-17 compliance: register MediaProjection.Callback BEFORE starting capture.
        try {
            projection.registerCallback(callback, mainHandler)
        } catch (t: Throwable) {
            runCatching { projection.stop() }
            listener.onCaptureError("注册 MediaProjection 回调失败：${t.message ?: t.javaClass.simpleName}")
            return false
        }

        val opened = openPlaybackAudioRecord(projection, targetAppUid)
        if (opened == null) {
            runCatching { projection.unregisterCallback(callback) }
            runCatching { projection.stop() }
            listener.onCaptureError("无法初始化单应用音频采集器（可能受 DRM/策略限制），可尝试切换麦克风")
            return false
        }

        synchronized(stateLock) {
            if (projectionGen.get() != pGen || loopGen.get() != lGen) {
                runCatching { opened.audioRecord.release() }
                runCatching { projection.unregisterCallback(callback) }
                runCatching { projection.stop() }
                return false
            }
            mediaProjection = projection
            projectionCallback = callback
            activeAudioRecord = opened.audioRecord
            activeMode = AudioSourceMode.SCREEN_AUDIO
            activeTargetUid = targetAppUid
            pausedFlag.set(false)
            running = true
            lastReportedZeroAudio = false
        }

        return launchCaptureLoop(
            lGen = lGen,
            mode = AudioSourceMode.SCREEN_AUDIO,
            audioRecord = opened.audioRecord,
            sampleRate = opened.sampleRate,
            channelCount = opened.channelCount
        )
    }

    /**
     * Attempts to seamlessly rebuild the single-app UID-isolated [AudioRecord] on the currently
     * live [MediaProjection] when the user switches target apps mid-session.
     *
     * @return `true` if live UID retargeting succeeded (or not currently capturing screen audio);
     * `false` if the OS rejected reusing the live projection and UI must re-request screen capture.
     */
    fun retargetAudioUid(newUid: Int): Boolean {
        if (!running || activeMode != AudioSourceMode.SCREEN_AUDIO) {
            return true
        }
        if (newUid <= 0) {
            return false
        }
        if (activeTargetUid == newUid) {
            return true
        }

        val currentProjection: MediaProjection
        val oldRecord: AudioRecord?
        val oldThread: Thread?
        val pGenSnapshot: Int
        val nextLoopGen: Int

        synchronized(stateLock) {
            val proj = mediaProjection ?: return false
            if (!running || activeMode != AudioSourceMode.SCREEN_AUDIO) return true
            currentProjection = proj
            pGenSnapshot = projectionGen.get()
            nextLoopGen = loopGen.incrementAndGet()
            oldRecord = activeAudioRecord
            oldThread = captureThread
            activeAudioRecord = null
            captureThread = null
        }

        // Stop old AudioRecord cleanly first so AudioPolicy frees the playback capture slot.
        if (oldRecord != null) {
            runCatching {
                if (oldRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    oldRecord.stop()
                }
            }
            if (oldThread == null) {
                runCatching { oldRecord.release() }
            }
        }
        oldThread?.interrupt()
        if (oldThread != null && oldThread !== Thread.currentThread()) {
            runCatching { oldThread.join(250L) }
        }

        if (projectionGen.get() != pGenSnapshot || !running) {
            return false
        }

        val reopened = openPlaybackAudioRecord(currentProjection, newUid)
        if (reopened == null) {
            // Live MediaProjection cannot attach a new UID mix; cleanly tear down so UI re-prompts.
            stop()
            return false
        }

        synchronized(stateLock) {
            if (projectionGen.get() != pGenSnapshot || loopGen.get() != nextLoopGen || !running) {
                runCatching { reopened.audioRecord.release() }
                return false
            }
            activeAudioRecord = reopened.audioRecord
            activeTargetUid = newUid
            lastReportedZeroAudio = false
        }
        updateZeroAudioState(false)

        val launched = launchCaptureLoop(
            lGen = nextLoopGen,
            mode = AudioSourceMode.SCREEN_AUDIO,
            audioRecord = reopened.audioRecord,
            sampleRate = reopened.sampleRate,
            channelCount = reopened.channelCount
        )
        if (!launched) {
            stop()
            return false
        }
        return true
    }

    /**
     * Starts microphone audio capture (VOICE_RECOGNITION with automatic fallback to MIC).
     */
    fun startMicrophone(): Boolean {
        stop()

        if (!hasRecordAudioPermission()) {
            listener.onCaptureError("缺少麦克风权限，请先授予录音权限")
            return false
        }

        projectionGen.incrementAndGet()
        val lGen = loopGen.incrementAndGet()
        val opened = openMicrophoneAudioRecord()
        if (opened == null) {
            listener.onCaptureError("无法打开麦克风音频设备，可能正被其他应用占用")
            return false
        }

        synchronized(stateLock) {
            if (loopGen.get() != lGen) {
                runCatching { opened.audioRecord.release() }
                return false
            }
            mediaProjection = null
            projectionCallback = null
            activeAudioRecord = opened.audioRecord
            activeMode = AudioSourceMode.MICROPHONE
            activeTargetUid = -1
            pausedFlag.set(false)
            running = true
            lastReportedZeroAudio = false
        }

        return launchCaptureLoop(
            lGen = lGen,
            mode = AudioSourceMode.MICROPHONE,
            audioRecord = opened.audioRecord,
            sampleRate = opened.sampleRate,
            channelCount = opened.channelCount
        )
    }

    fun stop() {
        stopInternal(notifyProjectionStopped = false)
    }

    private fun stopInternal(notifyProjectionStopped: Boolean) {
        val projToStop: MediaProjection?
        val cbToUnregister: MediaProjection.Callback?
        val recordToStop: AudioRecord?
        val threadToInterrupt: Thread?
        val wasRunning: Boolean

        synchronized(stateLock) {
            projectionGen.incrementAndGet()
            loopGen.incrementAndGet()
            wasRunning = running || mediaProjection != null || activeAudioRecord != null
            running = false
            pausedFlag.set(false)
            activeMode = null
            activeTargetUid = -1
            projToStop = mediaProjection
            cbToUnregister = projectionCallback
            recordToStop = activeAudioRecord
            threadToInterrupt = captureThread
            mediaProjection = null
            projectionCallback = null
            activeAudioRecord = null
            captureThread = null
        }

        if (recordToStop != null) {
            runCatching {
                if (recordToStop.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    recordToStop.stop()
                }
            }
            // If no capture thread owns release(), release directly here.
            if (threadToInterrupt == null) {
                runCatching { recordToStop.release() }
            }
        }

        threadToInterrupt?.interrupt()

        if (projToStop != null) {
            if (cbToUnregister != null) {
                runCatching { projToStop.unregisterCallback(cbToUnregister) }
            }
            if (!notifyProjectionStopped) {
                runCatching { projToStop.stop() }
            }
        }

        if (wasRunning) {
            listener.onAudioLevel(0f)
            updateZeroAudioState(false)
            if (notifyProjectionStopped) {
                listener.onProjectionStopped()
            }
        }
    }

    private fun launchCaptureLoop(
        lGen: Int,
        mode: AudioSourceMode,
        audioRecord: AudioRecord,
        sampleRate: Int,
        channelCount: Int
    ): Boolean {
        try {
            audioRecord.startRecording()
            if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("AudioRecord did not enter RECORDSTATE_RECORDING")
            }
        } catch (t: Throwable) {
            runCatching { audioRecord.release() }
            listener.onCaptureError("启动音频录制失败：${t.message ?: t.javaClass.simpleName}")
            return false
        }

        val thread = Thread(
            {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                val resampler = AudioResampler(
                    inputSampleRate = sampleRate,
                    channelCount = channelCount,
                    zeroPcmThresholdMs = AudioResampler.DEFAULT_ZERO_PCM_THRESHOLD_MS
                )
                // ~40ms read frame keeps UI responsive and streaming latency low.
                val readSamples = max(320, (sampleRate / 25) * channelCount)
                val readBuffer = ShortArray(readSamples)
                var lastLevelDispatchMs = 0L
                var wasPaused = false

                try {
                    while (running && loopGen.get() == lGen && !Thread.currentThread().isInterrupted) {
                        val readCount = audioRecord.read(
                            readBuffer,
                            0,
                            readBuffer.size,
                            AudioRecord.READ_BLOCKING
                        )
                        if (readCount <= 0) {
                            if (!running || loopGen.get() != lGen) break
                            if (readCount == AudioRecord.ERROR_INVALID_OPERATION ||
                                readCount == AudioRecord.ERROR_DEAD_OBJECT
                            ) {
                                listener.onCaptureError("音频采集通道意外中断（错误码 $readCount）")
                                break
                            }
                            continue
                        }

                        if (pausedFlag.get()) {
                            if (!wasPaused) {
                                wasPaused = true
                                resampler.reset(sampleRate, channelCount)
                                listener.onAudioLevel(0f)
                                updateZeroAudioState(false)
                            }
                            continue
                        } else if (wasPaused) {
                            wasPaused = false
                            resampler.reset(sampleRate, channelCount)
                        }

                        resampler.processPcm16(readBuffer, readCount) { chunkBytes ->
                            if (running && loopGen.get() == lGen && !pausedFlag.get()) {
                                listener.onPcmChunk(
                                    pcm16LeBytes = chunkBytes,
                                    rms = resampler.lastRms,
                                    isSpeech = resampler.isSpeechActive
                                )
                            }
                        }

                        val nowMs = SystemClock.elapsedRealtime()
                        if (nowMs - lastLevelDispatchMs >= LEVEL_CALLBACK_INTERVAL_MS) {
                            lastLevelDispatchMs = nowMs
                            listener.onAudioLevel(resampler.lastAudioLevel)
                        }

                        if (mode == AudioSourceMode.SCREEN_AUDIO) {
                            updateZeroAudioState(resampler.isZeroPcmDetected)
                        } else if (lastReportedZeroAudio) {
                            updateZeroAudioState(false)
                        }
                    }
                } catch (t: Throwable) {
                    if (running && loopGen.get() == lGen) {
                        listener.onCaptureError("音频采集异常：${t.message ?: t.javaClass.simpleName}")
                    }
                } finally {
                    runCatching {
                        if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            audioRecord.stop()
                        }
                    }
                    runCatching { audioRecord.release() }
                }
            },
            "GeminiAudioCapture-$lGen"
        )

        synchronized(stateLock) {
            if (!running || loopGen.get() != lGen) {
                runCatching { audioRecord.stop() }
                runCatching { audioRecord.release() }
                return false
            }
            captureThread = thread
        }
        thread.isDaemon = true
        thread.start()
        return true
    }

    private data class OpenedRecord(
        val audioRecord: AudioRecord,
        val sampleRate: Int,
        val channelCount: Int
    )

    @SuppressLint("MissingPermission")
    private fun openPlaybackAudioRecord(
        projection: MediaProjection,
        targetAppUid: Int
    ): OpenedRecord? {
        if (targetAppUid <= 0) return null

        // Strict single-app UID isolation: never perform unfiltered global mix.
        val captureConfig = try {
            AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .addMatchingUid(targetAppUid)
                .build()
        } catch (_: Throwable) {
            return null
        }

        val candidates = listOf(
            CaptureFormatCandidate(16000, AudioFormat.CHANNEL_IN_MONO, 1),
            CaptureFormatCandidate(48000, AudioFormat.CHANNEL_IN_MONO, 1),
            CaptureFormatCandidate(48000, AudioFormat.CHANNEL_IN_STEREO, 2),
            CaptureFormatCandidate(44100, AudioFormat.CHANNEL_IN_MONO, 1)
        )

        for (candidate in candidates) {
            val minBuf = AudioRecord.getMinBufferSize(
                candidate.sampleRate,
                candidate.channelMask,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) continue

            val targetBuf = max(minBuf * 2, (candidate.sampleRate / 5) * candidate.channelCount * 2)
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(candidate.sampleRate)
                .setChannelMask(candidate.channelMask)
                .build()

            val record = try {
                AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(captureConfig)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(targetBuf)
                    .build()
            } catch (_: Throwable) {
                null
            }

            if (record != null) {
                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    return OpenedRecord(record, candidate.sampleRate, candidate.channelCount)
                }
                runCatching { record.release() }
            }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private fun openMicrophoneAudioRecord(): OpenedRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        val candidates = listOf(
            CaptureFormatCandidate(16000, AudioFormat.CHANNEL_IN_MONO, 1),
            CaptureFormatCandidate(48000, AudioFormat.CHANNEL_IN_MONO, 1),
            CaptureFormatCandidate(44100, AudioFormat.CHANNEL_IN_MONO, 1)
        )

        for (source in sources) {
            for (candidate in candidates) {
                val minBuf = AudioRecord.getMinBufferSize(
                    candidate.sampleRate,
                    candidate.channelMask,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuf <= 0) continue

                val targetBuf = max(minBuf * 2, (candidate.sampleRate / 5) * candidate.channelCount * 2)
                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(candidate.sampleRate)
                    .setChannelMask(candidate.channelMask)
                    .build()

                val record = try {
                    AudioRecord.Builder()
                        .setAudioSource(source)
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(targetBuf)
                        .build()
                } catch (_: Throwable) {
                    null
                }

                if (record != null) {
                    if (record.state == AudioRecord.STATE_INITIALIZED) {
                        return OpenedRecord(record, candidate.sampleRate, candidate.channelCount)
                    }
                    runCatching { record.release() }
                }
            }
        }
        return null
    }

    private fun updateZeroAudioState(isZero: Boolean) {
        if (lastReportedZeroAudio != isZero) {
            lastReportedZeroAudio = isZero
            listener.onZeroAudioWarningChanged(isZero)
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private data class CaptureFormatCandidate(
        val sampleRate: Int,
        val channelMask: Int,
        val channelCount: Int
    )

    companion object {
        private const val LEVEL_CALLBACK_INTERVAL_MS = 60L
    }
}
