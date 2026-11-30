package com.geminilive.translator.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.geminilive.translator.ui.icons.AppVectors
import com.geminilive.translator.ui.theme.TranslatorColors

data class PermissionHealth(
    val hasOverlayPermission: Boolean,
    val hasRecordAudioPermission: Boolean,
    val hasNotificationPermission: Boolean,
    val requiresNotificationPermission: Boolean
) {
    val missingOverlay: Boolean get() = !hasOverlayPermission
    val missingMic: Boolean get() = !hasRecordAudioPermission
    val missingNotification: Boolean get() = requiresNotificationPermission && !hasNotificationPermission
    val allGranted: Boolean get() = !missingOverlay && !missingMic && !missingNotification
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PermissionBanner(
    health: PermissionHealth,
    onRequestOverlay: () -> Unit,
    onRequestMic: () -> Unit,
    onRequestNotification: () -> Unit,
    onOpenAppSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (health.allGranted) return

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = TranslatorColors.AmberWarningDim,
        border = BorderStroke(1.dp, TranslatorColors.BorderAmber)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = AppVectors.ShieldAlert,
                    contentDescription = null,
                    tint = TranslatorColors.AmberWarning,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "权限体检：尚有未开启权限，可能影响桌面悬浮或采集",
                    style = MaterialTheme.typography.titleSmall,
                    color = TranslatorColors.AmberTextSoft,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (health.missingOverlay) {
                    PermissionActionChip(
                        label = "开启悬浮窗权限",
                        onClick = onRequestOverlay
                    )
                }
                if (health.missingMic) {
                    PermissionActionChip(
                        label = "开启麦克风权限",
                        onClick = onRequestMic
                    )
                }
                if (health.missingNotification) {
                    PermissionActionChip(
                        label = "开启常驻通知权限",
                        onClick = onRequestNotification
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = AppVectors.Info,
                    contentDescription = null,
                    tint = TranslatorColors.TextMuted,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "澎湃 OS (HyperOS) / ColorOS / OriginOS 等系统建议在应用详情中同时允许“悬浮窗”“后台弹出界面”并将电池策略设为“无限制”，确保切至桌面后字幕稳定常驻。",
                    style = MaterialTheme.typography.labelSmall,
                    color = TranslatorColors.TextSecondary,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onOpenAppSettings,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "应用详情",
                        style = MaterialTheme.typography.labelMedium,
                        color = TranslatorColors.SkyAccent
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionActionChip(
    label: String,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, TranslatorColors.AmberWarning.copy(alpha = 0.65f)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = TranslatorColors.CardSurface.copy(alpha = 0.72f),
            contentColor = TranslatorColors.AmberTextSoft
        ),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        modifier = Modifier.height(32.dp)
    ) {
        Icon(
            imageVector = AppVectors.Warning,
            contentDescription = null,
            tint = TranslatorColors.AmberWarning,
            modifier = Modifier.size(13.dp)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium
        )
    }
}
