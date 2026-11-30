package com.geminilive.translator.engine

import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.DEFAULT_MODEL
import com.geminilive.translator.model.GlossaryEntryType
import com.geminilive.translator.model.MAX_PRESET_GLOSSARY_INJECT
import com.geminilive.translator.model.OFFICIAL_HOST
import com.geminilive.translator.model.PageContext
import com.geminilive.translator.model.TranslationMode
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Gemini 3.5 Live Translate WebSocket protocol builder and helper utilities.
 *
 * Maintains 100% protocol parity with browser extension `content.js` v1.3.0:
 * - Official & custom-proxy BidiGenerateContent WebSocket URL builder
 * - 9-language BCP-47 target code & source transcription code matrix (+ Auto Detect `{}`)
 * - Standard mode (zero `systemInstruction`) vs Enhanced mode (concise context + register hints
 *   + Top-100 dynamic preset pairs/nouns/domain terms + prioritized custom glossary)
 * - Exact Bidi `setup` & `realtimeInput` (`mediaChunks` / `audio`) frame builders
 * - Deterministic setup signature for seamless session rotation detection
 * - Terminal vs transient error classification, API-key redaction, goAway duration parsing,
 *   and jittered exponential backoff (600ms..8000ms)
 */
object GeminiLiveProtocol {

    const val BIDI_WS_PATH: String =
        "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val OFFICIAL_HOSTNAME: String = "generativelanguage.googleapis.com"
    const val MAX_SYSTEM_CONTEXT_CHARS: Int = 260
    const val BACKOFF_BASE_MS: Double = 600.0
    const val BACKOFF_MAX_MS: Long = 8000L

    private val gson: Gson = Gson()

    private val ZERO_WIDTH_REGEX = Regex("[\\u200B-\\u200D\\uFEFF]")
    private val CONTROL_SPACE_REGEX = Regex("[\\u200B-\\u200D\\uFEFF\\x00-\\x1F\\x7F]")
    private val MULTI_WHITESPACE_REGEX = Regex("\\s+")
    private val SCHEME_PREFIX_REGEX = Regex("^(https?|wss?)://", RegexOption.IGNORE_CASE)
    private val TRAILING_SLASHES_REGEX = Regex("/+$")
    private val VERSION_MODELS_SUFFIX_REGEX = Regex("/v1(beta|alpha)/models/?$", RegexOption.IGNORE_CASE)
    private val VERSION_SUFFIX_REGEX = Regex("/v1(beta|alpha)/?$", RegexOption.IGNORE_CASE)
    private val MODELS_SUFFIX_REGEX = Regex("/models/?$", RegexOption.IGNORE_CASE)
    private val EXISTING_BIDI_PATH_REGEX = Regex("/ws/google\\.ai\\.generativelanguage\\.", RegexOption.IGNORE_CASE)
    private val EXISTING_KEY_PARAM_REGEX = Regex("[?&]key=")
    private val MODEL_PREFIX_REGEX = Regex("^models/", RegexOption.IGNORE_CASE)
    private val LIVE_TRANSLATE_REGEX = Regex("live-translate", RegexOption.IGNORE_CASE)

    private val REDACT_KEY_PARAM_REGEX = Regex("([?&]key=)[^&\\s'\"]+", RegexOption.IGNORE_CASE)
    private val REDACT_AIZA_REGEX = Regex("\\bAIza[0-9A-Za-z_-]{20,}\\b")

    private val URL_IN_DESC_REGEX = Regex("https?://[^\\s\"'<>\\)\\]]+", RegexOption.IGNORE_CASE)
    private val WWW_IN_DESC_REGEX = Regex("\\bwww\\.[^\\s\"'<>\\)\\]]+", RegexOption.IGNORE_CASE)
    private val DESC_MORE_SUFFIX_REGEX = Regex(
        "(?:\\s*(?:\\.\\.\\.|…)\\s*(?:more|显示更多|展开更多)|\\s*(?:Show more|Show less|展开|收起))+\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_PUNCT_REGEX = Regex("[,:;\\.\\-\\s]+$")

    private val AUTO_LANG_REGEX = Regex("自动识别|auto", RegexOption.IGNORE_CASE)
    private val JA_CODE_PREFIX_REGEX = Regex("^ja(?:\\b|-)")
    private val EN_CODE_PREFIX_REGEX = Regex("^en(?:\\b|-)")
    private val KO_CODE_PREFIX_REGEX = Regex("^ko(?:\\b|-)")
    private val ZH_CODE_PREFIX_REGEX = Regex("^zh(?:\\b|-)")
    private val FR_CODE_PREFIX_REGEX = Regex("^fr(?:\\b|-)")
    private val DE_CODE_PREFIX_REGEX = Regex("^de(?:\\b|-)")
    private val ES_CODE_PREFIX_REGEX = Regex("^es(?:\\b|-)")
    private val RU_CODE_PREFIX_REGEX = Regex("^ru(?:\\b|-)")

    private val TARGET_LANG_RULES: List<Pair<Regex, String>> = listOf(
        Regex("(日语|日語|japanese|日本語|\\bja\\b)") to "ja",
        Regex("(英语|english|\\ben\\b)") to "en",
        Regex("(韩语|韓語|korean|한국어|\\bko\\b)") to "ko",
        Regex("(西班|spanish|\\bes\\b)") to "es",
        Regex("(法語|法语|french|\\bfr\\b)") to "fr",
        Regex("(德語|德语|german|\\bde\\b)") to "de",
        Regex("(俄語|俄语|russian|\\bru\\b)") to "ru",
        Regex("(葡萄牙|portuguese|\\bpt\\b)") to "pt-BR",
        Regex("(義大利|意大利|italian|\\bit\\b)") to "it",
        Regex("(越南|vietnamese|\\bvi\\b)") to "vi",
        Regex("(泰語|泰语|thai|\\bth\\b)") to "th",
        Regex("(印尼|indonesian|\\bid\\b)") to "id",
        Regex("(阿拉伯|arabic|\\bar\\b)") to "ar",
        Regex("(印地|hindi|\\bhi\\b)") to "hi",
        Regex("(土耳其|turkish|\\btr\\b)") to "tr"
    )

    private val TARGET_LABEL_MAP: Map<String, String> = mapOf(
        "zh-Hans" to "Simplified Chinese (zh-Hans)",
        "zh-Hant" to "Traditional Chinese (zh-Hant)",
        "en" to "English (en)",
        "ja" to "Japanese (ja)",
        "ko" to "Korean (ko)",
        "fr" to "French (fr)",
        "de" to "German (de)",
        "es" to "Spanish (es)",
        "ru" to "Russian (ru)"
    )

    private val TERMINAL_KEY_REGEX = Regex(
        "API key not valid|API_KEY_INVALID|API key expired|CONSUMER_INVALID",
        RegexOption.IGNORE_CASE
    )
    private val TERMINAL_INVALID_ARG_REGEX = Regex(
        "INVALID_ARGUMENT|Invalid JSON payload received|Cannot find field",
        RegexOption.IGNORE_CASE
    )
    private val TERMINAL_400_REGEX = Regex(
        "INVALID_ARGUMENT|Invalid JSON payload|unknown name|unsupported",
        RegexOption.IGNORE_CASE
    )
    private val TERMINAL_AUTH_REGEX = Regex(
        "API_KEY_INVALID|API key not valid|PERMISSION_DENIED|UNAUTHENTICATED",
        RegexOption.IGNORE_CASE
    )
    private val TERMINAL_OFFICIAL_REGEX = Regex(
        "NOT_FOUND|Requested entity was not found|is not found for API version|RESOURCE_EXHAUSTED|Quota exceeded|BILLING_DISABLED|PERMISSION_DENIED|UNAUTHENTICATED",
        RegexOption.IGNORE_CASE
    )
    private val QUOTA_ERR_REGEX = Regex(
        "RESOURCE_EXHAUSTED|Quota exceeded|BILLING_DISABLED",
        RegexOption.IGNORE_CASE
    )
    private val NOT_FOUND_ERR_REGEX = Regex(
        "NOT_FOUND|Requested entity was not found|is not found for API version",
        RegexOption.IGNORE_CASE
    )
    private val INVALID_REQ_ERR_REGEX = Regex(
        "INVALID_ARGUMENT|Invalid JSON payload|Cannot find field",
        RegexOption.IGNORE_CASE
    )

    fun cleanInputString(value: String?): String {
        if (value == null) return ""
        return ZERO_WIDTH_REGEX.replace(value, "").trim()
    }

    fun isValidApiHost(hostRaw: String?): Boolean {
        val h = cleanInputString(hostRaw)
        if (h.isEmpty()) return false
        val withoutProto = SCHEME_PREFIX_REGEX.replace(h, "").substringBefore('/').trim()
        return withoutProto.isNotEmpty() && !withoutProto.any { it.isWhitespace() }
    }

    fun extractHostname(hostRaw: String?): String {
        val h = cleanInputString(hostRaw)
        if (h.isEmpty()) return ""
        val normalized = if (SCHEME_PREFIX_REGEX.containsMatchIn(h)) h else "https://$h"
        try {
            val uriHost = URI(normalized).host
            if (!uriHost.isNullOrBlank()) {
                return uriHost.lowercase(Locale.ROOT)
            }
        } catch (_: Throwable) {
            // Fall back to deterministic string parsing below
        }
        val withoutProto = SCHEME_PREFIX_REGEX.replace(h, "")
        val authority = withoutProto.split('/', '\\', '?', '#').firstOrNull().orEmpty()
        val hostPart = if ('@' in authority) authority.substringAfterLast('@') else authority
        return hostPart.replace(Regex(":\\d*$"), "").lowercase(Locale.ROOT)
    }

    fun isOfficialApiHost(hostRaw: String?): Boolean {
        return extractHostname(hostRaw) == OFFICIAL_HOSTNAME
    }

    fun normalizeModelName(model: String?): String {
        val cleaned = cleanInputString(model).ifEmpty { DEFAULT_MODEL }
        val stripped = MODEL_PREFIX_REGEX.replace(cleaned, "")
        return "models/$stripped"
    }

    fun isLiveTranslateModel(model: String?): Boolean {
        return !model.isNullOrEmpty() && LIVE_TRANSLATE_REGEX.containsMatchIn(model)
    }

    /**
     * Constructs the BidiGenerateContent WebSocket URL for either the official Google endpoint
     * or a custom reverse proxy (where [apiKey] may be empty).
     */
    fun buildWebSocketUrl(apiHost: String?, apiKey: String?): String {
        var host = cleanInputString(apiHost).ifEmpty { OFFICIAL_HOST }
        host = when {
            host.startsWith("http://", ignoreCase = true) -> "ws://" + host.substring(7)
            host.startsWith("https://", ignoreCase = true) -> "wss://" + host.substring(8)
            host.startsWith("ws://", ignoreCase = true) || host.startsWith("wss://", ignoreCase = true) -> host
            else -> "wss://$host"
        }

        // Preserve any query parameters already on the host while normalizing the path
        val qIdx = host.indexOf('?')
        var basePart = if (qIdx >= 0) host.substring(0, qIdx) else host
        val queryPart = if (qIdx >= 0) host.substring(qIdx) else ""

        basePart = TRAILING_SLASHES_REGEX.replace(basePart, "")
        basePart = VERSION_MODELS_SUFFIX_REGEX.replace(basePart, "")
        basePart = VERSION_SUFFIX_REGEX.replace(basePart, "")
        basePart = MODELS_SUFFIX_REGEX.replace(basePart, "")

        if (!EXISTING_BIDI_PATH_REGEX.containsMatchIn(basePart)) {
            basePart += BIDI_WS_PATH
        }

        var result = basePart + queryPart
        val cleanKey = cleanInputString(apiKey)
        if (cleanKey.isNotEmpty() && !EXISTING_KEY_PARAM_REGEX.containsMatchIn(result)) {
            val encodedKey = URLEncoder.encode(cleanKey, StandardCharsets.UTF_8.name())
                .replace("+", "%20")
            val sep = if ('?' in result) '&' else '?'
            result += "${sep}key=$encodedKey"
        }
        return result
    }

    /**
     * Maps target language display name or BCP-47 tag to Gemini Live Translate targetLanguageCode.
     */
    fun getBcp47LanguageCode(targetLang: String?): String {
        val t = (targetLang ?: "").lowercase(Locale.ROOT)
        if (t.contains("中文") || t.contains("chinese") || t.contains("zh")) {
            if (t.contains("繁體") || t.contains("繁体") || t.contains("traditional") ||
                t.contains("zh-tw") || t.contains("zh-hant")
            ) {
                return "zh-Hant"
            }
            return "zh-Hans"
        }
        for ((regex, code) in TARGET_LANG_RULES) {
            if (regex.containsMatchIn(t)) return code
        }
        return "zh-Hans"
    }

    /**
     * Resolves explicit `inputAudioTranscription.languageCodes` for the 9-language matrix,
     * returning `null` (which serializes as `{}`) for Auto Detect.
     */
    fun resolveInputTranscriptionForLang(sourceLang: String?): List<String>? {
        val rawSrc = (sourceLang ?: "").trim()
        if (rawSrc.isEmpty() || AUTO_LANG_REGEX.containsMatchIn(rawSrc)) return null
        val lower = rawSrc.lowercase(Locale.ROOT)
        return when {
            lower.contains("日语") || lower.contains("日語") || lower.contains("japanese") || JA_CODE_PREFIX_REGEX.containsMatchIn(lower) ->
                listOf("ja-JP")
            lower.contains("英语") || lower.contains("english") || EN_CODE_PREFIX_REGEX.containsMatchIn(lower) ->
                listOf("en-US")
            lower.contains("韩语") || lower.contains("韓語") || lower.contains("korean") || KO_CODE_PREFIX_REGEX.containsMatchIn(lower) ->
                listOf("ko-KR")
            lower.contains("繁體") || lower.contains("繁体") || lower.contains("traditional") ||
                lower.contains("zh-tw") || lower.contains("zh-hant") ->
                listOf("zh-TW")
            lower.contains("中文") || lower.contains("chinese") || ZH_CODE_PREFIX_REGEX.containsMatchIn(lower) ->
                listOf("zh-CN")
            lower.contains("法语") || lower.contains("法語") || lower.contains("french") || FR_CODE_PREFIX_REGEX.containsMatchIn(lower) ->
                listOf("fr-FR")
            lower.contains("德语") || lower.contains("德語") || lower.contains("german") || DE_CODE_PREFIX_REGEX.containsMatchIn(lower) ->
                listOf("de-DE")
            lower.contains("西班牙") || lower.contains("spanish") || ES_CODE_PREFIX_REGEX.containsMatchIn(lower) ->
                listOf("es-ES")
            lower.contains("俄语") || lower.contains("俄語") || lower.contains("russian") || RU_CODE_PREFIX_REGEX.containsMatchIn(lower) ->
                listOf("ru-RU")
            else -> null
        }
    }

    fun resolveInputTranscriptionJson(sourceLang: String?): JsonObject {
        val obj = JsonObject()
        val codes = resolveInputTranscriptionForLang(sourceLang)
        if (!codes.isNullOrEmpty()) {
            val arr = JsonArray()
            for (c in codes) arr.add(c)
            obj.add("languageCodes", arr)
        }
        return obj
    }

    fun resolveTargetLanguageLabel(targetLang: String?, bcpCode: String = getBcp47LanguageCode(targetLang)): String {
        return TARGET_LABEL_MAP[bcpCode] ?: run {
            val cleaned = cleanContextField(targetLang, 40).ifEmpty { bcpCode }
            "$cleaned ($bcpCode)"
        }
    }

    fun cleanContextField(raw: String?, maxLen: Int): String {
        if (raw.isNullOrEmpty()) return ""
        val collapsed = MULTI_WHITESPACE_REGEX.replace(CONTROL_SPACE_REGEX.replace(raw, " "), " ").trim()
        return if (maxLen > 0) collapsed.take(maxLen) else collapsed
    }

    fun cleanDescriptionField(raw: String?, maxLen: Int): String {
        if (raw.isNullOrEmpty()) return ""
        var s = CONTROL_SPACE_REGEX.replace(raw, " ")
        s = URL_IN_DESC_REGEX.replace(s, " ")
        s = WWW_IN_DESC_REGEX.replace(s, " ")
        s = MULTI_WHITESPACE_REGEX.replace(s, " ").trim()
        s = DESC_MORE_SUFFIX_REGEX.replace(s, "").trim()
        return if (maxLen > 0) s.take(maxLen).trim() else s
    }

    fun formatConcisePageContextLines(
        ctx: PageContext?,
        maxChars: Int = MAX_SYSTEM_CONTEXT_CHARS
    ): List<String> {
        if (ctx == null) return emptyList()
        val limit = if (maxChars > 0) maxChars else MAX_SYSTEM_CONTEXT_CHARS
        val lines = ArrayList<String>(4)
        var used = 0

        val chan = cleanContextField(ctx.channel, 52)
        val title = cleanContextField(ctx.title, 120)
        val tagsArr = ctx.tags
            .map { cleanContextField(it.removePrefix("#"), 30) }
            .filter { it.isNotEmpty() }
            .take(4)
        val desc = cleanDescriptionField(ctx.description, 220)

        if (chan.isNotEmpty()) {
            lines.add("Speaker / Channel: $chan")
            used += chan.length
        }
        if (title.isNotEmpty()) {
            val allowTitle = max(40, min(120, limit - used))
            val tVal = title.take(allowTitle).trim()
            if (tVal.isNotEmpty()) {
                lines.add("Stream / Video Title: $tVal")
                used += tVal.length
            }
        }
        if (tagsArr.isNotEmpty() && used < limit - 16) {
            val tagStr = tagsArr.joinToString(", ") { "#$it" }.take(max(20, limit - used))
            if (tagStr.isNotEmpty()) {
                lines.add("Topic Tags: $tagStr")
                used += tagStr.length
            }
        }
        val remForDesc = limit - used
        if (desc.isNotEmpty() && remForDesc >= 28 &&
            (title.isEmpty() || !desc.equals(title, ignoreCase = true))
        ) {
            var summary = desc.take(remForDesc).trim()
            if (desc.length > remForDesc) {
                val lastSpace = summary.lastIndexOf(' ')
                if (lastSpace > floor(remForDesc * 0.6).toInt()) {
                    summary = summary.substring(0, lastSpace).trim()
                }
                summary = TRAILING_PUNCT_REGEX.replace(summary, "") + "\u2026"
            }
            if (summary.isNotEmpty()) {
                lines.add("Description: $summary")
            }
        }
        return lines
    }

    /**
     * Builds the native Enhanced Mode `systemInstruction` text.
     *
     * Returns empty string `""` in [TranslationMode.STANDARD] so zero context or glossary
     * is injected during baseline operation.
     */
    fun buildNativeEnhancedSystemInstruction(
        cfg: AppConfig,
        glossaryEngine: GlossaryEngine,
        pageCtx: PageContext = cfg.toPageContext()
    ): String {
        if (cfg.translationMode != TranslationMode.ENHANCED) return ""

        val targetCode = getBcp47LanguageCode(cfg.targetLang)
        val targetLabel = resolveTargetLanguageLabel(cfg.targetLang, targetCode)
        val isChineseTarget = targetCode == "zh-Hans" || targetCode == "zh-Hant"

        val customEntries = GlossaryEngine.parseGlossaryEntries(cfg.customGlossary)
        val selection = glossaryEngine.selectDynamicGlossary(
            pageCtx = pageCtx,
            manualPackIds = cfg.enabledPresetPacks,
            autoPresetGlossary = cfg.autoPresetGlossary,
            customEntries = customEntries,
            maxPresetEntries = MAX_PRESET_GLOSSARY_INJECT
        )
        val effectivePageCtx = if (cfg.autoPageContext) pageCtx else PageContext.EMPTY

        val customKeySet = customEntries.map { it.source.lowercase(Locale.ROOT) }.toHashSet()
        val fixedPairs = ArrayList<String>()
        val properNouns = ArrayList<String>()
        val seenNouns = HashSet<String>()
        val registerHints = if (isChineseTarget) selection.registerHints else emptyList()
        val domainSourceTerms = ArrayList<String>()
        val seenDomainTerms = HashSet<String>()

        fun addNoun(noun: String) {
            val k = noun.lowercase(Locale.ROOT)
            if (seenNouns.add(k)) {
                properNouns.add(noun)
            }
        }

        // Dynamically ranked Top-100 preset entries (already capped at MAX_PRESET_GLOSSARY_INJECT)
        val presetEntries = selection.selectedPresetEntries.take(MAX_PRESET_GLOSSARY_INJECT)
        for (entry in presetEntries) {
            if (entry.source.lowercase(Locale.ROOT) in customKeySet) continue
            when {
                entry.type == GlossaryEntryType.NOUN -> addNoun(entry.source)
                isChineseTarget -> fixedPairs.add("${entry.source} = ${entry.target}")
                else -> {
                    val dk = entry.source.lowercase(Locale.ROOT)
                    if (seenDomainTerms.add(dk)) {
                        domainSourceTerms.add(entry.source)
                    }
                }
            }
        }

        // User's custom glossary entries always take top priority
        for (entry in customEntries) {
            if (entry.type == GlossaryEntryType.PAIR) {
                fixedPairs.add("${entry.source} = ${entry.target}")
            } else {
                addNoun(entry.source)
            }
        }

        val sections = ArrayList<String>(6)
        sections.add(
            "Translate all incoming spoken audio into $targetLabel for real-time simultaneous interpretation. Output only the natural translation of the spoken audio."
        )

        val ctxLines = formatConcisePageContextLines(effectivePageCtx, MAX_SYSTEM_CONTEXT_CHARS)
        if (ctxLines.isNotEmpty()) {
            sections.add(
                "Page Context (use solely to disambiguate homophones, names, and domain terms):\n${ctxLines.joinToString("\n")}"
            )
        }

        if (registerHints.isNotEmpty()) {
            var styleLine = "Translation Register: ${registerHints.joinToString(" ")}"
            if (targetCode == "zh-Hant") {
                styleLine += " Render Chinese output and glossary terms in Traditional Chinese script (zh-Hant)."
            }
            sections.add(styleLine)
        } else if (targetCode == "zh-Hant") {
            sections.add("Render Chinese output and glossary terms in Traditional Chinese script (zh-Hant).")
        }

        if (domainSourceTerms.isNotEmpty()) {
            sections.add(
                "Source Domain Terms (recognize accurately and translate naturally into $targetLabel): ${domainSourceTerms.joinToString(", ")}"
            )
        }

        if (fixedPairs.isNotEmpty()) {
            sections.add(
                "Fixed Glossary Rules (when the source term is spoken, use the specified target translation):\n${fixedPairs.joinToString("\n")}"
            )
        }

        if (properNouns.isNotEmpty()) {
            sections.add(
                "Untranslated Proper Nouns (keep unchanged as-is when spoken): ${properNouns.joinToString(", ")}"
            )
        }

        return sections.joinToString("\n\n")
    }

    /**
     * Constructs the exact Bidi `setup` JSON payload as a [JsonObject].
     */
    fun buildSetupPayloadObject(
        cfg: AppConfig,
        glossaryEngine: GlossaryEngine,
        pageCtx: PageContext = cfg.toPageContext()
    ): JsonObject {
        val model = normalizeModelName(cfg.model)
        val useLegacy = isLiveTranslateModel(model) && cfg.protocolMode.equals("legacy", ignoreCase = true)

        val setupObj = JsonObject()
        setupObj.addProperty("model", model)

        if (useLegacy) {
            val srcHint = if (cfg.sourceLang.isNotBlank() && !AUTO_LANG_REGEX.containsMatchIn(cfg.sourceLang)) {
                " Source spoken language: ${cfg.sourceLang}."
            } else {
                ""
            }
            val legacyPrompt =
                "[CRITICAL DIRECTIVE]: You are a Real-Time Simultaneous Audio Interpreter. Output ONLY natural translations of the incoming speech in the target language.$srcHint\n\n" +
                    "[MODE]: Real-time simultaneous interpretation of the incoming audio. Output ONLY the translated text in the target language, continuously, without waiting for turns."

            val genConfig = JsonObject().apply {
                add("responseModalities", JsonArray().apply {
                    add(if (cfg.responseModality.equals("AUDIO", ignoreCase = true)) "AUDIO" else "TEXT")
                })
                addProperty("temperature", 0.3)
            }
            setupObj.add("generationConfig", genConfig)
            setupObj.add("inputAudioTranscription", JsonObject())
            setupObj.add("outputAudioTranscription", JsonObject())
            setupObj.add("contextWindowCompression", JsonObject().apply {
                add("slidingWindow", JsonObject())
            })
            setupObj.add("systemInstruction", buildSystemInstructionObject(legacyPrompt))
            return JsonObject().apply { add("setup", setupObj) }
        }

        val targetCode = getBcp47LanguageCode(cfg.targetLang)
        val inputTrans = resolveInputTranscriptionJson(cfg.sourceLang)
        val modality = if (cfg.responseModality.equals("TEXT", ignoreCase = true)) "TEXT" else "AUDIO"

        if (!isLiveTranslateModel(model)) {
            // Non-live-translate generic multimodal Gemini model compatibility
            val genConfig = JsonObject().apply {
                add("responseModalities", JsonArray().apply { add(modality) })
                addProperty("temperature", 0.3)
            }
            setupObj.add("generationConfig", genConfig)
            setupObj.add("inputAudioTranscription", inputTrans)
            setupObj.add("outputAudioTranscription", JsonObject())
            setupObj.add("contextWindowCompression", JsonObject().apply {
                add("slidingWindow", JsonObject())
            })
            val sysText = buildNativeEnhancedSystemInstruction(cfg, glossaryEngine, pageCtx)
                .ifEmpty { "You are a real-time interpreter. Translate all incoming audio into $targetCode." }
            setupObj.add("systemInstruction", buildSystemInstructionObject(sysText))
            return JsonObject().apply { add("setup", setupObj) }
        }

        val translationConfig = JsonObject().apply {
            addProperty("targetLanguageCode", targetCode)
            addProperty("echoTargetLanguage", true)
        }
        val genConfig = JsonObject().apply {
            add("responseModalities", JsonArray().apply { add(modality) })
            add("translationConfig", translationConfig)
        }
        setupObj.add("generationConfig", genConfig)
        setupObj.add("inputAudioTranscription", inputTrans)
        setupObj.add("outputAudioTranscription", JsonObject())
        setupObj.add("contextWindowCompression", JsonObject().apply {
            add("slidingWindow", JsonObject())
        })

        // CRITICAL: systemInstruction MUST be completely omitted in STANDARD mode
        if (cfg.translationMode == TranslationMode.ENHANCED) {
            val sysText = buildNativeEnhancedSystemInstruction(cfg, glossaryEngine, pageCtx)
            if (sysText.isNotEmpty()) {
                setupObj.add("systemInstruction", buildSystemInstructionObject(sysText))
            }
        }

        return JsonObject().apply { add("setup", setupObj) }
    }

    /**
     * Serializes the exact Bidi `setup` JSON payload string.
     */
    fun buildSetupPayloadJson(
        cfg: AppConfig,
        glossaryEngine: GlossaryEngine,
        pageCtx: PageContext = cfg.toPageContext()
    ): String {
        return gson.toJson(buildSetupPayloadObject(cfg, glossaryEngine, pageCtx))
    }

    /**
     * Builds the `realtimeInput` JSON frame for a 16kHz signed 16-bit LE mono PCM audio chunk.
     */
    fun buildAudioChunkJson(
        pcm16LeBytes: ByteArray,
        audioFrameStyle: String = "mediaChunks"
    ): String {
        val b64 = Base64.getEncoder().encodeToString(pcm16LeBytes)
        return if (audioFrameStyle == "audio") {
            """{"realtimeInput":{"audio":{"data":"$b64","mimeType":"audio/pcm;rate=16000"}}}"""
        } else {
            """{"realtimeInput":{"mediaChunks":[{"mimeType":"audio/pcm;rate=16000","data":"$b64"}]}}"""
        }
    }

    /**
     * Computes a deterministic setup signature used to detect whether runtime config/glossary/context
     * changes require seamless standby session rotation (ignoring pure UI settings like opacity/fontSize).
     */
    fun computeSetupSignature(
        cfg: AppConfig,
        glossaryEngine: GlossaryEngine,
        pageCtx: PageContext = cfg.toPageContext()
    ): String {
        val model = normalizeModelName(cfg.model)
        val obj = JsonObject()
        obj.addProperty("model", model)
        obj.addProperty("targetCode", getBcp47LanguageCode(cfg.targetLang))
        obj.addProperty("responseModality", if (cfg.responseModality.equals("TEXT", ignoreCase = true)) "TEXT" else "AUDIO")
        if (isLiveTranslateModel(model) && cfg.protocolMode.equals("legacy", ignoreCase = true)) {
            obj.addProperty("mode", "legacy")
            val srcHint = if (cfg.sourceLang.isNotBlank() && !AUTO_LANG_REGEX.containsMatchIn(cfg.sourceLang)) {
                cfg.sourceLang
            } else {
                ""
            }
            obj.addProperty("srcHint", srcHint)
            return gson.toJson(obj)
        }
        val sysText = buildNativeEnhancedSystemInstruction(cfg, glossaryEngine, pageCtx)
        val inputTrans = resolveInputTranscriptionJson(cfg.sourceLang)
        obj.addProperty("mode", cfg.translationMode.wireValue)
        obj.addProperty("sysText", sysText)
        obj.add("inputTrans", inputTrans)
        return gson.toJson(obj)
    }

    /**
     * Redacts API keys from any error message or URL string.
     */
    fun sanitizeErrorMessage(msg: String?): String {
        if (msg.isNullOrEmpty()) return ""
        val step1 = REDACT_KEY_PARAM_REGEX.replace(msg, "$1***REDACTED***")
        return REDACT_AIZA_REGEX.replace(step1, "***REDACTED***")
    }

    fun sanitizeUrl(url: String?): String = sanitizeErrorMessage(url)

    /**
     * Parses Protobuf Duration values such as `"59s"`, `"30.5s"`, or numeric seconds.
     */
    fun parseDurationSeconds(value: Any?): Double {
        return when (value) {
            is Number -> {
                val d = value.toDouble()
                if (d.isFinite()) max(0.0, d) else 0.0
            }
            is String -> {
                val cleaned = value.trim().removeSuffix("s").removeSuffix("S").trim()
                val parsed = cleaned.toDoubleOrNull()
                if (parsed != null && parsed.isFinite()) max(0.0, parsed) else 0.0
            }
            else -> 0.0
        }
    }

    /**
     * Exponential backoff with ±20% jitter: 600ms, 1.2s, 2.4s, 4.8s, capped at 8000ms.
     */
    fun calculateBackoffDelay(attempt: Int, randomUnit: Double = Math.random()): Long {
        val safeAttempt = max(0, attempt)
        val base = BACKOFF_BASE_MS * 2.0.pow(safeAttempt.toDouble())
        val safeRand = if (randomUnit.isFinite()) randomUnit.coerceIn(0.0, 1.0) else 0.5
        val jitter = 0.8 + safeRand * 0.4
        return min((base * jitter).roundToLong(), BACKOFF_MAX_MS)
    }

    /**
     * Determines whether an error/close code is terminal (stop retrying) vs transient (retry).
     *
     * For custom proxy gateways, server-side key rotation means 1008/404/429/440x can be transient,
     * whereas explicit invalid API keys, 1007/INVALID_ARGUMENT, or official-endpoint auth/quota/model
     * errors terminate reconnects immediately.
     */
    fun isTerminalError(code: Int?, reasonOrMessage: String?, apiHost: String?): Boolean {
        val str = reasonOrMessage ?: ""
        val isOfficial = isOfficialApiHost(apiHost)

        if (TERMINAL_KEY_REGEX.containsMatchIn(str)) return true
        if (code == 1007 || TERMINAL_INVALID_ARG_REGEX.containsMatchIn(str)) return true
        if (code == 400 && TERMINAL_400_REGEX.containsMatchIn(str)) return true
        if (code == 401 || code == 403) {
            if (TERMINAL_AUTH_REGEX.containsMatchIn(str)) return true
        }

        if (isOfficial) {
            if (code == 1008 || code == 404 || code == 429) return true
            if (code == 400 || code == 401 || code == 403 || code == 4400 || code == 4401 || code == 4403) return true
            if (TERMINAL_OFFICIAL_REGEX.containsMatchIn(str)) return true
        }
        return false
    }

    fun formatTerminalErrorMessage(code: Int?, reasonOrMessage: String?): String {
        val clean = sanitizeErrorMessage(
            reasonOrMessage?.takeIf { it.isNotBlank() } ?: "code ${code ?: -1}"
        ).take(100)
        return when {
            code == 429 || QUOTA_ERR_REGEX.containsMatchIn(clean) ->
                "配额或计费受限 ($clean)，请检查 API 配额或更换代理节点"
            code == 404 || NOT_FOUND_ERR_REGEX.containsMatchIn(clean) ->
                "模型或端点不可用 ($clean)，请在设置中确认模型名称"
            code == 1007 || code == 400 || INVALID_REQ_ERR_REGEX.containsMatchIn(clean) ->
                "请求参数或协议无效 ($clean)，请检查模型与协议设置"
            code == 1008 ->
                "策略或权限拒绝 ($clean)，请检查 API Key 与模型权限"
            else ->
                "鉴权失败: $clean"
        }
    }

    /**
     * Lightweight script-based source language detector (`ja`, `ko`, `en`, `zh`, `auto`).
     */
    fun detectLanguageFromText(text: String?): String {
        if (text.isNullOrEmpty()) return "auto"
        var kanaCount = 0
        var hangulCount = 0
        var latinCount = 0
        var cjkCount = 0

        for (i in text.indices) {
            val code = text[i].code
            when {
                code in 0x3040..0x30FF -> {
                    kanaCount++
                    if (kanaCount >= 2) return "ja"
                }
                code in 0xAC00..0xD7AF || code in 0x1100..0x11FF || code in 0x3130..0x318F -> {
                    hangulCount++
                    if (hangulCount >= 2) return "ko"
                }
                code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF -> {
                    cjkCount++
                }
                code in 65..90 || code in 97..122 -> {
                    latinCount++
                }
            }
        }

        if (kanaCount > 0) return "ja"
        if (hangulCount > 0) return "ko"
        if (latinCount > 8 && latinCount > cjkCount * 1.2) return "en"
        if (cjkCount == 0 && latinCount >= 6) return "en"
        if (cjkCount > 5) return "zh"
        return "auto"
    }

    private fun buildSystemInstructionObject(text: String): JsonObject {
        val part = JsonObject().apply { addProperty("text", text) }
        val parts = JsonArray().apply { add(part) }
        return JsonObject().apply { add("parts", parts) }
    }
}
