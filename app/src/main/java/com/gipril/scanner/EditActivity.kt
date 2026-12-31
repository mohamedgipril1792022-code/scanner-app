package com.gipril.scanner

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.*
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import org.opencv.core.Point
import kotlin.math.abs
import kotlin.math.hypot

class EditActivity : AppCompatActivity() {
    private var pageId = 0L
    private var swipeX = 0f
    private var swipeY = 0f
    private lateinit var result: ImageView
    private lateinit var counter: TextView
    private lateinit var corners: CornerView
    private lateinit var viewBar: LinearLayout
    private lateinit var editBar: LinearLayout
    private lateinit var busy: ProgressBar
    private lateinit var colorBtn: TextView
    private val listener: () -> Unit = { showResult() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PageStore.init(this)
        pageId = intent.getLongExtra("id", 0L)
        val d = { v: Int -> Ui.dp(this, v) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG); layoutDirection = Lang.dir }

        // شريط الصفحات: تتنقل من جوه الصفحة نفسها من غير ما ترجع للشبكة
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(d(8), d(8), d(8), d(4)) }
        top.addView(Ui.pill(this, tr("السابقة", "Previous"), Ui.CARD2, Ui.TEXT, 14f).apply { setPadding(0, 0, 0, 0); includeFontPadding = true; setOnClickListener { step(-1) } }, Ui.lp(0, d(44), 1f, d(2)))
        counter = TextView(this).apply { textSize = 15f; setTextColor(Ui.TEXT); gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD }
        top.addView(counter, Ui.lp(0, -2, 1.4f, d(2)))
        top.addView(Ui.pill(this, tr("التالية", "Next"), Ui.CARD2, Ui.TEXT, 14f).apply { setPadding(0, 0, 0, 0); includeFontPadding = true; setOnClickListener { step(1) } }, Ui.lp(0, d(44), 1f, d(2)))
        root.addView(top, Ui.lp(-1, -2))

        val frame = FrameLayout(this)
        result = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Ui.BG) }
        frame.addView(result, FrameLayout.LayoutParams(-1, -1))
        corners = CornerView(this).apply { visibility = View.GONE }
        frame.addView(corners, FrameLayout.LayoutParams(-1, -1))
        busy = ProgressBar(this)
        frame.addView(busy, FrameLayout.LayoutParams(d(56), d(56), Gravity.CENTER))
        // سحب الصورة يمين/شمال = الصفحة اللي قبل أو اللي بعد
        result.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { swipeX = e.x; swipeY = e.y; true }
                MotionEvent.ACTION_UP -> {
                    val dx = e.x - swipeX; val dy = e.y - swipeY
                    if (abs(dx) > d(60) && abs(dx) > abs(dy) * 1.5f) { step(if (dx < 0) 1 else -1); true } else false
                }
                else -> true
            }
        }
        root.addView(frame, Ui.lp(-1, 0, 1f))

        viewBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(d(6), d(6), d(6), d(10)) }
        viewBar.addView(Ui.pill(this, tr("✂ الأركان", "✂ Corners"), Ui.ACCENT_DARK, Color.WHITE, 15f).apply { setOnClickListener { startEdit() } }, Ui.lp(0, d(56), 1.1f, d(4)))
        viewBar.addView(Ui.pill(this, tr("⟳ تدوير", "⟳ Rotate"), Ui.CARD2, Ui.TEXT, 15f).apply { setOnClickListener {
            if (PageStore.state(pageId) == PageStore.PROCESSING) {
                Toast.makeText(this@EditActivity, tr("استنى ثانية لحد ما يخلّص", "Wait a second for it to finish"), Toast.LENGTH_SHORT).show()
            } else { PageStore.rotate(pageId); showResult() }
        } }, Ui.lp(0, d(56), 1f, d(4)))
        colorBtn = Ui.pill(this, tr("ألوان", "Color"), Ui.CARD2, Ui.TEXT, 13f).apply { setPadding(0, 0, 0, 0); maxLines = 2; setOnClickListener { switchColor() } }
        viewBar.addView(colorBtn, Ui.lp(0, d(56), 1.1f, d(4)))
        viewBar.addView(Ui.pill(this, tr("حذف", "Delete"), Ui.RED, Color.WHITE, 15f).apply {
            setOnClickListener {
                AlertDialog.Builder(this@EditActivity).setMessage(tr("تمسح الصفحة دي؟", "Delete this page?"))
                    .setPositiveButton(tr("امسح", "Delete")) { _, _ -> PageStore.delete(pageId); finish() }
                    .setNegativeButton(tr("لأ", "No"), null).show()
            }
        }, Ui.lp(0, d(56), 0.8f, d(4)))
        root.addView(viewBar, Ui.lp(-1, -2))

        editBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(d(6), d(6), d(6), d(10)); visibility = View.GONE }
        editBar.addView(Ui.pill(this, tr("✔ تطبيق", "✔ Apply"), Ui.ACCENT, Color.WHITE, 16f).apply {
            setOnClickListener {
                val mine = corners.quad.map { Point(it.x.toDouble(), it.y.toDouble()) }.toTypedArray()
                // نسخة 28: تصحيحك بيتحفظ على الموبايل عشان تبعته من «ابعت تصحيحاتي»
                Corrections.save(this@EditActivity, PageStore.orig(pageId), PageStore.autoQuad(pageId), mine)
                PageStore.enqueue(pageId, mine)
                endEdit()
            }
        }, Ui.lp(0, d(56), 1.3f, d(4)))
        editBar.addView(Ui.pill(this, tr("تلقائي", "Auto"), Ui.ACCENT_DARK, Color.WHITE, 15f).apply {
            setOnClickListener { PageStore.enqueue(pageId, null); endEdit() }
        }, Ui.lp(0, d(56), 1f, d(4)))
        editBar.addView(Ui.pill(this, tr("إلغاء", "Cancel"), Ui.CARD2, Ui.TEXT, 15f).apply { setOnClickListener { endEdit() } }, Ui.lp(0, d(56), 1f, d(4)))
        root.addView(editBar, Ui.lp(-1, -2))

        setContentView(root)
    }

    override fun onResume() { super.onResume(); PageStore.addListener(listener); showResult() }
    override fun onPause() { super.onPause(); PageStore.removeListener(listener) }

    private fun showResult() {
        if (!PageStore.pages.contains(pageId)) { finish(); return }
        counter.text = Ui.ar("${PageStore.pages.indexOf(pageId) + 1} / ${PageStore.pages.size}")
        colorBtn.text = if (PageStore.isColor(pageId)) tr("أبيض وأسود", "B&W") else tr("ألوان", "Color")
        val st = PageStore.state(pageId)
        busy.visibility = if (st == PageStore.PROCESSING) View.VISIBLE else View.GONE
        if (corners.visibility == View.VISIBLE) return
        val f = PageStore.scan(pageId)
        if (st == PageStore.DONE && f.exists()) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 1600) s *= 2
            result.setImageBitmap(BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s }))
            result.alpha = 1f
        } else {
            result.alpha = 0.4f
            if (st == PageStore.ERROR) Toast.makeText(this, tr("الصفحة دي محتاجة تعديل الأركان يدوي", "This page needs its corners set by hand"), Toast.LENGTH_LONG).show()
        }
    }

    /** نسخة 29: الصفحة دي (أو كل الصفحات) ألوان أو أبيض وأسود */
    private fun switchColor() {
        val to = !PageStore.isColor(pageId)
        val name = if (to) tr("ألوان", "Color") else tr("أبيض وأسود", "B&W")
        if (PageStore.pages.size == 1) { PageStore.setColor(listOf(pageId), to); return }
        AlertDialog.Builder(this).setTitle(tr("حوّل لـ $name", "Switch to $name"))
            .setItems(arrayOf(tr("الصفحة دي بس", "This page only"), Ui.ar(tr("كل الصفحات (${PageStore.pages.size})", "All pages (${PageStore.pages.size})")))) { _, w ->
                PageStore.setColor(if (w == 0) listOf(pageId) else PageStore.pages.toList(), to)
            }.setNegativeButton(tr("إلغاء", "Cancel"), null).show()
    }

    /** التنقل بين الصفحات من جوه الصفحة نفسها */
    private fun step(dir: Int) {
        if (corners.visibility == View.VISIBLE) return
        val i = PageStore.pages.indexOf(pageId)
        if (i < 0) return
        val j = i + dir
        if (j < 0 || j >= PageStore.pages.size) {
            Toast.makeText(this, if (dir > 0) tr("دي آخر صفحة", "This is the last page") else tr("دي أول صفحة", "This is the first page"), Toast.LENGTH_SHORT).show()
            return
        }
        pageId = PageStore.pages[j]
        showResult()
    }

    private fun startEdit() {
        if (PageStore.state(pageId) == PageStore.PROCESSING) {
            Toast.makeText(this, tr("استنى ثانية لحد ما يخلّص", "Wait a second for it to finish"), Toast.LENGTH_SHORT).show(); return
        }
        val bmp = try { Processor.loadOriented(PageStore.orig(pageId), 1600) } catch (e: Exception) { return }
        val q = PageStore.quad(pageId)
        corners.setImage(bmp, q?.map { PointF(it.x.toFloat(), it.y.toFloat()) }
            ?: listOf(PointF(.05f, .05f), PointF(.95f, .05f), PointF(.95f, .95f), PointF(.05f, .95f)))
        corners.visibility = View.VISIBLE; result.visibility = View.GONE
        viewBar.visibility = View.GONE; editBar.visibility = View.VISIBLE
    }

    private fun endEdit() {
        corners.visibility = View.GONE; result.visibility = View.VISIBLE
        viewBar.visibility = View.VISIBLE; editBar.visibility = View.GONE
        showResult()
    }
}

/** الصورة الأصلية + ٤ أركان تتسحب بالصباع + عدسة مكبرة */
class CornerView(ctx: Context) : View(ctx) {
    private var bmp: Bitmap? = null
    val quad = ArrayList<PointF>()          // نسب 0..1
    private var active = -1
    private val dst = RectF()
    private val d = ctx.resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF22C55E.toInt(); strokeWidth = 3 * d; style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x3322C55E }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF59E0B.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 2 * d; style = Paint.Style.STROKE }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun setImage(b: Bitmap, q: List<PointF>) {
        bmp = b; quad.clear(); quad.addAll(q.map { PointF(it.x, it.y) }); invalidate()
    }

    private fun toScreen(p: PointF) = PointF(dst.left + p.x * dst.width(), dst.top + p.y * dst.height())

    override fun onDraw(c: Canvas) {
        val b = bmp ?: return
        val pad = 24 * d
        val s = minOf((width - 2 * pad) / b.width, (height - 2 * pad) / b.height)
        val w = b.width * s; val h = b.height * s
        dst.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        c.drawBitmap(b, null, dst, bmpPaint)
        if (quad.size != 4) return
        val pts = quad.map { toScreen(it) }
        val path = Path().apply { moveTo(pts[0].x, pts[0].y); for (i in 1..3) lineTo(pts[i].x, pts[i].y); close() }
        c.drawPath(path, fill); c.drawPath(path, line)
        pts.forEachIndexed { i, p ->
            c.drawCircle(p.x, p.y, (if (i == active) 16 else 13) * d, dot)
            c.drawCircle(p.x, p.y, (if (i == active) 16 else 13) * d, ring)
        }
        if (active >= 0) drawLoupe(c, b, quad[active], pts[active])
    }

    private fun drawLoupe(c: Canvas, b: Bitmap, p: PointF, sp: PointF) {
        val r = 62 * d
        val cx = if (sp.x < width / 2f) width - r - 12 * d else r + 12 * d
        val cy = r + 12 * d
        val zoom = 3f
        val half = r / zoom / (dst.width() / b.width)
        val bx = p.x * b.width; val by = p.y * b.height
        val src = Rect((bx - half).toInt(), (by - half).toInt(), (bx + half).toInt(), (by + half).toInt())
        c.save()
        val clip = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
        c.clipPath(clip)
        c.drawColor(Color.BLACK)
        c.drawBitmap(b, src, RectF(cx - r, cy - r, cx + r, cy + r), bmpPaint)
        c.restore()
        c.drawCircle(cx, cy, r, ring)
        c.drawLine(cx - 14 * d, cy, cx + 14 * d, cy, line); c.drawLine(cx, cy - 14 * d, cx, cy + 14 * d, line)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (quad.size != 4 || dst.width() <= 0) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                var best = -1; var bd = 48 * d
                quad.forEachIndexed { i, q -> val s = toScreen(q); val dd = hypot(s.x - e.x, s.y - e.y); if (dd < bd) { bd = dd; best = i } }
                active = best; invalidate(); return best >= 0
            }
            MotionEvent.ACTION_MOVE -> if (active >= 0) {
                quad[active] = PointF(((e.x - dst.left) / dst.width()).coerceIn(0f, 1f), ((e.y - dst.top) / dst.height()).coerceIn(0f, 1f))
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { active = -1; invalidate() }
        }
        return true
    }
}
