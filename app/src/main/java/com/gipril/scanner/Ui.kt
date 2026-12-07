package com.gipril.scanner

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout

object Ui {
    fun ar(s: String): String {
        val d = "٠١٢٣٤٥٦٧٨٩"
        return s.map { if (it in '0'..'9') d[it - '0'] else it }.joinToString("")
    }

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun versionLabel() = ar("نسخة ${BuildConfig.VERSION_NO} · ${BuildConfig.BUILD_DATE.substringBefore(" ")}")

    fun bigButton(ctx: Context, text: String, color: Int, sizeSp: Float = 18f): Button =
        Button(ctx).apply {
            this.text = text
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = sizeSp
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply { cornerRadius = dp(ctx, 14).toFloat(); setColor(color) }
            val p = dp(ctx, 12); setPadding(p, p, p, p)
            gravity = Gravity.CENTER
        }

    fun lp(w: Int, h: Int, weight: Float = 0f, margin: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { setMargins(margin, margin, margin, margin) }

    const val GREEN = 0xFF25A244.toInt()
    const val BLUE = 0xFF2AABEE.toInt()
    const val NAVY = 0xFF1F3A5F.toInt()
    const val GRAY = 0xFF6B7280.toInt()
    const val RED = 0xFFC62828.toInt()
}
