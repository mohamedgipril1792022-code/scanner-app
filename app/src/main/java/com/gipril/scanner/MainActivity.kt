package com.gipril.scanner

import android.Manifest
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var grid: RecyclerView
    private lateinit var empty: TextView
    private lateinit var status: TextView
    private val adapter = PagesAdapter()
    private val listener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PageStore.init(this)
        val d = { v: Int -> Ui.dp(this, v) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(0xFFF4F6F9.toInt())
        }

        // الشريط العلوي
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Ui.NAVY); setPadding(d(16), d(14), d(16), d(14))
        }
        top.addView(TextView(this).apply {
            text = "My Scanner"; textSize = 22f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        }, Ui.lp(0, -2, 1f))
        top.addView(TextView(this).apply {
            text = Ui.versionLabel(); textSize = 13f; setTextColor(0xFFC9D6E8.toInt())
            setPadding(d(8), d(6), d(8), d(6))
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setMessage(Ui.ar("النسخة ${BuildConfig.VERSION_NO} اتعملت يوم ${BuildConfig.BUILD_DATE}"))
                    .setPositiveButton("فحص التحديث") { _, _ -> Updater.check(this@MainActivity, false) }
                    .setNegativeButton("تمام", null).show()
            }
        })
        root.addView(top, Ui.lp(-1, -2))

        // زر التصوير
        val cam = Ui.bigButton(this, "📷  تصوير ورقة أو أكتر", Ui.NAVY, 20f)
        cam.setOnClickListener { openCamera() }
        root.addView(cam, Ui.lp(-1, d(72), 0f, d(12)))

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(d(8), 0, d(8), 0) }
        row2.addView(Ui.bigButton(this, "🖼  صور من الموبايل", 0xFF4B5E7A.toInt(), 16f).apply {
            setOnClickListener { pickImages.launch("image/*") }
        }, Ui.lp(0, d(56), 1f, d(4)))
        row2.addView(Ui.bigButton(this, "📁  الفهرس", 0xFF8D6E63.toInt(), 16f).apply {
            setOnClickListener { startActivity(Intent(this@MainActivity, ArchiveActivity::class.java)) }
        }, Ui.lp(0, d(56), 1f, d(4)))
        root.addView(row2, Ui.lp(-1, -2))

        nameBar = TextView(this).apply {
            textSize = 16f; setTextColor(Ui.NAVY); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setPadding(d(12), d(10), d(12), d(4))
            setOnClickListener { editName {} }
        }
        root.addView(nameBar, Ui.lp(-1, -2))

        status = TextView(this).apply { textSize = 14f; setTextColor(Ui.GRAY); gravity = Gravity.CENTER }
        root.addView(status, Ui.lp(-1, -2))

        // الصفحات
        val frame = FrameLayout(this)
        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, 3)
            adapter = this@MainActivity.adapter
            setPadding(d(6), d(6), d(6), d(6)); clipToPadding = false
        }
        frame.addView(grid, FrameLayout.LayoutParams(-1, -1))
        androidx.recyclerview.widget.ItemTouchHelper(object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
            androidx.recyclerview.widget.ItemTouchHelper.UP or androidx.recyclerview.widget.ItemTouchHelper.DOWN or
                androidx.recyclerview.widget.ItemTouchHelper.LEFT or androidx.recyclerview.widget.ItemTouchHelper.RIGHT, 0) {
            override fun onMove(rv: RecyclerView, a: RecyclerView.ViewHolder, b: RecyclerView.ViewHolder): Boolean {
                val from = a.bindingAdapterPosition; val to = b.bindingAdapterPosition
                PageStore.move(from, to); adapter.notifyItemMoved(from, to); return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh); vh.itemView.alpha = 1f; adapter.notifyDataSetChanged()
            }
            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, state: Int) {
                super.onSelectedChanged(vh, state)
                if (state == androidx.recyclerview.widget.ItemTouchHelper.ACTION_STATE_DRAG) { vh?.itemView?.alpha = 0.7f; vh?.itemView?.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
            }
        }).attachToRecyclerView(grid)
        empty = TextView(this).apply {
            text = "لسه مفيش صفحات\nدوس «تصوير» وصوّر الورق\nالقص والتعديل بيحصلوا لوحدهم\nوكل مرة تفتح الكاميرا، الملف اللي قبله بيتحفظ في الفهرس لوحده"
            textSize = 17f; setTextColor(Ui.GRAY); gravity = Gravity.CENTER
        }
        frame.addView(empty, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, Ui.lp(-1, 0, 1f))

        // أزرار المشاركة
        val share = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(d(8), d(4), d(8), 0) }
        share.addView(Ui.bigButton(this, "واتساب", Ui.GREEN, 19f).apply {
            setOnClickListener { share(Sharer.WHATSAPP, "واتساب") }
        }, Ui.lp(0, d(64), 1f, d(4)))
        share.addView(Ui.bigButton(this, "تليجرام", Ui.BLUE, 19f).apply {
            setOnClickListener { share(Sharer.TELEGRAM, "تليجرام") }
        }, Ui.lp(0, d(64), 1f, d(4)))
        root.addView(share, Ui.lp(-1, -2))

        val more = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(d(8), 0, d(8), d(8)) }
        more.addView(Ui.bigButton(this, "مشاركة أخرى", Ui.GRAY, 15f).apply {
            setOnClickListener { share(emptyList(), "") }
        }, Ui.lp(0, d(50), 1f, d(4)))
        more.addView(Ui.bigButton(this, "＋ مستند جديد", 0xFF8D6E63.toInt(), 15f).apply {
            setOnClickListener {
                if (PageStore.pages.isEmpty()) return@setOnClickListener
                AlertDialog.Builder(this@MainActivity)
                    .setMessage("تبدأ مستند جديد؟\nالصفحات الحالية هتتحفظ في الفهرس باسم «${currentName()}».")
                    .setPositiveButton("احفظ وابدأ جديد") { _, _ -> waitReady { PageStore.newDocument(true); toast("اتحفظ في الفهرس") } }
                    .setNeutralButton("امسح من غير حفظ") { _, _ ->
                        AlertDialog.Builder(this@MainActivity).setMessage("متأكد؟ الصفحات هتتمسح ومش هتتحفظ.")
                            .setPositiveButton("امسح") { _, _ -> PageStore.newDocument(false) }
                            .setNegativeButton("لأ", null).show()
                    }
                    .setNegativeButton("إلغاء", null).show()
            }
        }, Ui.lp(0, d(50), 1f, d(4)))
        root.addView(more, Ui.lp(-1, -2))

        setContentView(root)
        handleIncoming(intent)
        Updater.check(this, true)
        monthlyCheck()
    }

    private lateinit var nameBar: TextView
    private val pickImages = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetMultipleContents()) { uris ->
        importImages(uris)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIncoming(intent) }

    /** صور جاية بالمشاركة من المعرض */
    private fun handleIncoming(i: Intent?) {
        if (i == null) return
        val uris = ArrayList<android.net.Uri>()
        @Suppress("DEPRECATION")
        when (i.action) {
            Intent.ACTION_SEND -> (i.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))?.let { uris.add(it) }
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
        }
        if (uris.isNotEmpty()) { i.action = null; importImages(uris) }
    }

    private fun importImages(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        toast(Ui.ar("بيضيف ${uris.size} صورة…"))
        PageStore.importUris(this, uris) { n -> toast(Ui.ar("اتضافت $n صورة — بتتعدل دلوقتي")) }
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    private fun currentName() = Archive.sessionName
        ?: Archive.sessionDocId?.let { id -> Archive.list().firstOrNull { it.id == id }?.name }
        ?: Archive.uniqueName(System.currentTimeMillis())

    /** تنبيه شهري: ملفات الشهر اللي فات بتتعرض عليه قبل ما يقرر يمسحها */
    private fun monthlyCheck() {
        val prefs = getSharedPreferences("scanner", MODE_PRIVATE)
        val now = java.util.Calendar.getInstance()
        val stamp = SimpleDateFormat("yyyy-MM", Locale.US).format(now.time)
        if (prefs.getString("warned_month", "") == stamp) return
        val prev = (now.clone() as java.util.Calendar).apply { add(java.util.Calendar.MONTH, -1) }
        val pm = SimpleDateFormat("yyyy-MM", Locale.US).format(prev.time)
        val old = Archive.list().filter { SimpleDateFormat("yyyy-MM", Locale.US).format(Date(it.id)) == pm }
        prefs.edit().putString("warned_month", stamp).apply()
        if (old.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("تنبيه آخر الشهر")
            .setMessage(Ui.ar("فيه ${old.size} ملف من شهر $pm لسه في الفهرس.\nمش بيتمسح أي حاجة غير لما توافق."))
            .setPositiveButton("افتح الفهرس") { _, _ -> startActivity(Intent(this, ArchiveActivity::class.java)) }
            .setNeutralButton("امسحهم") { _, _ -> confirmDeleteOld(old) }
            .setNegativeButton("سيبهم", null)
            .show()
    }

    private fun confirmDeleteOld(old: List<Archive.Doc>) {
        AlertDialog.Builder(this)
            .setMessage(Ui.ar("متأكد؟ ${old.size} ملف هيتشالوا من الفهرس نهائي."))
            .setPositiveButton("امسح") { _, _ ->
                old.forEach { Archive.delete(it) }
                toast(Ui.ar("اتمسحوا ${old.size} ملف"))
            }
            .setNegativeButton("لأ", null).show()
    }

    private fun editName(after: (String) -> Unit) {
        Sharer.askName(this, "اسم الملف", currentName(), "حفظ") { n ->
            Archive.sessionName = n
            Archive.sessionDocId?.let { id -> Archive.list().firstOrNull { it.id == id }?.name = n }
            refresh(); after(n)
        }
    }

    /** يستنى لحد ما كل الصفحات تخلص معالجة */
    private fun waitReady(then: () -> Unit) {
        if (PageStore.busyCount() == 0) { then(); return }
        @Suppress("DEPRECATION")
        val dlg = ProgressDialog(this).apply { setMessage("استنى ثواني… بيخلّص تحسين الصفحات"); setCancelable(true); show() }
        lateinit var l: () -> Unit
        l = { if (PageStore.busyCount() == 0) { PageStore.removeListener(l); dlg.dismiss(); then() } }
        PageStore.addListener(l)
        dlg.setOnCancelListener { PageStore.removeListener(l) }
    }

    override fun onResume() {
        super.onResume(); PageStore.addListener(listener); refresh()
    }

    override fun onPause() {
        super.onPause(); PageStore.removeListener(listener)
    }

    private fun refresh() {
        adapter.notifyDataSetChanged()
        empty.visibility = if (PageStore.pages.isEmpty()) View.VISIBLE else View.GONE
        val n = PageStore.pages.size; val b = PageStore.busyCount()
        nameBar.visibility = if (n == 0) View.GONE else View.VISIBLE
        nameBar.text = "📝 " + Ui.ar(currentName()) + "   (دوس لتغيير الاسم)"
        status.text = when {
            n == 0 -> ""
            b > 0 -> Ui.ar("$n صفحة — جاري تحسين $b…")
            n > 1 -> Ui.ar("$n صفحة جاهزة — اضغط مطوّل على صفحة واسحبها لتغيير الترتيب")
            else -> Ui.ar("$n صفحة جاهزة")
        }
    }

    /** فتح الكاميرا = مستند جديد: الحالي بيتحفظ في الفهرس لوحده */
    private fun openCamera() {
        if (PageStore.pages.isNotEmpty()) {
            val name = currentName()
            waitReady {
                PageStore.newDocument(true)
                toast("اتحفظ «$name» في الفهرس")
                refresh(); startCameraNow()
            }
        } else startCameraNow()
    }

    private fun startCameraNow() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 1)
        } else startActivity(Intent(this, CameraActivity::class.java))
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        if (r.isNotEmpty() && r[0] == PackageManager.PERMISSION_GRANTED) startCameraNow()
        else Toast.makeText(this, "البرنامج محتاج إذن الكاميرا", Toast.LENGTH_LONG).show()
    }

    // ---------- المشاركة ----------
    private fun share(pkgs: List<String>, appName: String) {
        if (PageStore.pages.isEmpty()) { toast("صوّر صفحة الأول"); return }
        waitReady {
            if (PageStore.doneScans().isEmpty()) { toast("مفيش صفحات جاهزة"); return@waitReady }
            Sharer.askName(this, "اسم الملف", currentName(), if (appName.isEmpty()) "مشاركة" else "إرسال على $appName") { n ->
                Archive.sessionName = n
                val doc = PageStore.saveToArchive() ?: return@askName
                refresh()
                Sharer.send(this, doc.pdf, n, pkgs, appName)
            }
        }
    }

    private fun installed(p: String) = try { packageManager.getPackageInfo(p, 0); true } catch (e: Exception) { false }

    // ---------- شبكة الصفحات ----------
    inner class PagesAdapter : RecyclerView.Adapter<PagesAdapter.VH>() {
        inner class VH(val box: FrameLayout, val img: ImageView, val label: TextView, val busy: ProgressBar) : RecyclerView.ViewHolder(box)

        override fun onCreateViewHolder(parent: ViewGroup, vt: Int): VH {
            val c = this@MainActivity; val d = { v: Int -> Ui.dp(c, v) }
            val box = FrameLayout(c).apply {
                background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = d(8).toFloat(); setStroke(d(1), 0xFFD5DBE3.toInt()) }
                setPadding(d(4), d(4), d(4), d(4))
            }
            box.layoutParams = RecyclerView.LayoutParams(-1, d(170)).apply { setMargins(d(5), d(5), d(5), d(5)) }
            val img = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            box.addView(img, FrameLayout.LayoutParams(-1, -1))
            val busy = ProgressBar(c)
            box.addView(busy, FrameLayout.LayoutParams(d(40), d(40), Gravity.CENTER))
            val label = TextView(c).apply {
                setTextColor(Color.WHITE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply { setColor(0xCC1F3A5F.toInt()); cornerRadius = d(10).toFloat() }
                setPadding(d(8), d(2), d(8), d(2))
            }
            box.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            return VH(box, img, label, busy)
        }

        override fun getItemCount() = PageStore.pages.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val id = PageStore.pages[pos]
            val st = PageStore.state(id)
            h.busy.visibility = if (st == PageStore.PROCESSING) View.VISIBLE else View.GONE
            h.label.text = Ui.ar("${pos + 1}") + if (st == PageStore.ERROR) " ⚠" else ""
            val f = if (st == PageStore.DONE && PageStore.scan(id).exists()) PageStore.scan(id) else PageStore.orig(id)
            h.img.alpha = if (st == PageStore.PROCESSING) 0.35f else 1f
            h.img.setImageBitmap(if (f == PageStore.orig(id)) try { Processor.loadOriented(f, 300) } catch (e: Exception) { null } else thumb(f))
            h.box.setOnClickListener {
                startActivity(Intent(this@MainActivity, EditActivity::class.java).putExtra("id", id))
            }
        }
    }

    private fun thumb(f: File) = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 300) s *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    } catch (e: Exception) { null }
}
