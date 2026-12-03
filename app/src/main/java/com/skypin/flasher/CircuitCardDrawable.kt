package com.skypin.flasher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import kotlin.math.sqrt

/**
 * Dekor sisi dalam kartu perangkat, sesuai mockup "Background Kartu Hidup" (opsi B) dengan sisi kanan varian 1:
 * pola papan sirkuit tipis yang memudar ke kiri, dan chip di sisi kanan dengan jalur oranye,
 * titik cahaya di ujung jalur, serta titik sinyal yang mengalir ke chip dan keluar dari chip.
 * Chip diukur dari tepi kanan dan tengah tinggi kartu.
 */
class CircuitCardDrawable(private val density: Float) : Drawable() {

    /** Titik sinyal yang bergerak di sepanjang satu jalur. */
    private class Mover(val route: FloatArray, val durationMs: Long, val delayMs: Long)

    private val gridPath = Path()
    private var nodePts = FloatArray(0)
    private var staticDots = FloatArray(0)
    private var bokehDots = FloatArray(0)
    private val tracePaths = ArrayList<Path>()
    private val movers = ArrayList<Mover>()
    private val clipPath = Path()
    private val chipRect = RectF()
    private val dieRect = RectF()
    private val tmp = FloatArray(2)
    private var cx = 0f
    private var cy = 0f

    // Pola papan: garis tipis dan titik di persimpangan
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    // Cahaya lembut di belakang chip
    private val backlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Jalur: cahaya tipis di bawah, garis tajam di atas
    private val traceGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dp(3.2f)
        alpha = 60
    }
    private val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dp(1.2f)
    }

    // Titik di ujung jalur, dengan cahaya tipis
    private val dotGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = PEACH
        alpha = 56
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = PEACH
    }
    private val bokehPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = PEACH
        alpha = 128
    }

    // Chip dan isinya
    private val chipGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        color = ORANGE
        alpha = 46
    }
    private val chipFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val chipStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.4f)
    }
    private val dieFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ORANGE
        alpha = 31
    }
    private val dieStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = ORANGE
        alpha = 153
    }

    // Titik sinyal yang mengalir
    private val moverGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = CORE
        alpha = 70
    }
    private val moverPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = CORE
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val l = bounds.left.toFloat()
        val t = bounds.top.toFloat()
        val r = bounds.right.toFloat()
        val b = bounds.bottom.toFloat()
        if (r <= l || b <= t) return

        // Pola dipotong mengikuti sudut kartu yang membulat (radius 22 dp, sama dengan isi kartu)
        clipPath.reset()
        clipPath.addRoundRect(l, t, r, b, dp(22f), dp(22f), Path.Direction.CW)

        // Pola papan: garis tipis tiap 22 dp, dengan titik di tengah setiap kotak 44 dp
        val step = dp(22f)
        gridPath.reset()
        var x = l
        while (x <= r) {
            gridPath.moveTo(x, t)
            gridPath.lineTo(x, b)
            x += step
        }
        var y = t
        while (y <= b) {
            gridPath.moveTo(l, y)
            gridPath.lineTo(r, y)
            y += step
        }
        // Pola memudar ke kiri, supaya tulisan di sisi kiri tetap jelas
        gridPaint.shader = LinearGradient(
            l, 0f, r, 0f,
            intArrayOf(
                Color.argb(0, 255, 105, 0),
                Color.argb(7, 255, 105, 0),
                Color.argb(23, 255, 105, 0),
                Color.argb(23, 255, 105, 0)
            ),
            FADE_STOPS,
            Shader.TileMode.CLAMP
        )
        val nodes = ArrayList<Float>()
        var ny = t + step
        while (ny < b) {
            var nx = l + step
            while (nx < r) {
                nodes.add(nx)
                nodes.add(ny)
                nx += step * 2f
            }
            ny += step * 2f
        }
        nodePts = nodes.toFloatArray()
        nodePaint.shader = LinearGradient(
            l, 0f, r, 0f,
            intArrayOf(
                Color.argb(0, 255, 179, 107),
                Color.argb(57, 255, 179, 107),
                Color.argb(191, 255, 179, 107),
                Color.argb(191, 255, 179, 107)
            ),
            FADE_STOPS,
            Shader.TileMode.CLAMP
        )

        // Chip di sisi kanan: 43 dp dari tepi kanan, tepat di tengah tinggi kartu
        cx = r - dp(43f)
        cy = t + (b - t) / 2f
        val half = dp(18f)
        chipRect.set(cx - half, cy - half, cx + half, cy + half)
        val die = dp(8f)
        dieRect.set(cx - die, cy - die, cx + die, cy + die)
        chipFillPaint.shader = LinearGradient(
            0f, cy - half, 0f, cy + half,
            CHIP_TOP, CHIP_BOTTOM,
            Shader.TileMode.CLAMP
        )
        chipStrokePaint.shader = LinearGradient(
            cx - half, cy - half, cx + half, cy + half,
            PEACH, ORANGE,
            Shader.TileMode.CLAMP
        )
        backlightPaint.shader = RadialGradient(
            cx, cy, dp(44f),
            intArrayOf(Color.argb(71, 255, 105, 0), Color.argb(0, 255, 105, 0)),
            null,
            Shader.TileMode.CLAMP
        )

        // Jalur memudar dari kiri ke chip, lalu menjadi peach di ujung kanan
        val traceShader = LinearGradient(
            cx - dp(82f), cy, cx + dp(36f), cy,
            intArrayOf(Color.argb(77, 255, 105, 0), PEACH),
            null,
            Shader.TileMode.CLAMP
        )
        traceGlowPaint.shader = traceShader
        tracePaint.shader = traceShader

        // Rute jalur dalam piksel: kiri, kanan, atas, dan bawah
        val routes = TRACE_OFFSETS.map { toPx(it) }
        tracePaths.clear()
        for (route in routes) tracePaths.add(pathOf(route))
        movers.clear()
        movers.add(Mover(routes[1], 2600L, 0L))
        movers.add(Mover(routes[4], 2400L, 1200L))
        movers.add(Mover(routes[6], 3200L, 600L))
        movers.add(Mover(routes[7], 3000L, 1800L))
        staticDots = toPx(DOT_OFFSETS)
        bokehDots = toPx(BOKEH_OFFSETS)
    }

    override fun draw(canvas: Canvas) {
        if (tracePaths.isEmpty()) return
        canvas.save()
        canvas.clipPath(clipPath)

        // Pola papan
        canvas.drawPath(gridPath, gridPaint)
        var i = 0
        while (i < nodePts.size) {
            canvas.drawCircle(nodePts[i], nodePts[i + 1], dp(1.8f), nodePaint)
            i += 2
        }

        // Cahaya lembut di belakang chip, lalu jalur
        canvas.drawCircle(cx, cy, dp(44f), backlightPaint)
        for (path in tracePaths) canvas.drawPath(path, traceGlowPaint)
        for (path in tracePaths) canvas.drawPath(path, tracePaint)

        // Titik di ujung jalur
        i = 0
        while (i < staticDots.size) {
            canvas.drawCircle(staticDots[i], staticDots[i + 1], dp(3.4f), dotGlowPaint)
            canvas.drawCircle(staticDots[i], staticDots[i + 1], dp(2f), dotPaint)
            i += 2
        }

        // Bintik cahaya kecil
        i = 0
        var k = 0
        while (i < bokehDots.size) {
            canvas.drawCircle(bokehDots[i], bokehDots[i + 1], dp(BOKEH_RADIUS[k]), bokehPaint)
            i += 2
            k++
        }

        // Chip: cahaya di tepinya, isi gelap, garis gradasi, dan bingkai dalam
        canvas.drawRoundRect(chipRect, dp(7f), dp(7f), chipGlowPaint)
        canvas.drawRoundRect(chipRect, dp(7f), dp(7f), chipFillPaint)
        canvas.drawRoundRect(chipRect, dp(7f), dp(7f), chipStrokePaint)
        canvas.drawRoundRect(dieRect, dp(3f), dp(3f), dieFillPaint)
        canvas.drawRoundRect(dieRect, dp(3f), dp(3f), dieStrokePaint)
        canvas.drawCircle(cx, cy, dp(2f), dotPaint)

        // Titik sinyal yang mengalir ke chip dan keluar dari chip
        val now = SystemClock.uptimeMillis()
        for (m in movers) {
            val phase = ((now - m.delayMs) % m.durationMs + m.durationMs) % m.durationMs
            pointAt(m.route, phase.toFloat() / m.durationMs.toFloat(), tmp)
            canvas.drawCircle(tmp[0], tmp[1], dp(3.2f), moverGlowPaint)
            canvas.drawCircle(tmp[0], tmp[1], dp(1.6f), moverPaint)
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        // Tidak dipakai: dekor ini mengatur warnanya sendiri
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        // Tidak dipakai
    }

    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun dp(v: Float): Float = v * density

    /** Ubah offset (dalam dp dari pusat chip, berpasangan x dan y) menjadi koordinat piksel. */
    private fun toPx(offsets: FloatArray): FloatArray {
        val out = FloatArray(offsets.size)
        var i = 0
        while (i < offsets.size) {
            out[i] = cx + dp(offsets[i])
            out[i + 1] = cy + dp(offsets[i + 1])
            i += 2
        }
        return out
    }

    private fun pathOf(points: FloatArray): Path {
        val path = Path()
        path.moveTo(points[0], points[1])
        var i = 2
        while (i < points.size) {
            path.lineTo(points[i], points[i + 1])
            i += 2
        }
        return path
    }

    private fun segmentLength(route: FloatArray, i: Int): Float {
        val dx = route[i + 2] - route[i]
        val dy = route[i + 3] - route[i + 1]
        return sqrt(dx * dx + dy * dy)
    }

    /** Mencari titik pada posisi [fraction] (0 sampai 1) di sepanjang rute, lalu menyimpannya di [out]. */
    private fun pointAt(route: FloatArray, fraction: Float, out: FloatArray) {
        var total = 0f
        var i = 0
        while (i + 2 < route.size) {
            total += segmentLength(route, i)
            i += 2
        }
        var distance = fraction.coerceIn(0f, 1f) * total
        i = 0
        while (i + 2 < route.size) {
            val length = segmentLength(route, i)
            if (distance <= length || i + 4 >= route.size) {
                val u = if (length > 0f) (distance / length).coerceIn(0f, 1f) else 0f
                out[0] = route[i] + (route[i + 2] - route[i]) * u
                out[1] = route[i + 1] + (route[i + 3] - route[i + 1]) * u
                return
            }
            distance -= length
            i += 2
        }
    }

    companion object {
        private val ORANGE: Int = Color.rgb(255, 105, 0)
        private val PEACH: Int = Color.rgb(255, 179, 107)
        private val CORE: Int = Color.rgb(255, 242, 230)
        private val CHIP_TOP: Int = Color.rgb(0x3A, 0x3F, 0x4B)
        private val CHIP_BOTTOM: Int = Color.rgb(0x1C, 0x20, 0x28)
        private val FADE_STOPS = floatArrayOf(0f, 0.4f, 0.75f, 1f)
        private val BOKEH_RADIUS = floatArrayOf(1.6f, 1.2f)

        // Rute jalur dalam dp dari pusat chip, berpasangan x dan y (sama seperti mockup)
        private val TRACE_OFFSETS: List<FloatArray> = listOf(
            floatArrayOf(-82f, -21f, -59f, -21f, -49f, -11f, -18f, -11f), // kiri atas
            floatArrayOf(-82f, 1f, -18f, 1f), // kiri tengah
            floatArrayOf(-82f, 21f, -59f, 21f, -49f, 11f, -18f, 11f), // kiri bawah
            floatArrayOf(18f, -11f, 24f, -11f, 30f, -17f, 36f, -17f), // kanan atas
            floatArrayOf(18f, 1f, 36f, 1f), // kanan tengah
            floatArrayOf(18f, 11f, 24f, 11f, 30f, 17f, 36f, 17f), // kanan bawah
            floatArrayOf(4f, -18f, 4f, -36f, -2f, -42f, -42f, -42f), // atas
            floatArrayOf(-8f, 18f, -8f, 30f, -14f, 36f, -42f, 36f) // bawah
        )
        private val DOT_OFFSETS = floatArrayOf(
            -82f, -21f, -82f, 1f, -82f, 21f,
            36f, -17f, 36f, 1f, 36f, 17f,
            -42f, -42f, -42f, 36f
        )
        private val BOKEH_OFFSETS = floatArrayOf(26f, -38f, -60f, 46f)
    }
}
