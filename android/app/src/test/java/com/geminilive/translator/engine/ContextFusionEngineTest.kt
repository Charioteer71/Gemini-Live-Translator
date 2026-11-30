package com.geminilive.translator.engine

import com.geminilive.translator.model.AppConfig
import com.geminilive.translator.model.CapturedContextSnapshot
import com.geminilive.translator.model.ContextSourceKind
import com.geminilive.translator.model.TranslationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class ContextFusionEngineTest {

    companion object {
        private lateinit var glossaryEngine: GlossaryEngine

        @BeforeClass
        @JvmStatic
        fun loadGlossary() {
            val candidates = listOf(
                File("src/main/assets/glossary_db.json"),
                File("app/src/main/assets/glossary_db.json")
            )
            val assetFile = candidates.firstOrNull { it.isFile }
                ?: error("Could not locate glossary_db.json")
            glossaryEngine = assetFile.inputStream().use { GlossaryEngine.fromInputStream(it) }
        }
    }

    private fun singleAppConfig(
        pkg: String = "",
        label: String = "",
        manualPacks: List<String> = emptyList(),
        enableTranscriptAuto: Boolean = false
    ): AppConfig = AppConfig(
        translationMode = TranslationMode.ENHANCED,
        autoPageContext = true,
        autoPresetGlossary = false,
        enableMediaSessionContext = true,
        enableTranscriptAutoMatch = enableTranscriptAuto,
        enabledPresetPacks = manualPacks,
        targetAppPackage = pkg,
        targetAppLabel = label
    )

    @Test
    fun `concurrent NetEase Bilibili and YouTube strictly isolates to locked YouTube targetAppPackage`() {
        val fusion = ContextFusionEngine(glossaryEngine) { 10_000L }

        fusion.updateMediaSnapshots(
            listOf(
                CapturedContextSnapshot(
                    source = ContextSourceKind.MEDIA_SESSION,
                    packageName = "com.netease.cloudmusic",
                    appLabel = "网易云音乐",
                    title = "【歌枠】花譜 神椿スタジオ 弾き語り",
                    channel = "花譜 -KAF-",
                    isMediaPlaying = true,
                    updatedAtMs = 10_200L
                ),
                CapturedContextSnapshot(
                    source = ContextSourceKind.MEDIA_SESSION,
                    packageName = "tv.danmaku.bili",
                    appLabel = "哔哩哔哩",
                    title = "War Thunder Top Tier MBTs & APFSDS",
                    channel = "Spookston",
                    isMediaPlaying = true,
                    updatedAtMs = 10_300L
                ),
                CapturedContextSnapshot(
                    source = ContextSourceKind.MEDIA_SESSION,
                    packageName = "com.google.android.youtube",
                    appLabel = "YouTube",
                    title = "Building Autonomous Coding Agents with Claude Code & MCP",
                    channel = "Anthropic",
                    isMediaPlaying = true,
                    updatedAtMs = 10_100L
                )
            )
        )

        // When targetAppPackage is blank, produce ZERO L1 context (never guess random background apps)
        val blankTargetState = fusion.resolve(singleAppConfig(pkg = "", label = ""))
        assertEquals(ContextSourceKind.NONE, blankTargetState.primarySource)
        assertFalse(blankTargetState.hasAutoDetectedContext)
        assertTrue(blankTargetState.effectivePageContext.isEmpty())

        // Lock to YouTube -> selects ONLY YouTube, 100% ignoring NetEase Music and Bilibili
        val ytCfg = singleAppConfig(
            pkg = "com.google.android.youtube",
            label = "YouTube",
            manualPacks = listOf("ai_tech")
        )
        val ytState = fusion.resolve(ytCfg)

        assertEquals(ContextSourceKind.MEDIA_SESSION, ytState.primarySource)
        assertEquals("媒体会话", ytState.sourceLabel)
        assertEquals("YouTube", ytState.activeAppLabel)
        assertTrue(ytState.hasAutoDetectedContext)
        assertEquals("Building Autonomous Coding Agents with Claude Code & MCP", ytState.effectivePageContext.title)
        assertEquals("Anthropic", ytState.effectivePageContext.channel)

        val ytMatch = glossaryEngine.matchPageContext(ytState.effectivePageContext)
        assertTrue("ai_tech" in ytMatch.autoMatchedMacroIds)
        assertTrue(ytMatch.matchedSubClusters.any { it.id == "ai_agents_context" })
        assertFalse("Must ignore NetEase VTuber track", "vtuber_acgn" in ytMatch.autoMatchedMacroIds)
        assertFalse("Must ignore Bilibili War Thunder track", "gaming_esports_sim" in ytMatch.autoMatchedMacroIds)

        val ytSelection = glossaryEngine.selectDynamicGlossary(ytCfg, ytState.effectivePageContext)
        assertEquals(listOf("ai_tech"), ytSelection.activeMacroIds)
        assertTrue(ytSelection.activeMatchedSubClusters.any { it.id == "ai_agents_context" })
    }

    @Test
    fun `switching targetAppPackage immediately switches context and resets L3 transcript buffer`() {
        var fakeNow = 20_000L
        val fusion = ContextFusionEngine(glossaryEngine) { fakeNow }

        fusion.updateMediaSnapshots(
            listOf(
                CapturedContextSnapshot(
                    source = ContextSourceKind.MEDIA_SESSION,
                    packageName = "com.google.android.youtube",
                    appLabel = "YouTube",
                    title = "Evening Casual Stream #1",
                    isMediaPlaying = true,
                    updatedAtMs = 20_000L
                ),
                CapturedContextSnapshot(
                    source = ContextSourceKind.MEDIA_SESSION,
                    packageName = "tv.danmaku.bili",
                    appLabel = "哔哩哔哩",
                    title = "【歌枠】花譜 3Dスタジオ VTuber収録",
                    channel = "KAMITSUBAKI STUDIO",
                    isMediaPlaying = true,
                    updatedAtMs = 20_100L
                )
            )
        )

        val ytCfg = singleAppConfig(
            pkg = "com.google.android.youtube",
            label = "YouTube",
            enableTranscriptAuto = true
        )
        assertEquals("Evening Casual Stream #1", fusion.resolve(ytCfg).effectivePageContext.title)

        // Feed L3 Soviet transcript while locked on generic YouTube stream
        fakeNow += 2_000L
        assertTrue(
            fusion.onTranscriptChunk(
                original = "What was the logic of the Soviet economy under Gorbachev, Gosplan, and Perestroika?",
                translation = "戈尔巴乔夫时期苏联计划经济、国家计委与经济改革的逻辑是什么？",
                glossaryEngine = glossaryEngine,
                nowMs = fakeNow
            )
        )
        assertEquals(ContextSourceKind.TRANSCRIPT_ADAPTIVE, fusion.resolve(ytCfg).primarySource)

        // Under Route 2 default (enableTranscriptAutoMatch = false), L3 NEVER activates
        assertEquals(
            ContextSourceKind.MEDIA_SESSION,
            fusion.resolve(ytCfg.copy(enableTranscriptAutoMatch = false)).primarySource
        )

        // Switch locked target app to Bilibili -> immediately picks Bilibili metadata AND resets L3 buffer
        val biliCfg = singleAppConfig(
            pkg = "tv.danmaku.bili",
            label = "哔哩哔哩",
            manualPacks = listOf("vtuber_acgn"),
            enableTranscriptAuto = true
        )
        val biliState = fusion.resolve(biliCfg)
        assertEquals(ContextSourceKind.MEDIA_SESSION, biliState.primarySource)
        assertEquals("哔哩哔哩", biliState.activeAppLabel)
        assertEquals("【歌枠】花譜 3Dスタジオ VTuber収録", biliState.effectivePageContext.title)
        assertFalse(biliState.effectivePageContext.description.contains("Gosplan"))

        val biliSel = glossaryEngine.selectDynamicGlossary(biliCfg, biliState.effectivePageContext)
        assertEquals(listOf("vtuber_acgn"), biliSel.activeMacroIds)
        assertTrue(biliSel.activeMatchedSubClusters.any { it.macroId == "vtuber_acgn" })

        // Switching back to an app with no MediaSession proves L3 buffer was cleared
        val emptyAppCfg = singleAppConfig(pkg = "com.example.empty", label = "EmptyApp", enableTranscriptAuto = true)
        assertEquals(ContextSourceKind.NONE, fusion.resolve(emptyAppCfg).primarySource)
    }

    @Test
    fun `Discord locked target app ongoing voice notification matches gaming_esports_sim`() {
        val fusion = ContextFusionEngine(glossaryEngine) { 40_000L }

        fusion.updateMediaSnapshots(
            listOf(
                CapturedContextSnapshot(
                    source = ContextSourceKind.MEDIA_SESSION,
                    packageName = "com.netease.cloudmusic",
                    appLabel = "网易云音乐",
                    title = "Classical Piano Study Music",
                    isMediaPlaying = true,
                    updatedAtMs = 40_000L
                )
            )
        )
        fusion.updateNotificationSnapshots(
            listOf(
                CapturedContextSnapshot(
                    source = ContextSourceKind.NOTIFICATION,
                    packageName = "com.discord",
                    appLabel = "Discord",
                    title = "War Thunder Squad / DCS F-16",
                    channel = "Tactical Flight Wing",
                    description = "Top tier MBT APFSDS and BVR Fox-3 practice",
                    isMediaPlaying = false,
                    updatedAtMs = 40_100L
                )
            )
        )

        val discordCfg = singleAppConfig(
            pkg = "com.discord",
            label = "Discord",
            manualPacks = listOf("gaming_esports_sim")
        )
        val state = fusion.resolve(discordCfg)

        assertEquals(ContextSourceKind.NOTIFICATION, state.primarySource)
        assertEquals("通话/通知", state.sourceLabel)
        assertEquals("Discord", state.activeAppLabel)

        val match = glossaryEngine.matchPageContext(state.effectivePageContext)
        assertTrue("gaming_esports_sim" in match.autoMatchedMacroIds)
        val selection = glossaryEngine.selectDynamicGlossary(discordCfg, state.effectivePageContext)
        assertEquals(listOf("gaming_esports_sim"), selection.activeMacroIds)
        assertTrue(selection.activeMatchedSubClusters.any { it.macroId == "gaming_esports_sim" })
    }

    @Test
    fun `L3 adaptive transcript stays disabled under Route 2 default and enforces threshold plus cooldown when opted in`() {
        var fakeNow = 100_000L
        val fusion = ContextFusionEngine(glossaryEngine) { fakeNow }
        val xCfgRoute2 = singleAppConfig(pkg = "com.twitter.android", label = "X", enableTranscriptAuto = false)
        val xCfgOptIn = xCfgRoute2.copy(enableTranscriptAutoMatch = true)

        // 1) Single stray word in transcript (description score ~1.38 < 3.6) must NOT trigger
        val strayChanged = fusion.onTranscriptChunk(
            original = "Yesterday I walked past an old Soviet style building downtown.",
            translation = "昨天我路过市中心的一栋老式建筑。",
            glossaryEngine = glossaryEngine,
            nowMs = fakeNow
        )
        assertFalse("Single stray word must never trigger L3 adaptive switch", strayChanged)
        assertEquals(ContextSourceKind.NONE, fusion.resolve(xCfgOptIn).primarySource)

        // 2) High-confidence Soviet economy transcript crosses >= 3.6
        fakeNow += 5_000L
        val sovietChanged = fusion.onTranscriptChunk(
            original = "What was the logic of the Soviet economy under Gorbachev, Gosplan, and Perestroika?",
            translation = "戈尔巴乔夫时期苏联计划经济、国家计委与经济改革的逻辑是什么？",
            glossaryEngine = glossaryEngine,
            nowMs = fakeNow
        )
        assertTrue("High-confidence Soviet transcript must trigger L3 state update", sovietChanged)
        // Route 2 default (enableTranscriptAutoMatch = false) NEVER activates TRANSCRIPT_ADAPTIVE
        assertEquals(ContextSourceKind.NONE, fusion.resolve(xCfgRoute2).primarySource)

        val sovietState = fusion.resolve(xCfgOptIn)
        assertEquals(ContextSourceKind.TRANSCRIPT_ADAPTIVE, sovietState.primarySource)
        assertEquals("语音自适应", sovietState.sourceLabel)
        assertEquals("X", sovietState.activeAppLabel)
        val sovietMatch = glossaryEngine.matchPageContext(sovietState.effectivePageContext)
        assertTrue("history_politics_econ" in sovietMatch.autoMatchedMacroIds)
        assertTrue(sovietMatch.matchedSubClusters.any { it.id == "soviet_cold_war_history" })

        // 3) 10 seconds later (within 45s cooldown), abrupt AI/LLM topic arrives -> cooldown blocks switch
        fakeNow += 10_000L
        val aiText1 = "Now switching to Claude Code, Model Context Protocol, Agentic AI, Tool Calling, Context Engineering, and SWE-bench coding agents."
        val aiText2 = "We also optimize FlashAttention, KV Cache quantization, vLLM, and Speculative Decoding for large language models."
        val blockedDuringCooldown = fusion.onTranscriptChunk(
            original = "$aiText1 $aiText2",
            translation = "现在讨论智能体编程与大模型推理加速。",
            glossaryEngine = glossaryEngine,
            nowMs = fakeNow
        )
        assertFalse("Topic switch within 45s cooldown must be blocked", blockedDuringCooldown)

        // 4) After >= 45s cooldown has elapsed, new AI transcript switches topic to ai_tech
        fakeNow += 40_000L
        val switchedAfterCooldown = fusion.onTranscriptChunk(
            original = "$aiText1 $aiText2",
            translation = "大模型推理优化与工具调用协议。",
            glossaryEngine = glossaryEngine,
            nowMs = fakeNow
        )
        assertTrue("Topic switch after 45s cooldown must succeed", switchedAfterCooldown)
        val aiState = fusion.resolve(xCfgOptIn)
        val aiMatch = glossaryEngine.matchPageContext(aiState.effectivePageContext)
        assertTrue("ai_tech" in aiMatch.autoMatchedMacroIds)

        // 5) Media title switch on the locked app resets the L3 transcript buffer
        val ytCfg = singleAppConfig(
            pkg = "com.google.android.youtube",
            label = "YouTube",
            enableTranscriptAuto = true
        )
        fusion.resolve(ytCfg) // track YouTube
        fusion.updateMediaSnapshots(
            listOf(
                CapturedContextSnapshot(
                    source = ContextSourceKind.MEDIA_SESSION,
                    packageName = "com.google.android.youtube",
                    appLabel = "YouTube",
                    title = "Evening Casual Vlog #1",
                    isMediaPlaying = true,
                    updatedAtMs = fakeNow + 1_000L
                )
            )
        )
        fusion.onTranscriptChunk(
            original = "$aiText1 $aiText2",
            translation = "大模型推理加速与工具调用协议。",
            glossaryEngine = glossaryEngine,
            nowMs = fakeNow + 2_000L
        )
        assertEquals(ContextSourceKind.TRANSCRIPT_ADAPTIVE, fusion.resolve(ytCfg).primarySource)

        fusion.updateMediaSnapshots(
            listOf(
                CapturedContextSnapshot(
                    source = ContextSourceKind.MEDIA_SESSION,
                    packageName = "com.google.android.youtube",
                    appLabel = "YouTube",
                    title = "Morning Coffee Vlog #2",
                    isMediaPlaying = true,
                    updatedAtMs = fakeNow + 3_000L
                )
            )
        )
        val afterTitleSwitch = fusion.resolve(ytCfg)
        assertEquals(ContextSourceKind.MEDIA_SESSION, afterTitleSwitch.primarySource)
        assertFalse(afterTitleSwitch.effectivePageContext.description.contains("FlashAttention"))
    }

    @Test
    fun `L4 share intent parser handles YouTube Bilibili X URLs hashtags and priority`() {
        val ytShare = ContextFusionEngine.parseShareIntent(
            subject = "Watch \"The Fall of the USSR: The Economy\" on YouTube",
            text = "https://youtu.be/ussr1991?si=abcd#t=120",
            nowMs = 50_000L
        )
        assertNotNull(ytShare)
        assertEquals(ContextSourceKind.SHARE_INTENT, ytShare!!.source)
        assertEquals("YouTube", ytShare.appLabel)
        assertEquals("The Fall of the USSR: The Economy", ytShare.title)
        assertTrue("URL anchor #t=120 must NOT become a hashtag", ytShare.tags.isEmpty())
        assertFalse(ytShare.description.contains("https://"))

        val biliShare = ContextFusionEngine.parseShareIntent(
            subject = null,
            text = "【深度解析】苏联解体与计划经济体制 #历史 #苏联 UP主: 观察者 https://b23.tv/abcdef",
            nowMs = 51_000L
        )
        assertNotNull(biliShare)
        assertEquals("哔哩哔哩", biliShare!!.appLabel)
        assertEquals("观察者", biliShare.channel)
        assertTrue("历史" in biliShare.tags && "苏联" in biliShare.tags)
        assertFalse(biliShare.title.contains("https://"))

        val xShare = ContextFusionEngine.parseShareIntent(
            subject = null,
            text = "Anthropic on X: \"Building Autonomous Coding Agents with Claude Code & MCP #AI #MCP\" https://x.com/AnthropicAI/status/12345",
            nowMs = 52_000L
        )
        assertNotNull(xShare)
        assertEquals("X", xShare!!.appLabel)
        assertEquals("Anthropic", xShare.channel)
        assertTrue(xShare.title.contains("Claude Code & MCP"))
        assertTrue("AI" in xShare.tags && "MCP" in xShare.tags)

        assertNull(ContextFusionEngine.parseShareIntent(null, "https://youtu.be/onlyurl"))

        // Priority check: fresh Share beats existing media; same-title playback tick keeps Share;
        // genuinely new media title on locked targetPkg supersedes older Share; Manual beats all.
        val fusion = ContextFusionEngine(glossaryEngine) { 60_000L }
        val ytCfg = singleAppConfig(pkg = "com.google.android.youtube", label = "YouTube")
        fusion.updateMediaSnapshots(
            listOf(
                CapturedContextSnapshot(
                    source = ContextSourceKind.MEDIA_SESSION,
                    packageName = "com.google.android.youtube",
                    appLabel = "YouTube",
                    title = "Old Video",
                    isMediaPlaying = true,
                    updatedAtMs = 50_000L
                )
            )
        )
        fusion.applyShareIntent(
            subject = "Watch \"Claude Code & MCP\" on YouTube",
            text = "https://youtu.be/newshare",
            nowMs = 55_000L
        )
        assertEquals(ContextSourceKind.SHARE_INTENT, fusion.resolve(ytCfg).primarySource)

        // Same title playback state refresh does NOT clobber the fresh Share snapshot
        fusion.updateMediaSnapshots(
            listOf(
                CapturedContextSnapshot(
                    source = ContextSourceKind.MEDIA_SESSION,
                    packageName = "com.google.android.youtube",
                    appLabel = "YouTube",
                    title = "Old Video",
                    isMediaPlaying = true,
                    updatedAtMs = 58_000L
                )
            )
        )
        assertEquals(ContextSourceKind.SHARE_INTENT, fusion.resolve(ytCfg).primarySource)

        // Switching to a brand-new media title on the locked targetPkg supersedes older Share
        fusion.updateMediaSnapshots(
            listOf(
                CapturedContextSnapshot(
                    source = ContextSourceKind.MEDIA_SESSION,
                    packageName = "com.google.android.youtube",
                    appLabel = "YouTube",
                    title = "Freshly Switched Stream",
                    isMediaPlaying = true,
                    updatedAtMs = 60_000L
                )
            )
        )
        assertEquals(ContextSourceKind.MEDIA_SESSION, fusion.resolve(ytCfg).primarySource)

        // Manual context overrides everything as top priority
        val manualState = fusion.resolve(ytCfg.copy(manualContext = "FOMC Press Conference #FOMC"))
        assertEquals(ContextSourceKind.MANUAL, manualState.primarySource)
        assertEquals("FOMC Press Conference #FOMC", manualState.effectivePageContext.title)
        assertTrue("FOMC" in manualState.effectivePageContext.tags)
    }

    @Test
    fun `layer toggles disable L1 and L3 cleanly when turned off`() {
        val fusion = ContextFusionEngine(glossaryEngine) { 70_000L }
        val ytCfg = singleAppConfig(pkg = "com.google.android.youtube", label = "YouTube")
        fusion.setTargetAppPackage("com.google.android.youtube")

        fusion.updateMediaSnapshots(
            listOf(
                CapturedContextSnapshot(
                    source = ContextSourceKind.MEDIA_SESSION,
                    packageName = "com.google.android.youtube",
                    appLabel = "YouTube",
                    title = "Claude Code Keynote",
                    isMediaPlaying = true,
                    updatedAtMs = 70_000L
                )
            )
        )
        fusion.onTranscriptChunk(
            original = "Soviet economy under Gorbachev, Gosplan, and Perestroika reform.",
            translation = "戈尔巴乔夫时期的苏联计划经济与改革。",
            glossaryEngine = glossaryEngine,
            nowMs = 70_200L
        )

        val bothOff = ytCfg.copy(
            enableMediaSessionContext = false,
            enableTranscriptAutoMatch = false
        )
        assertEquals(ContextSourceKind.NONE, fusion.resolve(bothOff).primarySource)

        val onlyL3 = bothOff.copy(enableTranscriptAutoMatch = true)
        assertEquals(ContextSourceKind.TRANSCRIPT_ADAPTIVE, fusion.resolve(onlyL3).primarySource)

        val onlyL1 = bothOff.copy(enableMediaSessionContext = true)
        assertEquals(ContextSourceKind.MEDIA_SESSION, fusion.resolve(onlyL1).primarySource)
    }
}
