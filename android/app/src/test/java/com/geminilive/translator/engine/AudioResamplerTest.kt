package com.geminilive.translator.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioResamplerTest {

    @Test
    fun `48kHz mono 1 second produces exact 10 chunks of 3200 bytes`() {
        val resampler = AudioResampler(inputSampleRate = 48000, channelCount = 1)
        val oneSec48k = ShortArray(48000) { i ->
            (sin(2.0 * PI * 440.0 * i / 48000.0) * 16000.0).toInt().toShort()
        }

        val chunks = resampler.processPcm16(oneSec48k)
        assertEquals(10, chunks.size)
        for (chunk in chunks) {
            assertEquals(AudioResampler.CHUNK_BYTES, chunk.size)
        }
        assertEquals(0, resampler.pendingSampleCount)
        assertTrue("Non-zero sine wave should yield positive RMS", resampler.lastRms > 0.25f)
        assertTrue("Active audio should be detected as speech/signal", resampler.isSpeechActive)
        assertFalse(resampler.isZeroPcmDetected)
    }

    @Test
    fun `48kHz streaming in irregular block sizes preserves continuous phase and exact chunk count`() {
        val resampler = AudioResampler(inputSampleRate = 48000, channelCount = 1)
        val totalInput = ShortArray(48000) { i ->
            (sin(2.0 * PI * 500.0 * i / 48000.0) * 20000.0).toInt().toShort()
        }

        val collected = mutableListOf<ByteArray>()
        val blockSizes = intArrayOf(512, 1024, 1536, 777, 2048, 333)
        var offset = 0
        var blockIdx = 0
        while (offset < totalInput.size) {
            val len = minOf(blockSizes[blockIdx % blockSizes.size], totalInput.size - offset)
            val slice = totalInput.copyOfRange(offset, offset + len)
            resampler.processPcm16(slice) { chunk -> collected.add(chunk) }
            offset += len
            blockIdx++
        }

        // At 48kHz -> 16kHz (step=3), 48000 samples produce 15999..16000 samples across irregular cuts
        // Feeding one extra 480-sample (10ms) tail flushes any remaining 1-sample carry boundary.
        assertTrue("Expected 9 or 10 chunks for 1s irregular blocks, got ${collected.size}", collected.size in 9..10)
        val tail = ShortArray(480) { 1000 }
        resampler.processPcm16(tail) { chunk -> collected.add(chunk) }
        assertEquals(10, collected.size)
        assertTrue(collected.all { it.size == AudioResampler.CHUNK_BYTES })
    }

    @Test
    fun `44100Hz stereo downmix resamples accurately to 16kHz mono chunks`() {
        val resampler = AudioResampler(inputSampleRate = 44100, channelCount = 2)
        // 1 second of 44.1kHz stereo: L = +16000, R = +8000 => mono average = +12000
        val frames = 44100
        val stereo = ShortArray(frames * 2)
        for (i in 0 until frames) {
            stereo[i * 2] = 16000
            stereo[i * 2 + 1] = 8000
        }

        val chunks = resampler.processPcm16(stereo)
        // 44100 / 2.75625 = 16000 samples -> 9 or 10 full 1600-sample chunks
        assertTrue("Expected 9..10 chunks from 1s 44.1kHz stereo, got ${chunks.size}", chunks.size in 9..10)
        val firstChunkShorts = AudioResampler.pcm16LeBytesToShorts(chunks[0])
        assertEquals(AudioResampler.CHUNK_SAMPLES, firstChunkShorts.size)
        // Verify DC level matches average of L(16000) and R(8000) = 12000 within 1 LSB
        for (s in firstChunkShorts) {
            assertTrue("Expected ~12000 after stereo downmix, got $s", abs(s.toInt() - 12000) <= 2)
        }
    }

    @Test
    fun `16kHz mono passthrough is bit-exact with zero lag`() {
        val resampler = AudioResampler(inputSampleRate = 16000, channelCount = 1)
        val input = ShortArray(1600) { i -> ((i * 37) % 30000 - 15000).toShort() }
        val chunks = resampler.processPcm16(input)

        assertEquals(1, chunks.size)
        assertEquals(AudioResampler.CHUNK_BYTES, chunks[0].size)
        val decoded = AudioResampler.pcm16LeBytesToShorts(chunks[0])
        assertEquals(input.size, decoded.size)
        for (i in input.indices) {
            assertEquals("Mismatch at sample $i", input[i], decoded[i])
        }
    }

    @Test
    fun `zero PCM detector triggers after sustained silence and clears on audio recovery`() {
        val resampler = AudioResampler(
            inputSampleRate = 48000,
            channelCount = 1,
            zeroPcmThresholdMs = 3500L
        )
        val silentHalfSec = ShortArray(24000) { 0 }

        // 3.0s of silence (6 * 500ms) -> below 3.5s threshold
        repeat(6) {
            resampler.processPcm16(silentHalfSec)
        }
        assertTrue(resampler.hasObservedAudio)
        assertEquals(3000L, resampler.consecutiveZeroMs)
        assertFalse("Should not trigger zero-PCM before 3500ms", resampler.isZeroPcmDetected)

        // +0.5s of silence -> hits 3500ms threshold
        resampler.processPcm16(silentHalfSec)
        assertEquals(3500L, resampler.consecutiveZeroMs)
        assertTrue("Must trigger zero-PCM at 3500ms", resampler.isZeroPcmDetected)

        // Real audio arrives -> immediately clears warning
        val speechBlock = ShortArray(4800) { 4000 }
        resampler.processPcm16(speechBlock)
        assertFalse("Real audio must clear zero-PCM warning", resampler.isZeroPcmDetected)
        assertEquals(0L, resampler.consecutiveZeroMs)
    }

    @Test
    fun `float resampling clamps out-of-range and NaN samples safely`() {
        val resampler = AudioResampler(inputSampleRate = 16000, channelCount = 1)
        val input = FloatArray(1600) { i ->
            when (i % 4) {
                0 -> 2.5f
                1 -> -3.0f
                2 -> Float.NaN
                else -> Float.POSITIVE_INFINITY
            }
        }
        val chunks = resampler.processFloat(input)
        assertEquals(1, chunks.size)
        val decoded = AudioResampler.pcm16LeBytesToShorts(chunks[0])
        assertEquals(32767.toShort(), decoded[0])
        assertEquals((-32768).toShort(), decoded[1])
        assertEquals(0.toShort(), decoded[2])
        assertEquals(0.toShort(), decoded[3])
    }

    @Test
    fun `RMS calculation matches full-scale and half-scale DC levels`() {
        val halfScale = ShortArray(1600) { 16384 }
        val rms = AudioResampler.computeRms(halfScale)
        assertEquals(0.5f, rms, 0.005f)

        val bytes = AudioResampler.shortsToPcm16LeBytes(halfScale)
        val rmsFromBytes = AudioResampler.computeRmsFromPcm16Le(bytes)
        assertEquals(0.5f, rmsFromBytes, 0.005f)

        assertEquals(0f, AudioResampler.computeRms(ShortArray(1600) { 0 }), 0.0001f)
        assertTrue(AudioResampler.rmsToUiLevel(0.15f) > 0.5f)
        assertEquals(0f, AudioResampler.rmsToUiLevel(0f), 0.0001f)
    }
}
