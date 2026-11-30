package com.geminilive.translator.model

data class SubtitleEntry(
    val id: Long,
    val timestampMs: Long,
    val original: String,
    val translation: String,
    val isFinal: Boolean = true,
    val detectedSourceLang: String = "auto"
)

data class TranslatorUiState(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val statusKind: SessionStatusKind = SessionStatusKind.IDLE,
    val statusMessage: String = "就绪",
    val errorMessage: String? = null,
    val audioSourceMode: AudioSourceMode = AudioSourceMode.SCREEN_AUDIO,
    val audioLevel: Float = 0f,
    val zeroAudioWarning: Boolean = false,
    val overlayVisible: Boolean = false,
    val overlayLocked: Boolean = false,
    val entries: List<SubtitleEntry> = emptyList(),
    val streamingEntry: SubtitleEntry? = null,
    val activeSessionNumber: Int = 0,
    val reconnectAttempt: Int = 0,
    val detectedSourceLang: String = "auto",
    val activeSelection: DynamicGlossarySelection = DynamicGlossarySelection.EMPTY,
    val detectedContext: PageContext = PageContext(),
    val contextSource: ContextSourceKind = ContextSourceKind.NONE,
    val contextSourceLabel: String = "",
    val detectedAppLabel: String = "",
    val activeMediaApps: List<TargetAppInfo> = emptyList()
)
