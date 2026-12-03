package com.skypin.flasher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Logo "√" Flashmate, bentuknya sama dengan icon aplikasi: garis V, garis atas,
 * dan garis pendek di bawahnya. Semuanya oranye, sama seperti huruf F.
 *
 * [capPx] adalah tinggi huruf kapital tulisan di sebelahnya. Tinggi logo dibuat [LOGO_HEIGHT_FACTOR]
 * kali tinggi huruf itu (logo A di mockup, sekitar +1 dp), dan tepi bawah logo duduk di [baselineInView].
 * Ujung bawah tanda √ turun sedikit melewati garis dasar; ruangnya ada di padding bawah kotak ini.
 * Cahaya berdenyut lewat [glow] dan digambar di dalam kotak ini, jadi tidak terpotong.
 */
class LogoMarkView(context: Context, private val glowColor: Int, private val capPx: Float) : View(context) {

    private val density = resources.displayMetrics.density
    private val padXf = PAD_X_DP * density
    private val padYf = PAD_Y_DP * density

    /** Ruang kosong kiri dan kanan (px) untuk cahaya; dipakai sebagai margin negatif di MainActivity. */
    val padX: Int = padXf.roundToInt()

    /** Tinggi logo (px): sedikit lebih tinggi dari huruf kapital, sesuai logo A di mockup. */
    private val logoPx = capPx * LOGO_HEIGHT_FACTOR

    /** Garis dasar di dalam kotak ini (px): tepi bawah logo tepat di sini. */
    val baselineInView: Float
        get() = padYf + logoPx

    /** Skala dari kotak tampak logo (satuan asli) ke piksel; tinggi logo sama dengan [logoPx]. */
    private val scale = logoPx / VIS_H
    private val markW = VIS_W * scale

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
            ceil(markW + 2 * padXf).toInt(),
            ceil(logoPx + 2 * padYf).toInt()
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Kotak tampak logo (termasuk tebal garisnya) dipetakan ke area logo di dalam kotak ini.
        fun px(x: Float) = (x - VIS_X) * scale + padXf
        fun py(y: Float) = (y - VIS_Y) * scale + padYf

        if (glow > 0f) paint.setShadowLayer(glow, 0f, 0f, glowColor) else paint.clearShadowLayer()

        // Semua garis memakai warna oranye yang sama dengan huruf F, dari #FF6900 ke #FF720E.
        paint.shader = LinearGradient(px(VIS_X), 0f, px(VIS_X + VIS_W), 0f, COLOR_LOGO_START, COLOR_LOGO_END, Shader.TileMode.CLAMP)

        // Garis V.
        paint.strokeWidth = 60.5f * scale
        canvas.drawPath(Path().apply {
            moveTo(px(367f), py(533.5f))
            lineTo(px(395.6f), py(533.5f))
            lineTo(px(446f), py(TIP_BOTTOM))
            lineTo(px(537f), py(410f))
        }, paint)

        // Garis atas.
        paint.strokeWidth = 60.5f * scale
        canvas.drawPath(Path().apply {
            moveTo(px(537f), py(410f))
            lineTo(px(711.5f), py(410f))
        }, paint)

        // Garis pendek di bawah.
        paint.strokeWidth = 60f * scale
        canvas.drawPath(Path().apply {
            moveTo(px(571f), py(550f))
            lineTo(px(674f), py(550f))
        }, paint)
    }

    companion object {
        private const val PAD_X_DP = 10f
        private const val PAD_Y_DP = 8f

        /** Tinggi logo dibanding tinggi huruf kapital: 17,92 dp dibagi 16,92 dp di mockup (logo A). */
        private const val LOGO_HEIGHT_FACTOR = 1.059f

        /** Y ujung bawah V (satuan asli): 38 satuan di bawah garis dasar, sesuai tanda biru di mockup Revisi 3 (Opsi 2). Ruangnya ada di padding bawah kotak ini. */
        private const val TIP_BOTTOM = 706f

        // Kotak tampak logo dalam satuan asli, termasuk tebal garisnya: x, y, lebar, tinggi.
        private const val VIS_X = 336.75f
        private const val VIS_Y = 379.75f
        private const val VIS_W = 405f
        private const val VIS_H = 318.5f

        private val COLOR_LOGO_START: Int = Color.parseColor("#FF6900")
        private val COLOR_LOGO_END: Int = Color.parseColor("#FF720E")

        /** Tinggi huruf kapital (px) pada [paint], dihitung dari bentuk huruf F yang sebenarnya. */
        fun capHeightPx(paint: Paint): Float {
            val path = Path()
            paint.getTextPath("F", 0, 1, 0f, 0f, path)
            val bounds = RectF()
            path.computeBounds(bounds, true)
            return -bounds.top
        }
    }
}
