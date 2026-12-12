package com.geminilive.translator.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.geminilive.translator.BuildConfig
import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.ContextFusionState
import com.geminilive.translator.model.DEFAULT_MODEL
import com.geminilive.translator.model.DynamicGlossarySelection
import com.geminilive.translator.model.GEMINI_3_5_LIVE_TRANSLATE_MODEL
import com.geminilive.translator.model.GlossaryDatabase
import com.geminilive.translator.model.MAX_FONT_SIZE_SP
import com.geminilive.translator.model.MAX_OVERLAY_OPACITY
import com.geminilive.translator.model.MIN_FONT_SIZE_SP
import com.geminilive.translator.model.MIN_OVERLAY_OPACITY
import com.geminilive.translator.model.OFFICIAL_HOST
import com.geminilive.translator.model.SUPPORTED_SOURCE_LANGS
import com.geminilive.translator.model.SUPPORTED_TARGET_LANGS
import com.geminilive.translator.model.TranslationMode
import com.geminilive.translator.model.TranslatorUiState
import com.geminilive.translator.ui.ConnectionTestUiState
import com.geminilive.translator.ui.ContextPermissionState
import com.geminilive.translator.ui.TranslatorViewModel
import com.geminilive.translator.ui.components.GlossarySection
import com.geminilive.translator.ui.icons.AppVectors
import com.geminilive.translator.ui.theme.TranslatorColors
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val CUSTOM_MODEL_OPTION = "__custom__"

@Composable
fun SettingsScreen(
    config: AppConfig,
    uiState: TranslatorUiState,
    glossaryDb: GlossaryDatabase,
    contextPermissions: ContextPermissionState,
    connectionTestState: ConnectionTestUiState,
    glossaryActionMessage: String?,
    snackbarHostState: SnackbarHostState,
    computeDynamicSelection: (AppConfig) -> DynamicGlossarySelection,
    computeContextFusion: (AppConfig) -> ContextFusionState,
    countCustomEntries: (String) -> Int,
    onBack: () -> Unit,
    onUpdateApiHost: (String) -> Unit,
    onUpdateApiKey: (String) -> Unit,
    onUpdateModel: (String) -> Unit,
    onTestConnection: (AppConfig) -> Unit,
    onUpdateSourceLang: (String) -> Unit,
    onUpdateTargetLang: (String) -> Unit,
    onUpdateTranslationMode: (TranslationMode) -> Unit,
    onUpdateManualContext: (String) -> Unit,
    onUpdateEnableMediaSessionContext: (Boolean) -> Unit,
    onOpenNotificationListenerSettings: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit,
    onClearAutoContext: () -> Unit,
    onRefreshAutoContext: () -> Unit,
    onTogglePresetPack: (String) -> Unit,
    onUpdateCustomGlossary: (String) -> Unit,
    onImportGlossary: () -> Unit,
    onExportGlossaryTxt: (AppConfig) -> Unit,
    onExportGlossaryJson: (AppConfig) -> Unit,
    onUpdateFontSizeSp: (Float) -> Unit,
    onUpdateFixedFontResizeOnly: (Boolean) -> Unit,
    onUpdateLockTouchPassthrough: (Boolean) -> Unit,
    onUpdateOverlayOpacity: (Float) -> Unit,
    onResetOverlayLayout: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Draft states for text inputs so typing is smooth and does not trigger
    // redundant WebSocket rotations on every keystroke.
    var useCustomProxy by remember {
        mutableStateOf(!TranslatorViewModel.isOfficialApiHost(config.apiHost))
    }
    var hostDraft by remember { mutableStateOf(config.apiHost) }
    var lastCustomHost by remember {
        mutableStateOf(if (!TranslatorViewModel.isOfficialApiHost(config.apiHost)) config.apiHost else "")
    }
    var keyDraft by remember { mutableStateOf(config.apiKey) }
    var showApiKey by remember { mutableStateOf(false) }

    val initialIsCustomModel =
        config.model != DEFAULT_MODEL && config.model != GEMINI_3_5_LIVE_TRANSLATE_MODEL
    var useCustomModel by remember { mutableStateOf(initialIsCustomModel) }
    var customModelDraft by remember { mutableStateOf(if (initialIsCustomModel) config.model else "") }
    var selectedPresetModel by remember {
        mutableStateOf(
            if (config.model == GEMINI_3_5_LIVE_TRANSLATE_MODEL) {
                GEMINI_3_5_LIVE_TRANSLATE_MODEL
            } else {
                DEFAULT_MODEL
            }
        )
    }

    var manualContextDraft by remember { mutableStateOf(config.manualContext) }
    var customGlossaryDraft by remember { mutableStateOf(config.customGlossary) }

    // Sync external updates (e.g., SAF glossary import) back into local drafts
    LaunchedEffect(config.customGlossary) {
        if (config.customGlossary != customGlossaryDraft) {
            customGlossaryDraft = config.customGlossary
        }
    }
    LaunchedEffect(config.manualContext) {
        if (config.manualContext != manualContextDraft) {
            manualContextDraft = config.manualContext
        }
    }
    LaunchedEffect(config.apiHost) {
        if (useCustomProxy && hostDraft.isBlank()) {
            return@LaunchedEffect
        }
        if (config.apiHost != hostDraft) {
            hostDraft = config.apiHost
            val isCustom = !TranslatorViewModel.isOfficialApiHost(config.apiHost)
            useCustomProxy = isCustom
            if (isCustom && config.apiHost.isNotBlank()) {
                lastCustomHost = config.apiHost
            }
        }
    }
    LaunchedEffect(config.apiKey) {
        if (config.apiKey != keyDraft) {
            keyDraft = config.apiKey
        }
    }

    // Debounced commits
    LaunchedEffect(hostDraft, useCustomProxy) {
        val trimmedHost = hostDraft.trim()
        if (trimmedHost.isNotEmpty() && trimmedHost != config.apiHost) {
            delay(400)
            onUpdateApiHost(trimmedHost)
        }
    }
    LaunchedEffect(keyDraft) {
        if (keyDraft != config.apiKey) {
            delay(400)
            onUpdateApiKey(keyDraft)
        }
    }
    LaunchedEffect(useCustomModel, selectedPresetModel, customModelDraft) {
        val targetModel = if (useCustomModel) customModelDraft.trim() else selectedPresetModel
        if (targetModel.isNotEmpty() && targetModel != config.model) {
            delay(400)
            onUpdateModel(targetModel)
        }
    }
    LaunchedEffect(manualContextDraft) {
        if (manualContextDraft != config.manualContext) {
            delay(450)
            onUpdateManualContext(manualContextDraft)
        }
    }
    LaunchedEffect(customGlossaryDraft) {
        if (customGlossaryDraft != config.customGlossary) {
            delay(450)
            onUpdateCustomGlossary(customGlossaryDraft)
        }
    }

    val effectiveConfig = remember(
        config,
        useCustomProxy,
        hostDraft,
        keyDraft,
        useCustomModel,
        customModelDraft,
        manualContextDraft,
        customGlossaryDraft
    ) {
        val resolvedHost = if (useCustomProxy) {
            hostDraft.trim()
        } else {
            hostDraft.trim().ifEmpty { OFFICIAL_HOST }
        }
        val resolvedModel = if (useCustomModel) {
            customModelDraft.trim().ifEmpty { DEFAULT_MODEL }
        } else {
            selectedPresetModel
        }
        config.copy(
            apiHost = resolvedHost,
            apiKey = keyDraft.trim(),
            model = resolvedModel,
            manualContext = manualContextDraft,
            customGlossary = customGlossaryDraft
        )
    }

    val latestEffectiveConfig by rememberUpdatedState(effectiveConfig)
    val latestPersistedConfig by rememberUpdatedState(config)

    fun flushPendingDrafts() {
        val eff = latestEffectiveConfig
        val persisted = latestPersistedConfig
        if (eff.apiHost.isNotBlank() && eff.apiHost != persisted.apiHost) {
            onUpdateApiHost(eff.apiHost)
        }
        if (eff.apiKey != persisted.apiKey) onUpdateApiKey(eff.apiKey)
        if (eff.model != persisted.model) onUpdateModel(eff.model)
        if (eff.manualContext != persisted.manualContext) onUpdateManualContext(eff.manualContext)
        if (eff.customGlossary != persisted.customGlossary) onUpdateCustomGlossary(eff.customGlossary)
    }

    DisposableEffect(Unit) {
        onDispose { flushPendingDrafts() }
    }

    BackHandler {
        flushPendingDrafts()
        onBack()
    }

    LaunchedEffect(Unit) {
        onRefreshAutoContext()
    }

    val liveContextFusion = remember(
        effectiveConfig.translationMode,
        effectiveConfig.targetAppPackage,
        effectiveConfig.manualContext,
        effectiveConfig.enableMediaSessionContext,
        uiState.detectedContext,
        uiState.contextSource,
        uiState.contextSourceLabel,
        uiState.detectedAppLabel
    ) {
        computeContextFusion(effectiveConfig)
    }

    val liveSelection = remember(
        effectiveConfig.translationMode,
        effectiveConfig.targetAppPackage,
        effectiveConfig.manualContext,
        effectiveConfig.enabledPresetPacks,
        effectiveConfig.customGlossary,
        effectiveConfig.enableMediaSessionContext,
        uiState.detectedContext,
        uiState.contextSource,
        uiState.activeSelection
    ) {
        computeDynamicSelection(effectiveConfig)
    }

    val customEntryCount = remember(customGlossaryDraft) {
        countCustomEntries(customGlossaryDraft)
    }

    val isOfficialHost = !useCustomProxy

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = TranslatorColors.Background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            Surface(
                color = TranslatorColors.BackgroundElevated,
                tonalElevation = 0.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                flushPendingDrafts()
                                onBack()
                            }
                        ) {
                            Icon(
                                imageVector = AppVectors.Back,
                                contentDescription = "返回",
                                tint = TranslatorColors.TextPrimary,
                                modifier = Modifier.size(21.dp)
                            )
                        }

                        Text(
                            text = "同传与悬浮窗设置",
                            style = MaterialTheme.typography.titleMedium,
                            color = TranslatorColors.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )

                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = TranslatorColors.SkyAccentDim,
                            border = BorderStroke(1.dp, TranslatorColors.BorderSky),
                            modifier = Modifier.padding(end = 10.dp)
                        ) {
                            Text(
                                text = "v${BuildConfig.VERSION_NAME}",
                                style = MaterialTheme.typography.labelSmall,
                                color = TranslatorColors.SkyAccent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    HorizontalDivider(color = TranslatorColors.BorderSubtle, thickness = 1.dp)
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. API Connection section
            SettingsSectionCard(
                title = "API 节点连接",
                icon = AppVectors.Globe
            ) {
                // Official / Custom Proxy segmented chips
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    EndpointChip(
                        label = "官方接口",
                        icon = AppVectors.Globe,
                        selected = isOfficialHost,
                        onClick = {
                            if (useCustomProxy && hostDraft.isNotBlank() && !TranslatorViewModel.isOfficialApiHost(hostDraft)) {
                                lastCustomHost = hostDraft.trim()
                            }
                            useCustomProxy = false
                            hostDraft = OFFICIAL_HOST
                            onUpdateApiHost(OFFICIAL_HOST)
                        },
                        modifier = Modifier.weight(1f)
                    )
                    EndpointChip(
                        label = "自定义代理",
                        icon = AppVectors.Bolt,
                        selected = useCustomProxy,
                        onClick = {
                            if (!useCustomProxy) {
                                useCustomProxy = true
                                hostDraft = lastCustomHost
                                if (lastCustomHost.isNotBlank()) {
                                    onUpdateApiHost(lastCustomHost)
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                // API Host field
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "API 节点地址 (Host / Endpoint)",
                            style = MaterialTheme.typography.labelLarge,
                            color = TranslatorColors.TextSecondary
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isOfficialHost) TranslatorColors.EmeraldAccentDim else TranslatorColors.AmberWarningDim,
                            border = BorderStroke(
                                1.dp,
                                if (isOfficialHost) TranslatorColors.BorderEmerald else TranslatorColors.BorderAmber
                            )
                        ) {
                            Text(
                                text = if (isOfficialHost) "Google 官方" else "自定义代理",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isOfficialHost) TranslatorColors.EmeraldTextSoft else TranslatorColors.AmberTextSoft,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    OutlinedTextField(
                        value = hostDraft,
                        onValueChange = { value ->
                            hostDraft = value
                            val trimmed = value.trim()
                            if (trimmed.isNotEmpty()) {
                                val official = TranslatorViewModel.isOfficialApiHost(trimmed)
                                useCustomProxy = !official
                                if (!official) {
                                    lastCustomHost = trimmed
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = if (useCustomProxy) "https://your-proxy.example.com" else OFFICIAL_HOST,
                                style = MaterialTheme.typography.bodySmall,
                                color = TranslatorColors.TextSubtle
                            )
                        },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = TranslatorColors.TextPrimary),
                        shape = RoundedCornerShape(10.dp),
                        colors = settingsTextFieldColors()
                    )
                }

                // API Key field with eye toggle
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "API Key",
                        style = MaterialTheme.typography.labelLarge,
                        color = TranslatorColors.TextSecondary
                    )
                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = if (showApiKey) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        placeholder = {
                            Text(
                                text = "AIzaSy... (官方接口必填，免密代理可留空)",
                                style = MaterialTheme.typography.bodySmall,
                                color = TranslatorColors.TextSubtle
                            )
                        },
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    imageVector = if (showApiKey) AppVectors.EyeOff else AppVectors.Eye,
                                    contentDescription = if (showApiKey) "隐藏 API Key" else "显示 API Key",
                                    tint = TranslatorColors.TextMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = TranslatorColors.TextPrimary),
                        shape = RoundedCornerShape(10.dp),
                        colors = settingsTextFieldColors()
                    )
                    Text(
                        text = "直连官方 API 必须填写 Key；使用自建免密中继代理时可留空。",
                        style = MaterialTheme.typography.labelSmall,
                        color = TranslatorColors.TextSubtle
                    )
                }

                // Model selector
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "同传模型 (Model)",
                        style = MaterialTheme.typography.labelLarge,
                        color = TranslatorColors.TextSecondary
                    )
                    val modelOptions = remember {
                        listOf(
                            DEFAULT_MODEL to "$DEFAULT_MODEL (推荐)",
                            GEMINI_3_5_LIVE_TRANSLATE_MODEL to "$GEMINI_3_5_LIVE_TRANSLATE_MODEL (兼容旧版)",
                            CUSTOM_MODEL_OPTION to "自定义模型名称..."
                        )
                    }
                    DarkDropdownSelector(
                        selectedValue = if (useCustomModel) CUSTOM_MODEL_OPTION else selectedPresetModel,
                        options = modelOptions,
                        onSelect = { selected ->
                            if (selected == CUSTOM_MODEL_OPTION) {
                                useCustomModel = true
                                if (customModelDraft.isBlank()) {
                                    customModelDraft = DEFAULT_MODEL
                                }
                            } else {
                                useCustomModel = false
                                selectedPresetModel = selected
                                onUpdateModel(selected)
                            }
                        }
                    )

                    if (useCustomModel) {
                        OutlinedTextField(
                            value = customModelDraft,
                            onValueChange = { customModelDraft = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            placeholder = {
                                Text(
                                    text = DEFAULT_MODEL,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TranslatorColors.TextSubtle
                                )
                            },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = TranslatorColors.TextPrimary),
                            shape = RoundedCornerShape(10.dp),
                            colors = settingsTextFieldColors()
                        )
                    }
                }

                // Test Connection button + live result
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = {
                            flushPendingDrafts()
                            onTestConnection(effectiveConfig)
                        },
                        enabled = !connectionTestState.isTesting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, TranslatorColors.BorderSky),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = TranslatorColors.SkyAccentDim,
                            contentColor = TranslatorColors.SkyAccent
                        )
                    ) {
                        if (connectionTestState.isTesting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = TranslatorColors.SkyAccent
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("正在握手测试...", style = MaterialTheme.typography.labelLarge)
                        } else {
                            Icon(
                                imageVector = AppVectors.Plug,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(7.dp))
                            Text("测试节点连接", style = MaterialTheme.typography.labelLarge)
                        }
                    }

                    val testRes = connectionTestState.result
                    if (testRes != null) {
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = if (testRes.success) TranslatorColors.EmeraldAccentDim else TranslatorColors.ErrorRedDim,
                            border = BorderStroke(
                                1.dp,
                                if (testRes.success) TranslatorColors.BorderEmerald else TranslatorColors.BorderError
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Icon(
                                    imageVector = if (testRes.success) AppVectors.CheckCircle else AppVectors.ErrorCircle,
                                    contentDescription = null,
                                    tint = if (testRes.success) TranslatorColors.EmeraldAccent else TranslatorColors.ErrorRed,
                                    modifier = Modifier
                                        .padding(top = 1.dp)
                                        .size(15.dp)
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = buildString {
                                            append(testRes.message)
                                            if (testRes.success && testRes.latencyMs > 0L) {
                                                append(" (${testRes.latencyMs}ms)")
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (testRes.success) {
                                            TranslatorColors.EmeraldTextSoft
                                        } else {
                                            TranslatorColors.ErrorTextSoft
                                        }
                                    )
                                    if (testRes.details.isNotBlank()) {
                                        Text(
                                            text = testRes.details,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TranslatorColors.TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. Language section
            SettingsSectionCard(
                title = "识别与目标语言",
                icon = AppVectors.Subtitles
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = "识别源语言",
                            style = MaterialTheme.typography.labelLarge,
                            color = TranslatorColors.TextSecondary
                        )
                        DarkDropdownSelector(
                            selectedValue = config.sourceLang,
                            options = SUPPORTED_SOURCE_LANGS.map { it to it },
                            onSelect = onUpdateSourceLang
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = "目标语言",
                            style = MaterialTheme.typography.labelLarge,
                            color = TranslatorColors.TextSecondary
                        )
                        DarkDropdownSelector(
                            selectedValue = config.targetLang,
                            options = SUPPORTED_TARGET_LANGS.map { it to it },
                            onSelect = onUpdateTargetLang
                        )
                    }
                }
            }

            // 3. Translation Mode & Dynamic Glossary section
            SettingsSectionCard(
                title = "同传增强与动态术语库",
                icon = AppVectors.Sparkle
            ) {
                GlossarySection(
                    config = effectiveConfig,
                    glossaryDb = glossaryDb,
                    selection = liveSelection,
                    contextFusion = liveContextFusion,
                    contextPermissions = contextPermissions,
                    customEntryCount = customEntryCount,
                    glossaryActionMessage = glossaryActionMessage,
                    onTranslationModeChange = onUpdateTranslationMode,
                    onManualContextChange = { manualContextDraft = it },
                    onEnableMediaSessionContextChange = onUpdateEnableMediaSessionContext,
                    onOpenNotificationListenerSettings = onOpenNotificationListenerSettings,
                    onOpenAppDetailsSettings = onOpenAppDetailsSettings,
                    onClearAutoContext = onClearAutoContext,
                    onRefreshAutoContext = onRefreshAutoContext,
                    onTogglePresetPack = onTogglePresetPack,
                    onCustomGlossaryChange = { customGlossaryDraft = it },
                    onImportGlossary = onImportGlossary,
                    onExportGlossaryTxt = {
                        flushPendingDrafts()
                        onExportGlossaryTxt(effectiveConfig)
                    },
                    onExportGlossaryJson = {
                        flushPendingDrafts()
                        onExportGlossaryJson(effectiveConfig)
                    }
                )
            }

            // 4. Floating Overlay Appearance & Interaction section
            SettingsSectionCard(
                title = "悬浮窗外观与交互",
                icon = AppVectors.Tune
            ) {
                // Font Size slider (12sp..34sp, directly resets baseline)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "译文字号（调整将重置缩放基准）",
                            style = MaterialTheme.typography.labelLarge,
                            color = TranslatorColors.TextSecondary
                        )
                        Text(
                            text = "${config.fontSizeSp.roundToInt()}sp",
                            style = MaterialTheme.typography.labelLarge,
                            color = TranslatorColors.SkyAccent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Slider(
                        value = config.fontSizeSp.coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP),
                        onValueChange = { value ->
                            val rounded = value.roundToInt().toFloat()
                            if (rounded != config.fontSizeSp) {
                                onUpdateFontSizeSp(rounded)
                            }
                        },
                        valueRange = MIN_FONT_SIZE_SP..MAX_FONT_SIZE_SP,
                        steps = (MAX_FONT_SIZE_SP - MIN_FONT_SIZE_SP).toInt() - 1,
                        colors = SliderDefaults.colors(
                            thumbColor = TranslatorColors.SkyAccent,
                            activeTrackColor = TranslatorColors.SkyAccent,
                            inactiveTrackColor = TranslatorColors.InputSurface
                        )
                    )
                }

                // Background opacity slider (15%..100%)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "悬浮窗背景不透明度",
                            style = MaterialTheme.typography.labelLarge,
                            color = TranslatorColors.TextSecondary
                        )
                        Text(
                            text = "${(config.overlayOpacity * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelLarge,
                            color = TranslatorColors.SkyAccent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Slider(
                        value = config.overlayOpacity.coerceIn(MIN_OVERLAY_OPACITY, MAX_OVERLAY_OPACITY),
                        onValueChange = { value ->
                            val rounded = (value * 100f).roundToInt() / 100f
                            if (rounded != config.overlayOpacity) {
                                onUpdateOverlayOpacity(rounded)
                            }
                        },
                        valueRange = MIN_OVERLAY_OPACITY..MAX_OVERLAY_OPACITY,
                        colors = SliderDefaults.colors(
                            thumbColor = TranslatorColors.SkyAccent,
                            activeTrackColor = TranslatorColors.SkyAccent,
                            inactiveTrackColor = TranslatorColors.InputSurface
                        )
                    )
                }

                HorizontalDivider(color = TranslatorColors.BorderSubtle, thickness = 1.dp)

                // Fixed-font resize only toggle (inverse of scaleFontWithResize)
                val fixedFontOnly = !config.scaleFontWithResize
                SettingsToggleRow(
                    title = "仅缩放框体（固定字号）",
                    subtitle = "开启后拖拽悬浮窗四角仅改变框体大小，保持当前字号固定不变；关闭时字号随框体等比缩放。",
                    checked = fixedFontOnly,
                    onCheckedChange = onUpdateFixedFontResizeOnly
                )

                // Lock touch passthrough toggle
                SettingsToggleRow(
                    title = "锁定后开启触摸穿透",
                    subtitle = "锁定悬浮窗后字幕区域自动穿透点击，可直接操作底层视频或游戏，右上角解锁图标保持可点击。",
                    checked = config.lockTouchPassthrough,
                    onCheckedChange = onUpdateLockTouchPassthrough
                )

                OutlinedButton(
                    onClick = onResetOverlayLayout,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, TranslatorColors.BorderSubtle),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = TranslatorColors.InputSurface,
                        contentColor = TranslatorColors.TextSecondary
                    )
                ) {
                    Icon(
                        imageVector = AppVectors.Reset,
                        contentDescription = null,
                        tint = TranslatorColors.SkyAccent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                    Text(
                        text = "重置悬浮窗尺寸与位置",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = TranslatorColors.CardSurface,
        border = BorderStroke(1.dp, TranslatorColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = TranslatorColors.SkyAccent,
                    modifier = Modifier.size(17.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = TranslatorColors.TextPrimary
                )
            }
            content()
        }
    }
}

@Composable
private fun EndpointChip(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) TranslatorColors.SkyAccentDim else TranslatorColors.InputSurface,
        border = BorderStroke(
            1.dp,
            if (selected) TranslatorColors.BorderSky else TranslatorColors.BorderSubtle
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) TranslatorColors.SkyAccent else TranslatorColors.TextMuted,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) TranslatorColors.SkyAccent else TranslatorColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DarkDropdownSelector(
    selectedValue: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == selectedValue }?.second ?: selectedValue

    Box(modifier = modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable { expanded = true },
            shape = RoundedCornerShape(10.dp),
            color = TranslatorColors.InputSurface,
            border = BorderStroke(
                1.dp,
                if (expanded) TranslatorColors.SkyAccent else TranslatorColors.BorderSubtle
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = selectedLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = TranslatorColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = AppVectors.ChevronDown,
                    contentDescription = null,
                    tint = if (expanded) TranslatorColors.SkyAccent else TranslatorColors.TextMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier
                .background(TranslatorColors.BackgroundElevated)
        ) {
            options.forEach { (value, label) ->
                val isSelected = value == selectedValue
                DropdownMenuItem(
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isSelected) TranslatorColors.SkyAccent else TranslatorColors.TextSecondary,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.weight(1f)
                            )
                            if (isSelected) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Icon(
                                    imageVector = AppVectors.Check,
                                    contentDescription = null,
                                    tint = TranslatorColors.SkyAccent,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(value)
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = TranslatorColors.TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = TranslatorColors.TextMuted
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = TranslatorColors.TextPrimary,
                checkedTrackColor = TranslatorColors.SkyAccent,
                uncheckedThumbColor = TranslatorColors.TextMuted,
                uncheckedTrackColor = TranslatorColors.InputSurface
            )
        )
    }
}

@Composable
private fun settingsTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = TranslatorColors.InputSurface,
    unfocusedContainerColor = TranslatorColors.InputSurface,
    focusedBorderColor = TranslatorColors.SkyAccent,
    unfocusedBorderColor = TranslatorColors.BorderSubtle,
    cursorColor = TranslatorColors.SkyAccent,
    focusedTextColor = TranslatorColors.TextPrimary,
    unfocusedTextColor = TranslatorColors.TextPrimary
)
