package com.foton.assistant

import com.foton.assistant.audio.UtteranceSegmenter
import com.foton.assistant.audio.VoiceAnalyzer
import com.foton.assistant.audio.Yin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class AudioTest {
    private val sr = 16_000

    private fun voice(hz: Float, n: Int, amp: Float = 0.3f, start: Int = 0) = FloatArray(n) { i ->
        val t = (start + i) / sr.toFloat()
        // Гармонический «голос»: основной тон + обертоны.
        (amp * (sin(2 * PI * hz * t) + 0.5 * sin(4 * PI * hz * t) + 0.25 * sin(6 * PI * hz * t)) / 1.75).toFloat()
    }

    private fun noise(n: Int, amp: Float = 0.002f, rnd: Random = Random(1)) = FloatArray(n) { (rnd.nextFloat() * 2 - 1) * amp }

    @Test fun yinFindsPitch() {
        for (hz in listOf(110f, 180f, 260f)) {
            val f = Yin(sr).detect(voice(hz, 1024))
            assertEquals(hz, f, hz * 0.03f)
        }
    }

    @Test fun yinRejectsNoise() {
        assertEquals(0f, Yin(sr).detect(noise(1024, 0.3f)), 0f)
    }

    @Test fun analyzerSpeakingWithHangover() {
        val a = VoiceAnalyzer(sr)
        val frame = a.frameSize
        repeat(50) { a.process(noise(frame)) } // 1 с тишины
        assertFalse(a.speaking)
        var pos = 0
        repeat(25) { a.process(voice(200f, frame, start = pos)); pos += frame }
        assertTrue(a.speaking)
        val v = a.process(voice(200f, frame, start = pos))
        assertTrue(v.level > 0.3f)
        assertEquals(200f, v.pitchHz, 15f)
        // 200 мс тишины — ещё «говорит» (задержка 300 мс), 400 мс — уже нет.
        repeat(10) { a.process(noise(frame)) }
        assertTrue(a.speaking)
        repeat(10) { a.process(noise(frame)) }
        assertFalse(a.speaking)
    }

    @Test fun segmenterCutsOneUtterance() {
        val out = ArrayList<FloatArray>()
        val a = VoiceAnalyzer(sr)
        val seg = UtteranceSegmenter(sr, endSilenceMs = 800) { out += it }
        val frame = a.frameSize
        fun feed(f: FloatArray) { a.process(f); seg.push(f, a.voicedNow) }
        repeat(50) { feed(noise(frame)) }
        var pos = 0
        repeat(50) { feed(voice(180f, frame, start = pos)); pos += frame } // 1 с речи
        repeat(60) { feed(noise(frame)) } // 1.2 с тишины
        assertEquals(1, out.size)
        val sec = out[0].size / sr.toFloat()
        assertTrue("длина $sec", sec in 1.2f..1.9f)
    }

    @Test fun segmenterDropsClicks() {
        val out = ArrayList<FloatArray>()
        val a = VoiceAnalyzer(sr)
        val seg = UtteranceSegmenter(sr) { out += it }
        val frame = a.frameSize
        fun feed(f: FloatArray) { a.process(f); seg.push(f, a.voicedNow) }
        repeat(50) { feed(noise(frame)) }
        repeat(3) { feed(voice(300f, frame, amp = 0.6f)) } // щелчок 60 мс
        repeat(60) { feed(noise(frame)) }
        assertEquals(0, out.size)
    }
}
