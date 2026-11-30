package com.geminilive.translator.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.geminilive.translator.MainActivity
import com.geminilive.translator.R
import com.geminilive.translator.model.AudioSourceMode
import com.geminilive.translator.model.TranslatorUiState

/**
 * Android 14-17 (API 34-37) and HyperOS 4 compliant Foreground Service.
 *
 * Strictly calls [ServiceCompat.startForeground] with the exact required foregroundServiceType
 * ([ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION] or
 * [ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE]) IMMEDIATELY inside [onStartCommand]
 * BEFORE delegating to [TranslatorRuntime] to call MediaProjectionManager.getMediaProjection().
 */
class TranslatorForegroundService : Service() {

    @Volatile
    private var isInForeground: Boolean = false

    @Volatile
    private var activeServiceType: Int = 0

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()
        val runtime = TranslatorRuntime.getInstance(applicationContext)
        val action = intent?.action ?: ACTION_UPDATE_NOTIFICATION

        when (action) {
            ACTION_START_PROJECTION -> {
                val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE) ?: Int.MIN_VALUE
                val projectionData = intent?.let {
                    IntentCompat.getParcelableExtra(it, EXTRA_PROJECTION_DATA, Intent::class.java)
                }
                val targetUid = intent?.getIntExtra(EXTRA_TARGET_UID, -1) ?: -1
                val targetPackage = intent?.getStringExtra(EXTRA_TARGET_PACKAGE).orEmpty()

                if (resultCode == Int.MIN_VALUE || projectionData == null) {
                    runtime.onForegroundServiceError("屏幕音频授权数据缺失，请重新点击开始")
                    stopSelfSafely()
                    return START_NOT_STICKY
                }
                if (targetUid <= 0) {
                    runtime.onForegroundServiceError("未指定目标应用 UID，请先选择要翻译的单个应用")
                    stopSelfSafely()
                    return START_NOT_STICKY
                }
                if (!hasRecordAudioPermission()) {
                    runtime.onForegroundServiceError("缺少录音权限（单应用内部音频采集需要授予 RECORD_AUDIO）")
                    stopSelfSafely()
                    return START_NOT_STICKY
                }

                // CRITICAL Android 14-17 compliance: enter foreground with MEDIA_PROJECTION type
                // BEFORE MediaProjectionManager.getMediaProjection() is invoked.
                val serviceType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                val targetLabel = resolveTargetLabel(runtime, targetPackage)
                val started = startForegroundSafely(
                    notification = buildNotification(
                        uiState = runtime.uiState.value,
                        sourceOverride = AudioSourceMode.SCREEN_AUDIO,
                        targetLabelOverride = targetLabel
                    ),
                    serviceType = serviceType
                )
                if (!started) {
                    runtime.onForegroundServiceError("无法启动单应用音频前台服务，请检查系统通知与投射权限")
                    stopSelfSafely()
                    return START_NOT_STICKY
                }

                runtime.onForegroundServiceStartedForProjection(
                    resultCode = resultCode,
                    projectionData = projectionData,
                    targetUid = targetUid
                )
            }

            ACTION_START_MICROPHONE -> {
                if (!hasRecordAudioPermission()) {
                    runtime.onForegroundServiceError("缺少麦克风权限，请先授予 RECORD_AUDIO 权限")
                    stopSelfSafely()
                    return START_NOT_STICKY
                }

                val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    0
                }
                val started = startForegroundSafely(
                    notification = buildNotification(
                        uiState = runtime.uiState.value,
                        sourceOverride = AudioSourceMode.MICROPHONE,
                        targetLabelOverride = null
                    ),
                    serviceType = serviceType
                )
                if (!started) {
                    runtime.onForegroundServiceError("无法启动麦克风前台服务，请检查录音权限与后台限制")
                    stopSelfSafely()
                    return START_NOT_STICKY
                }

                runtime.onForegroundServiceStartedForMicrophone()
            }

            ACTION_TOGGLE_PAUSE -> {
                runtime.togglePause()
                refreshActiveNotification(runtime.uiState.value)
            }

            ACTION_TOGGLE_OVERLAY -> {
                val currentlyVisible = runtime.uiState.value.overlayVisible
                runtime.setOverlayVisible(!currentlyVisible)
                refreshActiveNotification(runtime.uiState.value)
            }

            ACTION_TOGGLE_LOCK -> {
                runtime.toggleOverlayLocked()
                refreshActiveNotification(runtime.uiState.value)
            }

            ACTION_UPDATE_NOTIFICATION -> {
                if (isInForeground) {
                    refreshActiveNotification(runtime.uiState.value)
                } else if (!runtime.uiState.value.isRunning) {
                    stopSelfSafely()
                }
            }

            ACTION_STOP -> {
                runtime.stopSessionFromService()
                stopSelfSafely()
            }
        }

        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        TranslatorRuntime.getInstance(applicationContext).onConfigurationChanged()
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        val wasForeground = isInForeground
        isInForeground = false
        activeServiceType = 0
        if (wasForeground) {
            TranslatorRuntime.getInstance(applicationContext).onForegroundServiceDestroyed()
        }
        super.onDestroy()
    }

    private fun startForegroundSafely(notification: Notification, serviceType: Int): Boolean {
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
            isInForeground = true
            activeServiceType = serviceType
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun refreshActiveNotification(uiState: TranslatorUiState) {
        if (!isInForeground) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            nm.notify(
                NOTIFICATION_ID,
                buildNotification(uiState, sourceOverride = null, targetLabelOverride = null)
            )
        }
    }

    private fun stopSelfSafely() {
        if (isInForeground) {
            isInForeground = false
            activeServiceType = 0
            runCatching {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
        }
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "实时同传与悬浮字幕服务",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持 Gemini Live 单应用音频与麦克风实时翻译稳定运行"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun resolveTargetLabel(runtime: TranslatorRuntime, targetPackage: String): String {
        val cfg = runtime.config.value
        if (cfg.targetAppLabel.isNotBlank()) return cfg.targetAppLabel
        val pkg = targetPackage.ifBlank { cfg.targetAppPackage }
        if (pkg.isBlank()) return ""
        return MediaContextListenerService.resolveFriendlyAppLabel(applicationContext, pkg)
    }

    private fun buildNotification(
        uiState: TranslatorUiState,
        sourceOverride: AudioSourceMode?,
        targetLabelOverride: String?
    ): Notification {
        val runtime = TranslatorRuntime.getInstance(applicationContext)
        val activeSource = sourceOverride ?: uiState.audioSourceMode
        val lockedAppLabel = targetLabelOverride?.ifBlank { null }
            ?: resolveTargetLabel(runtime, "").ifBlank { null }

        val sourceDescriptor = if (activeSource == AudioSourceMode.MICROPHONE) {
            "麦克风"
        } else {
            lockedAppLabel ?: "单应用音频"
        }

        val title = when {
            uiState.isPaused -> "同传已暂停 · $sourceDescriptor"
            uiState.zeroAudioWarning -> "未检测到音频 · $sourceDescriptor"
            else -> "正在同传 · $sourceDescriptor"
        }
        val contentText = uiState.statusMessage.ifBlank { "实时同传运行中" }

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPending = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseLabel = if (uiState.isPaused) "继续" else "暂停"
        val pauseIcon = if (uiState.isPaused) R.drawable.ic_play else R.drawable.ic_pause
        val overlayLabel = if (uiState.overlayVisible) "隐藏悬浮窗" else "显示悬浮窗"
        val lockLabel = if (uiState.overlayLocked) "解锁" else "锁定"
        val lockIcon = if (uiState.overlayLocked) R.drawable.ic_unlock else R.drawable.ic_lock

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_translate)
            .setContentTitle(title)
            .setContentText(contentText)
            .setContentIntent(openAppPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                pauseIcon,
                pauseLabel,
                serviceActionPendingIntent(ACTION_TOGGLE_PAUSE, REQ_TOGGLE_PAUSE)
            )
            .addAction(
                R.drawable.ic_open_app,
                overlayLabel,
                serviceActionPendingIntent(ACTION_TOGGLE_OVERLAY, REQ_TOGGLE_OVERLAY)
            )
            .addAction(
                lockIcon,
                lockLabel,
                serviceActionPendingIntent(ACTION_TOGGLE_LOCK, REQ_TOGGLE_LOCK)
            )
            .addAction(
                R.drawable.ic_close,
                "停止",
                serviceActionPendingIntent(ACTION_STOP, REQ_STOP)
            )
            .build()
    }

    private fun serviceActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, TranslatorForegroundService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        @Volatile
        private var activeInstance: TranslatorForegroundService? = null

        const val CHANNEL_ID: String = "gemini_live_translator_session"
        const val NOTIFICATION_ID: Int = 1042

        const val ACTION_START_PROJECTION: String = "com.geminilive.translator.action.START_PROJECTION"
        const val ACTION_START_MICROPHONE: String = "com.geminilive.translator.action.START_MICROPHONE"
        const val ACTION_TOGGLE_PAUSE: String = "com.geminilive.translator.action.TOGGLE_PAUSE"
        const val ACTION_TOGGLE_OVERLAY: String = "com.geminilive.translator.action.TOGGLE_OVERLAY"
        const val ACTION_TOGGLE_LOCK: String = "com.geminilive.translator.action.TOGGLE_LOCK"
        const val ACTION_UPDATE_NOTIFICATION: String = "com.geminilive.translator.action.UPDATE_NOTIFICATION"
        const val ACTION_STOP: String = "com.geminilive.translator.action.STOP"

        const val EXTRA_RESULT_CODE: String = "com.geminilive.translator.extra.RESULT_CODE"
        const val EXTRA_PROJECTION_DATA: String = "com.geminilive.translator.extra.PROJECTION_DATA"
        const val EXTRA_TARGET_UID: String = "com.geminilive.translator.extra.TARGET_UID"
        const val EXTRA_TARGET_PACKAGE: String = "com.geminilive.translator.extra.TARGET_PACKAGE"

        private const val REQ_OPEN_APP = 100
        private const val REQ_TOGGLE_PAUSE = 101
        private const val REQ_TOGGLE_OVERLAY = 102
        private const val REQ_TOGGLE_LOCK = 103
        private const val REQ_STOP = 104

        fun startForProjection(
            context: Context,
            resultCode: Int,
            projectionData: Intent,
            targetUid: Int,
            targetPackage: String
        ) {
            val intent = Intent(context, TranslatorForegroundService::class.java).apply {
                action = ACTION_START_PROJECTION
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_PROJECTION_DATA, projectionData)
                putExtra(EXTRA_TARGET_UID, targetUid)
                putExtra(EXTRA_TARGET_PACKAGE, targetPackage)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startForMicrophone(context: Context) {
            val intent = Intent(context, TranslatorForegroundService::class.java).apply {
                action = ACTION_START_MICROPHONE
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun refreshNotification(uiState: TranslatorUiState) {
            activeInstance?.refreshActiveNotification(uiState)
        }

        fun stopService(context: Context) {
            val runningService = activeInstance
            if (runningService != null) {
                runningService.stopSelfSafely()
                return
            }
            val intent = Intent(context, TranslatorForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching {
                context.startService(intent)
            }
        }
    }
}
