package com.gipril.scanner

import android.content.Context

/** اختيارات الكاميرا: بتفضل محفوظة زي ما سبتها */
object Prefs {
    private fun p(c: Context) = c.applicationContext.getSharedPreferences("scanner", Context.MODE_PRIVATE)
    fun auto(c: Context) = p(c).getBoolean("auto", true)
    fun setAuto(c: Context, v: Boolean) { p(c).edit().putBoolean("auto", v).apply() }
    fun color(c: Context) = p(c).getBoolean("color", false)
    fun setColor(c: Context, v: Boolean) { p(c).edit().putBoolean("color", v).apply() }
}
