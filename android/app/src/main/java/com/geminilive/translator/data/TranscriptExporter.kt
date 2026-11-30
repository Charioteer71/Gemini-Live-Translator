package com.geminilive.translator.data

import com.geminilive.translator.model.DisplayMode
import com.geminilive.translator.model.SubtitleEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object TranscriptExporter {

    private const val MIN_CUE_DURATION_MS = 800L
    private const val DEFAULT_CUE_DURATION_MS = 3500L
    private const val MAX_CUE_DURATION_MS = 6000L
    private const val MIN_CUE_GAP_MS = 10L

    fun formatSingleEntry(
        entry: SubtitleEntry,
        displayMode: DisplayMode = DisplayMode.BILINGUAL
    ): String {
        val orig = normalizeCueLine(entry.original)
        val trans = normalizeCueLine(entry.translation)
        return when (displayMode) {
            DisplayMode.TRANS_ONLY -> trans.ifEmpty { orig }
            DisplayMode.ORIG_ONLY -> orig.ifEmpty { trans }
            DisplayMode.BILINGUAL -> when {
                orig.isNotEmpty() && trans.isNotEmpty() && !orig.equals(trans, ignoreCase = true) ->
                    "$orig\n$trans"
                trans.isNotEmpty() -> trans
                else -> orig
            }
        }
    }

    fun formatAllForClipboard(
        entries: List<SubtitleEntry>,
        displayMode: DisplayMode = DisplayMode.BILINGUAL
    ): String = exportTxt(entries, displayMode)

    fun exportTxt(
        entries: List<SubtitleEntry>,
        displayMode: DisplayMode = DisplayMode.BILINGUAL,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.US).apply {
            this.timeZone = timeZone
        }
        val blocks = ArrayList<String>(entries.size)
        for (entry in entries) {
            val body = formatSingleEntry(entry, displayMode)
            if (body.isBlank()) continue
            val stamp = formatter.format(Date(entry.timestampMs.coerceAtLeast(0L)))
            val lines = body.split('\n')
            if (lines.size == 1) {
                blocks.add("[$stamp] ${lines[0]}")
            } else {
                blocks.add("[$stamp] ${lines[0]}\n${lines.drop(1).joinToString("\n")}")
            }
        }
        if (blocks.isEmpty()) return ""
        return blocks.joinToString("\n\n") + "\n"
    }

    fun exportSrt(
        entries: List<SubtitleEntry>,
        displayMode: DisplayMode = DisplayMode.BILINGUAL,
        defaultDurationMs: Long = DEFAULT_CUE_DURATION_MS
    ): String {
        val valid = entries.mapNotNull { entry ->
            val body = formatSingleEntry(entry, displayMode)
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            if (body.isEmpty()) null else entry to body
        }
        if (valid.isEmpty()) return ""

        val safeDefaultDuration = defaultDurationMs.coerceIn(MIN_CUE_DURATION_MS, MAX_CUE_DURATION_MS)
        val baseTimestampMs = valid.first().first.timestampMs

        val starts = LongArray(valid.size)
        val ends = LongArray(valid.size)

        for (i in valid.indices) {
            val (entry, body) = valid[i]
            val rawRelStart = (entry.timestampMs - baseTimestampMs).coerceAtLeast(0L)
            val startMs = if (i == 0) {
                rawRelStart
            } else {
                maxOf(rawRelStart, starts[i - 1] + MIN_CUE_DURATION_MS)
            }
            starts[i] = startMs

            val estimatedDuration = (body.length * 85L).coerceIn(1500L, maxOf(safeDefaultDuration, 4500L))
            ends[i] = startMs + estimatedDuration
        }

        // Prevent cue overlaps while ensuring every cue has strictly end > start
        for (i in 0 until valid.size - 1) {
            val nextStart = starts[i + 1]
            if (ends[i] >= nextStart) {
                val adjustedEnd = (nextStart - MIN_CUE_GAP_MS).coerceAtLeast(starts[i] + 200L)
                ends[i] = adjustedEnd
                if (starts[i + 1] <= ends[i]) {
                    val shift = (ends[i] + MIN_CUE_GAP_MS) - starts[i + 1]
                    for (j in (i + 1) until valid.size) {
                        starts[j] += shift
                        ends[j] += shift
                    }
                }
            }
        }

        val sb = StringBuilder(valid.size * 96)
        for (i in valid.indices) {
            if (i > 0) sb.append('\n')
            sb.append(i + 1).append('\n')
            sb.append(formatSrtTime(starts[i]))
                .append(" --> ")
                .append(formatSrtTime(ends[i]))
                .append('\n')
            sb.append(valid[i].second).append('\n')
        }
        return sb.toString()
    }

    fun formatSrtTime(millis: Long): String {
        val clamped = millis.coerceAtLeast(0L)
        val hours = clamped / 3_600_000L
        val minutes = (clamped % 3_600_000L) / 60_000L
        val seconds = (clamped % 60_000L) / 1_000L
        val ms = clamped % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, ms)
    }

    fun buildExportFileName(extension: String, nowMs: Long = System.currentTimeMillis()): String {
        val ext = extension.trim().trimStart('.').lowercase(Locale.US).ifEmpty { "txt" }
        val sdf = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        return "gemini_live_transcript_${sdf.format(Date(nowMs))}.$ext"
    }

    private fun normalizeCueLine(text: String): String {
        return text
            .replace("\r\n", " ")
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
