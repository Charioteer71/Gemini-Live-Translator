package com.geminilive.translator.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import com.geminilive.translator.model.CapturedContextSnapshot
import com.geminilive.translator.model.ContextSourceKind

/**
 * Layer 1 Cross-App Context Collector (NotificationListenerService).
 *
 * Collects per-package snapshots for ALL active non-self [MediaController] sessions and ALL
 * approved ongoing voice/call/transport notifications, pushing both collections to
 * [TranslatorRuntime] so:
 * 1. `TargetAppPickerSheet` can surface currently active media apps at the top with live badges.
 * 2. `ContextFusionEngine` strictly filters metadata by `packageName == config.targetAppPackage`
 *    (zero interference from background music or other apps!).
 *
 * Privacy guard: strictly ignores non-ongoing alerts and private chat DMs
 * (`CATEGORY_MESSAGE` / `CATEGORY_SOCIAL` / `CATEGORY_EMAIL`).
 */
class MediaContextListenerService : NotificationListenerService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val controllerLock = Any()
    private val registeredControllers = LinkedHashMap<MediaController, MediaController.Callback>()

    private var mediaSessionManager: MediaSessionManager? = null
    private var sessionsChangedListener: MediaSessionManager.OnActiveSessionsChangedListener? = null

    @Volatile
    private var listenerConnected: Boolean = false

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        listenerConnected = true
        activeInstance = this
        attachMediaSessionListener()
        refreshNow()
    }

    override fun onListenerDisconnected() {
        listenerConnected = false
        detachMediaSessionListener()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        listenerConnected = false
        detachMediaSessionListener()
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == applicationContext.packageName) return
        if (isEligibleOngoingNotification(sbn)) {
            refreshOngoingNotifications()
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == applicationContext.packageName) return
        if (isEligibleOngoingNotification(sbn)) {
            refreshOngoingNotifications()
        }
    }

    fun refreshNow() {
        mainHandler.post {
            refreshActiveMediaSessions()
            refreshOngoingNotifications()
        }
    }

    private fun attachMediaSessionListener() {
        detachMediaSessionListener()
        val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
        val component = ComponentName(applicationContext, MediaContextListenerService::class.java)
        val listener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            mainHandler.post {
                syncMediaControllers(controllers.orEmpty())
            }
        }
        runCatching {
            msm.addOnActiveSessionsChangedListener(listener, component, mainHandler)
            mediaSessionManager = msm
            sessionsChangedListener = listener
        }
    }

    private fun detachMediaSessionListener() {
        val msm = mediaSessionManager
        val listener = sessionsChangedListener
        mediaSessionManager = null
        sessionsChangedListener = null
        if (msm != null && listener != null) {
            runCatching { msm.removeOnActiveSessionsChangedListener(listener) }
        }
        synchronized(controllerLock) {
            for ((controller, cb) in registeredControllers) {
                runCatching { controller.unregisterCallback(cb) }
            }
            registeredControllers.clear()
        }
    }

    private fun refreshActiveMediaSessions() {
        val msm = mediaSessionManager
            ?: (getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager)
            ?: return
        val component = ComponentName(applicationContext, MediaContextListenerService::class.java)
        val controllers = runCatching { msm.getActiveSessions(component) }.getOrNull().orEmpty()
        syncMediaControllers(controllers)
    }

    private fun syncMediaControllers(controllers: List<MediaController>) {
        val ownPkg = applicationContext.packageName
        val filtered = controllers.filter { !it.packageName.isNullOrBlank() && it.packageName != ownPkg }

        synchronized(controllerLock) {
            val activeTokens = filtered.mapTo(HashSet()) { it.sessionToken }
            val iter = registeredControllers.entries.iterator()
            while (iter.hasNext()) {
                val (ctrl, cb) = iter.next()
                if (ctrl.sessionToken !in activeTokens) {
                    runCatching { ctrl.unregisterCallback(cb) }
                    iter.remove()
                }
            }

            val registeredTokens = registeredControllers.keys.mapTo(HashSet()) { it.sessionToken }
            for (ctrl in filtered) {
                if (ctrl.sessionToken !in registeredTokens) {
                    val cb = object : MediaController.Callback() {
                        override fun onMetadataChanged(metadata: MediaMetadata?) {
                            evaluateAndEmitMediaControllers()
                        }

                        override fun onPlaybackStateChanged(state: PlaybackState?) {
                            evaluateAndEmitMediaControllers()
                        }

                        override fun onSessionDestroyed() {
                            refreshActiveMediaSessions()
                        }
                    }
                    runCatching {
                        ctrl.registerCallback(cb, mainHandler)
                        registeredControllers[ctrl] = cb
                    }
                }
            }
        }

        evaluateAndEmitMediaControllers(filtered)
    }

    private fun evaluateAndEmitMediaControllers(overrideList: List<MediaController>? = null) {
        val controllers = overrideList ?: synchronized(controllerLock) {
            registeredControllers.keys.toList()
        }
        val snapshots = collectMediaSnapshotsByPackage(applicationContext, controllers)
        TranslatorRuntime.getInstance(applicationContext).onActiveMediaSessionsUpdated(snapshots)
    }

    private fun refreshOngoingNotifications() {
        if (!listenerConnected) return
        val notifications = runCatching { activeNotifications }.getOrNull()
            ?.filterNotNull()
            .orEmpty()
        val snapshots = collectOngoingNotificationSnapshotsByPackage(applicationContext, notifications)
        TranslatorRuntime.getInstance(applicationContext).onActiveVoiceNotificationsUpdated(snapshots)
    }

    companion object {
        @Volatile
        private var activeInstance: MediaContextListenerService? = null

        private val HASHTAG_REGEX = Regex("#([^\\s#]{1,40})")
        private val URL_REGEX = Regex("https?://[^\\s\"'<>\\)\\]]+", RegexOption.IGNORE_CASE)
        private val CONTROL_CHARS_REGEX = Regex("[\\u200B-\\u200D\\uFEFF\\x00-\\x1F\\x7F]")
        private val MULTI_SPACE_REGEX = Regex("\\s+")

        /**
         * Approved voice/livestream/conferencing apps whose ONGOING (never DM) notifications
         * carry room/channel/stream topic metadata.
         */
        private val ALLOWED_ONGOING_VOICE_STREAM_PACKAGES: Set<String> = setOf(
            "com.discord",
            "tv.twitch.android.app",
            "com.twitter.android",
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "us.zoom.videomeetings",
            "com.microsoft.teams",
            "com.google.android.apps.tachyon",
            "com.google.android.youtube",
            "tv.danmaku.bili",
            "com.bilibili.app.in",
            "com.tencent.wemeet.app",
            "com.ss.android.lark",
            "com.alibaba.android.rimet"
        )

        private val DISALLOWED_PRIVATE_CATEGORIES: Set<String> = setOf(
            Notification.CATEGORY_MESSAGE,
            Notification.CATEGORY_SOCIAL,
            Notification.CATEGORY_EMAIL,
            Notification.CATEGORY_PROMO,
            Notification.CATEGORY_RECOMMENDATION
        )

        private val FRIENDLY_APP_LABELS: Map<String, String> = mapOf(
            "com.google.android.youtube" to "YouTube",
            "com.google.android.apps.youtube.music" to "YouTube Music",
            "tv.danmaku.bili" to "哔哩哔哩",
            "com.bilibili.app.in" to "哔哩哔哩",
            "tv.twitch.android.app" to "Twitch",
            "com.twitter.android" to "X",
            "com.discord" to "Discord",
            "com.spotify.music" to "Spotify",
            "com.apple.android.music" to "Apple Music",
            "com.netease.cloudmusic" to "网易云音乐",
            "com.tencent.qqmusic" to "QQ音乐",
            "com.ss.android.ugc.aweme" to "抖音",
            "com.zhiliaoapp.musically" to "TikTok",
            "org.telegram.messenger" to "Telegram",
            "org.telegram.messenger.web" to "Telegram",
            "us.zoom.videomeetings" to "Zoom",
            "com.microsoft.teams" to "Teams",
            "com.google.android.apps.tachyon" to "Google Meet",
            "com.netflix.mediaclient" to "Netflix",
            "com.amazon.avod.thirdpartyclient" to "Prime Video",
            "jp.nicovideo.android" to "Niconico",
            "com.android.chrome" to "Chrome",
            "com.microsoft.emmx" to "Edge",
            "org.mozilla.firefox" to "Firefox",
            "com.tencent.wemeet.app" to "腾讯会议",
            "com.xingin.xhs" to "小红书",
            "com.kuaishou.nebula" to "快手",
            "com.smile.gifmaker" to "快手"
        )

        fun isPermissionGranted(context: Context): Boolean {
            return runCatching {
                NotificationManagerCompat.getEnabledListenerPackages(context.applicationContext)
                    .contains(context.applicationContext.packageName)
            }.getOrDefault(false)
        }

        /**
         * Immediately pulls ALL active MediaSession and ongoing voice/media notification snapshots
         * so the single-app picker and locked-app context card stay up to date.
         */
        fun requestImmediateRefresh(context: Context) {
            val appCtx = context.applicationContext
            if (!isPermissionGranted(appCtx)) return

            val running = activeInstance
            if (running != null) {
                running.refreshNow()
                return
            }

            // Even if NotificationListenerService hasn't bound yet in this process,
            // MediaSessionManager.getActiveSessions works whenever permission is granted.
            val msm = appCtx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
            val component = ComponentName(appCtx, MediaContextListenerService::class.java)
            val controllers = runCatching { msm.getActiveSessions(component) }.getOrNull().orEmpty()
                .filter { !it.packageName.isNullOrBlank() && it.packageName != appCtx.packageName }
            val snapshots = collectMediaSnapshotsByPackage(appCtx, controllers)
            TranslatorRuntime.getInstance(appCtx).onActiveMediaSessionsUpdated(snapshots)
        }

        fun resolveFriendlyAppLabel(context: Context, packageName: String): String {
            if (packageName.isBlank()) return ""
            FRIENDLY_APP_LABELS[packageName]?.let { return it }
            return runCatching {
                val pm = context.packageManager
                val appInfo = pm.getApplicationInfo(packageName, 0)
                pm.getApplicationLabel(appInfo)?.toString()?.trim().orEmpty()
            }.getOrDefault("").ifEmpty {
                packageName.substringAfterLast('.').replaceFirstChar { it.uppercaseChar() }
            }
        }

        private fun collectMediaSnapshotsByPackage(
            context: Context,
            controllers: List<MediaController>
        ): List<CapturedContextSnapshot> {
            if (controllers.isEmpty()) return emptyList()

            val bestByPackage = LinkedHashMap<String, Pair<Int, CapturedContextSnapshot>>()
            for (ctrl in controllers) {
                val pkg = ctrl.packageName?.trim().orEmpty()
                if (pkg.isEmpty() || pkg == context.packageName) continue

                val snapshot = extractMediaSnapshot(context, ctrl, pkg)
                val pbState = ctrl.playbackState?.state ?: PlaybackState.STATE_NONE
                val score = when (pbState) {
                    PlaybackState.STATE_PLAYING -> 100
                    PlaybackState.STATE_BUFFERING -> 90
                    PlaybackState.STATE_CONNECTING -> 70
                    PlaybackState.STATE_PAUSED -> 40
                    else -> 20
                } + (if (snapshot.title.isNotEmpty()) 5 else 0) +
                    (if (snapshot.channel.isNotEmpty()) 3 else 0)

                val existing = bestByPackage[pkg]
                if (existing == null || score > existing.first) {
                    bestByPackage[pkg] = score to snapshot
                }
            }

            return bestByPackage.values
                .sortedWith(
                    compareByDescending<Pair<Int, CapturedContextSnapshot>> { it.second.isMediaPlaying }
                        .thenByDescending { it.first }
                        .thenBy { it.second.appLabel.lowercase() }
                )
                .map { it.second }
        }

        private fun extractMediaSnapshot(
            context: Context,
            controller: MediaController,
            pkg: String
        ): CapturedContextSnapshot {
            val md = controller.metadata
            val title = if (md != null) {
                firstNonBlank(
                    md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
                    md.getString(MediaMetadata.METADATA_KEY_TITLE)
                ).let { cleanText(it, 180) }
            } else {
                ""
            }

            val channel = if (md != null) {
                firstNonBlank(
                    md.getString(MediaMetadata.METADATA_KEY_ARTIST),
                    md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE),
                    md.getString(MediaMetadata.METADATA_KEY_AUTHOR),
                    md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
                    md.getString(MediaMetadata.METADATA_KEY_WRITER)
                ).let { cleanText(it, 120) }
            } else {
                ""
            }

            val rawDesc = if (md != null) {
                firstNonBlank(
                    md.getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION),
                    md.getString(MediaMetadata.METADATA_KEY_ALBUM)
                ).let { cleanText(it, 240) }
            } else {
                ""
            }
            val description = if (rawDesc.equals(title, ignoreCase = true) ||
                rawDesc.equals(channel, ignoreCase = true)
            ) {
                ""
            } else {
                rawDesc
            }

            val pbState = controller.playbackState?.state ?: PlaybackState.STATE_NONE
            val isPlaying = pbState == PlaybackState.STATE_PLAYING || pbState == PlaybackState.STATE_BUFFERING
            val tags = extractHashtags("$title $channel $description")

            return CapturedContextSnapshot(
                source = ContextSourceKind.MEDIA_SESSION,
                packageName = pkg,
                appLabel = resolveFriendlyAppLabel(context, pkg),
                title = title,
                channel = channel,
                tags = tags,
                description = description,
                isMediaPlaying = isPlaying,
                updatedAtMs = System.currentTimeMillis()
            )
        }

        private fun isEligibleOngoingNotification(sbn: StatusBarNotification): Boolean {
            val notif = sbn.notification ?: return false
            val isOngoing = sbn.isOngoing || (notif.flags and Notification.FLAG_ONGOING_EVENT) != 0
            if (!isOngoing) return false

            val cat = notif.category.orEmpty()
            // Strict privacy guard: NEVER inspect private chat DMs, social messages, or emails.
            if (cat in DISALLOWED_PRIVATE_CATEGORIES) return false

            val isAllowedCategory = cat == Notification.CATEGORY_CALL ||
                cat == Notification.CATEGORY_TRANSPORT ||
                cat == Notification.CATEGORY_SERVICE

            return isAllowedCategory || (sbn.packageName in ALLOWED_ONGOING_VOICE_STREAM_PACKAGES)
        }

        private fun collectOngoingNotificationSnapshotsByPackage(
            context: Context,
            notifications: List<StatusBarNotification>
        ): List<CapturedContextSnapshot> {
            val ownPkg = context.packageName
            val bestByPackage = LinkedHashMap<String, Pair<Int, CapturedContextSnapshot>>()

            for (sbn in notifications) {
                val pkg = sbn.packageName?.trim().orEmpty()
                if (pkg.isEmpty() || pkg == ownPkg) continue
                if (!isEligibleOngoingNotification(sbn)) continue
                val notif = sbn.notification ?: continue
                val extras = notif.extras ?: continue

                val rawTitle = firstNonBlank(
                    extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                    extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
                ).let { cleanText(it, 160) }

                val rawSub = firstNonBlank(
                    extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
                ).let { cleanText(it, 100) }

                val rawBody = firstNonBlank(
                    extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
                    extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ).let { cleanText(it, 240) }

                if (rawTitle.isEmpty() && rawBody.isEmpty()) continue

                val cat = notif.category.orEmpty()
                val priority = when {
                    cat == Notification.CATEGORY_CALL -> 95
                    pkg in ALLOWED_ONGOING_VOICE_STREAM_PACKAGES -> 80
                    cat == Notification.CATEGORY_TRANSPORT -> 65
                    else -> 40
                }

                val existing = bestByPackage[pkg]
                if (existing == null || priority > existing.first) {
                    val description = if (rawBody.equals(rawTitle, ignoreCase = true)) "" else rawBody
                    val tags = extractHashtags("$rawTitle $rawSub $description")
                    val snapshot = CapturedContextSnapshot(
                        source = ContextSourceKind.NOTIFICATION,
                        packageName = pkg,
                        appLabel = resolveFriendlyAppLabel(context, pkg),
                        title = rawTitle.ifEmpty { description.take(120) },
                        channel = rawSub,
                        tags = tags,
                        description = if (rawTitle.isEmpty()) "" else description,
                        isMediaPlaying = cat == Notification.CATEGORY_CALL || cat == Notification.CATEGORY_TRANSPORT,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    bestByPackage[pkg] = priority to snapshot
                }
            }

            return bestByPackage.values
                .sortedByDescending { it.first }
                .map { it.second }
        }

        private fun firstNonBlank(vararg values: String?): String {
            for (v in values) {
                if (!v.isNullOrBlank()) return v
            }
            return ""
        }

        private fun cleanText(raw: String, maxLen: Int): String {
            if (raw.isBlank()) return ""
            val noUrl = URL_REGEX.replace(raw, " ")
            val noCtrl = CONTROL_CHARS_REGEX.replace(noUrl, " ")
            return MULTI_SPACE_REGEX.replace(noCtrl, " ").trim().take(maxLen)
        }

        private fun extractHashtags(text: String): List<String> {
            if (text.isBlank()) return emptyList()
            return HASHTAG_REGEX.findAll(text)
                .map { it.groupValues[1].trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(8)
                .toList()
        }
    }
}
