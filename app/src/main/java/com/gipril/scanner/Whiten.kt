package com.gipril.scanner

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * نسخة 29: تبييض الورقة من غير ما الختم المليان أو التوقيع التخين يتمسحوا (منقول من برنامج «سطر»).
 * الفكرة: لون الورق بيتقدّر من الورق بس، والحبر بيتشال من الحساب. شغال على رمادي أو ألوان (BGR).
 */
object Whiten {
    private const val WHITE = 0.92
    private const val GAMMA = 1.25
    /** أغمق من كده بالنسبة للورق = حبر مليان مش ظل */
    private const val SOLID = 0.42f
    /** ملون أكتر من كده = ختم مش ظل (الظل لونه قريب من الورق) */
    private const val TINTED = 0.28f
    /** قد إيه لون الورق القريب من الأبيض بيتحيّد (عشان الاصفرار يروح ولون الختم يفضل) */
    private const val NEUTRAL = 0.85

    private fun gray(m: Mat): Mat {
        val g = Mat()
        if (m.channels() == 1) m.copyTo(g) else Imgproc.cvtColor(m, g, Imgproc.COLOR_BGR2GRAY)
        return g
    }

    private fun rep(m: Mat, c: Int): Mat {
        val o = Mat()
        if (c == 1) m.copyTo(o) else Core.merge(List(c) { m }, o)
        return o
    }

    private fun small(m: Mat, side: Double): Mat {
        val s = min(1.0, side / max(m.cols(), m.rows()))
        val o = Mat()
        Imgproc.resize(m, o, Size(max(8.0, Math.rint(m.cols() * s)), max(8.0, Math.rint(m.rows() * s))), 0.0, 0.0, Imgproc.INTER_AREA)
        return o
    }

    /** تقدير أولي: أفتح لون حوالين كل نقطة */
    private fun rough(sm: Mat): Mat {
        val ks = max(5, (max(sm.cols(), sm.rows()) / 45.0).roundToInt()) or 1
        val k = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(ks.toDouble(), ks.toDouble()))
        val b = Mat(); Imgproc.dilate(sm, b, k); k.release()
        Imgproc.medianBlur(b, b, min(ks, 9) or 1)
        Imgproc.GaussianBlur(b, b, Size(ks * 2.0 + 1, ks * 2.0 + 1), 0.0)
        return b
    }

    /** لون الورق في كل حتة، من غير الحبر */
    private fun paper(img: Mat): Mat {
        val sm = small(img, 700.0)
        val c = sm.channels()
        val r0 = rough(sm)
        val f = Mat(); sm.convertTo(f, CvType.CV_32F)
        var bg = Mat(); r0.convertTo(bg, CvType.CV_32F); r0.release()
        val g = gray(f)
        val sig = max(sm.cols(), sm.rows()) / 30.0
        sm.release()
        val ek = Mat.ones(5, 5, CvType.CV_8U)
        repeat(2) {
            val bgg = gray(bg); Core.max(bgg, Scalar(1.0), bgg)
            val w = Mat(); Core.divide(g, bgg, w); bgg.release()
            Imgproc.threshold(w, w, 0.88, 1.0, Imgproc.THRESH_BINARY)
            Imgproc.erode(w, w, ek)
            val den = Mat(); Imgproc.GaussianBlur(w, den, Size(0.0, 0.0), sig)
            val w3 = rep(w, c); w.release()
            val num = Mat(); Core.multiply(f, w3, num); w3.release()
            Imgproc.GaussianBlur(num, num, Size(0.0, 0.0), sig)
            val d = Mat(); Core.max(den, Scalar(1e-3), d)
            val d3 = rep(d, c); d.release()
            Core.divide(num, d3, num); d3.release()
            // المكان اللي مفيش حواليه ورق كفاية يفضل على التقدير الأولي
            Core.multiply(den, Scalar(1 / 0.15), den); Core.min(den, Scalar(1.0), den)
            val a = rep(den, c); den.release()
            val ia = Mat(); a.convertTo(ia, -1, -1.0, 1.0)
            Core.multiply(num, a, num); Core.multiply(bg, ia, ia); a.release()
            val nb = Mat(); Core.add(num, ia, nb); num.release(); ia.release(); bg.release()
            bg = nb
        }
        ek.release(); g.release(); f.release()
        bg.convertTo(bg, CvType.CV_8U)
        val out = Mat(); Imgproc.resize(bg, out, img.size(), 0.0, 0.0, Imgproc.INTER_LINEAR); bg.release()
        return out
    }

    /**
     * نسخة 30: ظل الموبايل أو الإيد كان بيتحسب حبر زي الختم فيفضل رمادي.
     * دلوقتي لون الورق بيتقاس من قريب (فالظل بيروح)، إلا في الحتت الغامقة قوي أو الملونة (ختم):
     * دي بتتملي بلون الورق اللي حواليها عشان الختم يفضل.
     */
    private fun localPaper(img: Mat): Mat {
        val far = paper(img)
        val s = min(1.0, 420.0 / img.cols())
        val sm = Mat(); Imgproc.resize(img, sm, Size(), s, s, Imgproc.INTER_AREA)
        val near = Mat(); val k = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(9.0, 9.0))
        Imgproc.morphologyEx(sm, near, Imgproc.MORPH_CLOSE, k); k.release()
        Imgproc.medianBlur(near, near, 7)
        val fs = Mat(); Imgproc.resize(far, fs, sm.size(), 0.0, 0.0, Imgproc.INTER_AREA); far.release(); sm.release()
        val w = near.cols(); val h = near.rows(); val c = near.channels()
        val a = ByteArray(w * h * c); near.get(0, 0, a); val b = ByteArray(w * h * c); fs.get(0, 0, b); fs.release()
        // 1 = ورق (أو ظل عليه)، 0 = حتة حبر مليانة
        val ok = ByteArray(w * h); val dim = ByteArray(w * h)
        for (i in 0 until w * h) {
            var mx = 0f; var mn = 9f; var sum = 0f
            for (j in 0 until c) {
                val r = (a[i * c + j].toInt() and 255) / max(1, b[i * c + j].toInt() and 255).toFloat()
                if (r > mx) mx = r; if (r < mn) mn = r; sum += r
            }
            ok[i] = if (sum / c < SOLID || (mx - mn) / max(mx, 0.01f) > TINTED) 0 else 1
            if (sum / c < 0.66f) dim[i] = 1
        }
        // نسخة 39: شريط الترويسة المطبوع (عريض ورفيع وفي أول الصفحة) حبر مش ضل، حتى لو رمادي
        run {
            val dm = Mat(h, w, CvType.CV_8U); dm.put(0, 0, dim); val lb = Mat(); val st = Mat(); val ce = Mat()
            val n = Imgproc.connectedComponentsWithStats(dm, lb, st, ce, 8, CvType.CV_32S); val l = IntArray(w * h); lb.get(0, 0, l); val s0 = IntArray(n * 5); st.get(0, 0, s0)
            dm.release(); lb.release(); st.release(); ce.release()
            val band = BooleanArray(n) { k -> k > 0 && s0[k * 5 + 2] > 0.4 * w && s0[k * 5 + 3] in (0.025 * h).toInt()..(0.16 * h).toInt() && s0[k * 5 + 1] < 0.1 * h && s0[k * 5 + 4] > 0.006 * w * h && s0[k * 5 + 4] > 0.03 * h * s0[k * 5 + 2] }
            if (band.any { it }) for (i in l.indices) if (band[l[i]]) ok[i] = 0
        }
        val m = Mat(h, w, CvType.CV_8U); m.put(0, 0, ok)
        val holes = w * h - Core.countNonZero(m)
        var bg = near
        if (holes > 0) {
            Imgproc.erode(m, m, Mat.ones(9, 9, CvType.CV_8U))
            val f = Mat(); near.convertTo(f, CvType.CV_32F)
            val m1 = Mat(); m.convertTo(m1, CvType.CV_32F)
            val m3 = rep(m1, c)
            val num = Mat(); Core.multiply(f, m3, num); f.release(); m3.release()
            val sig = Size(0.0, 0.0)
            Imgproc.GaussianBlur(num, num, sig, 14.0); Imgproc.GaussianBlur(m1, m1, sig, 14.0)
            // بعيد عن أي ورق: لون الورق العام
            val gone = Mat(); Imgproc.threshold(m1, gone, 0.004, 1.0, Imgproc.THRESH_BINARY_INV); gone.convertTo(gone, CvType.CV_8U)
            Core.max(m1, Scalar(1e-4), m1)
            val d3 = rep(m1, c); m1.release(); Core.divide(num, d3, num); d3.release()
            val fill = Mat(); num.convertTo(fill, CvType.CV_8U); num.release()
            val ff = Mat(h, w, near.type()); ff.put(0, 0, b); ff.copyTo(fill, gone); ff.release(); gone.release()
            near.copyTo(fill, m); near.release()
            bg = fill
        }
        m.release()
        Imgproc.GaussianBlur(bg, bg, Size(0.0, 0.0), 1.5)
        val out = Mat(); Imgproc.resize(bg, out, img.size(), 0.0, 0.0, Imgproc.INTER_CUBIC); bg.release()
        return out
    }

    /** [img] ألوان دايمًا (عشان نعرف الختم الملون من الظل)، والناتج ألوان أو رمادي */
    fun apply(img: Mat, color: Boolean, faint: Boolean = false): Mat {
        var bg = localPaper(img)
        var src = img
        if (!color) { val g = gray(bg); bg.release(); bg = g; src = gray(img) }
        val n = Mat(); Core.divide(src, bg, n, 255.0); bg.release()
        if (src !== img) src.release()
        // نقطة السواد من الحبر نفسه
        val sm = small(n, 700.0); val sg = gray(sm); sm.release()
        val gd = ByteArray((sg.total()).toInt()); sg.get(0, 0, gd); sg.release()
        val hist = IntArray(256); for (b in gd) hist[b.toInt() and 255]++
        var black = 0; var acc = 0
        for (k in 0..255) { acc += hist[k]; if (acc > gd.size * (if (faint) 0.012 else 0.005)) { black = k; break } }
        // نسخة 41: في الصورة المهزوزة الحبر نفسه باهت، فبنغمّقه أكتر
        val lo = min(black, if (faint) 200 else 115) / 255.0
        val lut = Mat(1, 256, CvType.CV_8U)
        lut.put(0, 0, ByteArray(256) {
            val x = ((it / 255.0 - lo) / (WHITE - lo)).coerceIn(0.0, 1.0)
            (255 * Math.pow(x, GAMMA)).roundToInt().toByte()
        })
        Core.LUT(n, lut, n); lut.release()
        if (n.channels() == 3) neutral(n)
        return n
    }

    private fun neutral(n: Mat) {
        val fac = IntArray(256) { l -> (256 * (1 - NEUTRAL * ((l / 255.0 - 0.55) / 0.35).coerceIn(0.0, 1.0))).roundToInt() }
        val w = n.cols(); val row = ByteArray(w * 3)
        for (y in 0 until n.rows()) {
            n.get(y, 0, row)
            var i = 0
            while (i < row.size) {
                val b = row[i].toInt() and 255; val g = row[i + 1].toInt() and 255; val r = row[i + 2].toInt() and 255
                val l = (b + g + r) / 3; val f = fac[l]
                if (f != 256) {
                    row[i] = (l + (((b - l) * f) shr 8)).coerceIn(0, 255).toByte()
                    row[i + 1] = (l + (((g - l) * f) shr 8)).coerceIn(0, 255).toByte()
                    row[i + 2] = (l + (((r - l) * f) shr 8)).coerceIn(0, 255).toByte()
                }
                i += 3
            }
            n.put(y, 0, row)
        }
    }

    /**
     * التبييض القديم كان بيمسح أي حتة غامقة كبيرة، ومنها المكتب اللي باين على حرف الصفحة.
     * الجديد بيسيبها، فبنشيل اللي لازق في الحرف بس: [old] = الصفحة بالتبييض القديم، [look] = بالجديد.
     */
    fun clearEdges(old: Mat, look: Mat) {
        // أغمق لون في كل نقطة (عشان لون الترابيزة الفاتح يبان برضه)
        val g = if (look.channels() == 1) look.clone() else {
            val c = ArrayList<Mat>(); Core.split(look, c)
            Core.min(c[0], c[1], c[0]); Core.min(c[0], c[2], c[0]); c[1].release(); c[2].release(); c[0]
        }
        val s = min(1.0, 900.0 / max(g.cols(), g.rows()))
        val a = Mat(); Imgproc.resize(g, a, Size(), s, s, Imgproc.INTER_AREA); g.release()
        val b = Mat(); Imgproc.resize(old, b, a.size(), 0.0, 0.0, Imgproc.INTER_AREA)
        // غامق في الجديد وفاتح في القديم = حتة غامقة كبيرة
        Core.subtract(b, a, a); b.release()
        val w = a.cols(); val h = a.rows()
        val m = touching(a, 60.0)
        // الظل ولون الترابيزة الخفيف: جنب الحرف بس، عشان مانقربش من ختم
        val weak = touching(a, 20.0); a.release()
        val bx = (w * 0.12).toInt(); val by = (h * 0.12).toInt()
        weak.submat(by, h - by, bx, w - bx).setTo(Scalar(0.0))
        Core.bitwise_or(m, weak, m); weak.release()
        if (Core.countNonZero(m) > 0) {
            Imgproc.dilate(m, m, Mat.ones(7, 7, CvType.CV_8U))
            val full = Mat(); Imgproc.resize(m, full, look.size(), 0.0, 0.0, Imgproc.INTER_NEAREST)
            // جوه الحتة دي: اللي القديم شايفه أبيض يبقى أبيض
            val white = Mat(); Imgproc.threshold(old, white, 200.0, 255.0, Imgproc.THRESH_BINARY)
            Core.bitwise_and(full, white, full); white.release()
            look.setTo(Scalar.all(255.0), full); full.release()
        }
        m.release()
    }

    /**
     * نسخة 34: السواد اللي داخل من بره الورقة (ركبة، سجادة، شنطة) وواصل لحرف الصفحة بيتشال من الصورتين.
     * الشريط المطبوع بعرض الصفحة (زي رأس شركة) بيتساب.
     */
    fun clearBlobs(g: Mat, look: Mat, sure: Boolean = false) {
        val lg = gray(look)
        val s = min(1.0, 900.0 / max(lg.cols(), lg.rows()))
        val a = Mat(); Imgproc.resize(lg, a, Size(), s, s, Imgproc.INTER_AREA); lg.release()
        val w = a.cols(); val h = a.rows()
        Imgproc.threshold(a, a, 150.0, 255.0, Imgproc.THRESH_BINARY_INV)
        // نسبة السواد حوالين كل نقطة: الكلام أقل من كده بكتير
        val d = Mat(); Imgproc.blur(a, d, Size(17.0, 17.0))
        // نسخة 39: لو الأركان متأكدين منها، مانشيلش غير السواد المصمت (البرواز المزخرف والرسومات فيها بياض)
        Imgproc.threshold(d, d, (if (sure) 0.9 else 0.42) * 255, 255.0, Imgproc.THRESH_BINARY)
        val lab = Mat(); val st = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(d, lab, st, cen, 8, CvType.CV_32S); cen.release()
        val kill = BooleanArray(n); var any = false
        for (k in 1 until n) {
            val x = st.get(k, 0)[0].toInt(); val y = st.get(k, 1)[0].toInt(); val cw = st.get(k, 2)[0].toInt(); val ch = st.get(k, 3)[0].toInt()
            if (st.get(k, 4)[0] < 0.0006 * w * h) continue
            if (x > 6 && y > 6 && x + cw < w - 6 && y + ch < h - 6) continue
            if (cw > 0.5 * w && ch < 0.1 * h && ch < 0.25 * cw) continue
            kill[k] = true; any = true
        }
        st.release()
        if (any) {
            val l = IntArray(w * h); lab.get(0, 0, l)
            val m = Mat(h, w, CvType.CV_8U); m.put(0, 0, ByteArray(w * h) { if (kill[l[it]]) -1 else 0 })
            Imgproc.dilate(m, m, Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(19.0, 19.0)))
            val full = Mat(); Imgproc.resize(m, full, look.size(), 0.0, 0.0, Imgproc.INTER_NEAREST); m.release()
            look.setTo(Scalar.all(255.0), full); g.setTo(Scalar(255.0), full); full.release()
        }
        lab.release(); d.release(); a.release()
    }

    /**
     * نسخة 34: شريط السجادة/القماش المنقّط اللي بيطلع على جنب الصفحة.
     * النقش مفيهوش فراغ أبيض بين السطور زي الكلام: أكبر مسافة بيضا حوالين كل نقطة صغيرة. بنمسح الشريط لو طويل وضيّق ولازق في جنب.
     */
    fun clearSpeckle(g: Mat, look: Mat) {
        val lg = gray(look)
        val s = min(1.0, 900.0 / max(lg.cols(), lg.rows()))
        val a = Mat(); Imgproc.resize(lg, a, Size(), s, s, Imgproc.INTER_AREA); lg.release()
        val w = a.cols(); val h = a.rows()
        Imgproc.threshold(a, a, 169.0, 255.0, Imgproc.THRESH_BINARY)
        val d = Mat(); Imgproc.distanceTransform(a, d, Imgproc.DIST_L2, 3); a.release()
        Core.copyMakeBorder(d, d, 20, 20, 20, 20, Core.BORDER_REFLECT)
        Imgproc.dilate(d, d, Mat.ones(21, 21, CvType.CV_8U))
        val mx = d.submat(20, 20 + h, 20, 20 + w).clone(); d.release()
        val v = FloatArray(w * h); mx.get(0, 0, v)
        val lo = Mat(h, w, CvType.CV_8U); lo.put(0, 0, ByteArray(w * h) { if (v[it] < 5.6f) 1 else 0 }); mx.release()
        val lab = Mat(); val st = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(lo, lab, st, cen, 8, CvType.CV_32S); cen.release(); lo.release()
        val l = IntArray(w * h); lab.get(0, 0, l); lab.release()
        val seed = IntArray(n); for (i in l.indices) if (v[i] < 3.6f) seed[l[i]]++
        val kill = BooleanArray(n); var any = false
        for (k in 1 until n) {
            val x = st.get(k, 0)[0].toInt(); val cw = st.get(k, 2)[0].toInt(); val ch = st.get(k, 3)[0].toInt(); val area = st.get(k, 4)[0]
            // رفيع وطويل ولازق في الحرف ومليان: مش عمود كلام
            val thin = min(x, w - x - cw) <= 2 && cw < 0.12 * w && ch > 0.4 * h && area > 0.4 * cw * ch
            if (seed[k] < 0.0012 * w * h || ch < 0.1 * h || cw > 0.24 * w || seed[k] < (if (thin) 0.03 else 0.12) * area) continue
            if (min(x, w - x - cw) > 0.065 * w) continue
            kill[k] = true; any = true
        }
        st.release()
        if (!any) return
        val m = Mat(h, w, CvType.CV_8U); m.put(0, 0, ByteArray(w * h) { if (kill[l[it]]) -1 else 0 })
        Imgproc.dilate(m, m, Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(25.0, 25.0)))
        val b = ByteArray(w * h); m.get(0, 0, b)
        for (y in 0 until h) {      // واللي بين الشريط وحرف الصفحة
            val o = y * w; var p = 0
            while (p < w && b[o + p].toInt() == 0) p++
            if (p < 0.15 * w) for (x in 0 until p) b[o + x] = -1
            p = w - 1
            while (p >= 0 && b[o + p].toInt() == 0) p--
            if (p > 0.85 * w) for (x in p until w) b[o + x] = -1
        }
        m.put(0, 0, b)
        val full = Mat(); Imgproc.resize(m, full, look.size(), 0.0, 0.0, Imgproc.INTER_NEAREST); m.release()
        look.setTo(Scalar.all(255.0), full); g.setTo(Scalar(255.0), full); full.release()
    }

    /** الحتت اللي فرقها أكبر من الحد ولازقة في حرف الصورة */
    private fun touching(diff: Mat, thr: Double): Mat {
        val a = Mat(); Imgproc.threshold(diff, a, thr, 255.0, Imgproc.THRESH_BINARY)
        Imgproc.morphologyEx(a, a, Imgproc.MORPH_OPEN, Mat.ones(3, 3, CvType.CV_8U))
        val w = a.cols(); val h = a.rows()
        val lab = Mat(); val st = Mat(); val cen = Mat()
        val n = Imgproc.connectedComponentsWithStats(a, lab, st, cen, 8, CvType.CV_32S)
        val kill = BooleanArray(n)
        for (k in 1 until n) {
            val x = st.get(k, 0)[0].toInt(); val y = st.get(k, 1)[0].toInt(); val cw = st.get(k, 2)[0].toInt(); val ch = st.get(k, 3)[0].toInt()
            kill[k] = x <= 2 || y <= 2 || x + cw >= w - 2 || y + ch >= h - 2
        }
        val l = IntArray(w * h); lab.get(0, 0, l)
        // نسخة 39: شريط الترويسة المطبوع مايتشالش (لو لازق في الحرف بطوله كله يبقى ترابيزة مش ترويسة)
        for (k in 1 until n) if (kill[k]) {
            val x = st.get(k, 0)[0].toInt(); val y = st.get(k, 1)[0].toInt(); val cw = st.get(k, 2)[0].toInt(); val ch = st.get(k, 3)[0].toInt()
            if (cw < 0.4 * w || ch > 0.16 * h || st.get(k, 4)[0] < 0.03 * h * cw || y > 0.1 * h) continue
            val rim = (x until x + cw).count { c -> (0..2).any { l[it * w + c] == k } }
            if (rim < 0.75 * cw) kill[k] = false
        }
        a.put(0, 0, ByteArray(w * h) { if (kill[l[it]]) -1 else 0 })
        lab.release(); st.release(); cen.release()
        return a
    }
}
