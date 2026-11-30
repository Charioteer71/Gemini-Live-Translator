package com.geminilive.translator.ui.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import com.geminilive.translator.service.MediaContextListenerService

/**
 * Multi-ROM deep-link permission navigator verified on Xiaomi HyperOS 4 (Android 17)
 * with safe fallbacks for ColorOS, OriginOS, and stock Android 10-17.
 */
object PermissionNavigator {

    private const val ACTION_MIUI_APP_PERM_EDITOR = "miui.intent.action.APP_PERM_EDITOR"
    private const val EXTRA_MIUI_PKGNAME = "extra_pkgname"
    private const val EXTRA_MIUI_PKG_UID = "extra_package_uid"
    private const val EXTRA_SETTINGS_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    private const val EXTRA_SETTINGS_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

    /**
     * Detects Xiaomi / Redmi / POCO (HyperOS / MIUI) devices where
     * `miui.intent.action.APP_PERM_EDITOR` opens the App Permission Manager directly.
     * Checks Build brand/manufacturer first so Android 11+ package visibility filtering
     * cannot hide the exported SecurityCenter activity on targetSdk 36.
     */
    fun isHyperOsOrMiuiDevice(context: Context): Boolean {
        val manufacturer = Build.MANUFACTURER.orEmpty()
        val brand = Build.BRAND.orEmpty()
        if (
            manufacturer.equals("Xiaomi", ignoreCase = true) ||
            brand.equals("Xiaomi", ignoreCase = true) ||
            brand.equals("Redmi", ignoreCase = true) ||
            brand.equals("POCO", ignoreCase = true)
        ) {
            return true
        }
        val probe = buildMiuiPermissionEditorIntent(context)
        return runCatching {
            context.packageManager.resolveActivity(probe, 0) != null
        }.getOrDefault(false)
    }

    /**
     * Ordered intent chain for L1 Notification Listener access (`MediaContextListenerService`):
     * 1. API 30+: direct per-app detail screen (`ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS`)
     * 2. Fallback: Notification Listener list with highlight extra (`:settings:fragment_args_key`)
     * 3. Final fallback: App details screen
     */
    fun buildNotificationListenerIntents(context: Context): List<Intent> {
        val componentFlat = ComponentName(
            context,
            MediaContextListenerService::class.java
        ).flattenToString()

        val intents = ArrayList<Intent>(3)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            intents.add(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
                    putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, componentFlat)
                }
            )
        }
        intents.add(
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                putHighlightComponentExtra(componentFlat)
            }
        )
        intents.add(buildAppDetailsIntent(context))
        return intents
    }

    /**
     * Ordered intent chain for Step 1 Restricted Settings unlock:
     * - Xiaomi / Redmi / POCO HyperOS / MIUI: direct `miui.intent.action.APP_PERM_EDITOR`
     *   (PermissionsEditorActivity with top-right menu "允许应用获取权限"), falling back to App Details.
     * - ColorOS / OriginOS / stock Android: `ACTION_APPLICATION_DETAILS_SETTINGS`.
     */
    fun buildRestrictedSettingsUnlockIntents(context: Context): List<Intent> {
        val intents = ArrayList<Intent>(2)
        if (isHyperOsOrMiuiDevice(context)) {
            intents.add(buildMiuiPermissionEditorIntent(context))
        }
        intents.add(buildAppDetailsIntent(context))
        return intents
    }

    fun buildMiuiPermissionEditorIntent(context: Context): Intent {
        return Intent(ACTION_MIUI_APP_PERM_EDITOR).apply {
            putExtra(EXTRA_MIUI_PKGNAME, context.packageName)
            putExtra(EXTRA_MIUI_PKG_UID, Process.myUid())
        }
    }

    fun buildAppDetailsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )
    }

    /**
     * Launches the first intent in [intents] that succeeds via [launcher],
     * safely catching `ActivityNotFoundException` / `SecurityException` and trying the next fallback.
     */
    fun launchFirstAvailable(
        intents: List<Intent>,
        launcher: (Intent) -> Unit
    ): Boolean {
        for (intent in intents) {
            val ok = runCatching {
                launcher(intent)
            }.isSuccess
            if (ok) return true
        }
        return false
    }

    private fun Intent.putHighlightComponentExtra(componentFlat: String) {
        putExtra(EXTRA_SETTINGS_FRAGMENT_ARG_KEY, componentFlat)
        val args = Bundle().apply {
            putString(EXTRA_SETTINGS_FRAGMENT_ARG_KEY, componentFlat)
        }
        putExtra(EXTRA_SETTINGS_SHOW_FRAGMENT_ARGS, args)
    }
}
