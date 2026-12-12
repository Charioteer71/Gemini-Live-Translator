package com.geminilive.translator.data

import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.AudioSourceMode
import com.geminilive.translator.model.CONFIG_SCHEMA_VERSION
import com.geminilive.translator.model.DEFAULT_MODEL
import com.geminilive.translator.model.DisplayMode
import com.geminilive.translator.model.GEMINI_3_5_LIVE_TRANSLATE_MODEL
import com.geminilive.translator.model.GlossaryDatabase
import com.geminilive.translator.model.MAX_FONT_SIZE_SP
import com.geminilive.translator.model.MIN_FONT_SIZE_SP
import com.geminilive.translator.model.MIN_OVERLAY_OPACITY
import com.geminilive.translator.model.OFFICIAL_HOST
import com.geminilive.translator.model.SubtitleEntry
import com.geminilive.translator.model.TranslationMode
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.TimeZone

class ConfigAndExporterTest {

    @Test
    fun sanitizeConfig_clampsAndMigratesLegacyValues() {
        val raw = AppConfig(
            apiHost = "  \u200B  ",
            apiKey = "  \uFEFFtest-api-key-123  ",
            model = "models/gemini-2.5-flash",
            fontSizeSp = 99f,
            overlayOpacity = 0.02f,
            enabledPresetPacks = listOf(
                "jp_stream_music",
                "gaming_sim",
                "academic_finance",
                "ai_tech",
                "vtuber_acgn",
                "unknown_pack"
            ),
            customGlossary = "  A = B  \r\n\r\n\r\nC = D\u200B  ",
            overlayXFraction = -5f,
            overlayYFraction = 3f
        )

        val clean = ConfigRepository.sanitizeConfig(raw)
        assertEquals(OFFICIAL_HOST, clean.apiHost)
        assertEquals("test-api-key-123", clean.apiKey)
        assertEquals(DEFAULT_MODEL, clean.model)
        assertEquals(MAX_FONT_SIZE_SP, clean.fontSizeSp, 0.001f)
        assertEquals(MIN_OVERLAY_OPACITY, clean.overlayOpacity, 0.001f)
        assertEquals(
            listOf("vtuber_acgn", "gaming_esports_sim", "history_politics_econ", "ai_tech"),
            clean.enabledPresetPacks
        )
        assertEquals("A = B\n\nC = D", clean.customGlossary)
        assertEquals(0f, clean.overlayXFraction, 0.001f)
        assertEquals(1f, clean.overlayYFraction, 0.001f)
        assertEquals(CONFIG_SCHEMA_VERSION, clean.schemaVersion)
        assertFalse(clean.autoPresetGlossary)
        assertTrue(clean.enableMediaSessionContext)
        assertFalse(clean.enableTranscriptAutoMatch)
        assertEquals("", clean.targetAppPackage)
        assertEquals("", clean.targetAppLabel)
    }

    @Test
    fun sanitizeConfig_retainsGemini35LiveTranslateAsExplicitFallback() {
        val clean = ConfigRepository.sanitizeConfig(
            AppConfig(model = GEMINI_3_5_LIVE_TRANSLATE_MODEL)
        )

        assertEquals(GEMINI_3_5_LIVE_TRANSLATE_MODEL, clean.model)
    }

    @Test
    fun sanitizeFromJson_persistsContextLayerBooleansAndTargetApp() {
        val legacyWithoutContextKeys = """{"apiHost":"https://generativelanguage.googleapis.com"}"""
        val defaulted = ConfigRepository.sanitizeFromJson(legacyWithoutContextKeys)
        assertFalse(defaulted.autoPresetGlossary)
        assertTrue(defaulted.enableMediaSessionContext)
        assertFalse(defaulted.enableTranscriptAutoMatch)
        assertEquals("", defaulted.targetAppPackage)
        assertEquals("", defaulted.targetAppLabel)

        val explicitValues = """
            {
              "targetAppPackage": " com.google.android.youtube\u200B ",
              "targetAppLabel": " YouTube ",
              "autoPresetGlossary": true,
              "enableMediaSessionContext": false,
              "legacyUnknownFlag": false,
              "enableTranscriptAutoMatch": true
            }
        """.trimIndent()
        val parsed = ConfigRepository.sanitizeFromJson(explicitValues)
        assertEquals("com.google.android.youtube", parsed.targetAppPackage)
        assertEquals("YouTube", parsed.targetAppLabel)
        assertFalse("Route 2 must coerce stored autoPresetGlossary=true to false", parsed.autoPresetGlossary)
        assertFalse(parsed.enableMediaSessionContext)
        assertFalse("Route 2 must coerce stored enableTranscriptAutoMatch=true to false", parsed.enableTranscriptAutoMatch)

        val roundTripped = ConfigRepository.sanitizeFromJson(Gson().toJson(parsed))
        assertEquals("com.google.android.youtube", roundTripped.targetAppPackage)
        assertEquals("YouTube", roundTripped.targetAppLabel)
        assertFalse(roundTripped.autoPresetGlossary)
        assertFalse(roundTripped.enableMediaSessionContext)
        assertFalse(roundTripped.enableTranscriptAutoMatch)

        val orphanLabel = ConfigRepository.sanitizeConfig(
            AppConfig(targetAppPackage = "   ", targetAppLabel = "Stale Label")
        )
        assertEquals("", orphanLabel.targetAppPackage)
        assertEquals("", orphanLabel.targetAppLabel)
    }

    @Test
    fun sanitizeFromJson_handlesLegacyWireFieldsAndCorruptJson() {
        val legacyJson = """
            {
              "displayMode": "trans",
              "audioMode": "mic",
              "translationMode": "enhanced",
              "fontSize": 8,
              "opacity": 0.916,
              "enabledPresetPacks": ["jp_stream_music", "ai_tech"],
              "customGlossary": ["TermA = 术语A", "TermB"]
            }
        """.trimIndent()

        val cfg = ConfigRepository.sanitizeFromJson(legacyJson)
        assertEquals(DisplayMode.TRANS_ONLY, cfg.displayMode)
        assertEquals(AudioSourceMode.MICROPHONE, cfg.audioSourceMode)
        assertEquals(TranslationMode.ENHANCED, cfg.translationMode)
        assertEquals(MIN_FONT_SIZE_SP, cfg.fontSizeSp, 0.001f)
        assertEquals(0.92f, cfg.overlayOpacity, 0.001f)
        assertEquals(listOf("vtuber_acgn", "ai_tech"), cfg.enabledPresetPacks)
        assertEquals("TermA = 术语A\nTermB", cfg.customGlossary)

        val fallback = ConfigRepository.sanitizeFromJson("{broken json")
        assertEquals(OFFICIAL_HOST, fallback.apiHost)
        assertEquals(DEFAULT_MODEL, fallback.model)
    }

    @Test
    fun toPageContext_extractsTitleTagsAndDescription() {
        val cfg = AppConfig(
            manualContext = "Hololive 3D Live #hololive #vtuber\nGuest performance in Tokyo"
        )
        val ctx = cfg.toPageContext()
        assertEquals("Hololive 3D Live #hololive #vtuber", ctx.title)
        assertEquals(listOf("hololive", "vtuber"), ctx.tags)
        assertEquals("Guest performance in Tokyo", ctx.description)
        assertFalse(ctx.isEmpty())
    }

    @Test
    fun transcriptExporter_exportsCleanTxtAndValidNonOverlappingSrt() {
        val base = 1_700_000_000_000L
        val entries = listOf(
            SubtitleEntry(1L, base, "Hello world", "你好世界"),
            SubtitleEntry(2L, base, "Same time cue", "同时间戳字幕"),
            SubtitleEntry(3L, base + 12_500L, "Final line", "最后一行")
        )

        val txt = TranscriptExporter.exportTxt(
            entries = entries,
            displayMode = DisplayMode.BILINGUAL,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertTrue(txt.contains("Hello world\n你好世界"))
        assertTrue(txt.contains("Final line\n最后一行"))

        val srt = TranscriptExporter.exportSrt(entries, DisplayMode.BILINGUAL)
        val blocks = srt.trim().split("\n\n")
        assertEquals(3, blocks.size)
        assertTrue(blocks[0].startsWith("1\n00:00:00,000 --> "))
        assertTrue(blocks[1].startsWith("2\n"))
        assertTrue(blocks[2].startsWith("3\n"))

        val timeRegex = Regex("^(\\d{2}:\\d{2}:\\d{2},\\d{3}) --> (\\d{2}:\\d{2}:\\d{2},\\d{3})$")
        var prevEndMs = -1L
        for (block in blocks) {
            val lines = block.lines()
            assertTrue(lines.size >= 3)
            val match = timeRegex.matchEntire(lines[1])
            assertTrue("Invalid SRT time line: ${lines[1]}", match != null)
            val startMs = parseSrtMillis(match!!.groupValues[1])
            val endMs = parseSrtMillis(match.groupValues[2])
            assertTrue("Cue end must be > start: ${lines[1]}", endMs > startMs)
            assertTrue("Cue must not overlap previous cue", startMs >= prevEndMs)
            prevEndMs = endMs
        }
    }

    @Test
    fun exportedGlossaryAsset_matchesExactCounts() {
        val candidates = listOf(
            File("src/main/assets/glossary_db.json"),
            File("app/src/main/assets/glossary_db.json")
        )
        val assetFile = candidates.firstOrNull { it.exists() }
        assertTrue("Expected glossary_db.json asset to exist", assetFile != null)
        val db = Gson().fromJson(assetFile!!.readText(Charsets.UTF_8), GlossaryDatabase::class.java)
        assertEquals("1.5.0", db.version)
        assertEquals(3, db.schemaVersion)
        assertEquals(6, db.macros.size)
        assertEquals(60, db.subClusters.size)
        assertEquals(6268, db.subClusters.sumOf { it.entries.size })
        assertEquals("vtuber_acgn", db.legacyPackMigrationMap["jp_stream_music"])
    }

    private fun parseSrtMillis(ts: String): Long {
        val parts = ts.split(":", ",")
        return parts[0].toLong() * 3_600_000L +
            parts[1].toLong() * 60_000L +
            parts[2].toLong() * 1_000L +
            parts[3].toLong()
    }
}
