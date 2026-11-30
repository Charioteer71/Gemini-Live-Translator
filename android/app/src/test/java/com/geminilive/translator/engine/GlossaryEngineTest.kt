package com.geminilive.translator.engine

import com.geminilive.translator.model.GlossaryEntry
import com.geminilive.translator.model.GlossaryEntryType
import com.geminilive.translator.model.PageContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class GlossaryEngineTest {

    companion object {
        private lateinit var engine: GlossaryEngine

        @BeforeClass
        @JvmStatic
        fun loadGlossaryDatabase() {
            val candidates = listOf(
                File("src/main/assets/glossary_db.json"),
                File("app/src/main/assets/glossary_db.json")
            )
            val assetFile = candidates.firstOrNull { it.isFile }
                ?: error("Could not locate glossary_db.json in any expected path: ${candidates.map { it.absolutePath }}")
            engine = assetFile.inputStream().use { GlossaryEngine.fromInputStream(it) }
        }
    }

    @Test
    fun `database asset loads exact 6 macros 60 subClusters and 6268 entries`() {
        assertEquals("1.4.0", engine.database.version)
        assertEquals(6, engine.macros.size)
        assertEquals(60, engine.subClusters.size)
        assertEquals(
            listOf(
                "ai_tech",
                "vtuber_acgn",
                "media_podcast_culture",
                "gaming_esports_sim",
                "history_politics_econ",
                "science_medicine_academia"
            ),
            engine.macros.map { it.id }
        )
        val totalEntries = engine.subClusters.sumOf { it.entries.size }
        assertEquals(6268, totalEntries)
    }

    @Test
    fun `legacy v1_2_0 preset pack IDs migrate cleanly and deduplicate`() {
        val migrated = engine.normalizePresetPackIds(
            listOf("jp_stream_music", "gaming_sim", "academic_finance", "ai_tech", "vtuber_acgn", "unknown_pack")
        )
        assertEquals(
            listOf("vtuber_acgn", "gaming_esports_sim", "history_politics_econ", "ai_tech"),
            migrated
        )
    }

    @Test
    fun `strict ASCII boundary matching avoids false substrings while matching standalone and CJK`() {
        assertFalse(GlossaryEngine.doesKeywordMatchContext("AI", "Daily Vlog Routine"))
        assertFalse(GlossaryEngine.doesKeywordMatchContext("AI", "Summer Movie Trailer"))
        assertFalse(GlossaryEngine.doesKeywordMatchContext("AI", "Please Wait Here"))
        assertTrue(GlossaryEngine.doesKeywordMatchContext("AI", "Google AI Agent Keynote 2026"))
        assertTrue(GlossaryEngine.doesKeywordMatchContext("AI", "[AI大模型] 架构分享"))
        assertTrue(GlossaryEngine.doesKeywordMatchContext("歌枠", "【歌枠】花譜 記念配信"))
    }

    @Test
    fun `NFKC fullwidth underscore tags and English s-ies plurals match accurately`() {
        val variantCases = listOf(
            Triple("FullWidth NFKC", PageContext(title = "【３Ｄスタジオ】ＶＴｕｂｅｒ収録"), "vtuber_acgn"),
            Triple("Underscore Tag", PageContext(title = "Studio Diary", tags = listOf("reiden_vtuber")), "vtuber_acgn"),
            Triple("Plurals VTubers", PageContext(title = "How VTubers Do 3D Mocap"), "vtuber_acgn"),
            Triple("Plurals Podcasts", PageContext(title = "Best Longform Podcasts of 2026"), "media_podcast_culture"),
            Triple("Plurals Documentaries", PageContext(title = "Investigative Documentaries Breakdown"), "media_podcast_culture"),
            Triple("Plurals LLMs", PageContext(title = "Training Frontier LLMs at Scale"), "ai_tech"),
            Triple("Plurals GPUs", PageContext(title = "Datacenter GPUs Comparison"), "ai_tech"),
            Triple("Plurals MBTs", PageContext(title = "Modern MBTs Armor Penetration"), "gaming_esports_sim"),
            Triple("Plurals ETFs", PageContext(title = "Bond ETFs and Yield Curve"), "history_politics_econ")
        )
        for ((label, ctx, expectedMacro) in variantCases) {
            val res = engine.matchPageContext(ctx)
            assertTrue(
                "$label: expected macro $expectedMacro, got ${res.autoMatchedMacroIds}",
                expectedMacro in res.autoMatchedMacroIds
            )
        }
    }

    @Test
    fun `VTuber 3D studio video activates vtuber_acgn and injects studio mocap terms within Top-100`() {
        val ctx = PageContext(
            title = "【裏側Vlog】3Dスタジオで、short動画を撮影するリアルな1日。【VTuber収録の仕組み】 #vtuber",
            channel = "霊電カスカ@合同会社ALTS",
            tags = listOf("vtuber"),
            description = ""
        )
        val sel = engine.selectDynamicGlossary(
            pageCtx = ctx,
            manualPackIds = emptyList(),
            autoPresetGlossary = true,
            customEntries = emptyList()
        )
        assertTrue("vtuber_acgn" in sel.autoMatchedMacroIds)
        assertTrue(sel.matchedSubClusters.any { it.id == "utawaku_live_streaming_terms" })
        assertTrue(sel.injectedPresetCount in 1..100)
        val bySrc = sel.selectedPresetEntries.associateBy { it.source }
        assertEquals("虚拟主播（VTuber）", bySrc["VTuber"]?.target)
        assertEquals("3D动捕摄影棚", bySrc["3Dスタジオ"]?.target)
        assertEquals("动作捕捉", bySrc["モーションキャプチャー"]?.target)
        assertEquals("动捕", bySrc["モーキャプ"]?.target)
        assertEquals("全身追踪", bySrc["フルトラ"]?.target)
    }

    @Test
    fun `USSR Marxist Project video matches Soviet and Marxist subClusters and respects custom override`() {
        val ctx = PageContext(
            channel = "The Marxist Project",
            title = "The Fall of the USSR: The Economy and Other Problems, ft. 1Dime",
            tags = emptyList(),
            description = "What was the logic of the Soviet economy, and where did it falter? We discuss this and other problems of the late Soviet era..."
        )
        val custom = GlossaryEngine.parseGlossaryEntries("1Dime = 1Dime频道")
        val sel = engine.selectDynamicGlossary(
            pageCtx = ctx,
            manualPackIds = emptyList(),
            autoPresetGlossary = true,
            customEntries = custom
        )
        assertTrue("history_politics_econ" in sel.autoMatchedMacroIds)
        assertTrue(sel.matchedSubClusters.any { it.id == "soviet_cold_war_history" })
        assertTrue(sel.matchedSubClusters.any { it.id == "marxism_critical_political_economy" })
        assertTrue(sel.selectedPresetEntries.size in 1..100)

        val srcs = sel.selectedPresetEntries.map { it.source }.toSet()
        assertTrue("Gosplan" in srcs)
        assertTrue("Perestroika" in srcs)
        assertTrue("Command economy" in srcs)
        assertTrue("Soft budget constraint" in srcs)
        assertTrue("Surplus value" in srcs)
        assertFalse("Preset 1Dime must be skipped when overridden by custom entry", "1Dime" in srcs)
    }

    @Test
    fun `70 EN and JA umbrella probes match their target macros accurately`() {
        val umbrellaExpectations = listOf(
            "vtuber" to "vtuber_acgn",
            "#vtuber" to "vtuber_acgn",
            "vチューバー" to "vtuber_acgn",
            "バーチャルyoutuber" to "vtuber_acgn",
            "live2d" to "vtuber_acgn",
            "3dスタジオ" to "vtuber_acgn",
            "雑談配信" to "vtuber_acgn",
            "アニメ" to "vtuber_acgn",
            "声優" to "vtuber_acgn",
            "漫画" to "vtuber_acgn",
            "ボカロ" to "vtuber_acgn",
            "歌ってみた" to "vtuber_acgn",
            "podcast" to "media_podcast_culture",
            "ポッドキャスト" to "media_podcast_culture",
            "documentary" to "media_podcast_culture",
            "ドキュメンタリー" to "media_podcast_culture",
            "interview" to "media_podcast_culture",
            "対談" to "media_podcast_culture",
            "映画レビュー" to "media_podcast_culture",
            "ゲーム実況" to "gaming_esports_sim",
            "esports" to "gaming_esports_sim",
            "eスポーツ" to "gaming_esports_sim",
            "fps" to "gaming_esports_sim",
            "rpg" to "gaming_esports_sim",
            "rta" to "gaming_esports_sim",
            "speedrun" to "gaming_esports_sim",
            "軍事" to "gaming_esports_sim",
            "兵器" to "gaming_esports_sim",
            "戦闘機" to "gaming_esports_sim",
            "戦車" to "gaming_esports_sim",
            "ウクライナ戦争" to "gaming_esports_sim",
            "ウクライナ" to "history_politics_econ",
            "geopolitics" to "history_politics_econ",
            "地政学" to "history_politics_econ",
            "歴史" to "history_politics_econ",
            "世界史" to "history_politics_econ",
            "冷戦" to "history_politics_econ",
            "ソ連" to "history_politics_econ",
            "政治" to "history_politics_econ",
            "選挙" to "history_politics_econ",
            "経済" to "history_politics_econ",
            "インフレ" to "history_politics_econ",
            "金融" to "history_politics_econ",
            "株式" to "history_politics_econ",
            "決算" to "history_politics_econ",
            "哲学" to "history_politics_econ",
            "社会学" to "history_politics_econ",
            "マルクス" to "history_politics_econ",
            "物理" to "science_medicine_academia",
            "量子力学" to "science_medicine_academia",
            "宇宙" to "science_medicine_academia",
            "nasa" to "science_medicine_academia",
            "数学" to "science_medicine_academia",
            "微積分" to "science_medicine_academia",
            "生物" to "science_medicine_academia",
            "遺伝子" to "science_medicine_academia",
            "医学" to "science_medicine_academia",
            "臨床" to "science_medicine_academia",
            "神経科学" to "science_medicine_academia",
            "脳科学" to "science_medicine_academia",
            "生成ai" to "ai_tech",
            "人工知能" to "ai_tech",
            "llm" to "ai_tech",
            "chatgpt" to "ai_tech",
            "claude" to "ai_tech",
            "gemini" to "ai_tech",
            "python" to "ai_tech",
            "rust" to "ai_tech",
            "kubernetes" to "ai_tech",
            "半導体" to "ai_tech"
        )
        assertEquals(70, umbrellaExpectations.size)
        for ((probe, expectedMacro) in umbrellaExpectations) {
            val res = engine.matchPageContext(PageContext(title = probe))
            assertTrue(
                "Umbrella probe '$probe' expected $expectedMacro, got ${res.autoMatchedMacroIds}",
                expectedMacro in res.autoMatchedMacroIds
            )
        }
    }

    @Test
    fun `negative everyday videos produce zero false positive matches`() {
        val negativeCases = listOf(
            PageContext(
                channel = "Peaceful Cuisine",
                title = "Making Homemade Ramen Noodles From Scratch on a Rainy Sunday",
                tags = listOf("Cooking"),
                description = "Warm ramen bowl with soft boiled eggs. Sponsored by our kitchen shop."
            ),
            PageContext(
                channel = "Daily Life Channel",
                title = "Organizing My Desk and Weekend Plans",
                tags = listOf("Vlog"),
                description = "Cleaning up my desk while listening to a podcast about Soviet architecture."
            ),
            PageContext(
                channel = "暮らしの記録",
                title = "【裏側Vlog】雨の日の自炊料理と猫との日常ルーティン #vlog #short動画",
                tags = listOf("vlog", "short動画"),
                description = "今日はピンマイクとカメラの収録テストも少し。"
            ),
            PageContext(
                channel = "Sleep Sounds",
                title = "8 Hours of Heavy Rain on Window for Relaxation",
                tags = listOf("ASMR", "Rain"),
                description = "Cozy cabin rain ambiance."
            )
        )
        for (ctx in negativeCases) {
            val res = engine.matchPageContext(ctx)
            assertTrue(
                "Negative case '${ctx.title}' falsely matched ${res.autoMatchedMacroIds}",
                res.autoMatchedMacroIds.isEmpty()
            )
        }
    }

    @Test
    fun `manual pack on blank page uses balanced round-robin sampling up to 100 entries`() {
        val sel = engine.selectDynamicGlossary(
            pageCtx = PageContext(title = "Untitled Blank Video Page"),
            manualPackIds = listOf("history_politics_econ"),
            autoPresetGlossary = false,
            customEntries = emptyList()
        )
        assertEquals(100, sel.selectedPresetEntries.size)
        assertEquals(100, sel.injectedPresetCount)
        assertEquals(1, sel.registerHints.size)
        val srcs = sel.selectedPresetEntries.map { it.source }.toSet()
        assertTrue("Gosplan" in srcs)
        assertTrue("Federal Reserve" in srcs)
        assertTrue("Historical materialism" in srcs)
    }

    @Test
    fun `parseGlossaryEntries handles comments fullwidth equals and dedup`() {
        val parsed = GlossaryEngine.parseGlossaryEntries(
            "# comment\n  Model Context Protocol ＝ 自定义协议  \n// note\nCloud Run\nModel Context Protocol = 重复项忽略\n\n"
        )
        assertEquals(2, parsed.size)
        assertEquals(
            GlossaryEntry(
                type = GlossaryEntryType.PAIR,
                source = "Model Context Protocol",
                target = "自定义协议",
                raw = "Model Context Protocol = 自定义协议"
            ),
            parsed[0]
        )
        assertEquals(
            GlossaryEntry(
                type = GlossaryEntryType.NOUN,
                source = "Cloud Run",
                target = "",
                raw = "Cloud Run"
            ),
            parsed[1]
        )
    }

    @Test
    fun `import and export TXT and JSON round-trip with legacy pack migration`() {
        val rawText = "Claude Code = Claude编程代理\nMCP\nSpeculative Decoding = 投机解码"
        val txtExport = GlossaryEngine.exportGlossaryTxt(rawText)
        val txtImport = GlossaryEngine.parseImportedGlossaryText(txtExport, "glossary.txt")
        assertEquals(3, txtImport.entries.size)
        assertNull(txtImport.enabledPresetPacks)
        assertEquals("Claude Code = Claude编程代理\nMCP\nSpeculative Decoding = 投机解码", txtImport.normalizedText)

        val jsonExport = GlossaryEngine.exportGlossaryJson(
            rawGlossary = rawText,
            enabledPresetPacks = listOf("ai_tech", "jp_stream_music"),
            exportedAtIso = "2026-11-30T12:00:00Z"
        )
        val jsonImport = GlossaryEngine.parseImportedGlossaryText(jsonExport, "glossary.json")
        assertEquals(3, jsonImport.entries.size)
        assertEquals(listOf("ai_tech", "vtuber_acgn"), jsonImport.enabledPresetPacks)
        assertEquals(txtImport.normalizedText, jsonImport.normalizedText)

        // JSON array of objects support
        val objJson = """[{"source":"GRPO","target":"组相对策略优化"},{"term":"vLLM"}]"""
        val objImport = GlossaryEngine.parseImportedGlossaryText(objJson, "custom.json")
        assertEquals(2, objImport.entries.size)
        assertEquals("GRPO = 组相对策略优化", objImport.entries[0].raw)
        assertEquals("vLLM", objImport.entries[1].raw)

        // Malformed JSON throws IllegalArgumentException
        var threw = false
        try {
            GlossaryEngine.parseImportedGlossaryText("{not valid json", "broken.json")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Malformed JSON must throw IllegalArgumentException", threw)
        assertNotNull(engine.getMacroById("ai_tech"))
    }
}
