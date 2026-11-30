package com.geminilive.translator.model

import com.google.gson.annotations.SerializedName

enum class GlossaryEntryType(val wireValue: String) {
    PAIR("pair"),
    NOUN("noun");

    companion object {
        fun fromWire(value: String?): GlossaryEntryType {
            return if (value.equals("pair", ignoreCase = true)) PAIR else NOUN
        }
    }
}

data class GlossaryEntry(
    val type: GlossaryEntryType,
    val source: String,
    val target: String = "",
    val raw: String = if (type == GlossaryEntryType.PAIR && target.isNotEmpty()) {
        "$source = $target"
    } else {
        source
    }
)

data class MacroCategory(
    @SerializedName("id")
    val id: String = "",
    @SerializedName("shortName")
    val shortName: String = "",
    @SerializedName("name")
    val name: String = "",
    @SerializedName("description")
    val description: String = "",
    @SerializedName("registerHint")
    val registerHint: String = "",
    @SerializedName("subClusterIds")
    val subClusterIds: List<String> = emptyList(),
    @SerializedName("subClusterCount")
    val subClusterCount: Int = 0,
    @SerializedName("entryCount")
    val entryCount: Int = 0
)

data class SubCluster(
    @SerializedName("id")
    val id: String = "",
    @SerializedName("macroId")
    val macroId: String = "",
    @SerializedName("name")
    val name: String = "",
    @SerializedName("registerHint")
    val registerHint: String = "",
    @SerializedName("keywords")
    val keywords: List<String> = emptyList(),
    @SerializedName("stems")
    val stems: List<String> = emptyList(),
    @SerializedName("entries")
    val entries: List<String> = emptyList()
)

data class GlossaryDatabase(
    @SerializedName("version")
    val version: String = "1.4.1",
    @SerializedName("schemaVersion")
    val schemaVersion: Int = 3,
    @SerializedName("maxPresetGlossaryInject")
    val maxPresetGlossaryInject: Int = 100,
    @SerializedName("legacyPackMigrationMap")
    val legacyPackMigrationMap: Map<String, String> = emptyMap(),
    @SerializedName("macros")
    val macros: List<MacroCategory> = emptyList(),
    @SerializedName("subClusters")
    val subClusters: List<SubCluster> = emptyList()
) {
    companion object {
        val EMPTY = GlossaryDatabase()
    }
}

data class PageContext(
    val title: String = "",
    val channel: String = "",
    val tags: List<String> = emptyList(),
    val description: String = ""
) {
    fun isEmpty(): Boolean =
        title.isBlank() &&
            channel.isBlank() &&
            tags.none { it.isNotBlank() } &&
            description.isBlank()

    companion object {
        val EMPTY = PageContext()
    }
}

data class SubClusterMatch(
    val id: String,
    val macroId: String,
    val name: String,
    val registerHint: String,
    val score: Double,
    val matchedTerms: List<String> = emptyList()
)

data class DynamicGlossarySelection(
    val matchedSubClusters: List<SubClusterMatch> = emptyList(),
    val autoMatchedMacroIds: List<String> = emptyList(),
    val autoPackIds: List<String> = emptyList(),
    val manualPackIds: List<String> = emptyList(),
    val activeMacroIds: List<String> = emptyList(),
    val activeMatchedSubClusters: List<SubClusterMatch> = emptyList(),
    val selectedPresetEntries: List<GlossaryEntry> = emptyList(),
    val registerHints: List<String> = emptyList(),
    val injectedPresetCount: Int = selectedPresetEntries.size
) {
    companion object {
        val EMPTY = DynamicGlossarySelection()
    }
}

data class ImportedGlossaryResult(
    val entries: List<GlossaryEntry> = emptyList(),
    val normalizedText: String = "",
    val enabledPresetPacks: List<String>? = null
)
