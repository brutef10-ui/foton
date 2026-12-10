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
        fun snap(n: Int, label: String, every: Int = 1) = repeat(n) { k ->
            r.step(dt)
            if (k % every == 0) { frames += r.pixels.copyOf(); labels += label }
        }

        r.show()
        snap(14, "appear")
        assertEquals(Mode.LIVE, r.mode)
        snap(20, "idle", every = 2)
        repeat(6) { r.keystroke(); snap(3, "typing") }
        snap(10, "typing-end", every = 2)
        r.setThinking(true)
        snap(30, "think", every = 2)
        r.setThinking(false)
        r.flash(true)
        snap(12, "ok")
        r.flash(false)
        snap(12, "error", every = 2)
        var hidden = false
        r.hide { hidden = true }
        var guard = 0
        while (!hidden && guard++ < 60) snap(1, "vanish")
        assertTrue(hidden)
        assertEquals(Mode.HIDDEN, r.mode)

        sheet(frames, 0xFF1B1D22.toInt(), "build/orb-sheet-dark.png")
        sheet(frames, 0xFFF2F2F2.toInt(), "build/orb-sheet.png")
        println("labels=${labels.distinct()} frames=${frames.size}")
    }

    private fun sheet(frames: List<IntArray>, bg: Int, path: String) {
        val g = PixelOrbRenderer.GRID
        val scale = 2
        val cols = 12
        val rows = (frames.size + cols - 1) / cols
        val w = cols * g * scale
        val h = rows * g * scale
        val img = IntArray(w * h) { bg }
        frames.forEachIndexed { k, px ->
            val ox = (k % cols) * g * scale
            val oy = (k / cols) * g * scale
            for (y in 0 until g) for (x in 0 until g) {
                val c = px[y * g + x]
                if (c == 0) continue
                for (yy in 0 until scale) for (xx in 0 until scale) img[(oy + y * scale + yy) * w + ox + x * scale + xx] = c
            }
        }
        File(path).writeBytes(png(img, w, h))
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
