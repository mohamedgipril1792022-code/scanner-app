package com.gipril.scanner

import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * نسخة 35: «اقرا السطور مش حرف الورقة».
 * سطور الكلام بتتجمّع حسب الورقة بتاعتها (السطور الجيران في نفس الورقة ميلهم قريب من بعض)، فالورقة اللي تحت بتتشال
 * حتى لو أبيض على أبيض، والكلام في الآخر بيتحط على صفحة نضيفة بهوامش مظبوطة حتى لو القص مش دقيق.
 */
object Sheets {
    private class Ln(val x0: Double, val x1: Double, val y: Double, val s: Double) {
        val xm = (x0 + x1) / 2; val len = x1 - x0
        fun at(x: Double) = y + s * (x - xm)
    }
    private class Pg(val w: Int, val h: Int, val sc: Double, val ink: Mat, val own: List<Ln>, val others: List<List<Ln>>)

    private fun read(g: Mat): Pg {
        val sc = 1000.0 / g.cols()
        val a = Mat(); Imgproc.resize(g, a, Size(1000.0, max(1.0, Math.round(g.rows() * sc).toDouble())), 0.0, 0.0, Imgproc.INTER_AREA)
        val w = a.cols(); val h = a.rows()
        val ink = Mat(); Imgproc.adaptiveThreshold(a, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0); a.release()
        val k = Mat.ones(1, 25, CvType.CV_8U); val m = Mat()
        Imgproc.morphologyEx(ink, m, Imgproc.MORPH_CLOSE, k); Imgproc.morphologyEx(m, m, Imgproc.MORPH_OPEN, k)
        val lab = Mat(); val st = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(m, lab, st, cen, 8, CvType.CV_32S); m.release(); cen.release()
        val L = IntArray(w * h); lab.get(0, 0, L); lab.release(); val S = IntArray(n * 5); st.get(0, 0, S); st.release()
        val ls = ArrayList<Ln>()
        for (i in 1 until n) {
            val x = S[i * 5]; val y = S[i * 5 + 1]; val cw = S[i * 5 + 2]; val ch = S[i * 5 + 3]
            if (cw < 0.07 * w || ch > 0.09 * h || ch < 3) continue
            val b = ArrayList<DoubleArray>()
            var q = 0
            while (q < cw - 4) {
                var t = -1; var e = -1; var c = 0
                for (yy in y until y + ch) { for (xx in x + q until min(x + q + 8, x + cw)) if (L[yy * w + xx] == i) { if (t < 0) t = yy; e = yy; c++; break } }
                if (c >= 2) b.add(doubleArrayOf(x + q + 4.0, (t + e) / 2.0, (e - t).toDouble()))
                q += 8
            }
            if (b.size < 6) continue
            val th = med(b.map { it[2] }); val f = b.filter { abs(it[2] - th) <= max(4.0, .6 * th) }
            if (f.size < 6) continue
            val mx = f.sumOf { it[0] } / f.size; val my = f.sumOf { it[1] } / f.size
            val sl = f.sumOf { (it[0] - mx) * (it[1] - my) } / f.sumOf { (it[0] - mx) * (it[0] - mx) }
            if (med(f.map { abs(my + sl * (it[0] - mx) - it[1]) }) > 3.2) continue
            val x0 = f.first()[0]; val x1 = f.last()[0]
            ls.add(Ln(x0, x1, my + sl * ((x0 + x1) / 2 - mx), sl))
        }
        val p = IntArray(ls.size) { it }
        fun r(i: Int): Int { var j = i; while (p[j] != j) j = p[j]; return j }
        fun link(a1: Ln, b1: Ln) = abs(a1.y - b1.y) <= 0.12 * h && min(a1.x1, b1.x1) - max(a1.x0, b1.x0) >= -0.3 * w &&
            abs(a1.s - b1.s) < 0.021 + 0.02 * max(0.0, 60 / min(a1.len, b1.len) - .3)
        // السطور الطويلة هي اللي بتربط، والقصير بيتبع أقرب سطر طويل ليه (عشان مايعملش كوبري بين ورقتين)
        val long = ls.indices.filter { ls[it].len > 0.17 * w }; val few = long.size < 6
        for (i in ls.indices) for (j in 0 until i) if ((few || (ls[i].len > 0.17 * w && ls[j].len > 0.17 * w)) && link(ls[i], ls[j])) p[r(i)] = r(j)
        if (!few) for (i in ls.indices) if (ls[i].len <= 0.17 * w) {
            val c = long.filter { link(ls[i], ls[it]) }.minByOrNull { abs(ls[it].at(ls[i].xm) - ls[i].y) + 400 * abs(ls[it].s - ls[i].s) }
            if (c != null) p[i] = r(c) else for (j in 0 until i) if (ls[j].len <= 0.17 * w && r(j) !in long && link(ls[i], ls[j])) { p[i] = r(j); break }
        }
        val cs = ls.indices.groupBy { r(it) }.values.map { g1 -> g1.map { ls[it] } }.sortedByDescending { c -> c.sumOf { it.len } }
        return Pg(w, h, sc, ink, cs.firstOrNull() ?: emptyList(), cs.drop(1))
    }

    /**
     * نسخة 35: اللي مش ورق (سجادة، ترابيزة، هدوم، إيد) من لونه: بنعرف لون الورقة من وسطها (وبنحسب تغيّر الإضاءة عليها)،
     * وأي حتة لونها أو غمقانها مختلف وواصلة لحرف الصورة تبقى برّه. الضل بيغمّق الورق بس مابيغيّرش لونه فمايتشالش.
     * [bgr] الصورة الملونة بعد الفرد. بيرجّع ماسك بنفس مقاس الصورة أو null.
     */
    fun notPaper(bgr: Mat): Mat? {
        val sc = 320.0 / max(bgr.cols(), bgr.rows())
        val a = Mat(); Imgproc.resize(bgr, a, Size(), sc, sc, Imgproc.INTER_AREA)
        val w = a.cols(); val h = a.rows(); if (w < 60 || h < 60) { a.release(); return null }
        Imgproc.morphologyEx(a, a, Imgproc.MORPH_CLOSE, Mat.ones(7, 7, CvType.CV_8U)); Imgproc.GaussianBlur(a, a, Size(0.0, 0.0), 1.5)   // الحبر يختفي
        val p = ByteArray(w * h * 3); a.get(0, 0, p); a.release()
        // لون نسبي (مستقل عن الإضاءة) + الإضاءة
        val u = DoubleArray(w * h); val v = DoubleArray(w * h); val l = DoubleArray(w * h)
        for (i in 0 until w * h) {
            val b = (p[i * 3].toInt() and 255) + 8.0; val g = (p[i * 3 + 1].toInt() and 255) + 8.0; val r = (p[i * 3 + 2].toInt() and 255) + 8.0
            u[i] = Math.log(r / g); v[i] = Math.log(b / g); l[i] = (r + g + b) / 3
        }
        val mid = ArrayList<Int>(); for (y in (h * .15).toInt() until (h * .85).toInt() step 2) for (x in (w * .15).toInt() until (w * .85).toInt() step 2) mid.add(y * w + x)
        fun q(z: List<Double>, f: Double): Double { val t = z.sorted(); return t[(t.size * f).toInt().coerceIn(0, t.size - 1)] }
        val l0 = q(mid.map { l[it] }, .6)
        var use = mid.filter { l[it] > .6 * l0 }
        val u0 = q(use.map { u[it] }, .5); val v0 = q(use.map { v[it] }, .5)
        use = use.filter { abs(u[it] - u0) + abs(v[it] - v0) < .16 }
        if (use.size < mid.size * .5) return null      // صفحة ملونة كلها أو صورة: مانلمسهاش
        // سطح مستوي: لون الورقة بيتغيّر شوية من ناحية لناحية
        fun plane(z: DoubleArray): DoubleArray {
            val A = Mat(3, 3, CvType.CV_64F); val B = Mat(3, 1, CvType.CV_64F); val m = Array(3) { DoubleArray(3) }; val t = DoubleArray(3)
            for (i in use) { val f = doubleArrayOf(1.0, (i % w) / w.toDouble() - .5, (i / w) / h.toDouble() - .5); for (j in 0..2) { t[j] += f[j] * z[i]; for (k in 0..2) m[j][k] += f[j] * f[k] } }
            for (j in 0..2) { B.put(j, 0, t[j]); for (k in 0..2) A.put(j, k, m[j][k]) }
            val X = Mat(); Core.solve(A, B, X, Core.DECOMP_SVD); val o = DoubleArray(3) { X.get(it, 0)[0] }; A.release(); B.release(); X.release(); return o
        }
        val pu = plane(u); val pv = plane(v)
        fun at(c: DoubleArray, i: Int) = c[0] + c[1] * ((i % w) / w.toDouble() - .5) + c[2] * ((i / w) / h.toDouble() - .5)
        val dev = q(use.map { abs(u[it] - at(pu, it)) + abs(v[it] - at(pv, it)) }, .9)
        val th = max(.075, 2.2 * dev); if (th > .2) return null
        // الورقة بتمتد من الوسط طول ما اللون بيتغيّر بالتدريج (نور أصفر على طرف)، وبتقف عند أي تغيّر مفاجئ (حرف الورقة)
        val dv = DoubleArray(w * h) { abs(u[it] - at(pu, it)) + abs(v[it] - at(pv, it)) }
        val ok = BooleanArray(w * h); val qu = IntArray(w * h); var hd = 0; var tl = 0
        for (i in mid) if (dv[i] < th && l[i] > .36 * l0) { ok[i] = true; qu[tl++] = i }
        while (hd < tl) {
            val i = qu[hd++]; val x = i % w; val y = i / w
            for (d in 0..3) {
                val X = x + (if (d == 0) 1 else if (d == 1) -1 else 0); val Y = y + (if (d == 2) 1 else if (d == 3) -1 else 0)
                if (X < 0 || Y < 0 || X >= w || Y >= h) continue
                val j = Y * w + X
                if (ok[j] || l[j] < .36 * l0 || dv[j] > .4) continue
                if (dv[j] < .6 * th || abs(u[i] - u[j]) + abs(v[i] - v[j]) < .014) { ok[j] = true; qu[tl++] = j }
            }
        }
        val bad = Mat(h, w, CvType.CV_8U)
        bad.put(0, 0, ByteArray(w * h) { i -> if (l[i] < .36 * l0 || dv[i] > th && !ok[i]) -1 else 0 })
        Imgproc.morphologyEx(bad, bad, Imgproc.MORPH_CLOSE, Mat.ones(5, 5, CvType.CV_8U)); Imgproc.morphologyEx(bad, bad, Imgproc.MORPH_OPEN, Mat.ones(3, 3, CvType.CV_8U))
        val lab = Mat(); val st = Mat(); val cen = Mat(); val n = Imgproc.connectedComponentsWithStats(bad, lab, st, cen, 8, CvType.CV_32S); cen.release()
        val L = IntArray(w * h); lab.get(0, 0, L); lab.release(); val S = IntArray(n * 5); st.get(0, 0, S); st.release()
        val lum = DoubleArray(n); for (i in L.indices) lum[L[i]] += l[i]
        val kill = BooleanArray(n)
        for (i in 1 until n) {
            val x = S[i * 5]; val y = S[i * 5 + 1]; val cw = S[i * 5 + 2]; val ch = S[i * 5 + 3]; val ar = S[i * 5 + 4]
            val rim = x <= 1 || y <= 1 || x + cw >= w - 1 || y + ch >= h - 1
            if (!rim || ar < 25) continue
            // شريط غامق عريض في أول الصفحة: ترويسة مطبوعة، تفضل
            if (y <= 1 && ch < .12 * h && cw > .4 * w && lum[i] / ar < .5 * l0) continue
            // حتة ملونة كبيرة داخلة في نص الصفحة (ختم أو غلاف): مش خلفية
            if (x < .4 * w && x + cw > .6 * w && y < .4 * h && y + ch > .6 * h && ar > .45 * cw * ch) continue
            kill[i] = true
        }
        if (kill.none { it }) { bad.release(); return null }
        val tot = L.count { kill[it] }; if (tot > .55 * w * h) { bad.release(); return null }
        bad.put(0, 0, ByteArray(w * h) { if (kill[L[it]]) -1 else 0 })
        Imgproc.dilate(bad, bad, Mat.ones(3, 3, CvType.CV_8U))      // حرف الورقة نفسه
        val f = Mat(); Imgproc.resize(bad, f, bgr.size(), 0.0, 0.0, Imgproc.INTER_LINEAR); bad.release(); Imgproc.threshold(f, f, 100.0, 255.0, Imgproc.THRESH_BINARY)
        return f
    }

    private fun med(v: List<Double>): Double { val s = v.sorted(); return if (s.isEmpty()) 0.0 else s[s.size / 2] }

    /** يمسح كلام ورقة تانية باين فوق أو تحت الصفحة: مجموعة سطور ميلها مختلف بوضوح عن سطور الصفحة اللي جنبها. بيرجّع true لو مسح */
    fun clearForeign(g: Mat, look: Mat): Boolean {
        val pg = read(g)
        try { return clearForeign(pg, g, look) } finally { pg.ink.release() }
    }

    private fun clearForeign(pg: Pg, g: Mat, look: Mat): Boolean {
        val w = pg.w; val h = pg.h; val own = pg.own.sortedBy { it.y }
        if (own.size < 6 || own.sumOf { it.len } < 2.5 * w) return false
        var done = false
        for (top in listOf(true, false)) {
            // ميل السطور المتوقع عند الحرف ده: من أقرب سطور (والتغيّر الطبيعي بتاع المنظور محسوب)
            val near = (if (top) own else own.reversed()).filter { it.len > 0.12 * w }.take(14)
            if (near.size < 4) continue
            val my = near.sumOf { it.y } / near.size; val ms = med(near.map { it.s })
            val vy = near.sumOf { (it.y - my) * (it.y - my) }
            val k = if (vy < 1) 0.0 else near.sumOf { (it.y - my) * (it.s - ms) } / vy
            val far = pg.others.filter { c -> c.size >= 2 && c.sumOf { it.len } > 0.25 * w }.filter { c ->
                val s = med(c.map { it.s }); val y = med(c.map { it.y })
                val e = ms + (y - my) * k
                (if (top) y < h * .5 else y > h * .5) && abs(s - e) > 0.05 && abs(s - ms) > 0.05 && c.count { abs(it.s - s) < 0.03 } >= 0.6 * c.size
            }.flatten()
            if (far.size < 3 || far.sumOf { it.len } < 0.8 * w) continue
            // الختم المايل والتوقيع مش ورقة تانية: لازم سطور طويلة وعريضة بعرض الصفحة
            if (far.count { it.len > 0.3 * w } < 2 || far.maxOf { it.x1 } - far.minOf { it.x0 } < 0.45 * w) continue
            // خط القص: موازي لسطور الصفحة، وبيفصل أكبر قدر من الغريب عن كلام الصفحة
            fun pos(l: Ln) = l.at(l.xm) - ms * (l.xm - w / 2.0)
            val cand = (own + far).map { pos(it) }.sorted(); var best = -1.0; var bv = 0.0
            for (i in 0 until cand.size - 1) {
                val c = (cand[i] + cand[i + 1]) / 2
                val f = far.filter { (pos(it) < c) == top }.sumOf { it.len }; val o = own.filter { (pos(it) < c) == top }.sumOf { it.len }
                if (f - 2.5 * o > bv) { bv = f - 2.5 * o; best = c }
            }
            val all = far.sumOf { it.len }
            if (best < 0 || bv < 0.7 * all || (if (top) best else h - best) > 0.5 * h) continue
            // نقرّب من أول سطر في الصفحة عشان حرف الورقة ونقطه يتشالوا كمان
            val mine = own.map { pos(it) }.filter { (it < best) != top }
            val first = (if (top) mine.minOrNull() else mine.maxOrNull()) ?: continue
            val lim = if (top) max(best, first - 0.013 * h) else min(best, first + 0.013 * h)
            // لازم الورقتين جنب بعض على طول: لو فيه مسافة كبيرة يبقى ميل الصفحة نفسها بيتغيّر مش ورقة تانية
            val lastFar = far.map { pos(it) }.filter { (it < best) == top }.let { if (top) it.maxOrNull() else it.minOrNull() } ?: continue
            if (abs(first - lastFar) > 0.12 * h) continue
            // نسخة 41: ورقة مقوّسة أو متصورة بميل: سطورها ميلها بيتغيّر بالتدريج. الورقة التانية بس هي اللي ميلها بينط مرة واحدة عند الحرف
            val fs = far.filter { (pos(it) < best) == top }.sortedBy { abs(pos(it) - lim) }.take(3); val os = own.filter { (pos(it) < best) != top && it.len > 0.12 * w }.sortedBy { abs(pos(it) - lim) }.take(3)
            val jump = if (os.isEmpty()) 0.0 else abs(med(fs.map { it.s }) - med(os.map { it.s }))
            if (jump < 0.1 || (if (top) lim else h - lim) > 0.2 * h) continue
            val s = 1 / pg.sc; val W = g.cols().toDouble(); val H = g.rows().toDouble()
            wipeCut(pg, own, lim, ms, top, g, look)
            val y0 = (lim - ms * w / 2) * s; val y1 = (lim + ms * w / 2) * s
            val poly = if (top) MatOfPoint(Point(0.0, 0.0), Point(W, 0.0), Point(W, y1), Point(0.0, y0)) else MatOfPoint(Point(0.0, y0), Point(W, y1), Point(W, H), Point(0.0, H))
            Imgproc.fillConvexPoly(g, poly, Scalar(255.0)); Imgproc.fillConvexPoly(look, poly, Scalar.all(255.0)); poly.release()
            done = true
        }
        return done
    }

    /** الحروف اللي خط القص عدّى في نصها (من الورقة التانية) تتمسح كلها مش نصها بس */
    private fun wipeCut(pg: Pg, own: List<Ln>, lim: Double, ms: Double, top: Boolean, g: Mat, look: Mat) {
        val w = pg.w; val h = pg.h
        val lab = Mat(); val st = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(pg.ink, lab, st, cen, 8, CvType.CV_32S); cen.release()
        val L = IntArray(w * h); lab.get(0, 0, L); lab.release(); val S = IntArray(n * 5); st.get(0, 0, S); st.release()
        val hit = BooleanArray(n)
        for (x in 0 until w) for (d in -2..2) { val y = (lim + ms * (x - w / 2.0) + d).toInt(); if (y in 0 until h) hit[L[y * w + x]] = true }
        hit[0] = false
        for (i in 1 until n) if (hit[i]) {
            val cx = S[i * 5] + S[i * 5 + 2] / 2.0; val cy = S[i * 5 + 1] + S[i * 5 + 3] / 2.0
            val mine = own.any { cx > it.x0 - 20 && cx < it.x1 + 20 && abs(it.at(cx) - cy) < 0.009 * h && ((it.at(cx) - ms * (cx - w / 2.0) > lim) == top) }
            if (S[i * 5 + 3] > 0.035 * h || S[i * 5 + 2] > 0.4 * w || mine) hit[i] = false
        }
        if (hit.none { it }) return
        val m = Mat(h, w, CvType.CV_8U); m.put(0, 0, ByteArray(w * h) { if (hit[L[it]]) -1 else 0 })
        Imgproc.dilate(m, m, Mat.ones(5, 5, CvType.CV_8U))
        val f = Mat(); Imgproc.resize(m, f, g.size(), 0.0, 0.0, Imgproc.INTER_NEAREST); m.release()
        g.setTo(Scalar(255.0), f); look.setTo(Scalar.all(255.0), f); f.release()
    }

    /**
     * آخر خطوة: نشيل بواقي الحروف (خطوط ونقط على أطراف الصورة)، ونحط الكلام في صفحة نضيفة بهوامش متساوية ونسبة A4.
     * [g] للحساب بس. بيرجّع الصورة الجديدة أو null لو الصفحة مش كلام كفاية.
     */
    fun frame(g: Mat, look: Mat): Mat? {
        val pg = read(g); val w = pg.w; val h = pg.h; val own0 = pg.own
        if (own0.size < 5 || own0.sumOf { it.len } < 1.5 * w) { pg.ink.release(); return null }
        // نقط سجادة أو قماش: الكتلة كلها نقط صغيرة وبعيدة عن سطور الصفحة الطويلة (الكلام والخط حروفه أكبر)
        val near = Mat.zeros(h, w, CvType.CV_8U)
        for (l in own0) if (l.len > 0.25 * w) Imgproc.line(near, Point(l.x0 - 15, l.at(l.x0 - 15)), Point(l.x1 + 15, l.at(l.x1 + 15)), Scalar(255.0), 50)
        val N = ByteArray(w * h); near.get(0, 0, N); near.release()
        val l2 = Mat(); val s2 = Mat(); val c2 = Mat(); val n2 = Imgproc.connectedComponentsWithStats(pg.ink, l2, s2, c2, 8, CvType.CV_32S)
        val S2 = IntArray(n2 * 5); s2.get(0, 0, S2); s2.release(); c2.release(); val L2 = IntArray(w * h); l2.get(0, 0, L2); l2.release()
        val blob = Mat(); Imgproc.dilate(pg.ink, blob, Mat.ones(17, 17, CvType.CV_8U))
        val l3 = Mat(); val n3 = Imgproc.connectedComponents(blob, l3, 8, CvType.CV_32S); blob.release()
        val L3 = IntArray(w * h); l3.get(0, 0, L3); l3.release()
        val I0 = ByteArray(w * h); pg.ink.get(0, 0, I0)
        val small = IntArray(n3); val total = IntArray(n3); val num = IntArray(n3); val on = IntArray(n3); val seen = BooleanArray(n2)
        for (i in L2.indices) { val c = L2[i]; if (c == 0) continue
            val b = L3[i]; total[b]++; if (N[i].toInt() != 0) on[b]++
            if (max(S2[c * 5 + 2], S2[c * 5 + 3]) <= 14) { small[b]++; if (!seen[c] && max(S2[c * 5 + 2], S2[c * 5 + 3]) <= 9) { seen[c] = true; num[b]++ } } }
        val bx0 = IntArray(n3) { w }; val bx1 = IntArray(n3); val by0 = IntArray(n3) { h }; val by1 = IntArray(n3)
        for (i in L2.indices) if (L2[i] != 0) { val b = L3[i]; val x = i % w; val y = i / w; if (x < bx0[b]) bx0[b] = x; if (x > bx1[b]) bx1[b] = x; if (y < by0[b]) by0[b] = y; if (y > by1[b]) by1[b] = y }
        val cc = IntArray(n3); val area = IntArray(n3); for (b in L3) area[b]++
        run { val s1 = BooleanArray(n2); for (i in L2.indices) { val c = L2[i]; if (c != 0 && !s1[c]) { s1[c] = true; cc[L3[i]]++ } } }
        val dust = BooleanArray(n3) { b ->
            val bw = bx1[b] - bx0[b]; val bh = by1[b] - by0[b]
            val dots = num[b] >= 25 && min(bw, bh) >= 30 && small[b] > 0.55 * total[b] && on[b] < 0.25 * total[b]
            // حتة كثيفة لازقة في حرف الصورة وبعيدة خالص عن سطور الصفحة: قماش أو ورقة تانية
            val rim = bx0[b] <= 6 || by0[b] <= 6 || bx1[b] >= w - 7 || by1[b] >= h - 7
            val patch = rim && cc[b] >= 40 && min(bw, bh) >= 60 && total[b] > 0.2 * area[b] && on[b] < 0.02 * total[b]
            // نسخة 41: كلام باهت أو مهزوز بيتفتّت نقط زي السجادة: اللي جوه الصفحة ومش ناحية حرفها كلام
            val deep = bx0[b] > .1 * w && bx1[b] < .9 * w && by0[b] > .06 * h && by1[b] < .94 * h
            b > 0 && !deep && (dots || patch)
        }
        if (dust.indices.sumOf { if (dust[it]) total[it] else 0 } > .3 * total.sum()) dust.fill(false)
        // خط طويل مستقيم مايل: حرف ورقة (أطول من أي شرطة بخط الإيد)
        val touch = BooleanArray(n2)
        val sx = DoubleArray(n2); val sy = DoubleArray(n2); val xx = DoubleArray(n2); val yy = DoubleArray(n2); val xy = DoubleArray(n2)
        for (i in L2.indices) { val c = L2[i]; if (c == 0) continue; if (N[i].toInt() != 0) { touch[c] = true; continue }; val x = (i % w).toDouble(); val y = (i / w).toDouble(); sx[c] += x; sy[c] += y; xx[c] += x * x; yy[c] += y * y; xy[c] += x * y }
        val edgeLine = BooleanArray(n2) { c ->
            val a = S2[c * 5 + 4].toDouble(); val x = S2[c * 5]; val y = S2[c * 5 + 1]; val cw = S2[c * 5 + 2]; val ch = S2[c * 5 + 3]
            if (c == 0 || max(cw, ch) < 90 || touch[c]) false else {
                val vx = xx[c] / a - (sx[c] / a) * (sx[c] / a); val vy = yy[c] / a - (sy[c] / a) * (sy[c] / a); val v = xy[c] / a - (sx[c] / a) * (sy[c] / a)
                val d = Math.sqrt((vx - vy) * (vx - vy) + 4 * v * v); val e1 = (vx + vy + d) / 2; val e2 = max(0.0, (vx + vy - d) / 2)
                val ang = abs(Math.toDegrees(0.5 * Math.atan2(2 * v, vx - vy)))
                val rim = min(min(x, y), min(w - x - cw, h - y - ch)) < 0.1 * w
                // شرطة جنبها كتابة: إمضاء أو تاريخ بخط الإيد
                val pen = (1 until n2).any { j -> j != c && S2[j * 5 + 3] in 10..160 && S2[j * 5 + 2] in 8..400 && S2[j * 5 + 4] >= 25 &&
                    max(S2[j * 5] - x - cw, x - S2[j * 5] - S2[j * 5 + 2]) < 25 && max(S2[j * 5 + 1] - y - ch, y - S2[j * 5 + 1] - S2[j * 5 + 3]) < 25 }
                !pen && rim && e2 < 3.5 && e1 > 200 * e2 && min(ang, abs(90 - ang)) > 4
            }
        }
        val own = own0.filter { l -> var k = 0; for (q in 0..20) { val x = (l.x0 + l.len * q / 20).toInt().coerceIn(0, w - 1); val y = l.at(x.toDouble()).toInt().coerceIn(0, h - 1); if (dust[L3[y * w + x]]) k++ }; k < 8 }
        val wiped = ByteArray(w * h) { val c = L2[it]; if (c > 0 && (edgeLine[c] || dust[L3[it]])) 1 else 0 }
        if (own.size < 5) { pg.ink.release(); return null }
        pg.ink.put(0, 0, ByteArray(w * h) { if (wiped[it].toInt() != 0) 0 else I0[it] })
        val ox0 = own.minOf { it.x0 } - 8; val ox1 = own.maxOf { it.x1 } + 8
        val oy0 = own.minOf { min(it.at(it.x0), it.at(it.x1)) } - 12; val oy1 = own.maxOf { max(it.at(it.x0), it.at(it.x1)) } + 12
        val lab = Mat(); val st = Mat(); val cen = Mat(); val m = Mat()
        Imgproc.dilate(pg.ink, m, Mat.ones(5, 9, CvType.CV_8U))
        val n = Imgproc.connectedComponentsWithStats(m, lab, st, cen, 8, CvType.CV_32S); m.release(); cen.release()
        val S = IntArray(n * 5); st.get(0, 0, S); st.release(); val L = IntArray(w * h); lab.get(0, 0, L); lab.release()
        val I = ByteArray(w * h); pg.ink.get(0, 0, I); pg.ink.release()
        val cnt = IntArray(n); for (i in L.indices) if (I[i].toInt() != 0) cnt[L[i]]++
        val junk = BooleanArray(n); val soft = BooleanArray(n)
        for (i in 1 until n) {
            val x = S[i * 5]; val y = S[i * 5 + 1]; val cw = S[i * 5 + 2]; val ch = S[i * 5 + 3]; val x2 = x + cw; val y2 = y + ch
            val inside = x2 > ox0 && x < ox1 && y2 > oy0 && y < oy1
            if (inside) continue
            val edge = x <= 6 || y <= 6 || x2 >= w - 6 || y2 >= h - 6
            val far = min(min(x, y), min(w - x2, h - y2)) < 0.05 * w
            val big = max(cw, ch); val thinV = cw < 0.03 * w && ch > 2.5 * cw; val thinH = ch < 0.02 * w && cw > 4 * ch
            // جنبها كتابة تانية بنفس الحجم (تاريخ أو إمضاء بخط الإيد): ماتتمسحش
            val friend = !(x <= 2 || x2 >= w - 2 || y <= 2 || y2 >= h - 2) && (1 until n).any { j -> j != i && S[j * 5 + 3] in 16..160 && S[j * 5 + 2] in 14..w && !(S[j * 5] <= 6 || S[j * 5] + S[j * 5 + 2] >= w - 6) &&
                max(S[j * 5] - x2, x - S[j * 5] - S[j * 5 + 2]) < 45 && max(S[j * 5 + 1] - y2, y - S[j * 5 + 1] - S[j * 5 + 3]) < 20 }
            if (friend) continue
            if (edge && (thinV || thinH || big < 0.05 * w || cnt[i] < 60)) junk[i] = true         // حتة من حرف الورقة
            else if (far && (thinV || (big < 0.03 * w))) junk[i] = true
            else if (cw <= 16 && ch <= 14 && cnt[i] < 25) soft[i] = true                             // نقطة لوحدها: ماتحددش مكان الهامش
        }
        // عمود حروف مقطوعة على الجنب من ورقة تانية: بينه وبين الكلام فراغ واضح ولازق في حرف الصورة
        for (left in listOf(true, false)) {
            val lim = if (left) ox0 - 0.03 * w else ox1 + 0.03 * w
            val c = (1 until n).filter { !junk[it] && !soft[it] && (if (left) S[it * 5] + S[it * 5 + 2] < lim else S[it * 5] > lim) }
            if (c.isEmpty()) continue
            val reach = if (left) c.minOf { S[it * 5] } else w - c.maxOf { S[it * 5] + S[it * 5 + 2] }
            val wide = if (left) c.maxOf { S[it * 5] + S[it * 5 + 2] } - reach else w - reach - c.minOf { S[it * 5] }
            if (reach < 0.03 * w && wide < 0.07 * w && c.all { S[it * 5 + 2] < 0.05 * w && S[it * 5 + 3] < 0.04 * h }) for (i in c) junk[i] = true
        }
        var x0 = ox0 + 4; var x1 = ox1 - 4; var y0 = oy0 + 4; var y1 = oy1 - 4
        for (i in 1 until n) if (!junk[i] && !soft[i]) {
            x0 = min(x0, S[i * 5] + 4.0); x1 = max(x1, S[i * 5] + S[i * 5 + 2] - 4.0); y0 = min(y0, S[i * 5 + 1] + 2.0); y1 = max(y1, S[i * 5 + 1] + S[i * 5 + 3] - 2.0)
        }
        x0 = x0.coerceIn(0.0, w - 1.0); x1 = x1.coerceIn(x0 + 1, w.toDouble()); y0 = y0.coerceIn(0.0, h - 1.0); y1 = y1.coerceIn(y0 + 1, h.toDouble())
        val out = look.clone()
        run {
            val jm = Mat(h, w, CvType.CV_8U); jm.put(0, 0, ByteArray(w * h) { if (junk[L[it]] || wiped[it].toInt() != 0 || dust[L3[it]]) -1 else 0 })
            val f = Mat(); Imgproc.resize(jm, f, look.size(), 0.0, 0.0, Imgproc.INTER_NEAREST); jm.release(); Imgproc.dilate(f, f, Mat.ones(5, 5, CvType.CV_8U)); out.setTo(Scalar.all(255.0), f); f.release()
        }
        val cw = x1 - x0; val ch = y1 - y0; val a4 = 1.4142
        val mg = 0.075 * cw                                   // هامش الجنب
        val top = y0.coerceIn(0.05 * cw, 0.11 * cw); val bot = (h - y1).coerceIn(0.05 * cw, 0.11 * cw)
        var pw = cw + 2 * mg; var ph = ch + top + bot
        val asp = h.toDouble() / w
        val portrait = if (asp > 1.12) true else if (asp < 0.88) false else ch / cw > 0.8
        val t = if (portrait) a4 else 1 / a4
        if (ph < pw * t) ph = pw * t else if (ph < pw * t * 1.2) pw = ph / t      // أطول من كده: إيصال أو ورقة طويلة، نسيبها
        val s = 1 / pg.sc
        val W = Math.round(pw * s).toInt(); val H = Math.round(ph * s).toInt()
        val dx = Math.round(((pw - cw) / 2 - x0) * s).toInt(); val dy = Math.round((top - y0) * s).toInt()
        val page = Mat(H, W, look.type(), Scalar.all(255.0))
        val sx0 = max(0, -dx); val sy0 = max(0, -dy); val ex = min(out.cols(), W - dx); val ey = min(out.rows(), H - dy)
        if (ex <= sx0 || ey <= sy0) { out.release(); page.release(); return null }
        val src = out.submat(Rect(sx0, sy0, ex - sx0, ey - sy0)); val dst = page.submat(Rect(sx0 + dx, sy0 + dy, ex - sx0, ey - sy0))
        src.copyTo(dst); src.release(); dst.release(); out.release()
        return page
    }
}
