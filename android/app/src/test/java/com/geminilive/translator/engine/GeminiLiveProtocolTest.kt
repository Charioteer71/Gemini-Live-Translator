package com.geminilive.translator.engine

import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.DisplayMode
import com.geminilive.translator.model.OFFICIAL_HOST
import com.geminilive.translator.model.PageContext
import com.geminilive.translator.model.TranslationMode
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.util.Base64

class GeminiLiveProtocolTest {

    companion object {
        private lateinit var glossaryEngine: GlossaryEngine

        @BeforeClass
        @JvmStatic
        fun setUpDb() {
            val candidates = listOf(
                File("src/main/assets/glossary_db.json"),
                File("app/src/main/assets/glossary_db.json")
            )
            val file = candidates.firstOrNull { it.isFile }
                ?: error("Could not locate glossary_db.json")
            glossaryEngine = file.inputStream().use { GlossaryEngine.fromInputStream(it) }
        }
    }

    @Test
    fun `STANDARD mode omits systemInstruction completely even with packs and custom glossary`() {
        val cfg = AppConfig(
            sourceLang = "日语 (Japanese)",
            targetLang = "中文普通话 (Chinese)",
            translationMode = TranslationMode.STANDARD,
            autoPageContext = true,
            autoPresetGlossary = true,
            enabledPresetPacks = listOf("ai_tech", "vtuber_acgn"),
            customGlossary = "Foo = Bar\nCloud Run",
            manualContext = "Building Coding Agents with Claude Code & MCP"
        )

        val sysText = GeminiLiveProtocol.buildNativeEnhancedSystemInstruction(cfg, glossaryEngine)
        assertEquals("", sysText)

        val payloadJson = GeminiLiveProtocol.buildSetupPayloadJson(cfg, glossaryEngine)
        val root = JsonParser.parseString(payloadJson).asJsonObject
        val setup = root.getAsJsonObject("setup")

        assertFalse("STANDARD mode must NOT include systemInstruction", setup.has("systemInstruction"))
        assertEquals("models/gemini-3.5-live-translate-preview", setup.get("model").asString)

        val transCfg = setup.getAsJsonObject("generationConfig").getAsJsonObject("translationConfig")
        assertEquals("zh-Hans", transCfg.get("targetLanguageCode").asString)
        assertTrue(transCfg.get("echoTargetLanguage").asBoolean)
        assertFalse(transCfg.has("sourceLanguageCode"))

        val inputTrans = setup.getAsJsonObject("inputAudioTranscription")
        assertEquals("ja-JP", inputTrans.getAsJsonArray("languageCodes").get(0).asString)
        assertTrue(setup.has("outputAudioTranscription"))
        assertTrue(setup.has("contextWindowCompression"))
    }

    @Test
    fun `ENHANCED mode injects concise context register hints Top-100 presets and custom overrides`() {
        val pageCtx = PageContext(
            channel = "The Marxist Project",
            title = "The Fall of the USSR: The Economy and Other Problems, ft. 1Dime",
            tags = listOf("USSR", "Economics"),
            description = "What was the logic of the Soviet economy? Support at https://patreon.com/example ...more"
        )

        // Route 2: with 0 manually selected packs, Page Context & custom entries are injected with 0 preset leaks
        val cfgNoPacks = AppConfig(
            sourceLang = "英语 (English)",
            targetLang = "中文普通话 (Chinese)",
            translationMode = TranslationMode.ENHANCED,
            autoPageContext = true,
            autoPresetGlossary = true,
            enabledPresetPacks = emptyList(),
            customGlossary = "1Dime = 1Dime频道\nCustomProperNoun"
        )
        val noPackSysText = GeminiLiveProtocol.buildNativeEnhancedSystemInstruction(cfgNoPacks, glossaryEngine, pageCtx)
        assertTrue(noPackSysText.contains("Speaker / Channel: The Marxist Project"))
        assertTrue(noPackSysText.contains("1Dime = 1Dime频道"))
        assertTrue(noPackSysText.contains("CustomProperNoun"))
        assertFalse("Unchecked macros must inject 0 preset terms", noPackSysText.contains("Gosplan ="))

        // With history_politics_econ manually selected, Top-100 Soviet/Marxist presets + custom overrides are injected
        val cfg = cfgNoPacks.copy(enabledPresetPacks = listOf("history_politics_econ"))

        val payloadJson = GeminiLiveProtocol.buildSetupPayloadJson(cfg, glossaryEngine, pageCtx)
        val setup = JsonParser.parseString(payloadJson).asJsonObject.getAsJsonObject("setup")

        assertTrue(setup.has("systemInstruction"))
        val sysText = setup.getAsJsonObject("systemInstruction")
            .getAsJsonArray("parts").get(0).asJsonObject.get("text").asString

        assertTrue(sysText.contains("Simplified Chinese (zh-Hans)"))
        assertTrue(sysText.contains("Speaker / Channel: The Marxist Project"))
        assertTrue(sysText.contains("Stream / Video Title: The Fall of the USSR"))
        assertFalse("URLs must be stripped from description", sysText.contains("https://patreon.com"))
        assertFalse("Trailing ...more must be stripped", sysText.contains("...more"))
        assertTrue(sysText.contains("Translation Register:"))
        assertTrue(sysText.contains("Gosplan = 苏联国家计划委员会"))
        assertTrue(sysText.contains("1Dime = 1Dime频道"))
        assertTrue(sysText.contains("Untranslated Proper Nouns"))
        assertTrue(sysText.contains("CustomProperNoun"))
    }

    @Test
    fun `ENHANCED mode with non-Chinese target uses Source Domain Terms and keeps custom rules`() {
        val cfg = AppConfig(
            sourceLang = "日语 (Japanese)",
            targetLang = "英语 (English)",
            translationMode = TranslationMode.ENHANCED,
            autoPresetGlossary = false,
            enabledPresetPacks = listOf("vtuber_acgn"),
            customGlossary = "花譜 = KAF"
        )
        val pageCtx = PageContext(
            title = "【歌枠】花譜 3Dスタジオ VTuber収録",
            channel = "KAMITSUBAKI STUDIO"
        )
        val sysText = GeminiLiveProtocol.buildNativeEnhancedSystemInstruction(cfg, glossaryEngine, pageCtx)

        assertTrue(sysText.contains("English (en)"))
        assertTrue(sysText.contains("Source Domain Terms (recognize accurately and translate naturally into English (en)):"))
        assertFalse("Chinese register hints should not be injected for English target", sysText.contains("Translation Register:"))
        assertTrue(sysText.contains("Fixed Glossary Rules"))
        assertTrue(sysText.contains("花譜 = KAF"))
    }

    @Test
    fun `ENHANCED mode with Traditional Chinese target appends zh-Hant script guidance`() {
        val cfg = AppConfig(
            targetLang = "繁体中文 (Traditional Chinese)",
            translationMode = TranslationMode.ENHANCED,
            enabledPresetPacks = listOf("ai_tech")
        )
        val sysText = GeminiLiveProtocol.buildNativeEnhancedSystemInstruction(cfg, glossaryEngine)
        assertTrue(sysText.contains("Traditional Chinese (zh-Hant)"))
        assertTrue(sysText.contains("Render Chinese output and glossary terms in Traditional Chinese script (zh-Hant)."))
    }

    @Test
    fun `9-language BCP-47 target and input transcription matrix matches v1_3_0`() {
        val targetCases = listOf(
            "中文普通话 (Chinese)" to "zh-Hans",
            "繁体中文 (Traditional Chinese)" to "zh-Hant",
            "英语 (English)" to "en",
            "日语 (Japanese)" to "ja",
            "韩语 (Korean)" to "ko",
            "法语 (French)" to "fr",
            "德语 (German)" to "de",
            "西班牙语 (Spanish)" to "es",
            "俄语 (Russian)" to "ru"
        )
        for ((label, expectedCode) in targetCases) {
            assertEquals("Target code mismatch for $label", expectedCode, GeminiLiveProtocol.getBcp47LanguageCode(label))
        }

        // Auto detect produces null -> `{}`
        assertNull(GeminiLiveProtocol.resolveInputTranscriptionForLang("自动识别 (Auto Detect)"))
        assertEquals(0, GeminiLiveProtocol.resolveInputTranscriptionJson("自动识别 (Auto Detect)").size())

        val sourceCases = listOf(
            "日语 (Japanese)" to "ja-JP",
            "英语 (English)" to "en-US",
            "韩语 (Korean)" to "ko-KR",
            "中文 (Chinese)" to "zh-CN",
            "繁体中文 (Traditional Chinese)" to "zh-TW",
            "法语 (French)" to "fr-FR",
            "德语 (German)" to "de-DE",
            "西班牙语 (Spanish)" to "es-ES",
            "俄语 (Russian)" to "ru-RU"
        )
        for ((label, expectedCode) in sourceCases) {
            assertEquals(
                "Input transcription code mismatch for $label",
                listOf(expectedCode),
                GeminiLiveProtocol.resolveInputTranscriptionForLang(label)
            )
        }
    }

    @Test
    fun `buildWebSocketUrl supports official host custom proxies empty keys and path normalization`() {
        val fakeTestKey = listOf("AIza", "SyMock", "123456789012345").joinToString("")
        assertEquals(
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$fakeTestKey",
            GeminiLiveProtocol.buildWebSocketUrl(OFFICIAL_HOST, fakeTestKey)
        )
        assertEquals(
            "wss://proxy.example.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            GeminiLiveProtocol.buildWebSocketUrl("https://proxy.example.com/v1beta/models/", "")
        )
        assertEquals(
            "ws://127.0.0.1:8787/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            GeminiLiveProtocol.buildWebSocketUrl("http://127.0.0.1:8787/", "")
        )
        assertEquals(
            "wss://relay.internal.net/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            GeminiLiveProtocol.buildWebSocketUrl("relay.internal.net", "")
        )
        assertTrue(GeminiLiveProtocol.isOfficialApiHost("https://generativelanguage.googleapis.com"))
        assertFalse(GeminiLiveProtocol.isOfficialApiHost("https://generativelanguage.googleapis.com.evil.com"))
    }

    @Test
    fun `buildAudioChunkJson encodes PCM16 LE Base64 for mediaChunks and audio styles`() {
        val sampleBytes = byteArrayOf(0x01, 0x02, 0x7F, 0x00)
        val expectedB64 = Base64.getEncoder().encodeToString(sampleBytes)

        val mediaChunksJson = GeminiLiveProtocol.buildAudioChunkJson(sampleBytes, "mediaChunks")
        val mcRoot = JsonParser.parseString(mediaChunksJson).asJsonObject
        val mcChunk = mcRoot.getAsJsonObject("realtimeInput").getAsJsonArray("mediaChunks").get(0).asJsonObject
        assertEquals("audio/pcm;rate=16000", mcChunk.get("mimeType").asString)
        assertEquals(expectedB64, mcChunk.get("data").asString)

        val audioStyleJson = GeminiLiveProtocol.buildAudioChunkJson(sampleBytes, "audio")
        val audioObj = JsonParser.parseString(audioStyleJson).asJsonObject
            .getAsJsonObject("realtimeInput").getAsJsonObject("audio")
        assertEquals("audio/pcm;rate=16000", audioObj.get("mimeType").asString)
        assertEquals(expectedB64, audioObj.get("data").asString)
    }

    @Test
    fun `computeSetupSignature changes on translation config changes and ignores UI-only changes`() {
        val base = AppConfig(
            translationMode = TranslationMode.STANDARD,
            fontSizeSp = 16f,
            overlayOpacity = 0.72f,
            displayMode = DisplayMode.BILINGUAL
        )
        val uiChanged = base.copy(fontSizeSp = 24f, overlayOpacity = 0.40f, displayMode = DisplayMode.TRANS_ONLY)
        assertEquals(
            GeminiLiveProtocol.computeSetupSignature(base, glossaryEngine),
            GeminiLiveProtocol.computeSetupSignature(uiChanged, glossaryEngine)
        )

        val modeChanged = base.copy(translationMode = TranslationMode.ENHANCED)
        assertNotEquals(
            GeminiLiveProtocol.computeSetupSignature(base, glossaryEngine),
            GeminiLiveProtocol.computeSetupSignature(modeChanged, glossaryEngine)
        )

        val glossaryChanged = modeChanged.copy(customGlossary = "Foo = Bar")
        assertNotEquals(
            GeminiLiveProtocol.computeSetupSignature(modeChanged, glossaryEngine),
            GeminiLiveProtocol.computeSetupSignature(glossaryChanged, glossaryEngine)
        )
    }

    @Test
    fun `terminal error classification sanitization duration parsing and backoff bounds`() {
        // Official host treats 429/404/1008 as terminal
        assertTrue(GeminiLiveProtocol.isTerminalError(429, "Quota exceeded", OFFICIAL_HOST))
        assertTrue(GeminiLiveProtocol.isTerminalError(1008, "Policy violation", OFFICIAL_HOST))
        assertTrue(GeminiLiveProtocol.isTerminalError(404, "Model not found", OFFICIAL_HOST))

        // Custom proxy treats 429/1008 as transient (proxy rotates keys), but 1007 / API_KEY_INVALID stays terminal
        val proxy = "https://my-proxy.example.com"
        assertFalse(GeminiLiveProtocol.isTerminalError(429, "Rate limit", proxy))
        assertFalse(GeminiLiveProtocol.isTerminalError(1008, "Upstream busy", proxy))
        assertTrue(GeminiLiveProtocol.isTerminalError(1007, "INVALID_ARGUMENT", proxy))
        assertTrue(GeminiLiveProtocol.isTerminalError(403, "API key not valid", proxy))

        // Key redaction
        val fakeParamKey = listOf("AIza", "SyMockParam", "123456789012345").joinToString("")
        val fakeBareKey = listOf("AIza", "SyMockBare", "1234567890123456").joinToString("")
        val dirty = "Failed wss://host/ws?key=$fakeParamKey&foo=1 raw $fakeBareKey"
        val clean = GeminiLiveProtocol.sanitizeErrorMessage(dirty)
        assertFalse(clean.contains(fakeParamKey))
        assertFalse(clean.contains(fakeBareKey))
        assertTrue(clean.contains("key=***REDACTED***"))

        // Duration parsing
        assertEquals(59.0, GeminiLiveProtocol.parseDurationSeconds("59s"), 0.001)
        assertEquals(30.5, GeminiLiveProtocol.parseDurationSeconds("30.5s"), 0.001)
        assertEquals(12.0, GeminiLiveProtocol.parseDurationSeconds(12), 0.001)
        assertEquals(0.0, GeminiLiveProtocol.parseDurationSeconds("invalid"), 0.001)

        // Backoff delay bounds
        assertEquals(480L, GeminiLiveProtocol.calculateBackoffDelay(0, 0.0))
        assertEquals(720L, GeminiLiveProtocol.calculateBackoffDelay(0, 1.0))
        assertEquals(8000L, GeminiLiveProtocol.calculateBackoffDelay(10, 0.5))

        // Script language detector
        assertEquals("ja", GeminiLiveProtocol.detectLanguageFromText("こんにちは世界"))
        assertEquals("ko", GeminiLiveProtocol.detectLanguageFromText("안녕하세요 여러분"))
        assertEquals("en", GeminiLiveProtocol.detectLanguageFromText("Welcome to the live translation stream"))
        assertEquals("zh", GeminiLiveProtocol.detectLanguageFromText("欢迎来到人工智能与自然语言处理大会"))
        assertEquals("auto", GeminiLiveProtocol.detectLanguageFromText(""))
    }
}
