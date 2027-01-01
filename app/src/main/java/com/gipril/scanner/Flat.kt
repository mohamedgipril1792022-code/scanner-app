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
    private fun solve(C: List<Curve>, w: Int, h: Int): DoubleArray? {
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
        val n = tv.size; if (n < 20) return null
        val W = DoubleArray(n) { 1.0 }; var D = DoubleArray(N)
        for (pass in 0 until 8) {
            val A = Array(N) { smooth[it].copyOf() }; val b = DoubleArray(N)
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
        if (D.any { abs(it) > 0.12 * h }) return null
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
        var b0 = 0.0
        for (round in 0..3) {
            val m = ink(cur); val H = curves(m); val mt = Mat(); Core.transpose(m, mt); m.release(); val V = curves(mt); mt.release()
            val longH = H.filter { it.len >= 150 }; val longV = V.filter { it.len >= 150 }
            if (round == 0) {
                if (longH.size < 5 || longH.sumOf { it.len } < 2500) break
                b0 = bend(H) + bend(V)
            } else if (round == 3) { if (bend(H) + bend(V) > 0.9 * b0) did = false; break }
            val D = solve(H, w, h); val E = if (longV.size >= 3) solve(V, h, w) else null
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
     * خط الطيّة عند الدبوس: خط واحد طويل ومستقيم ومايل في ركن الصفحة، ومفيش أي كتابة بينه وبين الركن.
     * [look] بيتعدّل في مكانه.
     */
    fun corner(g: Mat, look: Mat) {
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
