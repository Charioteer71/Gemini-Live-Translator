package com.geminilive.translator.model

import com.google.gson.annotations.SerializedName

const val DEFAULT_MODEL: String = "models/gemini-4-live-translate"
const val GEMINI_3_5_LIVE_TRANSLATE_MODEL: String = "models/gemini-3.5-live-translate-preview"
const val OFFICIAL_HOST: String = "https://generativelanguage.googleapis.com"
const val CONFIG_SCHEMA_VERSION: Int = 3

const val MAX_CUSTOM_GLOSSARY_ENTRIES: Int = 500
const val MAX_CUSTOM_GLOSSARY_CHARS: Int = 32768
const val MAX_PRESET_GLOSSARY_INJECT: Int = 100

const val MIN_FONT_SIZE_SP: Float = 12f
const val MAX_FONT_SIZE_SP: Float = 34f
const val DEFAULT_FONT_SIZE_SP: Float = 16f

const val MIN_OVERLAY_OPACITY: Float = 0.15f
const val MAX_OVERLAY_OPACITY: Float = 1.0f
const val DEFAULT_OVERLAY_OPACITY: Float = 0.72f

const val MIN_OVERLAY_WIDTH_DP: Float = 200f
const val MAX_OVERLAY_WIDTH_DP: Float = 760f
const val DEFAULT_OVERLAY_WIDTH_DP: Float = 320f

const val MIN_OVERLAY_HEIGHT_DP: Float = 96f
const val MAX_OVERLAY_HEIGHT_DP: Float = 560f
const val DEFAULT_OVERLAY_HEIGHT_DP: Float = 168f

const val DEFAULT_OVERLAY_X_FRACTION: Float = 0.05f
const val DEFAULT_OVERLAY_Y_FRACTION: Float = 0.70f

val SUPPORTED_SOURCE_LANGS: List<String> = listOf(
    "自动识别 (Auto Detect)",
    "日语 (Japanese)",
    "英语 (English)",
    "韩语 (Korean)",
    "中文 (Chinese)",
    "繁体中文 (Traditional Chinese)",
    "法语 (French)",
    "德语 (German)",
    "西班牙语 (Spanish)",
    "俄语 (Russian)"
)

val SUPPORTED_TARGET_LANGS: List<String> = listOf(
    "中文普通话 (Chinese)",
    "繁体中文 (Traditional Chinese)",
    "英语 (English)",
    "日语 (Japanese)",
    "韩语 (Korean)",
    "法语 (French)",
    "德语 (German)",
    "西班牙语 (Spanish)",
    "俄语 (Russian)"
)

val ALLOWED_PRESET_PACK_IDS: List<String> = listOf(
    "ai_tech",
    "vtuber_acgn",
    "media_podcast_culture",
    "gaming_esports_sim",
    "history_politics_econ",
    "science_medicine_academia"
)

val LEGACY_PRESET_PACK_MIGRATION_MAP: Map<String, String> = mapOf(
    "ai_tech" to "ai_tech",
    "jp_stream_music" to "vtuber_acgn",
    "gaming_sim" to "gaming_esports_sim",
    "academic_finance" to "history_politics_econ"
)

enum class DisplayMode(val wireValue: String, val label: String) {
    @SerializedName(value = "BILINGUAL", alternate = ["bilingual"])
    BILINGUAL("bilingual", "双语"),

    @SerializedName(value = "TRANS_ONLY", alternate = ["trans", "trans_only"])
    TRANS_ONLY("trans", "仅译文"),

    @SerializedName(value = "ORIG_ONLY", alternate = ["orig", "orig_only"])
    ORIG_ONLY("orig", "仅原文");

    companion object {
        fun fromWire(value: String?): DisplayMode {
            return when (value?.trim()?.lowercase()) {
                "trans", "trans_only" -> TRANS_ONLY
                "orig", "orig_only" -> ORIG_ONLY
                else -> BILINGUAL
            }
        }
    }
}

enum class AudioSourceMode(val wireValue: String, val label: String) {
    @SerializedName(value = "SCREEN_AUDIO", alternate = ["screen", "screen_audio", "video"])
    SCREEN_AUDIO("screen", "屏幕音频"),

    @SerializedName(value = "MICROPHONE", alternate = ["mic", "microphone"])
    MICROPHONE("mic", "麦克风");

    companion object {
        fun fromWire(value: String?): AudioSourceMode {
            return when (value?.trim()?.lowercase()) {
                "mic", "microphone" -> MICROPHONE
                else -> SCREEN_AUDIO
            }
        }
    }
}

enum class TranslationMode(val wireValue: String, val label: String) {
    @SerializedName(value = "STANDARD", alternate = ["standard"])
    STANDARD("standard", "标准模式"),

    @SerializedName(value = "ENHANCED", alternate = ["enhanced"])
    ENHANCED("enhanced", "语境与术语增强");

    companion object {
        fun fromWire(value: String?): TranslationMode {
            return when (value?.trim()?.lowercase()) {
                "enhanced" -> ENHANCED
                else -> STANDARD
            }
        }
    }
}

enum class SessionStatusKind {
    IDLE,
    CONNECTING,
    CONNECTED,
    PAUSED,
    RECONNECTING,
    ROTATING,
    ERROR
}

data class AppConfig(
    @SerializedName("apiHost")
    val apiHost: String = OFFICIAL_HOST,
    @SerializedName("apiKey")
    val apiKey: String = "",
    @SerializedName("model")
    val model: String = DEFAULT_MODEL,
    @SerializedName("sourceLang")
    val sourceLang: String = SUPPORTED_SOURCE_LANGS.first(),
    @SerializedName("targetLang")
    val targetLang: String = SUPPORTED_TARGET_LANGS.first(),
    @SerializedName("displayMode")
    val displayMode: DisplayMode = DisplayMode.BILINGUAL,
    @SerializedName("audioSourceMode")
    val audioSourceMode: AudioSourceMode = AudioSourceMode.SCREEN_AUDIO,
    @SerializedName("targetAppPackage")
    val targetAppPackage: String = "",
    @SerializedName("targetAppLabel")
    val targetAppLabel: String = "",
    @SerializedName("audioFrameStyle")
    val audioFrameStyle: String = "mediaChunks",
    @SerializedName("protocolMode")
    val protocolMode: String = "native",
    @SerializedName("responseModality")
    val responseModality: String = "AUDIO",
    @SerializedName("translationMode")
    val translationMode: TranslationMode = TranslationMode.STANDARD,
    @SerializedName("manualContext")
    val manualContext: String = "",
    @SerializedName("autoPageContext")
    val autoPageContext: Boolean = true,
    @SerializedName("autoPresetGlossary")
    val autoPresetGlossary: Boolean = false,
    @SerializedName("enableMediaSessionContext")
    val enableMediaSessionContext: Boolean = true,
    @SerializedName("enableTranscriptAutoMatch")
    val enableTranscriptAutoMatch: Boolean = false,
    @SerializedName("enabledPresetPacks")
    val enabledPresetPacks: List<String> = emptyList(),
    @SerializedName("customGlossary")
    val customGlossary: String = "",
    @SerializedName("fontSizeSp")
    val fontSizeSp: Float = DEFAULT_FONT_SIZE_SP,
    @SerializedName("scaleFontWithResize")
    val scaleFontWithResize: Boolean = true,
    @SerializedName("overlayOpacity")
    val overlayOpacity: Float = DEFAULT_OVERLAY_OPACITY,
    @SerializedName("lockTouchPassthrough")
    val lockTouchPassthrough: Boolean = true,
    @SerializedName("overlayLocked")
    val overlayLocked: Boolean = false,
    @SerializedName("overlayWidthDp")
    val overlayWidthDp: Float = DEFAULT_OVERLAY_WIDTH_DP,
    @SerializedName("overlayHeightDp")
    val overlayHeightDp: Float = DEFAULT_OVERLAY_HEIGHT_DP,
    @SerializedName("overlayXFraction")
    val overlayXFraction: Float = DEFAULT_OVERLAY_X_FRACTION,
    @SerializedName("overlayYFraction")
    val overlayYFraction: Float = DEFAULT_OVERLAY_Y_FRACTION,
    @SerializedName("overlayAnchorWidthDp")
    val overlayAnchorWidthDp: Float = DEFAULT_OVERLAY_WIDTH_DP,
    @SerializedName("overlayAnchorHeightDp")
    val overlayAnchorHeightDp: Float = DEFAULT_OVERLAY_HEIGHT_DP,
    @SerializedName("overlayAnchorFontSp")
    val overlayAnchorFontSp: Float = DEFAULT_FONT_SIZE_SP,
    @SerializedName("schemaVersion")
    val schemaVersion: Int = CONFIG_SCHEMA_VERSION
) {
    fun toPageContext(): PageContext {
        val trimmed = manualContext.trim()
        if (trimmed.isEmpty()) return PageContext.EMPTY

        val hashtags = HASHTAG_REGEX.findAll(trimmed)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(6)
            .toList()

        val nonEmptyLines = trimmed
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val title = nonEmptyLines.firstOrNull().orEmpty()
        val description = if (nonEmptyLines.size > 1) {
            nonEmptyLines.drop(1).joinToString(" ")
        } else {
            ""
        }

        return PageContext(
            title = title,
            channel = "",
            tags = hashtags,
            description = description
        )
    }

    fun resetOverlayLayout(): AppConfig = copy(
        overlayWidthDp = DEFAULT_OVERLAY_WIDTH_DP,
        overlayHeightDp = DEFAULT_OVERLAY_HEIGHT_DP,
        overlayXFraction = DEFAULT_OVERLAY_X_FRACTION,
        overlayYFraction = DEFAULT_OVERLAY_Y_FRACTION,
        overlayAnchorWidthDp = DEFAULT_OVERLAY_WIDTH_DP,
        overlayAnchorHeightDp = DEFAULT_OVERLAY_HEIGHT_DP,
        overlayAnchorFontSp = fontSizeSp,
        overlayLocked = false
    )

    companion object {
        private val HASHTAG_REGEX = Regex("#([^\\s#]{1,40})")
    }
}

data class TestConnectionResult(
    val success: Boolean,
    val message: String,
    val latencyMs: Long = 0L,
    val details: String = ""
)
