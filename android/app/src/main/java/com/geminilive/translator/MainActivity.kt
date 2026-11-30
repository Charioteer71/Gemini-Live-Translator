package com.geminilive.translator

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.AudioSourceMode
import com.geminilive.translator.service.TranslatorRuntime
import com.geminilive.translator.ui.TranslatorViewModel
import com.geminilive.translator.ui.components.TargetAppPickerSheet
import com.geminilive.translator.ui.screens.SettingsScreen
import com.geminilive.translator.ui.screens.TranscriptScreen
import com.geminilive.translator.ui.theme.TranslatorTheme
import com.geminilive.translator.ui.util.PermissionNavigator
import kotlinx.coroutines.flow.collectLatest

private enum class AppRoute {
    TRANSCRIPT,
    SETTINGS
}

class MainActivity : ComponentActivity() {

    private val viewModel: TranslatorViewModel by viewModels()

    private var currentRoute by mutableStateOf(AppRoute.TRANSCRIPT)
    private var showTargetAppPicker by mutableStateOf(false)

    private var pendingStartMicAfterGrant: Boolean = false
    private var pendingStartScreenAfterMicGrant: Boolean = false
    private var pendingStartScreenAfterAppPick: Boolean = false
    private var pendingEnterFloatingAfterOverlayGrant: Boolean = false
    private var pendingGlossaryExportConfig: AppConfig? = null

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val started = viewModel.startWithProjection(result.resultCode, data)
            if (!started) return@registerForActivityResult

            if (Settings.canDrawOverlays(this)) {
                val overlayShown = viewModel.uiState.value.overlayVisible ||
                    viewModel.setOverlayVisible(true)
                if (overlayShown) {
                    val launchedTarget = viewModel.launchTargetApp()
                    if (!launchedTarget && !isFinishing && !isDestroyed) {
                        moveTaskToBack(true)
                    }
                }
            } else {
                viewModel.emitSnackbar(
                    message = "屏幕实时同传已启动，请开启悬浮窗权限以自动切入目标应用悬浮字幕",
                    actionLabel = "去开启",
                    openOverlaySettingsOnAction = true
                )
            }
        } else {
            viewModel.emitSnackbar("已取消屏幕音频捕获授权")
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        val startMic = pendingStartMicAfterGrant
        val startScreen = pendingStartScreenAfterMicGrant
        pendingStartMicAfterGrant = false
        pendingStartScreenAfterMicGrant = false

        if (granted) {
            when {
                startScreen -> launchMediaProjectionIntent()
                startMic -> viewModel.startMicrophone()
                else -> viewModel.emitSnackbar("已开启麦克风与音频采集权限")
            }
        } else {
            viewModel.emitSnackbar("未获得录音权限，无法采集音频")
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (granted) {
            viewModel.emitSnackbar("已开启常驻通知权限")
        } else {
            viewModel.emitSnackbar("未开启通知权限，后台状态栏快捷操作可能不显示")
        }
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions()
        val shouldEnterFloating = pendingEnterFloatingAfterOverlayGrant
        pendingEnterFloatingAfterOverlayGrant = false
        if (Settings.canDrawOverlays(this)) {
            if (shouldEnterFloating) {
                enterFloatingDesktopMode()
            } else {
                viewModel.emitSnackbar("已开启悬浮窗权限")
            }
        } else if (shouldEnterFloating) {
            viewModel.emitSnackbar("尚未授予悬浮窗权限")
        }
    }

    private val notificationListenerSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions()
    }

    private val appDetailsSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissions()
    }

    private val importGlossaryLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importGlossaryFromUri(uri)
        }
    }

    private val exportGlossaryTxtLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        val cfg = pendingGlossaryExportConfig
        pendingGlossaryExportConfig = null
        if (uri != null) {
            viewModel.exportGlossaryTxtToUri(uri, cfg)
        }
    }

    private val exportGlossaryJsonLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val cfg = pendingGlossaryExportConfig
        pendingGlossaryExportConfig = null
        if (uri != null) {
            viewModel.exportGlossaryJsonToUri(uri, cfg)
        }
    }

    private val exportTranscriptTxtLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            viewModel.exportTranscriptTxtToUri(uri)
        }
    }

    private val exportTranscriptSrtLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-subrip")
    ) { uri ->
        if (uri != null) {
            viewModel.exportTranscriptSrtToUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        setContent {
            TranslatorTheme {
                val config by viewModel.config.collectAsStateWithLifecycle()
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val permissionHealth by viewModel.permissionHealth.collectAsStateWithLifecycle()
                val contextPermissions by viewModel.contextPermissionState.collectAsStateWithLifecycle()
                val installedTargetApps by viewModel.installedTargetApps.collectAsStateWithLifecycle()
                val isLoadingTargetApps by viewModel.isLoadingTargetApps.collectAsStateWithLifecycle()
                val connectionTestState by viewModel.connectionTestState.collectAsStateWithLifecycle()
                val glossaryActionMessage by viewModel.glossaryActionMessage.collectAsStateWithLifecycle()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(viewModel) {
                    viewModel.snackbarMessages.collectLatest { event ->
                        val result = snackbarHostState.showSnackbar(
                            message = event.message,
                            actionLabel = event.actionLabel,
                            duration = if (event.actionLabel != null) {
                                SnackbarDuration.Long
                            } else {
                                SnackbarDuration.Short
                            }
                        )
                        if (result == SnackbarResult.ActionPerformed && event.openOverlaySettingsOnAction) {
                            launchOverlayPermissionSettings(enterFloatingAfter = true)
                        }
                    }
                }

                Crossfade(
                    targetState = currentRoute,
                    modifier = Modifier.fillMaxSize(),
                    label = "routeCrossfade"
                ) { route ->
                    when (route) {
                        AppRoute.TRANSCRIPT -> {
                            TranscriptScreen(
                                config = config,
                                uiState = uiState,
                                permissionHealth = permissionHealth,
                                configValidationError = viewModel.validateConfigForSession(config),
                                snackbarHostState = snackbarHostState,
                                onStartPrimary = {
                                    when (config.audioSourceMode) {
                                        AudioSourceMode.SCREEN_AUDIO -> requestScreenAudioCapture()
                                        AudioSourceMode.MICROPHONE -> requestMicrophoneCapture()
                                    }
                                },
                                onTogglePause = viewModel::togglePause,
                                onStopSession = viewModel::stopSession,
                                onReconnect = viewModel::reconnectSession,
                                onSelectAudioSource = { mode ->
                                    viewModel.updateAudioSourceMode(mode)
                                    if (uiState.isRunning && uiState.audioSourceMode != mode) {
                                        when (mode) {
                                            AudioSourceMode.SCREEN_AUDIO -> requestScreenAudioCapture()
                                            AudioSourceMode.MICROPHONE -> requestMicrophoneCapture()
                                        }
                                    }
                                },
                                onSwitchToMicFromWarning = {
                                    viewModel.updateAudioSourceMode(AudioSourceMode.MICROPHONE)
                                    requestMicrophoneCapture()
                                },
                                onOpenTargetAppPicker = {
                                    pendingStartScreenAfterAppPick = false
                                    openTargetAppPicker()
                                },
                                onDisplayModeChange = viewModel::updateDisplayMode,
                                onEnterFloatingMode = ::enterFloatingDesktopMode,
                                onOpenSettings = { currentRoute = AppRoute.SETTINGS },
                                onRequestOverlayPermission = { launchOverlayPermissionSettings(enterFloatingAfter = false) },
                                onRequestMicPermission = {
                                    pendingStartMicAfterGrant = false
                                    pendingStartScreenAfterMicGrant = false
                                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                },
                                onRequestNotificationPermission = ::requestNotificationPermission,
                                onOpenAppSettings = ::openAppDetailsSettings,
                                onCopySingleEntry = viewModel::copySingleEntry,
                                onCopyAllEntries = viewModel::copyAllEntries,
                                onExportTxt = {
                                    if (!viewModel.hasExportableTranscript()) {
                                        viewModel.emitSnackbar("暂无可导出的字幕记录")
                                    } else {
                                        exportTranscriptTxtLauncher.launch(
                                            viewModel.buildTranscriptExportFileName("txt")
                                        )
                                    }
                                },
                                onExportSrt = {
                                    if (!viewModel.hasExportableTranscript()) {
                                        viewModel.emitSnackbar("暂无可导出的字幕记录")
                                    } else {
                                        exportTranscriptSrtLauncher.launch(
                                            viewModel.buildTranscriptExportFileName("srt")
                                        )
                                    }
                                },
                                onClearHistory = viewModel::clearHistory
                            )
                        }

                        AppRoute.SETTINGS -> {
                            SettingsScreen(
                                config = config,
                                uiState = uiState,
                                glossaryDb = viewModel.glossaryDb,
                                contextPermissions = contextPermissions,
                                connectionTestState = connectionTestState,
                                glossaryActionMessage = glossaryActionMessage,
                                snackbarHostState = snackbarHostState,
                                computeDynamicSelection = viewModel::getDynamicSelectionPreview,
                                computeContextFusion = viewModel::getContextFusionStatePreview,
                                countCustomEntries = viewModel::countCustomGlossaryEntries,
                                onBack = { currentRoute = AppRoute.TRANSCRIPT },
                                onUpdateApiHost = viewModel::updateApiHost,
                                onUpdateApiKey = viewModel::updateApiKey,
                                onUpdateModel = viewModel::updateModel,
                                onTestConnection = viewModel::testConnection,
                                onUpdateSourceLang = viewModel::updateSourceLang,
                                onUpdateTargetLang = viewModel::updateTargetLang,
                                onUpdateTranslationMode = viewModel::updateTranslationMode,
                                onUpdateManualContext = viewModel::updateManualContext,
                                onUpdateAutoPresetGlossary = viewModel::updateAutoPresetGlossary,
                                onUpdateEnableMediaSessionContext = viewModel::updateEnableMediaSessionContext,
                                onUpdateEnableTranscriptAutoMatch = viewModel::updateEnableTranscriptAutoMatch,
                                onOpenNotificationListenerSettings = ::openNotificationListenerSettings,
                                onOpenAppDetailsSettings = ::openRestrictedSettingsUnlock,
                                onClearAutoContext = viewModel::clearAutoContext,
                                onRefreshAutoContext = viewModel::refreshSystemContextNow,
                                onTogglePresetPack = viewModel::togglePresetPack,
                                onUpdateCustomGlossary = viewModel::updateCustomGlossary,
                                onImportGlossary = {
                                    importGlossaryLauncher.launch(
                                        arrayOf(
                                            "text/plain",
                                            "application/json",
                                            "application/octet-stream",
                                            "*/*"
                                        )
                                    )
                                },
                                onExportGlossaryTxt = { cfg ->
                                    pendingGlossaryExportConfig = cfg
                                    exportGlossaryTxtLauncher.launch("gemini_live_glossary.txt")
                                },
                                onExportGlossaryJson = { cfg ->
                                    pendingGlossaryExportConfig = cfg
                                    exportGlossaryJsonLauncher.launch("gemini_live_glossary.json")
                                },
                                onUpdateFontSizeSp = viewModel::updateFontSizeSp,
                                onUpdateFixedFontResizeOnly = viewModel::updateFixedFontResizeOnly,
                                onUpdateLockTouchPassthrough = viewModel::updateLockTouchPassthrough,
                                onUpdateOverlayOpacity = viewModel::updateOverlayOpacity,
                                onResetOverlayLayout = viewModel::resetOverlayLayout
                            )
                        }
                    }
                }

                if (showTargetAppPicker) {
                    TargetAppPickerSheet(
                        installedApps = installedTargetApps,
                        activeMediaApps = uiState.activeMediaApps,
                        selectedPackageName = config.targetAppPackage,
                        isLoading = isLoadingTargetApps,
                        onSelectApp = { app ->
                            showTargetAppPicker = false
                            val shouldAutoStart = pendingStartScreenAfterAppPick
                            pendingStartScreenAfterAppPick = false
                            val retargetedOrIdle = viewModel.selectTargetApp(app.packageName, app.appLabel)
                            when {
                                shouldAutoStart -> requestScreenAudioCapture()
                                !retargetedOrIdle -> {
                                    viewModel.emitSnackbar("正在切换至 ${app.appLabel}，请确认屏幕音频授权")
                                    requestScreenAudioCapture()
                                }
                                uiState.isRunning && uiState.audioSourceMode == AudioSourceMode.SCREEN_AUDIO -> {
                                    viewModel.emitSnackbar("已切换单应用同传目标：${app.appLabel}")
                                }
                                else -> {
                                    viewModel.emitSnackbar("已选择目标应用：${app.appLabel}")
                                }
                            }
                        },
                        onDismiss = {
                            showTargetAppPicker = false
                            pendingStartScreenAfterAppPick = false
                        }
                    )
                }
            }
        }

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissions()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return

        if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            intent.action = Intent.ACTION_MAIN
            intent.removeExtra(Intent.EXTRA_SUBJECT)
            intent.removeExtra(Intent.EXTRA_TEXT)
            viewModel.handleSharedContext(subject, text)
            return
        }

        val wantsScreenCapture = intent.getBooleanExtra(
            TranslatorRuntime.EXTRA_REQUEST_SCREEN_CAPTURE,
            false
        )
        if (wantsScreenCapture) {
            intent.removeExtra(TranslatorRuntime.EXTRA_REQUEST_SCREEN_CAPTURE)
            currentRoute = AppRoute.TRANSCRIPT
            requestScreenAudioCapture()
        }
    }

    private fun openTargetAppPicker() {
        viewModel.loadInstalledTargetApps()
        showTargetAppPicker = true
    }

    private fun requestScreenAudioCapture() {
        val validationError = viewModel.validateConfigForSession()
        if (validationError != null) {
            viewModel.emitSnackbar(validationError)
            currentRoute = AppRoute.SETTINGS
            return
        }
        val targetPkg = viewModel.config.value.targetAppPackage.trim()
        if (targetPkg.isEmpty() || viewModel.resolveTargetAppUid(targetPkg) == null) {
            pendingStartScreenAfterAppPick = true
            viewModel.emitSnackbar("请先选择要实时同传的目标应用")
            openTargetAppPicker()
            return
        }
        if (!hasRecordAudioPermission()) {
            pendingStartScreenAfterMicGrant = true
            pendingStartMicAfterGrant = false
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        launchMediaProjectionIntent()
    }

    private fun launchMediaProjectionIntent() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (manager == null) {
            viewModel.emitSnackbar("当前设备不支持屏幕音频采集")
            return
        }
        runCatching {
            val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                manager.createScreenCaptureIntent(
                    MediaProjectionConfig.createConfigForDefaultDisplay()
                )
            } else {
                manager.createScreenCaptureIntent()
            }
            screenCaptureLauncher.launch(captureIntent)
        }.onFailure { err ->
            viewModel.emitSnackbar("无法拉起屏幕音频授权：${err.message ?: "请重试"}")
        }
    }

    private fun requestMicrophoneCapture() {
        val validationError = viewModel.validateConfigForSession()
        if (validationError != null) {
            viewModel.emitSnackbar(validationError)
            currentRoute = AppRoute.SETTINGS
            return
        }
        if (!hasRecordAudioPermission()) {
            pendingStartMicAfterGrant = true
            pendingStartScreenAfterMicGrant = false
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        viewModel.startMicrophone()
    }

    private fun enterFloatingDesktopMode() {
        if (!Settings.canDrawOverlays(this)) {
            viewModel.emitSnackbar("请先开启悬浮窗权限，授权后即可切入桌面悬浮")
            launchOverlayPermissionSettings(enterFloatingAfter = true)
            return
        }
        val shown = viewModel.setOverlayVisible(true)
        if (shown) {
            if (!isFinishing && !isDestroyed) {
                moveTaskToBack(true)
            }
        } else {
            viewModel.emitSnackbar("未能显示悬浮窗，请检查系统悬浮窗权限")
        }
    }

    private fun launchOverlayPermissionSettings(enterFloatingAfter: Boolean) {
        pendingEnterFloatingAfterOverlayGrant = enterFloatingAfter
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        runCatching {
            overlayPermissionLauncher.launch(intent)
        }.onFailure {
            openAppDetailsSettings()
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun openNotificationListenerSettings() {
        viewModel.markPendingAutoEnableMedia()
        val launched = PermissionNavigator.launchFirstAvailable(
            intents = PermissionNavigator.buildNotificationListenerIntents(this),
            launcher = { notificationListenerSettingsLauncher.launch(it) }
        )
        if (!launched) {
            viewModel.emitSnackbar("请前往系统设置 -> 通知使用权开启 Gemini 媒体语境感知")
        }
    }

    private fun openRestrictedSettingsUnlock() {
        val launched = PermissionNavigator.launchFirstAvailable(
            intents = PermissionNavigator.buildRestrictedSettingsUnlockIntents(this),
            launcher = { appDetailsSettingsLauncher.launch(it) }
        )
        if (!launched) {
            viewModel.emitSnackbar("请手动前往系统设置开启应用受限权限")
        }
    }

    private fun openAppDetailsSettings() {
        val launched = PermissionNavigator.launchFirstAvailable(
            intents = listOf(PermissionNavigator.buildAppDetailsIntent(this)),
            launcher = { appDetailsSettingsLauncher.launch(it) }
        )
        if (!launched) {
            viewModel.emitSnackbar("请手动前往系统设置开启权限或“允许受限设置”")
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }
}
