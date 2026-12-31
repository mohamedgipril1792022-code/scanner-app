package com.gipril.scanner

import android.content.Context
import android.view.View

/** نسخة 36: لغة البرنامج: عربي أو إنجليزي. الاختيار بيتحفظ على الموبايل، والأصل عربي */
object Lang {
    var en = false
        private set
    private fun p(c: Context) = c.applicationContext.getSharedPreferences("scanner", Context.MODE_PRIVATE)
    fun init(c: Context) { en = p(c).getString("lang", "ar") == "en" }
    fun toggle(c: Context) { en = !en; p(c).edit().putString("lang", if (en) "en" else "ar").apply() }
    val dir get() = if (en) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
}

/** نفس الجملة باللغتين */
fun tr(ar: String, en: String) = if (Lang.en) en else ar

/** عدد + كلمة إنجليزي: 1 page / 3 pages */
fun cnt(n: Int, word: String) = "$n $word" + if (n == 1) "" else "s"
