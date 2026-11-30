package com.geminilive.translator.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.AudioSourceMode
import com.geminilive.translator.model.DisplayMode
import com.geminilive.translator.model.SessionStatusKind
import com.geminilive.translator.model.SubtitleEntry
import com.geminilive.translator.model.TranslationMode
import com.geminilive.translator.model.TranslatorUiState
import com.geminilive.translator.ui.components.AppIconBadge
import com.geminilive.translator.ui.components.PermissionBanner
import com.geminilive.translator.ui.components.PermissionHealth
import com.geminilive.translator.ui.icons.AppVectors
import com.geminilive.translator.ui.theme.TranslatorColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TranscriptScreen(
    config: AppConfig,
    uiState: TranslatorUiState,
    permissionHealth: PermissionHealth,
    configValidationError: String?,
    snackbarHostState: SnackbarHostState,
    onStartPrimary: () -> Unit,
    onTogglePause: () -> Unit,
    onStopSession: () -> Unit,
    onReconnect: () -> Unit,
    onSelectAudioSource: (AudioSourceMode) -> Unit,
    onSwitchToMicFromWarning: () -> Unit,
    onOpenTargetAppPicker: () -> Unit,
    onDisplayModeChange: (DisplayMode) -> Unit,
    onEnterFloatingMode: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onCopySingleEntry: (SubtitleEntry) -> Unit,
    onCopyAllEntries: () -> Unit,
    onExportTxt: () -> Unit,
    onExportSrt: () -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var showClearConfirm by remember { mutableStateOf(false) }

    val hasStreaming = uiState.streamingEntry != null &&
        (uiState.streamingEntry.original.isNotBlank() || uiState.streamingEntry.translation.isNotBlank())
    val totalItemCount = uiState.entries.size + if (hasStreaming) 1 else 0

    val isAtBottom by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val total = layout.totalItemsCount
            if (total <= 1) {
                true
            } else {
                val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= total - 2
            }
        }
    }

    var pinnedToBottom by remember { mutableStateOf(true) }

    LaunchedEffect(listState.isScrollInProgress, isAtBottom) {
        if (listState.isScrollInProgress) {
            pinnedToBottom = isAtBottom
        } else if (isAtBottom) {
            pinnedToBottom = true
        }
    }

    val lastEntryId = uiState.entries.lastOrNull()?.id ?: -1L
    val latestKey = remember(
        uiState.entries.size,
        lastEntryId,
        uiState.streamingEntry?.original,
        uiState.streamingEntry?.translation
    ) {
        Triple(
            lastEntryId,
            uiState.streamingEntry?.original?.length ?: 0,
            uiState.streamingEntry?.translation?.length ?: 0
        )
    }

    LaunchedEffect(latestKey, totalItemCount) {
        if (pinnedToBottom && totalItemCount > 0) {
            listState.scrollToItem(totalItemCount - 1)
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = TranslatorColors.CardSurface,
            titleContentColor = TranslatorColors.TextPrimary,
            textContentColor = TranslatorColors.TextSecondary,
            title = { Text("清空全部字幕记录？") },
            text = { Text("将清除当前会话中保存的 ${uiState.entries.size} 条历史记录，已导出的文件不受影响。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        onClearHistory()
                    }
                ) {
                    Text("确认清空", color = TranslatorColors.ErrorRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("取消", color = TranslatorColors.TextSecondary)
                }
            }
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = TranslatorColors.Background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TranscriptTopHeader(
                uiState = uiState,
                onEnterFloatingMode = onEnterFloatingMode,
                onOpenSettings = onOpenSettings
            )
        },
        bottomBar = {
            BottomContextActionStrip(
                config = config,
                uiState = uiState,
                hasContent = totalItemCount > 0,
                onCopyAll = onCopyAllEntries,
                onExportTxt = onExportTxt,
                onExportSrt = onExportSrt,
                onRequestClear = {
                    if (totalItemCount > 0) showClearConfirm = true
                },
                onOpenSettings = onOpenSettings
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Spacer(modifier = Modifier.height(2.dp))

            PermissionBanner(
                health = permissionHealth,
                onRequestOverlay = onRequestOverlayPermission,
                onRequestMic = onRequestMicPermission,
                onRequestNotification = onRequestNotificationPermission,
                onOpenAppSettings = onOpenAppSettings
            )

            QuickControlCard(
                config = config,
                uiState = uiState,
                onStartPrimary = onStartPrimary,
                onTogglePause = onTogglePause,
                onStopSession = onStopSession,
                onReconnect = onReconnect,
                onSelectAudioSource = onSelectAudioSource,
                onOpenTargetAppPicker = onOpenTargetAppPicker,
                onDisplayModeChange = onDisplayModeChange
            )

            // DRM zero-audio warning bar
            AnimatedVisibility(visible = uiState.zeroAudioWarning) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = TranslatorColors.AmberWarningDim,
                    border = BorderStroke(1.dp, TranslatorColors.BorderAmber),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = AppVectors.Warning,
                            contentDescription = null,
                            tint = TranslatorColors.AmberWarning,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "未检测到屏幕内录音频（可能受 DRM / 禁止录屏保护）",
                            style = MaterialTheme.typography.bodySmall,
                            color = TranslatorColors.AmberTextSoft,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = onSwitchToMicFromWarning,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, TranslatorColors.AmberWarning),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = TranslatorColors.CardSurface,
                                contentColor = TranslatorColors.AmberTextSoft
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Icon(
                                imageVector = AppVectors.Mic,
                                contentDescription = null,
                                tint = TranslatorColors.AmberWarning,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "切换麦克风",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }

            // Runtime error strip
            AnimatedVisibility(visible = !uiState.errorMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = TranslatorColors.ErrorRedDim,
                    border = BorderStroke(1.dp, TranslatorColors.BorderError),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = AppVectors.ErrorCircle,
                            contentDescription = null,
                            tint = TranslatorColors.ErrorRed,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = uiState.errorMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = TranslatorColors.ErrorTextSoft,
                            modifier = Modifier.weight(1f)
                        )
                        if (uiState.isRunning) {
                            TextButton(
                                onClick = onReconnect,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("重连", color = TranslatorColors.SkyAccent, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            // Full Bilingual Transcript Context List
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (totalItemCount == 0) {
                    EmptyTranscriptPlaceholder(
                        configValidationError = configValidationError,
                        isRunning = uiState.isRunning,
                        audioSourceMode = config.audioSourceMode,
                        onOpenSettings = onOpenSettings,
                        modifier = Modifier.align(Alignment.Center)
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 2.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(
                            items = uiState.entries,
                            key = { "entry_${it.id}" }
                        ) { entry ->
                            TranscriptEntryCard(
                                entry = entry,
                                displayMode = config.displayMode,
                                isStreaming = false,
                                onCopy = { onCopySingleEntry(entry) }
                            )
                        }

                        val liveStreamingEntry = if (hasStreaming) uiState.streamingEntry else null
                        if (liveStreamingEntry != null) {
                            item(key = "streaming_live_entry") {
                                TranscriptEntryCard(
                                    entry = liveStreamingEntry,
                                    displayMode = config.displayMode,
                                    isStreaming = true,
                                    onCopy = { onCopySingleEntry(liveStreamingEntry) }
                                )
                            }
                        }
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = !isAtBottom && totalItemCount > 2,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 6.dp, bottom = 10.dp)
                    ) {
                        Surface(
                            onClick = {
                                pinnedToBottom = true
                                scope.launch {
                                    if (totalItemCount > 0) {
                                        listState.animateScrollToItem(totalItemCount - 1)
                                    }
                                }
                            },
                            shape = RoundedCornerShape(999.dp),
                            color = TranslatorColors.PrimaryActionBlue,
                            border = BorderStroke(1.dp, TranslatorColors.SkyAccent.copy(alpha = 0.65f)),
                            shadowElevation = 6.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = AppVectors.ArrowDown,
                                    contentDescription = "回到最新",
                                    tint = TranslatorColors.TextPrimary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "回到最新",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = TranslatorColors.TextPrimary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TranscriptTopHeader(
    uiState: TranslatorUiState,
    onEnterFloatingMode: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val (pillBg, pillBorder, pillText, dotColor) = when (uiState.statusKind) {
        SessionStatusKind.CONNECTED -> StatusStyle(
            TranslatorColors.EmeraldAccentDim,
            TranslatorColors.BorderEmerald,
            TranslatorColors.EmeraldTextSoft,
            TranslatorColors.EmeraldAccent
        )
        SessionStatusKind.CONNECTING,
        SessionStatusKind.RECONNECTING,
        SessionStatusKind.ROTATING -> StatusStyle(
            TranslatorColors.AmberWarningDim,
            TranslatorColors.BorderAmber,
            TranslatorColors.AmberTextSoft,
            TranslatorColors.AmberWarning
        )
        SessionStatusKind.PAUSED -> StatusStyle(
            TranslatorColors.SkyAccentDim,
            TranslatorColors.BorderSky,
            TranslatorColors.SkyTextSoft,
            TranslatorColors.SkyAccent
        )
        SessionStatusKind.ERROR -> StatusStyle(
            TranslatorColors.ErrorRedDim,
            TranslatorColors.BorderError,
            TranslatorColors.ErrorTextSoft,
            TranslatorColors.ErrorRed
        )
        SessionStatusKind.IDLE -> StatusStyle(
            TranslatorColors.InputSurface,
            TranslatorColors.BorderSubtle,
            TranslatorColors.TextSecondary,
            TranslatorColors.TextSubtle
        )
    }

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
                    .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = TranslatorColors.SkyAccentDim,
                        border = BorderStroke(1.dp, TranslatorColors.BorderSky),
                        modifier = Modifier.size(30.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = AppVectors.Subtitles,
                                contentDescription = null,
                                tint = TranslatorColors.SkyAccent,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Gemini Live",
                            style = MaterialTheme.typography.titleMedium,
                            color = TranslatorColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = pillBg,
                                border = BorderStroke(1.dp, pillBorder)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(dotColor)
                                    )
                                    Text(
                                        text = uiState.statusMessage.ifBlank { "就绪" },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = pillText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            AudioLevelBars(
                                level = if (uiState.isRunning && !uiState.isPaused) uiState.audioLevel else 0f,
                                active = uiState.isRunning && !uiState.isPaused
                            )
                        }
                    }
                }

                // One-tap Desktop Floating button
                OutlinedButton(
                    onClick = onEnterFloatingMode,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(
                        1.dp,
                        if (uiState.overlayVisible) TranslatorColors.BorderEmerald else TranslatorColors.BorderSky
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (uiState.overlayVisible) {
                            TranslatorColors.EmeraldAccentDim
                        } else {
                            TranslatorColors.SkyAccentDim
                        },
                        contentColor = if (uiState.overlayVisible) {
                            TranslatorColors.EmeraldTextSoft
                        } else {
                            TranslatorColors.SkyAccent
                        }
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Icon(
                        imageVector = AppVectors.FloatingPip,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "桌面悬浮",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = AppVectors.Settings,
                        contentDescription = "设置",
                        tint = TranslatorColors.TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            HorizontalDivider(color = TranslatorColors.BorderSubtle, thickness = 1.dp)
        }
    }
}

private data class StatusStyle(
    val bg: Color,
    val border: Color,
    val text: Color,
    val dot: Color
)

@Composable
private fun AudioLevelBars(
    level: Float,
    active: Boolean
) {
    val animatedLevel by animateFloatAsState(
        targetValue = level.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 120),
        label = "audioLevel"
    )
    val thresholds = listOf(0.08f, 0.24f, 0.44f, 0.66f, 0.85f)
    val maxHeights = listOf(6.dp, 9.dp, 12.dp, 10.dp, 7.dp)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.height(14.dp)
    ) {
        thresholds.forEachIndexed { idx, threshold ->
            val lit = active && animatedLevel >= threshold
            val barColor = when {
                !active -> TranslatorColors.TextSubtle.copy(alpha = 0.28f)
                lit && idx >= 4 -> TranslatorColors.AmberWarning
                lit -> TranslatorColors.EmeraldAccent
                else -> TranslatorColors.TextSubtle.copy(alpha = 0.38f)
            }
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(maxHeights[idx])
                    .clip(RoundedCornerShape(999.dp))
                    .background(barColor)
            )
        }
    }
}

@Composable
private fun QuickControlCard(
    config: AppConfig,
    uiState: TranslatorUiState,
    onStartPrimary: () -> Unit,
    onTogglePause: () -> Unit,
    onStopSession: () -> Unit,
    onReconnect: () -> Unit,
    onSelectAudioSource: (AudioSourceMode) -> Unit,
    onOpenTargetAppPicker: () -> Unit,
    onDisplayModeChange: (DisplayMode) -> Unit
) {
    val activeSource = if (uiState.isRunning) uiState.audioSourceMode else config.audioSourceMode
    val hasTargetApp = config.targetAppPackage.isNotBlank()
    val targetAppDisplay = config.targetAppLabel.ifBlank { config.targetAppPackage }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = TranslatorColors.CardSurface,
        border = BorderStroke(1.dp, TranslatorColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(11.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            // Single-App Target Selector Bar (strict UID-isolated screen audio mode)
            if (activeSource == AudioSourceMode.SCREEN_AUDIO) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenTargetAppPicker),
                    shape = RoundedCornerShape(10.dp),
                    color = if (hasTargetApp) {
                        TranslatorColors.BackgroundElevated
                    } else {
                        TranslatorColors.AmberWarningDim.copy(alpha = 0.65f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (hasTargetApp) TranslatorColors.BorderSky.copy(alpha = 0.45f) else TranslatorColors.BorderAmber
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        AppIconBadge(
                            packageName = config.targetAppPackage,
                            size = 30.dp
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(1.dp)
                        ) {
                            Text(
                                text = "翻译目标应用（单应用纯净隔离）",
                                style = MaterialTheme.typography.labelSmall,
                                color = TranslatorColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (hasTargetApp) targetAppDisplay else "未选择应用 — 点击选择",
                                style = MaterialTheme.typography.titleSmall,
                                color = if (hasTargetApp) TranslatorColors.TextPrimary else TranslatorColors.AmberTextSoft,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = TranslatorColors.SkyAccentDim,
                            border = BorderStroke(1.dp, TranslatorColors.BorderSky.copy(alpha = 0.65f))
                        ) {
                            Text(
                                text = if (hasTargetApp) "更换" else "选择",
                                style = MaterialTheme.typography.labelSmall,
                                color = TranslatorColors.SkyAccent,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            // Row 1: Primary session controls (Start or Pause/Stop + Reconnect)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!uiState.isRunning) {
                    Button(
                        onClick = onStartPrimary,
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = TranslatorColors.PrimaryActionBlue,
                            contentColor = TranslatorColors.TextPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp)
                    ) {
                        Icon(
                            imageVector = AppVectors.Play,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                activeSource != AudioSourceMode.SCREEN_AUDIO -> "开始麦克风实时同传"
                                hasTargetApp -> "开始同传 · $targetAppDisplay"
                                else -> "选择目标应用并开始同传"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    Button(
                        onClick = onTogglePause,
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (uiState.isPaused) {
                                TranslatorColors.EmeraldAccent
                            } else {
                                TranslatorColors.SkyAccentDim
                            },
                            contentColor = if (uiState.isPaused) {
                                Color(0xFF04261B)
                            } else {
                                TranslatorColors.SkyAccent
                            }
                        ),
                        border = if (uiState.isPaused) null else BorderStroke(1.dp, TranslatorColors.BorderSky),
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        Icon(
                            imageVector = if (uiState.isPaused) AppVectors.Play else AppVectors.Pause,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (uiState.isPaused) "继续同传" else "暂停同传",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    OutlinedButton(
                        onClick = onStopSession,
                        modifier = Modifier.height(42.dp),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, TranslatorColors.BorderError),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = TranslatorColors.ErrorRedDim,
                            contentColor = TranslatorColors.ErrorTextSoft
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        Icon(
                            imageVector = AppVectors.Stop,
                            contentDescription = "停止",
                            tint = TranslatorColors.ErrorRed,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "停止",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }

                // Reconnect icon button
                OutlinedButton(
                    onClick = onReconnect,
                    enabled = uiState.isRunning || uiState.statusKind == SessionStatusKind.ERROR,
                    modifier = Modifier.height(42.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, TranslatorColors.BorderSubtle),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = TranslatorColors.InputSurface,
                        contentColor = TranslatorColors.TextSecondary,
                        disabledContainerColor = TranslatorColors.InputSurface.copy(alpha = 0.45f),
                        disabledContentColor = TranslatorColors.TextSubtle
                    ),
                    contentPadding = PaddingValues(horizontal = 11.dp)
                ) {
                    Icon(
                        imageVector = AppVectors.Reconnect,
                        contentDescription = "重连会话",
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // Row 2: Audio Source switch + Display Mode segmented toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Audio Source segmented switch
                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = TranslatorColors.BackgroundElevated,
                    border = BorderStroke(1.dp, TranslatorColors.BorderSubtle),
                    modifier = Modifier.weight(1.05f)
                ) {
                    Row(modifier = Modifier.padding(3.dp)) {
                        CompactSegmentOption(
                            label = "屏幕音频",
                            icon = AppVectors.ScreenAudio,
                            selected = activeSource == AudioSourceMode.SCREEN_AUDIO,
                            onClick = { onSelectAudioSource(AudioSourceMode.SCREEN_AUDIO) },
                            modifier = Modifier.weight(1f)
                        )
                        CompactSegmentOption(
                            label = "麦克风",
                            icon = AppVectors.Mic,
                            selected = activeSource == AudioSourceMode.MICROPHONE,
                            onClick = { onSelectAudioSource(AudioSourceMode.MICROPHONE) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // Display Mode segmented toggle
                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = TranslatorColors.BackgroundElevated,
                    border = BorderStroke(1.dp, TranslatorColors.BorderSubtle),
                    modifier = Modifier.weight(1.15f)
                ) {
                    Row(modifier = Modifier.padding(3.dp)) {
                        DisplayMode.entries.forEach { mode ->
                            CompactSegmentOption(
                                label = mode.label,
                                icon = null,
                                selected = config.displayMode == mode,
                                onClick = { onDisplayModeChange(mode) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactSegmentOption(
    label: String,
    icon: ImageVector?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .height(30.dp)
            .clip(RoundedCornerShape(7.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(7.dp),
        color = if (selected) TranslatorColors.SkyAccentDim else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, TranslatorColors.BorderSky.copy(alpha = 0.65f)) else null
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) TranslatorColors.SkyAccent else TranslatorColors.TextMuted,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) TranslatorColors.SkyAccent else TranslatorColors.TextMuted,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TranscriptEntryCard(
    entry: SubtitleEntry,
    displayMode: DisplayMode,
    isStreaming: Boolean,
    onCopy: () -> Unit
) {
    val timeLabel = remember(entry.timestampMs) {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(entry.timestampMs.coerceAtLeast(0L)))
    }
    val orig = entry.original.trim()
    val trans = entry.translation.trim()
    val showOrig = when (displayMode) {
        DisplayMode.BILINGUAL -> orig.isNotEmpty()
        DisplayMode.ORIG_ONLY -> orig.isNotEmpty() || trans.isEmpty()
        DisplayMode.TRANS_ONLY -> trans.isEmpty() && orig.isNotEmpty()
    }
    val showTrans = when (displayMode) {
        DisplayMode.BILINGUAL -> trans.isNotEmpty() && !trans.equals(orig, ignoreCase = true)
        DisplayMode.TRANS_ONLY -> trans.isNotEmpty()
        DisplayMode.ORIG_ONLY -> orig.isEmpty() && trans.isNotEmpty()
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isStreaming) TranslatorColors.CardSurfaceHigh else TranslatorColors.CardSurface,
        border = BorderStroke(
            1.dp,
            if (isStreaming) TranslatorColors.BorderSky else TranslatorColors.BorderSubtle
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = timeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = TranslatorColors.TextSubtle
                    )
                    if (isStreaming) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = TranslatorColors.SkyAccentDim,
                            border = BorderStroke(1.dp, TranslatorColors.BorderSky.copy(alpha = 0.6f))
                        ) {
                            Text(
                                text = "实时",
                                style = MaterialTheme.typography.labelSmall,
                                color = TranslatorColors.SkyAccent,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        }
                    } else if (entry.detectedSourceLang.isNotBlank() && entry.detectedSourceLang != "auto") {
                        Text(
                            text = entry.detectedSourceLang.uppercase(Locale.US),
                            style = MaterialTheme.typography.labelSmall,
                            color = TranslatorColors.TextMuted
                        )
                    }
                }

                IconButton(
                    onClick = onCopy,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = AppVectors.Copy,
                        contentDescription = "复制本条字幕",
                        tint = TranslatorColors.TextMuted,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            if (showOrig && orig.isNotEmpty()) {
                Text(
                    text = orig,
                    style = if (displayMode == DisplayMode.ORIG_ONLY) {
                        MaterialTheme.typography.bodyLarge.copy(
                            color = TranslatorColors.TextPrimary,
                            fontWeight = FontWeight.Medium
                        )
                    } else {
                        MaterialTheme.typography.bodySmall.copy(
                            color = TranslatorColors.TextMuted,
                            lineHeight = 18.sp
                        )
                    }
                )
            }

            if (showTrans && trans.isNotEmpty()) {
                Text(
                    text = trans,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        color = TranslatorColors.TextPrimary,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 22.sp
                    )
                )
            }
        }
    }
}

@Composable
private fun EmptyTranscriptPlaceholder(
    configValidationError: String?,
    isRunning: Boolean,
    audioSourceMode: AudioSourceMode,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        shape = RoundedCornerShape(16.dp),
        color = TranslatorColors.CardSurface.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, TranslatorColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = TranslatorColors.SkyAccentDim,
                border = BorderStroke(1.dp, TranslatorColors.BorderSky),
                modifier = Modifier.size(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (audioSourceMode == AudioSourceMode.MICROPHONE) {
                            AppVectors.Mic
                        } else {
                            AppVectors.ScreenAudio
                        },
                        contentDescription = null,
                        tint = TranslatorColors.SkyAccent,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Text(
                text = if (isRunning) "正在聆听实时音频..." else "准备开始双语实时同传",
                style = MaterialTheme.typography.titleMedium,
                color = TranslatorColors.TextPrimary,
                textAlign = TextAlign.Center
            )

            Text(
                text = if (isRunning) {
                    "检测到人声或视频对白后，完整双语字幕上下文将实时显示在此处并同步至悬浮窗。"
                } else {
                    "点击上方开始按钮采集屏幕音视频或麦克风语音；点击右上角“桌面悬浮”即可切入其他应用叠加悬浮字幕。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = TranslatorColors.TextMuted,
                textAlign = TextAlign.Center
            )

            if (!configValidationError.isNullOrBlank()) {
                OutlinedButton(
                    onClick = onOpenSettings,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, TranslatorColors.BorderSky),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = TranslatorColors.SkyAccentDim,
                        contentColor = TranslatorColors.SkyAccent
                    )
                ) {
                    Icon(
                        imageVector = AppVectors.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "前往设置配置 API 节点",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomContextActionStrip(
    config: AppConfig,
    uiState: TranslatorUiState,
    hasContent: Boolean,
    onCopyAll: () -> Unit,
    onExportTxt: () -> Unit,
    onExportSrt: () -> Unit,
    onRequestClear: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val isEnhanced = config.translationMode == TranslationMode.ENHANCED
    val injectedCount = uiState.activeSelection.injectedPresetCount

    Surface(
        color = TranslatorColors.BackgroundElevated,
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            HorizontalDivider(color = TranslatorColors.BorderSubtle, thickness = 1.dp)

            // Compact mode status strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenSettings)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = if (isEnhanced) AppVectors.Sparkle else AppVectors.Subtitles,
                        contentDescription = null,
                        tint = if (isEnhanced) TranslatorColors.SkyAccent else TranslatorColors.TextMuted,
                        modifier = Modifier.size(13.dp)
                    )
                    val enhancedStatusText = buildString {
                        append("语境增强")
                        val srcLabel = uiState.contextSourceLabel.ifBlank { uiState.contextSource.defaultLabel }
                        if (srcLabel.isNotBlank()) {
                            append(" · ")
                            append(srcLabel)
                            if (uiState.detectedAppLabel.isNotBlank()) {
                                append("(")
                                append(uiState.detectedAppLabel)
                                append(")")
                            }
                        }
                        if (injectedCount > 0) {
                            append(" · 注入 ")
                            append(injectedCount)
                            append(" 条")
                        }
                    }
                    Text(
                        text = if (isEnhanced) enhancedStatusText else "标准模式",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isEnhanced) TranslatorColors.SkyTextSoft else TranslatorColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Text(
                    text = "共 ${uiState.entries.size} 条",
                    style = MaterialTheme.typography.labelSmall,
                    color = TranslatorColors.TextSubtle
                )
            }

            // Action strip buttons
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                BottomStripButton(
                    label = "复制全部",
                    icon = AppVectors.Copy,
                    enabled = hasContent,
                    onClick = onCopyAll,
                    modifier = Modifier.weight(1f)
                )
                BottomStripButton(
                    label = "导出 TXT",
                    icon = AppVectors.Export,
                    enabled = hasContent,
                    onClick = onExportTxt,
                    modifier = Modifier.weight(1f)
                )
                BottomStripButton(
                    label = "导出 SRT",
                    icon = AppVectors.Export,
                    enabled = hasContent,
                    onClick = onExportSrt,
                    modifier = Modifier.weight(1f)
                )
                BottomStripButton(
                    label = "清空记录",
                    icon = AppVectors.Trash,
                    enabled = hasContent,
                    danger = true,
                    onClick = onRequestClear,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun BottomStripButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    danger: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val contentColor = when {
        !enabled -> TranslatorColors.TextSubtle
        danger -> TranslatorColors.ErrorTextSoft
        else -> TranslatorColors.TextSecondary
    }
    val iconColor = when {
        !enabled -> TranslatorColors.TextSubtle
        danger -> TranslatorColors.ErrorRed
        else -> TranslatorColors.SkyAccent
    }
    val borderColor = when {
        !enabled -> TranslatorColors.BorderSubtle
        danger -> TranslatorColors.BorderError.copy(alpha = 0.55f)
        else -> TranslatorColors.BorderSubtle
    }

    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(36.dp),
        shape = RoundedCornerShape(9.dp),
        border = BorderStroke(1.dp, borderColor),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (danger && enabled) {
                TranslatorColors.ErrorRedDim.copy(alpha = 0.55f)
            } else {
                TranslatorColors.CardSurface
            },
            contentColor = contentColor,
            disabledContainerColor = TranslatorColors.CardSurface.copy(alpha = 0.45f),
            disabledContentColor = TranslatorColors.TextSubtle
        ),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconColor,
            modifier = Modifier.size(13.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
