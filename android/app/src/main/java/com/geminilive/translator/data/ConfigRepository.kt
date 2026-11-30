package com.geminilive.translator.data

import android.content.Context
import android.content.SharedPreferences
import com.geminilive.translator.model.ALLOWED_PRESET_PACK_IDS
import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.AudioSourceMode
import com.geminilive.translator.model.CONFIG_SCHEMA_VERSION
import com.geminilive.translator.model.DEFAULT_FONT_SIZE_SP
import com.geminilive.translator.model.DEFAULT_MODEL
import com.geminilive.translator.model.DEFAULT_OVERLAY_HEIGHT_DP
import com.geminilive.translator.model.DEFAULT_OVERLAY_OPACITY
import com.geminilive.translator.model.DEFAULT_OVERLAY_WIDTH_DP
import com.geminilive.translator.model.DEFAULT_OVERLAY_X_FRACTION
import com.geminilive.translator.model.DEFAULT_OVERLAY_Y_FRACTION
import com.geminilive.translator.model.DisplayMode
import com.geminilive.translator.model.LEGACY_PRESET_PACK_MIGRATION_MAP
import com.geminilive.translator.model.MAX_CUSTOM_GLOSSARY_CHARS
import com.geminilive.translator.model.MAX_CUSTOM_GLOSSARY_ENTRIES
import com.geminilive.translator.model.MAX_FONT_SIZE_SP
import com.geminilive.translator.model.MAX_OVERLAY_HEIGHT_DP
import com.geminilive.translator.model.MAX_OVERLAY_OPACITY
import com.geminilive.translator.model.MAX_OVERLAY_WIDTH_DP
import com.geminilive.translator.model.MIN_FONT_SIZE_SP
import com.geminilive.translator.model.MIN_OVERLAY_HEIGHT_DP
import com.geminilive.translator.model.MIN_OVERLAY_OPACITY
import com.geminilive.translator.model.MIN_OVERLAY_WIDTH_DP
import com.geminilive.translator.model.OFFICIAL_HOST
import com.geminilive.translator.model.SUPPORTED_SOURCE_LANGS
import com.geminilive.translator.model.SUPPORTED_TARGET_LANGS
import com.geminilive.translator.model.TranslationMode
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.roundToInt

class ConfigRepository(
    private val prefs: SharedPreferences
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    private val lock = Any()

    fun load(): AppConfig = synchronized(lock) {
        val rawJson = prefs.getString(KEY_CONFIG_JSON, null)
        val loaded = sanitizeFromJson(rawJson)
        if (rawJson.isNullOrBlank()) {
            persistLocked(loaded, sync = false)
        }
        loaded
    }

    fun save(config: AppConfig, sync: Boolean = false): AppConfig = synchronized(lock) {
        val sanitized = sanitizeConfig(config)
        persistLocked(sanitized, sync = sync)
        sanitized
    }

    fun update(sync: Boolean = false, transform: (AppConfig) -> AppConfig): AppConfig = synchronized(lock) {
        val current = sanitizeFromJson(prefs.getString(KEY_CONFIG_JSON, null))
        val updated = sanitizeConfig(transform(current))
        persistLocked(updated, sync = sync)
        updated
    }

    private fun persistLocked(config: AppConfig, sync: Boolean) {
        val json = gson.toJson(config)
        val editor = prefs.edit().putString(KEY_CONFIG_JSON, json)
        if (sync) {
            editor.commit()
        } else {
            editor.apply()
        }
    }

    companion object {
        const val PREFS_NAME: String = "gemini_live_translator_prefs"
        const val KEY_CONFIG_JSON: String = "app_config_v3"

        private val gson: Gson = Gson()
        private val ZERO_WIDTH_REGEX = Regex("[\\u200B-\\u200D\\uFEFF]")
        private val CONTROL_CHARS_REGEX = Regex("[\\u200B-\\u200D\\uFEFF\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]")
        private val LEGACY_MODEL_REGEX = Regex("gemini-1\\.[05]|gemini-2\\.|gemini-3\\.1", RegexOption.IGNORE_CASE)
        private val ALLOWED_PACK_SET = ALLOWED_PRESET_PACK_IDS.toSet()

        fun cleanInputString(value: String?): String {
            if (value == null) return ""
            return ZERO_WIDTH_REGEX.replace(value, "").trim()
        }

        fun normalizePresetPackIds(rawIds: Collection<String>?): List<String> {
            if (rawIds == null || rawIds.isEmpty()) return emptyList()
            val seen = LinkedHashSet<String>()
            for (raw in rawIds) {
                val trimmed = cleanInputString(raw)
                if (trimmed.isEmpty()) continue
                val mapped = when {
                    trimmed in ALLOWED_PACK_SET -> trimmed
                    else -> LEGACY_PRESET_PACK_MIGRATION_MAP[trimmed].orEmpty()
                }
                if (mapped.isNotEmpty() && mapped in ALLOWED_PACK_SET) {
                    seen.add(mapped)
                }
            }
            return seen.toList()
        }

        fun sanitizeCustomGlossary(rawGlossary: String?): String {
            if (rawGlossary.isNullOrEmpty()) return ""
            val normalized = CONTROL_CHARS_REGEX.replace(rawGlossary, "")
                .replace("\r\n", "\n")
                .replace('\r', '\n')
            val lines = normalized.split('\n')
            val out = ArrayList<String>(lines.size.coerceAtMost(MAX_CUSTOM_GLOSSARY_ENTRIES + 64))
            var nonBlankCount = 0
            for (line in lines) {
                val trimmedEnd = line.trimEnd().take(260)
                if (trimmedEnd.isNotBlank()) {
                    nonBlankCount++
                    if (nonBlankCount > MAX_CUSTOM_GLOSSARY_ENTRIES) break
                } else if (out.isNotEmpty() && out.last().isEmpty()) {
                    continue
                }
                out.add(trimmedEnd)
            }
            return out.joinToString("\n").trim().take(MAX_CUSTOM_GLOSSARY_CHARS)
        }

        fun sanitizeManualContext(rawContext: String?): String {
            if (rawContext.isNullOrEmpty()) return ""
            return CONTROL_CHARS_REGEX.replace(rawContext, " ")
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
                .take(600)
        }

        fun sanitizeConfig(raw: AppConfig): AppConfig {
            val cleanedHost = cleanInputString(raw.apiHost).ifEmpty { OFFICIAL_HOST }
            val cleanedKey = cleanInputString(raw.apiKey)
            val cleanedModelRaw = cleanInputString(raw.model)
            val cleanedModel = if (cleanedModelRaw.isEmpty() || LEGACY_MODEL_REGEX.containsMatchIn(cleanedModelRaw)) {
                DEFAULT_MODEL
            } else {
                cleanedModelRaw
            }

            val cleanedSourceLang = cleanInputString(raw.sourceLang).ifEmpty { SUPPORTED_SOURCE_LANGS.first() }
            val cleanedTargetLang = cleanInputString(raw.targetLang).ifEmpty { SUPPORTED_TARGET_LANGS.first() }
            val cleanedTargetPkgRaw = cleanInputString(raw.targetAppPackage).take(160)
            val cleanedTargetPkg = if (cleanedTargetPkgRaw.any { it.isWhitespace() }) "" else cleanedTargetPkgRaw
            val cleanedTargetLabel = if (cleanedTargetPkg.isEmpty()) {
                ""
            } else {
                cleanInputString(raw.targetAppLabel).take(80)
            }

            val audioFrameStyle = if (raw.audioFrameStyle == "audio") "audio" else "mediaChunks"
            val protocolMode = if (raw.protocolMode == "legacy") "legacy" else "native"
            val responseModality = if (raw.responseModality.equals("TEXT", ignoreCase = true)) "TEXT" else "AUDIO"

            val fontSizeSp = clampFloat(raw.fontSizeSp, MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP, DEFAULT_FONT_SIZE_SP)
            val opacityRaw = clampFloat(raw.overlayOpacity, MIN_OVERLAY_OPACITY, MAX_OVERLAY_OPACITY, DEFAULT_OVERLAY_OPACITY)
            val overlayOpacity = (opacityRaw * 100f).roundToInt() / 100f

            val widthDp = clampFloat(raw.overlayWidthDp, MIN_OVERLAY_WIDTH_DP, MAX_OVERLAY_WIDTH_DP, DEFAULT_OVERLAY_WIDTH_DP)
            val heightDp = clampFloat(raw.overlayHeightDp, MIN_OVERLAY_HEIGHT_DP, MAX_OVERLAY_HEIGHT_DP, DEFAULT_OVERLAY_HEIGHT_DP)
            val xFraction = clampFloat(raw.overlayXFraction, 0f, 1f, DEFAULT_OVERLAY_X_FRACTION)
            val yFraction = clampFloat(raw.overlayYFraction, 0f, 1f, DEFAULT_OVERLAY_Y_FRACTION)

            val anchorWidthDp = clampFloat(raw.overlayAnchorWidthDp, MIN_OVERLAY_WIDTH_DP, MAX_OVERLAY_WIDTH_DP, widthDp)
            val anchorHeightDp = clampFloat(raw.overlayAnchorHeightDp, MIN_OVERLAY_HEIGHT_DP, MAX_OVERLAY_HEIGHT_DP, heightDp)
            val anchorFontSp = clampFloat(raw.overlayAnchorFontSp, MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP, fontSizeSp)

            return raw.copy(
                apiHost = cleanedHost,
                apiKey = cleanedKey,
                model = cleanedModel,
                sourceLang = cleanedSourceLang,
                targetLang = cleanedTargetLang,
                targetAppPackage = cleanedTargetPkg,
                targetAppLabel = cleanedTargetLabel,
                audioFrameStyle = audioFrameStyle,
                protocolMode = protocolMode,
                responseModality = responseModality,
                manualContext = sanitizeManualContext(raw.manualContext),
                enabledPresetPacks = normalizePresetPackIds(raw.enabledPresetPacks),
                customGlossary = sanitizeCustomGlossary(raw.customGlossary),
                fontSizeSp = fontSizeSp,
                overlayOpacity = overlayOpacity,
                overlayWidthDp = widthDp,
                overlayHeightDp = heightDp,
                overlayXFraction = xFraction,
                overlayYFraction = yFraction,
                overlayAnchorWidthDp = anchorWidthDp,
                overlayAnchorHeightDp = anchorHeightDp,
                overlayAnchorFontSp = anchorFontSp,
                schemaVersion = CONFIG_SCHEMA_VERSION
            )
        }

        fun sanitizeFromJson(rawJson: String?): AppConfig {
            if (rawJson.isNullOrBlank()) return sanitizeConfig(AppConfig())
            return try {
                val rootEl = JsonParser.parseString(rawJson)
                if (!rootEl.isJsonObject) return sanitizeConfig(AppConfig())
                val obj = rootEl.asJsonObject
                val defaults = AppConfig()

                val packs = extractStringList(obj, "enabledPresetPacks")
                val rawGlossary = extractGlossaryString(obj.get("customGlossary"))

                val rawConfig = AppConfig(
                    apiHost = obj.optString("apiHost", defaults.apiHost),
                    apiKey = obj.optString("apiKey", defaults.apiKey),
                    model = obj.optString("model", defaults.model),
                    sourceLang = obj.optString("sourceLang", defaults.sourceLang),
                    targetLang = obj.optString("targetLang", defaults.targetLang),
                    displayMode = DisplayMode.fromWire(obj.optStringOrNull("displayMode")),
                    audioSourceMode = AudioSourceMode.fromWire(
                        obj.optStringOrNull("audioSourceMode") ?: obj.optStringOrNull("audioMode")
                    ),
                    targetAppPackage = obj.optString("targetAppPackage", defaults.targetAppPackage),
                    targetAppLabel = obj.optString("targetAppLabel", defaults.targetAppLabel),
                    audioFrameStyle = obj.optString("audioFrameStyle", defaults.audioFrameStyle),
                    protocolMode = obj.optString("protocolMode", defaults.protocolMode),
                    responseModality = obj.optString("responseModality", defaults.responseModality),
                    translationMode = TranslationMode.fromWire(obj.optStringOrNull("translationMode")),
                    manualContext = obj.optString("manualContext", defaults.manualContext),
                    autoPageContext = obj.optBoolean("autoPageContext", defaults.autoPageContext),
                    autoPresetGlossary = obj.optBoolean("autoPresetGlossary", defaults.autoPresetGlossary),
                    enableMediaSessionContext = obj.optBoolean("enableMediaSessionContext", defaults.enableMediaSessionContext),
                    enableTranscriptAutoMatch = obj.optBoolean("enableTranscriptAutoMatch", defaults.enableTranscriptAutoMatch),
                    enabledPresetPacks = packs,
                    customGlossary = rawGlossary,
                    fontSizeSp = obj.optFloat("fontSizeSp", obj.optFloat("fontSize", defaults.fontSizeSp)),
                    scaleFontWithResize = obj.optBoolean("scaleFontWithResize", defaults.scaleFontWithResize),
                    overlayOpacity = obj.optFloat("overlayOpacity", obj.optFloat("opacity", defaults.overlayOpacity)),
                    lockTouchPassthrough = obj.optBoolean("lockTouchPassthrough", defaults.lockTouchPassthrough),
                    overlayLocked = obj.optBoolean("overlayLocked", defaults.overlayLocked),
                    overlayWidthDp = obj.optFloat("overlayWidthDp", defaults.overlayWidthDp),
                    overlayHeightDp = obj.optFloat("overlayHeightDp", defaults.overlayHeightDp),
                    overlayXFraction = obj.optFloat("overlayXFraction", defaults.overlayXFraction),
                    overlayYFraction = obj.optFloat("overlayYFraction", defaults.overlayYFraction),
                    overlayAnchorWidthDp = obj.optFloat("overlayAnchorWidthDp", defaults.overlayAnchorWidthDp),
                    overlayAnchorHeightDp = obj.optFloat("overlayAnchorHeightDp", defaults.overlayAnchorHeightDp),
                    overlayAnchorFontSp = obj.optFloat("overlayAnchorFontSp", defaults.overlayAnchorFontSp),
                    schemaVersion = CONFIG_SCHEMA_VERSION
                )
                sanitizeConfig(rawConfig)
            } catch (_: Throwable) {
                sanitizeConfig(AppConfig())
            }
        }

        private fun clampFloat(value: Float, min: Float, max: Float, fallback: Float): Float {
            if (!value.isFinite()) return fallback
            return value.coerceIn(min, max)
        }

        private fun JsonObject.optStringOrNull(key: String): String? {
            val el = get(key) ?: return null
            if (el.isJsonNull || !el.isJsonPrimitive) return null
            return runCatching { el.asString }.getOrNull()
        }

        private fun JsonObject.optString(key: String, fallback: String): String {
            return optStringOrNull(key) ?: fallback
        }

        private fun JsonObject.optBoolean(key: String, fallback: Boolean): Boolean {
            val el = get(key) ?: return fallback
            if (el.isJsonNull || !el.isJsonPrimitive) return fallback
            val prim = el.asJsonPrimitive
            return if (prim.isBoolean) prim.asBoolean else fallback
        }

        private fun JsonObject.optFloat(key: String, fallback: Float): Float {
            val el = get(key) ?: return fallback
            if (el.isJsonNull || !el.isJsonPrimitive) return fallback
            return runCatching {
                val f = el.asFloat
                if (f.isFinite()) f else fallback
            }.getOrDefault(fallback)
        }

        private fun extractStringList(obj: JsonObject, key: String): List<String> {
            val el = obj.get(key) ?: return emptyList()
            if (!el.isJsonArray) return emptyList()
            val list = ArrayList<String>()
            for (item in el.asJsonArray) {
                if (item != null && item.isJsonPrimitive) {
                    runCatching { item.asString }.getOrNull()?.let { list.add(it) }
                }
            }
            return list
        }

        private fun extractGlossaryString(el: JsonElement?): String {
            if (el == null || el.isJsonNull) return ""
            if (el.isJsonPrimitive) return runCatching { el.asString }.getOrDefault("")
            if (el.isJsonArray) {
                return el.asJsonArray
                    .mapNotNull { item ->
                        if (item != null && item.isJsonPrimitive) {
                            runCatching { item.asString }.getOrNull()
                        } else {
                            null
                        }
                    }
                    .joinToString("\n")
            }
            return ""
        }
    }
}
