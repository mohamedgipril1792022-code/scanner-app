package com.gipril.scanner

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

object Ui {
    fun ar(s: String): String {
        if (Lang.en) return s
        val d = "٠١٢٣٤٥٦٧٨٩"
        return s.map { if (it in '0'..'9') d[it - '0'] else it }.joinToString("")
    }

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    /** التاريخ بالشكل اللي المستخدم طلبه: ١٠_١٢_٢٠٢٦
     *  بنلفّه بعلامات عزل عشان الأرقام والشرطات ما يتقلبوش في نص عربي */
    fun dateText(s: String): String = "\u2066" + (if (Lang.en) s else ar(s.replace("-", "_"))) + "\u2069"

    fun dateAr(d: java.util.Date): String =
        "\u2066" + ar(java.text.SimpleDateFormat("dd_MM_yyyy", java.util.Locale.US).format(d)) + "\u2069"

    fun stampAr(d: java.util.Date): String =
        "\u2066" + ar(java.text.SimpleDateFormat(if (Lang.en) "dd-MM-yyyy  HH:mm" else "dd_MM_yyyy  HH:mm", java.util.Locale.US).format(d)) + "\u2069"

    fun versionLabel() = ar(tr("نسخة ${BuildConfig.VERSION_NO}", "Version ${BuildConfig.VERSION_NO}")) + " · " + dateText(BuildConfig.BUILD_DATE.substringBefore(" "))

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


    // ===== الشكل الجديد: فاتح ونضيف (نسخة 16) =====
    const val BG = 0xFFF4F6F9.toInt()
    const val CARD = 0xFFFFFFFF.toInt()
    const val CARD2 = 0xFFEEF2F7.toInt()
    const val STROKE = 0xFFE2E8F0.toInt()
    const val TEXT = 0xFF10233F.toInt()
    const val TEXT2 = 0xFF64748B.toInt()
    const val ACCENT = 0xFF22C55E.toInt()
    const val ACCENT_DARK = 0xFF15A34A.toInt()
    const val SOFT_GREEN = 0xFFE9FBF0.toInt()
    const val SOFT_BLUE = 0xFFE8F5FE.toInt()
    const val GREEN_TXT = 0xFF12803C.toInt()
    const val BLUE_TXT = 0xFF0B7FBF.toInt()

    /** كارت أبيض بحد رفيع وظل خفيف */
    fun card(ctx: Context, radius: Int = 20, shadow: Int = 3): GradientDrawable = round(ctx, CARD, radius, STROKE)

    fun round(ctx: Context, color: Int, radius: Int = 18, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(ctx, radius).toFloat()
            if (strokeColor != 0) setStroke(dp(ctx, 1), strokeColor)
        }

    fun label(ctx: Context, s: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            text = s
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
        }

    /** كارت قابل للضغط: أيقونة + عنوان + سطر صغير */
    fun tile(ctx: Context, title: String, sub: String = "", icon: String = "", bg: Int = CARD2,
             fg: Int = TEXT, radius: Int = 18, stroke: Boolean = false): LinearLayout {
        val d = { v: Int -> dp(ctx, v) }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = round(ctx, bg, radius, if (stroke) STROKE else 0)
            setPadding(d(12), d(12), d(12), d(12))
            isClickable = true
            isFocusable = true
            minimumHeight = d(56)
        }
        if (icon.isNotEmpty()) box.addView(label(ctx, icon, 20f, fg).apply { gravity = Gravity.CENTER })
        box.addView(label(ctx, title, 16f, fg, true).apply { gravity = Gravity.CENTER; setPadding(0, d(4), 0, 0) })
        if (sub.isNotEmpty()) box.addView(label(ctx, sub, 12f, TEXT2).apply { gravity = Gravity.CENTER; setPadding(0, d(2), 0, 0) })
        return box
    }

    /** عنصر في الشريط السفلي */
    fun navItem(ctx: Context, icon: String, title: String): LinearLayout {
        val d = { v: Int -> dp(ctx, v) }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            minimumHeight = d(56)
            setPadding(0, d(6), 0, d(6))
        }
        col.addView(label(ctx, icon, 18f, TEXT).apply { gravity = Gravity.CENTER })
        col.addView(label(ctx, title, 12f, TEXT2).apply { gravity = Gravity.CENTER; setPadding(0, d(3), 0, 0) })
        return col
    }

    /** زرار نصي مدوّر بحجم مريح للصباع */
    fun pill(ctx: Context, s: String, bg: Int, fg: Int = Color.WHITE, sizeSp: Float = 15f): TextView =
        TextView(ctx).apply {
            text = s
            textSize = sizeSp
            setTextColor(fg)
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            background = round(ctx, bg, 14)
            isClickable = true
            isFocusable = true
            minimumHeight = dp(ctx, 52)
            setPadding(dp(ctx, 8), dp(ctx, 14), dp(ctx, 8), dp(ctx, 14))
        }

    const val GREEN = 0xFF25A244.toInt()
    const val BLUE = 0xFF2AABEE.toInt()
    const val NAVY = 0xFF1F3A5F.toInt()
    const val GRAY = 0xFF6B7280.toInt()
    const val RED = 0xFFC62828.toInt()
}
