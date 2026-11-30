package com.geminilive.translator.engine

import com.geminilive.translator.model.DisplayMode
import com.geminilive.translator.model.SubtitleEntry
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Streaming bilingual subtitle timeline aligner and sentence committer.
 *
 * Mirrors the browser extension v1.3.0 subtitle engine:
 * - Aligns asynchronous `inputTranscription` (original) and `outputTranscription` (translation)
 * - Normalizes extraneous spaces between CJK/Kana/CJK-punctuation characters with zero-width lookahead
 * - Deduplicates target-language echo (`original == translation` after punctuation/space folding)
 * - Commits sentences on terminal punctuation, clause+length boundaries, max length,
 *   turnComplete/interrupted signals, grace timers, and silence boundaries
 * - Retains up to [maxHistory] (default 500) committed entries for in-app transcript history
 *   while exposing a compact tail slice for the floating overlay
 */
class SubtitleMerger(
    private val maxHistory: Int = MAX_HISTORY_ENTRIES,
    private val clockMs: () -> Long = System::currentTimeMillis,
    scheduler: DelayedScheduler? = null,
    private val onStateChanged: ((Snapshot) -> Unit)? = null
) {
    interface Cancellable {
        fun cancel()
    }

    interface DelayedScheduler {
        fun schedule(delayMs: Long, task: Runnable): Cancellable
        fun scheduleAtFixedRate(initialDelayMs: Long, periodMs: Long, task: Runnable): Cancellable
        fun shutdown() {}
    }

    data class Snapshot(
        val entries: List<SubtitleEntry>,
        val streamingEntry: SubtitleEntry?,
        val detectedSourceLang: String,
        val committedCount: Int
    ) {
        fun overlayTail(maxEntries: Int = DEFAULT_OVERLAY_TAIL_COUNT): List<SubtitleEntry> {
            val limit = maxEntries.coerceAtLeast(1)
            return if (entries.size <= limit) entries else entries.subList(entries.size - limit, entries.size)
        }
    }

    private class ExecutorDelayedScheduler : DelayedScheduler {
        private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "GeminiSubtitleMerger").apply { isDaemon = true }
        }

        override fun schedule(delayMs: Long, task: Runnable): Cancellable {
            val future: ScheduledFuture<*> = executor.schedule(task, delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            return object : Cancellable {
                override fun cancel() {
                    future.cancel(false)
                }
            }
        }

        override fun scheduleAtFixedRate(initialDelayMs: Long, periodMs: Long, task: Runnable): Cancellable {
            val future: ScheduledFuture<*> = executor.scheduleAtFixedRate(
                task,
                initialDelayMs.coerceAtLeast(0L),
                periodMs.coerceAtLeast(50L),
                TimeUnit.MILLISECONDS
            )
            return object : Cancellable {
                override fun cancel() {
                    future.cancel(false)
                }
            }
        }

        override fun shutdown() {
            executor.shutdownNow()
        }
    }

    private val lock = Any()
    private val ownsScheduler: Boolean = scheduler == null
    private val delayedScheduler: DelayedScheduler = scheduler ?: ExecutorDelayedScheduler()

    private val history = ArrayDeque<SubtitleEntry>()
    private var nextEntryId: Long = 1L
    private var activeStreamingId: Long? = null
    private var activeStreamingStartedAt: Long = 0L

    private var currentOrigBuffer: String = ""
    private var currentTransBuffer: String = ""
    private var lastTransTerminalAt: Long = 0L
    private var lastTranscriptionAtMs: Long = 0L
    private var detectedSourceLang: String = "auto"
    private var committedCount: Int = 0

    private var currentDisplayMode: DisplayMode = DisplayMode.BILINGUAL
    private var currentSourceLang: String = "自动识别 (Auto Detect)"

    private var commitGraceTask: Cancellable? = null
    private var pendingCommitReason: String = ""
    private var silenceWatchTask: Cancellable? = null
    private var isClosed: Boolean = false

    fun updateDisplayMode(displayMode: DisplayMode) {
        synchronized(lock) {
            currentDisplayMode = displayMode
        }
    }

    fun updateSourceLang(sourceLang: String) {
        synchronized(lock) {
            currentSourceLang = sourceLang
        }
    }

    fun startSilenceWatcher() {
        synchronized(lock) {
            if (isClosed) return
            silenceWatchTask?.cancel()
            silenceWatchTask = delayedScheduler.scheduleAtFixedRate(
                SILENCE_CHECK_INTERVAL_MS,
                SILENCE_CHECK_INTERVAL_MS
            ) {
                checkSilenceFlush()
            }
        }
    }

    fun stopSilenceWatcher() {
        synchronized(lock) {
            silenceWatchTask?.cancel()
            silenceWatchTask = null
        }
    }

    fun hasPendingTranscript(): Boolean = synchronized(lock) {
        currentOrigBuffer.isNotBlank() || currentTransBuffer.isNotBlank() || commitGraceTask != null
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        buildSnapshotLocked()
    }

    fun getOverlayTail(maxCount: Int = DEFAULT_OVERLAY_TAIL_COUNT): List<SubtitleEntry> {
        return snapshot().overlayTail(maxCount)
    }

    fun onOriginalDelta(
        text: String,
        displayMode: DisplayMode = currentDisplayMode,
        sourceLang: String = currentSourceLang
    ): Snapshot {
        val snap: Snapshot? = synchronized(lock) {
            currentDisplayMode = displayMode
            currentSourceLang = sourceLang
            if (text.isEmpty()) return@synchronized null
            if (text.isBlank() && currentOrigBuffer.isBlank()) return@synchronized null

            val tNow = clockMs()
            // If previous sentence already had original + terminal-punctuated translation and >220ms elapsed,
            // treat this incoming non-punctuation original token as the start of the next sentence.
            if (currentOrigBuffer.trim().length >= 2 &&
                currentTransBuffer.isNotEmpty() &&
                bufferEndsWithTerminal(currentTransBuffer) &&
                lastTransTerminalAt > 0L &&
                (tNow - lastTransTerminalAt) > NEXT_SENTENCE_ORIG_GAP_MS &&
                !ONLY_PUNCT_SPACE_REGEX.matches(text)
            ) {
                commitCurrentLineLocked(force = false, reason = "punctuation-orig-next", displayMode = displayMode)
            }

            cancelCommitGraceLocked()
            ensureStreamingIdLocked(tNow)
            lastTranscriptionAtMs = tNow
            currentOrigBuffer = normalizeCjkSpacing(currentOrigBuffer + text)

            if (sourceLang.contains("自动识别") || sourceLang.contains("auto", ignoreCase = true)) {
                val detected = GeminiLiveProtocol.detectLanguageFromText(currentOrigBuffer)
                if (detected != "auto" && detected != detectedSourceLang) {
                    detectedSourceLang = detected
                }
            }

            maybeCommitByBoundaryLocked(displayMode)
            buildSnapshotLocked()
        }
        val result = snap ?: snapshot()
        if (snap != null) notifyStateChanged(result)
        return result
    }

    fun onTranslationDelta(
        text: String,
        displayMode: DisplayMode = currentDisplayMode
    ): Snapshot {
        val snap: Snapshot? = synchronized(lock) {
            currentDisplayMode = displayMode
            if (text.isEmpty()) return@synchronized null
            if (text.isBlank() && currentTransBuffer.isBlank()) return@synchronized null

            cancelCommitGraceLocked()
            // If previous translation already ended with terminal punctuation, new translation begins a new line.
            if (currentTransBuffer.isNotEmpty() && bufferEndsWithTerminal(currentTransBuffer)) {
                commitCurrentLineLocked(force = false, reason = "punctuation-next", displayMode = displayMode)
            }

            val tNow = clockMs()
            ensureStreamingIdLocked(tNow)
            lastTranscriptionAtMs = tNow
            currentTransBuffer = normalizeCjkSpacing(currentTransBuffer + text)

            if (bufferEndsWithTerminal(currentTransBuffer)) {
                if (lastTransTerminalAt == 0L) lastTransTerminalAt = tNow
            } else {
                lastTransTerminalAt = 0L
            }

            maybeCommitByBoundaryLocked(displayMode)
            buildSnapshotLocked()
        }
        val result = snap ?: snapshot()
        if (snap != null) notifyStateChanged(result)
        return result
    }

    fun onTurnComplete(
        isDrainingSession: Boolean = false,
        displayMode: DisplayMode = currentDisplayMode
    ): Snapshot {
        val snap: Snapshot? = synchronized(lock) {
            currentDisplayMode = displayMode
            var changed = false
            if (isDrainingSession) {
                if (currentOrigBuffer.isNotBlank() || currentTransBuffer.isNotBlank()) {
                    commitCurrentLineLocked(force = true, reason = "drain-turn-complete", displayMode = displayMode)
                    changed = true
                }
            } else {
                val transTrimmed = currentTransBuffer.trim()
                val origTrimmed = currentOrigBuffer.trim()
                when {
                    bufferEndsWithTerminal(currentTransBuffer) || transTrimmed.length >= 20 -> {
                        commitCurrentLineLocked(force = false, reason = "turn-complete", displayMode = displayMode)
                        changed = true
                    }
                    transTrimmed.isNotEmpty() -> {
                        scheduleCommitLocked("turn-complete-idle", TURN_COMPLETE_GRACE_MS, displayMode)
                    }
                    displayMode == DisplayMode.ORIG_ONLY && origTrimmed.isNotEmpty() -> {
                        commitCurrentLineLocked(force = false, reason = "turn-complete-orig", displayMode = displayMode)
                        changed = true
                    }
                }
            }
            if (changed) buildSnapshotLocked() else null
        }
        val result = snap ?: snapshot()
        if (snap != null) notifyStateChanged(result)
        return result
    }

    fun onInterrupted(displayMode: DisplayMode = currentDisplayMode): Snapshot {
        return commitCurrentLine(force = true, reason = "interrupted", displayMode = displayMode)
    }

    fun commitCurrentLine(
        force: Boolean = false,
        reason: String = "manual",
        displayMode: DisplayMode = currentDisplayMode
    ): Snapshot {
        val snap: Snapshot? = synchronized(lock) {
            currentDisplayMode = displayMode
            val committed = commitCurrentLineLocked(force = force, reason = reason, displayMode = displayMode)
            if (committed != null || force) buildSnapshotLocked() else null
        }
        val result = snap ?: snapshot()
        if (snap != null) notifyStateChanged(result)
        return result
    }

    /**
     * Checks silence idle threshold and commits pending buffered text if speech paused.
     */
    fun checkSilenceFlush(displayMode: DisplayMode = currentDisplayMode): Snapshot? {
        val snap: Snapshot? = synchronized(lock) {
            if (isClosed) return@synchronized null
            val lastAt = lastTranscriptionAtMs
            if (lastAt <= 0L) return@synchronized null
            val idle = clockMs() - lastAt
            val trans = currentTransBuffer.trim()
            val orig = currentOrigBuffer.trim()
            var changed = false

            if (idle > SILENCE_COMMIT_MS && (trans.isNotEmpty() || orig.isNotEmpty())) {
                if (trans.length >= 2) {
                    if (commitCurrentLineLocked(force = false, reason = "silence", displayMode = displayMode) != null) {
                        changed = true
                    }
                } else if (trans.isEmpty() && orig.length >= 2 && idle > SILENCE_ORIG_ONLY_COMMIT_MS) {
                    if (commitCurrentLineLocked(force = true, reason = "silence-orig-only", displayMode = displayMode) != null) {
                        changed = true
                    }
                }
            }
            if (idle > EMPTY_PLACEHOLDER_CLEAR_MS && activeStreamingId != null && orig.isEmpty() && trans.isEmpty()) {
                activeStreamingId = null
                activeStreamingStartedAt = 0L
                changed = true
            }
            if (changed) buildSnapshotLocked() else null
        }
        if (snap != null) notifyStateChanged(snap)
        return snap
    }

    fun clear(): Snapshot {
        val snap = synchronized(lock) {
            cancelCommitGraceLocked()
            history.clear()
            currentOrigBuffer = ""
            currentTransBuffer = ""
            activeStreamingId = null
            activeStreamingStartedAt = 0L
            lastTransTerminalAt = 0L
            lastTranscriptionAtMs = 0L
            detectedSourceLang = "auto"
            committedCount = 0
            buildSnapshotLocked()
        }
        notifyStateChanged(snap)
        return snap
    }

    fun close() {
        synchronized(lock) {
            isClosed = true
            cancelCommitGraceLocked()
            silenceWatchTask?.cancel()
            silenceWatchTask = null
        }
        if (ownsScheduler) {
            delayedScheduler.shutdown()
        }
    }

    private fun ensureStreamingIdLocked(nowMs: Long) {
        if (activeStreamingId == null) {
            activeStreamingId = nextEntryId++
            activeStreamingStartedAt = nowMs
        }
    }

    private fun cancelCommitGraceLocked() {
        commitGraceTask?.cancel()
        commitGraceTask = null
        pendingCommitReason = ""
    }

    private fun scheduleCommitLocked(reason: String, delayMs: Long, displayMode: DisplayMode) {
        if (isClosed) return
        pendingCommitReason = reason
        commitGraceTask?.cancel()
        commitGraceTask = delayedScheduler.schedule(delayMs) {
            val snap: Snapshot? = synchronized(lock) {
                if (isClosed) return@synchronized null
                commitGraceTask = null
                val r = pendingCommitReason.ifEmpty { reason }
                pendingCommitReason = ""
                val committed = commitCurrentLineLocked(force = false, reason = r, displayMode = displayMode)
                if (committed != null) buildSnapshotLocked() else null
            }
            if (snap != null) notifyStateChanged(snap)
        }
    }

    private fun maybeCommitByBoundaryLocked(displayMode: DisplayMode) {
        val trans = currentTransBuffer.trim()
        val orig = currentOrigBuffer.trim()

        if (displayMode == DisplayMode.ORIG_ONLY) {
            if (orig.isEmpty()) return
            if (bufferEndsWithTerminal(currentOrigBuffer)) {
                commitCurrentLineLocked(force = false, reason = "punctuation", displayMode = displayMode)
                return
            }
            if (orig.length >= ORIG_CLAUSE_SPLIT_LEN && CLAUSE_PUNCT_REGEX.containsMatchIn(currentOrigBuffer)) {
                commitCurrentLineLocked(force = false, reason = "clause-length", displayMode = displayMode)
                return
            }
            if (orig.length >= ORIG_MAX_LEN) {
                commitCurrentLineLocked(force = false, reason = "max-length", displayMode = displayMode)
            }
            return
        }

        if (trans.isEmpty()) return
        if (trans.length >= TRANS_MAX_LEN) {
            commitCurrentLineLocked(force = false, reason = "max-length", displayMode = displayMode)
            return
        }
        if (trans.length >= TRANS_CLAUSE_SPLIT_LEN &&
            CLAUSE_PUNCT_REGEX.containsMatchIn(currentTransBuffer) &&
            (displayMode == DisplayMode.TRANS_ONLY || orig.isNotEmpty())
        ) {
            commitCurrentLineLocked(force = false, reason = "clause-length", displayMode = displayMode)
            return
        }

        if (!bufferEndsWithTerminal(currentTransBuffer)) return

        if (displayMode == DisplayMode.TRANS_ONLY) {
            commitCurrentLineLocked(force = false, reason = "punctuation", displayMode = displayMode)
            return
        }

        // Bilingual mode: translation occasionally leads inputTranscription by ~50ms;
        // wait briefly so the matching original aligns onto the same card instead of leaking into the next line.
        if (orig.isEmpty()) {
            scheduleCommitLocked("punctuation-wait-orig", WAIT_ORIG_GRACE_MS, displayMode)
            return
        }

        if (!bufferEndsWithTerminal(currentOrigBuffer)) {
            if (trans.length >= 12) {
                commitCurrentLineLocked(force = false, reason = "punctuation-trans-only", displayMode = displayMode)
                return
            }
            scheduleCommitLocked("punctuation-wait-orig", WAIT_ORIG_SHORT_TRANS_GRACE_MS, displayMode)
            return
        }

        commitCurrentLineLocked(force = false, reason = "punctuation", displayMode = displayMode)
    }

    private fun commitCurrentLineLocked(
        force: Boolean,
        reason: String,
        displayMode: DisplayMode
    ): SubtitleEntry? {
        cancelCommitGraceLocked()
        val origTrimmed = currentOrigBuffer.trim()
        val transTrimmed = currentTransBuffer.trim()
        val hasOrig = origTrimmed.isNotEmpty()
        val hasTrans = transTrimmed.isNotEmpty()

        if (!hasOrig && !hasTrans) {
            activeStreamingId = null
            activeStreamingStartedAt = 0L
            return null
        }
        if (!force && !hasTrans && !(displayMode == DisplayMode.ORIG_ONLY && hasOrig)) {
            return null
        }

        val echoSame = isEchoDuplicate(origTrimmed, transTrimmed)
        val finalOrig = if (echoSame && displayMode != DisplayMode.ORIG_ONLY) "" else origTrimmed
        val entryId = activeStreamingId ?: nextEntryId++
        val entryTimestamp = if (activeStreamingStartedAt > 0L) activeStreamingStartedAt else clockMs()

        val committed = SubtitleEntry(
            id = entryId,
            timestampMs = entryTimestamp,
            original = finalOrig,
            translation = transTrimmed,
            isFinal = true,
            detectedSourceLang = detectedSourceLang
        )

        history.addLast(committed)
        val safeMax = maxHistory.coerceAtLeast(1)
        while (history.size > safeMax) {
            history.removeFirst()
        }

        currentOrigBuffer = ""
        currentTransBuffer = ""
        activeStreamingId = null
        activeStreamingStartedAt = 0L
        lastTransTerminalAt = 0L
        committedCount++
        return committed
    }

    private fun buildSnapshotLocked(): Snapshot {
        val origDisplay = currentOrigBuffer.trimStart()
        val transDisplay = currentTransBuffer.trimStart()
        val streaming = if (origDisplay.isNotEmpty() || transDisplay.isNotEmpty()) {
            val id = activeStreamingId ?: nextEntryId++
            if (activeStreamingId == null) {
                activeStreamingId = id
                activeStreamingStartedAt = clockMs()
            }
            val echoSame = isEchoDuplicate(origDisplay.trim(), transDisplay.trim())
            SubtitleEntry(
                id = id,
                timestampMs = activeStreamingStartedAt,
                original = if (echoSame && currentDisplayMode != DisplayMode.ORIG_ONLY) "" else origDisplay,
                translation = transDisplay,
                isFinal = false,
                detectedSourceLang = detectedSourceLang
            )
        } else {
            null
        }

        return Snapshot(
            entries = ArrayList(history),
            streamingEntry = streaming,
            detectedSourceLang = detectedSourceLang,
            committedCount = committedCount
        )
    }

    private fun notifyStateChanged(snapshot: Snapshot) {
        onStateChanged?.invoke(snapshot)
    }

    companion object {
        const val MAX_HISTORY_ENTRIES: Int = 500
        const val DEFAULT_OVERLAY_TAIL_COUNT: Int = 40

        const val NEXT_SENTENCE_ORIG_GAP_MS: Long = 220L
        const val WAIT_ORIG_GRACE_MS: Long = 320L
        const val WAIT_ORIG_SHORT_TRANS_GRACE_MS: Long = 350L
        const val TURN_COMPLETE_GRACE_MS: Long = 600L
        const val SILENCE_CHECK_INTERVAL_MS: Long = 500L
        const val SILENCE_COMMIT_MS: Long = 1500L
        const val SILENCE_ORIG_ONLY_COMMIT_MS: Long = 3800L
        const val EMPTY_PLACEHOLDER_CLEAR_MS: Long = 25_000L

        const val ORIG_CLAUSE_SPLIT_LEN: Int = 56
        const val ORIG_MAX_LEN: Int = 88
        const val TRANS_CLAUSE_SPLIT_LEN: Int = 54
        const val TRANS_MAX_LEN: Int = 86

        private val TERMINAL_PUNCT_REGEX = Regex("[。！？!?…\\n]$")
        private val CLAUSE_PUNCT_REGEX = Regex("[，,；;：:—]\\s*$")
        private val TRAILING_CLOSERS_REGEX = Regex("[\\s\"'”’）)\\]】」』]+$")
        private val ONLY_PUNCT_SPACE_REGEX = Regex("^[。、！？!?….\\s]+$")
        private val CJK_INNER_SPACE_REGEX = Regex(
            "([\\u3040-\\u30ff\\u3400-\\u4dbf\\u4e00-\\u9fff。、！？「」『』（）【】《》，；：])[ \\t]+(?=[\\u3040-\\u30ff\\u3400-\\u4dbf\\u4e00-\\u9fff。、！？「」『』（）【】《》，；：])"
        )
        private val ECHO_STRIP_REGEX = Regex("[\\s\\p{P}\\p{S}]+")

        fun normalizeCjkSpacing(text: String): String {
            if (text.isEmpty()) return ""
            return CJK_INNER_SPACE_REGEX.replace(text, "$1")
        }

        fun bufferEndsWithTerminal(buffer: String?): Boolean {
            if (buffer.isNullOrEmpty()) return false
            val stripped = TRAILING_CLOSERS_REGEX.replace(buffer, "")
            return TERMINAL_PUNCT_REGEX.containsMatchIn(stripped)
        }

        fun normalizeForEchoCompare(s: String?): String {
            if (s.isNullOrEmpty()) return ""
            return ECHO_STRIP_REGEX.replace(s, "").lowercase(Locale.ROOT)
        }

        fun isEchoDuplicate(orig: String?, trans: String?): Boolean {
            val o = orig?.trim().orEmpty()
            val t = trans?.trim().orEmpty()
            if (o.isEmpty() || t.isEmpty()) return false
            if (o == t) return true
            val no = normalizeForEchoCompare(o)
            val nt = normalizeForEchoCompare(t)
            return no.isNotEmpty() && no == nt
        }
    }
}
