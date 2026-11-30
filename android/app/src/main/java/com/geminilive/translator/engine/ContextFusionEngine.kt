package com.geminilive.translator.engine

import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.CapturedContextSnapshot
import com.geminilive.translator.model.ContextFusionState
import com.geminilive.translator.model.ContextSourceKind
import com.geminilive.translator.model.PageContext
import java.util.Locale

/**
 * Pure-Kotlin Strict Single-App Context Fusion Engine.
 *
 * Isolates context signals strictly to the user's selected target application (`config.targetAppPackage`):
 * - L1: Per-package MediaSession (`MEDIA_SESSION`) and ongoing voice/call notifications (`NOTIFICATION`),
 *   strictly filtered to `packageName == config.targetAppPackage` (never reads metadata from other apps).
 * - L3: Zero-permission rolling transcript adaptive matching (`TRANSCRIPT_ADAPTIVE`) running on the
 *   UID-isolated single-app audio stream (high-confidence threshold >= 3.6 + 45s cooldown).
 * - L4: System Share Sheet `ACTION_SEND` (`SHARE_INTENT`) and manual input override (`MANUAL`).
 *
 * Thread-safe and free of Android framework dependencies so all rules are directly JVM-testable.
 */
class ContextFusionEngine(
    private val defaultGlossaryEngine: GlossaryEngine? = null,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val lock = Any()

    private var mediaSnapshotsByPkg: Map<String, CapturedContextSnapshot> = emptyMap()
    private var notificationSnapshotsByPkg: Map<String, CapturedContextSnapshot> = emptyMap()
    private val mediaTitleChangedAtByPkg = HashMap<String, Long>()
    private var activeTargetPackage: String = ""

    private var transcriptSnapshot: CapturedContextSnapshot? = null
    private var shareSnapshot: CapturedContextSnapshot? = null

    private val transcriptBuffer = StringBuilder(L3_ROLLING_WINDOW_CHARS + 128)
    private var activeL3SubClusterIds: Set<String> = emptySet()
    private var lastL3SwitchAtMs: Long = 0L

    /**
     * Updates the tracked target application package and resets L3 adaptive transcript state
     * whenever the selected target app changes.
     */
    fun setTargetAppPackage(packageName: String): Boolean = synchronized(lock) {
        val nextPkg = packageName.trim()
        if (nextPkg == activeTargetPackage) return@synchronized false
        activeTargetPackage = nextPkg
        resetTranscriptBufferLocked()
        true
    }

    /**
     * Replaces the per-package L1 MediaSession snapshot map with all currently active non-self sessions.
     *
     * Resets the L3 rolling transcript buffer if the currently locked target app switched to a new media title.
     */
    fun updateMediaSnapshots(snapshots: List<CapturedContextSnapshot>): Boolean = synchronized(lock) {
        val nextMap = LinkedHashMap<String, CapturedContextSnapshot>()
        for (raw in snapshots) {
            val normalized = normalizeSnapshot(raw, ContextSourceKind.MEDIA_SESSION) ?: continue
            val pkg = normalized.packageName
            if (pkg.isEmpty()) continue
            val existing = nextMap[pkg]
            if (existing == null || shouldPreferSnapshot(existing, normalized)) {
                nextMap[pkg] = normalized
            }
        }

        val prevMap = mediaSnapshotsByPkg
        var targetTitleChanged = false
        for ((pkg, snap) in nextMap) {
            val prev = prevMap[pkg]
            val titleDiffers = prev == null || !prev.title.equals(snap.title, ignoreCase = true)
            if (titleDiffers) {
                mediaTitleChangedAtByPkg[pkg] = snap.updatedAtMs
                if (activeTargetPackage.isNotEmpty() && pkg.equals(activeTargetPackage, ignoreCase = true)) {
                    if (prev != null && prev.title.isNotBlank() && snap.title.isNotBlank()) {
                        targetTitleChanged = true
                    } else if (prev == null && snap.title.isNotBlank()) {
                        targetTitleChanged = true
                    }
                }
            }
        }
        // Remove stale title-change markers for packages that no longer have an active session
        val activeKeys = nextMap.keys
        mediaTitleChangedAtByPkg.keys.retainAll(activeKeys)

        if (targetTitleChanged) {
            resetTranscriptBufferLocked()
        }

        val changed = prevMap != nextMap
        mediaSnapshotsByPkg = nextMap
        changed
    }

    /**
     * Replaces the per-package L1 ongoing voice/call notification snapshot map.
     *
     * Resets L3 transcript state if the locked target app has no active MediaSession and its notification title changed.
     */
    fun updateNotificationSnapshots(snapshots: List<CapturedContextSnapshot>): Boolean = synchronized(lock) {
        val nextMap = LinkedHashMap<String, CapturedContextSnapshot>()
        for (raw in snapshots) {
            val normalized = normalizeSnapshot(raw, ContextSourceKind.NOTIFICATION) ?: continue
            val pkg = normalized.packageName
            if (pkg.isEmpty()) continue
            val existing = nextMap[pkg]
            if (existing == null || shouldPreferSnapshot(existing, normalized)) {
                nextMap[pkg] = normalized
            }
        }

        val prevMap = notificationSnapshotsByPkg
        if (activeTargetPackage.isNotEmpty() && !mediaSnapshotsByPkg.containsKey(activeTargetPackage)) {
            val prevNotif = prevMap[activeTargetPackage]
            val nextNotif = nextMap[activeTargetPackage]
            if (prevNotif != null && nextNotif != null &&
                prevNotif.title.isNotBlank() && nextNotif.title.isNotBlank() &&
                !prevNotif.title.equals(nextNotif.title, ignoreCase = true)
            ) {
                resetTranscriptBufferLocked()
            }
        }

        val changed = prevMap != nextMap
        notificationSnapshotsByPkg = nextMap
        changed
    }

    fun getMediaSnapshotsByPackage(): Map<String, CapturedContextSnapshot> = synchronized(lock) {
        LinkedHashMap(mediaSnapshotsByPkg)
    }

    fun getNotificationSnapshotsByPackage(): Map<String, CapturedContextSnapshot> = synchronized(lock) {
        LinkedHashMap(notificationSnapshotsByPkg)
    }

    /**
     * Updates the latest L4 Share Intent snapshot directly.
     */
    fun updateShareSnapshot(snapshot: CapturedContextSnapshot?): Boolean = synchronized(lock) {
        val normalized = normalizeSnapshot(snapshot, ContextSourceKind.SHARE_INTENT)
        val prev = shareSnapshot
        if (prev == normalized) return@synchronized false
        if (normalized != null) {
            resetTranscriptBufferLocked()
        }
        shareSnapshot = normalized
        true
    }

    /**
     * Parses an Android `ACTION_SEND` share payload and stores it as the active L4 snapshot.
     *
     * @return the stored [CapturedContextSnapshot], or `null` if no usable text was found.
     */
    fun applyShareIntent(
        subject: String?,
        text: String?,
        nowMs: Long = clockMs()
    ): CapturedContextSnapshot? {
        val parsed = parseShareIntent(subject, text, nowMs) ?: return null
        updateShareSnapshot(parsed)
        return parsed
    }

    /**
     * Feeds a finalized or interim transcript chunk from the UID-isolated audio stream
     * into the L3 zero-permission adaptive matcher.
     *
     * Maintains a rolling ~500-char window, evaluates [GlossaryEngine.matchPageContext] against
     * `PageContext(description = window)`, requires high-confidence `score >= 3.6`, and enforces
     * a 45-second cooldown between topic switches to prevent thrashing.
     *
     * @return `true` only when the active L3 matched sub-cluster set actually changed.
     */
    fun onTranscriptChunk(
        original: String,
        translation: String,
        glossaryEngine: GlossaryEngine,
        nowMs: Long = clockMs()
    ): Boolean = synchronized(lock) {
        val cleanOrig = cleanSnippet(original, maxLen = 240)
        val cleanTrans = cleanSnippet(translation, maxLen = 240)
        if (cleanOrig.isEmpty() && cleanTrans.isEmpty()) return@synchronized false

        val piece = when {
            cleanOrig.isNotEmpty() && cleanTrans.isNotEmpty() && !SubtitleMerger.isEchoDuplicate(cleanOrig, cleanTrans) ->
                "$cleanOrig $cleanTrans"
            cleanOrig.isNotEmpty() -> cleanOrig
            else -> cleanTrans
        }

        if (transcriptBuffer.isNotEmpty()) {
            transcriptBuffer.append(' ')
        }
        transcriptBuffer.append(piece)

        if (transcriptBuffer.length > L3_ROLLING_WINDOW_CHARS) {
            val excess = transcriptBuffer.length - L3_ROLLING_WINDOW_CHARS
            val nextSpace = transcriptBuffer.indexOf(" ", excess)
            val cutAt = if (nextSpace in excess..(excess + 32)) nextSpace + 1 else excess
            transcriptBuffer.delete(0, cutAt)
        }

        val windowText = transcriptBuffer.toString().trim()
        if (windowText.length < L3_MIN_WINDOW_CHARS) return@synchronized false

        val match = glossaryEngine.matchPageContext(PageContext(description = windowText))
        val highConfidence = match.matchedSubClusters.filter { it.score >= L3_HIGH_CONFIDENCE_THRESHOLD }
        if (highConfidence.isEmpty()) return@synchronized false

        val candidateIds = highConfidence.take(3).map { it.id }.toSet()
        if (candidateIds == activeL3SubClusterIds) {
            transcriptSnapshot = CapturedContextSnapshot(
                source = ContextSourceKind.TRANSCRIPT_ADAPTIVE,
                title = "",
                channel = "",
                tags = emptyList(),
                description = windowText,
                updatedAtMs = nowMs
            )
            return@synchronized false
        }

        if (lastL3SwitchAtMs > 0L && (nowMs - lastL3SwitchAtMs) < L3_SWITCH_COOLDOWN_MS) {
            return@synchronized false
        }

        activeL3SubClusterIds = candidateIds
        lastL3SwitchAtMs = nowMs
        transcriptSnapshot = CapturedContextSnapshot(
            source = ContextSourceKind.TRANSCRIPT_ADAPTIVE,
            title = "",
            channel = "",
            tags = emptyList(),
            description = windowText,
            updatedAtMs = nowMs
        )
        true
    }

    /**
     * Resets the L3 rolling transcript buffer, cooldown timer, and L3 snapshot.
     */
    fun resetTranscriptBuffer() = synchronized(lock) {
        resetTranscriptBufferLocked()
    }

    /**
     * Clears all cached auto-detected context snapshots (L1 maps, L3 transcript, L4 share).
     * Does not touch persisted `config.manualContext` or `config.targetAppPackage`.
     */
    fun clearAutoContexts() = synchronized(lock) {
        mediaSnapshotsByPkg = emptyMap()
        notificationSnapshotsByPkg = emptyMap()
        mediaTitleChangedAtByPkg.clear()
        shareSnapshot = null
        resetTranscriptBufferLocked()
    }

    /**
     * Resolves the effective [ContextFusionState] under strict single-app isolation.
     *
     * Priority:
     * 1. `config.manualContext` (L4 manual override)
     * 2. `shareSnapshot` (L4 share intent, if fresh and not superseded by a newer media title switch on `targetPkg`)
     * 3. Locked `targetPkg` L1 (`mediaSnapshotsByPkg[targetPkg]` preferred, falling back to `notificationSnapshotsByPkg[targetPkg]`)
     * 4. L3 zero-permission adaptive transcript matching (`transcriptSnapshot`, when L1/L4 are empty or match zero sub-clusters)
     */
    fun resolve(
        config: AppConfig,
        glossaryEngineOverride: GlossaryEngine? = null
    ): ContextFusionState = synchronized(lock) {
        val engine = glossaryEngineOverride ?: defaultGlossaryEngine
        val targetPkg = config.targetAppPackage.trim()
        val targetAppLabelFallback = config.targetAppLabel.trim()

        // Automatically reset L3 buffer if the locked target app changed since last resolve
        if (targetPkg != activeTargetPackage) {
            activeTargetPackage = targetPkg
            resetTranscriptBufferLocked()
        }

        val manualCtx = config.toPageContext()

        // Strict single-app L1 lookup: ONLY inspect the locked targetPkg; NEVER touch any other package.
        val l1: CapturedContextSnapshot? = if (targetPkg.isNotEmpty() && config.enableMediaSessionContext) {
            mediaSnapshotsByPkg[targetPkg]?.takeIf { !it.isEmpty() }
                ?: notificationSnapshotsByPkg[targetPkg]?.takeIf { !it.isEmpty() }
        } else {
            null
        }

        val l1TitleChangeAtMs = if (targetPkg.isNotEmpty()) {
            mediaTitleChangedAtByPkg[targetPkg] ?: l1?.updatedAtMs ?: 0L
        } else {
            0L
        }

        val share = shareSnapshot?.takeIf { !it.isEmpty() }
        val l3 = if (config.enableTranscriptAutoMatch) transcriptSnapshot?.takeIf { !it.isEmpty() } else null

        var autoCandidate: ContextFusionState? = when {
            share != null && (l1 == null || share.updatedAtMs >= l1TitleChangeAtMs) -> {
                ContextFusionState(
                    effectivePageContext = share.toPageContext(),
                    primarySource = ContextSourceKind.SHARE_INTENT,
                    sourceLabel = ContextSourceKind.SHARE_INTENT.defaultLabel,
                    activeAppLabel = share.appLabel.ifBlank { targetAppLabelFallback },
                    hasAutoDetectedContext = true
                )
            }
            l1 != null -> {
                ContextFusionState(
                    effectivePageContext = l1.toPageContext(),
                    primarySource = l1.source,
                    sourceLabel = l1.source.defaultLabel,
                    activeAppLabel = l1.appLabel.ifBlank { targetAppLabelFallback },
                    hasAutoDetectedContext = true
                )
            }
            else -> null
        }

        // L3 Zero-Permission Adaptive Transcript Fallback:
        // Applies when locked target app has no L1/L4 context OR when L1/L4 matched zero sub-clusters.
        if (l3 != null) {
            if (autoCandidate == null) {
                autoCandidate = ContextFusionState(
                    effectivePageContext = l3.toPageContext(),
                    primarySource = ContextSourceKind.TRANSCRIPT_ADAPTIVE,
                    sourceLabel = ContextSourceKind.TRANSCRIPT_ADAPTIVE.defaultLabel,
                    activeAppLabel = targetAppLabelFallback,
                    hasAutoDetectedContext = true
                )
            } else if (engine != null) {
                val baseMatch = engine.matchPageContext(autoCandidate.effectivePageContext)
                if (baseMatch.matchedSubClusters.isEmpty()) {
                    val baseCtx = autoCandidate.effectivePageContext
                    val mergedDesc = joinDistinctText(baseCtx.description, l3.description, maxLen = 520)
                    autoCandidate = ContextFusionState(
                        effectivePageContext = baseCtx.copy(description = mergedDesc),
                        primarySource = ContextSourceKind.TRANSCRIPT_ADAPTIVE,
                        sourceLabel = ContextSourceKind.TRANSCRIPT_ADAPTIVE.defaultLabel,
                        activeAppLabel = autoCandidate.activeAppLabel.ifBlank { targetAppLabelFallback },
                        hasAutoDetectedContext = true
                    )
                }
            }
        }

        // Manual input has top priority (overriding title while preserving locked-app tags/channel/description)
        if (!manualCtx.isEmpty()) {
            return@synchronized if (autoCandidate == null) {
                ContextFusionState(
                    effectivePageContext = manualCtx,
                    primarySource = ContextSourceKind.MANUAL,
                    sourceLabel = ContextSourceKind.MANUAL.defaultLabel,
                    activeAppLabel = targetAppLabelFallback,
                    hasAutoDetectedContext = false
                )
            } else {
                val autoCtx = autoCandidate.effectivePageContext
                val mergedTags = mergeTags(manualCtx.tags, autoCtx.tags)
                val mergedDesc = joinDistinctText(manualCtx.description, autoCtx.description, maxLen = 460)
                ContextFusionState(
                    effectivePageContext = PageContext(
                        title = manualCtx.title.ifBlank { autoCtx.title },
                        channel = autoCtx.channel,
                        tags = mergedTags,
                        description = mergedDesc
                    ),
                    primarySource = ContextSourceKind.MANUAL,
                    sourceLabel = ContextSourceKind.MANUAL.defaultLabel,
                    activeAppLabel = autoCandidate.activeAppLabel.ifBlank { targetAppLabelFallback },
                    hasAutoDetectedContext = true
                )
            }
        }

        autoCandidate ?: ContextFusionState.EMPTY
    }

    private fun shouldPreferSnapshot(
        existing: CapturedContextSnapshot,
        candidate: CapturedContextSnapshot
    ): Boolean {
        if (candidate.isMediaPlaying && !existing.isMediaPlaying) return true
        if (!candidate.isMediaPlaying && existing.isMediaPlaying) return false
        return candidate.updatedAtMs >= existing.updatedAtMs
    }

    private fun normalizeSnapshot(
        raw: CapturedContextSnapshot?,
        defaultSource: ContextSourceKind
    ): CapturedContextSnapshot? {
        if (raw == null || raw.isEmpty()) return null
        val cleanTitle = cleanSnippet(raw.title, maxLen = 160)
        val cleanChannel = cleanSnippet(raw.channel, maxLen = 80)
        val cleanDesc = cleanSnippet(raw.description, maxLen = 400)
        val extractedTags = mergeTags(
            raw.tags.map { cleanSnippet(it.removePrefix("#"), maxLen = 30) },
            extractHashtags(raw.title),
            extractHashtags(raw.description)
        )
        val normalized = CapturedContextSnapshot(
            source = if (raw.source == ContextSourceKind.NONE) defaultSource else raw.source,
            packageName = raw.packageName.trim(),
            appLabel = cleanSnippet(raw.appLabel, maxLen = 40),
            title = cleanTitle,
            channel = cleanChannel,
            tags = extractedTags,
            description = if (cleanDesc.equals(cleanTitle, ignoreCase = true)) "" else cleanDesc,
            isMediaPlaying = raw.isMediaPlaying,
            updatedAtMs = if (raw.updatedAtMs > 0L) raw.updatedAtMs else clockMs()
        )
        return if (normalized.isEmpty()) null else normalized
    }

    private fun resetTranscriptBufferLocked() {
        transcriptBuffer.setLength(0)
        transcriptSnapshot = null
        activeL3SubClusterIds = emptySet()
        lastL3SwitchAtMs = 0L
    }

    companion object {
        const val L3_ROLLING_WINDOW_CHARS: Int = 500
        const val L3_MIN_WINDOW_CHARS: Int = 12
        const val L3_HIGH_CONFIDENCE_THRESHOLD: Double = 3.6
        const val L3_SWITCH_COOLDOWN_MS: Long = 45_000L
        const val MAX_MERGED_TAGS: Int = 10

        private val CONTROL_CHARS_REGEX = Regex("[\\u200B-\\u200D\\uFEFF\\x00-\\x1F\\x7F]")
        private val URL_REGEX = Regex("https?://[^\\s\"'<>\\)\\]]+", RegexOption.IGNORE_CASE)
        private val WWW_URL_REGEX = Regex("\\bwww\\.[^\\s\"'<>\\)\\]]+", RegexOption.IGNORE_CASE)
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val MORE_SUFFIX_REGEX = Regex(
            "(?:\\s*(?:\\.\\.\\.|…)\\s*(?:more|显示更多|展开更多)|\\s*(?:Show more|Show less|展开|收起))+\\s*$",
            RegexOption.IGNORE_CASE
        )
        private val HASHTAG_REGEX = Regex("#([^\\s#.,!?;:()\\[\\]{}\"'<>【】「」『』/\\\\]{1,30})")
        private val HANDLE_REGEX = Regex("(?:^|[\\s(\\[【「『（])(@[A-Za-z0-9_]{2,30})")
        private val YOUTUBE_WATCH_WRAP_REGEX = Regex(
            "^Watch\\s+[\"“](.+?)[\"”]\\s+on\\s+YouTube\\s*$",
            RegexOption.IGNORE_CASE
        )
        private val TWITCH_WATCH_WRAP_REGEX = Regex(
            "^Watch\\s+(.+?)\\s+with\\s+me\\s+on\\s+Twitch!?\\s*$",
            RegexOption.IGNORE_CASE
        )
        private val X_POST_AUTHOR_REGEX = Regex(
            "^(.{1,48}?)\\s+on\\s+(?:X|Twitter):\\s*[\"“](.+?)[\"”]?\\s*$",
            RegexOption.IGNORE_CASE
        )
        private val PLATFORM_TITLE_SUFFIX_REGEX = Regex(
            "(?:\\s*[-_|—]\\s*(?:YouTube|Twitch|bilibili|哔哩哔哩(?:_bilibili|\\s*\\([^)]*\\)[^$]*bilibili)?|ニコニコ動画|Niconico|X|Twitter))+\\s*$",
            RegexOption.IGNORE_CASE
        )
        private val BILIBILI_UP_REGEX = Regex("UP主[:：]\\s*([^\\s/|,，]+)")

        /**
         * Strips URLs, control characters, and UI boilerplate, collapsing whitespace into a clean snippet.
         */
        fun cleanSnippet(raw: String?, maxLen: Int = 360): String {
            if (raw.isNullOrEmpty()) return ""
            var s = CONTROL_CHARS_REGEX.replace(raw, " ")
            s = URL_REGEX.replace(s, " ")
            s = WWW_URL_REGEX.replace(s, " ")
            s = MULTI_SPACE_REGEX.replace(s, " ").trim()
            s = MORE_SUFFIX_REGEX.replace(s, "").trim()
            return if (maxLen > 0) s.take(maxLen).trim() else s
        }

        /**
         * Extracts deduplicated `#hashtags` (without leading `#`), stripping URLs first so
         * URL fragments like `#t=10` are never mistaken for hashtags.
         */
        fun extractHashtags(text: String?): List<String> {
            if (text.isNullOrBlank()) return emptyList()
            val withoutUrls = WWW_URL_REGEX.replace(URL_REGEX.replace(text, " "), " ")
            val seen = HashSet<String>()
            val out = ArrayList<String>(8)
            for (match in HASHTAG_REGEX.findAll(withoutUrls)) {
                val tag = CONTROL_CHARS_REGEX.replace(match.groupValues[1], "").trim().take(30)
                if (tag.isEmpty()) continue
                val key = tag.lowercase(Locale.ROOT)
                if (seen.add(key)) {
                    out.add(tag)
                    if (out.size >= MAX_MERGED_TAGS) break
                }
            }
            return out
        }

        /**
         * Parses Android `Intent.ACTION_SEND` (`EXTRA_SUBJECT` + `EXTRA_TEXT`) shared payloads
         * from YouTube, Bilibili, X/Twitter, Twitch, Discord, Niconico, or Chrome.
         */
        fun parseShareIntent(
            subject: String?,
            text: String?,
            nowMs: Long = System.currentTimeMillis()
        ): CapturedContextSnapshot? {
            val rawCombined = listOfNotNull(subject, text).joinToString("\n")
            if (rawCombined.isBlank()) return null

            val appLabel = detectAppLabelFromUrl(rawCombined)
            val tags = mergeTags(extractHashtags(subject), extractHashtags(text))

            var cleanedSubject = normalizeSharedHeadline(cleanSnippet(subject, maxLen = 160))
            val cleanedTextLines = (text ?: "")
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .split('\n')
                .map { cleanSnippet(it, maxLen = 280) }
                .filter { it.isNotEmpty() }

            var channel = ""
            val bodyLines = ArrayList<String>(cleanedTextLines.size)
            for (line in cleanedTextLines) {
                val xMatch = X_POST_AUTHOR_REGEX.find(line)
                if (xMatch != null) {
                    if (channel.isEmpty()) channel = xMatch.groupValues[1].trim().take(52)
                    val quoteBody = xMatch.groupValues[2].trim().trimEnd('"', '”')
                    if (quoteBody.isNotEmpty()) bodyLines.add(quoteBody)
                    continue
                }
                val twitchMatch = TWITCH_WATCH_WRAP_REGEX.find(line)
                if (twitchMatch != null) {
                    if (channel.isEmpty()) channel = twitchMatch.groupValues[1].trim().take(52)
                    continue
                }
                val biliUp = BILIBILI_UP_REGEX.find(line)
                if (biliUp != null && channel.isEmpty()) {
                    channel = biliUp.groupValues[1].trim().take(52)
                }
                bodyLines.add(normalizeSharedHeadline(line))
            }

            if (channel.isEmpty()) {
                val handleMatch = HANDLE_REGEX.find(
                    WWW_URL_REGEX.replace(URL_REGEX.replace(rawCombined, " "), " ")
                )
                if (handleMatch != null) {
                    channel = handleMatch.groupValues[1].trim().take(52)
                }
            }

            if (cleanedSubject.isEmpty() && bodyLines.isNotEmpty()) {
                cleanedSubject = bodyLines.removeAt(0).take(140)
            }

            val remainingDesc = bodyLines
                .filter { !it.equals(cleanedSubject, ignoreCase = true) }
                .joinToString(" ")
                .take(360)
                .trim()

            if (cleanedSubject.isEmpty() && channel.isEmpty() && tags.isEmpty() && remainingDesc.isEmpty()) {
                return null
            }

            return CapturedContextSnapshot(
                source = ContextSourceKind.SHARE_INTENT,
                packageName = "",
                appLabel = appLabel,
                title = cleanedSubject,
                channel = channel,
                tags = tags,
                description = remainingDesc,
                isMediaPlaying = false,
                updatedAtMs = nowMs
            )
        }

        private fun normalizeSharedHeadline(raw: String): String {
            if (raw.isEmpty()) return ""
            var s = raw
            YOUTUBE_WATCH_WRAP_REGEX.find(s)?.let { m ->
                s = m.groupValues[1].trim()
            }
            val stripped = PLATFORM_TITLE_SUFFIX_REGEX.replace(s, "").trim()
            if (stripped.isNotEmpty()) s = stripped
            return s.take(140)
        }

        private fun detectAppLabelFromUrl(raw: String): String {
            val lower = raw.lowercase(Locale.ROOT)
            return when {
                "youtu.be/" in lower || "youtube.com/" in lower -> "YouTube"
                "bilibili.com/" in lower || "b23.tv/" in lower -> "哔哩哔哩"
                "x.com/" in lower || "twitter.com/" in lower -> "X"
                "twitch.tv/" in lower -> "Twitch"
                "discord.com/" in lower || "discord.gg/" in lower -> "Discord"
                "nicovideo.jp/" in lower || "nico.ms/" in lower -> "Niconico"
                else -> ""
            }
        }

        private fun mergeTags(vararg lists: List<String>): List<String> {
            val seen = HashSet<String>()
            val out = ArrayList<String>(MAX_MERGED_TAGS)
            for (list in lists) {
                for (raw in list) {
                    val clean = raw.trim().removePrefix("#").trim().take(30)
                    if (clean.isEmpty()) continue
                    if (seen.add(clean.lowercase(Locale.ROOT))) {
                        out.add(clean)
                        if (out.size >= MAX_MERGED_TAGS) return out
                    }
                }
            }
            return out
        }

        private fun joinDistinctText(primary: String, secondary: String, maxLen: Int): String {
            val a = primary.trim()
            val b = secondary.trim()
            val combined = when {
                a.isEmpty() -> b
                b.isEmpty() -> a
                a.contains(b, ignoreCase = true) -> a
                b.contains(a, ignoreCase = true) -> b
                else -> "$a $b"
            }
            return if (maxLen > 0) combined.take(maxLen).trim() else combined
        }
    }
}
