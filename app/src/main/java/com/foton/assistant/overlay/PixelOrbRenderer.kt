package com.foton.assistant.overlay

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Пиксельный шар: диаметр [DIAMETER] клеток на холсте [GRID]×[GRID] (запас под свечение).
 * Каждый кадр считается заново: освещённая сфера с дрейфующими полосами, оттенки — из ограниченной
 * палитры через упорядоченный дизеринг (Bayer 4×4), так мелкие пиксели дают ретро-текстуру без градиентов.
 *
 * Состояния: появление (шар проявляется от центра со вспышкой фронта), ожидание (синий, «дышит»),
 * ввод (каждая клавиша — кольцо от центра, цвет ступенями уходит в зелёный), «думает» (фиолетовая
 * спиральная галактика с ядром и кометами на орбитах), вспышка результата, исчезновение (как выключение
 * кинескопа: шар сплющивается в линию и гаснет в точку).
 */
class PixelOrbRenderer(private val random: Random = Random.Default) {

    enum class Mode { HIDDEN, APPEARING, LIVE, DISAPPEARING }

    val pixels = IntArray(GRID * GRID)

    var mode = Mode.HIDDEN
        private set

    private var time = 0f
    private var appearT = 0f
    private var vanishT = 0f
    private var onHidden: (() -> Unit)? = null

    // Мягкие уровни состояний 0..1.
    private var thinkTarget = false
    private var think = 0f
    private var typing = 0f
    private var sinceKey = 10f

    // Кольца от нажатий: радиус (в долях R) и сила.
    private val rippleR = FloatArray(MAX_RIPPLES)
    private val rippleS = FloatArray(MAX_RIPPLES)

    // Вспышка результата.
    private var flashT = -1f
    private var flashOk = true

    // Искры на освещённой стороне.
    private val sparkX = IntArray(MAX_SPARKS)
    private val sparkY = IntArray(MAX_SPARKS)
    private val sparkLife = FloatArray(MAX_SPARKS)
    private var sparkClock = 0f

    private val bayer = FloatArray(GRID * GRID) { i -> (BAYER4[(i / GRID % 4) * 4 + (i % GRID % 4)] + 0.5f) / 16f }
    private val noise = FloatArray(GRID * GRID) { i -> hash(i % GRID, i / GRID) }

    // ---------- Управление ----------

    fun show() {
        onHidden = null
        mode = Mode.APPEARING
        appearT = 0f
        typing = 0f
        sinceKey = 10f
        flashT = -1f
        rippleS.fill(0f)
        sparkLife.fill(0f)
        think = if (thinkTarget) 1f else 0f
    }

    fun hide(onDone: () -> Unit) {
        when (mode) {
            Mode.HIDDEN -> { onDone(); return }
            Mode.DISAPPEARING -> { onHidden = onDone; return }
            else -> Unit
        }
        onHidden = onDone
        mode = Mode.DISAPPEARING
        vanishT = 0f
    }

    fun setThinking(thinking: Boolean) {
        thinkTarget = thinking
    }

    /** Нажатие клавиши в поле ввода: кольцо от центра и сдвиг цвета к зелёному. */
    fun keystroke() {
        sinceKey = 0f
        typing = min(1f, typing + 0.35f)
        var slot = 0
        for (i in 1 until MAX_RIPPLES) if (rippleS[i] < rippleS[slot]) slot = i
        rippleR[slot] = 0.05f
        rippleS[slot] = 1f
    }

    /** Итог команды: зелёная волна (готово) или красное мерцание (ошибка). */
    fun flash(ok: Boolean) {
        flashOk = ok
        flashT = 0f
    }

    fun step(dtSec: Float) {
        val dt = dtSec.coerceIn(0.001f, 0.25f)
        time += dt
        when (mode) {
            Mode.HIDDEN -> {
                pixels.fill(0)
                return
            }
            Mode.APPEARING -> {
                appearT += dt
                if (appearT >= APPEAR_SEC) mode = Mode.LIVE
            }
            Mode.DISAPPEARING -> {
                vanishT += dt
                if (vanishT >= VANISH_SEC) {
                    mode = Mode.HIDDEN
                    pixels.fill(0)
                    val cb = onHidden
                    onHidden = null
                    cb?.invoke()
                    return
                }
            }
            Mode.LIVE -> Unit
        }
        updateState(dt)
        render()
    }

    // ---------- Состояние ----------

    private fun updateState(dt: Float) {
        think = approach(think, if (thinkTarget) 1f else 0f, dt * THINK_RATE)
        sinceKey += dt
        if (sinceKey > TYPING_HOLD) typing = approach(typing, 0f, dt * 1.6f)
        for (i in 0 until MAX_RIPPLES) {
            if (rippleS[i] <= 0f) continue
            rippleR[i] += dt * RIPPLE_SPEED
            rippleS[i] *= exp(-dt * 2.2f)
            if (rippleR[i] > 1.25f || rippleS[i] < 0.03f) rippleS[i] = 0f
        }
        if (flashT >= 0f) {
            flashT += dt
            if (flashT > FLASH_SEC) flashT = -1f
        }
        // Искры появляются только в спокойном режиме.
        for (i in 0 until MAX_SPARKS) if (sparkLife[i] > 0f) sparkLife[i] -= dt
        sparkClock += dt
        if (sparkClock > 0.22f) {
            sparkClock = 0f
            if (think < 0.5f && mode == Mode.LIVE) spawnSpark()
        }
    }

    private fun spawnSpark() {
        val slot = (0 until MAX_SPARKS).firstOrNull { sparkLife[it] <= 0f } ?: return
        // Точка на освещённой половине, ближе к краю.
        val a = (-PI * 0.95 + random.nextFloat() * PI * 0.8).toFloat()
        val r = 0.55f + random.nextFloat() * 0.38f
        sparkX[slot] = (C + cos(a) * r * R).toInt()
        sparkY[slot] = (C + sin(a) * r * R).toInt()
        sparkLife[slot] = SPARK_SEC
    }

    // ---------- Отрисовка ----------

    private fun render() {
        // Геометрия кадра: масштаб при появлении, сплющивание при исчезновении, тряска при ошибке.
        var sx = 1f
        var sy = 1f
        var boost = 0f
        var reveal = 2f
        var glowK = 1f
        when (mode) {
            Mode.APPEARING -> {
                val p = (appearT / APPEAR_SEC).coerceIn(0f, 1f)
                val s = easeOutBack(p).coerceAtLeast(0.15f)
                sx = s; sy = s
                reveal = p * 1.25f
                glowK = ((p - 0.6f) / 0.4f).coerceIn(0f, 1f)
            }
            Mode.DISAPPEARING -> {
                val q = (vanishT / VANISH_SEC).coerceIn(0f, 1f)
                val q1 = min(1f, q / 0.55f)
                val q2 = max(0f, (q - 0.55f) / 0.45f)
                sy = max(0.04f, 1f - q1 * q1)
                sx = max(0.035f, 1f - q2 * q2)
                boost = q1 * 0.9f
                glowK = 1f - q1
            }
            else -> Unit
        }
        val shake = if (flashT in 0f..0.3f && !flashOk) (if ((flashT * 40).toInt() % 2 == 0) 1 else -1) else 0

        val greenStep = (typing * OrbPalette.STEPS).roundToInt().coerceIn(0, OrbPalette.STEPS)
        val base = OrbPalette.BLUE_GREEN[greenStep]
        val breathe = 0.5f + 0.5f * sin(time * 1.8f)
        val glow = (0.28f + 0.1f * breathe + 0.22f * think + 0.2f * typing) * glowK
        val flashP = if (flashT >= 0f) flashT / FLASH_SEC else -1f
        val glowPal = if (think > 0.5f) OrbPalette.VIOLET else base
        val errorK = if (flashP >= 0f && !flashOk) (1f - flashP) else 0f
        val rot = time * 0.22f
        val cr = cos(rot)
        val sr = sin(rot)

        for (y in 0 until GRID) {
            for (x in 0 until GRID) {
                val i = y * GRID + x
                val fx = ((x - shake) + 0.5f - C) / R / sx
                val fy = (y + 0.5f - C) / R / sy
                val d2 = fx * fx + fy * fy
                val b = bayer[i]
                if (d2 > 1f) {
                    // Свечение вокруг: редкие точки дизеринга, тем реже, чем дальше.
                    val d = sqrt(d2)
                    val g = glow * (1f - (d - 1f) / GLOW_WIDTH)
                    pixels[i] = if (g > 0f && b < g * 0.38f && mode != Mode.DISAPPEARING) glowPal[4] else 0
                    continue
                }
                val d = sqrt(d2)
                if (d * 0.72f + noise[i] * 0.28f > reveal) {
                    pixels[i] = 0
                    continue
                }
                val z = sqrt(1f - d2)
                val lit = (fx * LX + fy * LY + z * LZ).coerceAtLeast(0f)

                // Спокойный шар: свет + медленно плывущие полосы + дыхание.
                val u = fx * cr + fy * sr
                val w = -fx * sr + fy * cr
                val band = 0.5f + 0.5f * sin(u * 4.4f + time * 1.1f + 1.4f * sin(w * 3.2f - time * 0.75f))
                var v = 0.05f + 0.54f * lit + 0.28f * band * z + 0.05f * breathe
                for (k in 0 until MAX_RIPPLES) {
                    val s = rippleS[k]
                    if (s <= 0f) continue
                    val e = (d - rippleR[k]) / 0.085f
                    v += 0.55f * s * exp(-e * e)
                }
                var pal = base

                // «Думает»: спираль из трёх рукавов вокруг яркого ядра; проявляется дизерингом.
                if (think > 0f && b < think) {
                    val th = atan2(fy, fx)
                    var arm = 0.5f + 0.5f * cos(3f * th + 5.2f * ln(d + 0.08f) - time * 4.6f)
                    arm = arm * arm * arm
                    val core = exp(-(d * d) / 0.055f) * (0.8f + 0.2f * sin(time * 9f))
                    v = 0.04f + 0.3f * lit + 0.62f * arm * (1f - 0.5f * d) + 0.9f * core
                    pal = OrbPalette.VIOLET
                }

                // Вспышка «готово»: яркое кольцо уходит к краю.
                if (flashP >= 0f && flashOk) {
                    val e = (d - flashP * 1.15f) / 0.12f
                    val ring = exp(-e * e) * (1f - flashP)
                    v += 0.9f * ring
                    if (ring > 0.25f && b < ring) pal = OrbPalette.GREEN
                }
                if (errorK > 0f && b < errorK) pal = OrbPalette.RED

                v += boost
                var idx = (v * 5.4f + (b - 0.5f) * 0.95f + 0.5f).toInt().coerceIn(1, 6)

                // Пиксельный контур: тёмная кромка и светлый край на освещённой стороне.
                val edge = (1f - d) * R * min(sx, sy)
                if (edge < 1f) idx = if (boost > 0.3f) 5 else 0
                else if (edge < 2.2f && fx * LX + fy * LY > 0.15f) idx = max(idx, 5)

                // Фронт проявления — самые светлые пиксели.
                if (reveal < 1.3f && d * 0.72f + noise[i] * 0.28f > reveal - 0.1f) idx = 6

                pixels[i] = pal[idx]
            }
        }
        drawSparks()
        if (think > 0.02f && mode != Mode.DISAPPEARING) drawComets()
    }

    private fun drawSparks() {
        if (mode != Mode.LIVE) return
        for (k in 0 until MAX_SPARKS) {
            val life = sparkLife[k]
            if (life <= 0f) continue
            val x = sparkX[k]
            val y = sparkY[k]
            val i = y * GRID + x
            if (x !in 0 until GRID || y !in 0 until GRID || pixels[i] == 0) continue
            val t = life / SPARK_SEC
            val pal = currentBase()
            pixels[i] = pal[if (t > 0.5f) 6 else 5]
            if (t > 0.55f) {
                plot(x + 1, y, pal[5]); plot(x - 1, y, pal[5]); plot(x, y + 1, pal[5]); plot(x, y - 1, pal[5])
            }
        }
    }

    /** Три кометы на наклонных орбитах; дальняя сторона орбиты тусклее — объём «атома». */
    private fun drawComets() {
        val pal = OrbPalette.VIOLET
        for (c in 0 until 3) {
            val radius = COMET_R[c]
            val speed = COMET_W[c]
            val tilt = COMET_TILT[c]
            val ct = cos(tilt)
            val st = sin(tilt)
            val head = COMET_PHASE[c] + time * speed
            for (j in TRAIL downTo 0) {
                val a = head - j * 0.032f * (if (speed > 0) 1f else -1f)
                val ox = cos(a) * radius
                val oy = sin(a) * radius * 0.5f
                val px = C + (ox * ct - oy * st) * R
                val py = C + (ox * st + oy * ct) * R
                val front = sin(a) > 0f
                val fade = 1f - j / TRAIL.toFloat()
                val shade = when {
                    j == 0 -> 6
                    fade > 0.6f -> if (front) 6 else 4
                    fade > 0.3f -> if (front) 5 else 3
                    else -> if (front) 4 else 2
                }
                val xi = px.toInt()
                val yi = py.toInt()
                val idx = yi * GRID + xi
                if (xi !in 0 until GRID || yi !in 0 until GRID || pixels[idx] == 0) continue
                if (bayer[idx] >= think) continue
                pixels[idx] = pal[shade]
                if (j == 0) {
                    plot(xi + 1, yi, pal[6]); plot(xi - 1, yi, pal[5]); plot(xi, yi + 1, pal[6]); plot(xi, yi - 1, pal[5])
                    plot(xi + 1, yi + 1, pal[5])
                } else if (fade > 0.45f) {
                    plot(xi + 1, yi, pal[shade - 1]); plot(xi, yi + 1, pal[shade - 1])
                }
            }
        }
    }

    private fun plot(x: Int, y: Int, color: Int) {
        if (x !in 0 until GRID || y !in 0 until GRID) return
        val i = y * GRID + x
        if (pixels[i] != 0) pixels[i] = color
    }

    private fun currentBase(): IntArray =
        OrbPalette.BLUE_GREEN[(typing * OrbPalette.STEPS).roundToInt().coerceIn(0, OrbPalette.STEPS)]

    private fun approach(v: Float, target: Float, delta: Float): Float =
        if (v < target) min(target, v + delta) else max(target, v - delta)

    private fun easeOutBack(t: Float): Float {
        val c1 = 1.70158f
        val c3 = c1 + 1f
        val k = t - 1f
        return 1f + c3 * k * k * k + c1 * k * k
    }

    private fun hash(x: Int, y: Int): Float {
        var h = x * 374761393 + y * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFF) / 65535f
    }

    companion object {
        /** Диаметр шара в клетках и холст с запасом под свечение. */
        const val DIAMETER = 64
        const val GRID = 80
        /** ~20 кадров/с. */
        const val FRAME_MS = 50L

        private const val R = DIAMETER / 2f
        private const val C = GRID / 2f
        private const val GLOW_WIDTH = 0.2f
        private const val APPEAR_SEC = 0.7f
        private const val VANISH_SEC = 0.5f
        private const val FLASH_SEC = 0.6f
        private const val THINK_RATE = 2.6f
        private const val TYPING_HOLD = 0.7f
        private const val RIPPLE_SPEED = 1.7f
        private const val MAX_RIPPLES = 6
        private const val MAX_SPARKS = 5
        private const val SPARK_SEC = 0.45f
        private const val TRAIL = 26

        private val LX: Float
        private val LY: Float
        private val LZ: Float

        init {
            val x = -0.5f
            val y = -0.62f
            val z = 0.6f
            val n = sqrt(x * x + y * y + z * z)
            LX = x / n; LY = y / n; LZ = z / n
        }

        private val COMET_R = floatArrayOf(0.5f, 0.72f, 0.88f)
        private val COMET_W = floatArrayOf(3.1f, -2.3f, 1.7f)
        private val COMET_TILT = floatArrayOf(0.5f, -0.75f, 1.4f)
        private val COMET_PHASE = floatArrayOf(0f, 2.1f, 4.2f)

        private val BAYER4 = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)
    }
}
