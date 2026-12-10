package com.foton.assistant

import com.foton.assistant.overlay.PixelOrbRenderer
import com.foton.assistant.overlay.PixelOrbRenderer.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.random.Random

/** Проходит все состояния круга и сохраняет раскадровку в build/orb-sheet.png для просмотра. */
class OrbRendererTest {
    private val dt = PixelOrbRenderer.FRAME_MS / 1000f

    @Test fun allStatesAndSheet() {
        val r = PixelOrbRenderer(Random(7))
        val frames = ArrayList<IntArray>()
        val labels = ArrayList<String>()
        fun snap(n: Int, label: String) = repeat(n) {
            r.step(dt); frames += r.pixels.copyOf(); labels += label
        }

        r.show()
        snap(12, "appear")
        assertEquals(Mode.LIVE, r.mode)
        snap(6, "idle")
        r.voice.speaking = true
        r.voice.level = 0.8f
        r.voice.pitchHz = 140f
        snap(6, "speak-low")
        r.voice.pitchHz = 300f
        r.voice.level = 1f
        snap(4, "speak-high")
        r.setThinking(true)
        assertEquals(Mode.THINKING, r.mode)
        snap(12, "think")
        r.setThinking(false)
        snap(10, "return")
        assertEquals(Mode.LIVE, r.mode)
        r.voice.speaking = false
        r.voice.level = 0f
        snap(6, "to-blue")
        var hidden = false
        r.hide { hidden = true }
        var guard = 0
        while (!hidden && guard++ < 60) snap(1, "vanish")
        assertTrue(hidden)
        assertEquals(Mode.HIDDEN, r.mode)

        // Раскадровка: 12 кадров в ряд, масштаб 4.
        val g = PixelOrbRenderer.GRID
        val scale = 4
        val cols = 12
        val rows = (frames.size + cols - 1) / cols
        val w = cols * g * scale
        val h = rows * g * scale
        val img = IntArray(w * h) { 0xFFF2F2F2.toInt() }
        frames.forEachIndexed { k, px ->
            val ox = (k % cols) * g * scale
            val oy = (k / cols) * g * scale
            for (y in 0 until g) for (x in 0 until g) {
                val c = px[y * g + x]
                if (c == 0) continue
                for (yy in 0 until scale) for (xx in 0 until scale) img[(oy + y * scale + yy) * w + ox + x * scale + xx] = c
            }
        }
        val out = File("build/orb-sheet.png")
        out.writeBytes(png(img, w, h))
        println("sheet: ${out.absolutePath} labels=${labels.distinct()}")
    }

    private fun png(argb: IntArray, w: Int, h: Int): ByteArray {
        val raw = ByteArrayOutputStream()
        DeflaterOutputStream(raw).use { z ->
            for (y in 0 until h) {
                z.write(0)
                for (x in 0 until w) {
                    val c = argb[y * w + x]
                    z.write(c shr 16 and 0xFF); z.write(c shr 8 and 0xFF); z.write(c and 0xFF)
                }
            }
        }
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        d.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        fun chunk(type: String, data: ByteArray) {
            d.writeInt(data.size)
            val td = type.toByteArray() + data
            d.write(td)
            val crc = CRC32(); crc.update(td); d.writeInt(crc.value.toInt())
        }
        val hdr = ByteArrayOutputStream()
        DataOutputStream(hdr).apply { writeInt(w); writeInt(h); write(8); write(2); write(0); write(0); write(0) }
        chunk("IHDR", hdr.toByteArray())
        chunk("IDAT", raw.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
}
