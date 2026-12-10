package com.foton.assistant.overlay

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Входные данные голоса; пишутся из потока микрофона, читаются при отрисовке кадра. */
class OrbVoiceInput {
    @Volatile var level: Float = 0f
    @Volatile var pitchHz: Float = 0f
    @Volatile var speaking: Boolean = false
}

/**
 * Пиксельный круг 32×32 на холсте [GRID]×[GRID] (запас по краям под разлёт пикселей).
 * Рисует в [pixels] (ARGB), масштабирование без сглаживания делает View.
 *
 * Состояния: появление (пиксели собираются), волна (слушает/говорит),
 * «думает» (квадраты меняются местами и вращаются), возврат в волну, исчезновение (пиксели рассыпаются).
 * Шаг анимации — кадр ~80 мс (12–13 к/с): ступенчатость — часть стиля.
 */
class PixelOrbRenderer(private val random: Random = Random.Default) {

    enum class Mode { HIDDEN, APPEARING, LIVE, THINKING, RETURNING, DISAPPEARING }

    val pixels = IntArray(GRID * GRID)
    val voice = OrbVoiceInput()

    var mode = Mode.HIDDEN
        private set

    private val cx = GRID / 2f
    private val cy = GRID / 2f
    private val inside = BooleanArray(GRID * GRID)
    private val outline = BooleanArray(GRID * GRID)
    private val insideIdx: IntArray

    // Палитра.
    private var paletteIdx = 0
    private var paletteTarget = 0
    private var paletteTick = 0

    // Волна.
    private var phase1 = 0f
    private var phase2 = 1.7f
    private var amp = 1.2f
    private var crests = 1.5f
    private val work = IntArray(GRID * GRID)

    // Появление / исчезновение.
    private var frame = 0
    private var particlesX = FloatArray(0)
    private var particlesY = FloatArray(0)
    private var particlesVX = FloatArray(0)
    private var particlesVY = FloatArray(0)
    private var particlesDelay = IntArray(0)
    private var particlesColor = IntArray(0)
    private var particlesTarget = IntArray(0)
    private var particleCount = 0
    private var onHidden: (() -> Unit)? = null
    private var pendingThinking = false

    // «Думает»: блоки 4×4.
    private val blockHomeX = IntArray(MAX_BLOCKS)
    private val blockHomeY = IntArray(MAX_BLOCKS)
    private val blockColor = IntArray(MAX_BLOCKS)
    private val blockSlot = IntArray(MAX_BLOCKS)
    private val blockFromX = FloatArray(MAX_BLOCKS)
    private val blockFromY = FloatArray(MAX_BLOCKS)
    private val blockCurX = FloatArray(MAX_BLOCKS)
    private val blockCurY = FloatArray(MAX_BLOCKS)
    private val blockSwapT = IntArray(MAX_BLOCKS) // кадров до конца перелёта, 0 — на месте
    private var blockCount = 0
    private var angle = 0f
    private var returnAngle = 0f

    init {
        val r = RADIUS
        val list = ArrayList<Int>()
        for (y in 0 until GRID) for (x in 0 until GRID) {
            val d = hypot(x + 0.5f - cx, y + 0.5f - cy)
            if (d <= r) {
                inside[y * GRID + x] = true
                list += y * GRID + x
            }
        }
        for (i in list) {
            val x = i % GRID
            val y = i / GRID
            val edge = !isInside(x - 1, y) || !isInside(x + 1, y) || !isInside(x, y - 1) || !isInside(x, y + 1)
            if (edge) outline[i] = true
        }
        insideIdx = list.toIntArray()
    }

    private fun isInside(x: Int, y: Int) = x in 0 until GRID && y in 0 until GRID && inside[y * GRID + x]

    private val palette: IntArray get() = OrbPalette.RAMP[paletteIdx]

    // ---------- Управление ----------

    fun show() {
        onHidden = null
        pendingThinking = false
        paletteIdx = 0
        paletteTarget = 0
        amp = 1.2f
        crests = 1.5f
        frame = 0
        renderWave(work)
        // Каждый пиксель круга стартует из случайной точки холста.
        val n = insideIdx.size
        allocParticles(n)
        for (k in 0 until n) {
            val i = insideIdx[k]
            particlesTarget[k] = i
            particlesX[k] = random.nextFloat() * GRID
            particlesY[k] = random.nextFloat() * GRID
            particlesDelay[k] = random.nextInt(APPEAR_SPREAD + 1)
        }
        particleCount = n
        mode = Mode.APPEARING
    }

    fun hide(onDone: () -> Unit) {
        if (mode == Mode.HIDDEN) { onDone(); return }
        if (mode == Mode.DISAPPEARING) { onHidden = onDone; return }
        onHidden = onDone
        pendingThinking = false
        // Рассыпаем то, что сейчас на экране: нижние ряды первыми.
        var n = 0
        for (i in pixels.indices) if (pixels[i] != 0) n++
        allocParticles(n)
        var k = 0
        for (i in pixels.indices) {
            val c = pixels[i]
            if (c == 0) continue
            val x = i % GRID
            val y = i / GRID
            particlesX[k] = x.toFloat()
            particlesY[k] = y.toFloat()
            particlesVX[k] = (random.nextFloat() - 0.5f) * 0.9f
            particlesVY[k] = -random.nextFloat() * 0.8f
            particlesColor[k] = c
            particlesDelay[k] = ((GRID - y) * 4 / GRID) + random.nextInt(3)
            k++
        }
        particleCount = n
        frame = 0
        mode = Mode.DISAPPEARING
    }

    fun setThinking(thinking: Boolean) {
        when {
            thinking && mode == Mode.LIVE -> startThinking()
            thinking && mode == Mode.RETURNING -> { mode = Mode.THINKING }
            thinking && mode == Mode.APPEARING -> pendingThinking = true
            !thinking && mode == Mode.THINKING -> startReturn()
            !thinking && mode == Mode.APPEARING -> pendingThinking = false
        }
    }

    // ---------- Кадр ----------

    /** Один шаг анимации. @param dtSec время с прошлого кадра. */
    fun step(dtSec: Float) {
        frame++
        when (mode) {
            Mode.HIDDEN -> pixels.fill(0)
            Mode.APPEARING -> stepAppear(dtSec)
            Mode.LIVE -> {
                stepPalette()
                stepWave(dtSec)
                renderWave(pixels)
            }
            Mode.THINKING -> stepThinking(dtSec)
            Mode.RETURNING -> stepReturn()
            Mode.DISAPPEARING -> stepDisappear()
        }
    }

    // ---------- Волна ----------

    private fun stepPalette() {
        paletteTarget = if (voice.speaking) OrbPalette.STEPS - 1 else 0
        // Одна ступень палитры за кадр: плавно, но без градиента.
        if (paletteIdx != paletteTarget) {
            paletteIdx += if (paletteTarget > paletteIdx) 1 else -1
        }
        paletteTick++
    }

    private fun stepWave(dt: Float) {
        val speaking = voice.speaking
        val level = voice.level
        val pitch = voice.pitchHz
        val targetAmp: Float
        val targetCrests: Float
        val speed: Float
        if (speaking) {
            targetAmp = 2f + 6.5f * level
            targetCrests = if (pitch > 0f) 1.5f + ((pitch.coerceIn(80f, 320f) - 80f) / 240f) * 2f else 2.2f
            speed = 5f + 5f * level
        } else {
            targetAmp = 1.2f + 2f * level
            targetCrests = 1.5f
            speed = 1.6f
        }
        amp += (targetAmp - amp) * 0.45f
        crests += (targetCrests - crests) * 0.25f
        phase1 = (phase1 + speed * dt) % TWO_PI
        phase2 = (phase2 + speed * 0.65f * dt) % TWO_PI
    }

    private fun renderWave(out: IntArray) {
        val p = palette
        val k = TWO_PI * crests / (RADIUS * 2f)
        val base = cy + 1.5f
        out.fill(0)
        for (x in 0 until GRID) {
            val fx = x + 0.5f
            val yBack = (base - 1.5f - amp * 0.6f * sin(k * 0.8f * fx + phase2)).roundToInt()
            val yFront = (base + 0.5f - amp * sin(k * fx + phase1)).roundToInt()
            for (y in 0 until GRID) {
                val i = y * GRID + x
                if (!inside[i]) continue
                out[i] = when {
                    outline[i] -> p[OrbPalette.OUTLINE]
                    y < yBack && y < yFront -> p[OrbPalette.BG]
                    y == yFront -> p[OrbPalette.CREST]
                    y < yFront -> p[OrbPalette.BACK]
                    else -> p[OrbPalette.FRONT]
                }
            }
        }
        // Блик пиксельной сферы.
        for ((hx, hy) in HIGHLIGHT) {
            val i = (cy.toInt() + hy) * GRID + (cx.toInt() + hx)
            if (inside[i] && !outline[i] && out[i] == p[OrbPalette.BG]) out[i] = p[OrbPalette.BACK]
        }
    }

    // ---------- Появление ----------

    private fun stepAppear(dt: Float) {
        stepWave(dt)
        renderWave(work)
        pixels.fill(0)
        var done = true
        for (k in 0 until particleCount) {
            val t = ((frame - particlesDelay[k]).toFloat() / APPEAR_FLIGHT).coerceAtMost(1f)
            if (t < 0f) { done = false; continue }
            if (t < 1f) done = false
            val e = 1f - (1f - t) * (1f - t) * (1f - t)
            val target = particlesTarget[k]
            val tx = (target % GRID).toFloat()
            val ty = (target / GRID).toFloat()
            val x = (particlesX[k] + (tx - particlesX[k]) * e).roundToInt()
            val y = (particlesY[k] + (ty - particlesY[k]) * e).roundToInt()
            if (x in 0 until GRID && y in 0 until GRID) pixels[y * GRID + x] = work[target]
        }
        if (done) {
            System.arraycopy(work, 0, pixels, 0, pixels.size)
            mode = Mode.LIVE
            if (pendingThinking) {
                pendingThinking = false
                startThinking()
            }
        }
    }

    // ---------- Исчезновение ----------

    private fun stepDisappear() {
        pixels.fill(0)
        var alive = 0
        for (k in 0 until particleCount) {
            if (frame > particlesDelay[k]) {
                particlesVY[k] += GRAVITY
                particlesX[k] += particlesVX[k]
                particlesY[k] += particlesVY[k]
            }
            val x = particlesX[k].roundToInt()
            val y = particlesY[k].roundToInt()
            if (y >= GRID || x < 0 || x >= GRID) continue
            alive++
            if (y >= 0) pixels[y * GRID + x] = particlesColor[k]
        }
        if (alive == 0 || frame > 40) {
            pixels.fill(0)
            mode = Mode.HIDDEN
            val cb = onHidden
            onHidden = null
            cb?.invoke()
        }
    }

    // ---------- «Нейросеть работает» ----------

    private fun startThinking() {
        renderWave(work) // волна замирает: после возврата продолжится с того же места
        blockCount = 0
        val origin = (cx - RADIUS).toInt()
        val cells = (RADIUS * 2).toInt() / BLOCK
        for (by in 0 until cells) for (bx in 0 until cells) {
            val x0 = origin + bx * BLOCK
            val y0 = origin + by * BLOCK
            val bcx = x0 + BLOCK / 2f
            val bcy = y0 + BLOCK / 2f
            if (hypot(bcx - cx, bcy - cy) > RADIUS - 1.5f) continue
            val n = blockCount++
            blockHomeX[n] = x0
            blockHomeY[n] = y0
            blockColor[n] = dominantColor(x0, y0)
            blockSlot[n] = n
            blockCurX[n] = x0.toFloat()
            blockCurY[n] = y0.toFloat()
            blockSwapT[n] = 0
        }
        angle = 0f
        frame = 0
        mode = Mode.THINKING
    }

    private fun dominantColor(x0: Int, y0: Int): Int {
        var best = palette[OrbPalette.BG]
        var bestCount = 0
        for (yy in 0 until BLOCK) for (xx in 0 until BLOCK) {
            val i = (y0 + yy) * GRID + (x0 + xx)
            if (!inside[i] || outline[i]) continue
            val c = work[i]
            var count = 0
            for (y2 in 0 until BLOCK) for (x2 in 0 until BLOCK) {
                val j = (y0 + y2) * GRID + (x0 + x2)
                if (inside[j] && work[j] == c) count++
            }
            if (count > bestCount) { bestCount = count; best = c }
        }
        return best
    }

    private fun stepThinking(dt: Float) {
        angle = (angle + THINK_SPEED * dt) % TWO_PI
        // Каждые 2 кадра пара квадратов меняется местами.
        if (frame >= 2 && frame % 2 == 0 && blockCount > 2) {
            val a = random.nextInt(blockCount)
            val b = random.nextInt(blockCount)
            if (a != b && blockSwapT[a] == 0 && blockSwapT[b] == 0) {
                val sa = blockSlot[a]
                blockSlot[a] = blockSlot[b]
                blockSlot[b] = sa
                for (n in intArrayOf(a, b)) {
                    blockFromX[n] = blockCurX[n]
                    blockFromY[n] = blockCurY[n]
                    blockSwapT[n] = SWAP_FRAMES
                }
            }
        }
        for (n in 0 until blockCount) {
            val s = blockSlot[n]
            if (blockSwapT[n] > 0) {
                blockSwapT[n]--
                val t = 1f - blockSwapT[n] / SWAP_FRAMES.toFloat()
                blockCurX[n] = blockFromX[n] + (blockHomeX[s] - blockFromX[n]) * t
                blockCurY[n] = blockFromY[n] + (blockHomeY[s] - blockFromY[n]) * t
            } else {
                blockCurX[n] = blockHomeX[s].toFloat()
                blockCurY[n] = blockHomeY[s].toFloat()
            }
        }
        // Первые два кадра — целые блоки 4×4 (волна «рассыпается» на квадраты).
        val size = if (frame <= 2) BLOCK else BLOCK - 1
        val a = if (frame <= 2) 0f else angle
        renderBlocks(a, size)
    }

    private fun startReturn() {
        var a = angle % TWO_PI
        if (a > PI) a -= TWO_PI
        returnAngle = a
        for (n in 0 until blockCount) {
            blockFromX[n] = blockCurX[n]
            blockFromY[n] = blockCurY[n]
            blockSwapT[n] = 0
        }
        frame = 0
        mode = Mode.RETURNING
    }

    private fun stepReturn() {
        val t = (frame / RETURN_FRAMES.toFloat()).coerceAtMost(1f)
        val e = 1f - (1f - t) * (1f - t)
        for (n in 0 until blockCount) {
            blockCurX[n] = blockFromX[n] + (blockHomeX[n] - blockFromX[n]) * e
            blockCurY[n] = blockFromY[n] + (blockHomeY[n] - blockFromY[n]) * e
            blockSlot[n] = n
        }
        val size = if (t >= 1f) BLOCK else BLOCK - 1
        renderBlocks(returnAngle * (1f - e), size)
        if (frame >= RETURN_FRAMES + 2) {
            renderWave(pixels)
            mode = Mode.LIVE
        }
    }

    private fun renderBlocks(rot: Float, size: Int) {
        val p = palette
        pixels.fill(0)
        for (i in insideIdx) pixels[i] = if (outline[i]) p[OrbPalette.OUTLINE] else p[OrbPalette.BG]
        val c = cos(rot)
        val s = sin(rot)
        val half = size / 2f
        for (n in 0 until blockCount) {
            val bx = blockCurX[n] + BLOCK / 2f - cx
            val by = blockCurY[n] + BLOCK / 2f - cy
            val rx = cx + bx * c - by * s
            val ry = cy + bx * s + by * c
            val x0 = floor(rx - half + 0.5f).toInt()
            val y0 = floor(ry - half + 0.5f).toInt()
            val color = blockColor[n]
            for (yy in 0 until size) for (xx in 0 until size) {
                val x = x0 + xx
                val y = y0 + yy
                if (x !in 0 until GRID || y !in 0 until GRID) continue
                val i = y * GRID + x
                if (inside[i] && !outline[i]) pixels[i] = color
            }
        }
    }

    private fun allocParticles(n: Int) {
        if (particlesX.size < n) {
            particlesX = FloatArray(n); particlesY = FloatArray(n)
            particlesVX = FloatArray(n); particlesVY = FloatArray(n)
            particlesDelay = IntArray(n); particlesColor = IntArray(n); particlesTarget = IntArray(n)
        }
    }

    companion object {
        const val GRID = 36
        /** Диаметр круга в пикселях сетки. */
        const val DIAMETER = 32
        const val FRAME_MS = 80L

        private const val RADIUS = DIAMETER / 2f
        private const val TWO_PI = (2 * PI).toFloat()
        private const val BLOCK = 4
        private const val MAX_BLOCKS = 64
        private const val APPEAR_SPREAD = 4
        private const val APPEAR_FLIGHT = 6
        private const val GRAVITY = 0.9f
        private const val THINK_SPEED = 2.2f
        private const val SWAP_FRAMES = 4
        private const val RETURN_FRAMES = 6
        private val HIGHLIGHT = listOf(-9 to -10, -8 to -11, -7 to -11, -10 to -9)
    }
}
