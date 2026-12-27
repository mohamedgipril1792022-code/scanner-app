package com.gipril.scanner

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** إطار حوالين الورقة فوق صورة الكاميرا */
class QuadView(ctx: Context) : View(ctx) {
    private var q: FloatArray? = null
    private var aspect = 0.75f
    private val d = ctx.resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 3 * d; style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val path = Path()

    /** aspect = عرض ÷ طول صورة الكاميرا (وهي معدولة) */
    fun set(quad: FloatArray?, aspect: Float, good: Boolean) {
        val o = q
        // تنعيم بسيط عشان الإطار مايترعشش
        q = if (quad != null && o != null && AutoShot.far(o, quad) < 0.12f) FloatArray(8) { o[it] + 0.5f * (quad[it] - o[it]) } else quad
        this.aspect = aspect
        line.color = if (good) 0xFF22C55E.toInt() else 0xFFF59E0B.toInt()
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val q = q ?: return
        // نفس مكان الصورة في PreviewView (FIT_CENTER)
        val w = minOf(width.toFloat(), height * aspect); val h = w / aspect
        val x0 = (width - w) / 2; val y0 = (height - h) / 2
        path.reset()
        for (i in 0 until 4) { val x = x0 + q[i * 2] * w; val y = y0 + q[i * 2 + 1] * h; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
        path.close(); c.drawPath(path, line)
    }
}
