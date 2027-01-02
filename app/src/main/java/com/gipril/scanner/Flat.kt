package com.gipril.scanner

import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * نسخة 38: فرد الورقة بخطوط الجدول نفسها.
 * ورق الرول المدبّس بيتقوّس ناحية الدبوس، فالصفوف الأولى وآخر عمود بيطلعوا مايلين حتى لو باقي الصفحة مظبوط.
 * بنتتبّع كل خط مطبوع (أفقي ورأسي)، وندوّر على شبكة إزاحات ناعمة تخلّي كل خط مستقيم، ونطبّقها مرة واحدة على الصورة.
 */
object Flat {
    private const val GX = 28
    private const val GY = 28
    private const val N = GX * GY
    private const val LAM = 1.5
    private const val B = 2 * GX + 1            // عرض شريط المصفوفة (الباقي أصفار)

    /** نقط خط واحد: س وص بالتبادل */
    private class Curve(val x: DoubleArray, val y: DoubleArray) { val len get() = x.last() - x.first() }

    private fun ink(a: Mat): Mat {
        val m = Mat(); Imgproc.adaptiveThreshold(a, m, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 4.0); return m
    }

    private fun kern(n: Int, deg: Double): Mat {
        val t = Math.ceil(n * Math.tan(Math.toRadians(abs(deg)))).toInt() + 1
        val k = Mat.zeros(t, n, CvType.CV_8U)
        Imgproc.line(k, Point(0.0, if (deg >= 0) 0.0 else t - 1.0), Point(n - 1.0, if (deg >= 0) t - 1.0 else 0.0), Scalar(1.0), 1)
        return k
    }

    /** الخطوط القريبة من الأفقي، نقطة كل 8 بكسل */
    private fun curves(ink: Mat): List<Curve> {
        val w = ink.cols(); val h = ink.rows(); val step = 8
        val c = Mat(); val k5 = Mat.ones(1, 5, CvType.CV_8U); Imgproc.morphologyEx(ink, c, Imgproc.MORPH_CLOSE, k5); k5.release()
        val m = Mat.zeros(h, w, CvType.CV_8U); val t = Mat()
        for (d in doubleArrayOf(-18.0, -14.0, -10.0, -7.0, -4.0, -2.0, 0.0, 2.0, 4.0, 7.0, 10.0, 14.0, 18.0)) {
            val k = kern(23, d); Imgproc.morphologyEx(c, t, Imgproc.MORPH_OPEN, k); Core.bitwise_or(m, t, m); k.release()
        }
        c.release(); t.release()
        val lab = Mat(); val st = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(m, lab, st, cen, 8, CvType.CV_32S); m.release(); cen.release()
        val S = IntArray(n * 5); if (n > 0) st.get(0, 0, S); st.release()
        val L = IntArray(w * h); lab.get(0, 0, L); lab.release()
        val out = ArrayList<Curve>()
        for (i in 1 until n) {
            val x = S[i * 5]; val y = S[i * 5 + 1]; val cw = S[i * 5 + 2]; val ch = S[i * 5 + 3]
            if (cw < 26) continue
            var px = ArrayList<Double>(); var py = ArrayList<Double>()
            fun flush() {
                if (px.size > 3) out += Curve(px.toDoubleArray(), py.toDoubleArray())
                px = ArrayList(); py = ArrayList()
            }
            var q = step / 2; var miss = 0
            while (q < cw) {
                var best = Double.NaN; var r = y
                while (r < y + ch) {
                    if (L[r * w + x + q] != i) { r++; continue }
                    val a = r; while (r < y + ch && L[r * w + x + q] == i) r++
                    if (r - a > 7) continue                       // تقاطع مع كلام أو عمود
                    val v = (a + r - 1) / 2.0
                    if (best.isNaN() || (py.isNotEmpty() && abs(v - py.last()) < abs(best - py.last()))) best = v
                }
                if (!best.isNaN() && (py.isEmpty() || abs(best - py.last()) <= 3.5 + 3 * miss)) { px.add(x + q.toDouble()); py.add(best); miss = 0 }
                else if (++miss > 2) { flush(); miss = 0 }   // فجوة صغيرة عند تقاطع عمود: الخط بيكمّل
                q += step
            }
            flush()
        }
        return out
    }

    /** نسخة 39: سطور الكلام نفسها: أكتف صف حبر (خط الأساس) كل 20 بكسل. نسخة 40: السطر المايل أوي مابيترفضش */
    private fun textLines(ink0: Mat): List<Curve> {
        val w = ink0.cols(); val h = ink0.rows(); val m = Mat()
        Imgproc.morphologyEx(ink0, m, Imgproc.MORPH_CLOSE, Mat.ones(1, 21, CvType.CV_8U)); Imgproc.morphologyEx(m, m, Imgproc.MORPH_OPEN, Mat.ones(1, 15, CvType.CV_8U))
        val lab = Mat(); val st = Mat(); val cen = Mat(); val n = Imgproc.connectedComponentsWithStats(m, lab, st, cen, 8, CvType.CV_32S); m.release(); cen.release()
        val S = IntArray(n * 5); st.get(0, 0, S); st.release(); val L = IntArray(w * h); lab.get(0, 0, L); lab.release(); val I = ByteArray(w * h); ink0.get(0, 0, I)
        val out = ArrayList<Curve>()
        for (i in 1 until n) {
            val x = S[i * 5]; val y = S[i * 5 + 1]; val cw = S[i * 5 + 2]; val ch = S[i * 5 + 3]; if (cw < 130 || ch > 45 + 0.3 * cw || ch > 230 || ch < 6) continue
            val xs = ArrayList<Double>(); val ys = ArrayList<Double>(); var c = 0
            while (c <= cw - 40) {
                val p = IntArray(ch + 2); for (r in 0 until ch) for (q in x + c until x + c + 40) if (L[(y + r) * w + q] == i && I[(y + r) * w + q].toInt() != 0) p[r + 1]++
                var b = -1; var bv = 35; for (r in 1..ch) { val v = p[r - 1] + 2 * p[r] + p[r + 1]; if (v > bv) { bv = v; b = r - 1 } }
                if (b >= 0) { xs.add(x + c + 20.0); ys.add(y + b.toDouble()) }; c += 20
            }
            if (ys.size < 5) continue
            val z = DoubleArray(ys.size) { j -> val t = ys.subList(max(0, j - 1), min(ys.size, j + 2)).sorted(); t[t.size / 2] }
            out += Curve(xs.toDoubleArray(), z)
        }
        return out
    }

    /** أرقام الخانات: كل الأرقام نفس الطول، فلو ميل أولها من فوق زي ميلها من تحت يبقى ده ميل الورقة هنا */
    private fun numbers(ink0: Mat): List<Curve> {
        val w = ink0.cols(); val h = ink0.rows(); val k = Mat.ones(1, 7, CvType.CV_8U); val m = Mat(); Imgproc.morphologyEx(ink0, m, Imgproc.MORPH_CLOSE, k); k.release()
        val lab = Mat(); val st = Mat(); val cen = Mat(); val n = Imgproc.connectedComponentsWithStats(m, lab, st, cen, 8, CvType.CV_32S); m.release(); cen.release()
        val S = IntArray(n * 5); st.get(0, 0, S); st.release(); val L = IntArray(w * h); lab.get(0, 0, L); lab.release(); val out = ArrayList<Curve>()
        for (i in 1 until n) {
            val x = S[i * 5]; val y = S[i * 5 + 1]; val cw = S[i * 5 + 2]; val ch = S[i * 5 + 3]; if (cw !in 20..80 || ch !in 8..45) continue
            val t = DoubleArray(cw) { Double.NaN }; val b = DoubleArray(cw)
            for (c in 0 until cw) for (r in y until y + ch) if (L[r * w + x + c] == i) { if (t[c].isNaN()) t[c] = r.toDouble(); b[c] = r.toDouble() }
            if (t.any { it.isNaN() }) continue
            // أعلى وأوطى نقطة في كل حتة قد رقم
            val a = 9; val xs = (0..cw - a).map { it + a / 2.0 }; if (xs.size < 10) continue
            val up = xs.indices.map { j -> (j until j + a).minOf { t[it] } }; val dn = xs.indices.map { j -> (j until j + a).maxOf { b[it] } }
            fun fit(v: List<Double>): Pair<Double, Double> { val mx = xs.average(); val my = v.average(); val s = xs.indices.sumOf { (xs[it] - mx) * (v[it] - my) } / xs.sumOf { (it - mx) * (it - mx) }; return s to xs.indices.maxOf { abs(my + s * (xs[it] - mx) - v[it]) } }
            val (s1, e1) = fit(up); val (s2, e2) = fit(dn)
            if (e1 > 2.2 || e2 > 2.2 || abs(s1 - s2) > 0.06 || abs(s1) > 0.5) continue
            val s = (s1 + s2) / 2; val my = (up.average() + dn.average()) / 2
            out += Curve(DoubleArray(4) { x + cw * (it + .5) / 4 }, DoubleArray(4) { my + s * cw * ((it + .5) / 4 - .5) })
        }
        return out
    }

    /** متوسط ميل سطور الكلام المحلي بالدرجات. سالب = مفيش كلام كفاية */
    private fun tilt(T: List<Curve>, least: Int = 12): Double {
        var s = 0.0; var n = 0
        for (c in T) for (i in 0 until c.x.size - 4 step 2) { val v = ArrayList<Double>(); for (a in 0..2) for (b in a + 2..4) v += (c.y[i + b] - c.y[i + a]) / (c.x[i + b] - c.x[i + a]); v.sort()
            s += min(15.0, Math.toDegrees(Math.atan(abs(v[v.size / 2])))); n++ }
        return if (n < least) -1.0 else s / n
    }

    private fun ink15(a: Mat): Mat { val m = Mat(); Imgproc.adaptiveThreshold(a, m, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0); return m }

    /** ميل الكلام في صفحة كاملة (للمقارنة قبل وبعد أي تعديل) */
    fun tiltOf(g: Mat): Double {
        val a = Mat(); Imgproc.resize(g, a, Size(1000.0, Math.round(g.rows() * 1000.0 / g.cols()).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        // الورقة قليلة الكلام قياسها مش مضمون
        val m = ink15(a); a.release(); val t = tilt(textLines(m), 60); m.release(); return t
    }

    /** مصفوفة النعومة: الشبكة ماتتنيش إلا بقدر الحاجة */
    private val smooth: Array<DoubleArray> by lazy {
        val M = Array(N) { DoubleArray(N) }
        fun add(vararg z: Pair<Int, Double>) { for ((a, u) in z) for ((b, v) in z) M[a][b] += LAM * u * v }
        for (j in 0 until GY) for (i in 0 until GX) {
            val k = j * GX + i
            if (i in 1 until GX - 1) add(k - 1 to 1.0, k to -2.0, k + 1 to 1.0)
            if (j in 1 until GY - 1) add(k - GX to 1.0, k to -2.0, k + GX to 1.0)
            if (i < GX - 1 && j < GY - 1) add(k to 1.0, k + 1 to -1.0, k + GX to -1.0, k + GX + 1 to 1.0)
        }
        for (k in 0 until N) M[k][k] += 1e-3
        M
    }

    /** شبكة D بحيث (ص - D) ثابت على كل خط. null لو الحل مش منطقي */
    private fun solve(C: List<Curve>, w: Int, h: Int, text: List<Curve> = emptyList(), stiff: Double = 1.0, nums: List<Curve> = emptyList()): DoubleArray? {
        val idx = ArrayList<IntArray>(); val cf = ArrayList<DoubleArray>(); val tv = ArrayList<Double>()
        fun node(x: Double, y: Double, s: Double, I: IntArray, F: DoubleArray, o: Int) {
            val u = (x / w * (GX - 1)).coerceIn(0.0, GX - 1 - 1e-6); val v = (y / h * (GY - 1)).coerceIn(0.0, GY - 1 - 1e-6)
            val i = u.toInt(); val j = v.toInt(); val a = u - i; val b = v - j
            I[o] = j * GX + i; I[o + 1] = j * GX + i + 1; I[o + 2] = (j + 1) * GX + i; I[o + 3] = (j + 1) * GX + i + 1
            F[o] = s * (1 - a) * (1 - b); F[o + 1] = s * a * (1 - b); F[o + 2] = s * (1 - a) * b; F[o + 3] = s * a * b
        }
        for (c in C) for (g in intArrayOf(3, 12)) {
            var i = 0
            while (i + g < c.x.size) {
                val I = IntArray(8); val F = DoubleArray(8)
                node(c.x[i], c.y[i], 1.0, I, F, 0); node(c.x[i + g], c.y[i + g], -1.0, I, F, 4)
                idx += I; cf += F; tv += c.y[i] - c.y[i + g]; i += 2
            }
        }
        for (c in text) for (g in intArrayOf(4, 12)) for (i in 0 until c.x.size - g) {
            val I = IntArray(8); val F = DoubleArray(8); node(c.x[i], c.y[i], 1.0, I, F, 0); node(c.x[i + g], c.y[i + g], -1.0, I, F, 4)
            idx += I; cf += F; tv += c.y[i] - c.y[i + g]
        }
        // الرقم قصير فعيّنته واحدة: بنكبّر فرقه ووزنه عشان يبان جنب خطوط الجدول الطويلة
        for (c in nums) { val k = 4.0; val I = IntArray(8); val F = DoubleArray(8); node(c.x[0], c.y[0], k, I, F, 0); node(c.x[3], c.y[3], -k, I, F, 4); idx += I; cf += F; tv += k * (c.y[0] - c.y[3]) }
        val n = tv.size; if (n < 20) return null
        val W = DoubleArray(n) { 1.0 }; var D = DoubleArray(N)
        for (pass in 0 until 8) {
            val A = Array(N) { val r = smooth[it].copyOf(); if (stiff != 1.0) for (k in r.indices) r[k] *= stiff; r }; val b = DoubleArray(N)
            for (r in 0 until n) { val I = idx[r]; val F = cf[r]; val ww = W[r]
                for (p in 0 until 8) { val k = ww * F[p]; b[I[p]] += k * tv[r]; val row = A[I[p]]; for (q in 0 until 8) row[I[q]] += k * F[q] } }
            D = chol(A, b) ?: return null
            // الشواذ بتتستبعد بالتدريج: الركن المتني ميله كبير في الأول ومايصحش يتحسب غلطة
            val sg = max(1.0, 7.0 - 1.2 * pass)
            for (r in 0 until n) { var e = -tv[r]; for (p in 0 until 8) e += D[idx[r][p]] * cf[r][p]; W[r] = 1 / (1 + e * e / (sg * sg)) }
        }
        val s = D.sorted()[N / 2]; for (k in 0 until N) D[k] -= s
        // الفرد مايبقاش أكتر من المعقول ومايقلبش صف فوق صف
        val cy = h.toDouble() / (GY - 1)
        for (j in 0 until GY - 1) for (i in 0 until GX) if (abs(D[(j + 1) * GX + i] - D[j * GX + i]) > 0.45 * cy) return null
        if (D.any { abs(it) > 0.17 * h }) return null
        return D
    }

    private fun chol(A: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        for (j in 0 until N) {
            val aj = A[j]
            for (i in max(0, j - B) until j) { val ai = A[i]; var s = aj[i]; for (k in max(0, j - B) until i) s -= aj[k] * ai[k]; aj[i] = s / ai[i] }
            var s = aj[j]; for (k in max(0, j - B) until j) s -= aj[k] * aj[k]
            if (s <= 1e-12) return null
            aj[j] = Math.sqrt(s)
        }
        val x = b.copyOf()
        for (i in 0 until N) { var s = x[i]; val ai = A[i]; for (k in 0 until i) s -= ai[k] * x[k]; x[i] = s / ai[i] }
        for (i in N - 1 downTo 0) { var s = x[i]; for (k in i + 1 until N) s -= A[k][i] * x[k]; x[i] = s / A[i][i] }
        return x
    }

    private fun field(D: DoubleArray?, w: Int, h: Int): Mat {
        if (D == null) return Mat.zeros(h, w, CvType.CV_32F)
        val g = Mat(GY, GX, CvType.CV_32F); g.put(0, 0, FloatArray(N) { D[it].toFloat() })
        val mx = Mat(h, w, CvType.CV_32F); val my = Mat(h, w, CvType.CV_32F)
        val rx = FloatArray(w) { it * (GX - 1f) / (w - 1) }
        for (y in 0 until h) { mx.put(y, 0, rx); my.put(y, 0, FloatArray(w) { _ -> y * (GY - 1f) / (h - 1) }) }
        val o = Mat(); Imgproc.remap(g, o, mx, my, Imgproc.INTER_LINEAR); g.release(); mx.release(); my.release()
        return o
    }

    /** متوسط ميل الخطوط (بالدرجات) في كل حتة من الصفحة */
    private fun bend(C: List<Curve>): Double {
        var s = 0.0; var n = 0
        for (c in C) for (i in 0 until c.x.size - 3) { s += min(8.0, Math.toDegrees(Math.atan(abs(c.y[i + 3] - c.y[i]) / (c.x[i + 3] - c.x[i])))); n++ }
        return if (n == 0) 0.0 else s / n
    }

    /** بيرجّع (الحساب، الصورة) بعد الفرد، أو null لو مفيش خطوط جدول كفاية أو الصفحة مفرودة أصلًا */
    fun apply(g: Mat, look: Mat): Pair<Mat, Mat>? {
        val k = g.cols() / 1000.0
        val a = Mat(); Imgproc.resize(g, a, Size(1000.0, Math.round(g.rows() / k).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        val pad = 50; val s0 = Mat(); Core.copyMakeBorder(a, s0, pad, pad, pad, pad, Core.BORDER_CONSTANT, Scalar(255.0)); a.release()
        val w = s0.cols(); val h = s0.rows()
        val ix = Mat(h, w, CvType.CV_32F); val iy = Mat(h, w, CvType.CV_32F)
        val rx = FloatArray(w) { it.toFloat() }
        for (y in 0 until h) { ix.put(y, 0, rx); iy.put(y, 0, FloatArray(w) { _ -> y.toFloat() }) }
        var TX = ix.clone(); var TY = iy.clone(); var cur = s0.clone(); var did = false
        var b0 = 0.0; var table = false; var faint = false
        for (round in 0..3) {
            val m = ink(cur); val H = curves(m); val mt = Mat(); Core.transpose(m, mt); m.release(); val V = curves(mt); mt.release()
            val m15 = ink15(cur)
            val longH = H.filter { it.len >= 150 }; val longV = V.filter { it.len >= 150 }
            if (round == 0) {
                table = longV.size >= 1 && longH.size >= 5 && longH.sumOf { it.len } >= 2500
                // نسخة 41: جدول حبره باهت: خطوطه متقطعة، فبنجمع كل الحتت مع أرقام وكلام الخانات
                faint = !table && longV.size >= 3
                b0 = if (table) bend(H) + bend(V) else tilt(textLines(m15))
                if (!table && b0 < 0.6) { m15.release(); break }
            } else if (round == 3) { if (table && bend(H) + bend(V) > 0.9 * b0 || !table && tilt(textLines(m15)) > 0.88 * b0) did = false; m15.release(); break }
            val D: DoubleArray?; val E: DoubleArray?
            if (table) { D = solve(H, w, h, emptyList(), 1.0, numbers(m15)); E = if (longV.size >= 3) solve(V, h, w) else null }
            else if (faint) { D = solve(H.filter { it.len >= 50 }, w, h, textLines(m15), 1.5, numbers(m15)); E = solve(V.filter { it.len >= 50 }, h, w) }
            else { D = solve(longH, w, h, textLines(m15), 6.0); E = null }
            m15.release()
            if (D == null && E == null) break
            val d = field(D, w, h); val e0 = field(E, h, w); val e = Mat(); Core.transpose(e0, e); e0.release()
            var X = ix.clone(); var Y = iy.clone()
            for (z in 0 until 6) {
                val dd = Mat(); val ee = Mat()
                Imgproc.remap(d, dd, X, Y, Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE); Imgproc.remap(e, ee, X, Y, Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
                Core.add(ix, ee, X); Core.add(iy, dd, Y); dd.release(); ee.release()
            }
            d.release(); e.release()
            val nx = Mat(); val ny = Mat()
            Imgproc.remap(TX, nx, X, Y, Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE); Imgproc.remap(TY, ny, X, Y, Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
            X.release(); Y.release(); TX.release(); TY.release(); TX = nx; TY = ny; did = true
            cur.release(); cur = Mat(); Imgproc.remap(s0, cur, TX, TY, Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        }
        s0.release(); cur.release(); ix.release(); iy.release()
        if (!did) { TX.release(); TY.release(); return null }
        val full = Size(Math.round(w * k).toDouble(), Math.round(h * k).toDouble())
        // من مقاس الحساب لمقاس الصورة (مع مراعاة نص البكسل والهامش المضاف)
        for (t in listOf(TX, TY)) t.convertTo(t, -1, k, (0.5 - pad) * k - 0.5)
        val MX = Mat(); val MY = Mat(); Imgproc.resize(TX, MX, full, 0.0, 0.0, Imgproc.INTER_LINEAR); Imgproc.resize(TY, MY, full, 0.0, 0.0, Imgproc.INTER_LINEAR); TX.release(); TY.release()
        val og = Mat(); val ol = Mat()
        Imgproc.remap(g, og, MX, MY, Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0)); Imgproc.remap(look, ol, MX, MY, Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar.all(255.0))
        MX.release(); MY.release()
        return og to ol
    }

    /**
     * نسخة 41: ضل الطيّة عند الدبوس: شريط رمادي أو أسود مليان ومايل في ركن الصفحة، أو شريط أسود طويل على حرفها من اليمين أو الشمال.
     * شرط الشيل: مليان (مش خطوط كلام)، ومفيش كتابة بينه وبين الركن أو الحرف. والحبر الغامق اللي تحته ناحية الصفحة بيفضل.
     */
    fun shade(g: Mat, look: Mat) {
        val k = look.cols() / 1000.0
        val a = Mat(); Imgproc.resize(look, a, Size(1000.0, Math.round(look.rows() / k).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        if (a.channels() == 3) Imgproc.cvtColor(a, a, Imgproc.COLOR_BGR2GRAY)
        val w = a.cols(); val h = a.rows(); val G = ByteArray(w * h); a.get(0, 0, G)
        fun lum(i: Int) = G[i].toInt() and 255
        val kill = ByteArray(w * h); var any = false; val ends = ArrayList<IntArray>()   // طرف الطيّة اللي على حرف الورقة
        for (pass in 0..1) {
            val m = Mat(); Imgproc.threshold(a, m, 232.0, 255.0, Imgproc.THRESH_BINARY_INV)
            val o = Mat(); Imgproc.morphologyEx(m, o, Imgproc.MORPH_OPEN, Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, if (pass == 0) Size(7.0, 7.0) else Size(5.0, 5.0)))
            if (pass == 1) Imgproc.morphologyEx(o, o, Imgproc.MORPH_OPEN, Mat.ones(45, 3, CvType.CV_8U))
            else { val t = Mat(); Imgproc.morphologyEx(o, t, Imgproc.MORPH_OPEN, Mat.ones(70, 3, CvType.CV_8U)); Core.subtract(o, t, o); t.release() }   // الشريط الرأسي لوحده
            if (pass == 0) Imgproc.morphologyEx(o, o, Imgproc.MORPH_CLOSE, Mat.ones(5, 5, CvType.CV_8U))
            val lab = Mat(); val st = Mat(); val ce = Mat(); val n = Imgproc.connectedComponentsWithStats(o, lab, st, ce, 8, CvType.CV_32S)
            val L = IntArray(w * h); lab.get(0, 0, L); val s0 = IntArray(n * 5); st.get(0, 0, s0)
            m.release(); o.release(); lab.release(); st.release(); ce.release()
            for (c in 1 until n) {
                val x = s0[c * 5]; val y = s0[c * 5 + 1]; val cw = s0[c * 5 + 2]; val ch = s0[c * 5 + 3]; val ar = s0[c * 5 + 4]
                val right = x + cw / 2 > w / 2
                if (pass == 1) {
                    if (ch < 110 || cw > 60 || ar < 4 * ch || (if (right) w - x - cw else x) > 190) continue
                    // شريط مكمّل لطيّة الركن بس: البرواز المطبوع مابيبدأش من آخر الطيّة
                    if (ends.none { e -> (e[0] == 1) == right && (if (right) x + cw / 2 - e[1] else e[1] - x - cw / 2) in -12..25 && (if (e[3] == 1) abs(e[2] - (y + ch)) else abs(e[2] - y)) < 120 }) continue
                    var out = 0; for (j in y until y + ch) { if (right) for (i in x + cw + 3 until w) { if (lum(j * w + i) < 150) out++ } else for (i in 0 until x - 3) if (lum(j * w + i) < 150) out++ }
                    if (out > 60) continue
                    for (j in max(0, y - 8) until min(h, y + ch + 8)) for (i in max(0, x - 3) until min(w, x + cw + 3)) { kill[j * w + i] = -1 }; any = true
                    continue
                }
                if (ar < 350 || cw > 330 || ch > 420) continue
                val bottom = y + ch / 2 > h / 2
                if ((if (right) w - x - cw else x) > 230 || (if (bottom) h - y - ch else y) > 260) continue
                var sx = 0.0; var sy = 0.0; var xx = 0.0; var yy = 0.0; var xy = 0.0
                for (j in y until y + ch) for (i in x until x + cw) if (L[j * w + i] == c) { sx += i; sy += j; xx += i.toDouble() * i; yy += j.toDouble() * j; xy += i.toDouble() * j }
                val mx = sx / ar; val my = sy / ar; val vx = xx / ar - mx * mx; val vy = yy / ar - my * my; val v = xy / ar - mx * my
                val d = Math.sqrt((vx - vy) * (vx - vy) + 4 * v * v); val len = Math.sqrt(6 * (vx + vy + d)); val wid = Math.sqrt(max(0.0, 6 * (vx + vy - d)))
                if (len < 55 || len < 2.2 * wid || ar < .6 * len * wid) continue    // المليان بس، مش ركن برواز
                val th = 0.5 * Math.atan2(2 * v, vx - vy); val dg = abs(Math.toDegrees(th))
                // مايل، وميله بيقطع الركن ده بالذات
                if (dg < 18 || dg > 80 || (v > 0) != (right != bottom)) continue
                val ux = Math.cos(th); val uy = Math.sin(th); val cx = if (right) w - 1.0 else 0.0; val cy = if (bottom) h - 1.0 else 0.0
                val side = Math.signum(-(cx - mx) * uy + (cy - my) * ux)
                fun across(i: Int, j: Int) = (-(i - mx) * uy + (j - my) * ux) * side
                fun along(i: Int, j: Int) = abs((i - mx) * ux + (j - my) * uy)
                // كتابة بين الضل والركن: يبقى ده مش حرف الورقة
                var out = 0; val X = if (right) max(0, x - 20) until w else 0 until min(w, x + cw + 20); val Y = if (bottom) max(0, y - 20) until h else 0 until min(h, y + ch + 20)
                for (j in Y) for (i in X) if (L[j * w + i] != c && lum(j * w + i) < 140 && across(i, j) > wid / 2 + 4 && along(i, j) < len / 2) out++
                if (out > 40) continue
                var tone = 0.0; for (j in y until y + ch) for (i in x until x + cw) if (L[j * w + i] == c) tone += lum(j * w + i); val deep = if (tone / ar < 90) -.2 else .1
                ends.add(intArrayOf(if (right) 1 else 0, if (right) x + cw else x, if (bottom) y else y + ch, if (bottom) 1 else 0))
                for (j in Y) for (i in X) {
                    val q = j * w + i; val ac = across(i, j); if (along(i, j) > len / 2 + 14) continue
                    val near = (-4..4 step 2).any { b -> (-4..4 step 2).any { e -> val jj = j + b; val ii = i + e; jj in 0 until h && ii in 0 until w && L[jj * w + ii] == c } }
                    if (ac > wid / 2 + 2 || near && (ac > wid * deep || lum(q) > 95)) { kill[q] = -1; any = true }
                }
            }
            if (any) { val km = Mat(h, w, CvType.CV_8U); km.put(0, 0, kill); a.setTo(Scalar(255.0), km); km.release(); a.get(0, 0, G) } 
        }
        a.release(); if (!any) return
        val km = Mat(h, w, CvType.CV_8U); km.put(0, 0, kill); Imgproc.resize(km, km, look.size(), 0.0, 0.0, Imgproc.INTER_NEAREST)
        g.setTo(Scalar(255.0), km); look.setTo(Scalar.all(255.0), km); km.release()
    }

    /**
     * خط الطيّة عند الدبوس: خط واحد طويل ومستقيم ومايل في ركن الصفحة، ومفيش أي كتابة بينه وبين الركن.
     * [look] بيتعدّل في مكانه.
     */
    fun corner(g: Mat, look: Mat) {
        try { shade(g, look) } catch (_: Throwable) {}
        val k = g.cols() / 1000.0
        val a = Mat(); Imgproc.resize(g, a, Size(1000.0, Math.round(g.rows() / k).toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        val w = a.cols(); val h = a.rows(); val r = min(380, h / 2)
        val kill = Mat.zeros(h, w, CvType.CV_8U); var any = false
        for (right in listOf(true, false)) for (bottom in listOf(false, true)) {
            val x0 = if (right) w - r else 0; val y0 = if (bottom) h - r else 0
            val z = a.submat(Rect(x0, y0, r, r)); val m = Mat(); Imgproc.threshold(z, m, 235.0, 255.0, Imgproc.THRESH_BINARY_INV)
            val G = ByteArray(r * r); val cont = z.clone(); cont.get(0, 0, G); cont.release(); z.release()
            val o = Mat.zeros(r, r, CvType.CV_8U); val t = Mat()
            val neg = right == bottom                    // اتجاه الخط اللي بيقطع الركن ده
            for (deg in doubleArrayOf(28.0, 36.0, 44.0, 51.0, 57.0, 63.0, 69.0)) {
                val dx = 13 * Math.cos(Math.toRadians(deg)); val dy = 13 * Math.sin(Math.toRadians(deg))
                val kn = Mat.zeros(2 * Math.round(dy).toInt() + 1, 2 * Math.round(dx).toInt() + 1, CvType.CV_8U); val ex = kn.cols() - 1.0; val ey = kn.rows() - 1.0
                Imgproc.line(kn, Point(0.0, if (neg) ey else 0.0), Point(ex, if (neg) 0.0 else ey), Scalar(1.0), 1)
                Imgproc.morphologyEx(m, t, Imgproc.MORPH_OPEN, kn); Core.bitwise_or(o, t, o); kn.release()
            }
            Imgproc.dilate(o, t, Mat.ones(5, 5, CvType.CV_8U))
            val lab = Mat(); val n = Imgproc.connectedComponents(t, lab, 8, CvType.CV_32S); val L = IntArray(r * r); lab.get(0, 0, L); lab.release()
            val O = ByteArray(r * r); o.get(0, 0, O); o.release(); t.release(); m.release()
            for (c in 1 until n) {
                var ar = 0; var sx = 0.0; var sy = 0.0; var xx = 0.0; var yy = 0.0; var xy = 0.0
                for (q in L.indices) if (L[q] == c && O[q].toInt() != 0) { val i = (q % r).toDouble(); val j = (q / r).toDouble(); ar++; sx += i; sy += j; xx += i * i; yy += j * j; xy += i * j }
                if (ar < 20) continue
                val mx = sx / ar; val my = sy / ar; val vx = xx / ar - mx * mx; val vy = yy / ar - my * my; val v = xy / ar - mx * my
                val d = Math.sqrt((vx - vy) * (vx - vy) + 4 * v * v); val e1 = (vx + vy + d) / 2; val e2 = max(0.0, (vx + vy - d) / 2)
                val len = Math.sqrt(12 * e1)
                // الشرطة العادية بخط الإيد (/) ليها نفس اتجاه الركنين دول، فلازم الخط يبقى أطول
                if (len < (if (neg) 90 else 28) || e2 > 12 || e1 < 50 * e2) continue
                val th = 0.5 * Math.atan2(2 * v, vx - vy); val ux = Math.cos(th); val uy = Math.sin(th)
                val cx = if (right) r - 1.0 else 0.0; val cy = if (bottom) r - 1.0 else 0.0
                val side = Math.signum(-(cx - mx) * uy + (cy - my) * ux)
                fun across(i: Int, j: Int) = (-(i - mx) * uy + (j - my) * ux) * side
                // أي كتابة غامقة بين الخط والركن: يبقى ده مش حرف الورقة
                var dark = 0
                for (q in G.indices) if ((G[q].toInt() and 255) < 150 && across(q % r, q / r) > 5) dark++
                if (dark > 25) continue
                // الخط القصير ممكن يبقى حرف بخط الإيد: مانشيلوش إلا لو لوحده ومفيش كتابة جنبه
                if (len < 60 && G.indices.any { q -> L[q] != c && (G[q].toInt() and 255) < 190 && abs(across(q % r, q / r)) < 25 && abs((q % r - mx) * ux + (q / r - my) * uy) < len / 2 + 20 }) continue
                for (q in L.indices) {
                    val i = q % r; val j = q / r; val ac = across(i, j); val al = abs((i - mx) * ux + (j - my) * uy)
                    if (al > len / 2 + 10) continue
                    if ((L[q] == c && abs(ac) < 6 + 2 * Math.sqrt(e2)) || ac > 3) { kill.put(y0 + j, x0 + i, byteArrayOf(-1)); any = true }
                }
            }
        }
        a.release()
        if (any) {
            val f = Mat(); Imgproc.resize(kill, f, look.size(), 0.0, 0.0, Imgproc.INTER_NEAREST); look.setTo(Scalar.all(255.0), f); g.setTo(Scalar(255.0), f); f.release()
        }
        kill.release()
    }
}
