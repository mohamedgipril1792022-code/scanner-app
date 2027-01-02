package com.gipril.scanner

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * نسخة 37: الصورة مهزوزة أو مش مركّزة؟
 * بنقيس حدة حروف الكلام في 8 اتجاهات وناخد أضعف اتجاه، لأن هزة الإيد بتمسح التفاصيل في اتجاه واحد بس.
 */
object Blur {
    /** أقل من كده = الكلام الصغير والأرقام صعب تتقري. أضعف صورة سليمة في الامتحان كانت 0.194 */
    const val LIMIT = 0.17

    /** null = مفيش كلام كفاية نحكم عليه (صفحة فاضية أو سطور بس) */
    fun score(bmp: Bitmap): Double? = scan(bmp, 45, .15)
        // نسخة 41: الهزة الجامدة بتبهّت الكلام لدرجة إنه ميتحسبش كلام، فكانت بتعدّي من غير تحذير: نعيد الفحص بحساسية أعلى
        ?: scan(bmp, 14, .03)?.takeIf { it < .13 }

    private fun scan(bmp: Bitmap, low: Int, flat: Double): Double? {
        val w = bmp.width; val h = bmp.height; val n = 160
        val cs = DoubleArray(8) { cos(it * Math.PI / 8) }; val sn = DoubleArray(8) { sin(it * Math.PI / 8) }
        val got = ArrayList<DoubleArray>(); val px = IntArray(n * n); val g = IntArray(n * n)
        var y = (h * .15).toInt()
        while (y + n <= (h * .85).toInt()) {
            var x = (w * .15).toInt()
            while (x + n <= (w * .85).toInt()) {
                bmp.getPixels(px, 0, n, x, y, n, n); x += n
                val hist = IntArray(256)
                for (i in px.indices) { val p = px[i]; val v = ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000; g[i] = v; hist[v]++ }
                fun pc(f: Double): Int { var c = 0; for (v in 0..255) { c += hist[v]; if (c >= f * n * n) return v }; return 255 }
                val c = pc(.97) - pc(.02)
                if (c < low) continue
                // حتة كلام فعلًا؟ الكلام بيقلب بين حبر وورق مرات كتير، وحرف الورقة أو الضل بيقلب مرة أو اتنين
                val mid = (pc(.97) + pc(.02)) / 2; var flips = 0
                for (j in 0 until n) for (i in 1 until n) if ((g[j * n + i] < mid) != (g[j * n + i - 1] < mid)) flips++
                if (flips < 3 * n) continue
                val hs = Array(8) { IntArray(512) }; var cnt = 0
                for (j in 1 until n - 1) for (i in 1 until n - 1) {
                    val o = j * n + i
                    val gx = (g[o - n + 1] + 2 * g[o + 1] + g[o + n + 1] - g[o - n - 1] - 2 * g[o - 1] - g[o + n - 1]) / 8.0
                    val gy = (g[o + n - 1] + 2 * g[o + n] + g[o + n + 1] - g[o - n - 1] - 2 * g[o - n] - g[o - n + 1]) / 8.0
                    cnt++
                    for (d in 0 until 8) hs[d][(abs(gx * cs[d] + gy * sn[d]) * 2).toInt().coerceAtMost(511)]++
                }
                val r = DoubleArray(8) { d -> var k = 0; var v = 0; while (v < 511) { k += hs[d][v]; if (k >= .98 * cnt) break; v++ }; (v + .5) / 2 / c }
                if (r.min() < flat * r.max()) continue       // سطور كراسة أو جدول من غير كلام
                got.add(r)
            }
            y += n
        }
        if (got.size < 3) return null
        return (0 until 8).minOf { d -> val s = got.map { it[d] }.sorted(); (s[(s.size - 1) / 2] + s[s.size / 2]) / 2 }
    }
}
