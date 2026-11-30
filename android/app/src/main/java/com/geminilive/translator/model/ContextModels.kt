package com.geminilive.translator.model

enum class ContextSourceKind(val defaultLabel: String) {
    NONE(""),
    MANUAL("手动输入"),
    SHARE_INTENT("分享导入"),
    MEDIA_SESSION("媒体会话"),
    NOTIFICATION("通话/通知"),
    TRANSCRIPT_ADAPTIVE("语音自适应")
}

data class TargetAppInfo(
    val packageName: String,
    val appLabel: String,
    val uid: Int,
    val isPlayingNow: Boolean = false,
    val mediaTitle: String = ""
)

data class CapturedContextSnapshot(
    val source: ContextSourceKind = ContextSourceKind.NONE,
    val packageName: String = "",
    val appLabel: String = "",
    val title: String = "",
    val channel: String = "",
    val tags: List<String> = emptyList(),
    val description: String = "",
    val isMediaPlaying: Boolean = false,
    val updatedAtMs: Long = 0L
) {
    fun isEmpty(): Boolean =
        title.isBlank() &&
            channel.isBlank() &&
            tags.none { it.isNotBlank() } &&
            description.isBlank()

    fun toPageContext(): PageContext = PageContext(
        title = title.trim(),
        channel = channel.trim(),
        tags = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        description = description.trim()
    )

    companion object {
        val EMPTY = CapturedContextSnapshot()
    }
}

data class ContextFusionState(
    val effectivePageContext: PageContext = PageContext(),
    val primarySource: ContextSourceKind = ContextSourceKind.NONE,
    val sourceLabel: String = "",
    val activeAppLabel: String = "",
    val hasAutoDetectedContext: Boolean = false
) {
    companion object {
        val EMPTY = ContextFusionState()
    }
}
