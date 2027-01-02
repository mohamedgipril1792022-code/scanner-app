package com.gipril.scanner

import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * نسخة 39: هل كل ناحية من الأركان واقفة فعلًا على حرف ورقة؟
 * - واقفة على حرف: ماتتوسّعش (كانت بتدخّل الورقة اللي تحت).
 * - مش واقفة على حرف: يبقى قاصّة من الصفحة (ترويسة مثلًا)، فندوّر على الحرف الحقيقي بره، أو ناخد حدود الورقة من لونها.
 * الأركان بالترتيب: فوق-شمال، فوق-يمين، تحت-يمين، تحت-شمال. والنواحي: 0 فوق، 1 يمين، 2 تحت، 3 شمال.
 */
object Sides {
    private const val S = 480
    private const val M = 172
    private const val T = S + 2 * M

    class Out(val quad: Array<Point>, val lock: BooleanArray)
    private class Sc(val strong: Double, val fine: Double, val inA: Double, val inB: Double, val out: Double) { val edge get() = max(strong, fine) }

    /** الصفحة مفرودة ومعاها هامش من بره */
    private class Flatd(val lab: FloatArray, val labF: FloatArray, val bh: ByteArray, val valid: ByteArray, val back: Mat)

    private fun labOf(r: Mat, k: Int): FloatArray {
        val a = Mat(); Imgproc.morphologyEx(r, a, Imgproc.MORPH_CLOSE, Mat.ones(k, k, CvType.CV_8U)); Imgproc.GaussianBlur(a, a, Size(3.0, 3.0), 0.0)
        Imgproc.cvtColor(a, a, Imgproc.COLOR_BGR2Lab); a.convertTo(a, CvType.CV_32F); val o = FloatArray(T * T * 3); a.get(0, 0, o); a.release(); return o
    }

    private fun flat(im: Mat, q: Array<Point>): Flatd {
        val p = MatOfPoint2f(*q.map { Point(it.x * im.cols(), it.y * im.rows()) }.toTypedArray())
        val d = MatOfPoint2f(Point(M.toDouble(), M.toDouble()), Point(M + S.toDouble(), M.toDouble()), Point(M + S.toDouble(), M + S.toDouble()), Point(M.toDouble(), M + S.toDouble()))
        val t = Imgproc.getPerspectiveTransform(p, d); val r = Mat(); Imgproc.warpPerspective(im, r, t, Size(T.toDouble(), T.toDouble()))
        val one = Mat(im.size(), CvType.CV_8U, Scalar(255.0)); val v = Mat(); Imgproc.warpPerspective(one, v, t, Size(T.toDouble(), T.toDouble()), Imgproc.INTER_NEAREST); one.release()
        val vb = ByteArray(T * T); v.get(0, 0, vb); v.release()
        val g = Mat(); Imgproc.cvtColor(r, g, Imgproc.COLOR_BGR2GRAY); Imgproc.morphologyEx(g, g, Imgproc.MORPH_BLACKHAT, Mat.ones(13, 13, CvType.CV_8U)); val gb = ByteArray(T * T); g.get(0, 0, gb); g.release()
        val inv = Imgproc.getPerspectiveTransform(d, p); t.release(); p.release(); d.release()
        val o = Flatd(labOf(r, 7), labOf(r, 3), gb, vb, inv); r.release(); return o
    }

    /** نقطة على الناحية [s]: [a] على طولها (0..T)، [n] بعدها عن أول الصورة في اتجاه جوه */
    private fun at(s: Int, a: Int, n: Int) = when (s) { 0 -> n * T + a; 1 -> a * T + (T - 1 - n); 2 -> (T - 1 - n) * T + (T - 1 - a); else -> (T - 1 - a) * T + n }

    private fun med(v: DoubleArray): Double { val t = v.copyOf(); t.sort(); val n = t.size; return if (n % 2 == 1) t[n / 2] else (t[n / 2 - 1] + t[n / 2]) / 2 }

    /** نسبة طول الناحية اللي فيها حرف واضح عند بُعد [t] (لبره موجب) وميل [g] */
    private fun strong(f: Flatd, s: Int, t: Int, g: Double): Double {
        val n = 64; val d = Array(3) { DoubleArray(n) }; var vis = BooleanArray(n)
        for (i in 0 until n) {
            val x = M + S * (.04 + .92 * i / (n - 1)); val y = (M - t + g * (x - T / 2.0)).toInt().coerceIn(12, T - 13); val a = x.toInt()
            for (k in 2..8) { val p = at(s, a, y + k) * 3; val o = at(s, a, y - k) * 3; for (c in 0..2) d[c][i] += (f.lab[p + c] - f.lab[o + c]) / 7.0 }
            vis[i] = f.valid[at(s, a, y - 8)].toInt() != 0
        }
        val m = DoubleArray(3) { med(d[it]) }; val nn = Math.sqrt(m.sumOf { it * it }) + 1e-6
        var c = 0; for (i in 0 until n) if (vis[i] && (d[0][i] * m[0] + d[1][i] * m[1] + d[2][i] * m[2]) / nn > 4) c++
        return c.toDouble() / n * min(1.0, nn / 6)
    }

    /** حرف رفيع (أبيض على أبيض): فرق بسيط أو خط ضل، بس ماشي بطول الناحية */
    private fun fine(f: Flatd, s: Int): Double {
        val n = 96; var best = 0.0; val L = f.labF
        for (gi in -10..10) for (t in -14..14) {
            val g = gi * .005; val d = Array(3) { DoubleArray(n) }; val e = DoubleArray(n)
            for (i in 0 until n) {
                val x = M + S * (.04 + .92 * i / (n - 1)); val a = x.toInt(); val y = Math.rint(M - t + g * (x - T / 2.0)).toInt()
                val si = DoubleArray(3); val so = DoubleArray(3)
                for (k in 3..5) { val p = at(s, a, y + k) * 3; val o = at(s, a, y - k) * 3; for (c in 0..2) { si[c] += L[p + c] / 3.0; so[c] += L[o + c] / 3.0 } }
                for (c in 0..2) d[c][i] = si[c] - so[c]
                e[i] = min(si[0], so[0]) - min(L[at(s, a, y) * 3], min(L[at(s, a, y - 1) * 3], L[at(s, a, y + 1) * 3]))
            }
            val m = DoubleArray(3) { med(d[it]) }; val nn = Math.sqrt(m.sumOf { it * it }) + 1e-6
            if (nn > 1.2) { var c = 0; for (i in 0 until n) if ((d[0][i] * m[0] + d[1][i] * m[1] + d[2][i] * m[2]) / nn > .5 * max(nn, 1.5)) c++; best = max(best, c.toDouble() / n) }
            val me = med(e); if (me > 1.5) { var c = 0; for (v in e) if (v > .5 * max(me, 2.0) && v < 60) c++; best = max(best, c.toDouble() / n) }
        }
        return best
    }

    private fun ink(f: Flatd, s: Int, a: Double, b: Double): Double {
        var c = 0; var n = 0
        for (x in M + 10 until M + S - 10) { n++; for (y in (M + a * S).toInt() until (M + b * S).toInt()) if ((f.bh[at(s, x, y)].toInt() and 255) > 28) { c++; break } }
        return c.toDouble() / n
    }

    private fun score(f: Flatd, s: Int): Sc {
        var st = 0.0; for (t in -10..10 step 2) for (g in -8..8) st = max(st, strong(f, s, t, g * .0125))
        return Sc(st, if (st >= .9) st else fine(f, s), ink(f, s, .005, .025), ink(f, s, .025, .05), ink(f, s, -.03, -.005))
    }

    private fun cross(a: Point, b: Point, c: Point, d: Point): Point? {
        val z = (b.x - a.x) * (d.y - c.y) - (b.y - a.y) * (d.x - c.x); if (abs(z) < 1e-9) return null
        val t = ((c.x - a.x) * (d.y - c.y) - (c.y - a.y) * (d.x - c.x)) / z; return Point(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y))
    }

    /** الورقة كلها بلونها: بنمشي من جوه الأركان لبره ونقف عند أي تغيّر مفاجئ. null لو الشكل مش ورقة واحدة بأربع أركان */
    private fun sheetMask(im: Mat, q: Array<Point>): Mat? {
        val k = 420.0 / max(im.cols(), im.rows()); val a = Mat(); Imgproc.resize(im, a, Size(), k, k, Imgproc.INTER_AREA); val w = a.cols(); val h = a.rows()
        Imgproc.morphologyEx(a, a, Imgproc.MORPH_CLOSE, Mat.ones(9, 9, CvType.CV_8U)); Imgproc.GaussianBlur(a, a, Size(3.0, 3.0), 0.0)
        Imgproc.cvtColor(a, a, Imgproc.COLOR_BGR2Lab); a.convertTo(a, CvType.CV_32F)
        val L = FloatArray(w * h * 3); a.get(0, 0, L)
        val gx = Mat(); val gy = Mat(); Imgproc.Sobel(a, gx, CvType.CV_32F, 1, 0, 3); Imgproc.Sobel(a, gy, CvType.CV_32F, 0, 1, 3); a.release()
        val X = FloatArray(w * h * 3); val Y = FloatArray(w * h * 3); gx.get(0, 0, X); gy.get(0, 0, Y); gx.release(); gy.release()
        val cx = q.sumOf { it.x } / 4; val cy = q.sumOf { it.y } / 4
        val inn = Mat.zeros(h, w, CvType.CV_8U); Imgproc.fillConvexPoly(inn, MatOfPoint(*q.map { Point((cx + (it.x - cx) * .85) * w, (cy + (it.y - cy) * .85) * h) }.toTypedArray()), Scalar(1.0))
        val In = ByteArray(w * h); inn.get(0, 0, In); inn.release(); val id = In.indices.filter { In[it].toInt() != 0 }; if (id.size < 400) return null
        val m = DoubleArray(3) { c -> med(DoubleArray(id.size) { L[id[it] * 3 + c].toDouble() }) }
        // لون الورق بيتغيّر بالتدريج مع الإضاءة: سطح مستوي لكل قناة
        val A = Mat(3, 3, CvType.CV_64F); val B = Mat(3, 3, CvType.CV_64F); val na = Array(3) { DoubleArray(3) }; val nb = Array(3) { DoubleArray(3) }
        for (i in id) { var d = 0.0; for (c in 0..2) { val z = L[i * 3 + c] - m[c]; d += z * z }; if (d >= 900) continue
            val f = doubleArrayOf(1.0, (i % w) / w.toDouble() - .5, (i / w) / h.toDouble() - .5); for (r in 0..2) for (c in 0..2) { na[r][c] += f[r] * f[c]; nb[r][c] += f[r] * L[i * 3 + c] } }
        for (r in 0..2) for (c in 0..2) { A.put(r, c, na[r][c]); B.put(r, c, nb[r][c]) }
        val C = Mat(); Core.solve(A, B, C, Core.DECOMP_SVD); val K = Array(3) { r -> DoubleArray(3) { C.get(r, it)[0] } }; A.release(); B.release(); C.release()
        val dl = FloatArray(w * h); val dc = FloatArray(w * h)
        for (i in 0 until w * h) { val u = (i % w) / w.toDouble() - .5; val v = (i / w) / h.toDouble() - .5; val e = DoubleArray(3) { L[i * 3 + it] - (K[0][it] + K[1][it] * u + K[2][it] * v) }; dl[i] = e[0].toFloat(); dc[i] = hypot(e[1], e[2]).toFloat() }
        val sp = max(6.0, 2.5 * id.map { dc[it] }.sorted()[(id.size * .85).toInt()])
        val ok = Mat(h, w, CvType.CV_8U); ok.put(0, 0, ByteArray(w * h) { i ->
            if (In[i].toInt() != 0) 1 else { var g = 0.0; for (c in 0..2) g += (X[i * 3 + c].toDouble() * X[i * 3 + c] + Y[i * 3 + c].toDouble() * Y[i * 3 + c]) / 64; if (dc[i] < sp && dl[i] > -45 && dl[i] < 40 && g <= 49) 1 else 0 } })
        Imgproc.morphologyEx(ok, ok, Imgproc.MORPH_OPEN, Mat.ones(3, 3, CvType.CV_8U))
        val lab = Mat(); val n = Imgproc.connectedComponents(ok, lab, 8, CvType.CV_32S); val l = IntArray(w * h); lab.get(0, 0, l); lab.release()
        val hist = IntArray(n); for (i in id) hist[l[i]]++; val b = hist.indices.maxByOrNull { hist[it] } ?: return null; if (b == 0) { ok.release(); return null }
        ok.put(0, 0, ByteArray(w * h) { if (l[it] == b) 1 else 0 })
        Imgproc.morphologyEx(ok, ok, Imgproc.MORPH_CLOSE, Mat.ones(15, 15, CvType.CV_8U)); Imgproc.morphologyEx(ok, ok, Imgproc.MORPH_OPEN, Mat.ones(11, 11, CvType.CV_8U))
        return ok
    }

    private fun sheet(ok: Mat?, q: Array<Point>): Array<Point>? {
        if (ok == null) return null; val w = ok.cols(); val h = ok.rows()
        val area = Core.countNonZero(ok).toDouble(); val cs = ArrayList<MatOfPoint>(); Imgproc.findContours(ok, cs, Mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        val big = cs.maxByOrNull { Imgproc.contourArea(it) } ?: return null
        val hi = MatOfInt(); Imgproc.convexHull(big, hi); val bp = big.toArray(); val hull = MatOfPoint2f(*hi.toArray().map { bp[it] }.toTypedArray()); val per = Imgproc.arcLength(hull, true)
        for (e in 0 until 15) {
            val o = MatOfPoint2f(); Imgproc.approxPolyDP(hull, o, (.01 + .005 * e) * per, true); val p = o.toArray(); if (p.size != 4) continue
            val ar = Imgproc.contourArea(o); if (min(area / ar, ar / area) < .94) return null
            val r = p.map { Point(it.x / w, it.y / h) }; var best: List<Point>? = null; var bd = 1e9
            for (z in listOf(r, r.reversed())) for (s in 0..3) { val t = List(4) { z[(it + s) % 4] }; val d = (0..3).sumOf { hypot(t[it].x - q[it].x, t[it].y - q[it].y) }; if (d < bd) { bd = d; best = t } }
            return best!!.toTypedArray()
        }
        return null
    }

    fun check(rgba: Mat, q0: Array<Point>): Out {
        val k = 1000.0 / max(rgba.cols(), rgba.rows()); val im = Mat(); Imgproc.resize(rgba, im, Size(), k, k, Imgproc.INTER_AREA); Imgproc.cvtColor(im, im, Imgproc.COLOR_RGBA2BGR)
        try {
            val f = flat(im, q0); var q = q0; val sc = Array(4) { score(f, it) }
            // نسخة 40: خط جدول باهت مش حرف ورقة: لو مفيش فرق لون حقيقي يبقى مشكوك فيه ونسأل لون الورقة
            val moved = BooleanArray(4); val weak = (0..3).filter { sc[it].edge < .62 }
            val blank = (0..3).filter { it !in weak && sc[it].strong < .5 && sc[it].fine < .9 && sc[it].out < .03 && sc[it].inA < .05 }
            // ناحية واحدة بس ممكن تبقى ورقة بيضا فوق ورقة بيضا فعلًا، اتنين مع بعض يبقى النموذج وقف على الجدول
            val soft = (if (blank.size + weak.size >= 2) blank else emptyList()) + (0..3).filter { it !in weak && sc[it].strong < .3 && sc[it].inA > .35 }
            if (weak.isNotEmpty() || soft.isNotEmpty()) {
                val line = Array(4) { q0[it] to q0[(it + 1) % 4] }
                val mk = sheetMask(im, q0); val b = sheet(mk, q0); mk?.release()
                val fb = if (b != null && quadArea(b) < 1.7 * quadArea(q0)) flat(im, b) else null
                if (b != null && fb != null && (0..3).all { s -> if (atBorder(b, s)) return@all true; var z = 0.0; for (t in -10..10 step 2) for (g in -8..8) z = max(z, strong(fb, s, t, g * .0125)); z >= .9 }) {
                    // نغيّر الناحية اللي مش على حرف أو اللي قاصّة كلام، والباقي يفضل زي ما هو
                    for (s in 0..3) if ((s in weak || s in soft || sc[s].inA > .35) && outward(q0, b, s) > -.01) { line[s] = b[s] to b[(s + 1) % 4]; moved[s] = true }
                } else for (s in weak) {
                    if (sc[s].edge > .3) continue
                    // أبعد حرف واضح جدًا بره (الشريط الغامق بتاع الترويسة حرفه الجوّاني مش هو حرف الورقة)
                    var bt = -1; var bg = 0.0; var bv = 0.0
                    for (t in 12..(.2 * S).toInt() step 2) for (g in -8..8) { val v = strong(f, s, t, g * .0125); if (v >= .9 && (v >= bv || t > bt + 8)) { if (t > bt + 8 || v > bv) { bt = t; bg = g * .0125; bv = v } } }
                    if (bt < 0) continue
                    fun back(a: Double): Point {
                        val y = M - bt - .025 * S + bg * (a - T / 2.0); val e = T - 1.0
                        val p = when (s) { 0 -> Point(a, y); 1 -> Point(e - y, a); 2 -> Point(e - a, e - y); else -> Point(y, e - a) }
                        val src = MatOfPoint2f(p); val dst = MatOfPoint2f(); Core.perspectiveTransform(src, dst, f.back); val r = dst.toArray()[0]; return Point(r.x / im.cols(), r.y / im.rows())
                    }
                    line[s] = back(M.toDouble()) to back(M + S.toDouble()); moved[s] = true
                }
                if (moved.any { it }) {
                    val c = Array(4) { val a = line[(it + 3) % 4]; val d = line[it]; cross(a.first, a.second, d.first, d.second) ?: return Out(q0, BooleanArray(4)) }
                    q = Array(4) { Point(c[it].x.coerceIn(0.0, 1.0), c[it].y.coerceIn(0.0, 1.0)) }
                    if (quadArea(q) < .9 * quadArea(q0) || quadArea(q) > 1.8 * quadArea(q0)) { q = q0; moved.fill(false) }
                }
            }
            val lock = BooleanArray(4) { moved[it] || sc[it].edge >= .76 || (sc[it].edge >= .59 && sc[it].out > .4) }
            // كتابة أو برواز لازقين في الحرف: نسيب سنة أمان عشان مايتقصش منهم حاجة
            for (s in 0..3) if (lock[s] && !moved[s] && sc[s].inA > .35) q = push(q, s, if (sc[s].edge < .76 || s in soft) clear(f, s) else .011)
            return Out(rescue(im, q, lock), lock)
        } catch (e: Throwable) { return Out(q0, BooleanArray(4)) } finally { im.release() }
    }

    /** نسخة 41: أحسن اقتراح: مجموع وضوح الحرف تحت كل ناحية، ناقص الكتابة اللازقة فيها. الأول ليه أفضلية بسيطة */
    fun pick(rgba: Mat, c: List<Array<Point>>): Array<Point> {
        val k = 1000.0 / max(rgba.cols(), rgba.rows()); val im = Mat(); Imgproc.resize(rgba, im, Size(), k, k, Imgproc.INTER_AREA); Imgproc.cvtColor(im, im, Imgproc.COLOR_RGBA2BGR)
        try {
            val v = c.mapIndexed { i, q -> val f = flat(im, q); (if (i == 0) .3 else 0.0) + (0..3).sumOf { val s = score(f, it); max(s.strong, .5 * s.fine) - s.inA - .3 * s.out - .04 * min(15, crossing(f, it)) } }
            return c[v.indices.maxByOrNull { v[it] } ?: 0]
        } catch (e: Throwable) { return c[0] } finally { im.release() }
    }

    /** عدد شرطات الكتابة المتصلة اللي معدّية من جوه خط القص لبره */
    private fun crossing(f: Flatd, s: Int): Int {
        val z = 24; val m = Mat.zeros(2 * z, S, CvType.CV_8U); m.put(0, 0, ByteArray(2 * z * S) { i -> val x = i % S; if (x in 6 until S - 6 && (f.bh[at(s, M + x, M - z + i / S)].toInt() and 255) > 15) 1 else 0 })
        val lab = Mat(); val n = Imgproc.connectedComponents(m, lab, 8, CvType.CV_32S); val l = IntArray(2 * z * S); lab.get(0, 0, l); lab.release(); m.release()
        val lo = IntArray(n) { 99 }; val hi = IntArray(n) { -1 }
        for (i in l.indices) { val c = l[i]; if (c == 0) continue; val y = i / S; if (y < lo[c]) lo[c] = y; if (y > hi[c]) hi[c] = y }
        fun cuts(row: Int): Int { var c = 0; var last = -9; for (x in 0 until S) { val v = l[row * S + x]; if (v != 0 && lo[v] <= z - 7 && hi[v] >= z + 6) { if (x - last > 3) c++; last = x } }; return c }
        return min(cuts(z - 5), cuts(z + 4))
    }

    /**
     * نسخة 41: ممنوع قص كلام. لو فيه كتابة معدّية من تحت خط القص والورقة نفسها مكمّلة بعده (ركن مطوي مثلًا بيضحك على النموذج)،
     * نخرج بالناحية لحد حرف الورقة.
     */
    private fun rescue(im: Mat, q0: Array<Point>, lock: BooleanArray): Array<Point> {
        var q = q0; val mk = sheetMask(im, q0) ?: return q0
        for (s in 0..3) {
            val f = flat(im, q)
            val p = MatOfPoint2f(*q.map { Point(it.x * mk.cols(), it.y * mk.rows()) }.toTypedArray()); val e = M + S.toDouble(); val d = MatOfPoint2f(Point(M.toDouble(), M.toDouble()), Point(e, M.toDouble()), Point(e, e), Point(M.toDouble(), e))
            val t = Imgproc.getPerspectiveTransform(p, d); val r = Mat(); Imgproc.warpPerspective(mk, r, t, Size(T.toDouble(), T.toDouble()), Imgproc.INTER_NEAREST); val b = ByteArray(T * T); r.get(0, 0, b); r.release(); t.release(); p.release(); d.release()
            val ext = IntArray(S)
            for (x in 0 until S) { var n = 0; var gap = 0; for (o in 0..(.14 * S).toInt()) { if (b[at(s, M + x, M - o)].toInt() != 0) { n = o; gap = 0 } else if (++gap > 4) break }; ext[x] = n }
            // كتابة متصلة معدّية من جوه لبره (مش سطر جوه وسطر بره)
            val z = 24; val m = Mat.zeros(2 * z, S, CvType.CV_8U); val mb = ByteArray(2 * z * S) { i -> val x = i % S; if (x in 6 until S - 6 && (f.bh[at(s, M + x, M - z + i / S)].toInt() and 255) > 15) 1 else 0 }; m.put(0, 0, mb)
            val lab = Mat(); val n = Imgproc.connectedComponents(m, lab, 8, CvType.CV_32S); val l = IntArray(2 * z * S); lab.get(0, 0, l); lab.release(); m.release()
            val lo = IntArray(n) { 99 }; val hi = IntArray(n) { -1 }
            for (i in l.indices) { val c = l[i]; if (c == 0) continue; val y = i / S; if (y < lo[c]) lo[c] = y; if (y > hi[c]) hi[c] = y }
            fun cuts(row: Int): Int { var c = 0; var last = -9; for (x in 0 until S) { val v = l[row * S + x]; if (v != 0 && lo[v] <= z - 7 && hi[v] >= z + 6 && ext[x] >= 5) { if (x - last > 3) c++; last = x } }; return c }
            val cn = min(cuts(z - 5), cuts(z + 4))
            // شرطات أقل تكفي لو الورقة مكمّلة بعد الخط بوضوح بطول الناحية كلها
            if (cn < 6 && !(cn >= 3 && ext.sorted()[S / 2] >= .05 * S)) continue
            // أوطى خط يغطي الورقة كلها (الطرفين مستقلين)
            val top = ext.maxOrNull() ?: 0; if (top < 6) continue
            var best = 1e9; var ba = 0; var bb = 0
            for (i in 0..top + 20 step 2) for (j in 0..top + 20 step 2) { if (i + j >= best) continue; var out = 0; for (x in 0 until S) if (ext[x] > i + (j - i) * x / S.toDouble() + 1) out++; if (out < .03 * S) { best = (i + j).toDouble(); ba = i; bb = j } }
            if (best > 1e8 || best / 2 > .12 * S) continue
            q = push2(q, s, ba / S.toDouble() + .004, bb / S.toDouble() + .004); lock[s] = true
        }
        mk.release(); return q
    }

    /** الناحية دي على حرف الصورة نفسها (الورقة أكبر من الكادر) */
    private fun atBorder(b: Array<Point>, s: Int): Boolean { val p = b[s]; val r = b[(s + 1) % 4]
        return max(p.x, r.x) < .015 || min(p.x, r.x) > .985 || max(p.y, r.y) < .015 || min(p.y, r.y) > .985 }

    /** نسخة 40: نخرج لبره لحد أول صف مفيهوش كلام مقطوع (بحد أقصى 7%) */
    private fun clear(f: Flatd, s: Int): Double {
        for (t in 0..34) {
            var c = 0; for (x in M + 10 until M + S - 10) if ((-1..1).any { (f.bh[at(s, x, M - t + it)].toInt() and 255) > 28 }) c++
            if (c < .035 * S) return max(.022, t.toDouble() / S + .008)
        }
        return .022
    }

    private fun push(q: Array<Point>, s: Int, f: Double) = push2(q, s, f, f)

    private fun push2(q: Array<Point>, s: Int, f: Double, g: Double): Array<Point> {
        val o = Array(4) { Point(q[it].x, q[it].y) }; val i = s; val j = (s + 1) % 4; val a = (s + 3) % 4; val b = (s + 2) % 4
        o[i] = Point((q[i].x + (q[i].x - q[a].x) * f).coerceIn(0.0, 1.0), (q[i].y + (q[i].y - q[a].y) * f).coerceIn(0.0, 1.0))
        o[j] = Point((q[j].x + (q[j].x - q[b].x) * g).coerceIn(0.0, 1.0), (q[j].y + (q[j].y - q[b].y) * g).coerceIn(0.0, 1.0)); return o
    }

    private fun quadArea(q: Array<Point>): Double { var s = 0.0; for (i in 0..3) { val a = q[i]; val b = q[(i + 1) % 4]; s += a.x * b.y - b.x * a.y }; return abs(s) / 2 }

    /** الناحية الجديدة أبعد لبره من القديمة قد إيه (أقل ركن) */
    private fun outward(q: Array<Point>, b: Array<Point>, s: Int): Double {
        val a = q[s]; val c = q[(s + 1) % 4]; val dx = c.x - a.x; val dy = c.y - a.y; val l = hypot(dx, dy) + 1e-9; val mx = q.sumOf { it.x } / 4; val my = q.sumOf { it.y } / 4
        val z = if ((mx - a.x) * -dy + (my - a.y) * dx > 0) -1 else 1
        return listOf(b[s], b[(s + 1) % 4]).minOf { z * ((it.x - a.x) * -dy + (it.y - a.y) * dx) / l }
    }
}
