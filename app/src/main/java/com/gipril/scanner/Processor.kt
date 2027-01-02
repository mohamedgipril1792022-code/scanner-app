package com.gipril.scanner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File
import java.util.Random
import kotlin.math.hypot
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.min

/**
 * خطوات المعالجة (نفس اللي اتجربت على صورك):
 * 1) نموذج ذكاء اصطناعي يحدد الورقة  2) تحديد الأربع أركان بخطوط مستقيمة
 * 3) مطّ الورقة لمستطيل  4) تبييض الخلفية وتسويد الكلام  5) لف الصفحة لو مقلوبة أو بالعرض
 */
object Processor {
    lateinit var net: CornerNet
    lateinit var seg: Segmenter
    /** ممكن يبقى null لو ماتحملش: نرجع للطريقة القديمة */
    var up: UpNet? = null
    /** نسخة 34: عدسة الأركان (اختياري) */
    var lens: LensNet? = null

    // ---------- تحميل الصورة بالاتجاه الصحيح ----------
    fun loadOriented(f: File, maxSide: Int = 2400): Bitmap {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        // نسخة 25: نفك الصورة بنص حجمها لو ده قريب من المطلوب (فك الـJPEG بالتصغير أسرع بكتير)
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= 0.9 * maxSide) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
            inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888
        })
        val rot = when (ExifInterface(f.path).getAttributeInt(
            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        var out = bmp
        val sc = maxSide.toFloat() / max(bmp.width, bmp.height)
        if (rot != 0f || sc < 1f) {
            val m = Matrix(); if (sc < 1f) m.postScale(sc, sc); m.postRotate(rot)
            out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (out !== bmp) bmp.recycle()
        }
        return out
    }

    /**
     * نسخة 25: صورة حبر فيها الخطوط الطويلة بس (رأسي و/أو أفقي، لحد ميل معين) من غير الكلام،
     * عشان البحث عن الخطوط (Hough) يبقى أسرع بكتير. الخطوط نفسها بتفضل زي ما هي.
     */
    private val lineK = 31
    private fun lineInk(ink: Mat, vert: Boolean, horiz: Boolean, slope: Double, k: Int = lineK): Mat {
        val out = Mat.zeros(ink.size(), ink.type())
        val d = 2 * Math.ceil(slope * k / 2).toInt() + 1
        for (v in booleanArrayOf(true, false)) {
            if ((v && !vert) || (!v && !horiz)) continue
            val a = Mat()
            Imgproc.dilate(ink, a, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, if (v) Size(d.toDouble(), 1.0) else Size(1.0, d.toDouble())))
            Imgproc.morphologyEx(a, a, Imgproc.MORPH_OPEN, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, if (v) Size(1.0, k.toDouble()) else Size(k.toDouble(), 1.0)))
            Core.bitwise_and(a, ink, a); Core.bitwise_or(out, a, out); a.release()
        }
        return out
    }
    private fun houghP(ink: Mat, segs: Mat, theta: Double, thr: Int, minLen: Double, gap: Double, vert: Boolean, horiz: Boolean, slope: Double, k: Int = lineK) {
        val li = lineInk(ink, vert, horiz, slope, k)
        Imgproc.HoughLinesP(li, segs, 1.0, theta, thr, minLen, gap); li.release()
    }

    // ---------- اكتشاف الأركان (نِسَب 0..1) ----------
    private fun normArea(q: Array<Point>) = Imgproc.contourArea(MatOfPoint2f(*q))

    /** شكل ينفع يبقى ورقة: مش شريط رفيع (زي سطرين كلام لوحدهم) ومش صغير أوي */
    private fun plausible(q: Array<Point>, w: Int, h: Int, minArea: Double): Boolean {
        if (normArea(q) < minArea) return false
        if (!Imgproc.isContourConvex(MatOfPoint(*q.map { Point(Math.round(it.x * 1000).toDouble(), Math.round(it.y * 1000).toDouble()) }.toTypedArray()))) return false
        val p = q.map { Point(it.x * w, it.y * h) }
        val pw = max(dist(p[0], p[1]), dist(p[3], p[2])); val ph = max(dist(p[0], p[3]), dist(p[1], p[2]))
        if (pw < 1 || ph < 1) return false
        val r = pw / ph
        return r > 1 / 3.0 && r < 3.0
    }

    /** كل أركان b جوه a (بسماحية صغيرة) */
    private fun contains(a: Array<Point>, b: Array<Point>): Boolean {
        val poly = MatOfPoint2f(*a.map { Point(it.x * 1000, it.y * 1000) }.toTypedArray())
        return b.all { Imgproc.pointPolygonTest(poly, Point(it.x * 1000, it.y * 1000), true) > -20.0 }
    }

    /**
     * نسخة 20: لو ركن من أركان نموذج الأركان جه جوه الورقة (فبيقص حتة منها ويميّل الكلام)،
     * وركن نموذج شكل الورقة في نفس الناحية واضح إنه برّاه، ناخد ركن نموذج الشكل.
     * بنوسّع بس عمرنا ما بنضيّق، فلو نموذج الشكل علّم الكلام بس (أصغر) مفيش حاجة بتتغير.
     */
    private fun widen(c: Array<Point>, m: Array<Point>, w: Int, h: Int): Array<Point> {
        val poly = MatOfPoint2f(*c.map { Point(it.x * 1000, it.y * 1000) }.toTypedArray())
        var changed = false
        val out = Array(4) { i ->
            val outside = Imgproc.pointPolygonTest(poly, Point(m[i].x * 1000, m[i].y * 1000), true) < -12.0
            if (outside) { changed = true; m[i] } else c[i]
        }
        if (!changed) return c
        val o = order(out.toList())
        return if (plausible(o, w, h, 0.08) && contains(o, c)) o else c
    }

    /**
     * نسخة 18: نموذج الأركان (CornerNet) هو الأساس.
     * نموذج الشكل (U2Net) ساعات بيعلّم الكلام بس مش الورقة (لو الورقة مالية الكادر وفيها سطرين)،
     * فمبقاش يلغي رأي نموذج الأركان إلا لو لقى ورقة أكبر منه وشايلاه جواها.
     * وأي شكل عبارة عن شريط رفيع أو صغير أوي بيترفض بدل ما يتقص عليه.
     */
    /**
     * نسخة 26: صورة شاشة (سكرين شوت من قارئ PDF مثلًا) أو صفحة متصدّرة رقمي، مش صورة كاميرا.
     * فيها صفوف كاملة لونها واحد بالظبط (شريط البرنامج فوق، الفاصل الرمادي بين الصفحات)، وده مستحيل في صورة كاميرا.
     * بنقسم الصورة عند تغيّر لون الخلفية ونختار أكبر حتة فاتحة (الصفحة)، ومن غير أي ميل أو منظور.
     */
    private fun digitalPage(bmp: Bitmap): Array<Point>? {
        val sc = minOf(1.0, 1200.0 / max(bmp.width, bmp.height))
        val small = if (sc < 1.0) Bitmap.createScaledBitmap(bmp, (bmp.width * sc).toInt(), (bmp.height * sc).toInt(), false) else bmp
        val rgba = Mat(); Utils.bitmapToMat(small, rgba); if (small !== bmp) small.recycle()
        val g = Mat(); Imgproc.cvtColor(rgba, g, Imgproc.COLOR_RGBA2GRAY); rgba.release()
        val w = g.cols(); val h = g.rows()
        val px = ByteArray(w * h); g.get(0, 0, px); g.release()
        // (من، لحد) في اتجاه واحد: الصفوف (أو الأعمدة) اللي لونها واحد، ومتوسطها
        fun split(n: Int, m: Int, diff: Int, at: (Int, Int) -> Int): Pair<Double, IntArray?> {
            val uni = BooleanArray(n); val lev = IntArray(n); val med = IntArray(n)
            var cnt = 0
            for (i in 0 until n) {
                var lo = 255; var hi = 0; val hist = IntArray(256)
                for (j in 0 until m) { val v = at(i, j); if (v < lo) lo = v; if (v > hi) hi = v; hist[v]++ }
                var acc = 0; var md = 0; while (md < 255 && acc + hist[md] < m / 2) { acc += hist[md]; md++ }
                med[i] = md
                if (hi - lo <= 6) { uni[i] = true; lev[i] = (lo + hi) / 2; cnt++ }
            }
            val frac = cnt.toDouble() / n
            // حتت متتالية: كل حتة ليها مستوى خلفية واحد
            val segs = ArrayList<IntArray>()   // من، لحد، مستوى
            var start = 0; var level = -1; var lastU = -1
            for (i in 0 until n) {
                if (!uni[i]) continue
                if (level < 0) { level = lev[i]; lastU = i; continue }
                // تغيير حقيقي في لون الخلفية: ٣ صفوف ورا بعض بنفس اللون الجديد (مش رعشة ضغط الصورة)
                val run = i + 2 < n && uni[i + 1] && uni[i + 2] && abs(lev[i + 1] - lev[i]) <= 2 && abs(lev[i + 2] - lev[i]) <= 2
                if (abs(lev[i] - level) >= diff && run && abs(lev[i + 1] - level) >= diff && abs(lev[i + 2] - level) >= diff) {
                    // الحد بين المستويين: أول صف وسيطه أقرب للمستوى الجديد
                    var b = lastU + 1
                    while (b < i && abs(med[b] - lev[i]) >= abs(med[b] - level)) b++
                    segs.add(intArrayOf(start, b - 1, level)); start = b; level = lev[i]
                }
                lastU = i
            }
            segs.add(intArrayOf(start, n - 1, maxOf(level, 0)))
            val best = segs.filter { it[2] >= 200 }.maxByOrNull { it[1] - it[0] }
            return frac to best
        }
        val (fr, rows) = split(h, w, 3) { y, x -> px[y * w + x].toInt() and 255 }
        if (fr < 0.08 || rows == null || rows[1] - rows[0] < 0.3 * h) return null
        val y0 = rows[0]; val y1 = rows[1]
        // يمين وشمال: بس لو فيه هامش لونه مختلف بوضوح (رمادي حوالين الصفحة)
        val (_, cols) = split(w, y1 - y0 + 1, 10) { x, y -> px[(y0 + y) * w + x].toInt() and 255 }
        val x0 = if (cols != null && cols[1] - cols[0] >= 0.5 * w) cols[0] else 0
        val x1 = if (cols != null && cols[1] - cols[0] >= 0.5 * w) cols[1] else w - 1
        return arrayOf(Point(x0.toDouble() / w, y0.toDouble() / h), Point((x1 + 1.0) / w, y0.toDouble() / h),
            Point((x1 + 1.0) / w, (y1 + 1.0) / h), Point(x0.toDouble() / w, (y1 + 1.0) / h))
    }

    /**
     * نسخة 34: كل ركن بنقص حواليه حتة (32% من طول الصورة) من نسخة 960، ونعكسها عشان كل الأركان تبقى زي «شمال فوق»،
     * والعدسة تقول مكان الركن الصح. مرتين، ومابنحرّكش الركن غير لو هي متأكدة.
     */
    private fun refine(bmp: Bitmap, q0: Array<Point>): Array<Point> {
        val net = lens ?: return q0
        val img = Mat(); val bgr = Mat(); val part = Mat()
        try {
            val sc = 960.0 / max(bmp.width, bmp.height)
            Utils.bitmapToMat(bmp, img); Imgproc.cvtColor(img, bgr, Imgproc.COLOR_RGBA2BGR); img.release()
            Imgproc.resize(bgr, bgr, Size(), sc, sc, if (sc < 1) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR)
            val w = bgr.cols().toDouble(); val h = bgr.rows().toDouble()
            val r = 0.16 * max(w, h); val k = 128 / (2 * r); val n = 128 * 128
            val mu = doubleArrayOf(.406, .456, .485); val sd = doubleArrayOf(.225, .224, .229)
            var q = Array(4) { Point(q0[it].x, q0[it].y) }
            val px = ByteArray(n * 3); val x = FloatArray(4 * 3 * n)
            repeat(2) {
                for (i in 0 until 4) {
                    val fx = i == 1 || i == 2; val fy = i >= 2
                    val m = Mat(2, 3, CvType.CV_64F)
                    m.put(0, 0, k, 0.0, 64 - k * q[i].x * w, 0.0, k, 64 - k * q[i].y * h)
                    Imgproc.warpAffine(bgr, part, m, Size(128.0, 128.0), Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(0.0, 0.0, 0.0)); m.release()
                    part.get(0, 0, px)
                    for (y in 0 until 128) for (xx in 0 until 128) {
                        val s = ((if (fy) 127 - y else y) * 128 + (if (fx) 127 - xx else xx)) * 3
                        for (c in 0 until 3) x[(i * 3 + c) * n + y * 128 + xx] = (((px[s + c].toInt() and 255) / 255.0 - mu[c]) / sd[c]).toFloat()
                    }
                }
                val o = net.run(x)
                q = Array(4) { i ->
                    var b = 0; val z = i * 1024
                    for (j in 0 until 1024) if (o[z + j] > o[z + b]) b = j
                    val top = o[z + b]; var all = 0.0; var near = 0.0; var cx = 0.0; var cy = 0.0
                    for (j in 0 until 1024) {
                        val p = Math.exp((o[z + j] - top).toDouble()); all += p
                        if (abs(j / 32 - b / 32) <= 3 && abs(j % 32 - b % 32) <= 3) { near += p; cx += p * (j % 32 + .5) / 32; cy += p * (j / 32 + .5) / 32 }
                    }
                    if (near / all <= 0.95) q[i] else {
                        val dx = (cx / near - .5) * 2 * r * (if (i == 1 || i == 2) -1 else 1); val dy = (cy / near - .5) * 2 * r * (if (i >= 2) -1 else 1)
                        Point((q[i].x + dx / w).coerceIn(0.0, 1.0), (q[i].y + dy / h).coerceIn(0.0, 1.0))
                    }
                }
            }
            val o = order(q.toList())
            return if (plausible(o, bmp.width, bmp.height, 0.08)) o else q0
        } catch (e: Throwable) { return q0 } finally { img.release(); bgr.release(); part.release() }
    }

    fun detect(bmp: Bitmap): Array<Point> {
        val full = arrayOf(Point(0.0, 0.0), Point(1.0, 0.0), Point(1.0, 1.0), Point(0.0, 1.0))
        return try {
            val bw = bmp.width; val bh = bmp.height
            val sc = 900.0 / max(bw, bh)
            val ww = (bw * sc).toInt(); val wh = (bh * sc).toInt()
            // 1) نموذج الأركان
            var cn: Array<Point>? = null
            try {
                val (pts, score) = net.detect(bmp)
                if (score > 0.5f) {
                    val c = pts.map { order(it.toList()) }.filter { plausible(it, bw, bh, 0.08) }.map { refine(bmp, it) }
                    // نسخة 41: لو الاقتراحين مختلفين، اللي واقف على حرف ورقة حقيقي ومش قاطع كلام هو اللي يكسب
                    cn = if (c.size < 2 || (0..3).all { hypot(c[0][it].x - c[1][it].x, c[0][it].y - c[1][it].y) < 0.012 }) c.firstOrNull() else {
                        val m = Mat(); Utils.bitmapToMat(bmp, m); try { Sides.pick(m, c) } finally { m.release() }
                    }
                }
            } catch (e: Throwable) { }
            // 2) نموذج شكل الورقة
            var mq: Array<Point>? = null
            try {
                val m320 = seg.mask(bmp)
                val m = Mat(); Imgproc.resize(m320, m, Size(ww.toDouble(), wh.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
                m320.release()
                val u = Mat(); Core.inRange(m, Scalar(31.0), Scalar(219.0), u)
                val unsure = Core.countNonZero(u).toDouble() / (ww * wh)
                u.release()
                if (unsure < 0.1) {
                    val b = Mat(); Imgproc.threshold(m, b, 127.0, 255.0, Imgproc.THRESH_BINARY)
                    fitQuad(b)?.let { q -> Array(4) { Point(q[it].x / ww, q[it].y / wh) } }
                        ?.takeIf { plausible(it, bw, bh, 0.15) }?.let { mq = it }
                    b.release()
                }
                m.release()
            } catch (e: Throwable) { }
            val c = cn
            if (c != null) {
                val mm = mq ?: return c
                // نسخة 31: كانت 1.3، وكانت بتاخد الرزمة كلها بدل الورقة اللي فوق
                if (normArea(mm) > 2.0 * normArea(c) && contains(mm, c)) return mm
                // نسخة 22: مبقيناش نوسّع ناحية نموذج الشكل (كان بيدخّل الورق اللي تحت)؛ الحرف المقصوص بيتصلح بـ fitToPrint
                return c
            }
            // 3) الورقة الفاتحة عن الخلفية الأغمق
            var oq: Array<Point>? = null
            try {
                val small = Bitmap.createScaledBitmap(bmp, ww, wh, true)
                val rgba = Mat(); Utils.bitmapToMat(small, rgba); if (small !== bmp) small.recycle()
                val g = Mat(); Imgproc.cvtColor(rgba, g, Imgproc.COLOR_RGBA2GRAY)
                rgba.release()
                Imgproc.morphologyEx(g, g, Imgproc.MORPH_CLOSE, Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(15.0, 15.0)))
                Imgproc.GaussianBlur(g, g, Size(5.0, 5.0), 0.0)
                val b = Mat(); Imgproc.threshold(g, b, 0.0, 255.0, Imgproc.THRESH_BINARY + Imgproc.THRESH_OTSU)
                Imgproc.morphologyEx(b, b, Imgproc.MORPH_OPEN, Mat.ones(9, 9, CvType.CV_8U))
                fitQuad(b)?.let { q -> Array(4) { Point(q[it].x / ww, q[it].y / wh) } }
                    ?.takeIf { plausible(it, bw, bh, 0.15) }?.let { oq = it }
                g.release(); b.release()
            } catch (e: Throwable) { }
            val mm = mq; val oo = oq
            when {
                mm != null && oo != null -> if (normArea(oo) > normArea(mm) && contains(oo, mm)) oo else mm
                mm != null -> mm
                oo != null -> oo
                else -> full
            }
        } catch (e: Throwable) { full }
    }

    fun order(p: List<Point>): Array<Point> {
        val tl = p.minBy { it.x + it.y }; val br = p.maxBy { it.x + it.y }
        val tr = p.minBy { it.y - it.x }; val bl = p.maxBy { it.y - it.x }
        return arrayOf(tl, tr, br, bl)
    }

    private fun inter(l1: DoubleArray, l2: DoubleArray): Point? {
        val det = l1[0] * (-l2[1]) - (-l2[0]) * l1[1]
        if (abs(det) < 1e-9) return null
        val bx = l2[2] - l1[2]; val by = l2[3] - l1[3]
        val t = (bx * (-l2[1]) - (-l2[0]) * by) / det
        return Point(l1[2] + t * l1[0], l1[3] + t * l1[1])
    }

    private fun fitQuad(m: Mat): Array<Point>? {
        val h = m.rows(); val w = m.cols()
        val cs = ArrayList<MatOfPoint>()
        Imgproc.findContours(m.clone(), cs, Mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_NONE)
        if (cs.isEmpty()) return null
        val c = cs.maxBy { Imgproc.contourArea(it) }
        val area = Imgproc.contourArea(c)
        if (area < 0.15 * h * w) return null
        val pts = c.toArray()
        val hi = MatOfInt(); Imgproc.convexHull(c, hi)
        val hull = MatOfPoint2f(*hi.toArray().map { pts[it] }.toTypedArray())
        val peri = Imgproc.arcLength(hull, true)
        var ap: Array<Point>? = null
        for (i in 0 until 30) {
            val eps = 0.01 + i * (0.09 / 29)
            val out = MatOfPoint2f(); Imgproc.approxPolyDP(hull, out, eps * peri, true)
            if (out.rows() == 4) { ap = out.toArray(); break }
        }
        if (ap == null) return null
        val q = order(ap.toList())

        // كل ضلع = خط مستقيم يتفصّل على نقط الحافة (يتجاهل انحناء الأركان)
        val lines = ArrayList<DoubleArray>()
        for (k in 0 until 4) {
            val p = q[k]; val r = q[(k + 1) % 4]
            val dx = r.x - p.x; val dy = r.y - p.y; val len = sqrt(dx * dx + dy * dy)
            val ux = dx / len; val uy = dy / len; val nx = -uy; val ny = ux
            val sel = pts.filter {
                val rx = it.x - p.x; val ry = it.y - p.y
                val t = (rx * ux + ry * uy) / len; val d = abs(rx * nx + ry * ny)
                t > 0.15 && t < 0.85 && d < 0.03 * len + 4
            }
            if (sel.size < 20) { lines.add(doubleArrayOf(ux, uy, p.x, p.y)); continue }
            val line = Mat()
            Imgproc.fitLine(MatOfPoint2f(*sel.toTypedArray()), line, Imgproc.DIST_HUBER, 0.0, 0.01, 0.01)
            lines.add(doubleArrayOf(line.get(0, 0)[0], line.get(1, 0)[0], line.get(2, 0)[0], line.get(3, 0)[0]))
        }
        val qq = ArrayList<Point>()
        for (k in 0 until 4) qq.add(inter(lines[(k + 3) % 4], lines[k]) ?: return q)
        val qi = MatOfPoint(*qq.map { Point(Math.round(it.x).toDouble(), Math.round(it.y).toDouble()) }.toTypedArray())
        if (!Imgproc.isContourConvex(qi)) return q
        if (Imgproc.contourArea(MatOfPoint2f(*qq.toTypedArray())) > 1.3 * Imgproc.contourArea(MatOfPoint2f(*q))) return q
        return order(qq.map { Point(it.x.coerceIn(0.0, w.toDouble()), it.y.coerceIn(0.0, h.toDouble())) })
    }

    // ---------- مطّ لمستطيل ----------
    private fun dist(a: Point, b: Point) = sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y))

    fun warp(img: Mat, q: Array<Point>, snapA4: Boolean = true): Mat {
        val (tl, tr, br, bl) = q
        val w = max(dist(tr, tl), dist(br, bl)).toInt()
        var h = max(dist(bl, tl), dist(br, tr)).toInt()
        // مقاس A4 (نسخة 27: مش للكروت الصغيرة زي البطاقة، كانت بتتمط)
        if (snapA4 && abs(h.toDouble() / w - 1.414) < 0.18) h = (w * 1.414).toInt()
        val src = MatOfPoint2f(tl, tr, br, bl)
        val dst = MatOfPoint2f(Point(0.0, 0.0), Point(w.toDouble(), 0.0), Point(w.toDouble(), h.toDouble()), Point(0.0, h.toDouble()))
        val mtx = Imgproc.getPerspectiveTransform(src, dst)
        val out = Mat()
        Imgproc.warpPerspective(img, out, mtx, Size(w.toDouble(), h.toDouble()), Imgproc.INTER_CUBIC, Core.BORDER_REPLICATE)
        src.release(); dst.release(); mtx.release()
        return out
    }

    // ---------- تبييض الخلفية وتسويد الكلام ----------
    fun enhance(rgba: Mat, targetW: Int = 1600): Mat {
        val g = Mat()
        if (rgba.channels() == 1) rgba.copyTo(g) else Imgproc.cvtColor(rgba, g, Imgproc.COLOR_RGBA2GRAY)
        // الخلفية تتقاس محليًا علشان ظل الإيد أو الموبايل يتشال من غير بقع
        val sm = Mat(); Imgproc.resize(g, sm, Size(), 0.25, 0.25, Imgproc.INTER_AREA)
        val bg = Mat()
        Imgproc.morphologyEx(sm, bg, Imgproc.MORPH_CLOSE, Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(9.0, 9.0)))
        sm.release()
        Imgproc.medianBlur(bg, bg, 7)
        Imgproc.GaussianBlur(bg, bg, Size(0.0, 0.0), 1.5)
        Imgproc.resize(bg, bg, g.size(), 0.0, 0.0, Imgproc.INTER_CUBIC)
        val n = Mat(); Core.divide(g, bg, n, 255.0)
        g.release(); bg.release()
        // نسخة 23: نصغّر الأول وبعدين نظبط الدرجات (نفس النتيجة تقريبًا وأسرع بكتير)
        val s = targetW.toDouble() / n.cols()
        Imgproc.resize(n, n, Size(), s, s, if (s > 1) Imgproc.INTER_CUBIC else Imgproc.INTER_AREA)
        val f = Mat(); n.convertTo(f, CvType.CV_32F, 1.0 / 255)
        n.release()
        Core.subtract(f, Scalar(0.25), f); Core.multiply(f, Scalar(1.0 / 0.67), f)
        Core.max(f, Scalar(0.0), f); Core.min(f, Scalar(1.0), f)
        val bl = Mat(); Imgproc.GaussianBlur(f, bl, Size(0.0, 0.0), 1.2)
        Core.addWeighted(f, 1.5, bl, -0.5, 0.0, f)
        bl.release()
        Core.max(f, Scalar(0.0), f); Core.min(f, Scalar(1.0), f)
        val out = Mat(); f.convertTo(out, CvType.CV_8U, 255.0)
        f.release()
        return out
    }

    // ---------- التدوير التلقائي ----------
    private fun linesScore(ink: Mat): Double {
        val r = Mat(); Core.reduce(ink, r, 1, Core.REDUCE_SUM, CvType.CV_64F)
        val m = MatOfDouble(); val sd = MatOfDouble(); Core.meanStdDev(r, m, sd)
        return sd.get(0, 0)[0] / (m.get(0, 0)[0] + 1e-6)
    }

    /** موجب = الصفحة معدولة (خط الكتابة التقيل بيبقى في النص التحتاني من السطر) */
    private fun upDownScore(ink: Mat): Double {
        val h = ink.rows(); val w = ink.cols()
        val blob = Mat()
        Imgproc.morphologyEx(ink, blob, Imgproc.MORPH_CLOSE, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(25.0, 1.0)))
        val labels = Mat(); val stats = Mat(); val cent = Mat()
        val n = Imgproc.connectedComponentsWithStats(blob, labels, stats, cent, 8, CvType.CV_32S)
        var votes = 0.0
        val prof = Mat()
        for (k in 1 until n) {
            val x = stats.get(k, Imgproc.CC_STAT_LEFT)[0].toInt(); val y = stats.get(k, Imgproc.CC_STAT_TOP)[0].toInt()
            val cw = stats.get(k, Imgproc.CC_STAT_WIDTH)[0].toInt(); val ch = stats.get(k, Imgproc.CC_STAT_HEIGHT)[0].toInt()
            // نسخة 21: السطور القصيرة كمان بتصوّت (كانت صفحة بالعرض بتتلف بالمقلوب)
            if (cw < 0.04 * w || ch < 8 || ch > 0.06 * h || cw < 3 * ch) continue
            Core.reduce(ink.submat(y, y + ch, x, x + cw), prof, 1, Core.REDUCE_SUM, CvType.CV_64F)
            val p = DoubleArray(ch) { prof.get(it, 0)[0] }
            if (p.sum() == 0.0) continue
            var best = -1.0; var peak = 0
            for (i in 0 until ch) {
                val v = 0.25 * p[maxOf(0, i - 1)] + 0.5 * p[i] + 0.25 * p[minOf(ch - 1, i + 1)]
                if (v > best) { best = v; peak = i }
            }
            val c = (peak + 0.5) / ch - 0.5
            votes += Math.signum(c) * minOf(abs(c), 0.3) * cw
        }
        return votes / w
    }

    /** عدد سطور الكلام الأفقية الواضحة */
    private fun countLines(ink: Mat): Int {
        val h = ink.rows(); val w = ink.cols()
        val blob = Mat()
        Imgproc.morphologyEx(ink, blob, Imgproc.MORPH_CLOSE, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(25.0, 1.0)))
        val labels = Mat(); val stats = Mat(); val cent = Mat()
        val n = Imgproc.connectedComponentsWithStats(blob, labels, stats, cent, 8, CvType.CV_32S)
        var k = 0
        for (i in 1 until n) {
            val cw = stats.get(i, Imgproc.CC_STAT_WIDTH)[0]; val ch = stats.get(i, Imgproc.CC_STAT_HEIGHT)[0]
            if (cw >= 0.15 * w && ch >= 8 && ch <= 0.06 * h && cw > 3 * ch) k++
        }
        blob.release(); labels.release(); stats.release(); cent.release()
        return k
    }

    /** نسخة 34: اللفة المطلوبة (مع الساعة) حسب الموديل، أو null لو الكلام قليل أو الموديل مش متأكد */
    private fun upTurn(g: Mat): Int? {
        val net = up ?: return null
        try {
            val s = 1000.0 / min(g.cols(), g.rows())
            val a = Mat(); Imgproc.resize(g, a, Size(), s, s, Imgproc.INTER_AREA)
            val n = 192; val step = 160
            val list = ArrayList<Pair<Double, ByteArray>>()
            var y = 0
            while (y + n <= a.rows()) {
                var x = 0
                while (x + n <= a.cols()) {
                    val b = ByteArray(n * n); val c = a.submat(y, y + n, x, x + n).clone(); c.get(0, 0, b); c.release()
                    val dark = b.count { (it.toInt() and 255) < 175 } / (n * n).toDouble()
                    // أغمق من كده يبقى مش كلام (ختم مليان أو سواد)
                    if (dark > 0.02 && dark < 0.5) list.add(Pair(dark, b))
                    x += step
                }
                y += step
            }
            a.release()
            if (list.size < 3) return null
            val top = list.sortedByDescending { it.first }.take(24)
            val inp = FloatArray(top.size * n * n)
            for ((k, p) in top.withIndex()) for (i in 0 until n * n) inp[k * n * n + i] = (255 - (p.second[i].toInt() and 255)) / 255f
            val v = net.vote(inp, top.size)
            val best = v.indices.maxByOrNull { v[it] }!!
            val second = v.indices.filter { it != best }.maxOf { v[it] }
            // مش متأكد: لو معدولة سيبها، غير كده الطريقة القديمة
            // وحتت قليلة (صفحة شبه فاضية) محتاجة تأكيد أكتر
            if (v[best] - second < (if (top.size < 10) 1.5 else 0.8)) return null
            return (360 - 90 * best) % 360
        } catch (e: Throwable) { return null }
    }

    /** الحبر من غير خطوط الجداول والبراويز */
    private fun noRules(ink: Mat): Mat {
        val a = Mat(); Imgproc.morphologyEx(ink, a, Imgproc.MORPH_OPEN, Mat.ones(1, 60, CvType.CV_8U))
        val b = Mat(); Imgproc.morphologyEx(ink, b, Imgproc.MORPH_OPEN, Mat.ones(60, 1, CvType.CV_8U))
        Core.max(a, b, a); b.release()
        Imgproc.dilate(a, a, Mat.ones(5, 5, CvType.CV_8U))
        val out = Mat(); Core.subtract(ink, a, out); a.release()
        return out
    }

    /** نسخة 34: الكشوف والجداول كانت بتطلع بالجنب لأن خطوط الجدول بتلخبط العدّ. هنا بنبص على شكل الكلمات نفسها */
    private fun sideways(ink: Mat): Boolean {
        val b = noRules(ink)
        Imgproc.dilate(b, b, Mat.ones(7, 7, CvType.CV_8U))
        val lab = Mat(); val st = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(b, lab, st, cen, 8, CvType.CV_32S)
        b.release(); lab.release(); cen.release()
        var hz = 0; var vt = 0
        for (k in 1 until n) {
            val w = st.get(k, Imgproc.CC_STAT_WIDTH)[0]; val h = st.get(k, Imgproc.CC_STAT_HEIGHT)[0]
            if (min(w, h) < 10 || max(w, h) < 24) continue
            if (w > 1.6 * h) hz++ else if (h > 1.6 * w) vt++
        }
        st.release()
        return vt >= 20 && vt > 1.8 * hz
    }

    /**
     * نسخة 18: التدوير التلقائي بقى حذر.
     * مبيقلبش الصفحة 180 أبداً (الصور من الكاميرا بتبقى معدولة، والتخمين كان بيغلط في الكلام العربي).
     * وبيلف 90 بس لو الكلام كله واضح إنه رأسي (أربع سطور على الأقل)، مش صفحة فيها سطر أو اتنين.
     */
    fun autoRotateDeg(g: Mat, small: Boolean = false): Int {
        upTurn(g)?.let { return it }
        val s = 1000.0 / g.cols()
        val sm = Mat(); Imgproc.resize(g, sm, Size(), s, s, Imgproc.INTER_AREA)
        val ink = Mat()
        Imgproc.adaptiveThreshold(sm, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        sm.release()
        val ink90 = Mat(); Core.rotate(ink, ink90, Core.ROTATE_90_CLOCKWISE)
        val l0 = countLines(ink); val l90 = countLines(ink90)
        val side = sideways(ink)
        val rot90 = side || (l90 >= 4 && l90 > 1.5 * l0 && linesScore(ink90) > linesScore(ink) * 1.15)
        val up = if (!rot90) 0.0 else if (side) { val c = noRules(ink90); val u = upDownScore(c); c.release(); u } else upDownScore(ink90)
        ink.release(); ink90.release()
        // نسخة 27: كارت صغير في الصورة (زي البطاقة) شكله بالعرض دايمًا: لو طالع بالطول بنلفه
        val ar = g.rows().toDouble() / g.cols()
        val card = small && !rot90 && ar in 1.45..1.75
        if (card) {
            val k = Mat(); Imgproc.resize(g, k, Size(), s, s, Imgproc.INTER_AREA)
            val ik = Mat(); Imgproc.adaptiveThreshold(k, ik, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0); k.release()
            val i9 = Mat(); Core.rotate(ik, i9, Core.ROTATE_90_CLOCKWISE); ik.release()
            val u = upDownScore(i9); i9.release()
            return if (u < 0) 270 else 90
        }
        return when {
            !rot90 -> 0
            up < 0 -> 270
            else -> 90
        }
    }

    /** يلف الصفحة بالدرجات (مع عقارب الساعة) */
    fun rotateBy(g: Mat, deg: Int): Mat {
        val code = when ((deg % 360 + 360) % 360) {
            90 -> Core.ROTATE_90_CLOCKWISE
            180 -> Core.ROTATE_180
            270 -> Core.ROTATE_90_COUNTERCLOCKWISE
            else -> return g
        }
        val out = Mat(); Core.rotate(g, out, code)
        return out
    }

    /** يقص الصفحة على حدود المحتوى بعد التعديل (زي كام سكانر) */
    fun cropContent(g: Mat, margin: Double = 0.03): Mat {
        val ink = Mat(); Imgproc.threshold(g, ink, 127.0, 255.0, Imgproc.THRESH_BINARY_INV)
        Imgproc.morphologyEx(ink, ink, Imgproc.MORPH_OPEN, Mat.ones(3, 3, CvType.CV_8U))
        val pts = Mat(); Core.findNonZero(ink, pts)
        if (pts.rows() < 100) return g
        val w = g.cols(); val h = g.rows()
        val xs = IntArray(pts.rows()); val ys = IntArray(pts.rows())
        val buf = IntArray(pts.rows() * 2); pts.get(0, 0, buf)
        for (i in 0 until pts.rows()) { xs[i] = buf[i * 2]; ys[i] = buf[i * 2 + 1] }
        xs.sort(); ys.sort()
        val k0 = (xs.size * 0.0005).toInt(); val k1 = xs.size - 1 - k0
        val m = (margin * w).toInt()
        val x0 = maxOf(0, xs[k0] - m); val x1 = minOf(w, xs[k1] + m)
        val y0 = maxOf(0, ys[k0] - m); val y1 = minOf(h, ys[k1] + m)
        if (x1 - x0 < w * 0.3 || y1 - y0 < h * 0.3) return g
        return g.submat(y0, y1, x0, x1).clone()
    }

    /** يشيل الظلال والورق اللي تحت اللي لازق في حرف الصفحة (زي كام سكانر) */
    fun edgeClean(g: Mat, band: Double = 0.05): Mat {
        val h = g.rows(); val w = g.cols()
        val dark = Mat(); Imgproc.threshold(g, dark, 139.0, 1.0, Imgproc.THRESH_BINARY_INV)
        Imgproc.dilate(dark, dark, Mat.ones(5, 5, CvType.CV_8U))
        val labels = Mat(); val stats = Mat(); val cent = Mat()
        val n = Imgproc.connectedComponentsWithStats(dark, labels, stats, cent, 8, CvType.CV_32S)
        val bx = (w * band).toInt(); val by = (h * band).toInt()
        val kill = BooleanArray(n)
        var any = false
        for (k in 1 until n) {
            val x = stats.get(k, Imgproc.CC_STAT_LEFT)[0].toInt(); val y = stats.get(k, Imgproc.CC_STAT_TOP)[0].toInt()
            val cw = stats.get(k, Imgproc.CC_STAT_WIDTH)[0].toInt(); val ch = stats.get(k, Imgproc.CC_STAT_HEIGHT)[0].toInt()
            val touches = x <= 1 || y <= 1 || x + cw >= w - 1 || y + ch >= h - 1
            if (!touches) continue
            val inBand = x + cw <= bx || x >= w - bx || y + ch <= by || y >= h - by
            if (inBand) { kill[k] = true; any = true }
        }
        if (!any) return g
        val lab = IntArray(w * h); labels.get(0, 0, lab)
        val px = ByteArray(w * h); g.get(0, 0, px)
        for (i in 0 until w * h) if (kill[lab[i]]) px[i] = 255.toByte()
        val out = Mat(h, w, CvType.CV_8U); out.put(0, 0, px)
        return out
    }

    fun trim(g: Mat, frac: Double): Mat {
        val dy = (g.rows() * frac).toInt(); val dx = (g.cols() * frac).toInt()
        return g.submat(dy, g.rows() - dy, dx, g.cols() - dx).clone()
    }

    // ---------- تعديل الميل من السطور ----------
    fun deskew(gray: Mat, maxDeg: Double = 15.0): Mat {
        val s = 600.0 / gray.cols()
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        // نسخة 23: بدل ما نلف الصورة كلها 121 مرة، بنحسب كل نقطة حبر هتقع في أنهي سطر لو اتلفت (نفس النتيجة وأسرع بكتير)
        val iw = ink.cols(); val ih = ink.rows()
        val px = ByteArray(iw * ih); ink.get(0, 0, px); g.release(); ink.release()
        var np = 0
        for (v in px) if (v.toInt() != 0) np++
        val xs = FloatArray(np); val ys = FloatArray(np)
        val cx = iw / 2.0; val cy = ih / 2.0
        run { var k = 0; for (i in px.indices) if (px[i].toInt() != 0) { xs[k] = (i % iw - cx).toFloat(); ys[k] = (i / iw - cy).toFloat(); k++ } }
        var best = -1.0; var bestA = 0.0
        val rows = DoubleArray(ih)
        var a = -maxDeg
        while (a <= maxDeg + 1e-6) {
            java.util.Arrays.fill(rows, 0.0)
            val rad = Math.toRadians(a); val sn = sin(rad); val cs = cos(rad)
            for (k in 0 until np) {
                val x = xs[k]; val y = ys[k]
                val xr = cs * x + sn * y + cx
                if (xr < 0 || xr > iw - 1) continue
                val yr = -sn * x + cs * y + cy
                if (yr < 0 || yr > ih - 1) continue
                val y0 = yr.toInt(); val f = yr - y0
                rows[y0] += 1 - f
                if (y0 + 1 < ih) rows[y0 + 1] += f
            }
            var m = 0.0; for (v in rows) m += v; m /= ih
            var vv = 0.0; for (v in rows) vv += (v - m) * (v - m)
            if (vv > best) { best = vv; bestA = a }
            a += 0.25
        }
        if (abs(bestA) < 0.2) return gray
        val out = Mat()
        Imgproc.warpAffine(gray, out, Imgproc.getRotationMatrix2D(Point(gray.cols() / 2.0, gray.rows() / 2.0), bestA, 1.0),
            gray.size(), Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        return geoAffine(Imgproc.getRotationMatrix2D(Point(gray.cols() / 2.0, gray.rows() / 2.0), bestA, 1.0), out)
    }

    private class Fit(val a: Double, val b: Double, val n: Int)

    private fun robustLin(x: DoubleArray, y: DoubleArray, thr: Double): Fit {
        val n = x.size
        if (n < 3) return Fit(0.0, 0.0, 0)
        val rnd = Random(0)
        var best: BooleanArray? = null; var bestN = -1
        repeat(300) {
            val i = rnd.nextInt(n); var j = rnd.nextInt(n); if (j == i) j = (i + 1) % n
            if (abs(x[j] - x[i]) < 1e-3) return@repeat
            val b = (y[j] - y[i]) / (x[j] - x[i]); val a = y[i] - b * x[i]
            val inl = BooleanArray(n) { abs(y[it] - (a + b * x[it])) < thr }
            val c = inl.count { it }
            if (c > bestN) { bestN = c; best = inl }
        }
        val inl = best ?: return Fit(0.0, 0.0, 0)
        // least squares on inliers
        var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0; var k = 0
        for (i in 0 until n) if (inl[i]) { sx += x[i]; sy += y[i]; sxx += x[i] * x[i]; sxy += x[i] * y[i]; k++ }
        val den = k * sxx - sx * sx
        if (k < 2 || abs(den) < 1e-9) return Fit(0.0, 0.0, 0)
        val b = (k * sxy - sx * sy) / den; val a = (sy - b * sx) / k
        return Fit(a, b, k)
    }

    private fun percentile(v: DoubleArray, p: Double): Double {
        val s = v.sorted(); val pos = (s.size - 1) * p / 100.0
        val lo = pos.toInt(); val hi = minOf(lo + 1, s.size - 1)
        return s[lo] + (s[hi] - s[lo]) * (pos - lo)
    }

    /**
     * minLean > 0: يشتغل بس لو هامش الكلام (حافة السطور) لسه مايل أكتر من كده.
     * نسخة 20: لو هامش واحد بس واضح (زي الكلام العربي: اليمين مستقيم والشمال مش منتظم)
     * بنعدل على الهامش ده والناحية التانية موازية له.
     */
    fun straighten(gray: Mat, useMargins: Boolean = true, minLean: Double = 0.0): Mat? {
        val w0 = gray.cols(); val h0 = gray.rows(); val s = 1000.0 / w0
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val wd = g.cols().toDouble(); val hd = g.rows().toDouble()
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        val k = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(25.0, 1.0))
        val blob = Mat()
        Imgproc.morphologyEx(ink, blob, Imgproc.MORPH_CLOSE, k)
        Imgproc.morphologyEx(blob, blob, Imgproc.MORPH_OPEN, k)
        val cs = ArrayList<MatOfPoint>()
        Imgproc.findContours(blob, cs, Mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_NONE)
        val sl = ArrayList<Double>(); val cc = ArrayList<Double>(); val xl = ArrayList<Double>()
        val xr = ArrayList<Double>(); val ww = ArrayList<Double>()
        var by0 = Double.MAX_VALUE; var by1 = 0.0
        val line = Mat()
        for (c in cs) {
            val r = Imgproc.boundingRect(c)
            if (r.width < 0.3 * wd || r.height > 0.06 * hd) continue
            val p = c.toArray()
            Imgproc.fitLine(MatOfPoint2f(*p), line, Imgproc.DIST_L2, 0.0, 0.01, 0.01)
            val vx = line.get(0, 0)[0]; val vy = line.get(1, 0)[0]
            val x0 = line.get(2, 0)[0]; val y0 = line.get(3, 0)[0]
            if (abs(vx) < 1e-6 || abs(vy / vx) > 0.15) continue
            val slope = vy / vx
            sl.add(slope); cc.add(y0 - slope * x0)
            xl.add(p.minOf { it.x }); xr.add(p.maxOf { it.x }); ww.add(r.width.toDouble())
            by0 = minOf(by0, r.y.toDouble()); by1 = maxOf(by1, (r.y + r.height).toDouble())
        }
        if (sl.size < 5) return null
        val ymid = DoubleArray(sl.size) { cc[it] + sl[it] * wd / 2 }
        val f = robustLin(ymid, sl.toDoubleArray(), 0.012)
        if (f.n < 4) return null
        val ytop = percentile(ymid, 3.0); val ybot = percentile(ymid, 97.0)
        val stop = f.a + f.b * ytop; val sbot = f.a + f.b * ybot
        val maxW = ww.max()
        val idx = ww.indices.filter { ww[it] > 0.6 * maxW }
        val yl = DoubleArray(idx.size) { ymid[idx[it]] }
        val fr = robustLin(yl, DoubleArray(idx.size) { xr[idx[it]] }, 6.0)
        val fl = robustLin(yl, DoubleArray(idx.size) { xl[idx[it]] }, 6.0)
        fun hy(yc: Double, s2: Double, x: Double) = yc + s2 * (x - wd / 2)
        fun isect(yc: Double, s2: Double, a0: Double, b0: Double): Point {
            val y = (yc + s2 * (a0 - wd / 2)) / (1 - s2 * b0); return Point(a0 + b0 * y, y)
        }
        if (minLean > 0) {
            val lean = maxOf(if (fr.n >= 4) abs(fr.b) else 0.0, if (fl.n >= 4) abs(fl.b) else 0.0)
            if (lean < minLean) return null
        }
        val one = if (fr.n >= fl.n) fr else fl
        val ym0 = (ytop + ybot) / 2
        val src: Array<Point> = if (useMargins && fr.n >= 4 && fl.n >= 4) arrayOf(
            isect(ytop, stop, fl.a, fl.b), isect(ytop, stop, fr.a, fr.b),
            isect(ybot, sbot, fr.a, fr.b), isect(ybot, sbot, fl.a, fl.b))
        else if (useMargins && one.n >= 5) {
            val la = wd * 0.1 - one.b * ym0; val ra = wd * 0.9 - one.b * ym0
            arrayOf(isect(ytop, stop, la, one.b), isect(ytop, stop, ra, one.b),
                isect(ybot, sbot, ra, one.b), isect(ybot, sbot, la, one.b))
        } else {
            val a1 = wd * 0.1; val a2 = wd * 0.9
            arrayOf(Point(a1, hy(ytop, stop, a1)), Point(a2, hy(ytop, stop, a2)),
                Point(a2, hy(ybot, sbot, a2)), Point(a1, hy(ybot, sbot, a1)))
        }
        val w = (dist(src[1], src[0]) + dist(src[2], src[3])) / 2
        val h = (dist(src[3], src[0]) + dist(src[2], src[1])) / 2
        val cx = src.sumOf { it.x } / 4; val cy = src.sumOf { it.y } / 4
        val dst = arrayOf(Point(cx - w / 2, cy - h / 2), Point(cx + w / 2, cy - h / 2),
            Point(cx + w / 2, cy + h / 2), Point(cx - w / 2, cy + h / 2))
        val mtx = Imgproc.getPerspectiveTransform(
            MatOfPoint2f(*src.map { Point(it.x / s, it.y / s) }.toTypedArray()),
            MatOfPoint2f(*dst.map { Point(it.x / s, it.y / s) }.toTypedArray()))
        val corners = MatOfPoint2f(Point(0.0, 0.0), Point(w0.toDouble(), 0.0), Point(w0.toDouble(), h0.toDouble()), Point(0.0, h0.toDouble()))
        val moved = MatOfPoint2f(); Core.perspectiveTransform(corners, moved, mtx)
        val a = corners.toArray(); val bb = moved.toArray()
        for (i in 0 until 4) if (abs(a[i].x - bb[i].x) > 0.25 * w0 || abs(a[i].y - bb[i].y) > 0.25 * w0) return null
        // التعديل مايزقّش سطور الكلام برّه الصفحة.
        // نسخة 21: بنقيس على السطور بس؛ في 20 كان بيحسب ظل وحواف الورق اللي تحت، فكان بيوقف التعديل كتير
        val box = MatOfPoint2f(Point(xl.min(), by0), Point(xr.max(), by0), Point(xr.max(), by1), Point(xl.min(), by1))
        val ms = Imgproc.getPerspectiveTransform(MatOfPoint2f(*src), MatOfPoint2f(*dst))
        val mb = MatOfPoint2f(); Core.perspectiveTransform(box, mb, ms)
        if (mb.toArray().any { it.x < 0 || it.y < 0 || it.x > wd || it.y > hd }) return null
        val out = Mat()
        Imgproc.warpPerspective(gray, out, mtx, Size(w0.toDouble(), h0.toDouble()), Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        return geoPersp(mtx, out)
    }

    /**
     * نسخة 21: لو الورقة فيها إطار مطبوع (مستطيل بخطوط رفيعة شايل الكلام كله)
     * بنلاقي أضلاعه الأربعة ونفرده لمستطيل بالظبط. ده بيصلح الميل حتى لو أركان الورقة
     * اتمسكت من الورق اللي تحتها. null = مفيش إطار واضح.
     */
    fun frameRect(gray: Mat): Mat? {
        val w0 = gray.cols(); val h0 = gray.rows(); val s = 1000.0 / w0
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val wd = g.cols(); val hd = g.rows()
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        g.release()
        val segs = Mat()
        Imgproc.HoughLinesP(ink, segs, 1.0, Math.PI / 720, (0.1 * wd).toInt(), 0.2 * wd, 0.03 * wd)   // الإطار على الحبر كله: فلترة الخطوط هنا غيّرت النتيجة
        val px = ByteArray(wd * hd); ink.get(0, 0, px)
        fun on(x: Double, y: Double): Boolean {
            val xi = Math.round(x).toInt().coerceIn(0, wd - 1); val yi = Math.round(y).toInt().coerceIn(0, hd - 1)
            return px[yi * wd + xi].toInt() != 0
        }
        // خط مطبوع رفيع: حبر على الخط نفسه، وفاضي جنبه (مش سطر كلام تخين)
        fun thin(x1: Double, y1: Double, x2: Double, y2: Double): Boolean {
            val len = sqrt((x2 - x1) * (x2 - x1) + (y2 - y1) * (y2 - y1))
            val n = maxOf(20, (len / 3).toInt()); val nx = -(y2 - y1) / len; val ny = (x2 - x1) / len
            fun frac(o: Double): Double {
                var k = 0
                for (i in 0 until n) { val t = i / (n - 1.0); if (on(x1 + (x2 - x1) * t + nx * o, y1 + (y2 - y1) * t + ny * o)) k++ }
                return k.toDouble() / n
            }
            val c = maxOf(frac(-1.0), frac(0.0), frac(1.0)); val side = (frac(-6.0) + frac(6.0)) / 2
            return c >= 0.6 && side <= 0.25
        }
        val hl = ArrayList<DoubleArray>(); val vl = ArrayList<DoubleArray>()   // mid, a, b, len
        for (i in 0 until segs.rows()) {
            val l = segs.get(i, 0); val x1 = l[0]; val y1 = l[1]; val x2 = l[2]; val y2 = l[3]
            val dx = x2 - x1; val dy = y2 - y1
            val horiz = abs(dy) <= 0.2 * abs(dx); val vert = abs(dx) <= 0.2 * abs(dy)
            if (!horiz && !vert) continue
            if (!thin(x1, y1, x2, y2)) continue
            if (horiz) { val b = dy / dx; val a = y1 - b * x1; hl.add(doubleArrayOf(a + b * wd / 2, a, b, abs(dx))) }   // y = a + b x
            else { val b = dx / dy; val a = x1 - b * y1; vl.add(doubleArrayOf(a + b * hd / 2, a, b, abs(dy))) }      // x = a + b y
        }
        segs.release()
        // الخطوط اللي على نفس المكان تبقى خط واحد: أطول حتة فيه + مجموع الأطوال
        fun groups(l: List<DoubleArray>): List<DoubleArray> {
            val out = ArrayList<ArrayList<DoubleArray>>()
            for (v in l.sortedBy { it[0] }) {
                if (out.isNotEmpty() && abs(v[0] - out.last().last()[0]) < 8) out.last().add(v) else out.add(arrayListOf(v))
            }
            return out.map { gp -> val best = gp.maxBy { it[3] }; doubleArrayOf(best[0], best[1], best[2], gp.sumOf { it[3] }) }
        }
        val hg = groups(hl); val vg = groups(vl)
        fun cross(h: DoubleArray, v: DoubleArray): Point {
            val y = (h[1] + h[2] * v[1]) / (1 - h[2] * v[2]); return Point(v[1] + v[2] * y, y)
        }
        fun cands(gs: List<DoubleArray>, lo: Double, hi: Double, span: Int, first: Boolean): List<DoubleArray> {
            val c = gs.filter { it[0] in lo..hi && it[3] >= 0.5 * span }
            return (if (first) c.sortedBy { it[0] } else c.sortedByDescending { it[0] }).take(4)
        }
        // نسخة 23: ركن الإطار الحقيقي فيه الخطين بيتقابلوا فعلًا (حبر على الخطين جنب الركن).
        // حرف ورقة تانية تحت الورقة خط رفيع برضه، بس الخط العرضي مش بيوصله، فمبنختاروش.
        fun near(x: Double, y: Double) = on(x, y) || on(x + 1, y) || on(x - 1, y) || on(x, y + 1) || on(x, y - 1)
        fun cornerS(h: DoubleArray, v: DoubleArray, dx: Int, dy: Int): Double {
            val p = cross(h, v); var kh = 0; var kv = 0; val n = 12
            for (i in 0 until n) {
                val t = 0.005 + 0.035 * i / (n - 1)
                val xh = p.x + dx * t * wd; if (near(xh, h[1] + h[2] * xh)) kh++
                val yv = p.y + dy * t * hd; if (near(v[1] + v[2] * yv, yv)) kv++
            }
            return (kh + kv) / (2.0 * n)
        }
        fun corner(h: DoubleArray, v: DoubleArray, dx: Int, dy: Int) = cornerS(h, v, dx, dy) >= 0.5
        val tC = cands(hg, 0.0, 0.45 * hd, wd, true); val bC = cands(hg, 0.55 * hd, hd.toDouble(), wd, false)
        val lC = cands(vg, 0.0, 0.45 * wd, hd, true); val rC = cands(vg, 0.55 * wd, wd.toDouble(), hd, false)
        if (tC.isEmpty() || bC.isEmpty() || lC.isEmpty() || rC.isEmpty()) { ink.release(); return null }
        // نسخة 25: نفضّل خط فوق/تحت ليه ركن مع خط من الجنب (حرف ورقة تحت مالوش ركن).
        // ولو مفيش، خط مايل أكتر من ٥ درجات تقريبًا من غير ركن مش إطار، فنسيب الطريقة التانية تشتغل
        val top = tC.firstOrNull { maxOf(cornerS(it, lC[0], 1, 1), cornerS(it, rC[0], -1, 1)) >= 0.5 }
            ?: tC.firstOrNull { abs(it[2]) <= 0.09 }
        val bot = bC.firstOrNull { maxOf(cornerS(it, lC[0], 1, -1), cornerS(it, rC[0], -1, -1)) >= 0.5 }
            ?: bC.firstOrNull { abs(it[2]) <= 0.09 }
        if (top == null || bot == null) { ink.release(); return null }
        var lef = lC[0]; var rig = rC[0]
        run search@{
            // الخط العرضي فوق وتحت زي ما هو؛ بنراجع بس خطوط اليمين والشمال
            if (corner(top, lef, 1, 1) && corner(top, rig, -1, 1) && corner(bot, rig, -1, -1) && corner(bot, lef, 1, -1)) return@search
            for (l in lC) for (r in rC)
                if (corner(top, l, 1, 1) && corner(top, r, -1, 1) && corner(bot, r, -1, -1) && corner(bot, l, 1, -1)) {
                    lef = l; rig = r; return@search
                }
        }
        val q = arrayOf(cross(top, lef), cross(top, rig), cross(bot, rig), cross(bot, lef))
        val qi = MatOfPoint(*q.map { Point(Math.round(it.x).toDouble(), Math.round(it.y).toDouble()) }.toTypedArray())
        if (!Imgproc.isContourConvex(qi) || Imgproc.contourArea(MatOfPoint2f(*q)) < 0.25 * wd * hd) { ink.release(); return null }
        // الإطار الحقيقي شايل الكلام: أغلب الحبر جواه
        val msk = Mat.zeros(hd, wd, CvType.CV_8U); Imgproc.fillConvexPoly(msk, qi, Scalar(255.0))
        Imgproc.dilate(msk, msk, Mat.ones(9, 9, CvType.CV_8U))
        val tot = Core.countNonZero(ink).toDouble()
        val inside = Mat(); Core.bitwise_and(ink, msk, inside)
        val outside = tot - Core.countNonZero(inside)
        msk.release(); inside.release(); ink.release()
        if (tot > 0 && outside > 0.15 * tot) return null
        if (maxOf(abs(top[2]), abs(bot[2]), abs(lef[2]), abs(rig[2])) < 0.004) return gray
        val w = (dist(q[0], q[1]) + dist(q[3], q[2])) / 2; val h = (dist(q[0], q[3]) + dist(q[1], q[2])) / 2
        val cx = q.sumOf { it.x } / 4; val cy = q.sumOf { it.y } / 4
        val dst = arrayOf(Point(cx - w / 2, cy - h / 2), Point(cx + w / 2, cy - h / 2), Point(cx + w / 2, cy + h / 2), Point(cx - w / 2, cy + h / 2))
        val mtx = Imgproc.getPerspectiveTransform(
            MatOfPoint2f(*q.map { Point(it.x / s, it.y / s) }.toTypedArray()),
            MatOfPoint2f(*dst.map { Point(it.x / s, it.y / s) }.toTypedArray()))
        val corners = MatOfPoint2f(Point(0.0, 0.0), Point(w0.toDouble(), 0.0), Point(w0.toDouble(), h0.toDouble()), Point(0.0, h0.toDouble()))
        val moved = MatOfPoint2f(); Core.perspectiveTransform(corners, moved, mtx)
        val a = corners.toArray(); val bb = moved.toArray()
        for (i in 0 until 4) if (abs(a[i].x - bb[i].x) > 0.2 * w0 || abs(a[i].y - bb[i].y) > 0.2 * w0) return null
        val out = Mat()
        Imgproc.warpPerspective(gray, out, mtx, Size(w0.toDouble(), h0.toDouble()), Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        return geoPersp(mtx, out)
    }

    /**
     * نسخة 26: لو الصورة متصورة من زاوية كبيرة، سطور الصفحة وخطوط الجداول بتفضل مايلة بزوايا مختلفة
     * (فوق مايل ناحية وتحت ناحية تانية). بنحسب تحويل منظور واحد يخلي الخطوط الأفقية أفقية والرأسية رأسية.
     * بيشتغل بس لو الميل الباقي كبير، والتحويل بيصلحه فعلًا.
     */
    fun lineFit(gray: Mat): Mat {
        val w0 = gray.cols(); val h0 = gray.rows(); val s = 1000.0 / max(w0, h0)
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val w = g.cols(); val h = g.rows()
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        g.release()
        val segs = Mat()
        Imgproc.HoughLinesP(ink, segs, 1.0, Math.PI / 720, (0.06 * max(w, h)).toInt(), 0.1 * max(w, h), 0.006 * max(w, h))
        ink.release()
        val cx = w / 2.0; val cy = h / 2.0; val S = max(w, h) / 2.0
        // x1, y1, x2, y2 (مطبّعة)، الطول، أفقي؟
        val L = ArrayList<DoubleArray>()
        for (i in 0 until segs.rows()) {
            val l = segs.get(i, 0); val dx = l[2] - l[0]; val dy = l[3] - l[1]
            val hz = abs(dy) <= 0.6 * abs(dx); val vt = abs(dx) <= 0.6 * abs(dy)
            if (!hz && !vt) continue
            L.add(doubleArrayOf((l[0] - cx) / S, (l[1] - cy) / S, (l[2] - cx) / S, (l[3] - cy) / S, Math.hypot(dx, dy), if (hz) 1.0 else 0.0))
        }
        segs.release()
        val nH = L.filter { it[5] > 0 }.sumOf { it[4] }; val nV = L.filter { it[5] == 0.0 }.sumOf { it[4] }
        if (nH < 1.5 * w) return gray
        fun err(t: DoubleArray, p: DoubleArray): Double {
            fun mp(u: Double, v: Double): DoubleArray { val d = 1 + p[2] * u + p[3] * v; return doubleArrayOf((u + p[0] * v) / d, (p[1] * u + v) / d) }
            val a = mp(t[0], t[1]); val b = mp(t[2], t[3])
            var e = if (t[5] > 0) Math.atan2(b[1] - a[1], b[0] - a[0]) else -Math.atan2(b[0] - a[0], b[1] - a[1])
            if (e > Math.PI / 2) e -= Math.PI; if (e < -Math.PI / 2) e += Math.PI
            return e
        }
        val cap = Math.toRadians(5.0); val far = Math.toRadians(25.0)
        fun score(p: DoubleArray): Double {
            var a = 0.0; var b = 0.0
            for (t in L) { val e = abs(err(t, p)); if (e > far) continue; a += t[4] * min(e, cap); b += t[4] }
            return if (b > 0) a / b else 0.0
        }
        val p = DoubleArray(4)
        val e0 = score(p)
        if (e0 < Math.toRadians(1.5)) return gray
        // أقل مربعات بأوزان (الخطوط اللي بعيدة كتير، زي الكتابة بخط اليد المايلة، وزنها أقل)
        val lam = if (nV < 0.5 * h) 3.0 else 0.05
        for (it in 0 until 12) {
            val JtJ = Array(4) { DoubleArray(4) }; val Jte = DoubleArray(4)
            for (t in L) {
                val e = err(t, p); if (abs(e) > far) continue
                val wt = t[4] * (if (abs(e) < Math.toRadians(2.0)) 1.0 else Math.toRadians(2.0) / abs(e))
                val J = DoubleArray(4) { k -> val q = p.clone(); q[k] += 1e-4; (err(t, q) - e) / 1e-4 }
                for (i in 0 until 4) { Jte[i] += wt * J[i] * e; for (j in 0 until 4) JtJ[i][j] += wt * J[i] * J[j] }
            }
            val tr = (0 until 4).sumOf { JtJ[it][it] } / 4 + 1e-9
            for (i in 0 until 4) JtJ[i][i] += tr * (if (i == 0 || i == 3) lam else 0.05) * 0.1
            val A = Mat(4, 4, CvType.CV_64F); val B = Mat(4, 1, CvType.CV_64F); val X = Mat()
            for (i in 0 until 4) { for (j in 0 until 4) A.put(i, j, JtJ[i][j]); B.put(i, 0, -Jte[i]) }
            Core.solve(A, B, X, Core.DECOMP_SVD)
            for (i in 0 until 4) p[i] += X.get(i, 0)[0]
            A.release(); B.release(); X.release()
            p[0] = p[0].coerceIn(-0.35, 0.35); p[1] = p[1].coerceIn(-0.35, 0.35)
            p[2] = p[2].coerceIn(-0.5, 0.5); p[3] = p[3].coerceIn(-0.5, 0.5)
        }
        val e1 = score(p)
        if (e1 > 0.5 * e0) return gray
        // التحويل بالحجم الكامل: نفس الإحداثيات المطبّعة حوالين نص الصورة
        val Cx = w0 / 2.0; val Cy = h0 / 2.0; val Sf = max(w0, h0) / 2.0
        val N = Mat(3, 3, CvType.CV_64F); N.put(0, 0, 1 / Sf, 0.0, -Cx / Sf, 0.0, 1 / Sf, -Cy / Sf, 0.0, 0.0, 1.0)
        val Ni = Mat(3, 3, CvType.CV_64F); Ni.put(0, 0, Sf, 0.0, Cx, 0.0, Sf, Cy, 0.0, 0.0, 1.0)
        val M = Mat(3, 3, CvType.CV_64F); M.put(0, 0, 1.0, p[0], 0.0, p[1], 1.0, 0.0, p[2], p[3], 1.0)
        val t1 = Mat(); Core.gemm(M, N, 1.0, Mat(), 0.0, t1)
        val Hm = Mat(); Core.gemm(Ni, t1, 1.0, Mat(), 0.0, Hm)
        N.release(); Ni.release(); M.release(); t1.release()
        // التحويل مايوديش الصفحة بعيد (أركان الصورة متتحركش أكتر من ربعها)
        val corners = MatOfPoint2f(Point(0.0, 0.0), Point(w0.toDouble(), 0.0), Point(w0.toDouble(), h0.toDouble()), Point(0.0, h0.toDouble()))
        val moved = MatOfPoint2f(); Core.perspectiveTransform(corners, moved, Hm)
        val a0 = corners.toArray(); val b0 = moved.toArray()
        for (i in 0 until 4) if (abs(a0[i].x - b0[i].x) > 0.25 * w0 || abs(a0[i].y - b0[i].y) > 0.25 * h0) { Hm.release(); return gray }
        val out = Mat()
        Imgproc.warpPerspective(gray, out, Hm, Size(w0.toDouble(), h0.toDouble()), Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        val r = geoPersp(Hm, out)
        Hm.release()
        return r
    }

    /** نسخة 26: شريط غامق على حرف الصفحة (مكتب أو ملف تحت الورقة) بيتشال: عمود أغلبه غامق مش ورق */
    fun trimDark(g: Mat): Rect? {
        val w = g.cols(); val h = g.rows()
        val s = 600.0 / max(w, h)
        val sm = Mat(); Imgproc.resize(g, sm, Size(), s, s, Imgproc.INTER_AREA)
        val dk = Mat(); Imgproc.threshold(sm, dk, 170.0, 1.0, Imgproc.THRESH_BINARY_INV); sm.release()
        val cols = Mat(); Core.reduce(dk, cols, 0, Core.REDUCE_AVG, CvType.CV_64F)
        val rows = Mat(); Core.reduce(dk, rows, 1, Core.REDUCE_AVG, CvType.CV_64F)
        val sw = dk.cols(); val sh = dk.rows(); dk.release()
        val cv = DoubleArray(sw); cols.get(0, 0, cv); val rv = DoubleArray(sh); rows.get(0, 0, rv)
        cols.release(); rows.release()
        fun cut(v: DoubleArray, fromEnd: Boolean): Int {
            val n = v.size; var k = 0
            while (k < 0.15 * n) { val i = if (fromEnd) n - 1 - k else k; if (v[i] < 0.6) break; k++ }
            return if (k >= 0.01 * n) k else 0
        }
        val l = cut(cv, false); val r = cut(cv, true); val t = cut(rv, false); val b = cut(rv, true)
        if (l + r + t + b == 0) return null
        val x0 = (l / s).toInt(); val x1 = w - (r / s).toInt(); val y0 = (t / s).toInt(); val y1 = h - (b / s).toInt()
        if (x1 - x0 < 0.6 * w || y1 - y0 < 0.6 * h) return null
        return Rect(x0, y0, x1 - x0, y1 - y0)
    }

    /** آخر خطوة: الإطار المطبوع أو حدود الجدول يمين وشمال يبقوا رأسيين بالظبط */
    fun frameFix(gray: Mat): Mat {
        val w0 = gray.cols(); val h0 = gray.rows(); val s = 1000.0 / w0
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val wd = g.cols().toDouble(); val hd = g.rows().toDouble()
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        val segs = Mat()
        houghP(ink, segs, Math.PI / 720, (0.15 * hd).toInt(), 0.25 * hd, 0.02 * hd, true, false, 0.35)
        class V(val mid: Double, val a: Double, val b: Double, val len: Double)
        val vl = ArrayList<V>()
        for (i in 0 until segs.rows()) {
            val l = segs.get(i, 0)
            val x1 = l[0]; val y1 = l[1]; val x2 = l[2]; val y2 = l[3]
            if (y1 == y2) continue
            val b = (x2 - x1) / (y2 - y1)
            if (abs(b) > 0.35) continue
            val a = x1 - b * y1
            vl.add(V(a + b * hd / 2, a, b, abs(y2 - y1)))
        }
        val left = vl.filter { it.mid < 0.45 * wd }.maxByOrNull { it.len - abs(it.mid) * 0.5 } ?: return gray
        val right = vl.filter { it.mid > 0.55 * wd }.maxByOrNull { it.len - abs(wd - it.mid) * 0.5 } ?: return gray
        if (abs(left.b) < 0.004 && abs(right.b) < 0.004) return gray
        val y1 = 0.1 * hd; val y2 = 0.9 * hd
        val src = MatOfPoint2f(
            Point((left.a + left.b * y1) / s, y1 / s), Point((right.a + right.b * y1) / s, y1 / s),
            Point((right.a + right.b * y2) / s, y2 / s), Point((left.a + left.b * y2) / s, y2 / s))
        val dst = MatOfPoint2f(
            Point(left.mid / s, y1 / s), Point(right.mid / s, y1 / s),
            Point(right.mid / s, y2 / s), Point(left.mid / s, y2 / s))
        val out = Mat()
        val pm = Imgproc.getPerspectiveTransform(src, dst)
        Imgproc.warpPerspective(gray, out, pm, Size(w0.toDouble(), h0.toDouble()),
            Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        val res = geoPersp(pm, out); pm.release()
        return res
    }

    /** الورقة لو منحنية (مش مفرودة على سطح ناشف): نفرد حدود الإطار المنحنية سطر بسطر */
    fun curveFix(gray: Mat): Mat {
        val w0 = gray.cols(); val h0 = gray.rows(); val s = 1000.0 / w0
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val w = g.cols(); val h = g.rows()
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        val segs = Mat()
        houghP(ink, segs, Math.PI / 720, (0.1 * h).toInt(), 0.15 * h, 0.02 * h, true, false, 0.1)
        val v = ArrayList<DoubleArray>()
        for (i in 0 until segs.rows()) {
            val l = segs.get(i, 0)
            if (l[1] == l[3] || abs((l[2] - l[0]) / (l[3] - l[1])) >= 0.1) continue
            v.add(l)
        }
        val left = v.filter { (it[0] + it[2]) / 2 < 0.45 * w }.maxByOrNull { abs(it[3] - it[1]) } ?: return gray
        val right = v.filter { (it[0] + it[2]) / 2 > 0.55 * w }.maxByOrNull { abs(it[3] - it[1]) } ?: return gray
        val px = ByteArray(w * h); ink.get(0, 0, px)
        fun at(x: Int, y: Int) = if (x in 0 until w && y in 0 until h) (px[y * w + x].toInt() and 255) else 0
        // تتبع الخط الرأسي لفوق ولتحت
        fun track(x0: Double, y0: Int): List<DoubleArray> {
            val pts = ArrayList<DoubleArray>()
            for (dir in intArrayOf(1, -1)) {
                var x = x0.toInt(); var y = y0; var miss = 0
                while (y in 0 until h && miss < 6) {
                    var best = -1; var bestX = x
                    for (cx in x - 6..x + 6) {
                        var sum = 0
                        for (cy in y - 12 until y + 12) sum += at(cx, cy)
                        if (sum > best) { best = sum; bestX = cx }
                    }
                    if (best > 255 * 12 * 0.9) { x = bestX; pts.add(doubleArrayOf(y.toDouble(), x.toDouble())); miss = 0 } else miss++
                    y += dir * 8
                }
            }
            return pts
        }
        // x = c0 + c1*y + c2*y²
        fun fit(p: List<DoubleArray>): DoubleArray? {
            if (p.size < 6) return null
            val m = Array(3) { DoubleArray(3) }; val r = DoubleArray(3)
            for (q in p) { val pw = doubleArrayOf(1.0, q[0], q[0] * q[0])
                for (i in 0..2) { r[i] += pw[i] * q[1]; for (j in 0..2) m[i][j] += pw[i] * pw[j] } }
            val a = Mat(3, 3, CvType.CV_64F); val b = Mat(3, 1, CvType.CV_64F); val x = Mat()
            for (i in 0..2) { b.put(i, 0, r[i]); for (j in 0..2) a.put(i, j, m[i][j]) }
            if (!Core.solve(a, b, x, Core.DECOMP_SVD)) return null
            return doubleArrayOf(x.get(0, 0)[0], x.get(1, 0)[0], x.get(2, 0)[0])
        }
        val tl = track((left[0] + left[2]) / 2, ((left[1] + left[3]) / 2).toInt())
        val tr = track((right[0] + right[2]) / 2, ((right[1] + right[3]) / 2).toInt())
        if (tl.isEmpty() || tr.isEmpty()) return gray
        val l0 = tl.minOf { it[0] }; val l1 = tl.maxOf { it[0] }; val r0 = tr.minOf { it[0] }; val r1 = tr.maxOf { it[0] }
        if (l1 - l0 < 0.4 * h || r1 - r0 < 0.4 * h) return gray
        val cl = fit(tl) ?: return gray; val cr = fit(tr) ?: return gray
        val xl = FloatArray(h0); val xr = FloatArray(h0)
        for (yy in 0 until h0) {
            val y = yy * s
            val yl = y.coerceIn(l0, l1); val yr = y.coerceIn(r0, r1)
            xl[yy] = ((cl[0] + cl[1] * yl + cl[2] * yl * yl) / s).toFloat()
            xr[yy] = ((cr[0] + cr[1] * yr + cr[2] * yr * yr) / s).toFloat()
        }
        val spanL = xl.max() - xl.min(); val spanR = xr.max() - xr.min()
        if (spanL < 0.004 * w0 && spanR < 0.004 * w0) return gray
        if (spanL > 0.08 * w0 || spanR > 0.08 * w0) return gray
        val tL = xl.sorted()[h0 / 2]; val tR = xr.sorted()[h0 / 2]
        if (tR - tL < 0.3 * w0) return gray
        val mx = FloatArray(w0 * h0); val my = FloatArray(w0 * h0)
        for (yy in 0 until h0) {
            val sc = (xr[yy] - xl[yy]) / (tR - tL)
            for (xx in 0 until w0) { mx[yy * w0 + xx] = xl[yy] + (xx - tL) * sc; my[yy * w0 + xx] = yy.toFloat() }
        }
        val mapX = Mat(h0, w0, CvType.CV_32F); mapX.put(0, 0, mx)
        val mapY = Mat(h0, w0, CvType.CV_32F); mapY.put(0, 0, my)
        val out = Mat()
        Imgproc.remap(gray, out, mapX, mapY, Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        val res = geoRemap(mapX, mapY, out)
        mapX.release(); mapY.release()
        return res
    }

    /** خطوط رأسية مطبوعة طويلة (إطار/جدول)؟ لو موجودة نعتمد عليها بدل حروف السطور */
    private fun verticalLines(gray: Mat): Triple<List<DoubleArray>, Double, Double> {
        val s = 1000.0 / gray.cols()
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val wd = g.cols().toDouble(); val hd = g.rows().toDouble()
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        val segs = Mat()
        houghP(ink, segs, Math.PI / 720, (0.15 * hd).toInt(), 0.35 * hd, 0.02 * hd, true, false, 0.35)
        val v = ArrayList<DoubleArray>()
        for (i in 0 until segs.rows()) {
            val l = segs.get(i, 0)
            if (l[1] == l[3]) continue
            val b = (l[2] - l[0]) / (l[3] - l[1])
            if (abs(b) > 0.35) continue
            val a = l[0] - b * l[1]
            v.add(doubleArrayOf(a + b * hd / 2, a, b, abs(l[3] - l[1])))   // mid, a, b, len
        }
        return Triple(v, wd, hd)
    }

    /** خط مطبوع من ناحية واحدة بس (والناحية التانية حرف الورقة): نخليه رأسي ونثبّت الحرف التاني */
    fun sideFix(gray: Mat): Mat {
        val (v, wd, hd) = verticalLines(gray)
        val left = v.filter { it[0] < 0.4 * wd }; val right = v.filter { it[0] > 0.6 * wd }
        if (left.isNotEmpty() == right.isNotEmpty()) return gray
        val isLeft = left.isNotEmpty()
        val line = (if (isLeft) left else right).maxBy { it[3] }
        val b = line[2]; val a = line[1]
        if (abs(b) < 0.01) return gray
        val w0 = gray.cols(); val h0 = gray.rows(); val s = 1000.0 / w0
        val xb = FloatArray(h0) { ((a + b * it * s) / s).toFloat() }
        val t = xb.sorted()[h0 / 2]
        val mx = FloatArray(w0 * h0); val my = FloatArray(w0 * h0)
        val far = if (isLeft) (w0 - 1).toFloat() else 0f
        for (y in 0 until h0) {
            val sc = if (isLeft) (far - xb[y]) / (far - t) else (xb[y] - far) / (t - far)
            for (x in 0 until w0) {
                mx[y * w0 + x] = if (isLeft) far - (far - x) * sc else far + (x - far) * sc
                my[y * w0 + x] = y.toFloat()
            }
        }
        val mapX = Mat(h0, w0, CvType.CV_32F); mapX.put(0, 0, mx)
        val mapY = Mat(h0, w0, CvType.CV_32F); mapY.put(0, 0, my)
        val out = Mat()
        Imgproc.remap(gray, out, mapX, mapY, Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        val res = geoRemap(mapX, mapY, out)
        mapX.release(); mapY.release()
        return res
    }

    // ---------- نسخة 23: كل خطوات تعديل الميل بتتعمل على نسخة صغيرة من الصفحة ----------
    // وكل خطوة بتتسجل في "خريطة" (كل نقطة في الناتج جاية منين في الصفحة الأصلية)،
    // وفي الآخر الصفحة بحجمها الكامل بتتعدل مرة واحدة بس بالخريطة دي. أسرع بكتير، ومن غير تشويش من التعديل المتكرر.
    private class Geo(val base: Mat, var mx: Mat, var my: Mat, var valid: Mat, val sx: Double, val sy: Double, val pl: Int)
    private val geoTL = ThreadLocal<Geo?>()
    private const val OUTSIDE = -100000.0

    private fun geoOn(img: Mat): Geo? {
        val g = geoTL.get() ?: return null
        return if (img.cols() == g.mx.cols() && img.rows() == g.mx.rows()) g else null
    }

    /** بعد ما الخريطة اتحركت: النقط اللي جنب حرف الصورة متلخبطة (نص جوه ونص بره) فبتتعلم إنها بره */
    private fun geoAfter(g: Geo, out: Mat): Mat {
        val bad = Mat(); Imgproc.erode(g.valid, bad, Mat.ones(3, 3, CvType.CV_8U))
        Core.bitwise_not(bad, bad)
        g.mx.setTo(Scalar(OUTSIDE), bad); g.my.setTo(Scalar(OUTSIDE), bad); g.valid.setTo(Scalar(0.0), bad)
        bad.release()
        // الصورة الصغيرة بتتعمل من جديد من الأصل بالخريطة (تعديل واحد بس، فمفيش تشويش بيتراكم)
        val xl = Mat(); val yl = Mat()
        g.mx.convertTo(xl, CvType.CV_32F, g.sx, 0.5 * g.sx - 0.5 + g.pl)
        g.my.convertTo(yl, CvType.CV_32F, g.sy, 0.5 * g.sy - 0.5 + g.pl)
        val r = Mat()
        Imgproc.remap(g.base, r, xl, yl, Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        xl.release(); yl.release(); out.release()
        return r
    }

    private fun geoPersp(m: Mat, out: Mat): Mat {
        val g = geoOn(out) ?: return out
        val sz = g.mx.size()
        val a = Mat(); Imgproc.warpPerspective(g.mx, a, m, sz, Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(OUTSIDE))
        val b = Mat(); Imgproc.warpPerspective(g.my, b, m, sz, Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(OUTSIDE))
        val v = Mat(); Imgproc.warpPerspective(g.valid, v, m, sz, Imgproc.INTER_NEAREST, Core.BORDER_CONSTANT, Scalar(0.0))
        g.mx.release(); g.my.release(); g.valid.release(); g.mx = a; g.my = b; g.valid = v
        return geoAfter(g, out)
    }

    private fun geoAffine(m: Mat, out: Mat): Mat {
        val g = geoOn(out)
        if (g == null) { m.release(); return out }
        val sz = g.mx.size()
        val a = Mat(); Imgproc.warpAffine(g.mx, a, m, sz, Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(OUTSIDE))
        val b = Mat(); Imgproc.warpAffine(g.my, b, m, sz, Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(OUTSIDE))
        val v = Mat(); Imgproc.warpAffine(g.valid, v, m, sz, Imgproc.INTER_NEAREST, Core.BORDER_CONSTANT, Scalar(0.0))
        m.release()
        g.mx.release(); g.my.release(); g.valid.release(); g.mx = a; g.my = b; g.valid = v
        return geoAfter(g, out)
    }

    private fun geoRemap(mapX: Mat, mapY: Mat, out: Mat): Mat {
        val g = geoOn(out) ?: return out
        val a = Mat(); Imgproc.remap(g.mx, a, mapX, mapY, Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(OUTSIDE))
        val b = Mat(); Imgproc.remap(g.my, b, mapX, mapY, Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(OUTSIDE))
        val v = Mat(); Imgproc.remap(g.valid, v, mapX, mapY, Imgproc.INTER_NEAREST, Core.BORDER_CONSTANT, Scalar(0.0))
        g.mx.release(); g.my.release(); g.valid.release(); g.mx = a; g.my = b; g.valid = v
        return geoAfter(g, out)
    }

    /**
     * تعديل الصفحة كلها: هامش أبيض 25% عشان التعديل مايزقّش حاجة برّا، الخطوات على نسخة عرضها ~1000،
     * وفي الآخر تعديل واحد بالحجم الكامل والقص على الورقة نفسها (أي حاجة برّاها بتبيض).
     */
    /** بترجّع الصفحة بعد التعديل، و[look] (شكل الصفحة النهائي) بنفس التعديل بالظبط */
    private fun straightenPage(page: Mat, look: Mat): Pair<Mat, Mat> {
        val w = page.cols(); val h = page.rows()
        val p = (0.25 * w).toInt()
        val s0 = 1000.0 / (w + 2 * p)
        val gl = Mat(); Imgproc.resize(page, gl, Size(maxOf(1.0, Math.round(w * s0).toDouble()), maxOf(1.0, Math.round(h * s0).toDouble())), 0.0, 0.0, Imgproc.INTER_AREA)
        val sx = gl.cols().toDouble() / w; val sy = gl.rows().toDouble() / h
        val pl = Math.round(p * sx).toInt()
        val base = Mat(); Core.copyMakeBorder(gl, base, pl, pl, pl, pl, Core.BORDER_CONSTANT, Scalar(255.0)); gl.release()
        val lw = base.cols(); val lh = base.rows()
        val ax = FloatArray(lw * lh); val ay = FloatArray(lw * lh)
        for (y in 0 until lh) for (x in 0 until lw) {
            ax[y * lw + x] = ((x - pl + 0.5) / sx - 0.5).toFloat(); ay[y * lw + x] = ((y - pl + 0.5) / sy - 0.5).toFloat()
        }
        val mx0 = Mat(lh, lw, CvType.CV_32F); mx0.put(0, 0, ax)
        val my0 = Mat(lh, lw, CvType.CV_32F); my0.put(0, 0, ay)
        val geo = Geo(base, mx0, my0, Mat(lh, lw, CvType.CV_8U, Scalar(255.0)), sx, sy, pl)
        geoTL.set(geo)
        try {
            val l = fullStraighten(base.clone())
            val d = dewarp(l); if (d !== l) l.release(); d.release()
        } finally { geoTL.set(null) }
        base.release()
        // مكان الورقة في الناتج (أكبر حتة متصلة)
        val inX = Mat(); Core.inRange(geo.mx, Scalar(-0.5), Scalar(w - 0.5), inX)
        val inY = Mat(); Core.inRange(geo.my, Scalar(-0.5), Scalar(h - 0.5), inY)
        val pg = Mat(); Core.bitwise_and(inX, inY, pg); Core.bitwise_and(pg, geo.valid, pg)
        inX.release(); inY.release()
        val lab = Mat(); val st = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(pg, lab, st, cen, 4, CvType.CV_32S)
        var r = Rect(0, 0, lw, lh)
        if (n > 1) {
            var best = 1; var ba = -1.0
            for (k in 1 until n) { val a = st.get(k, Imgproc.CC_STAT_AREA)[0]; if (a > ba) { ba = a; best = k } }
            r = Rect(st.get(best, 0)[0].toInt(), st.get(best, 1)[0].toInt(), st.get(best, 2)[0].toInt(), st.get(best, 3)[0].toInt())
        }
        lab.release(); st.release(); cen.release(); pg.release()
        val wo = maxOf(1, Math.round(r.width / sx).toInt()); val ho = maxOf(1, Math.round(r.height / sy).toInt())
        val fx = Mat(); Imgproc.resize(geo.mx.submat(r), fx, Size(wo.toDouble(), ho.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
        val fy = Mat(); Imgproc.resize(geo.my.submat(r), fy, Size(wo.toDouble(), ho.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
        geo.mx.release(); geo.my.release(); geo.valid.release()
        val out = Mat()
        Imgproc.remap(page, out, fx, fy, Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        val lk = Mat()
        Imgproc.remap(look, lk, fx, fy, Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar.all(255.0))
        val ix = Mat(); Core.inRange(fx, Scalar(-0.5), Scalar(w - 0.5), ix)
        val iy = Mat(); Core.inRange(fy, Scalar(-0.5), Scalar(h - 0.5), iy)
        Core.bitwise_and(ix, iy, ix); Core.bitwise_not(ix, ix)
        out.setTo(Scalar(255.0), ix); lk.setTo(Scalar.all(255.0), ix)
        ix.release(); iy.release(); fx.release(); fy.release()
        return Pair(out, lk)
    }

    // ---------- نسخة 23: تعديل السطور المتعرجة (ورق مطوي/متني أو متصور بزاوية) ----------
    private class TLine(val c: DoubleArray, val a: Double, val b: Double)   // y = c0 + c1 x + c2 x²

    private fun polyAt(c: DoubleArray, x: Double) = c[0] + c[1] * x + c[2] * x * x

    private fun polyFit(xs: DoubleArray, ys: DoubleArray, deg: Int): DoubleArray {
        val n = deg + 1
        val m = Array(n) { DoubleArray(n) }; val r = DoubleArray(n)
        val x0 = xs.average()
        for (i in xs.indices) {
            val pw = DoubleArray(n); var v = 1.0
            for (k in 0 until n) { pw[k] = v; v *= (xs[i] - x0) }
            for (a in 0 until n) { r[a] += pw[a] * ys[i]; for (b in 0 until n) m[a][b] += pw[a] * pw[b] }
        }
        val A = Mat(n, n, CvType.CV_64F); val B = Mat(n, 1, CvType.CV_64F); val X = Mat()
        for (a in 0 until n) { B.put(a, 0, r[a]); for (b in 0 until n) A.put(a, b, m[a][b]) }
        Core.solve(A, B, X, Core.DECOMP_SVD)
        val k = DoubleArray(3); for (a in 0 until n) k[a] = X.get(a, 0)[0]
        A.release(); B.release(); X.release()
        // من (x-x0) لـ x
        return doubleArrayOf(k[0] - k[1] * x0 + k[2] * x0 * x0, k[1] - 2 * k[2] * x0, k[2])
    }

    /** سطور الكلام: كل سطر منحنى ناعم y(x) على نسخة عرضها 1000 */
    private fun textLines(gray: Mat): Triple<List<TLine>, Double, Size> {
        val s = 1000.0 / gray.cols()
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val w = g.cols(); val h = g.rows()
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        g.release()
        val k = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(25.0, 1.0))
        Imgproc.morphologyEx(ink, ink, Imgproc.MORPH_CLOSE, k)
        Imgproc.morphologyEx(ink, ink, Imgproc.MORPH_OPEN, k)
        val lab = Mat(); val st = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(ink, lab, st, cen, 8, CvType.CV_32S)
        ink.release(); cen.release()
        val L = IntArray(w * h); lab.get(0, 0, L); lab.release()
        val S = IntArray(n * 5); st.get(0, 0, S); st.release()
        val out = ArrayList<TLine>()
        for (i in 1 until n) {
            val x = S[i * 5]; val y = S[i * 5 + 1]; val cw = S[i * 5 + 2]; val ch = S[i * 5 + 3]; val a = S[i * 5 + 4]
            if (cw < 0.12 * w || ch > 0.06 * h || ch < 4) continue
            if (y < 0.02 * h || y + ch > 0.98 * h || x <= 1 || x + cw >= w - 1) continue
            if (a < 0.35 * cw * ch) continue
            val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
            var cx = 0
            while (cx < cw - 4) {
                var top = -1; var bot = -1
                for (yy in 0 until ch) {
                    var hit = false
                    val row = (y + yy) * w
                    for (xx in x + cx until minOf(x + cx + 8, x + cw)) if (L[row + xx] == i) { hit = true; break }
                    if (hit) { if (top < 0) top = yy; bot = yy }
                }
                if (top >= 0 && bot - top + 1 >= 1 && countRows(L, w, x + cx, minOf(x + cx + 8, x + cw), y, ch, i) >= 3) {
                    xs.add(x + cx + 4.0); ys.add(y + (top + bot) / 2.0)
                }
                cx += 8
            }
            if (xs.size < 6) continue
            val xa = xs.toDoubleArray(); val ya = ys.toDoubleArray()
            val c = polyFit(xa, ya, if (cw > 0.35 * w) 2 else 1)
            val res = DoubleArray(xa.size) { abs(polyAt(c, xa[it]) - ya[it]) }
            if (percentile(res, 0.5) > 2.5) continue
            out.add(TLine(c, xa.first(), xa.last()))
        }
        return Triple(out, s, Size(w.toDouble(), h.toDouble()))
    }

    private fun countRows(L: IntArray, w: Int, x0: Int, x1: Int, y: Int, ch: Int, i: Int): Int {
        var c = 0
        for (yy in 0 until ch) { val row = (y + yy) * w; for (xx in x0 until x1) if (L[row + xx] == i) { c++; break } }
        return c
    }

    private fun straightness(gray: Mat): Double {
        val (L, _, _) = textLines(gray)
        if (L.isEmpty()) return 0.0
        return L.map { ln ->
            val ys = DoubleArray(20) { polyAt(ln.c, ln.a + (ln.b - ln.a) * it / 19.0) }
            val m = ys.average(); ys.sumOf { abs(it - m) } / ys.size
        }.average()
    }

    /** كل سطر بيتفرد أفقي: لكل عمود بنعرف كل سطر نازل/طالع قد إيه، وبنكمّل بين السطور */
    fun dewarp(gray: Mat): Mat {
        val (L, s, sz) = textLines(gray)
        if (L.size < 8) return gray
        val w = sz.width; val h = sz.height
        val nb = 24; val ny = 40; val bw = w / nb
        val grid = Array(ny) { DoubleArray(nb) { Double.NaN } }
        val yc = DoubleArray(ny) { (it + 0.5) * h / ny }
        for (k in 0 until nb) {
            val xc = (k + 0.5) * bw
            val pts = ArrayList<DoubleArray>()
            for (ln in L) {
                if (xc < ln.a - 0.04 * w || xc > ln.b + 0.04 * w) continue
                val t = (0 until 50).sumOf { polyAt(ln.c, ln.a + (ln.b - ln.a) * it / 49.0) } / 50
                val xe = xc.coerceIn(ln.a, ln.b)
                pts.add(doubleArrayOf(t, polyAt(ln.c, xe) - t))
            }
            if (pts.size < 3) continue
            pts.sortBy { it[0] }
            val t = DoubleArray(pts.size) { pts[it][0] }
            var d = DoubleArray(pts.size) { pts[it][1] }
            if (d.size >= 5) { val d0 = d; d = DoubleArray(d0.size) { i -> val a = d0.copyOfRange(maxOf(0, i - 1), minOf(d0.size, i + 2)); a.sort(); a[a.size / 2] } }
            for (r in 0 until ny) grid[r][k] = interp(yc[r], t, d)
        }
        val ok = (0 until nb).filter { !grid[0][it].isNaN() }
        if (ok.size < nb * 0.4) return gray
        for (r in 0 until ny) {
            val xs = ok.map { it.toDouble() }.toDoubleArray(); val vs = ok.map { grid[r][it] }.toDoubleArray()
            for (k in 0 until nb) grid[r][k] = interp(k.toDouble(), xs, vs)
        }
        val gm = Mat(ny, nb, CvType.CV_32F)
        for (r in 0 until ny) for (k in 0 until nb) gm.put(r, k, grid[r][k])
        Imgproc.GaussianBlur(gm, gm, Size(0.0, 0.0), 1.0)
        val mm = Core.minMaxLoc(gm)
        if (maxOf(abs(mm.minVal), abs(mm.maxVal)) > 0.05 * h) { gm.release(); return gray }
        val w0 = gray.cols(); val h0 = gray.rows()
        val dm = Mat(); Imgproc.resize(gm, dm, Size(w0.toDouble(), h0.toDouble()), 0.0, 0.0, Imgproc.INTER_CUBIC); gm.release()
        val dv = FloatArray(w0 * h0); dm.get(0, 0, dv); dm.release()
        val mx = FloatArray(w0 * h0); val my = FloatArray(w0 * h0)
        for (y in 0 until h0) for (x in 0 until w0) { val i = y * w0 + x; mx[i] = x.toFloat(); my[i] = y + (dv[i] / s).toFloat() }
        val mapX = Mat(h0, w0, CvType.CV_32F); mapX.put(0, 0, mx)
        val mapY = Mat(h0, w0, CvType.CV_32F); mapY.put(0, 0, my)
        val out = Mat()
        Imgproc.remap(gray, out, mapX, mapY, Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        // ناخده بس لو السطور فعلًا بقت أعدل بشكل واضح
        val before = straightness(gray); val after = straightness(out)
        if (after > 0.75 * before) { out.release(); mapX.release(); mapY.release(); return gray }
        val res = geoRemap(mapX, mapY, out)
        mapX.release(); mapY.release()
        return res
    }

    private fun interp(x: Double, xs: DoubleArray, ys: DoubleArray): Double {
        if (x <= xs[0]) return ys[0]
        if (x >= xs[xs.size - 1]) return ys[ys.size - 1]
        var i = 1; while (xs[i] < x) i++
        val f = (x - xs[i - 1]) / (xs[i] - xs[i - 1]).coerceAtLeast(1e-9)
        return ys[i - 1] + f * (ys[i] - ys[i - 1])
    }

    // ---------- نسخة 22: لو الأركان جت جوه الورقة وقصّت كلام أو خط الإطار، نوسّع الناحية دي بس ----------
    /** أنهي ناحية من الصفحة الممطوطة بتقطع كلام (حروف أو خطوط داخلة في الحرف) يبقى الركن ضيق هناك */
    private fun cutSides(g0: Mat): Map<String, List<Double>> {
        val s = 800.0 / g0.cols()
        val sm = Mat(); Imgproc.resize(g0, sm, Size(), s, s, Imgproc.INTER_AREA)
        val w = sm.cols(); val h = sm.rows()
        val ink = Mat(); Imgproc.threshold(sm, ink, 120.0, 1.0, Imgproc.THRESH_BINARY_INV)   // <=120 حبر
        sm.release()
        val labels = Mat(); val st = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(ink, labels, st, cen, 8, CvType.CV_32S)
        labels.release()
        val res = linkedMapOf("top" to mutableListOf<Double>(), "rig" to mutableListOf(), "bot" to mutableListOf(), "lef" to mutableListOf())
        val S = IntArray(n * 5); st.get(0, 0, S)
        val C = DoubleArray(n * 2); cen.get(0, 0, C)
        for (k in 1 until n) {
            val x = S[k * 5]; val y = S[k * 5 + 1]; val cw = S[k * 5 + 2]; val ch = S[k * 5 + 3]; val a = S[k * 5 + 4]
            val cx = C[k * 2]; val cy = C[k * 2 + 1]
            if (a < 15) continue
            if (y <= 1 && ch >= 0.018 * h && cw < 0.25 * w) res["top"]!!.add(cx / w)
            if (y + ch >= h - 1 && ch >= 0.018 * h && cw < 0.25 * w) res["bot"]!!.add(1 - cx / w)
            if (x <= 1 && cw >= 0.012 * w && ch < 0.25 * h) res["lef"]!!.add(1 - cy / h)
            if (x + cw >= w - 1 && cw >= 0.012 * w && ch < 0.25 * h) res["rig"]!!.add(cy / h)
        }
        fun mark(k: String) { val l = res[k]!!; if (l.size < 3) { l.clear(); l.addAll(listOf(0.5, 0.5, 0.5)) } }
        // خط إطار طويل داخل في الحرف بعيد عن الأركان: الورقة مكمّلة بعد الحرف ده
        for (k in 1 until n) {
            val x = S[k * 5]; val y = S[k * 5 + 1]; val cw = S[k * 5 + 2]; val ch = S[k * 5 + 3]
            if (ch >= 0.4 * h && x > 0.03 * w && x + cw < 0.97 * w) {
                if (y <= 1) mark("top")
                if (y + ch >= h - 1) mark("bot")
            }
            if (cw >= 0.4 * w && y > 0.03 * h && y + ch < 0.97 * h) {
                if (x <= 1) mark("lef")
                if (x + cw >= w - 1) mark("rig")
            }
        }
        // خط مطبوع لازق في الحرف: الورق دايمًا ليه هامش برّا الإطار
        val b = max(2, (0.02 * h).toInt()); val bw = max(2, (0.02 * w).toInt())
        val inkF = Mat(); ink.convertTo(inkF, CvType.CV_64F)
        fun bandMax(r: Mat, dim: Int): Double {
            val red = Mat(); Core.reduce(r, red, dim, Core.REDUCE_AVG, CvType.CV_64F)
            val mx = Core.minMaxLoc(red).maxVal; red.release(); return mx
        }
        if (bandMax(inkF.submat(0, b, 0, w), 1) >= 0.5) mark("top")
        if (bandMax(inkF.submat(h - b, h, 0, w), 1) >= 0.5) mark("bot")
        if (bandMax(inkF.submat(0, h, 0, bw), 0) >= 0.5) mark("lef")
        if (bandMax(inkF.submat(0, h, w - bw, w), 0) >= 0.5) mark("rig")
        inkF.release(); ink.release(); st.release(); cen.release()
        return res
    }

    /** يحرّك ركنين الناحية دي لبرّه (أكتر ناحية الطرف اللي فيه الكلام المقصوص) */
    private fun grow(q: Array<Point>, side: String, ts: List<Double>, f: Double = 0.035): Array<Point> {
        val o = Array(4) { Point(q[it].x, q[it].y) }
        val cx = q.sumOf { it.x } / 4; val cy = q.sumOf { it.y } / 4
        val (i0, i1) = when (side) { "top" -> 0 to 1; "rig" -> 1 to 2; "bot" -> 2 to 3; else -> 3 to 0 }
        val mt = ts.average()
        val (w0, w1) = if (mt in 0.35..0.65) 1.0 to 1.0 else if (mt > 0.65) 0.3 to 1.6 else 1.6 to 0.3
        val a = q[i0]; val bb = q[i1]
        val dx = bb.x - a.x; val dy = bb.y - a.y; val len = sqrt(dx * dx + dy * dy)
        if (len < 1e-9) return q
        var nx = -dy / len; var ny = dx / len
        if (((a.x + bb.x) / 2 - cx) * nx + ((a.y + bb.y) / 2 - cy) * ny < 0) { nx = -nx; ny = -ny }
        val opp = q[(i0 + 2) % 4]
        val span = sqrt((opp.x - a.x) * (opp.x - a.x) + (opp.y - a.y) * (opp.y - a.y))
        for ((i, wt) in listOf(i0 to w0, i1 to w1)) {
            o[i] = Point((o[i].x + nx * f * span * wt).coerceIn(0.0, 1.0), (o[i].y + ny * f * span * wt).coerceIn(0.0, 1.0))
        }
        return o
    }

    // ---------- نسخة 24: القص على حرف الورقة اللي فوق بالظبط ----------
    /**
     * بعد التعديل (شمال ويمين بس): لو آخر خط برواز طويل مستقيم قريب من الحرف،
     * وبرّاه بعد فاصل أبيض خطوط مايلة طويلة وكلام (برواز وكلام الورقة اللي تحت)، بنقص بعد البرواز بهامش صغير.
     * لو مفيش فاصل أبيض (يعني اللي بره جزء من نفس الورقة) أو مفيش خطوط مايلة، مبنقصش.
     */
    /** null = مفيش قص */
    fun trimEdges(gray: Mat): Rect? {
        val w0 = gray.cols(); val h0 = gray.rows(); val s = 1000.0 / max(w0, h0)
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val w = g.cols(); val h = g.rows()
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        g.release()
        val segs = Mat()
        houghP(ink, segs, Math.PI / 720, (0.2 * min(w, h)).toInt(), 0.3 * min(w, h), 0.02 * min(w, h), true, false, 0.05)
        val I = ByteArray(w * h); ink.get(0, 0, I)
        fun frac(x0: Int, x1: Int, y0: Int, y1: Int): Double {
            val a = x0.coerceIn(0, w); val b = x1.coerceIn(0, w); val c = y0.coerceIn(0, h); val d = y1.coerceIn(0, h)
            if (b <= a || d <= c) return 0.0
            var n = 0
            for (y in c until d) for (x in a until b) if (I[y * w + x].toInt() != 0) n++
            return n.toDouble() / ((b - a) * (d - c))
        }
        val vs = ArrayList<DoubleArray>(); val hs = ArrayList<DoubleArray>()   // مكان، طول
        for (i in 0 until segs.rows()) {
            val l = segs.get(i, 0); val dx = l[2] - l[0]; val dy = l[3] - l[1]
            val len = Math.hypot(dx, dy)
            if (abs(dx) <= 0.03 * abs(dy)) vs.add(doubleArrayOf((l[0] + l[2]) / 2, abs(dy)))
            else if (abs(dy) <= 0.03 * abs(dx)) hs.add(doubleArrayOf((l[1] + l[3]) / 2, abs(dx)))
        }
        segs.release()
        // نسخة 25: الخطوط المايلة (برواز الورقة اللي تحت، بيبان متقطع فبندور على خطوط أقصر) بنحسبها بس لما نحتاجها
        val tv by lazy {
            val segs2 = Mat(); val r = ArrayList<DoubleArray>()   // خطوط مايلة: من، لحد، طول
            Imgproc.HoughLinesP(ink, segs2, 1.0, Math.PI / 360, (0.08 * min(w, h)).toInt(), 0.1 * min(w, h), 0.01 * min(w, h))
            for (i in 0 until segs2.rows()) {
                val l = segs2.get(i, 0); val dx = l[2] - l[0]; val dy = l[3] - l[1]
                if (abs(dx) > 0.03 * abs(dy) && abs(dx) <= 0.45 * abs(dy)) r.add(doubleArrayOf(min(l[0], l[2]), max(l[0], l[2]), Math.hypot(dx, dy)))
            }
            segs2.release(); r
        }
        // side: 0 شمال، 1 يمين، 2 فوق، 3 تحت → مكان القص الجديد أو null
        // بنقص بس لما يبقى فيه خط برواز طويل مستقيم قريب من الحرف، وبره منه خط طويل مايل (برواز ورقة تحتها) وحبر
        fun pick(side: Int): Int? {
            val vert = side < 2; val outerLow = side == 0 || side == 2
            val L = if (vert) w else h; val S = if (vert) h else w
            val ls = if (vert) vs else hs
            val cands = ls.map { it[0] }.distinct().filter { val d = if (outerLow) it else L - it; d > 0.01 * L && d < 0.22 * L }
                .filter { c -> ls.filter { abs(it[0] - c) < 4 }.sumOf { it[1] } >= 0.6 * S }
            if (cands.isEmpty()) return null
            val pos = (if (outerLow) cands.minOrNull()!! else cands.maxOrNull()!!).toInt()
            val m = max(3, (0.008 * L).toInt())
            val out = if (vert) { if (outerLow) frac(0, pos - m, 0, h) else frac(pos + m, w, 0, h) }
                      else { if (outerLow) frac(0, w, 0, pos - m) else frac(0, w, pos + m, h) }
            // لازم يبقى فيه فاصل أبيض بين البرواز واللي بره (حرف الورقة)، وإلا يبقى اللي بره جزء من نفس الورقة
            val band = max(4, (0.015 * L).toInt())
            val near = if (vert) { if (outerLow) frac(pos - m - band, pos - m, 0, h) else frac(pos + m, pos + m + band, 0, h) }
                       else { if (outerLow) frac(0, w, pos - m - band, pos - m) else frac(0, w, pos + m, pos + m + band) }
            if (out < 0.02 || near > 0.015) return null
            val tilted = tv.filter { if (outerLow) it[1] < pos - 3 else it[0] > pos + 3 }.sumOf { it[2] }
            return if (tilted >= 0.25 * S) (if (outerLow) pos - m else pos + m) else null
        }
        val cut = IntArray(4) { -1 }
        for (sd in 0 until 2) cut[sd] = pick(sd) ?: -1   // شمال ويمين بس: فوق وتحت بيبقى فيهم كلام من نفس الورقة
        ink.release()
        if (cut.all { it < 0 }) return null
        val x0 = if (cut[0] >= 0) (cut[0] / s).toInt() else 0
        val x1 = if (cut[1] >= 0) (cut[1] / s).toInt() else w0
        val y0 = if (cut[2] >= 0) (cut[2] / s).toInt() else 0
        val y1 = if (cut[3] >= 0) (cut[3] / s).toInt() else h0
        if (x1 - x0 < 0.6 * w0 || y1 - y0 < 0.6 * h0) return null
        return Rect(x0, y0, x1 - x0, y1 - y0)
    }

    /** نسبة الحتة اللي هتدخل بالتوسيع اللي لونها زي حرف الصفحة من جوه */
    private fun paperFrac(rgba: Mat, qOld: Array<Point>, qNew: Array<Point>): Double {
        val s = 600.0 / max(rgba.cols(), rgba.rows())
        val sm = Mat(); Imgproc.resize(rgba, sm, Size(), s, s, Imgproc.INTER_AREA)
        Imgproc.GaussianBlur(sm, sm, Size(0.0, 0.0), 1.5)
        val rgb = Mat(); Imgproc.cvtColor(sm, rgb, Imgproc.COLOR_RGBA2RGB); sm.release()
        val lab = Mat(); Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab); rgb.release()
        val w = lab.cols(); val h = lab.rows()
        fun poly(q: Array<Point>): Mat {
            val m = Mat.zeros(h, w, CvType.CV_8U)
            Imgproc.fillPoly(m, listOf(MatOfPoint(*q.map { Point(Math.floor(it.x * w), Math.floor(it.y * h)) }.toTypedArray())), Scalar(255.0))
            return m
        }
        val mo = poly(qOld); val mn = poly(qNew)
        val strip = Mat(); Core.subtract(mn, mo, strip)
        val ns = Core.countNonZero(strip)
        if (ns < 20) { mo.release(); mn.release(); strip.release(); lab.release(); return 1.0 }
        val er = Mat(); Imgproc.erode(mo, er, Mat.ones(9, 9, CvType.CV_8U))
        val near = Mat(); Imgproc.dilate(strip, near, Mat.ones(11, 11, CvType.CV_8U))
        val band = Mat(); Core.subtract(mo, er, band); Core.bitwise_and(band, near, band)
        er.release(); near.release(); mo.release(); mn.release()
        val L = ByteArray(w * h * 3); lab.get(0, 0, L); lab.release()
        val B = ByteArray(w * h); band.get(0, 0, B); band.release()
        val Sx = ByteArray(w * h); strip.get(0, 0, Sx); strip.release()
        val ch = Array(3) { ArrayList<Int>() }
        for (i in 0 until w * h) if (B[i].toInt() != 0) for (c in 0..2) ch[c].add(L[i * 3 + c].toInt() and 255)
        if (ch[0].size < 10) return 1.0
        val ref = DoubleArray(3) { c -> val a = ch[c].sorted(); if (a.size % 2 == 1) a[a.size / 2].toDouble() else (a[a.size / 2 - 1] + a[a.size / 2]) / 2.0 }
        var tot = 0; var ok = 0
        for (i in 0 until w * h) if (Sx[i].toInt() != 0) {
            tot++
            var d2 = 0.0
            for (c in 0..2) { val d = (L[i * 3 + c].toInt() and 255) - ref[c]; d2 += d * d }
            if (d2 < 22.0 * 22.0) ok++
        }
        return if (tot == 0) 1.0 else ok.toDouble() / tot
    }

    /** يكبّر الأركان لحد ما مايبقاش فيه كلام مقصوص على أي حرف (5 مرات بالكتير) */
    private fun fitToPrint(rgba: Mat, q0: Array<Point>, lock: BooleanArray = BooleanArray(4)): Array<Point> {
        var q = q0
        // نسخة صغيرة تكفي للفحص وأسرع
        val sc = minOf(1.0, 1400.0 / max(rgba.cols(), rgba.rows()))
        val small = Mat(); Imgproc.resize(rgba, small, Size(), sc, sc, Imgproc.INTER_AREA)
        val W = small.cols().toDouble(); val H = small.rows().toDouble()
        // نسخة 23: الفحص على الرمادي (لون واحد بدل 4، أسرع)
        val smallG = Mat(); Imgproc.cvtColor(small, smallG, Imgproc.COLOR_RGBA2GRAY)
        try {
            for (i in 0 until 5) {
                val wp = warp(smallG, Array(4) { Point(q[it].x * W, q[it].y * H) })
                val g = enhance(wp, 1000); wp.release()
                val cs = cutSides(g); g.release()
                val bad = cs.filter { it.value.size >= 3 && !lock[listOf("top", "rig", "bot", "lef").indexOf(it.key)] }
                if (bad.isEmpty()) break
                var grew = false
                for ((sd, ts) in bad) {
                    val qn = grow(q, sd, ts)
                    // نوسّع بس لو اللي هيدخل شبه ورق الصفحة نفسها (مش إيد ولا قماش ولا كيس)
                    if (paperFrac(small, q, qn) >= 0.5) { q = qn; grew = true }
                }
                if (!grew) break
            }
        } catch (e: Throwable) {
            return q0
        } finally { small.release(); smallG.release() }
        return q
    }

    fun fullStraighten(gray: Mat): Mat {
        val lf = lineFit(gray)
        var g = deskew(lf)
        if (lf !== gray) gray.release()
        if (g !== lf) lf.release()
        // نسخة 21: لو فيه إطار مطبوع، هو المرجع (مرتين عشان التاني يكمّل اللي فضل)
        val fr1 = frameRect(g)
        if (fr1 != null) {
            if (fr1 !== g) g.release(); g = fr1
            val fr2 = frameRect(g)
            if (fr2 != null && fr2 !== g) { g.release(); g = fr2 }
            val cv = curveFix(g); if (cv !== g) g.release()
            return cv
        }
        // خطوط رأسية قريبة من حافة الصورة دي غالبًا حرف الورقة نفسه مش إطار مطبوع، فمبتلغيش التعديل بالهوامش
        val (vl, vw, _) = verticalLines(g)
        val useMargins = vl.none { it[0] > 0.15 * vw && it[0] < 0.85 * vw }
        for (i in 0 until 2) {
            val st = straighten(g, useMargins) ?: break
            if (st !== g) g.release()
            g = st
        }
        val fr = frameFix(g); if (fr !== g) g.release(); g = fr
        val sd = sideFix(g); if (sd !== g) g.release(); g = sd
        val cv = curveFix(g); if (cv !== g) g.release(); g = cv
        // نسخة 20: لو هامش الكلام لسه مايل بعد كل ده (أكتر من درجة تقريبًا) نعدله مرة أخيرة
        if (!vl.any { it[0] > 0.15 * vw && it[0] < 0.85 * vw }) {
            val last = straighten(g, true, 0.018)
            if (last != null) { g.release(); g = last }
        }
        return g
    }

    // ---------- الكل مع بعض ----------
    /** أقصى ضلع للمعالجة حسب الذاكرة المتاحة للبرنامج (largeHeap) */
    fun maxSide(): Int {
        val mb = Runtime.getRuntime().maxMemory() / (1024 * 1024)
        return when {
            mb >= 384 -> 3000
            mb >= 256 -> 2600
            mb >= 160 -> 2200
            else -> 1800
        }
    }

    /** نتيجة المعالجة: الأركان المستخدمة (نِسَب) + اللفة اللي اتعملت */
    class Result(val quad: Array<Point>, val rotation: Int)

    /**
     * manual != null يعني المستخدم عدّل الأركان بنفسه.
     * rotation != null يعني المستخدم لف الصفحة بنفسه: نستخدم لفته ومنشغّلش التدوير التلقائي.
     */
    fun process(orig: File, outFile: File, manual: Array<Point>?, rotation: Int? = null, color: Boolean = false, preview: ((Mat) -> Unit)? = null): Result {
        return try {
            processAt(orig, outFile, manual, rotation, color, maxSide(), preview)
        } catch (e: OutOfMemoryError) {
            // ذاكرة قليلة: نجرب تاني بدقة أقل بدل ما الصفحة تفضل فاشلة
            System.gc()
            processAt(orig, outFile, manual, rotation, color, maxSide() / 2, preview)
        }
    }

    /**
     * نسخة 27: لو ورقة تانية نايمة على طرف الصفحة (مقلوبة أو مكرمشة)، الأركان بتمسك حرفها،
     * فيطلع حرف واحد مايل جامد في نص الكلام وهو مش ماشي مع الحرف اللي قصاده.
     * لو حرفين متقابلين ماشيين مع بعض والاتنين التانيين لأ، الحرف الشاذ بيتعدل يبقى موازي للي قصاده
     * من عند الركن اللي بره أكتر (عشان مانقصش كلام).
     */
    private fun fixOddEdge(q: Array<Point>, bw: Int, bh: Int, lock: BooleanArray): Array<Point> {
        val P = Array(4) { Point(q[it].x * bw, q[it].y * bh) }   // فوق-شمال، فوق-يمين، تحت-يمين، تحت-شمال
        fun ang(a: Point, b: Point) = Math.toDegrees(Math.atan2(b.y - a.y, b.x - a.x))
        fun angV(a: Point, b: Point) = Math.toDegrees(Math.atan2(b.x - a.x, b.y - a.y))
        val at = ang(P[0], P[1]); val ab = ang(P[3], P[2]); val al = angV(P[0], P[3]); val ar = angV(P[1], P[2])
        fun cross(a1: Point, a2: Point, b1: Point, b2: Point): Point? {
            val d = (a2.x - a1.x) * (b2.y - b1.y) - (a2.y - a1.y) * (b2.x - b1.x)
            if (abs(d) < 1e-9) return null
            val t = ((b1.x - a1.x) * (b2.y - b1.y) - (b1.y - a1.y) * (b2.x - b1.x)) / d
            return Point(a1.x + t * (a2.x - a1.x), a1.y + t * (a2.y - a1.y))
        }
        val out = P.map { Point(it.x, it.y) }.toTypedArray()
        // المنظور العادي (الموبايل مايل) بيخلّي الحرفين المتقابلين مايلين عكس بعض بنفس القدر؛ الحرف الشاذ مش كده
        if (abs(at - ab) > 8 && abs(at + ab) > 8 && abs(al - ar) < 3) {
            val exp = -(al + ar) / 2   // ميل الحرف الأفقي المتوقع من الحرفين الرأسيين
            val topBad = abs(at - exp) > abs(ab - exp)
            if (lock[if (topBad) 0 else 2]) return q      // نسخة 39: واقف على حرف ورقة فعلًا، يبقى الميل ده حقيقي
            val (good0, good1) = if (topBad) P[3] to P[2] else P[0] to P[1]
            val dx = good1.x - good0.x; val dy = good1.y - good0.y
            // الركن اللي بره أكتر: فوق = الأعلى، تحت = الأوطى (بالنسبة لاتجاه الحرف السليم)
            val c0 = if (topBad) P[0] else P[3]; val c1 = if (topBad) P[1] else P[2]
            fun off(c: Point) = (c.y - good0.y) * dx - (c.x - good0.x) * dy
            val far = if (topBad) (if (off(c0) < off(c1)) c0 else c1) else (if (off(c0) > off(c1)) c0 else c1)
            val f2 = Point(far.x + dx, far.y + dy)
            val nl = cross(far, f2, P[0], P[3]) ?: return q; val nr = cross(far, f2, P[1], P[2]) ?: return q
            if (topBad) { out[0] = nl; out[1] = nr } else { out[3] = nl; out[2] = nr }
        } else if (abs(al - ar) > 8 && abs(al + ar) > 8 && abs(at - ab) < 3) {
            val exp = -(at + ab) / 2
            val leftBad = abs(al - exp) > abs(ar - exp)
            if (lock[if (leftBad) 3 else 1]) return q
            val (good0, good1) = if (leftBad) P[1] to P[2] else P[0] to P[3]
            val dx = good1.x - good0.x; val dy = good1.y - good0.y
            val c0 = if (leftBad) P[0] else P[1]; val c1 = if (leftBad) P[3] else P[2]
            fun off(c: Point) = (c.x - good0.x) * dy - (c.y - good0.y) * dx
            val far = if (leftBad) (if (off(c0) < off(c1)) c0 else c1) else (if (off(c0) > off(c1)) c0 else c1)
            val f2 = Point(far.x + dx, far.y + dy)
            val nt = cross(far, f2, P[0], P[1]) ?: return q; val nb = cross(far, f2, P[3], P[2]) ?: return q
            if (leftBad) { out[0] = nt; out[3] = nb } else { out[1] = nt; out[2] = nb }
        } else return q
        val r = Array(4) { Point((out[it].x / bw).coerceIn(0.0, 1.0), (out[it].y / bh).coerceIn(0.0, 1.0)) }
        return if (plausible(r, bw, bh, 0.08)) r else q
    }

    private fun isFullFrame(q: Array<Point>) =
        q.all { (it.x < 0.01 || it.x > 0.99) && (it.y < 0.01 || it.y > 0.99) }

    /** يوسّع الأركان شوية لبره (حوالي 1% من كل ناحية) عشان لو الأركان جت جوه الورقة بسنة مايتقصش كلام الحواف */
    private fun expand(q: Array<Point>, f: Double = 1.025): Array<Point> {
        val cx = q.sumOf { it.x } / 4; val cy = q.sumOf { it.y } / 4
        return Array(4) { Point((cx + (q[it].x - cx) * f).coerceIn(0.0, 1.0), (cy + (q[it].y - cy) * f).coerceIn(0.0, 1.0)) }
    }

    /**
     * نسخة 21 زودت: تعديل على الإطار المطبوع لو موجود، وتدوير أدق للصفحة اللي بالعرض.
     * نسخة 19 (ونسخة 20 زودت: تصليح ركن جه جوه الورقة + تعديل أخير لو هامش الكلام لسه مايل):
     * 1) الورقة بتتمط لمستطيل (والأركان التلقائية بتتوسع شوية عشان مايتقصش كلام الحواف)
     * 2) تبييض + لف لو بالعرض (من غير قلب تلقائي)
     * 3) لو الكلام المطبوع نفسه مايل جوه الورقة (زي صورة ضوئية متصورة مايلة):
     *    بيتعدل لمستطيل بالسطور وبالإطار المطبوع — رجعت الخطوة دي بعد ما شلناها في 17
     * 4) القص على الكلام بهامش واسع، ومبيقصش لو الكلام قليل
     */
    private fun processAt(orig: File, outFile: File, manual: Array<Point>?, rotation: Int?, color: Boolean, side: Int, preview: ((Mat) -> Unit)?): Result {
        val bmp = loadOriented(orig, side)
        val digital = if (manual == null) try { digitalPage(bmp) } catch (e: Throwable) { null } else null
        var q = manual?.let { order(it.toList()) } ?: digital ?: detect(bmp)
        val rgba = Mat(); Utils.bitmapToMat(bmp, rgba)
        val bw = bmp.width; val bh = bmp.height
        // نسخة 41: صورة مهزوزة جامد: الكلام بيبقى شرط مايلة بتضحك على حساب الاتجاه فكانت بتتقلب بالعرض، وباهت فكانت بتطلع شبه فاضية
        val shaky = digital == null && try {
            val k = 1600.0 / max(bw, bh); val b = if (k < 1) Bitmap.createScaledBitmap(bmp, (bw * k).toInt(), (bh * k).toInt(), true) else bmp
            val v = Blur.score(b); if (b !== bmp) b.recycle(); v != null && v < .13
        } catch (_: Throwable) { false }
        bmp.recycle()
        var lock = BooleanArray(4)
        // نسخة 22: مفيش توسيع ثابت للأركان (كان بيدخّل الورق اللي تحت)؛ بنوسّع بس الناحية اللي قاصّة كلام
        if (manual == null && digital == null && !isFullFrame(q)) {
            // نسخة 39: نتأكد الأول إن كل ناحية واقفة على حرف ورقة، واللي واقفة ماتتوسّعش
            val sd = Sides.check(rgba, q); lock = sd.lock; q = fitToPrint(rgba, sd.quad, sd.lock)
        }
        if (manual == null && digital == null) q = fixOddEdge(q, bw, bh, lock)
        val qa = Array(4) { Point(q[it].x * bw, q[it].y * bh) }
        // نسخة 23: الصورة بتتحول رمادي الأول وبعدين تتمط (لون واحد بدل 4، أسرع وأخف على الذاكرة). الألوان بس لو مطلوبة
        val small = manual == null && digital == null && normArea(q) < 0.3
        val gray0 = Mat(); Imgproc.cvtColor(rgba, gray0, Imgproc.COLOR_RGBA2GRAY)
        val wg = warp(gray0, qa, !small); gray0.release()
        Imgproc.cvtColor(rgba, rgba, Imgproc.COLOR_RGBA2BGR)
        val warped = warp(rgba, qa, !small)
        rgba.release()
        // نسخة 29: صورتين ماشيين مع بعض: g (التبييض القديم) بيتحسب عليها القص والميل زي ما كانوا بالظبط،
        // وlook (التبييض الجديد، رمادي أو ألوان) هي اللي بتتحفظ، وبياخد نفس كل خطوة
        val enh = enhance(wg); wg.release()
        val sized = Mat(); Imgproc.resize(warped, sized, enh.size(), 0.0, 0.0, if (enh.cols() > warped.cols()) Imgproc.INTER_CUBIC else Imgproc.INTER_AREA); warped.release()
        val off = if (small || digital != null) null else try { Sheets.notPaper(sized) } catch (_: Throwable) { null }
        val white = Whiten.apply(sized, color, shaky); sized.release()
        if (off != null) { enh.setTo(Scalar(255.0), off); white.setTo(Scalar.all(255.0), off); off.release() }
        var g = trim(enh, 0.006); enh.release()
        var look = trim(white, 0.006); white.release()
        fun clean(band: Double) {
            val c = edgeClean(g, band); if (c === g) return
            val m = Mat(); Core.compare(c, g, m, Core.CMP_NE)
            look.setTo(Scalar.all(255.0), m); m.release(); g.release(); g = c
        }
        fun cut(r: Rect?) {
            if (r == null) return
            val a = g.submat(r).clone(); g.release(); g = a
            val b = look.submat(r).clone(); look.release(); look = b
        }
        val deg = rotation ?: if (shaky && bh > bw) 0 else autoRotateDeg(g, small)
        val rot = rotateBy(g, deg); if (rot !== g) g.release(); g = rot
        val rl = rotateBy(look, deg); if (rl !== look) look.release(); look = rl
        clean(0.03)
        Whiten.clearEdges(g, look)
        // نسخة 39: لو النواحي الأربعة على حرف الورقة فعلًا، اللي جوه كله مطبوع (برواز مزخرف) مش سجادة ولا قماش
        Whiten.clearBlobs(g, look, lock.all { it })
        if (!lock.all { it }) Whiten.clearSpeckle(g, look)
        // نسخة 35: كلام الورقة اللي تحت يتشال قبل حساب الميل (كان بيلخبطه)
        if (!small) try { Sheets.clearForeign(g, look) } catch (_: Throwable) {}
        // نسخة 24: الصفحة تبان للمستخدم من هنا وهي لسه بتتعدل في الخلفية
        if (preview != null) try { preview(look) } catch (_: Throwable) {}
        // نسخة 23: تعديل الميل والسطور على نسخة صغيرة، وتعديل واحد بالحجم الكامل، والقص على الورقة نفسها
        // نسخة 40: التعديل بيقيس الميل من تحت وبيمدّه لفوق، فساعات بيزوّده. ناخد نتيجته بس لو سطور الكلام بقت أعدل فعلًا
        run {
            val t0 = Flat.tiltOf(g); val (sp, sl) = straightenPage(g, look); val t1 = Flat.tiltOf(sp)
            if (t0 >= 0 && t1 > t0 + 0.15) { sp.release(); sl.release() } else { g.release(); look.release(); g = sp; look = sl }
        }
        cut(trimEdges(g))
        cut(trimDark(g))
        clean(0.02)
        if (!small) try {
            Sheets.clearForeign(g, look)
            // نسخة 38: فرد انحناءات الورقة بخطوط الجدول، وشيل خط الطيّة اللي عند الدبوس
            Flat.apply(g, look)?.let { (a, b) -> g.release(); look.release(); g = a; look = b }
            Flat.corner(g, look)
            Sheets.frame(g, look)?.let { look.release(); look = it }
        } catch (_: Throwable) {}
        g.release(); g = look
        // توضيح خفيف في الآخر
        val bl = Mat(); Imgproc.GaussianBlur(g, bl, Size(0.0, 0.0), 1.0)
        Core.addWeighted(g, 1.6, bl, -0.6, 0.0, g); bl.release()
        val tmp = File(outFile.path + ".tmp.jpg")
        Imgcodecs.imwrite(tmp.path, g, MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 85, Imgcodecs.IMWRITE_JPEG_OPTIMIZE, 1))
        g.release()
        if (!tmp.renameTo(outFile)) { outFile.delete(); tmp.renameTo(outFile) }
        return Result(q, deg)
    }
}
