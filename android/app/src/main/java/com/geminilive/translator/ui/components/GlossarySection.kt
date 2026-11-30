package com.geminilive.translator.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.ContextFusionState
import com.geminilive.translator.model.ContextSourceKind
import com.geminilive.translator.model.DynamicGlossarySelection
import com.geminilive.translator.model.GlossaryDatabase
import com.geminilive.translator.model.MAX_PRESET_GLOSSARY_INJECT
import com.geminilive.translator.model.MacroCategory
import com.geminilive.translator.model.TranslationMode
import com.geminilive.translator.ui.ContextPermissionState
import com.geminilive.translator.ui.icons.AppVectors
import com.geminilive.translator.ui.theme.TranslatorColors

private val FALLBACK_MACROS = listOf(
    MacroCategory(id = "ai_tech", shortName = "AI 与前沿科技", name = "AI、软件与前沿科技", entryCount = 1250),
    MacroCategory(id = "vtuber_acgn", shortName = "虚拟主播与ACGN", name = "虚拟主播与日系ACGN", entryCount = 1176),
    MacroCategory(id = "media_podcast_culture", shortName = "影视播客与文化", name = "影视播客与互联网文化", entryCount = 543),
    MacroCategory(id = "gaming_esports_sim", shortName = "游戏电竞与军武", name = "游戏电竞与硬核模拟", entryCount = 1219),
    MacroCategory(id = "history_politics_econ", shortName = "历史政经与社科", name = "历史政治、社科哲学与财经", entryCount = 1522),
    MacroCategory(id = "science_medicine_academia", shortName = "自然科学与公开课", name = "自然科学、医学与公开课", entryCount = 558)
)

@Composable
fun GlossarySection(
    config: AppConfig,
    glossaryDb: GlossaryDatabase,
    selection: DynamicGlossarySelection,
    contextFusion: ContextFusionState,
    contextPermissions: ContextPermissionState,
    customEntryCount: Int,
    glossaryActionMessage: String?,
    onTranslationModeChange: (TranslationMode) -> Unit,
    onManualContextChange: (String) -> Unit,
    onEnableMediaSessionContextChange: (Boolean) -> Unit,
    onOpenNotificationListenerSettings: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit,
    onClearAutoContext: () -> Unit,
    onRefreshAutoContext: () -> Unit,
    onTogglePresetPack: (String) -> Unit,
    onCustomGlossaryChange: (String) -> Unit,
    onImportGlossary: () -> Unit,
    onExportGlossaryTxt: () -> Unit,
    onExportGlossaryJson: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isEnhanced = config.translationMode == TranslationMode.ENHANCED
    val macros = remember(glossaryDb.macros) {
        if (glossaryDb.macros.isNotEmpty()) glossaryDb.macros else FALLBACK_MACROS
    }
    val manualSet = remember(config.enabledPresetPacks) { config.enabledPresetPacks.toSet() }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "同传模式 (Translation Mode)",
                style = MaterialTheme.typography.titleSmall,
                color = TranslatorColors.TextPrimary
            )
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (isEnhanced) TranslatorColors.SkyAccentDim else TranslatorColors.InputSurface,
                border = BorderStroke(
                    1.dp,
                    if (isEnhanced) TranslatorColors.BorderSky else TranslatorColors.BorderSubtle
                )
            ) {
                Text(
                    text = if (isEnhanced) "语境增强" else "纯净基线",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isEnhanced) TranslatorColors.SkyAccent else TranslatorColors.TextSecondary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        // Standard vs Enhanced segmented buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ModeSegmentButton(
                label = "标准模式",
                selected = !isEnhanced,
                icon = AppVectors.Subtitles,
                onClick = { onTranslationModeChange(TranslationMode.STANDARD) },
                modifier = Modifier.weight(1f)
            )
            ModeSegmentButton(
                label = "语境与术语增强",
                selected = isEnhanced,
                icon = AppVectors.Sparkle,
                onClick = { onTranslationModeChange(TranslationMode.ENHANCED) },
                modifier = Modifier.weight(1f)
            )
        }

        Text(
            text = if (isEnhanced) {
                "严格单应用媒体语境感知，结合手动勾选的领域大类动态精选 Top-$MAX_PRESET_GLOSSARY_INJECT 术语注入，自定义术语始终保持最高优先级。"
            } else {
                "不注入额外语境与术语表，使用原生纯净同传基线。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = TranslatorColors.TextMuted
        )

        AnimatedVisibility(visible = isEnhanced) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = TranslatorColors.BackgroundElevated.copy(alpha = 0.78f),
                border = BorderStroke(1.dp, TranslatorColors.BorderSky.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // 1. Live Auto-Detected Context & Dynamic Glossary Preview Card
                    LiveContextPreviewCard(
                        contextFusion = contextFusion,
                        selection = selection,
                        manualPackCount = manualSet.size,
                        customEntryCount = customEntryCount,
                        onRefresh = onRefreshAutoContext,
                        onClearAutoContext = onClearAutoContext
                    )

                    // 2. Single-App L1 Media Context + Restricted Settings Guide
                    ContextLayersControlGroup(
                        config = config,
                        permissions = contextPermissions,
                        onEnableMediaSessionChange = onEnableMediaSessionContextChange,
                        onOpenNotificationListenerSettings = onOpenNotificationListenerSettings,
                        onOpenAppDetailsSettings = onOpenAppDetailsSettings
                    )

                    // 3. Manual supplement / override context input
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "补充 / 覆盖语境（选填）",
                            style = MaterialTheme.typography.labelLarge,
                            color = TranslatorColors.TextSecondary
                        )
                        OutlinedTextField(
                            value = config.manualContext,
                            onValueChange = onManualContextChange,
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                Text(
                                    text = "留空则自动使用上方跨应用语境；填写后优先作为主语境，支持 #话题标签",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TranslatorColors.TextSubtle
                                )
                            },
                            trailingIcon = if (config.manualContext.isNotEmpty()) {
                                {
                                    IconButton(onClick = { onManualContextChange("") }) {
                                        Icon(
                                            imageVector = AppVectors.Close,
                                            contentDescription = "清空手动语境",
                                            tint = TranslatorColors.TextMuted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                            minLines = 1,
                            maxLines = 3,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = TranslatorColors.TextPrimary
                            ),
                            shape = RoundedCornerShape(10.dp),
                            colors = glossaryFieldColors()
                        )
                    }

                    // 4. 6 Macro Preset Pack cards in crisp 2x3 grid (manual toggle ONLY)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "领域词库大类（动态精选 Top-$MAX_PRESET_GLOSSARY_INJECT）",
                                style = MaterialTheme.typography.labelLarge,
                                color = TranslatorColors.TextSecondary,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "已选 ${manualSet.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (manualSet.isNotEmpty()) {
                                    TranslatorColors.SkyTextSoft
                                } else {
                                    TranslatorColors.TextMuted
                                }
                            )
                        }

                        Text(
                            text = "按需手动点选领域大类；不勾选则仅传递媒体语境与自定义词表",
                            style = MaterialTheme.typography.labelSmall,
                            color = TranslatorColors.TextMuted
                        )

                        val rows = remember(macros) { macros.chunked(2) }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            rows.forEach { rowPacks ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    rowPacks.forEach { pack ->
                                        val isManual = pack.id in manualSet
                                        PresetPackCard(
                                            pack = pack,
                                            isManualActive = isManual,
                                            onClick = { onTogglePresetPack(pack.id) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (rowPacks.size == 1) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }

                    // 6. Custom Glossary multiline editor + SAF Import/Export
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "自定义术语表",
                                style = MaterialTheme.typography.labelLarge,
                                color = TranslatorColors.TextSecondary
                            )
                            Text(
                                text = "$customEntryCount 条有效词条",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (customEntryCount > 0) {
                                    TranslatorColors.SkyTextSoft
                                } else {
                                    TranslatorColors.TextMuted
                                }
                            )
                        }

                        OutlinedTextField(
                            value = config.customGlossary,
                            onValueChange = onCustomGlossaryChange,
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                Text(
                                    text = "每行一条：原词 = 指定译法，或单独填写保留专有名词",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TranslatorColors.TextSubtle
                                )
                            },
                            minLines = 3,
                            maxLines = 6,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                color = TranslatorColors.TextPrimary
                            ),
                            shape = RoundedCornerShape(10.dp),
                            colors = glossaryFieldColors()
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GlossaryActionButton(
                                label = "导入",
                                icon = AppVectors.Import,
                                onClick = onImportGlossary,
                                modifier = Modifier.weight(1f)
                            )
                            GlossaryActionButton(
                                label = "导出 TXT",
                                icon = AppVectors.Export,
                                onClick = onExportGlossaryTxt,
                                modifier = Modifier.weight(1f)
                            )
                            GlossaryActionButton(
                                label = "导出 JSON",
                                icon = AppVectors.Export,
                                onClick = onExportGlossaryJson,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        if (!glossaryActionMessage.isNullOrBlank()) {
                            Text(
                                text = glossaryActionMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = TranslatorColors.SkyTextSoft
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveContextPreviewCard(
    contextFusion: ContextFusionState,
    selection: DynamicGlossarySelection,
    manualPackCount: Int,
    customEntryCount: Int,
    onRefresh: () -> Unit,
    onClearAutoContext: () -> Unit
) {
    val ctx = contextFusion.effectivePageContext
    val hasContext = !ctx.isEmpty()
    val source = contextFusion.primarySource
    val sourceLabel = contextFusion.sourceLabel
        .ifBlank { source.defaultLabel }
        .ifBlank { "待检测" }
    val activeClusters = selection.activeMatchedSubClusters

    val isAutoSource = source in setOf(
        ContextSourceKind.MEDIA_SESSION,
        ContextSourceKind.NOTIFICATION
    )
    val badgeBg = when {
        isAutoSource -> TranslatorColors.EmeraldAccentDim
        source == ContextSourceKind.SHARE_INTENT || source == ContextSourceKind.MANUAL -> TranslatorColors.SkyAccentDim
        else -> TranslatorColors.InputSurface
    }
    val badgeBorder = when {
        isAutoSource -> TranslatorColors.BorderEmerald
        source == ContextSourceKind.SHARE_INTENT || source == ContextSourceKind.MANUAL -> TranslatorColors.BorderSky
        else -> TranslatorColors.BorderSubtle
    }
    val badgeText = when {
        isAutoSource -> TranslatorColors.EmeraldTextSoft
        source == ContextSourceKind.SHARE_INTENT || source == ContextSourceKind.MANUAL -> TranslatorColors.SkyAccent
        else -> TranslatorColors.TextMuted
    }
    val sourceIcon = when (source) {
        ContextSourceKind.MEDIA_SESSION, ContextSourceKind.NOTIFICATION -> AppVectors.MediaNote
        ContextSourceKind.SHARE_INTENT -> AppVectors.Share
        else -> AppVectors.Sparkle
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = TranslatorColors.Background.copy(alpha = 0.88f),
        border = BorderStroke(
            1.dp,
            when {
                activeClusters.isNotEmpty() || isAutoSource -> TranslatorColors.BorderEmerald.copy(alpha = 0.6f)
                hasContext -> TranslatorColors.BorderSky.copy(alpha = 0.55f)
                else -> TranslatorColors.BorderSubtle
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = sourceIcon,
                        contentDescription = null,
                        tint = if (isAutoSource) TranslatorColors.EmeraldAccent else TranslatorColors.SkyAccent,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "实时语境与词库预览",
                        style = MaterialTheme.typography.labelMedium,
                        color = TranslatorColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = badgeBg,
                        border = BorderStroke(1.dp, badgeBorder)
                    ) {
                        Text(
                            text = sourceLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeText,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.size(26.dp)
                    ) {
                        Icon(
                            imageVector = AppVectors.Reconnect,
                            contentDescription = "刷新语境检测",
                            tint = TranslatorColors.TextMuted,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    if (contextFusion.hasAutoDetectedContext) {
                        IconButton(
                            onClick = onClearAutoContext,
                            modifier = Modifier.size(26.dp)
                        ) {
                            Icon(
                                imageVector = AppVectors.Close,
                                contentDescription = "清除自动检测语境",
                                tint = TranslatorColors.TextMuted,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
            }

            if (hasContext) {
                if (contextFusion.activeAppLabel.isNotBlank()) {
                    Text(
                        text = "来源应用：${contextFusion.activeAppLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TranslatorColors.SkyTextSoft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (ctx.channel.isNotBlank()) {
                    Text(
                        text = "频道 / 主播：${ctx.channel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TranslatorColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (ctx.title.isNotBlank()) {
                    Text(
                        text = "标题：${ctx.title}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TranslatorColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (ctx.tags.isNotEmpty()) {
                    Text(
                        text = "标签：${ctx.tags.take(6).joinToString(" ") { "#$it" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TranslatorColors.EmeraldTextSoft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (ctx.title.isBlank() && ctx.description.isNotBlank()) {
                    Text(
                        text = "摘要：${ctx.description}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TranslatorColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Text(
                    text = "暂未检测到活动语境。锁定目标应用并开启下方 L1 媒体会话后，将严格读取所选应用的播放标题与频道，或从任意应用分享至“设为同传语境”。",
                    style = MaterialTheme.typography.labelSmall,
                    color = TranslatorColors.TextMuted
                )
            }

            HorizontalDivider(color = TranslatorColors.BorderSubtle, thickness = 1.dp)

            val clusterText = when {
                activeClusters.isNotEmpty() ->
                    activeClusters.take(4).joinToString("、") { it.name.ifBlank { it.id } }
                manualPackCount == 0 ->
                    "未勾选领域大类（仅传递媒体语境与自定义词表）"
                selection.injectedPresetCount > 0 ->
                    "按已选词库包均衡精选"
                else ->
                    "暂无命中子领域"
            }
            Text(
                text = "命中子领域：$clusterText",
                style = MaterialTheme.typography.labelSmall,
                color = if (activeClusters.isNotEmpty()) {
                    TranslatorColors.EmeraldTextSoft
                } else {
                    TranslatorColors.TextMuted
                }
            )
            Text(
                text = "预计注入：预设 ${selection.injectedPresetCount}/$MAX_PRESET_GLOSSARY_INJECT 条 · 自定义 $customEntryCount 条",
                style = MaterialTheme.typography.labelSmall,
                color = TranslatorColors.SkyTextSoft
            )
        }
    }
}

@Composable
private fun ContextLayersControlGroup(
    config: AppConfig,
    permissions: ContextPermissionState,
    onEnableMediaSessionChange: (Boolean) -> Unit,
    onOpenNotificationListenerSettings: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit
) {
    val needsRestrictedGuide = !permissions.hasNotificationContextPermission
    val l1Checked = permissions.hasNotificationContextPermission && config.enableMediaSessionContext
    val lockedAppHint = config.targetAppLabel.ifBlank { config.targetAppPackage }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "单应用媒体语境源",
            style = MaterialTheme.typography.labelLarge,
            color = TranslatorColors.TextSecondary
        )

        // Step 1 Restricted Settings Unlock Card placed directly ABOVE L1 when unauthorized
        AnimatedVisibility(visible = needsRestrictedGuide) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = TranslatorColors.AmberWarningDim,
                border = BorderStroke(1.dp, TranslatorColors.BorderAmber),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = AppVectors.ShieldAlert,
                            contentDescription = null,
                            tint = TranslatorColors.AmberWarning,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = if (permissions.isHyperOsOrMiui) {
                                "第一步：解锁受限权限（澎湃 OS 首次需操作一次）"
                            } else {
                                "第一步：解锁受限设置（Android 13+ 首次需操作一次）"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = TranslatorColors.AmberTextSoft,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Text(
                        text = if (permissions.isHyperOsOrMiui) {
                            "1. 点「直达权限管理」-> 点右上角更多菜单 -> 点击「允许应用获取权限」；2. 返回后点击下方开关直达本应用授权页。"
                        } else {
                            "1. 点「打开应用详情」-> 点右上角更多菜单 -> 点击「允许受限设置」；2. 返回后点击下方开关开启对应授权。"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = TranslatorColors.TextSecondary
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = onOpenAppDetailsSettings,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, TranslatorColors.AmberWarning.copy(alpha = 0.75f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = TranslatorColors.CardSurface.copy(alpha = 0.85f),
                                contentColor = TranslatorColors.AmberTextSoft
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                            modifier = Modifier.height(31.dp)
                        ) {
                            Text(
                                text = if (permissions.isHyperOsOrMiui) "直达权限管理" else "打开应用详情",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        // L1: MediaSession & Ongoing Voice/Call Notifications (strictly locked to targetAppPackage)
        ContextLayerToggleRow(
            title = "L1 媒体会话与通话通知（仅抓取当前锁定应用）",
            subtitle = if (lockedAppHint.isNotBlank()) {
                "严格仅读取已锁定应用（$lockedAppHint）的播放标题、频道与语音房间，完全忽略其他后台音乐与私聊消息"
            } else {
                "严格仅读取当前锁定目标应用的媒体标题与语音房间，不读取其他后台应用或私聊消息"
            },
            checked = l1Checked,
            onCheckedChange = { next ->
                if (!permissions.hasNotificationContextPermission) {
                    onOpenNotificationListenerSettings()
                } else {
                    onEnableMediaSessionChange(next)
                }
            },
            statusLabel = if (permissions.hasNotificationContextPermission) "已授权" else "去授权",
            statusGranted = permissions.hasNotificationContextPermission,
            onStatusClick = if (!permissions.hasNotificationContextPermission) {
                onOpenNotificationListenerSettings
            } else {
                null
            }
        )
    }
}

@Composable
private fun ContextLayerToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    statusLabel: String,
    statusGranted: Boolean,
    onStatusClick: (() -> Unit)?
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = TranslatorColors.InputSurface,
        border = BorderStroke(
            1.dp,
            if (checked && statusGranted) {
                TranslatorColors.BorderEmerald.copy(alpha = 0.45f)
            } else {
                TranslatorColors.BorderSubtle
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        color = TranslatorColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (statusGranted) TranslatorColors.EmeraldAccentDim else TranslatorColors.AmberWarningDim,
                        border = BorderStroke(
                            1.dp,
                            if (statusGranted) TranslatorColors.BorderEmerald else TranslatorColors.BorderAmber
                        ),
                        modifier = if (onStatusClick != null) {
                            Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(onClick = onStatusClick)
                        } else {
                            Modifier
                        }
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (statusGranted) TranslatorColors.EmeraldTextSoft else TranslatorColors.AmberTextSoft,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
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
                    checkedTrackColor = TranslatorColors.EmeraldAccent,
                    uncheckedThumbColor = TranslatorColors.TextSubtle,
                    uncheckedTrackColor = TranslatorColors.CardSurface
                )
            )
        }
    }
}

@Composable
private fun ModeSegmentButton(
    label: String,
    selected: Boolean,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .height(40.dp)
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
                modifier = Modifier.size(16.dp)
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
private fun PresetPackCard(
    pack: MacroCategory,
    isManualActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val containerColor = if (isManualActive) {
        TranslatorColors.SkyAccentDim
    } else {
        TranslatorColors.InputSurface
    }
    val borderColor = if (isManualActive) {
        TranslatorColors.BorderSky
    } else {
        TranslatorColors.BorderSubtle
    }
    val titleColor = if (isManualActive) {
        TranslatorColors.SkyAccent
    } else {
        TranslatorColors.TextSecondary
    }
    val metaColor = if (isManualActive) {
        TranslatorColors.SkyTextSoft
    } else {
        TranslatorColors.TextSubtle
    }
    val statusSuffix = if (isManualActive) " · 已选" else ""

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = pack.shortName.ifBlank { pack.name },
                    style = MaterialTheme.typography.labelLarge,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = AppVectors.Check,
                    contentDescription = null,
                    tint = if (isManualActive) titleColor else TranslatorColors.TextSubtle.copy(alpha = 0.35f),
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = "${pack.entryCount} 词条$statusSuffix",
                style = MaterialTheme.typography.labelSmall,
                color = metaColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun GlossaryActionButton(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.height(34.dp),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, TranslatorColors.BorderSubtle),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = TranslatorColors.InputSurface,
            contentColor = TranslatorColors.TextSecondary
        ),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = TranslatorColors.SkyAccent,
            modifier = Modifier.size(14.dp)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun glossaryFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = TranslatorColors.InputSurface,
    unfocusedContainerColor = TranslatorColors.InputSurface,
    focusedBorderColor = TranslatorColors.SkyAccent,
    unfocusedBorderColor = TranslatorColors.BorderSubtle,
    cursorColor = TranslatorColors.SkyAccent,
    focusedTextColor = TranslatorColors.TextPrimary,
    unfocusedTextColor = TranslatorColors.TextPrimary
)
