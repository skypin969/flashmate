package com.skypin.flasher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import kotlin.math.ceil

/**
 * Tulisan huruf kapital dengan jarak antarhuruf sendiri, [trackingEm] dalam satuan em.
 *
 * Tulisannya digambar langsung di sini, bukan lewat TextView, supaya posisi huruf pertama bisa dihitung
 * dari bentuk hurufnya: tepi kiri huruf pertama tepat di tepi kiri tampilan ini, dan tidak ada bagian yang terpotong.
 */
class TrackedLabel(
    context: Context,
    private val label: String,
    sizeSp: Float,
    trackingEm: Float,
    typeface: Typeface,
    color: Int
) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sizeSp, context.resources.displayMetrics)
        this.color = color
    }

    /** Jarak antarhuruf (px). */
    private val tracking: Float = trackingEm * paint.textSize

    /** Jarak kosong di kiri huruf pertama (px), dari bentuk huruf itu yang sebenarnya. */
    private val inkLeft: Float = if (label.isEmpty()) {
        0f
    } else {
        val path = Path()
        paint.getTextPath(label, 0, 1, 0f, 0f, path)
        val bounds = RectF()
        path.computeBounds(bounds, true)
        bounds.left
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fm = paint.fontMetrics
        val width = ceil(paint.measureText(label) + tracking * (label.length - 1).coerceAtLeast(0)).toInt()
        val height = ceil(fm.bottom - fm.top).toInt()
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val baseline = -paint.fontMetrics.top
        for (i in label.indices) {
            // Huruf ke-i: lebar huruf sebelumnya (termasuk kerning) ditambah jarak antarhuruf, lalu digeser ke kiri sebesar jarak kosong huruf pertama.
            val x = paint.measureText(label, 0, i + 1) - paint.measureText(label, i, i + 1) + i * tracking - inkLeft
            canvas.drawText(label, i, i + 1, x, baseline, paint)
        }
    }
}
