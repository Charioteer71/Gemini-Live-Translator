package com.geminilive.translator.ui

import android.Manifest
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.geminilive.translator.data.TranscriptExporter
import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.AudioSourceMode
import com.geminilive.translator.model.ContextFusionState
import com.geminilive.translator.model.DEFAULT_MODEL
import com.geminilive.translator.model.DisplayMode
import com.geminilive.translator.model.DynamicGlossarySelection
import com.geminilive.translator.model.GlossaryDatabase
import com.geminilive.translator.model.MAX_CUSTOM_GLOSSARY_ENTRIES
import com.geminilive.translator.model.MAX_FONT_SIZE_SP
import com.geminilive.translator.model.MAX_OVERLAY_OPACITY
import com.geminilive.translator.model.MIN_FONT_SIZE_SP
import com.geminilive.translator.model.MIN_OVERLAY_OPACITY
import com.geminilive.translator.model.OFFICIAL_HOST
import com.geminilive.translator.model.SubtitleEntry
import com.geminilive.translator.model.TargetAppInfo
import com.geminilive.translator.model.TestConnectionResult
import com.geminilive.translator.model.TranslationMode
import com.geminilive.translator.model.TranslatorUiState
import com.geminilive.translator.service.TranslatorRuntime
import com.geminilive.translator.ui.components.PermissionHealth
import com.geminilive.translator.ui.util.PermissionNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URI
import java.nio.charset.StandardCharsets

data class ConnectionTestUiState(
    val isTesting: Boolean = false,
    val result: TestConnectionResult? = null
)

data class UiSnackbarEvent(
    val message: String,
    val actionLabel: String? = null,
    val openOverlaySettingsOnAction: Boolean = false
)

data class ContextPermissionState(
    val hasNotificationContextPermission: Boolean = false,
    val isHyperOsOrMiui: Boolean = false
)

class TranslatorViewModel(application: Application) : AndroidViewModel(application) {

    private val runtime: TranslatorRuntime = TranslatorRuntime.getInstance(application)

    val config: StateFlow<AppConfig> = runtime.config
    val uiState: StateFlow<TranslatorUiState> = runtime.uiState
    val glossaryDb: GlossaryDatabase = runtime.glossaryDb

    private val _permissionHealth = MutableStateFlow(readPermissionHealth(application))
    val permissionHealth: StateFlow<PermissionHealth> = _permissionHealth.asStateFlow()

    private val isHyperOsOrMiuiDevice: Boolean =
        PermissionNavigator.isHyperOsOrMiuiDevice(application)

    private var pendingAutoEnableMediaOnGrant: Boolean = false

    private val _contextPermissionState = MutableStateFlow(readContextPermissionState())
    val contextPermissionState: StateFlow<ContextPermissionState> = _contextPermissionState.asStateFlow()

    private val _installedTargetApps = MutableStateFlow<List<TargetAppInfo>>(emptyList())
    val installedTargetApps: StateFlow<List<TargetAppInfo>> = _installedTargetApps.asStateFlow()

    private val _isLoadingTargetApps = MutableStateFlow(false)
    val isLoadingTargetApps: StateFlow<Boolean> = _isLoadingTargetApps.asStateFlow()

    private val _connectionTestState = MutableStateFlow(ConnectionTestUiState())
    val connectionTestState: StateFlow<ConnectionTestUiState> = _connectionTestState.asStateFlow()

    private val _glossaryActionMessage = MutableStateFlow<String?>(null)
    val glossaryActionMessage: StateFlow<String?> = _glossaryActionMessage.asStateFlow()

    private val _snackbarMessages = MutableSharedFlow<UiSnackbarEvent>(extraBufferCapacity = 8)
    val snackbarMessages: SharedFlow<UiSnackbarEvent> = _snackbarMessages.asSharedFlow()

    val dynamicSelectionPreview: StateFlow<DynamicGlossarySelection> = config
        .map { cfg -> runtime.getDynamicSelection(cfg) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = runtime.getDynamicSelection(config.value)
        )

    fun markPendingAutoEnableMedia() {
        pendingAutoEnableMediaOnGrant = true
    }

    fun refreshPermissions() {
        _permissionHealth.value = readPermissionHealth(getApplication())
        val prev = _contextPermissionState.value
        val next = readContextPermissionState()
        _contextPermissionState.value = next

        val shouldEnableMedia = next.hasNotificationContextPermission &&
            (pendingAutoEnableMediaOnGrant || !prev.hasNotificationContextPermission)
        if (next.hasNotificationContextPermission) {
            pendingAutoEnableMediaOnGrant = false
            if (shouldEnableMedia && !config.value.enableMediaSessionContext) {
                runtime.updateConfig { it.copy(enableMediaSessionContext = true) }
            }
        }

        runtime.refreshSystemContextNow()
    }

    fun refreshSystemContextNow() {
        _contextPermissionState.value = readContextPermissionState()
        runtime.refreshSystemContextNow()
    }

    fun loadInstalledTargetApps() {
        runtime.refreshSystemContextNow()
        viewModelScope.launch {
            _isLoadingTargetApps.value = true
            val list = withContext(Dispatchers.IO) {
                runCatching { runtime.getInstalledTargetApps() }.getOrDefault(emptyList())
            }
            _installedTargetApps.value = list
            _isLoadingTargetApps.value = false
        }
    }

    fun selectTargetApp(packageName: String, appLabel: String): Boolean {
        return runtime.selectTargetApp(packageName, appLabel)
    }

    fun resolveTargetAppUid(packageName: String): Int? {
        return runtime.resolveTargetAppUid(packageName)
    }

    fun launchTargetApp(packageName: String = config.value.targetAppPackage): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return false
        return runtime.launchTargetApp(pkg)
    }

    fun getDynamicSelectionPreview(overrideConfig: AppConfig): DynamicGlossarySelection {
        return runtime.getDynamicSelection(overrideConfig)
    }

    fun getContextFusionStatePreview(overrideConfig: AppConfig): ContextFusionState {
        return runtime.getContextFusionState(overrideConfig)
    }

    fun handleSharedContext(subject: String?, text: String?): Boolean {
        val imported = runtime.handleSharedContext(subject, text)
        if (imported) {
            val currentCfg = config.value
            val switchedToEnhanced = currentCfg.translationMode != TranslationMode.ENHANCED
            if (switchedToEnhanced) {
                runtime.updateConfig { cfg ->
                    cfg.copy(
                        translationMode = TranslationMode.ENHANCED,
                        autoPresetGlossary = true
                    )
                }
            }
            val titlePreview = uiState.value.detectedContext.title
                .ifBlank { uiState.value.detectedContext.description }
                .take(36)
            val suffix = if (switchedToEnhanced) "（已开启语境增强）" else ""
            val msg = if (titlePreview.isNotBlank()) {
                "已导入分享语境：$titlePreview$suffix"
            } else {
                "已导入分享语境$suffix"
            }
            emitSnackbar(msg)
        } else {
            emitSnackbar("未从分享内容中识别到有效语境文本")
        }
        return imported
    }

    fun clearAutoContext() {
        runtime.clearAutoContext()
        emitSnackbar("已清除自动检测语境")
    }

    private fun readContextPermissionState(): ContextPermissionState {
        return ContextPermissionState(
            hasNotificationContextPermission = runtime.isNotificationContextGranted(),
            isHyperOsOrMiui = isHyperOsOrMiuiDevice
        )
    }

    fun countCustomGlossaryEntries(rawGlossary: String): Int {
        if (rawGlossary.isBlank()) return 0
        val seen = HashSet<String>()
        var count = 0
        for (rawLine in rawGlossary.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            if (count >= MAX_CUSTOM_GLOSSARY_ENTRIES) break
            val cleaned = rawLine.trim()
            if (cleaned.isEmpty() || cleaned.startsWith("#") || cleaned.startsWith("//")) continue
            val eqIdx = cleaned.indexOfFirst { it == '=' || it == '＝' }
            val source = if (eqIdx >= 0) cleaned.substring(0, eqIdx).trim() else cleaned
            if (source.isEmpty()) continue
            val key = source.lowercase()
            if (seen.add(key)) {
                count++
            }
        }
        return count
    }

    fun validateConfigForSession(cfg: AppConfig = config.value): String? {
        val host = cfg.apiHost.trim()
        if (host.isEmpty()) {
            return "请先在设置中填写 API 节点地址"
        }
        if (isOfficialApiHost(host) && cfg.apiKey.trim().isEmpty()) {
            return "直连 Google 官方接口需先在设置中填写 API Key"
        }
        return null
    }

    // --- Session & Overlay controls ---

    fun startWithProjection(resultCode: Int, data: Intent): Boolean {
        runtime.startWithProjection(resultCode, data)
        refreshPermissions()
        val state = runtime.uiState.value
        return state.isRunning && state.errorMessage.isNullOrBlank()
    }

    fun startMicrophone() {
        runtime.startMicrophone()
    }

    fun stopSession() {
        runtime.stopSession()
    }

    fun togglePause() {
        runtime.togglePause()
    }

    fun reconnectSession() {
        runtime.reconnectSession()
        emitSnackbar("正在重新连接翻译会话...")
    }

    fun setOverlayVisible(visible: Boolean): Boolean {
        val ok = runtime.setOverlayVisible(visible)
        refreshPermissions()
        return ok
    }

    fun setOverlayLocked(locked: Boolean) {
        runtime.setOverlayLocked(locked)
    }

    fun toggleOverlayLocked() {
        runtime.toggleOverlayLocked()
    }

    fun resetOverlayLayout() {
        runtime.resetOverlayLayout()
        emitSnackbar("已重置悬浮窗尺寸与位置")
    }

    fun clearHistory() {
        runtime.clearHistory()
        emitSnackbar("已清空历史字幕记录")
    }

    // --- Config mutations ---

    fun updateApiHost(host: String) {
        runtime.updateConfig { it.copy(apiHost = host) }
    }

    fun updateApiKey(key: String) {
        runtime.updateConfig { it.copy(apiKey = key) }
    }

    fun updateModel(model: String) {
        val normalized = model.trim().ifEmpty { DEFAULT_MODEL }
        runtime.updateConfig { it.copy(model = normalized) }
    }

    fun updateSourceLang(lang: String) {
        runtime.updateConfig { it.copy(sourceLang = lang) }
    }

    fun updateTargetLang(lang: String) {
        runtime.updateConfig { it.copy(targetLang = lang) }
    }

    fun updateDisplayMode(mode: DisplayMode) {
        runtime.updateConfig { it.copy(displayMode = mode) }
    }

    fun updateAudioSourceMode(mode: AudioSourceMode) {
        runtime.updateConfig { it.copy(audioSourceMode = mode) }
    }

    fun updateTranslationMode(mode: TranslationMode) {
        runtime.updateConfig { it.copy(translationMode = mode) }
    }

    fun updateManualContext(contextText: String) {
        runtime.updateConfig { it.copy(manualContext = contextText) }
    }

    fun updateAutoPresetGlossary(enabled: Boolean) {
        runtime.updateConfig { it.copy(autoPresetGlossary = enabled) }
    }

    fun updateEnableMediaSessionContext(enabled: Boolean) {
        runtime.updateConfig { it.copy(enableMediaSessionContext = enabled) }
        if (enabled) {
            refreshSystemContextNow()
        }
    }

    fun updateEnableTranscriptAutoMatch(enabled: Boolean) {
        runtime.updateConfig { it.copy(enableTranscriptAutoMatch = enabled) }
    }

    fun togglePresetPack(packId: String) {
        runtime.updateConfig { current ->
            val next = if (packId in current.enabledPresetPacks) {
                current.enabledPresetPacks.filterNot { it == packId }
            } else {
                current.enabledPresetPacks + packId
            }
            current.copy(enabledPresetPacks = next)
        }
    }

    fun updateCustomGlossary(rawText: String) {
        runtime.updateConfig { it.copy(customGlossary = rawText) }
    }

    fun updateFontSizeSp(sizeSp: Float) {
        val clamped = sizeSp.coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
        runtime.updateConfig { current ->
            current.copy(
                fontSizeSp = clamped,
                overlayAnchorFontSp = clamped,
                overlayAnchorWidthDp = current.overlayWidthDp,
                overlayAnchorHeightDp = current.overlayHeightDp
            )
        }
    }

    fun updateFixedFontResizeOnly(fixedOnly: Boolean) {
        runtime.updateConfig { it.copy(scaleFontWithResize = !fixedOnly) }
    }

    fun updateLockTouchPassthrough(enabled: Boolean) {
        runtime.updateConfig { it.copy(lockTouchPassthrough = enabled) }
    }

    fun updateOverlayOpacity(opacity: Float) {
        val clamped = opacity.coerceIn(MIN_OVERLAY_OPACITY, MAX_OVERLAY_OPACITY)
        runtime.updateConfig { it.copy(overlayOpacity = clamped) }
    }

    // --- Connection Self-Test ---

    fun testConnection(overrideConfig: AppConfig? = null) {
        if (_connectionTestState.value.isTesting) return
        val targetConfig = overrideConfig ?: config.value
        val trimmedHost = targetConfig.apiHost.trim()
        if (!isValidApiHost(trimmedHost)) {
            _connectionTestState.value = ConnectionTestUiState(
                isTesting = false,
                result = TestConnectionResult(
                    success = false,
                    message = "请先填写有效的自定义代理节点地址",
                    details = "请输入完整域名或协议地址，例如：https://your-proxy.example.com"
                )
            )
            return
        }
        _connectionTestState.value = ConnectionTestUiState(isTesting = true, result = null)
        viewModelScope.launch {
            val result = try {
                runtime.testConnection(targetConfig)
            } catch (t: Throwable) {
                TestConnectionResult(
                    success = false,
                    message = "连接测试异常：${t.message ?: "未知错误"}"
                )
            }
            _connectionTestState.value = ConnectionTestUiState(
                isTesting = false,
                result = result
            )
        }
    }

    // --- Clipboard & Transcript Export ---

    fun copySingleEntry(entry: SubtitleEntry) {
        val formatted = TranscriptExporter.formatSingleEntry(entry, config.value.displayMode)
        if (formatted.isBlank()) {
            emitSnackbar("该条记录为空")
            return
        }
        copyToClipboard("Gemini Live 字幕", formatted)
        emitSnackbar("已复制该条字幕")
    }

    fun copyAllEntries() {
        val all = collectExportableEntries()
        if (all.isEmpty()) {
            emitSnackbar("暂无可复制的字幕记录")
            return
        }
        val text = TranscriptExporter.formatAllForClipboard(all, config.value.displayMode)
        if (text.isBlank()) {
            emitSnackbar("暂无可复制的字幕记录")
            return
        }
        copyToClipboard("Gemini Live 完整记录", text)
        emitSnackbar("已复制全部 ${all.size} 条字幕记录")
    }

    fun hasExportableTranscript(): Boolean = collectExportableEntries().isNotEmpty()

    fun buildTranscriptExportFileName(extension: String): String {
        return TranscriptExporter.buildExportFileName(extension)
    }

    fun exportTranscriptTxtToUri(uri: Uri) {
        val all = collectExportableEntries()
        if (all.isEmpty()) {
            emitSnackbar("暂无可导出的字幕记录")
            return
        }
        val content = TranscriptExporter.exportTxt(all, config.value.displayMode)
        writeUtf8ToUri(
            uri = uri,
            content = content,
            successMessage = "已导出 TXT 记录（共 ${all.size} 条）"
        )
    }

    fun exportTranscriptSrtToUri(uri: Uri) {
        val all = collectExportableEntries()
        if (all.isEmpty()) {
            emitSnackbar("暂无可导出的字幕记录")
            return
        }
        val content = TranscriptExporter.exportSrt(all, config.value.displayMode)
        writeUtf8ToUri(
            uri = uri,
            content = content,
            successMessage = "已导出 SRT 字幕文件（共 ${all.size} 条）"
        )
    }

    // --- Custom Glossary SAF Import / Export ---

    fun importGlossaryFromUri(uri: Uri) {
        viewModelScope.launch {
            try {
                val (fileName, rawContent) = withContext(Dispatchers.IO) {
                    readTextAndNameFromUri(uri)
                }
                val parsed = runtime.importGlossaryText(rawContent, fileName)
                runtime.updateConfig { current ->
                    current.copy(
                        customGlossary = parsed.normalizedText,
                        enabledPresetPacks = parsed.enabledPresetPacks ?: current.enabledPresetPacks
                    )
                }
                val packNote = parsed.enabledPresetPacks?.let { packs ->
                    "，并同步已选词库包 ${packs.size} 个"
                }.orEmpty()
                val msg = "已导入 ${parsed.entries.size} 条自定义术语$packNote"
                _glossaryActionMessage.value = msg
                emitSnackbar(msg)
            } catch (t: Throwable) {
                val err = "导入词库失败：${t.message ?: "请检查文件格式"}"
                _glossaryActionMessage.value = err
                emitSnackbar(err)
            }
        }
    }

    fun exportGlossaryTxtToUri(uri: Uri, overrideConfig: AppConfig? = null) {
        val content = runtime.exportGlossaryTxt(overrideConfig ?: config.value)
        writeUtf8ToUri(
            uri = uri,
            content = content,
            successMessage = "已导出 TXT 自定义术语表",
            updateGlossaryHint = true
        )
    }

    fun exportGlossaryJsonToUri(uri: Uri, overrideConfig: AppConfig? = null) {
        val content = runtime.exportGlossaryJson(overrideConfig ?: config.value)
        writeUtf8ToUri(
            uri = uri,
            content = content,
            successMessage = "已导出 JSON 词库配置",
            updateGlossaryHint = true
        )
    }

    fun emitSnackbar(
        message: String,
        actionLabel: String? = null,
        openOverlaySettingsOnAction: Boolean = false
    ) {
        _snackbarMessages.tryEmit(
            UiSnackbarEvent(
                message = message,
                actionLabel = actionLabel,
                openOverlaySettingsOnAction = openOverlaySettingsOnAction
            )
        )
    }

    // --- Internal helpers ---

    private fun collectExportableEntries(): List<SubtitleEntry> {
        val state = uiState.value
        val list = ArrayList<SubtitleEntry>(state.entries.size + 1)
        list.addAll(state.entries)
        state.streamingEntry?.let { streaming ->
            if (streaming.original.isNotBlank() || streaming.translation.isNotBlank()) {
                list.add(streaming)
            }
        }
        return list
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getApplication<Application>().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun writeUtf8ToUri(
        uri: Uri,
        content: String,
        successMessage: String,
        updateGlossaryHint: Boolean = false
    ) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    resolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(content.toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    } ?: error("无法写入目标文件")
                }
                if (updateGlossaryHint) {
                    _glossaryActionMessage.value = successMessage
                }
                emitSnackbar(successMessage)
            } catch (t: Throwable) {
                val err = "导出失败：${t.message ?: "无法写入文件"}"
                if (updateGlossaryHint) {
                    _glossaryActionMessage.value = err
                }
                emitSnackbar(err)
            }
        }
    }

    private fun readTextAndNameFromUri(uri: Uri): Pair<String, String> {
        val resolver = getApplication<Application>().contentResolver
        var fileName = ""
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    fileName = cursor.getString(idx).orEmpty()
                }
            }
        }
        val text = resolver.openInputStream(uri)?.use { stream ->
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).readText()
        } ?: error("无法读取所选文件")
        return fileName to text
    }

    companion object {
        private val PROTO_PREFIX_REGEX = Regex("^(https?|wss?)://", RegexOption.IGNORE_CASE)

        fun isValidApiHost(rawHost: String): Boolean {
            val cleaned = rawHost.trim()
            if (cleaned.isEmpty()) return false
            val withoutProto = PROTO_PREFIX_REGEX.replace(cleaned, "")
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .trim()
            return withoutProto.isNotEmpty() && withoutProto.none { it.isWhitespace() }
        }

        fun isOfficialApiHost(rawHost: String): Boolean {
            val cleaned = rawHost.trim()
            if (cleaned.isEmpty()) return false
            val withScheme = if (cleaned.contains("://")) cleaned else "https://$cleaned"
            val host = runCatching { URI(withScheme).host }.getOrNull()
                ?: cleaned.removePrefix("https://")
                    .removePrefix("http://")
                    .removePrefix("wss://")
                    .removePrefix("ws://")
                    .substringBefore('/')
                    .substringBefore(':')
            return host.equals("generativelanguage.googleapis.com", ignoreCase = true)
        }

        fun readPermissionHealth(context: Context): PermissionHealth {
            val hasOverlay = Settings.canDrawOverlays(context)
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val requiresNotif = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            val hasNotif = if (requiresNotif) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            return PermissionHealth(
                hasOverlayPermission = hasOverlay,
                hasRecordAudioPermission = hasMic,
                hasNotificationPermission = hasNotif,
                requiresNotificationPermission = requiresNotif
            )
        }
    }
}
