package com.skypin.flasher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Logo "√" Flashmate, bentuknya sama dengan icon aplikasi: garis V oranye,
 * garis atas yang memudar ke putih, dan garis pendek oranye di bawahnya.
 * Cahaya di sekelilingnya diatur lewat [glow] dan bisa dibuat berdenyut.
 */
class LogoMarkView(context: Context, private val glowColor: Int) : View(context) {

    private val density = resources.displayMetrics.density

    /** Ruang kosong kiri dan kanan (px) untuk cahaya. */
    val padX: Int = (PAD_X_DP * density).roundToInt()
    private val padY: Int = (PAD_Y_DP * density).roundToInt()

    /** Besar cahaya (px). Setiap perubahan langsung digambar ulang. */
    var glow: Float = 0f
        set(value) {
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        // Cahaya digambar di lapisan sendiri, supaya tidak terpotong saat berdenyut.
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            (MARK_W_DP * density).roundToInt() + 2 * padX,
            (MARK_H_DP * density).roundToInt() + 2 * padY
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val markW = MARK_W_DP * density
        val markH = MARK_H_DP * density
        // Seperti viewBox SVG (meet, di tengah): logo diperkecil agar pas tanpa gepeng.
        val scale = min(markW / VB_W, markH / VB_H)
        val offX = padX + (markW - VB_W * scale) / 2f
        val offY = padY + (markH - VB_H * scale) / 2f
        fun px(x: Float) = (x - VB_X) * scale + offX
        fun py(y: Float) = (y - VB_Y) * scale + offY

        if (glow > 0f) paint.setShadowLayer(glow, 0f, 0f, glowColor) else paint.clearShadowLayer()

        // Garis V oranye.
        paint.shader = null
        paint.color = COLOR_ORANGE
        paint.strokeWidth = 60.5f * scale
        canvas.drawPath(Path().apply {
            moveTo(px(367f), py(533.5f))
            lineTo(px(395.6f), py(533.5f))
            lineTo(px(446f), py(668f))
            lineTo(px(537f), py(410f))
        }, paint)

        // Garis atas: oranye di kiri, memudar ke putih di kanan.
        paint.shader = LinearGradient(px(537f), 0f, px(742f), 0f, COLOR_ORANGE, COLOR_WHITE, Shader.TileMode.CLAMP)
        paint.strokeWidth = 60.5f * scale
        canvas.drawPath(Path().apply {
            moveTo(px(537f), py(410f))
            lineTo(px(711.5f), py(410f))
        }, paint)

        // Garis pendek di bawah.
        paint.shader = LinearGradient(px(571f), 0f, px(674f), 0f, COLOR_DASH_START, COLOR_DASH_END, Shader.TileMode.CLAMP)
        paint.strokeWidth = 60f * scale
        canvas.drawPath(Path().apply {
            moveTo(px(571f), py(550f))
            lineTo(px(674f), py(550f))
        }, paint)
    }

    private companion object {
        const val MARK_W_DP = 23f
        const val MARK_H_DP = 18f
        const val PAD_X_DP = 14f
        const val PAD_Y_DP = 8f

        // Kotak asli logo (viewBox SVG): x, y, lebar, tinggi.
        const val VB_X = 335f
        const val VB_Y = 377f
        const val VB_W = 410f
        const val VB_H = 324f

        val COLOR_ORANGE: Int = Color.parseColor("#FF8733")
        val COLOR_WHITE: Int = Color.parseColor("#FFFFFF")
        val COLOR_DASH_START: Int = Color.parseColor("#FF9648")
        val COLOR_DASH_END: Int = Color.parseColor("#FFB06E")
    }
}
