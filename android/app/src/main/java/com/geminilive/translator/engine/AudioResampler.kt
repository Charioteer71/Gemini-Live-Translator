package com.geminilive.translator.engine

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Continuous-phase linear-interpolation streaming audio resampler.
 *
 * Converts device capture audio at any sample rate (e.g., 48000 Hz, 44100 Hz, 16000 Hz)
 * and mono/stereo/multi-channel layout into exact 16kHz / 16-bit signed Little-Endian mono
 * 1600-sample (100ms = 3200 bytes) chunks for Gemini Live Translate `realtimeInput`.
 *
 * Also computes per-block RMS energy and tracks sustained zero-PCM audio to detect
 * DRM or ALLOW_CAPTURE_BY_NONE blocked internal playback capture.
 */
class AudioResampler(
    inputSampleRate: Int = DEFAULT_INPUT_SAMPLE_RATE,
    channelCount: Int = 1,
    private val zeroPcmThresholdMs: Long = DEFAULT_ZERO_PCM_THRESHOLD_MS
) {
    companion object {
        const val TARGET_SAMPLE_RATE: Int = 16000
        const val DEFAULT_INPUT_SAMPLE_RATE: Int = 48000
        const val CHUNK_SAMPLES: Int = 1600 // 100ms @ 16kHz
        const val CHUNK_BYTES: Int = CHUNK_SAMPLES * 2 // 3200 bytes PCM16 LE
        const val DEFAULT_ZERO_PCM_THRESHOLD_MS: Long = 3500L
        const val ZERO_PCM_FLOAT_EPSILON: Float = 1e-5f
        const val ZERO_PCM_SHORT_EPSILON: Int = 1
        const val SPEECH_RMS_THRESHOLD: Float = 0.012f

        /**
         * Computes normalized RMS energy [0f..1f] from signed 16-bit PCM samples.
         */
        fun computeRms(samples: ShortArray, count: Int = samples.size): Float {
            val n = min(count, samples.size)
            if (n <= 0) return 0f
            var sumSq = 0.0
            for (i in 0 until n) {
                val norm = samples[i].toDouble() / 32768.0
                sumSq += norm * norm
            }
            return sqrt(sumSq / n).toFloat().coerceIn(0f, 1f)
        }

        /**
         * Computes normalized RMS energy [0f..1f] from normalized float PCM samples [-1f..1f].
         */
        fun computeRms(samples: FloatArray, count: Int = samples.size): Float {
            val n = min(count, samples.size)
            if (n <= 0) return 0f
            var sumSq = 0.0
            for (i in 0 until n) {
                val v = samples[i]
                val safe = if (v.isFinite()) v.toDouble().coerceIn(-1.0, 1.0) else 0.0
                sumSq += safe * safe
            }
            return sqrt(sumSq / n).toFloat().coerceIn(0f, 1f)
        }

        /**
         * Computes normalized RMS energy [0f..1f] from signed 16-bit Little-Endian PCM bytes.
         */
        fun computeRmsFromPcm16Le(bytes: ByteArray, length: Int = bytes.size): Float {
            val usableBytes = min(length, bytes.size) and 0x7FFFFFFE
            val sampleCount = usableBytes / 2
            if (sampleCount <= 0) return 0f
            var sumSq = 0.0
            var i = 0
            while (i < usableBytes) {
                val lo = bytes[i].toInt() and 0xFF
                val hi = bytes[i + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort()
                val norm = sample.toDouble() / 32768.0
                sumSq += norm * norm
                i += 2
            }
            return sqrt(sumSq / sampleCount).toFloat().coerceIn(0f, 1f)
        }

        /**
         * Maps raw RMS [0f..1f] to a smooth UI audio-level bar [0f..1f].
         */
        fun rmsToUiLevel(rms: Float): Float {
            if (!rms.isFinite() || rms <= 0.0005f) return 0f
            // Speech typically sits around 0.02..0.25 RMS; apply mild gamma lift for readable meters.
            return sqrt((rms * 3.5f).coerceIn(0f, 1f)).coerceIn(0f, 1f)
        }

        /**
         * Packs [sampleCount] signed 16-bit samples into a Little-Endian ByteArray.
         */
        fun shortsToPcm16LeBytes(samples: ShortArray, sampleCount: Int = samples.size): ByteArray {
            val n = min(sampleCount, samples.size).coerceAtLeast(0)
            val out = ByteArray(n * 2)
            for (i in 0 until n) {
                val v = samples[i].toInt()
                out[i * 2] = (v and 0xFF).toByte()
                out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            return out
        }

        /**
         * Unpacks signed 16-bit Little-Endian PCM bytes into a ShortArray.
         */
        fun pcm16LeBytesToShorts(bytes: ByteArray, length: Int = bytes.size): ShortArray {
            val usableBytes = min(length, bytes.size) and 0x7FFFFFFE
            val count = usableBytes / 2
            val out = ShortArray(count)
            var i = 0
            var s = 0
            while (i < usableBytes) {
                val lo = bytes[i].toInt() and 0xFF
                val hi = bytes[i + 1].toInt()
                out[s++] = ((hi shl 8) or lo).toShort()
                i += 2
            }
            return out
        }
    }

    var inputSampleRate: Int = inputSampleRate.coerceAtLeast(8000)
        private set

    var channelCount: Int = channelCount.coerceAtLeast(1)
        private set

    private var step: Double = this.inputSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
    private val carry = FloatArray(2)
    private var carryCount: Int = 0
    private var phase: Double = 0.0

    private val pending = ShortArray(CHUNK_SAMPLES * 8)
    private var pendingCount: Int = 0
    private var monoScratch = FloatArray(4096)

    @Volatile
    var lastRms: Float = 0f
        private set

    @Volatile
    var lastAudioLevel: Float = 0f
        private set

    @Volatile
    var hasObservedAudio: Boolean = false
        private set

    @Volatile
    var isZeroPcmDetected: Boolean = false
        private set

    private var consecutiveZeroMsDouble: Double = 0.0

    val consecutiveZeroMs: Long
        get() = consecutiveZeroMsDouble.toLong()

    val isSpeechActive: Boolean
        get() = lastRms >= SPEECH_RMS_THRESHOLD

    val pendingSampleCount: Int
        get() = pendingCount

    /**
     * Resets resampler phase, carry buffer, pending output buffer, and zero-PCM tracker.
     */
    fun reset(
        newInputSampleRate: Int = this.inputSampleRate,
        newChannelCount: Int = this.channelCount
    ) {
        inputSampleRate = newInputSampleRate.coerceAtLeast(8000)
        channelCount = newChannelCount.coerceAtLeast(1)
        step = inputSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
        carry[0] = 0f
        carry[1] = 0f
        carryCount = 0
        phase = 0.0
        pendingCount = 0
        lastRms = 0f
        lastAudioLevel = 0f
        resetZeroPcmDetector()
    }

    fun resetZeroPcmDetector() {
        hasObservedAudio = false
        consecutiveZeroMsDouble = 0.0
        isZeroPcmDetected = false
    }

    /**
     * Feeds interleaved signed 16-bit PCM samples (mono or stereo/multi-channel)
     * and returns all complete 1600-sample (3200-byte) 16kHz LE mono chunks produced.
     */
    fun processPcm16(samples: ShortArray, sampleCount: Int = samples.size): List<ByteArray> {
        val out = ArrayList<ByteArray>(2)
        processPcm16(samples, sampleCount) { chunk -> out.add(chunk) }
        return out
    }

    /**
     * Feeds interleaved signed 16-bit PCM samples and invokes [onChunk] for each
     * complete 1600-sample (3200-byte) 16kHz LE mono chunk produced.
     *
     * @return number of 100ms chunks emitted.
     */
    fun processPcm16(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        onChunk: (ByteArray) -> Unit
    ): Int {
        val totalSamples = min(sampleCount, samples.size)
        val channels = channelCount
        val frameCount = totalSamples / channels
        if (frameCount <= 0) return 0

        // Fast exact 1:1 passthrough for 16kHz mono PCM16 input (zero resampling lag & bit-exact).
        if (inputSampleRate == TARGET_SAMPLE_RATE && channels == 1 && carryCount == 0 && phase == 0.0) {
            var sumSq = 0.0
            var maxAbs = 0
            for (i in 0 until frameCount) {
                val s = samples[i].toInt()
                val absS = if (s < 0) -s else s
                if (absS > maxAbs) maxAbs = absS
                val norm = s.toDouble() / 32768.0
                sumSq += norm * norm
            }
            updateEnergyAndZeroTracker(
                rms = sqrt(sumSq / frameCount).toFloat().coerceIn(0f, 1f),
                isBlockZero = maxAbs <= ZERO_PCM_SHORT_EPSILON,
                frameCount = frameCount
            )
            var emitted = 0
            var idx = 0
            while (idx < frameCount) {
                val space = pending.size - pendingCount
                if (space <= 0) {
                    emitted += drainPendingChunks(onChunk)
                    if (pendingCount >= pending.size) break
                }
                val toCopy = min(frameCount - idx, pending.size - pendingCount)
                System.arraycopy(samples, idx, pending, pendingCount, toCopy)
                pendingCount += toCopy
                idx += toCopy
                if (pendingCount >= CHUNK_SAMPLES) {
                    emitted += drainPendingChunks(onChunk)
                }
            }
            return emitted
        }

        val mono = ensureMonoScratch(frameCount)
        var sumSq = 0.0
        var maxAbsShort = 0
        if (channels == 1) {
            for (i in 0 until frameCount) {
                val s = samples[i].toInt()
                val absS = if (s < 0) -s else s
                if (absS > maxAbsShort) maxAbsShort = absS
                val f = s / 32768.0f
                mono[i] = f
                sumSq += f.toDouble() * f.toDouble()
            }
        } else {
            val invChannels = 1.0f / channels.toFloat()
            var srcIdx = 0
            for (frame in 0 until frameCount) {
                var acc = 0
                for (c in 0 until channels) {
                    val s = samples[srcIdx++].toInt()
                    val absS = if (s < 0) -s else s
                    if (absS > maxAbsShort) maxAbsShort = absS
                    acc += s
                }
                val f = (acc * invChannels) / 32768.0f
                mono[frame] = f
                sumSq += f.toDouble() * f.toDouble()
            }
        }

        updateEnergyAndZeroTracker(
            rms = sqrt(sumSq / frameCount).toFloat().coerceIn(0f, 1f),
            isBlockZero = maxAbsShort <= ZERO_PCM_SHORT_EPSILON,
            frameCount = frameCount
        )
        return resampleMonoFloatBlock(mono, frameCount, onChunk)
    }

    /**
     * Feeds interleaved signed 16-bit Little-Endian PCM bytes and emits complete 100ms chunks.
     */
    fun processPcm16LeBytes(
        bytes: ByteArray,
        byteLength: Int = bytes.size,
        onChunk: (ByteArray) -> Unit
    ): Int {
        val shorts = pcm16LeBytesToShorts(bytes, byteLength)
        return processPcm16(shorts, shorts.size, onChunk)
    }

    /**
     * Feeds interleaved signed 16-bit Little-Endian PCM bytes and returns emitted 100ms chunks.
     */
    fun processPcm16LeBytes(bytes: ByteArray, byteLength: Int = bytes.size): List<ByteArray> {
        val out = ArrayList<ByteArray>(2)
        processPcm16LeBytes(bytes, byteLength) { chunk -> out.add(chunk) }
        return out
    }

    /**
     * Feeds interleaved normalized float PCM samples [-1f..1f] and returns emitted 100ms chunks.
     */
    fun processFloat(samples: FloatArray, sampleCount: Int = samples.size): List<ByteArray> {
        val out = ArrayList<ByteArray>(2)
        processFloat(samples, sampleCount) { chunk -> out.add(chunk) }
        return out
    }

    /**
     * Feeds interleaved normalized float PCM samples [-1f..1f] and invokes [onChunk] for each
     * complete 1600-sample (3200-byte) 16kHz LE mono chunk produced.
     */
    fun processFloat(
        samples: FloatArray,
        sampleCount: Int = samples.size,
        onChunk: (ByteArray) -> Unit
    ): Int {
        val totalSamples = min(sampleCount, samples.size)
        val channels = channelCount
        val frameCount = totalSamples / channels
        if (frameCount <= 0) return 0

        val mono = ensureMonoScratch(frameCount)
        var sumSq = 0.0
        var maxAbs = 0f
        if (channels == 1) {
            for (i in 0 until frameCount) {
                val raw = samples[i]
                val v = if (raw.isFinite()) raw else 0f
                val absV = abs(v)
                if (absV > maxAbs) maxAbs = absV
                mono[i] = v
                val c = v.coerceIn(-1f, 1f).toDouble()
                sumSq += c * c
            }
        } else {
            val invChannels = 1.0f / channels.toFloat()
            var srcIdx = 0
            for (frame in 0 until frameCount) {
                var acc = 0f
                for (c in 0 until channels) {
                    val raw = samples[srcIdx++]
                    val v = if (raw.isFinite()) raw else 0f
                    val absV = abs(v)
                    if (absV > maxAbs) maxAbs = absV
                    acc += v
                }
                val avg = acc * invChannels
                mono[frame] = avg
                val clamped = avg.coerceIn(-1f, 1f).toDouble()
                sumSq += clamped * clamped
            }
        }

        updateEnergyAndZeroTracker(
            rms = sqrt(sumSq / frameCount).toFloat().coerceIn(0f, 1f),
            isBlockZero = maxAbs <= ZERO_PCM_FLOAT_EPSILON,
            frameCount = frameCount
        )

        if (inputSampleRate == TARGET_SAMPLE_RATE && carryCount == 0 && phase == 0.0) {
            var emitted = 0
            for (i in 0 until frameCount) {
                if (pendingCount >= pending.size) {
                    emitted += drainPendingChunks(onChunk)
                    if (pendingCount >= pending.size) break
                }
                pending[pendingCount++] = floatToPcm16(mono[i])
            }
            emitted += drainPendingChunks(onChunk)
            return emitted
        }

        return resampleMonoFloatBlock(mono, frameCount, onChunk)
    }

    private fun ensureMonoScratch(frameCount: Int): FloatArray {
        if (monoScratch.size < frameCount) {
            monoScratch = FloatArray(frameCount)
        }
        return monoScratch
    }

    private fun updateEnergyAndZeroTracker(rms: Float, isBlockZero: Boolean, frameCount: Int) {
        hasObservedAudio = true
        lastRms = rms
        lastAudioLevel = rmsToUiLevel(rms)
        if (isBlockZero) {
            val blockDurationMs = (frameCount.toDouble() * 1000.0) / inputSampleRate.toDouble()
            consecutiveZeroMsDouble += blockDurationMs
            if (consecutiveZeroMsDouble >= zeroPcmThresholdMs.toDouble()) {
                isZeroPcmDetected = true
            }
        } else {
            consecutiveZeroMsDouble = 0.0
            isZeroPcmDetected = false
        }
    }

    private fun sampleAt(idx: Int, block: FloatArray, blockLen: Int): Float {
        if (idx >= 0) {
            return if (idx < blockLen) block[idx] else if (blockLen > 0) block[blockLen - 1] else 0f
        }
        val carryIdx = carryCount + idx
        return if (carryIdx in 0 until carryCount) carry[carryIdx] else 0f
    }

    private fun resampleMonoFloatBlock(
        input: FloatArray,
        n: Int,
        onChunk: (ByteArray) -> Unit
    ): Int {
        if (n <= 0) return 0
        val currentStep = step
        var p = phase
        var emitted = 0

        while (true) {
            val idx = floor(p).toInt()
            if (idx >= n - 1) break
            val frac = (p - idx.toDouble()).toFloat()
            var s0: Float
            var s1: Float
            if (idx < 0) {
                s0 = sampleAt(idx, input, n)
                s1 = sampleAt(idx + 1, input, n)
            } else {
                s0 = input[idx]
                s1 = input[idx + 1]
            }
            if (!s0.isFinite()) s0 = 0f
            if (!s1.isFinite()) s1 = 0f
            val sample = s0 + (s1 - s0) * frac

            if (pendingCount >= pending.size) {
                emitted += drainPendingChunks(onChunk)
                if (pendingCount >= pending.size) break
            }
            pending[pendingCount++] = floatToPcm16(sample)
            p += currentStep
        }

        if (n >= 2) {
            carry[0] = input[n - 2]
            carry[1] = input[n - 1]
            carryCount = 2
        } else {
            carry[0] = if (carryCount > 0) carry[carryCount - 1] else input[0]
            carry[1] = input[0]
            carryCount = 2
        }
        phase = max(-2.0, p - n.toDouble())

        emitted += drainPendingChunks(onChunk)
        return emitted
    }

    private fun drainPendingChunks(onChunk: (ByteArray) -> Unit): Int {
        var emitted = 0
        while (pendingCount >= CHUNK_SAMPLES) {
            val chunkBytes = shortsToPcm16LeBytes(pending, CHUNK_SAMPLES)
            val remain = pendingCount - CHUNK_SAMPLES
            if (remain > 0) {
                System.arraycopy(pending, CHUNK_SAMPLES, pending, 0, remain)
            }
            pendingCount = remain
            onChunk(chunkBytes)
            emitted++
        }
        return emitted
    }

    private fun floatToPcm16(sample: Float): Short {
        val clamped = when {
            !sample.isFinite() -> 0f
            sample > 1f -> 1f
            sample < -1f -> -1f
            else -> sample
        }
        val scaled = if (clamped < 0f) {
            (clamped * 32768f).toInt().coerceIn(-32768, 32767)
        } else {
            (clamped * 32767f).toInt().coerceIn(-32768, 32767)
        }
        return scaled.toShort()
    }
}
