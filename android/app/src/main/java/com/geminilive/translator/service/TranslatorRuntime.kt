package com.geminilive.translator.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.content.ContextCompat
import com.geminilive.translator.MainActivity
import com.geminilive.translator.data.ConfigRepository
import com.geminilive.translator.engine.ContextFusionEngine
import com.geminilive.translator.engine.GeminiLiveClient
import com.geminilive.translator.engine.GeminiLiveProtocol
import com.geminilive.translator.engine.GlossaryEngine
import com.geminilive.translator.engine.SubtitleMerger
import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.AudioSourceMode
import com.geminilive.translator.model.CapturedContextSnapshot
import com.geminilive.translator.model.ContextFusionState
import com.geminilive.translator.model.DynamicGlossarySelection
import com.geminilive.translator.model.GlossaryDatabase
import com.geminilive.translator.model.ImportedGlossaryResult
import com.geminilive.translator.model.PageContext
import com.geminilive.translator.model.SessionStatusKind
import com.geminilive.translator.model.TargetAppInfo
import com.geminilive.translator.model.TestConnectionResult
import com.geminilive.translator.model.TranslationMode
import com.geminilive.translator.model.TranslatorUiState
import com.geminilive.translator.overlay.FloatingSubtitleController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Thread-safe application singleton coordinating configuration persistence, dynamic glossary matching,
 * Gemini Live WebSocket dual-session streaming, subtitle alignment, MediaProjection/Microphone audio
 * capture, the Android 14-17 Foreground Service, and the dual-window floating subtitle overlay.
 */
class TranslatorRuntime private constructor(context: Context) {

    private val appContext: Context = context.applicationContext
    private val configLock = Any()
    private val sessionLock = Any()
    private val transcriptFeedLock = Any()

    private val configRepository = ConfigRepository(appContext)
    private val glossaryEngine: GlossaryEngine = runCatching {
        GlossaryEngine.fromAssets(appContext)
    }.getOrElse {
        GlossaryEngine(GlossaryDatabase.EMPTY)
    }
    private val contextFusionEngine = ContextFusionEngine(defaultGlossaryEngine = glossaryEngine)

    val glossaryDb: GlossaryDatabase
        get() = glossaryEngine.database

    private val _config: MutableStateFlow<AppConfig>
    val config: StateFlow<AppConfig>

    private val _uiState: MutableStateFlow<TranslatorUiState>
    val uiState: StateFlow<TranslatorUiState>

    private val subtitleMerger: SubtitleMerger
    private val geminiClient: GeminiLiveClient
    private val audioCaptureManager: AudioCaptureManager
    private val overlayController: FloatingSubtitleController

    @Volatile
    private var lastFedCommittedEntryId: Long = 0L

    @Volatile
    private var latestActiveMediaSnapshots: List<CapturedContextSnapshot> = emptyList()

    @Volatile
    private var latestActiveVoiceSnapshots: List<CapturedContextSnapshot> = emptyList()

    init {
        val initialConfig = configRepository.load()
        _config = MutableStateFlow(initialConfig)
        config = _config.asStateFlow()

        contextFusionEngine.setTargetAppPackage(initialConfig.targetAppPackage)
        val initialFusion = contextFusionEngine.resolve(initialConfig)
        val initialSelection = computeActiveSelection(initialConfig, initialFusion.effectivePageContext)
        _uiState = MutableStateFlow(
            TranslatorUiState(
                audioSourceMode = initialConfig.audioSourceMode,
                overlayLocked = initialConfig.overlayLocked,
                activeSelection = initialSelection,
                detectedContext = initialFusion.effectivePageContext,
                contextSource = initialFusion.primarySource,
                contextSourceLabel = initialFusion.sourceLabel,
                detectedAppLabel = initialFusion.activeAppLabel
            )
        )
        uiState = _uiState.asStateFlow()

        subtitleMerger = SubtitleMerger(
            onStateChanged = { snap ->
                applySubtitleSnapshot(snap)
            }
        ).apply {
            updateDisplayMode(initialConfig.displayMode)
            updateSourceLang(initialConfig.sourceLang)
        }

        geminiClient = GeminiLiveClient(
            glossaryEngine = glossaryEngine,
            listener = object : GeminiLiveClient.Listener {
                override fun onStatusChanged(
                    kind: SessionStatusKind,
                    message: String,
                    activeSessionNumber: Int,
                    reconnectAttempt: Int,
                    errorMessage: String?
                ) {
                    handleClientStatusChanged(
                        kind = kind,
                        message = message,
                        activeSessionNumber = activeSessionNumber,
                        reconnectAttempt = reconnectAttempt,
                        errorMessage = errorMessage
                    )
                }

                override fun onOriginalDelta(text: String) {
                    val cfg = _config.value
                    subtitleMerger.onOriginalDelta(text, cfg.displayMode, cfg.sourceLang)
                }

                override fun onTranslationDelta(text: String) {
                    val cfg = _config.value
                    subtitleMerger.onTranslationDelta(text, cfg.displayMode)
                }

                override fun onTurnComplete(isDrainingSession: Boolean) {
                    val cfg = _config.value
                    subtitleMerger.onTurnComplete(isDrainingSession, cfg.displayMode)
                }

                override fun onInterrupted() {
                    val cfg = _config.value
                    subtitleMerger.onInterrupted(cfg.displayMode)
                }

                override fun onRotationFlushRequested(reason: String) {
                    val cfg = _config.value
                    subtitleMerger.commitCurrentLine(
                        force = true,
                        reason = reason,
                        displayMode = cfg.displayMode
                    )
                }

                override fun onTerminalFailure(errorMessage: String) {
                    handleTerminalFailure(errorMessage)
                }
            },
            hasPendingTranscript = { subtitleMerger.hasPendingTranscript() }
        )

        audioCaptureManager = AudioCaptureManager(
            context = appContext,
            listener = object : AudioCaptureManager.Listener {
                override fun onPcmChunk(pcm16LeBytes: ByteArray, rms: Float, isSpeech: Boolean) {
                    geminiClient.sendAudioChunk(pcm16LeBytes, isSpeechActive = isSpeech)
                }

                override fun onAudioLevel(level: Float) {
                    // Only update StateFlow for Compose meters; skip redundant overlay RecyclerView diffing.
                    _uiState.update { state ->
                        if (state.audioLevel == level) state else state.copy(audioLevel = level)
                    }
                }

                override fun onZeroAudioWarningChanged(isZeroAudio: Boolean) {
                    var changed = false
                    _uiState.update { state ->
                        if (state.zeroAudioWarning == isZeroAudio) {
                            state
                        } else {
                            changed = true
                            state.copy(zeroAudioWarning = isZeroAudio)
                        }
                    }
                    if (changed) {
                        val snap = _uiState.value
                        overlayController.updateUiState(snap)
                        TranslatorForegroundService.refreshNotification(snap)
                    }
                }

                override fun onProjectionStopped() {
                    handleProjectionStoppedBySystem()
                }

                override fun onCaptureError(message: String) {
                    handleCaptureFailure(message)
                }
            }
        )

        overlayController = FloatingSubtitleController(
            context = appContext,
            callbacks = object : FloatingSubtitleController.Callbacks {
                override fun onTogglePlayPause() {
                    val state = _uiState.value
                    if (state.isRunning) {
                        togglePause()
                    } else {
                        val cfg = _config.value
                        if (cfg.audioSourceMode == AudioSourceMode.MICROPHONE && hasRecordAudioPermission()) {
                            startMicrophone()
                        } else if (cfg.audioSourceMode == AudioSourceMode.SCREEN_AUDIO) {
                            openMainApp(requestScreenCapture = true)
                        } else {
                            openMainApp(requestScreenCapture = false)
                        }
                    }
                }

                override fun onToggleAudioSource() {
                    val currentSource = _uiState.value.audioSourceMode
                    if (currentSource == AudioSourceMode.SCREEN_AUDIO) {
                        updateConfig { it.copy(audioSourceMode = AudioSourceMode.MICROPHONE) }
                        if (_uiState.value.isRunning) {
                            if (hasRecordAudioPermission()) {
                                startMicrophone()
                            } else {
                                openMainApp(requestScreenCapture = false)
                            }
                        }
                    } else {
                        updateConfig { it.copy(audioSourceMode = AudioSourceMode.SCREEN_AUDIO) }
                        // Android 14-17 requires fresh Activity MediaProjection consent for screen audio.
                        openMainApp(requestScreenCapture = true)
                    }
                }

                override fun onSetOverlayLocked(locked: Boolean) {
                    setOverlayLocked(locked)
                }

                override fun onToggleFixedFont() {
                    updateConfig { cfg ->
                        val nextScale = !cfg.scaleFontWithResize
                        if (nextScale) {
                            cfg.copy(
                                scaleFontWithResize = true,
                                overlayAnchorWidthDp = cfg.overlayWidthDp,
                                overlayAnchorHeightDp = cfg.overlayHeightDp,
                                overlayAnchorFontSp = cfg.fontSizeSp
                            )
                        } else {
                            cfg.copy(scaleFontWithResize = false)
                        }
                    }
                }

                override fun onOpenFullApp() {
                    openMainApp(requestScreenCapture = false)
                }

                override fun onCloseOverlay() {
                    setOverlayVisible(false)
                }

                override fun onSwitchToMicrophoneHint() {
                    if (hasRecordAudioPermission()) {
                        startMicrophone()
                    } else {
                        openMainApp(requestScreenCapture = false)
                    }
                }

                override fun onOverlayShowFailed() {
                    _uiState.update { it.copy(overlayVisible = false) }
                    TranslatorForegroundService.refreshNotification(_uiState.value)
                }

                override fun onOverlayPositionCommitted(
                    xFraction: Float,
                    yFraction: Float
                ) {
                    updateConfig { cfg ->
                        cfg.copy(
                            overlayXFraction = xFraction,
                            overlayYFraction = yFraction
                        )
                    }
                }

                override fun onOverlayResizeCommitted(
                    widthDp: Float,
                    heightDp: Float,
                    xFraction: Float,
                    yFraction: Float,
                    fontSizeSp: Float,
                    resetAnchor: Boolean
                ) {
                    updateConfig { cfg ->
                        if (resetAnchor) {
                            cfg.copy(
                                overlayWidthDp = widthDp,
                                overlayHeightDp = heightDp,
                                overlayXFraction = xFraction,
                                overlayYFraction = yFraction,
                                fontSizeSp = fontSizeSp,
                                overlayAnchorWidthDp = widthDp,
                                overlayAnchorHeightDp = heightDp,
                                overlayAnchorFontSp = fontSizeSp
                            )
                        } else {
                            cfg.copy(
                                overlayWidthDp = widthDp,
                                overlayHeightDp = heightDp,
                                overlayXFraction = xFraction,
                                overlayYFraction = yFraction,
                                fontSizeSp = fontSizeSp
                            )
                        }
                    }
                }
            }
        )

        registerNetworkObserver()
    }

    /**
     * Starts MediaProjection screen-audio live translation via [TranslatorForegroundService].
     *
     * When [autoShowOverlay] is true and `Settings.canDrawOverlays` is granted, immediately opens
     * the floating subtitle overlay (restoring all persisted position, size, font, opacity,
     * display mode, fixed-font, and lock/touch-passthrough settings) so the caller can yield
     * directly to the shared target app without manual intervention.
     *
     * @return `true` if projection started AND the floating overlay is now visible; `false` if
     * startup failed or overlay permission was not granted (in-app subtitles still run when started).
     */
    fun startWithProjection(
        resultCode: Int,
        data: Intent,
        autoShowOverlay: Boolean = true
    ): Boolean {
        if (!hasRecordAudioPermission()) {
            publishErrorState("缺少录音权限（单应用内部音频采集需要授予 RECORD_AUDIO 权限）")
            return false
        }
        val cfg = _config.value
        val endpointErr = validateEndpointConfig(cfg)
        if (endpointErr != null) {
            publishErrorState(endpointErr)
            return false
        }

        val targetPkg = cfg.targetAppPackage.trim()
        val targetUid = resolveTargetAppUid(targetPkg)
        if (targetPkg.isEmpty() || targetUid == null) {
            publishErrorState("请先选择一个要翻译的目标应用")
            return false
        }
        val targetLabel = cfg.targetAppLabel.ifBlank {
            MediaContextListenerService.resolveFriendlyAppLabel(appContext, targetPkg)
        }

        if (cfg.audioSourceMode != AudioSourceMode.SCREEN_AUDIO) {
            updateConfig { it.copy(audioSourceMode = AudioSourceMode.SCREEN_AUDIO) }
        }

        _uiState.update { state ->
            state.copy(
                isRunning = true,
                isPaused = false,
                statusKind = SessionStatusKind.CONNECTING,
                statusMessage = "正在启动 $targetLabel 单应用音频采集...",
                errorMessage = null,
                audioSourceMode = AudioSourceMode.SCREEN_AUDIO,
                zeroAudioWarning = false
            )
        }
        syncOverlayAndNotification()

        try {
            TranslatorForegroundService.startForProjection(
                context = appContext,
                resultCode = resultCode,
                projectionData = data,
                targetUid = targetUid,
                targetPackage = targetPkg
            )
        } catch (t: Throwable) {
            publishErrorState("启动前台服务失败：${t.message ?: t.javaClass.simpleName}")
            return false
        }

        if (autoShowOverlay && overlayController.canDrawOverlays()) {
            return setOverlayVisible(true)
        }
        return false
    }

    fun startMicrophone() {
        if (!hasRecordAudioPermission()) {
            publishErrorState("缺少麦克风权限，请先授予 RECORD_AUDIO 权限")
            return
        }
        val cfg = _config.value
        val endpointErr = validateEndpointConfig(cfg)
        if (endpointErr != null) {
            publishErrorState(endpointErr)
            return
        }

        if (cfg.audioSourceMode != AudioSourceMode.MICROPHONE) {
            updateConfig { it.copy(audioSourceMode = AudioSourceMode.MICROPHONE) }
        }

        val alreadyConnected = geminiClient.isActive && geminiClient.activeSessionId > 0
        _uiState.update { state ->
            state.copy(
                isRunning = true,
                isPaused = false,
                statusKind = if (alreadyConnected) SessionStatusKind.CONNECTED else SessionStatusKind.CONNECTING,
                statusMessage = if (alreadyConnected) "已切换至麦克风实时翻译" else "正在启动麦克风采集...",
                errorMessage = null,
                audioSourceMode = AudioSourceMode.MICROPHONE,
                zeroAudioWarning = false
            )
        }
        syncOverlayAndNotification()

        try {
            TranslatorForegroundService.startForMicrophone(appContext)
        } catch (t: Throwable) {
            publishErrorState("启动麦克风前台服务失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun stopSession() {
        stopSessionInternal(stopForegroundService = true, statusMessage = "已停止")
    }

    fun togglePause() {
        val current = _uiState.value
        if (!current.isRunning) return
        setPaused(!current.isPaused)
    }

    fun setPaused(paused: Boolean) {
        synchronized(sessionLock) {
            val current = _uiState.value
            if (!current.isRunning || current.isPaused == paused) return

            audioCaptureManager.setPaused(paused)
            geminiClient.setAudioPaused(paused)

            if (paused) {
                subtitleMerger.commitCurrentLine(
                    force = false,
                    reason = "paused",
                    displayMode = _config.value.displayMode
                )
                _uiState.update { state ->
                    state.copy(
                        isPaused = true,
                        statusKind = SessionStatusKind.PAUSED,
                        statusMessage = "已暂停翻译",
                        audioLevel = 0f,
                        zeroAudioWarning = false
                    )
                }
            } else {
                val hasActiveSession = geminiClient.activeSessionId > 0
                _uiState.update { state ->
                    state.copy(
                        isPaused = false,
                        statusKind = if (hasActiveSession) SessionStatusKind.CONNECTED else SessionStatusKind.CONNECTING,
                        statusMessage = if (hasActiveSession) "实时翻译中" else "正在恢复连接..."
                    )
                }
            }
        }
        syncOverlayAndNotification()
    }

    fun reconnectSession() {
        synchronized(sessionLock) {
            if (!_uiState.value.isRunning) return
            subtitleMerger.commitCurrentLine(
                force = true,
                reason = "manual-reconnect",
                displayMode = _config.value.displayMode
            )
            _uiState.update { state ->
                state.copy(
                    statusKind = SessionStatusKind.CONNECTING,
                    statusMessage = "正在重新连接...",
                    errorMessage = null,
                    reconnectAttempt = 0
                )
            }
            geminiClient.reconnect("manual-restart")
        }
        syncOverlayAndNotification()
    }

    fun setOverlayVisible(visible: Boolean): Boolean {
        return if (visible) {
            val shown = overlayController.show(_config.value, _uiState.value)
            _uiState.update { it.copy(overlayVisible = shown) }
            TranslatorForegroundService.refreshNotification(_uiState.value)
            shown
        } else {
            overlayController.hide()
            _uiState.update { it.copy(overlayVisible = false) }
            TranslatorForegroundService.refreshNotification(_uiState.value)
            false
        }
    }

    fun setOverlayLocked(locked: Boolean) {
        updateConfig { it.copy(overlayLocked = locked) }
    }

    fun toggleOverlayLocked() {
        val next = !_config.value.overlayLocked
        setOverlayLocked(next)
    }

    fun resetOverlayLayout() {
        updateConfig { it.resetOverlayLayout() }
    }

    fun updateConfig(transform: (AppConfig) -> AppConfig): AppConfig {
        val updated = synchronized(configLock) {
            val saved = configRepository.update(sync = false) { prev ->
                val next = transform(prev)
                if (!prev.scaleFontWithResize && next.scaleFontWithResize) {
                    next.copy(
                        overlayAnchorWidthDp = next.overlayWidthDp,
                        overlayAnchorHeightDp = next.overlayHeightDp,
                        overlayAnchorFontSp = next.fontSizeSp
                    )
                } else {
                    next
                }
            }
            _config.value = saved
            saved
        }

        subtitleMerger.updateDisplayMode(updated.displayMode)
        subtitleMerger.updateSourceLang(updated.sourceLang)
        contextFusionEngine.setTargetAppPackage(updated.targetAppPackage)

        val fusion = contextFusionEngine.resolve(updated)
        val selection = computeActiveSelection(updated, fusion.effectivePageContext)
        _uiState.update { state ->
            state.copy(
                overlayLocked = updated.overlayLocked,
                audioSourceMode = if (state.isRunning) state.audioSourceMode else updated.audioSourceMode,
                activeSelection = selection,
                detectedContext = fusion.effectivePageContext,
                contextSource = fusion.primarySource,
                contextSourceLabel = fusion.sourceLabel,
                detectedAppLabel = fusion.activeAppLabel
            )
        }

        overlayController.updateConfig(updated)
        TranslatorForegroundService.refreshNotification(_uiState.value)

        // Seamless standby rotation when mode/glossary/packs/context/languages/model/targetApp change while running.
        geminiClient.updateConfig(updated, fusion.effectivePageContext)
        return updated
    }

    fun resolveTargetAppUid(packageName: String): Int? {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || pkg == appContext.packageName) return null
        return runCatching {
            val uid = appContext.packageManager.getApplicationInfo(pkg, 0).uid
            if (uid > 0) uid else null
        }.getOrNull()
    }

    /**
     * Merges currently active media/voice apps at the top with all installed launcher apps
     * (`ACTION_MAIN` / `CATEGORY_LAUNCHER`, excluding our own package), with resolved UIDs.
     */
    fun getInstalledTargetApps(): List<TargetAppInfo> {
        val ownPkg = appContext.packageName
        val activeInfos = buildActiveMediaAppInfos()
        val seenPackages = HashSet<String>(activeInfos.size + 64)
        val result = ArrayList<TargetAppInfo>(activeInfos.size + 64)

        for (info in activeInfos) {
            if (seenPackages.add(info.packageName)) {
                result.add(info)
            }
        }

        val pm = appContext.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolvedActivities = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }
        }.getOrDefault(emptyList())

        val installedOthers = ArrayList<TargetAppInfo>(resolvedActivities.size)
        for (ri in resolvedActivities) {
            val pkg = ri.activityInfo?.packageName?.trim().orEmpty()
            if (pkg.isEmpty() || pkg == ownPkg) continue
            if (!seenPackages.add(pkg)) continue
            val uid = resolveTargetAppUid(pkg) ?: continue
            val label = MediaContextListenerService.resolveFriendlyAppLabel(appContext, pkg)
                .ifBlank { ri.loadLabel(pm)?.toString()?.trim().orEmpty() }
                .ifBlank { pkg }
            installedOthers.add(
                TargetAppInfo(
                    packageName = pkg,
                    appLabel = label,
                    uid = uid,
                    isPlayingNow = false,
                    mediaTitle = ""
                )
            )
        }

        // Ensure currently selected target app remains selectable even if not a launcher activity.
        val currentPkg = _config.value.targetAppPackage.trim()
        if (currentPkg.isNotEmpty() && currentPkg != ownPkg && seenPackages.add(currentPkg)) {
            resolveTargetAppUid(currentPkg)?.let { uid ->
                val label = _config.value.targetAppLabel.ifBlank {
                    MediaContextListenerService.resolveFriendlyAppLabel(appContext, currentPkg)
                }
                installedOthers.add(
                    TargetAppInfo(
                        packageName = currentPkg,
                        appLabel = label,
                        uid = uid,
                        isPlayingNow = false,
                        mediaTitle = ""
                    )
                )
            }
        }

        installedOthers.sortBy { it.appLabel.lowercase() }
        result.addAll(installedOthers)
        return result
    }

    /**
     * Persists the selected single target app, immediately refreshes strict single-app L1 context
     * & dynamic glossary matching, triggers seamless standby rotation if running in ENHANCED mode,
     * and attempts live UID audio retargeting if currently capturing `SCREEN_AUDIO`.
     *
     * @return `true` if live audio retargeted or session is not in `SCREEN_AUDIO`; `false` if OS
     * rejected reusing the live projection and UI should re-request screen-capture consent.
     */
    fun selectTargetApp(packageName: String, appLabel: String): Boolean {
        val pkg = packageName.trim()
        val uid = resolveTargetAppUid(pkg) ?: return false
        val cleanLabel = appLabel.trim().ifEmpty {
            MediaContextListenerService.resolveFriendlyAppLabel(appContext, pkg)
        }

        updateConfig { cfg ->
            cfg.copy(
                targetAppPackage = pkg,
                targetAppLabel = cleanLabel
            )
        }

        val state = _uiState.value
        if (state.isRunning && state.audioSourceMode == AudioSourceMode.SCREEN_AUDIO) {
            val retargeted = audioCaptureManager.retargetAudioUid(uid)
            if (retargeted) {
                _uiState.update { current ->
                    current.copy(
                        statusMessage = "已切换单应用音频 · $cleanLabel",
                        zeroAudioWarning = false
                    )
                }
                syncOverlayAndNotification()
                return true
            }
            stopSessionInternal(
                stopForegroundService = true,
                statusMessage = "请重新授权以切换至 $cleanLabel"
            )
            return false
        }
        return true
    }

    /**
     * Launches or brings the selected target app to the foreground without resetting its current screen.
     */
    fun launchTargetApp(packageName: String): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || pkg == appContext.packageName) return false
        val launchIntent = runCatching {
            appContext.packageManager.getLaunchIntentForPackage(pkg)
        }.getOrNull() ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            appContext.startActivity(launchIntent)
            true
        }.getOrDefault(false)
    }

    fun clearHistory() {
        synchronized(transcriptFeedLock) {
            lastFedCommittedEntryId = 0L
        }
        contextFusionEngine.resetTranscriptBuffer()
        subtitleMerger.clear()
        refreshFusedContext(triggerRotationIfRunning = true)
    }

    suspend fun testConnection(overrideConfig: AppConfig? = null): TestConnectionResult {
        val target = ConfigRepository.sanitizeConfig(overrideConfig ?: _config.value)
        val effectiveCtx = contextFusionEngine.resolve(target).effectivePageContext
        return withContext(Dispatchers.IO) {
            geminiClient.testConnection(
                cfg = target,
                glossaryEngineOverride = glossaryEngine,
                pageCtx = effectiveCtx
            )
        }
    }

    fun getDynamicSelection(overrideConfig: AppConfig? = null): DynamicGlossarySelection {
        val target = overrideConfig ?: _config.value
        val effectiveCtx = contextFusionEngine.resolve(target).effectivePageContext
        return glossaryEngine.selectDynamicGlossary(target, effectiveCtx)
    }

    fun getContextFusionState(overrideConfig: AppConfig? = null): ContextFusionState {
        val target = overrideConfig ?: _config.value
        return contextFusionEngine.resolve(target)
    }

    fun handleSharedContext(subject: String?, text: String?): Boolean {
        val parsed = contextFusionEngine.applyShareIntent(subject, text)
        if (parsed == null || parsed.isEmpty()) {
            return false
        }
        refreshFusedContext(triggerRotationIfRunning = true)
        return true
    }

    fun clearAutoContext() {
        contextFusionEngine.clearAutoContexts()
        refreshFusedContext(triggerRotationIfRunning = true)
    }

    fun refreshSystemContextNow() {
        runCatching { MediaContextListenerService.requestImmediateRefresh(appContext) }
        refreshFusedContext(triggerRotationIfRunning = false)
    }

    fun isNotificationContextGranted(): Boolean {
        return MediaContextListenerService.isPermissionGranted(appContext)
    }

    fun importGlossaryText(rawContent: String, fileName: String = ""): ImportedGlossaryResult {
        return GlossaryEngine.parseImportedGlossaryText(rawContent, fileName)
    }

    fun exportGlossaryTxt(overrideConfig: AppConfig? = null): String {
        val target = overrideConfig ?: _config.value
        return GlossaryEngine.exportGlossaryTxt(target.customGlossary)
    }

    fun exportGlossaryJson(overrideConfig: AppConfig? = null): String {
        val target = overrideConfig ?: _config.value
        return GlossaryEngine.exportGlossaryJson(
            rawGlossary = target.customGlossary,
            enabledPresetPacks = target.enabledPresetPacks
        )
    }

    fun openMainApp(requestScreenCapture: Boolean = false) {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_REQUEST_SCREEN_CAPTURE, requestScreenCapture)
        }
        runCatching {
            appContext.startActivity(intent)
        }
    }

    // --- Internal hooks called by TranslatorForegroundService & MediaContextListenerService ---

    internal fun onActiveMediaSessionsUpdated(snapshots: List<CapturedContextSnapshot>) {
        latestActiveMediaSnapshots = snapshots
        val nonEmpty = snapshots.filterNot { it.isEmpty() }
        val changed = contextFusionEngine.updateMediaSnapshots(nonEmpty)
        val activeApps = buildActiveMediaAppInfos()
        _uiState.update { state ->
            if (state.activeMediaApps == activeApps) state else state.copy(activeMediaApps = activeApps)
        }
        if (changed) {
            refreshFusedContext(triggerRotationIfRunning = true)
        }
    }

    internal fun onActiveVoiceNotificationsUpdated(snapshots: List<CapturedContextSnapshot>) {
        latestActiveVoiceSnapshots = snapshots
        val changed = contextFusionEngine.updateNotificationSnapshots(snapshots)
        val activeApps = buildActiveMediaAppInfos()
        _uiState.update { state ->
            if (state.activeMediaApps == activeApps) state else state.copy(activeMediaApps = activeApps)
        }
        if (changed) {
            refreshFusedContext(triggerRotationIfRunning = true)
        }
    }

    internal fun onForegroundServiceStartedForProjection(
        resultCode: Int,
        projectionData: Intent,
        targetUid: Int
    ) {
        synchronized(sessionLock) {
            val started = audioCaptureManager.startScreenAudio(
                resultCode = resultCode,
                projectionData = projectionData,
                targetAppUid = targetUid
            )
            if (!started) {
                geminiClient.stop(manual = false)
                subtitleMerger.stopSilenceWatcher()
                TranslatorForegroundService.stopService(appContext)
                return
            }
            val cfg = _config.value
            val effectiveCtx = contextFusionEngine.resolve(cfg).effectivePageContext
            subtitleMerger.updateDisplayMode(cfg.displayMode)
            subtitleMerger.updateSourceLang(cfg.sourceLang)
            subtitleMerger.startSilenceWatcher()
            geminiClient.setAudioPaused(false)
            geminiClient.start(cfg, effectiveCtx)
        }
        refreshSystemContextNow()
        syncOverlayAndNotification()
    }

    internal fun onForegroundServiceStartedForMicrophone() {
        synchronized(sessionLock) {
            val started = audioCaptureManager.startMicrophone()
            if (!started) {
                geminiClient.stop(manual = false)
                subtitleMerger.stopSilenceWatcher()
                TranslatorForegroundService.stopService(appContext)
                return
            }
            val cfg = _config.value
            val effectiveCtx = contextFusionEngine.resolve(cfg).effectivePageContext
            subtitleMerger.updateDisplayMode(cfg.displayMode)
            subtitleMerger.updateSourceLang(cfg.sourceLang)
            subtitleMerger.startSilenceWatcher()
            geminiClient.setAudioPaused(false)
            geminiClient.start(cfg, effectiveCtx)
        }
        refreshSystemContextNow()
        syncOverlayAndNotification()
    }

    internal fun onForegroundServiceError(message: String) {
        stopSessionInternal(stopForegroundService = false, statusMessage = message, errorMessage = message)
    }

    internal fun stopSessionFromService() {
        stopSessionInternal(stopForegroundService = false, statusMessage = "已停止")
    }

    internal fun onForegroundServiceDestroyed() {
        if (_uiState.value.isRunning || audioCaptureManager.isCapturing || geminiClient.isActive) {
            stopSessionInternal(stopForegroundService = false, statusMessage = "已停止")
        }
    }

    internal fun onConfigurationChanged() {
        overlayController.onConfigurationChanged()
    }

    // --- Private helpers ---

    private fun stopSessionInternal(
        stopForegroundService: Boolean,
        statusMessage: String,
        errorMessage: String? = null
    ) {
        synchronized(sessionLock) {
            audioCaptureManager.stop()
            subtitleMerger.stopSilenceWatcher()
            subtitleMerger.commitCurrentLine(
                force = true,
                reason = "session-stop",
                displayMode = _config.value.displayMode
            )
            geminiClient.stop(manual = errorMessage == null)
            contextFusionEngine.resetTranscriptBuffer()

            _uiState.update { state ->
                state.copy(
                    isRunning = false,
                    isPaused = false,
                    statusKind = if (errorMessage != null) SessionStatusKind.ERROR else SessionStatusKind.IDLE,
                    statusMessage = statusMessage,
                    errorMessage = errorMessage,
                    audioLevel = 0f,
                    zeroAudioWarning = false,
                    activeSessionNumber = 0,
                    reconnectAttempt = 0
                )
            }
        }

        if (stopForegroundService) {
            TranslatorForegroundService.stopService(appContext)
        }
        refreshFusedContext(triggerRotationIfRunning = false)
        syncOverlayAndNotification()
    }

    private fun handleClientStatusChanged(
        kind: SessionStatusKind,
        message: String,
        activeSessionNumber: Int,
        reconnectAttempt: Int,
        errorMessage: String?
    ) {
        _uiState.update { state ->
            val effectiveKind = if (state.isPaused && kind == SessionStatusKind.CONNECTED) {
                SessionStatusKind.PAUSED
            } else {
                kind
            }
            val effectiveMsg = if (state.isPaused && kind == SessionStatusKind.CONNECTED) {
                "已暂停翻译"
            } else {
                message
            }
            val runningNow = when (effectiveKind) {
                SessionStatusKind.IDLE, SessionStatusKind.ERROR -> false
                else -> state.isRunning
            }
            state.copy(
                isRunning = runningNow,
                statusKind = effectiveKind,
                statusMessage = effectiveMsg,
                errorMessage = errorMessage,
                activeSessionNumber = activeSessionNumber,
                reconnectAttempt = reconnectAttempt
            )
        }
        syncOverlayAndNotification()
    }

    private fun handleTerminalFailure(errorMessage: String) {
        stopSessionInternal(
            stopForegroundService = true,
            statusMessage = errorMessage,
            errorMessage = errorMessage
        )
    }

    private fun handleProjectionStoppedBySystem() {
        stopSessionInternal(
            stopForegroundService = true,
            statusMessage = "屏幕音频投射已停止"
        )
    }

    private fun handleCaptureFailure(message: String) {
        stopSessionInternal(
            stopForegroundService = true,
            statusMessage = message,
            errorMessage = message
        )
    }

    private fun applySubtitleSnapshot(snap: SubtitleMerger.Snapshot) {
        _uiState.update { state ->
            state.copy(
                entries = snap.entries,
                streamingEntry = snap.streamingEntry,
                detectedSourceLang = snap.detectedSourceLang
            )
        }
        overlayController.updateUiState(_uiState.value)

        val cfg = _config.value
        val running = _uiState.value.isRunning && !_uiState.value.isPaused
        if (running && cfg.translationMode == TranslationMode.ENHANCED && cfg.enableTranscriptAutoMatch) {
            var l3Changed = false
            synchronized(transcriptFeedLock) {
                for (entry in snap.entries) {
                    if (entry.id > lastFedCommittedEntryId) {
                        lastFedCommittedEntryId = entry.id
                        if (contextFusionEngine.onTranscriptChunk(
                                original = entry.original,
                                translation = entry.translation,
                                glossaryEngine = glossaryEngine
                            )
                        ) {
                            l3Changed = true
                        }
                    }
                }
            }
            if (l3Changed) {
                refreshFusedContext(triggerRotationIfRunning = true)
            }
        } else {
            // Advance watermark when L3 is disabled/inactive so enabling later does not ingest stale history.
            val latestId = snap.entries.lastOrNull()?.id ?: 0L
            if (latestId > lastFedCommittedEntryId) {
                synchronized(transcriptFeedLock) {
                    if (latestId > lastFedCommittedEntryId) {
                        lastFedCommittedEntryId = latestId
                    }
                }
            }
        }
    }

    private fun refreshFusedContext(triggerRotationIfRunning: Boolean) {
        val cfg = _config.value
        val fusion = contextFusionEngine.resolve(cfg)
        val selection = computeActiveSelection(cfg, fusion.effectivePageContext)

        _uiState.update { state ->
            state.copy(
                detectedContext = fusion.effectivePageContext,
                contextSource = fusion.primarySource,
                contextSourceLabel = fusion.sourceLabel,
                detectedAppLabel = fusion.activeAppLabel,
                activeSelection = selection
            )
        }

        if (triggerRotationIfRunning &&
            _uiState.value.isRunning &&
            cfg.translationMode == TranslationMode.ENHANCED
        ) {
            geminiClient.updateConfig(cfg, fusion.effectivePageContext)
        }
    }

    private fun buildActiveMediaAppInfos(): List<TargetAppInfo> {
        val ownPkg = appContext.packageName
        val merged = LinkedHashMap<String, TargetAppInfo>()

        for (snap in latestActiveMediaSnapshots) {
            val pkg = snap.packageName.trim()
            if (pkg.isEmpty() || pkg == ownPkg) continue
            val uid = resolveTargetAppUid(pkg) ?: continue
            val label = snap.appLabel.ifBlank {
                MediaContextListenerService.resolveFriendlyAppLabel(appContext, pkg)
            }
            merged[pkg] = TargetAppInfo(
                packageName = pkg,
                appLabel = label,
                uid = uid,
                isPlayingNow = snap.isMediaPlaying,
                mediaTitle = snap.title
            )
        }

        for (snap in latestActiveVoiceSnapshots) {
            val pkg = snap.packageName.trim()
            if (pkg.isEmpty() || pkg == ownPkg || pkg in merged) continue
            val uid = resolveTargetAppUid(pkg) ?: continue
            val label = snap.appLabel.ifBlank {
                MediaContextListenerService.resolveFriendlyAppLabel(appContext, pkg)
            }
            merged[pkg] = TargetAppInfo(
                packageName = pkg,
                appLabel = label,
                uid = uid,
                isPlayingNow = snap.isMediaPlaying,
                mediaTitle = snap.title
            )
        }

        return merged.values.sortedWith(
            compareByDescending<TargetAppInfo> { it.isPlayingNow }
                .thenByDescending { it.mediaTitle.isNotBlank() }
                .thenBy { it.appLabel.lowercase() }
        )
    }

    private fun bootstrapSystemContext() {
        runCatching { MediaContextListenerService.requestImmediateRefresh(appContext) }
    }

    private fun publishErrorState(message: String) {
        _uiState.update { state ->
            state.copy(
                isRunning = false,
                isPaused = false,
                statusKind = SessionStatusKind.ERROR,
                statusMessage = message,
                errorMessage = message,
                audioLevel = 0f,
                zeroAudioWarning = false
            )
        }
        syncOverlayAndNotification()
    }

    private fun syncOverlayAndNotification() {
        val snap = _uiState.value
        overlayController.updateUiState(snap)
        TranslatorForegroundService.refreshNotification(snap)
    }

    private fun computeActiveSelection(
        cfg: AppConfig,
        pageCtx: PageContext = contextFusionEngine.resolve(cfg).effectivePageContext
    ): DynamicGlossarySelection {
        return if (cfg.translationMode == TranslationMode.ENHANCED) {
            glossaryEngine.selectDynamicGlossary(cfg, pageCtx)
        } else {
            DynamicGlossarySelection.EMPTY
        }
    }

    private fun validateEndpointConfig(cfg: AppConfig): String? {
        val cleanHost = GeminiLiveProtocol.cleanInputString(cfg.apiHost)
        val cleanKey = GeminiLiveProtocol.cleanInputString(cfg.apiKey)
        val isOfficial = GeminiLiveProtocol.isOfficialApiHost(cleanHost)
        if (!isOfficial && !GeminiLiveProtocol.isValidApiHost(cleanHost)) {
            return "请先在设置中填写有效的自定义代理节点域名"
        }
        if (isOfficial && cleanKey.isEmpty()) {
            return "直连 Google 官方 API 需要先在设置中填写 API Key"
        }
        return null
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun registerNetworkObserver() {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching {
            val activeNet = cm.activeNetwork
            val caps = activeNet?.let { cm.getNetworkCapabilities(it) }
            val hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            if (activeNet != null && !hasInternet) {
                geminiClient.setNetworkOffline(true)
            }
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    geminiClient.setNetworkOffline(false)
                }

                override fun onLost(network: Network) {
                    val stillOnline = cm.activeNetwork != null
                    geminiClient.setNetworkOffline(!stillOnline)
                }
            })
        }
    }

    companion object {
        const val EXTRA_REQUEST_SCREEN_CAPTURE: String =
            "com.geminilive.translator.extra.REQUEST_SCREEN_CAPTURE"

        @Volatile
        private var instance: TranslatorRuntime? = null

        fun getInstance(context: Context): TranslatorRuntime {
            val existing = instance
            if (existing != null) return existing
            var created: TranslatorRuntime? = null
            val resolved = synchronized(this) {
                instance ?: TranslatorRuntime(context.applicationContext).also {
                    instance = it
                    created = it
                }
            }
            created?.bootstrapSystemContext()
            return resolved
        }
    }
}
