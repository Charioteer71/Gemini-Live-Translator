package com.geminilive.translator.engine

import com.geminilive.translator.model.DisplayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleMergerTest {

    private class FakeScheduler : SubtitleMerger.DelayedScheduler {
        data class Task(val runAtMs: Long, val runnable: Runnable, var cancelled: Boolean = false)

        var nowMs: Long = 1000L
        private val tasks = mutableListOf<Task>()

        override fun schedule(delayMs: Long, task: Runnable): SubtitleMerger.Cancellable {
            val t = Task(nowMs + delayMs, task)
            tasks.add(t)
            return object : SubtitleMerger.Cancellable {
                override fun cancel() {
                    t.cancelled = true
                }
            }
        }

        override fun scheduleAtFixedRate(
            initialDelayMs: Long,
            periodMs: Long,
            task: Runnable
        ): SubtitleMerger.Cancellable {
            return schedule(initialDelayMs, task)
        }

        fun advanceBy(deltaMs: Long) {
            nowMs += deltaMs
            while (true) {
                val due = tasks.filter { !it.cancelled && it.runAtMs <= nowMs }
                    .minByOrNull { it.runAtMs } ?: break
                tasks.remove(due)
                due.runnable.run()
            }
        }
    }

    @Test
    fun `CJK spacing normalization collapses inter-CJK spaces while preserving English spaces`() {
        assertEquals("今日は良い天気ですね。", SubtitleMerger.normalizeCjkSpacing("今 日 は 良い 天気 で す ね 。"))
        assertEquals("AI 模型测试完成。", SubtitleMerger.normalizeCjkSpacing("AI 模型 测试 完成 。"))
        assertEquals("Hello world from Gemini", SubtitleMerger.normalizeCjkSpacing("Hello world from Gemini"))
    }

    @Test
    fun `bilingual sentence commits when both original and translation reach terminal punctuation`() {
        val sched = FakeScheduler()
        val merger = SubtitleMerger(clockMs = { sched.nowMs }, scheduler = sched)

        val s1 = merger.onOriginalDelta("今日は良い", DisplayMode.BILINGUAL, "自动识别 (Auto Detect)")
        assertEquals(0, s1.entries.size)
        assertNotNull(s1.streamingEntry)
        assertEquals("ja", s1.detectedSourceLang)

        val s2 = merger.onTranslationDelta("今天天气", DisplayMode.BILINGUAL)
        assertEquals(0, s2.entries.size)
        assertEquals("今日は良い", s2.streamingEntry?.original)
        assertEquals("今天天气", s2.streamingEntry?.translation)

        merger.onOriginalDelta("天気です。", DisplayMode.BILINGUAL, "自动识别 (Auto Detect)")
        val s3 = merger.onTranslationDelta("很好。", DisplayMode.BILINGUAL)

        assertEquals(1, s3.entries.size)
        assertNull(s3.streamingEntry)
        assertEquals("今日は良い天気です。", s3.entries[0].original)
        assertEquals("今天天气很好。", s3.entries[0].translation)
        assertTrue(s3.entries[0].isFinal)
    }

    @Test
    fun `translation leading original waits 320ms grace window so original aligns onto same entry`() {
        val sched = FakeScheduler()
        val merger = SubtitleMerger(clockMs = { sched.nowMs }, scheduler = sched)

        // Translation finishes first before original arrives
        val s1 = merger.onTranslationDelta("大家好！", DisplayMode.BILINGUAL)
        assertEquals("Should wait 320ms grace window instead of splitting", 0, s1.entries.size)
        assertEquals("大家好！", s1.streamingEntry?.translation)

        // Original arrives 80ms later -> cancels grace timer and aligns on the same card
        sched.advanceBy(80L)
        val s2 = merger.onOriginalDelta("皆さんこんにちは！", DisplayMode.BILINGUAL, "自动识别 (Auto Detect)")
        assertEquals(1, s2.entries.size)
        assertEquals("皆さんこんにちは！", s2.entries[0].original)
        assertEquals("大家好！", s2.entries[0].translation)
    }

    @Test
    fun `echo deduplication clears redundant original in bilingual mode when orig equals trans`() {
        assertTrue(SubtitleMerger.isEchoDuplicate("你好世界！", "你好世界"))
        assertFalse(SubtitleMerger.isEchoDuplicate("Hello world", "你好世界"))

        val sched = FakeScheduler()
        val merger = SubtitleMerger(clockMs = { sched.nowMs }, scheduler = sched)
        merger.onOriginalDelta("欢迎来到直播间。", DisplayMode.BILINGUAL, "自动识别 (Auto Detect)")
        val snap = merger.onTranslationDelta("欢迎来到直播间。", DisplayMode.BILINGUAL)

        assertEquals(1, snap.entries.size)
        assertEquals("Duplicate echo original must be suppressed in bilingual mode", "", snap.entries[0].original)
        assertEquals("欢迎来到直播间。", snap.entries[0].translation)
    }

    @Test
    fun `turnComplete and silence flush commit pending lines cleanly`() {
        val sched = FakeScheduler()
        val merger = SubtitleMerger(clockMs = { sched.nowMs }, scheduler = sched)

        // Short translation on turnComplete uses 600ms grace commit
        merger.onOriginalDelta("Hi there", DisplayMode.BILINGUAL, "英语 (English)")
        merger.onTranslationDelta("你好", DisplayMode.BILINGUAL)
        merger.onTurnComplete(isDrainingSession = false, displayMode = DisplayMode.BILINGUAL)
        assertEquals(0, merger.snapshot().entries.size)
        sched.advanceBy(650L)
        assertEquals(1, merger.snapshot().entries.size)
        assertEquals("你好", merger.snapshot().entries[0].translation)

        // Silence flush (>1500ms idle) commits non-punctuated translation
        merger.onOriginalDelta("Testing silence flush", DisplayMode.BILINGUAL, "英语 (English)")
        merger.onTranslationDelta("测试静音断句", DisplayMode.BILINGUAL)
        sched.advanceBy(1600L)
        val flushed = merger.checkSilenceFlush(DisplayMode.BILINGUAL)
        assertNotNull(flushed)
        assertEquals(2, flushed!!.entries.size)
        assertEquals("测试静音断句", flushed.entries[1].translation)
    }

    @Test
    fun `history caps at 500 entries while overlayTail returns trailing slice`() {
        val sched = FakeScheduler()
        val merger = SubtitleMerger(maxHistory = SubtitleMerger.MAX_HISTORY_ENTRIES, clockMs = { sched.nowMs }, scheduler = sched)

        for (i in 1..520) {
            sched.advanceBy(100L)
            merger.onOriginalDelta("Line $i!", DisplayMode.BILINGUAL, "英语 (English)")
            merger.onTranslationDelta("第${i}句。", DisplayMode.BILINGUAL)
        }

        val snap = merger.snapshot()
        assertEquals(500, snap.entries.size)
        assertEquals(520, snap.committedCount)
        assertEquals("第21句。", snap.entries.first().translation)
        assertEquals("第520句。", snap.entries.last().translation)

        val tail = snap.overlayTail(40)
        assertEquals(40, tail.size)
        assertEquals("第481句。", tail.first().translation)
        assertEquals("第520句。", tail.last().translation)
    }

    @Test
    fun `clause length and max length boundaries split long continuous utterances`() {
        val sched = FakeScheduler()
        val merger = SubtitleMerger(clockMs = { sched.nowMs }, scheduler = sched)

        merger.onOriginalDelta("This is a very long continuous speech segment without terminal marks", DisplayMode.BILINGUAL, "英语 (English)")
        val longClause = "这是一段非常非常长的实时同传连续语音内容，在还没有出现任何句末终止标点符号的情况下就已经超过了五十四字的分句长度阈值，"
        assertTrue(longClause.length >= SubtitleMerger.TRANS_CLAUSE_SPLIT_LEN)
        val s1 = merger.onTranslationDelta(longClause, DisplayMode.BILINGUAL)
        assertEquals(1, s1.entries.size)
        assertEquals(longClause, s1.entries[0].translation)

        val maxLenText = "甲".repeat(SubtitleMerger.TRANS_MAX_LEN)
        val s2 = merger.onTranslationDelta(maxLenText, DisplayMode.BILINGUAL)
        assertEquals(2, s2.entries.size)
        assertEquals(maxLenText, s2.entries[1].translation)
    }
}
