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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * خطوات المعالجة (نفس اللي اتجربت على صورك):
 * 1) نموذج ذكاء اصطناعي يحدد الورقة  2) تحديد الأربع أركان بخطوط مستقيمة
 * 3) مطّ الورقة لمستطيل  4) تبييض الخلفية وتسويد الكلام  5) تعديل الميل المتبقي من السطور
 */
object Processor {
    lateinit var net: CornerNet
    lateinit var seg: Segmenter

    // آخر زاوية ميل لقاها deskew (عشان fullStraighten يقرر يعمل تمريرة تانية ولا لأ)
    @Volatile private var lastDeskewAngle = 0.0

    // ---------- تحميل الصورة بالاتجاه الصحيح ----------
    fun loadOriented(f: File, maxSide: Int = 2400): Bitmap {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2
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

    // ---------- اكتشاف الأركان (نِسَب 0..1) ----------
    fun detect(bmp: Bitmap): Array<Point> {
        val full = arrayOf(Point(0.0, 0.0), Point(1.0, 0.0), Point(1.0, 1.0), Point(0.0, 1.0))
        return try {
            val sc = 900.0 / max(bmp.width, bmp.height)
            val ww = (bmp.width * sc).toInt(); val wh = (bmp.height * sc).toInt()
            var q: Array<Point>? = null
            // النموذج الأول: أركان الورقة اللي فوق مباشرة
            var cn: Array<Point>? = null
            try {
                val (pts, score) = net.detect(bmp)
                if (score > 0.5f && pts.size == 4) {
                    val o = order(pts.toList())
                    if (Imgproc.contourArea(MatOfPoint2f(*o)) > 0.08 &&
                        Imgproc.isContourConvex(MatOfPoint(*o.map { Point(it.x * 1000, it.y * 1000) }.toTypedArray()))) cn = o
                }
            } catch (e: Throwable) { }
            // النموذج التاني: شكل الورق كله، بيراجع على الأول
            var m: Mat? = null; var unsure = 1.0
            try {
                val m320 = seg.mask(bmp)
                m = Mat(); Imgproc.resize(m320, m, Size(ww.toDouble(), wh.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
                val u = Mat(); Core.inRange(m, Scalar(31.0), Scalar(219.0), u)
                unsure = Core.countNonZero(u).toDouble() / (ww * wh)
            } catch (e: Throwable) { }
            if (cn != null) {
                if (m == null || unsure > 0.1) return cn          // التاني مش متأكد: نصدّق الأول
                val qm = Mat.zeros(wh, ww, CvType.CV_8U)
                Imgproc.fillPoly(qm, listOf(MatOfPoint(*cn.map { Point(it.x * ww, it.y * wh) }.toTypedArray())), Scalar(255.0))
                val both = Mat(); val mb = Mat(); Imgproc.threshold(m, mb, 127.0, 255.0, Imgproc.THRESH_BINARY)
                Core.bitwise_and(mb, qm, both)
                val inside = Core.countNonZero(both).toDouble() / max(1, Core.countNonZero(qm))
                if (inside > 0.85) return cn                         // الاتنين متفقين
            }
            if (m != null && unsure < 0.1) {
                val b = Mat(); Imgproc.threshold(m, b, 127.0, 255.0, Imgproc.THRESH_BINARY)
                q = fitQuad(b)
            }
            if (q == null) {
                // الورقة مالية الكادر: نفصل الورق الأبيض عن الخلفية الأغمق
                val small = Bitmap.createScaledBitmap(bmp, ww, wh, true)
                val rgba = Mat(); Utils.bitmapToMat(small, rgba); small.recycle()
                val g = Mat(); Imgproc.cvtColor(rgba, g, Imgproc.COLOR_RGBA2GRAY)
                rgba.release()
                Imgproc.morphologyEx(g, g, Imgproc.MORPH_CLOSE, Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(15.0, 15.0)))
                Imgproc.GaussianBlur(g, g, Size(5.0, 5.0), 0.0)
                val b = Mat(); Imgproc.threshold(g, b, 0.0, 255.0, Imgproc.THRESH_BINARY + Imgproc.THRESH_OTSU)
                Imgproc.morphologyEx(b, b, Imgproc.MORPH_OPEN, Mat.ones(9, 9, CvType.CV_8U))
                q = fitQuad(b)
            }
            if (q == null) full else Array(4) { Point(q[it].x / ww, q[it].y / wh) }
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

    fun warp(img: Mat, q: Array<Point>): Mat {
        val (tl, tr, br, bl) = q
        val w = max(dist(tr, tl), dist(br, bl)).toInt()
        var h = max(dist(bl, tl), dist(br, tr)).toInt()
        if (abs(h.toDouble() / w - 1.414) < 0.18) h = (w * 1.414).toInt()   // مقاس A4
        val src = MatOfPoint2f(tl, tr, br, bl)
        val dst = MatOfPoint2f(Point(0.0, 0.0), Point(w.toDouble(), 0.0), Point(w.toDouble(), h.toDouble()), Point(0.0, h.toDouble()))
        val mtx = Imgproc.getPerspectiveTransform(src, dst)
        val out = Mat()
        Imgproc.warpPerspective(img, out, mtx, Size(w.toDouble(), h.toDouble()), Imgproc.INTER_CUBIC, Core.BORDER_REPLICATE)
        src.release(); dst.release(); mtx.release()
        return out
    }

    // ---------- تبييض الخلفية وتسويد الكلام ----------
    fun enhance(rgba: Mat, targetW: Int = 2000): Mat {
        val g = Mat(); Imgproc.cvtColor(rgba, g, Imgproc.COLOR_RGBA2GRAY)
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
        // درجات الألوان على الدقة الأصلية (بتحافظ على الخطوط الرفيعة زي الإطار)
        val f = Mat(); n.convertTo(f, CvType.CV_32F, 1.0 / 255)
        n.release()
        // تبييض أخف من الأول (0.18 بدل 0.25) عشان الحبر الخفيف / الرصاص ما يتمسحش
        Core.subtract(f, Scalar(0.18), f); Core.multiply(f, Scalar(1.0 / 0.75), f)
        Core.max(f, Scalar(0.0), f); Core.min(f, Scalar(1.0), f)
        val s = targetW.toDouble() / f.cols()
        Imgproc.resize(f, f, Size(), s, s, if (s > 1) Imgproc.INTER_CUBIC else Imgproc.INTER_AREA)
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
            if (cw < 0.15 * w || ch < 8 || ch > 0.06 * h) continue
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

    /** عدد السطور الطويلة الصالحة للتصويت على الاتجاه (نفس شروط upDownScore) */
    private fun usableLineCount(ink: Mat): Int {
        val h = ink.rows(); val w = ink.cols()
        val blob = Mat()
        Imgproc.morphologyEx(ink, blob, Imgproc.MORPH_CLOSE, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(25.0, 1.0)))
        val labels = Mat(); val stats = Mat(); val cent = Mat()
        val n = Imgproc.connectedComponentsWithStats(blob, labels, stats, cent, 8, CvType.CV_32S)
        var count = 0
        for (k in 1 until n) {
            val cw = stats.get(k, Imgproc.CC_STAT_WIDTH)[0].toInt(); val ch = stats.get(k, Imgproc.CC_STAT_HEIGHT)[0].toInt()
            if (cw < 0.15 * w || ch < 8 || ch > 0.06 * h) continue
            count++
        }
        return count
    }

    /**
     * يلف الصفحة لوحدها لو متصورة بالعرض أو مقلوبة.
     * التعديل: بنقيس اتجاه الكتابة في الاتجاهين (0° و 180°) وبنقلب بس لو الفايز
     * واضح بفرق كبير (|الفايز| > 0.02 والفرق > 0.01)؛ لو الإشارة ضعيفة أو
     * السطور الصالحة أقل من 3 بنسيب الصفحة زي ما هي بدل ما نقلبها غلط.
     * ده مهم للعربي بخط الإيد لأن تخمين الاتجاه فيه أضعف من المطبوع.
     */
    fun autoRotate(g: Mat): Mat {
        val s = 1000.0 / g.cols()
        val sm = Mat(); Imgproc.resize(g, sm, Size(), s, s, Imgproc.INTER_AREA)
        val ink = Mat()
        Imgproc.adaptiveThreshold(sm, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        val ink90 = Mat(); Core.rotate(ink, ink90, Core.ROTATE_90_CLOCKWISE)
        val ink180 = Mat(); Core.rotate(ink, ink180, Core.ROTATE_180)
        val ls0 = linesScore(ink)
        val ls90 = linesScore(ink90)
        // بالعرض؟ لازم فرق واضح (1.10) مش مجرد أفضلية بسيطة
        val isLandscape = ls90 > ls0 * 1.10
        val code: Int
        if (isLandscape) {
            // الاتجاهين الممكنين بالعرض: 90° يمين أو 90° شمال
            val ink90Flip = Mat(); Core.rotate(ink90, ink90Flip, Core.ROTATE_180)
            val upCw = upDownScore(ink90)
            val upCcw = upDownScore(ink90Flip)
            val lines = usableLineCount(ink90)
            if (lines < 3) return g
            val best = maxOf(upCw, upCcw)
            if (best <= 0.02 || abs(upCw - upCcw) <= 0.01) return g
            code = if (upCw > upCcw) Core.ROTATE_90_CLOCKWISE else Core.ROTATE_90_COUNTERCLOCKWISE
        } else {
            val up0 = upDownScore(ink)
            val up180 = upDownScore(ink180)
            val lines = usableLineCount(ink)
            if (lines < 3) return g
            val best = maxOf(up0, up180)
            if (best <= 0.02 || abs(up0 - up180) <= 0.01) return g
            if (up180 <= up0) return g
            code = Core.ROTATE_180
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
    // أسرع: بحث بخطوة 0.5° على -12..+12 (49 تجربة بدل 121)
    fun deskew(gray: Mat, maxDeg: Double = 12.0): Mat {
        val s = 600.0 / gray.cols()
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        val c = Point(ink.cols() / 2.0, ink.rows() / 2.0)
        var best = -1.0; var bestA = 0.0
        val r = Mat(); val sums = Mat()
        var a = -maxDeg
        while (a <= maxDeg + 1e-6) {
            Imgproc.warpAffine(ink, r, Imgproc.getRotationMatrix2D(c, a, 1.0), ink.size())
            Core.reduce(r, sums, 1, Core.REDUCE_SUM, CvType.CV_64F)
            val mean = MatOfDouble(); val sd = MatOfDouble(); Core.meanStdDev(sums, mean, sd)
            val v = sd.get(0, 0)[0]
            if (v > best) { best = v; bestA = a }
            a += 0.5
        }
        lastDeskewAngle = bestA
        if (abs(bestA) < 0.2) return gray
        val out = Mat()
        Imgproc.warpAffine(gray, out, Imgproc.getRotationMatrix2D(Point(gray.cols() / 2.0, gray.rows() / 2.0), bestA, 1.0),
            gray.size(), Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        return out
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

    fun straighten(gray: Mat, useMargins: Boolean = true): Mat? {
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
        val src: Array<Point> = if (useMargins && fr.n >= 4 && fl.n >= 4) arrayOf(
            isect(ytop, stop, fl.a, fl.b), isect(ytop, stop, fr.a, fr.b),
            isect(ybot, sbot, fr.a, fr.b), isect(ybot, sbot, fl.a, fl.b))
        else {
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
        val out = Mat()
        Imgproc.warpPerspective(gray, out, mtx, Size(w0.toDouble(), h0.toDouble()), Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        return out
    }

    /** آخر خطوة: الإطار المطبوع أو حدود الجدول يمين وشمال يبقوا رأسيين بالظبط */
    fun frameFix(gray: Mat): Mat {
        val w0 = gray.cols(); val h0 = gray.rows(); val s = 1000.0 / w0
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val wd = g.cols().toDouble(); val hd = g.rows().toDouble()
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        val segs = Mat()
        Imgproc.HoughLinesP(ink, segs, 1.0, Math.PI / 720, (0.15 * hd).toInt(), 0.25 * hd, 0.02 * hd)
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
        Imgproc.warpPerspective(gray, out, Imgproc.getPerspectiveTransform(src, dst), Size(w0.toDouble(), h0.toDouble()),
            Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, Scalar(255.0))
        return out
    }

    /** الورقة لو منحنية (مش مفرودة على سطح ناشف): نفرد حدود الإطار المنحنية سطر بسطر */
    fun curveFix(gray: Mat): Mat {
        val w0 = gray.cols(); val h0 = gray.rows(); val s = 1000.0 / w0
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val w = g.cols(); val h = g.rows()
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        val segs = Mat()
        Imgproc.HoughLinesP(ink, segs, 1.0, Math.PI / 720, (0.1 * h).toInt(), 0.15 * h, 0.02 * h)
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
        return out
    }

    /** خطوط رأسية مطبوعة طويلة (إطار/جدول)؟ لو موجودة نعتمد عليها بدل حروف السطور */
    private fun verticalLines(gray: Mat): Triple<List<DoubleArray>, Double, Double> {
        val s = 1000.0 / gray.cols()
        val g = Mat(); Imgproc.resize(gray, g, Size(), s, s, Imgproc.INTER_AREA)
        val wd = g.cols().toDouble(); val hd = g.rows().toDouble()
        val ink = Mat()
        Imgproc.adaptiveThreshold(g, ink, 255.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 25, 15.0)
        val segs = Mat()
        Imgproc.HoughLinesP(ink, segs, 1.0, Math.PI / 720, (0.15 * hd).toInt(), 0.35 * hd, 0.02 * hd)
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
        return out
    }

    fun fullStraighten(gray: Mat): Mat {
        var g = deskew(gray)
        if (g !== gray) gray.release()
        val useMargins = verticalLines(g).first.isEmpty()
        // تمريرة straighten واحدة تكفي غالباً؛ التانية بس لو الميل كان كبير (> 2°)
        val passes = if (abs(lastDeskewAngle) > 2.0) 2 else 1
        for (i in 0 until passes) {
            val st = straighten(g, useMargins) ?: break
            if (st !== g) g.release()
            g = st
        }
        val fr = frameFix(g); if (fr !== g) g.release(); g = fr
        val sd = sideFix(g); if (sd !== g) g.release(); g = sd
        val cv = curveFix(g); if (cv !== g) g.release()
        return cv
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

    /** يرجّع الأركان المستخدمة (نِسَب). manual != null يعني المستخدم عدّل الأركان بنفسه */
    fun process(orig: File, outFile: File, manual: Array<Point>?): Array<Point> {
        return try {
            processAt(orig, outFile, manual, maxSide())
        } catch (e: OutOfMemoryError) {
            // ذاكرة قليلة: نجرب تاني بدقة أقل بدل ما الصفحة تفضل فاشلة
            System.gc()
            processAt(orig, outFile, manual, maxSide() / 2)
        }
    }

    private fun processAt(orig: File, outFile: File, manual: Array<Point>?, side: Int): Array<Point> {
        val bmp = loadOriented(orig, side)
        val q = manual?.let { order(it.toList()) } ?: detect(bmp)
        val rgba = Mat(); Utils.bitmapToMat(bmp, rgba)
        val qa = Array(4) { Point(q[it].x * bmp.width, q[it].y * bmp.height) }
        bmp.recycle()
        val warped = warp(rgba, qa); rgba.release()
        val enh = enhance(warped); warped.release()
        val tr = trim(enh, 0.006); enh.release()
        val rot = autoRotate(tr); if (rot !== tr) tr.release()
        val cl = edgeClean(rot, 0.08); if (cl !== rot) rot.release()
        // حشوة أصغر (3% بدل 8%) عشان الصفحة النهائية ما يبقاش حواليها إطار أبيض كبير
        val p = (0.03 * cl.cols()).toInt()
        val padded = Mat(); Core.copyMakeBorder(cl, padded, p, p, p, p, Core.BORDER_CONSTANT, Scalar(255.0))
        cl.release()
        var g = fullStraighten(padded)      // تعديل الميل والإطار من غير ما يتقص حاجة من الأركان
        padded.release()
        // ملحوظة: اتلغى استدعاء cropContent() هنا عمداً — كان بيقص الورقة على حدود
        // الحبر، فالورقة اللي فيها نص صفحة بس كانت بتطلع نص صفحة. الورقة الكاملة
        // بتتحفظ زي ما هي (الدالة نفسها لسه موجودة لو احتجناها بعدين).
        val tmp = File(outFile.path + ".tmp.jpg")
        Imgcodecs.imwrite(tmp.path, g, MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 88, Imgcodecs.IMWRITE_JPEG_OPTIMIZE, 1))
        g.release()
        tmp.renameTo(outFile)
        return q
    }
}
