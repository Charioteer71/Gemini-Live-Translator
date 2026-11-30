package com.geminilive.translator.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.geminilive.translator.model.TargetAppInfo
import com.geminilive.translator.ui.icons.AppVectors
import com.geminilive.translator.ui.theme.TranslatorColors

@Composable
fun AppIconBadge(
    packageName: String,
    size: Dp = 36.dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val pxSize = remember(size, density) {
        with(density) { size.roundToPx().coerceIn(32, 192) }
    }
    val bitmap: ImageBitmap? = remember(packageName, pxSize) {
        if (packageName.isBlank()) {
            null
        } else {
            runCatching {
                val drawable = context.packageManager.getApplicationIcon(packageName)
                drawable.toBitmap(width = pxSize, height = pxSize).asImageBitmap()
            }.getOrNull()
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(9.dp))
        )
    } else {
        Surface(
            modifier = modifier.size(size),
            shape = RoundedCornerShape(9.dp),
            color = TranslatorColors.SkyAccentDim,
            border = BorderStroke(1.dp, TranslatorColors.BorderSky.copy(alpha = 0.55f))
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = AppVectors.Apps,
                    contentDescription = null,
                    tint = TranslatorColors.SkyAccent,
                    modifier = Modifier.size(size * 0.52f)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TargetAppPickerSheet(
    installedApps: List<TargetAppInfo>,
    activeMediaApps: List<TargetAppInfo>,
    selectedPackageName: String,
    isLoading: Boolean,
    onSelectApp: (TargetAppInfo) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var searchQuery by remember { mutableStateOf("") }

    val activeByPkg = remember(activeMediaApps) {
        activeMediaApps.associateBy { it.packageName }
    }

    val normalizedQuery = remember(searchQuery) { searchQuery.trim().lowercase() }

    val filteredActive = remember(activeMediaApps, installedApps, normalizedQuery) {
        val sourceList = if (activeMediaApps.isNotEmpty()) {
            activeMediaApps
        } else {
            installedApps.filter { it.isPlayingNow || it.mediaTitle.isNotBlank() }
        }
        if (normalizedQuery.isEmpty()) {
            sourceList
        } else {
            sourceList.filter { app ->
                app.appLabel.lowercase().contains(normalizedQuery) ||
                    app.packageName.lowercase().contains(normalizedQuery) ||
                    app.mediaTitle.lowercase().contains(normalizedQuery)
            }
        }
    }

    val activePkgSet = remember(filteredActive) {
        filteredActive.map { it.packageName }.toSet()
    }

    val filteredInstalled = remember(installedApps, activePkgSet, activeByPkg, normalizedQuery) {
        installedApps
            .filter { it.packageName !in activePkgSet }
            .map { app ->
                val activeMeta = activeByPkg[app.packageName]
                if (activeMeta != null) {
                    app.copy(
                        isPlayingNow = activeMeta.isPlayingNow,
                        mediaTitle = activeMeta.mediaTitle
                    )
                } else {
                    app
                }
            }
            .filter { app ->
                normalizedQuery.isEmpty() ||
                    app.appLabel.lowercase().contains(normalizedQuery) ||
                    app.packageName.lowercase().contains(normalizedQuery)
            }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = TranslatorColors.BackgroundElevated,
        contentColor = TranslatorColors.TextPrimary,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .width(38.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(TranslatorColors.BorderMuted)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.84f)
                .navigationBarsPadding()
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "选择翻译目标应用",
                        style = MaterialTheme.typography.titleMedium,
                        color = TranslatorColors.TextPrimary
                    )
                    Text(
                        text = "严格单应用隔离采集，仅捕获所选应用声音与媒体语境",
                        style = MaterialTheme.typography.labelSmall,
                        color = TranslatorColors.TextMuted
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = AppVectors.Close,
                        contentDescription = "关闭",
                        tint = TranslatorColors.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text(
                        text = "搜索应用名称或包名...",
                        style = MaterialTheme.typography.bodySmall,
                        color = TranslatorColors.TextSubtle
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = AppVectors.Search,
                        contentDescription = null,
                        tint = TranslatorColors.TextMuted,
                        modifier = Modifier.size(17.dp)
                    )
                },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = AppVectors.Close,
                                contentDescription = "清空搜索",
                                tint = TranslatorColors.TextMuted,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                } else {
                    null
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = TranslatorColors.TextPrimary),
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = TranslatorColors.InputSurface,
                    unfocusedContainerColor = TranslatorColors.InputSurface,
                    focusedBorderColor = TranslatorColors.SkyAccent,
                    unfocusedBorderColor = TranslatorColors.BorderSubtle,
                    cursorColor = TranslatorColors.SkyAccent
                )
            )

            HorizontalDivider(color = TranslatorColors.BorderSubtle, thickness = 1.dp)

            if (isLoading && installedApps.isEmpty() && filteredActive.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            strokeWidth = 2.5.dp,
                            color = TranslatorColors.SkyAccent
                        )
                        Text(
                            text = "正在加载已安装应用...",
                            style = MaterialTheme.typography.bodySmall,
                            color = TranslatorColors.TextMuted
                        )
                    }
                }
            } else if (filteredActive.isEmpty() && filteredInstalled.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "未找到匹配的应用",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TranslatorColors.TextMuted
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    if (filteredActive.isNotEmpty()) {
                        item(key = "section_active_media") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(top = 2.dp, bottom = 2.dp)
                            ) {
                                Icon(
                                    imageVector = AppVectors.MediaNote,
                                    contentDescription = null,
                                    tint = TranslatorColors.EmeraldAccent,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "当前活跃媒体应用",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = TranslatorColors.EmeraldTextSoft
                                )
                            }
                        }

                        items(
                            items = filteredActive,
                            key = { "active_${it.packageName}" }
                        ) { app ->
                            TargetAppRow(
                                app = app,
                                selected = app.packageName == selectedPackageName,
                                isActiveSection = true,
                                onClick = { onSelectApp(app) }
                            )
                        }
                    }

                    if (filteredInstalled.isNotEmpty()) {
                        item(key = "section_installed_apps") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(
                                    top = if (filteredActive.isNotEmpty()) 8.dp else 2.dp,
                                    bottom = 2.dp
                                )
                            ) {
                                Icon(
                                    imageVector = AppVectors.Apps,
                                    contentDescription = null,
                                    tint = TranslatorColors.TextMuted,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "已安装应用 (${filteredInstalled.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = TranslatorColors.TextSecondary
                                )
                            }
                        }

                        items(
                            items = filteredInstalled,
                            key = { "installed_${it.packageName}" }
                        ) { app ->
                            TargetAppRow(
                                app = app,
                                selected = app.packageName == selectedPackageName,
                                isActiveSection = false,
                                onClick = { onSelectApp(app) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TargetAppRow(
    app: TargetAppInfo,
    selected: Boolean,
    isActiveSection: Boolean,
    onClick: () -> Unit
) {
    val containerColor = when {
        selected -> TranslatorColors.SkyAccentDim
        isActiveSection -> TranslatorColors.EmeraldAccentDim.copy(alpha = 0.7f)
        else -> TranslatorColors.CardSurface
    }
    val borderColor = when {
        selected -> TranslatorColors.BorderSky
        isActiveSection -> TranslatorColors.BorderEmerald.copy(alpha = 0.55f)
        else -> TranslatorColors.BorderSubtle
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(11.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AppIconBadge(packageName = app.packageName, size = 36.dp)

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = app.appLabel.ifBlank { app.packageName },
                        style = MaterialTheme.typography.titleSmall,
                        color = if (selected) TranslatorColors.SkyAccent else TranslatorColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (app.isPlayingNow) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = TranslatorColors.EmeraldAccentDim,
                            border = BorderStroke(1.dp, TranslatorColors.BorderEmerald)
                        ) {
                            Text(
                                text = "播放中",
                                style = MaterialTheme.typography.labelSmall,
                                color = TranslatorColors.EmeraldTextSoft,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        }
                    } else if (isActiveSection) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = TranslatorColors.InputSurface,
                            border = BorderStroke(1.dp, TranslatorColors.BorderSubtle)
                        ) {
                            Text(
                                text = "媒体会话",
                                style = MaterialTheme.typography.labelSmall,
                                color = TranslatorColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        }
                    }
                }

                val subline = if (app.mediaTitle.isNotBlank()) {
                    app.mediaTitle
                } else {
                    app.packageName
                }
                Text(
                    text = subline,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (app.mediaTitle.isNotBlank()) {
                        TranslatorColors.TextSecondary
                    } else {
                        TranslatorColors.TextSubtle
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (selected) {
                Icon(
                    imageVector = AppVectors.CheckCircle,
                    contentDescription = "已选中",
                    tint = TranslatorColors.SkyAccent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
