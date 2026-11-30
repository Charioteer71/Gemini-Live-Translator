package com.geminilive.translator.engine

import android.content.Context
import com.geminilive.translator.model.ALLOWED_PRESET_PACK_IDS
import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.DynamicGlossarySelection
import com.geminilive.translator.model.GlossaryDatabase
import com.geminilive.translator.model.GlossaryEntry
import com.geminilive.translator.model.GlossaryEntryType
import com.geminilive.translator.model.ImportedGlossaryResult
import com.geminilive.translator.model.LEGACY_PRESET_PACK_MIGRATION_MAP
import com.geminilive.translator.model.MAX_CUSTOM_GLOSSARY_ENTRIES
import com.geminilive.translator.model.MAX_PRESET_GLOSSARY_INJECT
import com.geminilive.translator.model.MacroCategory
import com.geminilive.translator.model.PageContext
import com.geminilive.translator.model.SubCluster
import com.geminilive.translator.model.SubClusterMatch
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Dynamic terminology database and Top-100 context matcher.
 *
 * Maintains exact algorithmic parity with browser extension `glossary_db.js` v1.3.0:
 * - Unicode NFKC + lowercase normalization
 * - Weighted multi-field scoring (title=3.0, channel=2.8, tags=2.5, description=1.2)
 * - Activation threshold 2.4
 * - Safe 3-char plural acronyms + `-s` / `-ies` plural boundary matching
 * - Dual alphanumeric + hyphen/underscore compound stem extraction (length 4..24)
 * - Longest-first keyword subsumption per field
 * - 4-tier Top-100 dynamic glossary selector with custom-entry override priority
 *   and balanced round-robin fallback for manually checked macros without keyword hits
 */
class GlossaryEngine(
    val database: GlossaryDatabase
) {
    data class MatchSpan(
        val start: Int,
        val end: Int
    ) {
        val len: Int
            get() = end - start
    }

    data class FieldIndex(
        val lower: String,
        val stemPrefixes: Set<String>,
        val stemSpans: Map<String, List<MatchSpan>> = emptyMap()
    )

    data class PageContextMatchResult(
        val matchedSubClusters: List<SubClusterMatch>,
        val autoMatchedMacroIds: List<String>,
        val macroScores: Map<String, Double>
    )

    private data class FieldKeywordHit(
        val kw: String,
        val spans: List<MatchSpan>
    )

    private data class NormalizedSubCluster(
        val raw: SubCluster,
        val normalizedKeywords: List<String>,
        val normalizedStems: List<String>
    )

    private val maxPresetInject: Int =
        if (database.maxPresetGlossaryInject > 0) database.maxPresetGlossaryInject else MAX_PRESET_GLOSSARY_INJECT

    private val macroById: Map<String, MacroCategory>
    private val subClusterById: Map<String, SubCluster>
    private val subClustersByMacro: Map<String, List<SubCluster>>
    private val normalizedSubClusters: List<NormalizedSubCluster>
    private val legacyMigrationMap: Map<String, String>
    private val parsedEntriesCache = ConcurrentHashMap<String, List<GlossaryEntry>>()

    init {
        val mMap = LinkedHashMap<String, MacroCategory>(database.macros.size)
        val scByMacroMutable = LinkedHashMap<String, MutableList<SubCluster>>(database.macros.size)
        for (macro in database.macros) {
            mMap[macro.id] = macro
            scByMacroMutable[macro.id] = ArrayList()
        }
        val scMap = LinkedHashMap<String, SubCluster>(database.subClusters.size)
        val normList = ArrayList<NormalizedSubCluster>(database.subClusters.size)
        for (sc in database.subClusters) {
            scMap[sc.id] = sc
            scByMacroMutable[sc.macroId]?.add(sc)
            val normKws = sc.keywords.mapNotNull { kw ->
                val n = normalizeMatchText(kw).trim()
                n.ifEmpty { null }
            }
            val normStems = sc.stems.mapNotNull { st ->
                val n = normalizeMatchText(st).trim()
                n.ifEmpty { null }
            }
            normList.add(NormalizedSubCluster(sc, normKws, normStems))
        }
        macroById = mMap
        subClusterById = scMap
        subClustersByMacro = scByMacroMutable.mapValues { it.value.toList() }
        normalizedSubClusters = normList
        legacyMigrationMap = if (database.legacyPackMigrationMap.isNotEmpty()) {
            database.legacyPackMigrationMap
        } else {
            LEGACY_PRESET_PACK_MIGRATION_MAP
        }
    }

    val macros: List<MacroCategory>
        get() = database.macros

    val subClusters: List<SubCluster>
        get() = database.subClusters

    fun getMacroById(id: String): MacroCategory? = macroById[id]

    fun getSubClusterById(id: String): SubCluster? = subClusterById[id]

    fun getSubClustersForMacro(macroId: String): List<SubCluster> =
        subClustersByMacro[macroId].orEmpty()

    fun migratePresetPackId(id: String?): String? {
        if (id == null) return null
        val trimmed = id.trim()
        if (trimmed.isEmpty()) return null
        if (macroById.containsKey(trimmed)) return trimmed
        val mapped = legacyMigrationMap[trimmed]
        return if (mapped != null && macroById.containsKey(mapped)) mapped else null
    }

    fun normalizePresetPackIds(ids: Collection<String>?): List<String> {
        if (ids.isNullOrEmpty()) return emptyList()
        if (macroById.isEmpty()) {
            return Companion.normalizePresetPackIdsStatic(ids)
        }
        val seen = LinkedHashSet<String>()
        for (raw in ids) {
            val resolved = migratePresetPackId(raw)
            if (resolved != null) {
                seen.add(resolved)
            }
        }
        return seen.toList()
    }

    private fun getParsedSubClusterEntries(sc: SubCluster): List<GlossaryEntry> {
        return parsedEntriesCache.computeIfAbsent(sc.id) {
            parseGlossaryEntries(sc.entries, maxLimit = 2000)
        }
    }

    /**
     * Scores all sub-clusters against [pageCtx] using weighted field matching,
     * global cross-subcluster longest-span consumption, intra-subcluster subsumption,
     * and morphological stem matching outside globally consumed spans.
     */
    fun matchPageContext(pageCtx: PageContext?): PageContextMatchResult {
        val ctx = pageCtx ?: PageContext.EMPTY
        val titleIndex = buildFieldIndex(ctx.title)
        val channelIndex = buildFieldIndex(ctx.channel)
        val tagsIndex = buildFieldIndex(ctx.tags.joinToString(" "))
        val descIndex = buildFieldIndex(ctx.description)

        if (titleIndex.lower.isEmpty() &&
            channelIndex.lower.isEmpty() &&
            tagsIndex.lower.isEmpty() &&
            descIndex.lower.isEmpty()
        ) {
            return PageContextMatchResult(
                matchedSubClusters = emptyList(),
                autoMatchedMacroIds = emptyList(),
                macroScores = emptyMap()
            )
        }

        val fields = listOf(
            FIELD_WEIGHT_TITLE to titleIndex,
            FIELD_WEIGHT_CHANNEL to channelIndex,
            FIELD_WEIGHT_TAGS to tagsIndex,
            FIELD_WEIGHT_DESCRIPTION to descIndex
        )

        val scCount = normalizedSubClusters.size
        val scTotals = DoubleArray(scCount)
        val scTerms = Array(scCount) { ArrayList<String>(12) }

        for ((weight, fieldIndex) in fields) {
            if (fieldIndex.lower.isEmpty()) continue

            // Pass 1: Collect all exact keyword match spans across all sub-clusters in this field
            val perScKwHits = Array<MutableList<FieldKeywordHit>>(scCount) { ArrayList() }
            val rawGlobalSpans = ArrayList<MatchSpan>()

            for (s in 0 until scCount) {
                val nsc = normalizedSubClusters[s]
                val hits = perScKwHits[s]
                for (kw in nsc.normalizedKeywords) {
                    val spans = findKeywordMatchSpans(kw, fieldIndex.lower)
                    if (spans.isNotEmpty()) {
                        hits.add(FieldKeywordHit(kw, spans))
                        rawGlobalSpans.addAll(spans)
                    }
                }
            }

            // Pass 2: Build maximal global consumed spans sorted by length DESC, start ASC
            rawGlobalSpans.sortWith(compareByDescending<MatchSpan> { it.len }.thenBy { it.start })
            val globalConsumedSpans = ArrayList<MatchSpan>(rawGlobalSpans.size)
            for (sp in rawGlobalSpans) {
                var dominated = false
                for (g in globalConsumedSpans) {
                    if (g.start <= sp.start && sp.end <= g.end && g.len >= sp.len) {
                        dominated = true
                        break
                    }
                }
                if (!dominated) {
                    globalConsumedSpans.add(sp)
                }
            }

            // Pass 3: Score each sub-cluster excluding shorter sub-spans/stems inside globally consumed spans
            for (s in 0 until scCount) {
                val nsc = normalizedSubClusters[s]
                val fieldHits = perScKwHits[s]
                if (fieldHits.size > 1) {
                    fieldHits.sortByDescending { it.kw.length }
                }

                val acceptedKwInField = ArrayList<String>(fieldHits.size)
                for (item in fieldHits) {
                    val kw = item.kw
                    val hasUnconsumedSpan = item.spans.any { sp ->
                        !isSpanStrictlyInsideLonger(sp, globalConsumedSpans)
                    }
                    if (!hasUnconsumedSpan) continue
                    val isSubsumed = acceptedKwInField.any { longer -> longer.contains(kw) }
                    val isMultiWord = kw.indexOf(' ') != -1
                    if (!isSubsumed) {
                        acceptedKwInField.add(kw)
                        scTotals[s] += weight * (if (isMultiWord) 1.75 else 1.15)
                        if (scTerms[s].size < 12) scTerms[s].add(kw)
                    } else {
                        scTotals[s] += weight * 0.2
                    }
                }

                // Stem hits only count when at least one occurrence lies outside every global exact-keyword span
                for (stem in nsc.normalizedStems) {
                    val stSpans = fieldIndex.stemSpans[stem]
                    if (stSpans.isNullOrEmpty()) continue
                    val coveredByOwnKw = acceptedKwInField.any { kw -> kw.contains(stem) }
                    if (coveredByOwnKw) continue
                    val hasUnconsumedStem = stSpans.any { sp ->
                        !isSpanInsideAnyGlobal(sp, globalConsumedSpans)
                    }
                    if (!hasUnconsumedStem) continue
                    scTotals[s] += weight
                    if (scTerms[s].size < 12) scTerms[s].add("$stem*")
                }
            }
        }

        val matchedSubClusters = ArrayList<SubClusterMatch>()
        val macroScores = LinkedHashMap<String, Double>()
        for (s in 0 until scCount) {
            if (scTotals[s] >= SUBCLUSTER_ACTIVATION_THRESHOLD) {
                val sc = normalizedSubClusters[s].raw
                val roundedScore = round(scTotals[s] * 100.0) / 100.0
                matchedSubClusters.add(
                    SubClusterMatch(
                        id = sc.id,
                        macroId = sc.macroId,
                        name = sc.name,
                        registerHint = sc.registerHint,
                        score = roundedScore,
                        matchedTerms = scTerms[s]
                    )
                )
                val prev = macroScores[sc.macroId] ?: 0.0
                if (roundedScore > prev) {
                    macroScores[sc.macroId] = roundedScore
                }
            }
        }

        matchedSubClusters.sortByDescending { it.score }

        val autoMatchedMacroIds = ArrayList<String>()
        val seenMacro = HashSet<String>()
        for (match in matchedSubClusters) {
            if (seenMacro.add(match.macroId)) {
                autoMatchedMacroIds.add(match.macroId)
            }
        }

        return PageContextMatchResult(
            matchedSubClusters = matchedSubClusters,
            autoMatchedMacroIds = autoMatchedMacroIds,
            macroScores = macroScores
        )
    }

    /**
     * Convenience overload selecting dynamic glossary entries directly from [AppConfig].
     */
    fun selectDynamicGlossary(
        cfg: AppConfig,
        pageCtx: PageContext = cfg.toPageContext()
    ): DynamicGlossarySelection {
        val customEntries = parseGlossaryEntries(cfg.customGlossary)
        return selectDynamicGlossary(
            pageCtx = pageCtx,
            manualPackIds = cfg.enabledPresetPacks,
            autoPresetGlossary = false,
            customEntries = customEntries,
            maxPresetEntries = maxPresetInject
        )
    }

    /**
     * 4-tier Top-100 dynamic terminology selector with Route 2 manual-only macro activation
     * (1:1 parity with `glossary_db.js`):
     *
     * Domain macro-categories are strictly manual selection ONLY (`autoPackIds` is always empty and
     * `activeMacroIds` is strictly `manualPackIds` ONLY — unselected macros are never auto-activated).
     * Inside manually selected macros, preserves Tier 1-4 Top-100 ranking and balanced round-robin sampling.
     */
    fun selectDynamicGlossary(
        pageCtx: PageContext = PageContext.EMPTY,
        manualPackIds: List<String> = emptyList(),
        @Suppress("UNUSED_PARAMETER") autoPresetGlossary: Boolean = false,
        customEntries: List<GlossaryEntry> = emptyList(),
        maxPresetEntries: Int = maxPresetInject,
        precomputedMatch: PageContextMatchResult? = null
    ): DynamicGlossarySelection {
        val normalizedManual = normalizePresetPackIds(manualPackIds)
        val budget = if (maxPresetEntries > 0) {
            min(maxPresetInject, maxPresetEntries)
        } else {
            maxPresetInject
        }

        val matchResult = precomputedMatch ?: matchPageContext(pageCtx)
        val autoPackIds = emptyList<String>()
        val activeMacroIdSet = LinkedHashSet<String>(normalizedManual.size).apply {
            addAll(normalizedManual)
        }
        val activeMacroIds = database.macros
            .map { it.id }
            .filter { it in activeMacroIdSet }

        val activeMatchedSubClusters = matchResult.matchedSubClusters.filter { it.macroId in activeMacroIdSet }

        if (activeMacroIds.isEmpty()) {
            return DynamicGlossarySelection(
                matchedSubClusters = matchResult.matchedSubClusters,
                autoMatchedMacroIds = emptyList(),
                autoPackIds = autoPackIds,
                manualPackIds = normalizedManual,
                activeMacroIds = emptyList(),
                activeMatchedSubClusters = emptyList(),
                selectedPresetEntries = emptyList(),
                registerHints = emptyList(),
                injectedPresetCount = 0
            )
        }

        val customKeySet = customEntries
            .map { normalizeMatchText(it.source).trim() }
            .toHashSet()
        val selectedPresetEntries = ArrayList<GlossaryEntry>(budget)
        val selectedKeys = HashSet<String>(budget * 2)

        fun tryAddEntry(entry: GlossaryEntry): Boolean {
            if (selectedPresetEntries.size >= budget) return false
            if (entry.source.isEmpty()) return false
            val key = normalizeMatchText(entry.source).trim()
            if (key.isEmpty() || key in customKeySet || key in selectedKeys) return false
            selectedKeys.add(key)
            selectedPresetEntries.add(entry)
            return true
        }

        val fullContextLower = normalizeMatchText(
            listOf(
                pageCtx.title,
                pageCtx.channel,
                pageCtx.tags.joinToString(" "),
                pageCtx.description
            ).filter { it.isNotEmpty() }.joinToString(" ")
        )

        val matchedMacroSet = activeMatchedSubClusters.map { it.macroId }.toHashSet()
        val unmatchedManualMacros = activeMacroIds.filter { it !in matchedMacroSet }

        // Tier 1: Entries whose source term directly matches the page context (highest priority)
        if (fullContextLower.isNotEmpty()) {
            val tier1SubClusters = ArrayList<SubCluster>()
            for (m in activeMatchedSubClusters) {
                subClusterById[m.id]?.let { tier1SubClusters.add(it) }
            }
            for (macroId in unmatchedManualMacros) {
                subClustersByMacro[macroId]?.let { tier1SubClusters.addAll(it) }
            }
            for (sc in tier1SubClusters) {
                if (selectedPresetEntries.size >= budget) break
                val entries = getParsedSubClusterEntries(sc)
                for (entry in entries) {
                    if (selectedPresetEntries.size >= budget) break
                    val srcLower = normalizeMatchText(entry.source).trim()
                    if (srcLower.length >= 2 && doesKeywordMatchLowerText(srcLower, fullContextLower)) {
                        tryAddEntry(entry)
                    }
                }
            }
        }

        // Budget split between matched subClusters and manually-checked macros with zero keyword hits
        val remainingAfterTier1 = budget - selectedPresetEntries.size
        var unmatchedBudgetTotal = 0
        if (remainingAfterTier1 > 0 && unmatchedManualMacros.isNotEmpty()) {
            if (activeMatchedSubClusters.isEmpty()) {
                unmatchedBudgetTotal = remainingAfterTier1
            } else {
                val share = round(
                    remainingAfterTier1.toDouble() *
                        (unmatchedManualMacros.size.toDouble() / activeMacroIds.size.toDouble())
                ).toInt()
                val fortyPct = floor(remainingAfterTier1.toDouble() * 0.4).toInt()
                unmatchedBudgetTotal = max(
                    min(unmatchedManualMacros.size * 8, fortyPct),
                    min(share, fortyPct)
                )
            }
        }
        val matchedBudgetTotal = max(0, remainingAfterTier1 - unmatchedBudgetTotal)

        // Tier 2: Proportional allocation from matched subClusters (ordered by score descending)
        if (matchedBudgetTotal > 0 && activeMatchedSubClusters.isNotEmpty()) {
            val weights = DoubleArray(activeMatchedSubClusters.size) { i ->
                max(0.1, activeMatchedSubClusters[i].score)
            }
            var weightSum = 0.0
            for (w in weights) weightSum += w
            val quotas = IntArray(weights.size) { i ->
                max(4, floor((weights[i] / weightSum) * matchedBudgetTotal.toDouble()).toInt())
            }

            // Normalize quotas so sum <= matchedBudgetTotal
            var quotaSum = quotas.sum()
            while (quotaSum > matchedBudgetTotal) {
                var reduced = false
                for (i in quotas.lastIndex downTo 0) {
                    if (quotaSum <= matchedBudgetTotal) break
                    if (quotas[i] > 1) {
                        quotas[i]--
                        quotaSum--
                        reduced = true
                    }
                }
                if (!reduced) break
            }

            val targetCountAfterTier2 = min(budget, selectedPresetEntries.size + matchedBudgetTotal)
            for (i in activeMatchedSubClusters.indices) {
                if (selectedPresetEntries.size >= targetCountAfterTier2) break
                val sc = subClusterById[activeMatchedSubClusters[i].id] ?: continue
                val entries = getParsedSubClusterEntries(sc)
                var added = 0
                val quota = quotas[i]
                for (entry in entries) {
                    if (added >= quota || selectedPresetEntries.size >= targetCountAfterTier2) break
                    if (tryAddEntry(entry)) added++
                }
            }
        }

        // Tier 3: Balanced round-robin sampling for manually checked macros without keyword hits
        if (unmatchedBudgetTotal > 0 && unmatchedManualMacros.isNotEmpty() && selectedPresetEntries.size < budget) {
            val perMacroBudget = max(1, floor(unmatchedBudgetTotal.toDouble() / unmatchedManualMacros.size.toDouble()).toInt())
            for (mIdx in unmatchedManualMacros.indices) {
                if (selectedPresetEntries.size >= budget) break
                val macroSubs = subClustersByMacro[unmatchedManualMacros[mIdx]].orEmpty()
                if (macroSubs.isEmpty()) continue
                val parsedLists = macroSubs.map { getParsedSubClusterEntries(it) }
                val cursors = IntArray(parsedLists.size)
                val macroTarget = min(
                    budget,
                    selectedPresetEntries.size + if (mIdx == unmatchedManualMacros.lastIndex) {
                        budget - selectedPresetEntries.size
                    } else {
                        perMacroBudget
                    }
                )
                var progressed = true
                while (selectedPresetEntries.size < macroTarget && progressed) {
                    progressed = false
                    for (sIdx in parsedLists.indices) {
                        if (selectedPresetEntries.size >= macroTarget) break
                        val list = parsedLists[sIdx]
                        while (cursors[sIdx] < list.size) {
                            val candidate = list[cursors[sIdx]++]
                            if (tryAddEntry(candidate)) {
                                progressed = true
                                break
                            }
                        }
                    }
                }
            }
        }

        // Tier 4: Top-up pass from matched subClusters in descending score order if under budget
        if (selectedPresetEntries.size < budget && activeMatchedSubClusters.isNotEmpty()) {
            for (m in activeMatchedSubClusters) {
                if (selectedPresetEntries.size >= budget) break
                val sc = subClusterById[m.id] ?: continue
                val entries = getParsedSubClusterEntries(sc)
                for (entry in entries) {
                    if (selectedPresetEntries.size >= budget) break
                    tryAddEntry(entry)
                }
            }
        }

        // Select concise registerHint from top matched subCluster (or top active macro)
        val registerHints = ArrayList<String>(2)
        val seenHints = HashSet<String>(4)
        fun pushHint(hint: String?) {
            if (hint.isNullOrEmpty() || hint in seenHints || registerHints.size >= 2) return
            seenHints.add(hint)
            registerHints.add(hint)
        }
        if (activeMatchedSubClusters.isNotEmpty()) {
            pushHint(activeMatchedSubClusters[0].registerHint)
            if (activeMatchedSubClusters.size > 1 &&
                activeMatchedSubClusters[1].macroId != activeMatchedSubClusters[0].macroId
            ) {
                pushHint(activeMatchedSubClusters[1].registerHint)
            }
        } else {
            for (macroId in activeMacroIds) {
                if (registerHints.size >= 2) break
                pushHint(macroById[macroId]?.registerHint)
            }
        }

        return DynamicGlossarySelection(
            matchedSubClusters = matchResult.matchedSubClusters,
            autoMatchedMacroIds = emptyList(),
            autoPackIds = autoPackIds,
            manualPackIds = normalizedManual,
            activeMacroIds = activeMacroIds,
            activeMatchedSubClusters = activeMatchedSubClusters,
            selectedPresetEntries = selectedPresetEntries,
            registerHints = registerHints,
            injectedPresetCount = selectedPresetEntries.size
        )
    }

    companion object {
        const val DEFAULT_ASSET_NAME: String = "glossary_db.json"
        const val EXPORT_JSON_SCHEMA: String = "gemini-live-translator-glossary-v1"

        const val FIELD_WEIGHT_TITLE: Double = 3.0
        const val FIELD_WEIGHT_CHANNEL: Double = 2.8
        const val FIELD_WEIGHT_TAGS: Double = 2.5
        const val FIELD_WEIGHT_DESCRIPTION: Double = 1.2

        val FIELD_WEIGHTS: Map<String, Double> = mapOf(
            "title" to FIELD_WEIGHT_TITLE,
            "channel" to FIELD_WEIGHT_CHANNEL,
            "tags" to FIELD_WEIGHT_TAGS,
            "description" to FIELD_WEIGHT_DESCRIPTION
        )

        const val SUBCLUSTER_ACTIVATION_THRESHOLD: Double = 2.4

        val SAFE_3CHAR_PLURAL_ACRONYMS: Set<String> = setOf(
            "llm", "slm", "gpu", "cpu", "npu", "tpu", "lpu", "vlm", "mcp", "api", "sdk",
            "cve", "vpn", "fps", "rpg", "mmo", "rts", "dlc", "npc", "mbt", "ifv", "apc",
            "uav", "ugv", "usv", "etf", "ipo", "lbo", "cdo", "clo", "gdp", "rct", "dna",
            "rna", "aav", "lnp", "eeg", "bci", "ode", "pde"
        )

        private val gson: Gson = Gson()
        private val prettyGson: Gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
        private val ALLOWED_PACK_SET: Set<String> = ALLOWED_PRESET_PACK_IDS.toSet()

        private val CONTROL_CLEAN_REGEX = Regex("[\\u200B-\\u200D\\uFEFF\\x00-\\x1F\\x7F]")
        private val ALNUM_TOKEN_REGEX = Regex("[a-z0-9]+")
        private val COMPOUND_TOKEN_REGEX = Regex("[a-z0-9]+(?:[-_][a-z0-9]+)+")
        private val WHITESPACE_COLLAPSE_REGEX = Regex("\\s+")

        fun fromAssets(
            context: Context,
            assetName: String = DEFAULT_ASSET_NAME
        ): GlossaryEngine {
            return context.assets.open(assetName).use { stream ->
                fromInputStream(stream)
            }
        }

        fun fromInputStream(input: InputStream): GlossaryEngine {
            val db = InputStreamReader(input, StandardCharsets.UTF_8).use { reader ->
                gson.fromJson(reader, GlossaryDatabase::class.java)
            } ?: GlossaryDatabase.EMPTY
            return GlossaryEngine(db)
        }

        fun fromJsonString(json: String): GlossaryEngine {
            val db = gson.fromJson(json, GlossaryDatabase::class.java) ?: GlossaryDatabase.EMPTY
            return GlossaryEngine(db)
        }

        fun normalizeMatchText(s: String?): String {
            if (s.isNullOrEmpty()) return ""
            return Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        }

        fun isAsciiAlnumChar(ch: Char): Boolean {
            val code = ch.code
            return (code in 48..57) || (code in 65..90) || (code in 97..122)
        }

        fun findTokenMatchSpans(
            needle: String,
            textLower: String,
            allowPluralS: Boolean
        ): List<MatchSpan> {
            val spans = ArrayList<MatchSpan>()
            if (needle.isEmpty() || textLower.isEmpty()) return spans
            var pos = textLower.indexOf(needle)
            if (pos == -1) return spans
            val startsAscii = isAsciiAlnumChar(needle[0])
            val endsAscii = isAsciiAlnumChar(needle[needle.length - 1])
            if (!startsAscii && !endsAscii) {
                while (pos != -1) {
                    spans.add(MatchSpan(pos, pos + needle.length))
                    pos = textLower.indexOf(needle, pos + 1)
                }
                return spans
            }
            while (pos != -1) {
                val leftOk = !startsAscii || pos == 0 || !isAsciiAlnumChar(textLower[pos - 1])
                if (leftOk) {
                    val rightIdx = pos + needle.length
                    val exactRightOk = !endsAscii || rightIdx == textLower.length || !isAsciiAlnumChar(textLower[rightIdx])
                    if (exactRightOk) {
                        spans.add(MatchSpan(pos, rightIdx))
                    } else if (allowPluralS &&
                        endsAscii &&
                        (needle.length >= 4 || needle in SAFE_3CHAR_PLURAL_ACRONYMS) &&
                        rightIdx < textLower.length &&
                        textLower[rightIdx] == 's' &&
                        (rightIdx + 1 == textLower.length || !isAsciiAlnumChar(textLower[rightIdx + 1]))
                    ) {
                        spans.add(MatchSpan(pos, rightIdx + 1))
                    }
                }
                pos = textLower.indexOf(needle, pos + 1)
            }
            return spans
        }

        fun findKeywordMatchSpans(kwLower: String, textLower: String): List<MatchSpan> {
            if (kwLower.isEmpty() || textLower.isEmpty()) return emptyList()
            val spans = findTokenMatchSpans(kwLower, textLower, allowPluralS = true)
            if (kwLower.length >= 5 &&
                isAsciiAlnumChar(kwLower[0]) &&
                kwLower[kwLower.length - 1] == 'y'
            ) {
                val iesForm = kwLower.substring(0, kwLower.length - 1) + "ies"
                val iesSpans = findTokenMatchSpans(iesForm, textLower, allowPluralS = false)
                if (iesSpans.isNotEmpty()) {
                    val combined = ArrayList<MatchSpan>(spans.size + iesSpans.size)
                    combined.addAll(spans)
                    combined.addAll(iesSpans)
                    return combined
                }
            }
            return spans
        }

        fun matchTokenWithBoundaries(
            needle: String,
            textLower: String,
            allowPluralS: Boolean
        ): Boolean = findTokenMatchSpans(needle, textLower, allowPluralS).isNotEmpty()

        fun doesKeywordMatchLowerText(kwLower: String, textLower: String): Boolean =
            findKeywordMatchSpans(kwLower, textLower).isNotEmpty()

        fun doesKeywordMatchContext(keyword: String?, haystack: String?): Boolean {
            val kw = normalizeMatchText(keyword).trim()
            val text = normalizeMatchText(haystack)
            return doesKeywordMatchLowerText(kw, text)
        }

        fun buildFieldIndex(rawText: String?): FieldIndex {
            val lower = normalizeMatchText(rawText).trim()
            if (lower.isEmpty()) {
                return FieldIndex(lower = "", stemPrefixes = emptySet(), stemSpans = emptyMap())
            }
            val stemPrefixes = HashSet<String>()
            val stemSpans = HashMap<String, MutableList<MatchSpan>>()
            fun addTokenPrefixes(tok: String, tokStart: Int) {
                if (tok.length < 4) return
                val maxP = min(tok.length, 24)
                for (len in 4..maxP) {
                    val prefix = tok.substring(0, len)
                    stemPrefixes.add(prefix)
                    stemSpans.getOrPut(prefix) { ArrayList() }
                        .add(MatchSpan(tokStart, tokStart + len))
                }
            }
            for (m in ALNUM_TOKEN_REGEX.findAll(lower)) {
                addTokenPrefixes(m.value, m.range.first)
            }
            for (m in COMPOUND_TOKEN_REGEX.findAll(lower)) {
                addTokenPrefixes(m.value, m.range.first)
            }
            return FieldIndex(lower = lower, stemPrefixes = stemPrefixes, stemSpans = stemSpans)
        }

        private fun isSpanStrictlyInsideLonger(span: MatchSpan, globalSpans: List<MatchSpan>): Boolean {
            val len = span.len
            for (g in globalSpans) {
                if (g.len <= len) break
                if (g.start <= span.start && span.end <= g.end) return true
            }
            return false
        }

        private fun isSpanInsideAnyGlobal(span: MatchSpan, globalSpans: List<MatchSpan>): Boolean {
            for (g in globalSpans) {
                if (g.start <= span.start && span.end <= g.end) return true
            }
            return false
        }

        fun parseGlossaryEntries(
            raw: String?,
            maxLimit: Int = MAX_CUSTOM_GLOSSARY_ENTRIES
        ): List<GlossaryEntry> {
            if (raw.isNullOrEmpty()) return emptyList()
            val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            return parseGlossaryEntries(lines, maxLimit)
        }

        fun parseGlossaryEntries(
            lines: List<String>,
            maxLimit: Int = MAX_CUSTOM_GLOSSARY_ENTRIES
        ): List<GlossaryEntry> {
            val limit = if (maxLimit > 0) maxLimit else MAX_CUSTOM_GLOSSARY_ENTRIES
            val entries = ArrayList<GlossaryEntry>(min(lines.size, limit))
            val seenKeys = HashSet<String>()

            for (rawLine in lines) {
                if (entries.size >= limit) break
                val cleaned = CONTROL_CLEAN_REGEX.replace(rawLine, "").trim()
                if (cleaned.isEmpty() || cleaned.startsWith("#") || cleaned.startsWith("//")) continue

                val eqIndex = findEqualsIndex(cleaned)
                if (eqIndex >= 0) {
                    val src = cleaned.substring(0, eqIndex).trim().take(120)
                    val tgt = cleaned.substring(eqIndex + 1).trim().take(120)
                    if (src.isEmpty()) continue
                    val normKey = src.lowercase(Locale.ROOT)
                    if (!seenKeys.add(normKey)) continue
                    if (tgt.isNotEmpty()) {
                        entries.add(
                            GlossaryEntry(
                                type = GlossaryEntryType.PAIR,
                                source = src,
                                target = tgt,
                                raw = "$src = $tgt"
                            )
                        )
                    } else {
                        entries.add(
                            GlossaryEntry(
                                type = GlossaryEntryType.NOUN,
                                source = src,
                                target = "",
                                raw = src
                            )
                        )
                    }
                } else {
                    val noun = cleaned.take(120)
                    val normKey = noun.lowercase(Locale.ROOT)
                    if (!seenKeys.add(normKey)) continue
                    entries.add(
                        GlossaryEntry(
                            type = GlossaryEntryType.NOUN,
                            source = noun,
                            target = "",
                            raw = noun
                        )
                    )
                }
            }
            return entries
        }

        /**
         * Parses imported TXT (`source = target` or proper noun per line) or JSON glossary files.
         *
         * Throws [IllegalArgumentException] on invalid JSON syntax or unrecognized JSON structure.
         */
        fun parseImportedGlossaryText(
            rawContent: String?,
            fileName: String? = null
        ): ImportedGlossaryResult {
            val text = (rawContent ?: "").removePrefix("\uFEFF").trim()
            val isJsonName = fileName != null && fileName.trim().endsWith(".json", ignoreCase = true)
            if (text.isEmpty()) {
                return ImportedGlossaryResult(entries = emptyList(), normalizedText = "", enabledPresetPacks = null)
            }

            if (isJsonName || text.startsWith("{") || text.startsWith("[")) {
                val parsed: JsonElement = try {
                    JsonParser.parseString(text)
                } catch (_: Throwable) {
                    throw IllegalArgumentException("JSON 词库文件格式无效，请检查语法")
                }

                val rawLines = ArrayList<String>()
                var importedPacks: List<String>? = null

                fun collectFromArray(arr: JsonArray) {
                    for (item in arr) {
                        if (item == null || item.isJsonNull) continue
                        if (item.isJsonPrimitive && item.asJsonPrimitive.isString) {
                            rawLines.add(item.asString)
                        } else if (item.isJsonObject) {
                            val obj = item.asJsonObject
                            val s = cleanSingleLineField(
                                firstStringField(obj, "source", "term", "orig"),
                                maxLen = 120
                            )
                            val t = cleanSingleLineField(
                                firstStringField(obj, "target", "translation", "trans"),
                                maxLen = 120
                            )
                            if (s.isNotEmpty() && t.isNotEmpty()) {
                                rawLines.add("$s = $t")
                            } else if (s.isNotEmpty()) {
                                rawLines.add(s)
                            }
                        }
                    }
                }

                when {
                    parsed.isJsonArray -> collectFromArray(parsed.asJsonArray)
                    parsed.isJsonObject -> {
                        val obj = parsed.asJsonObject
                        val packsEl = obj.get("enabledPresetPacks")
                        if (packsEl != null && packsEl.isJsonArray) {
                            val rawPackIds = ArrayList<String>()
                            for (p in packsEl.asJsonArray) {
                                if (p != null && p.isJsonPrimitive && p.asJsonPrimitive.isString) {
                                    rawPackIds.add(p.asString)
                                }
                            }
                            importedPacks = normalizePresetPackIdsStatic(rawPackIds)
                        }

                        val customEntriesEl = obj.get("customEntries")
                        val customGlossaryEl = obj.get("customGlossary")
                        val entriesEl = obj.get("entries")
                        val packsListEl = obj.get("packs")

                        when {
                            customEntriesEl != null && customEntriesEl.isJsonArray -> {
                                collectFromArray(customEntriesEl.asJsonArray)
                            }
                            customGlossaryEl != null && customGlossaryEl.isJsonPrimitive && customGlossaryEl.asJsonPrimitive.isString -> {
                                rawLines.addAll(
                                    customGlossaryEl.asString
                                        .replace("\r\n", "\n")
                                        .replace('\r', '\n')
                                        .split('\n')
                                )
                            }
                            customGlossaryEl != null && customGlossaryEl.isJsonArray -> {
                                collectFromArray(customGlossaryEl.asJsonArray)
                            }
                            entriesEl != null && entriesEl.isJsonArray -> {
                                collectFromArray(entriesEl.asJsonArray)
                            }
                            packsListEl != null && packsListEl.isJsonArray -> {
                                for (packEl in packsListEl.asJsonArray) {
                                    if (packEl != null && packEl.isJsonObject) {
                                        val packEntries = packEl.asJsonObject.get("entries")
                                        if (packEntries != null && packEntries.isJsonArray) {
                                            collectFromArray(packEntries.asJsonArray)
                                        }
                                    }
                                }
                            }
                            else -> throw IllegalArgumentException("未识别的 JSON 词库结构")
                        }
                    }
                    else -> throw IllegalArgumentException("JSON 词库根节点须为对象或数组")
                }

                val entries = parseGlossaryEntries(rawLines)
                return ImportedGlossaryResult(
                    entries = entries,
                    normalizedText = entries.joinToString("\n") { it.raw },
                    enabledPresetPacks = importedPacks
                )
            }

            val entries = parseGlossaryEntries(text)
            return ImportedGlossaryResult(
                entries = entries,
                normalizedText = entries.joinToString("\n") { it.raw },
                enabledPresetPacks = null
            )
        }

        fun exportGlossaryTxt(entries: List<GlossaryEntry>): String {
            if (entries.isEmpty()) return ""
            return entries.joinToString("\n") { it.raw } + "\n"
        }

        fun exportGlossaryTxt(rawGlossary: String): String {
            return exportGlossaryTxt(parseGlossaryEntries(rawGlossary))
        }

        fun exportGlossaryJson(
            entries: List<GlossaryEntry>,
            enabledPresetPacks: List<String> = emptyList(),
            exportedAtIso: String = Instant.now().toString()
        ): String {
            val root = JsonObject()
            root.addProperty("schema", EXPORT_JSON_SCHEMA)
            root.addProperty("exportedAt", exportedAtIso)
            val packsArr = JsonArray()
            for (packId in normalizePresetPackIdsStatic(enabledPresetPacks)) {
                packsArr.add(packId)
            }
            root.add("enabledPresetPacks", packsArr)
            val customArr = JsonArray()
            for (entry in entries) {
                customArr.add(entry.raw)
            }
            root.add("customEntries", customArr)
            return prettyGson.toJson(root)
        }

        fun exportGlossaryJson(
            rawGlossary: String,
            enabledPresetPacks: List<String> = emptyList(),
            exportedAtIso: String = Instant.now().toString()
        ): String {
            return exportGlossaryJson(
                entries = parseGlossaryEntries(rawGlossary),
                enabledPresetPacks = enabledPresetPacks,
                exportedAtIso = exportedAtIso
            )
        }

        private fun normalizePresetPackIdsStatic(ids: Collection<String>): List<String> {
            val seen = LinkedHashSet<String>()
            for (raw in ids) {
                val trimmed = raw.trim()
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

        private fun findEqualsIndex(s: String): Int {
            for (i in s.indices) {
                val ch = s[i]
                if (ch == '=' || ch == '\uFF1D') return i
            }
            return -1
        }

        private fun firstStringField(obj: JsonObject, vararg keys: String): String {
            for (k in keys) {
                val el = obj.get(k)
                if (el != null && el.isJsonPrimitive && el.asJsonPrimitive.isString) {
                    val v = el.asString
                    if (v.isNotBlank()) return v
                }
            }
            return ""
        }

        private fun cleanSingleLineField(raw: String, maxLen: Int): String {
            if (raw.isEmpty()) return ""
            val collapsed = WHITESPACE_COLLAPSE_REGEX.replace(
                CONTROL_CLEAN_REGEX.replace(raw, " "),
                " "
            ).trim()
            return if (maxLen > 0) collapsed.take(maxLen) else collapsed
        }
    }
}
