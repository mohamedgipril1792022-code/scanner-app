package com.gipril.scanner

import android.app.AlertDialog
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** الفهرس: كل الملفات اللي اتصورت قبل كده */
class ArchiveActivity : AppCompatActivity() {
    private var docs: List<Archive.Doc> = emptyList()
    private val adapter = DocsAdapter()
    private lateinit var empty: TextView
    private lateinit var search: EditText
    private val thumbPool = java.util.concurrent.Executors.newFixedThreadPool(2)
    private val thumbCache = LruCache<Long, android.graphics.Bitmap>(40)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PageStore.init(this)
        val d = { v: Int -> Ui.dp(this, v) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(0xFFF4F6F9.toInt())
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Ui.NAVY); setPadding(d(16), d(14), d(16), d(14))
        }
        top.addView(TextView(this).apply { text = "📁 الفهرس"; textSize = 22f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD }, Ui.lp(0, -2, 1f))
        top.addView(TextView(this).apply {
            text = "رجوع"; textSize = 16f; setTextColor(Color.WHITE); setPadding(d(10), d(6), d(10), d(6))
            setOnClickListener { finish() }
        })
        root.addView(top, Ui.lp(-1, -2))

        search = EditText(this).apply {
            hint = "🔍 دوّر بالاسم"; setSingleLine(); textSize = 16f
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = d(10).toFloat(); setStroke(d(1), 0xFFD5DBE3.toInt()) }
            setPadding(d(14), d(10), d(14), d(10))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) { load() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        root.addView(search, Ui.lp(-1, -2, 0f, d(10)))

        val frame = FrameLayout(this)
        frame.addView(RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@ArchiveActivity); adapter = this@ArchiveActivity.adapter
        }, FrameLayout.LayoutParams(-1, -1))
        empty = TextView(this).apply {
            text = "الفهرس فاضي\nأي ملف تبعته أو تحفظه بيتسجل هنا"; textSize = 17f; setTextColor(Ui.GRAY); gravity = Gravity.CENTER
        }
        frame.addView(empty, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, Ui.lp(-1, 0, 1f))
        setContentView(root)
    }

    override fun onResume() { super.onResume(); load() }

    override fun onDestroy() { super.onDestroy(); thumbPool.shutdownNow() }

    private fun load() {
        val q = search.text.toString().trim()
        docs = Archive.list().filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
        adapter.notifyDataSetChanged()
        empty.visibility = if (docs.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun actions(doc: Archive.Doc) {
        val items = arrayOf("👁 فتح", "واتساب", "تليجرام", "مشاركة أخرى", "✏ تغيير الاسم", "🗑 حذف")
        AlertDialog.Builder(this).setTitle(doc.name).setItems(items) { _, w ->
            when (w) {
                0 -> Sharer.view(this, doc.pdf, doc.name)
                1 -> Sharer.send(this, doc.pdf, doc.name, Sharer.WHATSAPP, "واتساب")
                2 -> Sharer.send(this, doc.pdf, doc.name, Sharer.TELEGRAM, "تليجرام")
                3 -> Sharer.send(this, doc.pdf, doc.name, emptyList(), "")
                4 -> Sharer.askName(this, "اسم الملف", doc.name, "حفظ") { n ->
                    doc.name = n
                    if (Archive.sessionDocId == doc.id) Archive.sessionName = n
                    load()
                }
                5 -> AlertDialog.Builder(this).setMessage("تمسح «${doc.name}» من الفهرس؟")
                    .setPositiveButton("امسح") { _, _ ->
                        if (Archive.sessionDocId == doc.id) Archive.sessionDocId = null
                        Archive.delete(doc); load()
                    }
                    .setNegativeButton("لأ", null).show()
            }
        }.show()
    }

    inner class DocsAdapter : RecyclerView.Adapter<DocsAdapter.VH>() {
        inner class VH(val row: LinearLayout, val img: ImageView, val title: TextView, val sub: TextView) : RecyclerView.ViewHolder(row)

        override fun onCreateViewHolder(parent: ViewGroup, vt: Int): VH {
            val c = this@ArchiveActivity; val d = { v: Int -> Ui.dp(c, v) }
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = d(10).toFloat(); setStroke(d(1), 0xFFD5DBE3.toInt()) }
                setPadding(d(10), d(10), d(10), d(10))
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(d(10), d(5), d(10), d(5)) }
            }
            val img = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(0xFFEEF1F5.toInt()) }
            row.addView(img, LinearLayout.LayoutParams(d(60), d(80)))
            val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(d(12), 0, d(12), 0) }
            val title = TextView(c).apply { textSize = 17f; setTextColor(Ui.NAVY); typeface = Typeface.DEFAULT_BOLD }
            val sub = TextView(c).apply { textSize = 13f; setTextColor(Ui.GRAY) }
            col.addView(title); col.addView(sub)
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            return VH(row, img, title, sub)
        }

        override fun getItemCount() = docs.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val doc = docs[pos]
            h.title.text = doc.name
            val date = SimpleDateFormat("dd-MM-yyyy  HH:mm", Locale.US).format(Date(doc.pdf.lastModified()))
            val kb = doc.pdf.length() / 1024
            val size = if (kb > 1024) String.format(Locale.US, "%.1f ميجا", kb / 1024.0) else "$kb كيلو"
            h.sub.text = Ui.ar("${doc.pages} صفحة · $size · $date")
            h.img.tag = doc.id
            val cached = thumbCache.get(doc.id)
            if (cached != null) h.img.setImageBitmap(cached) else {
                h.img.setImageBitmap(null)
                thumbPool.execute {
                    val b = try { if (doc.thumb.exists()) BitmapFactory.decodeFile(doc.thumb.path) else null } catch (e: Exception) { null }
                    if (b != null) thumbCache.put(doc.id, b)
                    runOnUiThread { if (h.img.tag == doc.id) h.img.setImageBitmap(b) }
                }
            }
            h.row.setOnClickListener { actions(doc) }
        }
    }
}
