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
import android.os.Build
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
    private lateinit var docCard: LinearLayout
    private lateinit var docName: TextView
    private lateinit var docSub: TextView
    private val adapter = PagesAdapter()
    private val listener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PageStore.init(this)
        val d = { v: Int -> Ui.dp(this, v) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = Lang.dir
            setBackgroundColor(Ui.BG)
        }

        // ===== الشريط العلوي =====
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(22), d(20), d(22), d(2))
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(Ui.label(this, "My Scanner", 22f, Ui.TEXT, true))
        top.addView(brand, Ui.lp(0, -2, 1f))
        val ver = Ui.label(this, Ui.versionLabel(), 11f, Ui.TEXT2).apply {
            background = Ui.round(this@MainActivity, Ui.CARD, 20, Ui.STROKE)
            setPadding(d(12), d(9), d(12), d(9))
            isClickable = true
            isFocusable = true
        }
        ver.setOnClickListener {
            val n = Corrections.count(this@MainActivity)
            AlertDialog.Builder(this@MainActivity)
                .setMessage(Ui.ar(tr("النسخة ${BuildConfig.VERSION_NO} اتعملت يوم ", "Version ${BuildConfig.VERSION_NO} was released on ")) + Ui.dateText(BuildConfig.BUILD_DATE))
                .setPositiveButton(tr("فحص التحديث", "Check for updates")) { _, _ -> Updater.check(this@MainActivity, false) }
                .setNeutralButton(Ui.ar(tr("تصحيحاتي ($n)", "My corrections ($n)"))) { _, _ -> correctionsDialog() }
                .setNegativeButton(tr("تمام", "OK"), null).show()
        }
        // نسخة 36: زرار اللغة: مكتوب عليه اللغة التانية
        val lang = Ui.label(this, tr("English", "عربي"), 13f, Ui.GREEN_TXT, true).apply {
            background = Ui.round(this@MainActivity, Ui.SOFT_GREEN, 20)
            gravity = Gravity.CENTER
            setPadding(d(14), 0, d(14), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { Lang.toggle(this@MainActivity); recreate() }
        }
        top.addView(lang, Ui.lp(-2, d(44)).apply { marginEnd = d(8) })
        top.addView(ver)
        root.addView(top, Ui.lp(-1, -2))

        // ===== كارت المسح: أيقونة + عنوان + زرار أخضر جوه الكارت =====
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.card(this@MainActivity, 24)
            elevation = d(3).toFloat()
            setPadding(d(18), d(18), d(18), d(18))
            isClickable = true
            isFocusable = true
            setOnClickListener { openCamera() }
        }
        val heroRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val heroIcon = Ui.label(this, "\uD83D\uDCF7", 22f, Ui.GREEN_TXT).apply {
            gravity = Gravity.CENTER
            background = Ui.round(this@MainActivity, Ui.SOFT_GREEN, 19)
        }
        heroRow.addView(heroIcon, Ui.lp(d(56), d(56)))
        val heroTxt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPaddingRelative(d(14), 0, 0, 0) }
        heroTxt.addView(Ui.label(this, tr("امسح ورقة جديدة", "Scan a new page"), 19f, Ui.TEXT, true))
        heroTxt.addView(Ui.label(this, tr("الكاميرا بتقص وبتظبط لوحدها", "The camera crops and straightens for you"), 12f, Ui.TEXT2).apply { setPadding(0, d(4), 0, 0) })
        heroRow.addView(heroTxt, Ui.lp(0, -2, 1f))
        hero.addView(heroRow, Ui.lp(-1, -2))
        val scanBtn = Ui.pill(this, tr("امسح دلوقتي", "Scan now"), Ui.ACCENT, Color.WHITE, 15f)
        scanBtn.setOnClickListener { openCamera() }
        val scanLp = Ui.lp(-1, d(50)); scanLp.topMargin = d(14)
        hero.addView(scanBtn, scanLp)
        root.addView(hero, Ui.lp(-1, -2, 0f, d(12)))

        // ===== صف واحد: من الموبايل + واتساب + تليجرام =====
        val quick = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val fromPhone = Ui.pill(this, tr("من الموبايل", "From phone"), Ui.CARD, Ui.TEXT, 13.5f).apply {
            background = Ui.round(this@MainActivity, Ui.CARD, 15, Ui.STROKE)
            setOnClickListener { pickImages.launch("image/*") }
        }
        quick.addView(fromPhone, Ui.lp(0, d(52), 1f, d(4)))
        val wa = Ui.pill(this, tr("واتساب", "WhatsApp"), Ui.SOFT_GREEN, Ui.GREEN_TXT, 13.5f)
        wa.setOnClickListener { share(Sharer.WHATSAPP, tr("واتساب", "WhatsApp")) }
        quick.addView(wa, Ui.lp(0, d(52), 1f, d(4)))
        val tg = Ui.pill(this, tr("تليجرام", "Telegram"), Ui.SOFT_BLUE, Ui.BLUE_TXT, 13.5f)
        tg.setOnClickListener { share(Sharer.TELEGRAM, tr("تليجرام", "Telegram")) }
        quick.addView(tg, Ui.lp(0, d(52), 1f, d(4)))
        root.addView(quick, Ui.lp(-1, -2))

        // ===== كارت المستند الحالي =====
        docCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.card(this@MainActivity, 18)
            elevation = d(2).toFloat()
            setPadding(d(16), d(13), d(16), d(13))
            isClickable = true
            isFocusable = true
            setOnClickListener { editName {} }
        }
        val docCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        docName = Ui.label(this, "", 16f, Ui.TEXT, true)
        docSub = Ui.label(this, "", 12f, Ui.TEXT2).apply { setPadding(0, d(4), 0, 0) }
        docCol.addView(docName)
        docCol.addView(docSub)
        docCard.addView(docCol, Ui.lp(0, -2, 1f))
        docCard.addView(Ui.label(this, tr("\u2039", "\u203A"), 22f, 0xFFB6C2D2.toInt()))
        val docLp = Ui.lp(-1, -2); docLp.topMargin = d(12)
        root.addView(docCard, docLp)

        // ===== شبكة الصفحات =====
        val frame = FrameLayout(this)
        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, 2)
            adapter = this@MainActivity.adapter
            setPadding(d(10), d(6), d(10), d(6))
            clipToPadding = false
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
        empty = Ui.label(this,
            tr("لسه مفيش صفحات\nدوس «امسح ورقة جديدة» وصوّر الورق\nالقص والتعديل بيحصلوا لوحدهم\nوكل مرة تفتح الكاميرا، الملف اللي قبله بيتحفظ في الفهرس لوحده", "No pages yet\nTap \"Scan a new page\" and take photos\nCropping and straightening are automatic\nEach time you open the camera, the previous file is saved to the archive"),
            16f, Ui.TEXT2).apply { gravity = Gravity.CENTER }
        frame.addView(empty, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, Ui.lp(-1, 0, 1f))

        // ===== الشريط السفلي =====
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Ui.round(this@MainActivity, Ui.CARD, 0)
            setPadding(d(8), d(4), d(8), d(10))
        }
        val navArchive = Ui.navItem(this, "\uD83D\uDCC1", tr("الفهرس", "Archive"))
        navArchive.setOnClickListener { startActivity(Intent(this@MainActivity, ArchiveActivity::class.java)) }
        bottom.addView(navArchive, Ui.lp(0, -2, 1f))
        val navShare = Ui.navItem(this, "\uD83D\uDD17", tr("مشاركة", "Share"))
        navShare.setOnClickListener { shareSheet() }
        bottom.addView(navShare, Ui.lp(0, -2, 1f))
        val navNew = Ui.navItem(this, "\uFF0B", tr("مستند جديد", "New document"))
        navNew.setOnClickListener { newDocument() }
        bottom.addView(navNew, Ui.lp(0, -2, 1f))
        root.addView(bottom, Ui.lp(-1, -2))

        setContentView(root)
        handleIncoming(intent)
        Updater.check(this, true)
        monthlyCheck()
    }

    /** نسخة 28: تصحيحات الأركان المحفوظة: تبعتها أو تمسحها */
    private fun correctionsDialog() {
        val n = Corrections.count(this)
        if (n == 0) {
            AlertDialog.Builder(this).setMessage(tr("مفيش تصحيحات محفوظة لسه.\nكل ما تعدّل أركان صفحة وتدوس «تطبيق»، التصحيح بيتحفظ هنا على الموبايل بس.", "No saved corrections yet.\nWhen you adjust a page's corners and tap \"Apply\", the correction is saved here, on this phone only."))
                .setPositiveButton(tr("تمام", "OK"), null).show(); return
        }
        AlertDialog.Builder(this)
            .setMessage(Ui.ar(tr("عندك $n تصحيح محفوظ على الموبايل بس.\n«ابعت تصحيحاتي» بيجمعهم في ملف واحد تبعته، وبعد ما تبعته تقدر تمسحهم.", "You have ${cnt(n, "correction")} saved, on this phone only.\n\"Send my corrections\" puts them in one file to send. After sending, you can delete them.")))
            .setPositiveButton(tr("ابعت تصحيحاتي", "Send my corrections")) { _, _ -> Corrections.share(this) }
            .setNeutralButton(tr("امسحهم", "Delete them")) { _, _ ->
                AlertDialog.Builder(this).setMessage(tr("تمسح التصحيحات المحفوظة؟", "Delete the saved corrections?"))
                    .setPositiveButton(tr("امسح", "Delete")) { _, _ -> Corrections.clear(this); toast(tr("اتمسحوا", "Deleted")) }
                    .setNegativeButton(tr("لأ", "No"), null).show()
            }
            .setNegativeButton(tr("رجوع", "Back"), null).show()
    }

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
        toast(Ui.ar(tr("بيضيف ${uris.size} صورة…", "Adding ${cnt(uris.size, "photo")}…")))
        PageStore.importUris(this, uris) { n -> toast(Ui.ar(tr("اتضافت $n صورة — بتتعدل دلوقتي", "Added ${cnt(n, "photo")}, enhancing now"))) }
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
            .setTitle(tr("تنبيه آخر الشهر", "Monthly reminder"))
            .setMessage(Ui.ar(tr("فيه ${old.size} ملف من شهر ", "${cnt(old.size, "file")} from ")) + Ui.ar(pm.substring(5) + tr("_", "-") + pm.substring(0, 4)) + Ui.ar(tr(" لسه في الفهرس.\nمش بيتمسح أي حاجة غير لما توافق.", " still in the archive.\nNothing is deleted unless you agree.")))
            .setPositiveButton(tr("افتح الفهرس", "Open archive")) { _, _ -> startActivity(Intent(this, ArchiveActivity::class.java)) }
            .setNeutralButton(tr("امسحهم", "Delete them")) { _, _ -> confirmDeleteOld(old) }
            .setNegativeButton(tr("سيبهم", "Keep them"), null)
            .show()
    }

    private fun confirmDeleteOld(old: List<Archive.Doc>) {
        AlertDialog.Builder(this)
            .setMessage(Ui.ar(tr("متأكد؟ ${old.size} ملف هيتشالوا من الفهرس نهائي.", "Are you sure? ${cnt(old.size, "file")} will be permanently removed from the archive.")))
            .setPositiveButton(tr("امسح", "Delete")) { _, _ ->
                old.forEach { Archive.delete(it) }
                toast(Ui.ar(tr("اتمسحوا ${old.size} ملف", "Deleted ${cnt(old.size, "file")}")))
            }
            .setNegativeButton(tr("لأ", "No"), null).show()
    }

    private fun editName(after: (String) -> Unit) {
        Sharer.askName(this, tr("اسم الملف", "File name"), currentName(), tr("حفظ", "Save")) { n ->
            Archive.sessionName = n
            Archive.sessionDocId?.let { id -> Archive.list().firstOrNull { it.id == id }?.name = n }
            refresh(); after(n)
        }
    }

    /** يستنى لحد ما كل الصفحات تخلص معالجة */
    private fun waitReady(then: () -> Unit) {
        if (PageStore.busyCount() == 0) { then(); return }
        @Suppress("DEPRECATION")
        val dlg = ProgressDialog(this).apply { setMessage(tr("استنى ثواني… بيخلّص تحسين الصفحات", "One moment… finishing page enhancement")); setCancelable(true); show() }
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
        val n = PageStore.pages.size
        val b = PageStore.busyCount()
        empty.visibility = if (n == 0) View.VISIBLE else View.GONE
        docCard.visibility = if (n == 0) View.GONE else View.VISIBLE
        docName.text = currentName()
        docSub.text = when {
            b > 0 -> Ui.ar(tr("$n صفحة · جاري تحسين $b…", "${cnt(n, "page")} · enhancing $b…"))
            n > 1 -> Ui.ar(tr("$n صفحة جاهزة · دوس لتغيير الاسم، واضغط مطوّل واسحب لترتيب الصفحات", "${cnt(n, "page")} ready · Tap to rename. Long-press and drag to reorder pages"))
            else -> Ui.ar(tr("$n صفحة جاهزة · دوس لتغيير الاسم", "${cnt(n, "page")} ready · Tap to rename"))
        }
    }

    /** مشاركة من الشريط السفلي */
    private fun shareSheet() {
        if (PageStore.pages.isEmpty()) { toast(tr("صوّر صفحة الأول", "Scan a page first")); return }
        val items = arrayOf(tr("واتساب", "WhatsApp"), tr("تليجرام", "Telegram"), tr("مشاركة أخرى", "Other apps"))
        AlertDialog.Builder(this).setTitle(tr("ابعت المستند على", "Send the document with")).setItems(items) { _, w ->
            when (w) {
                0 -> share(Sharer.WHATSAPP, tr("واتساب", "WhatsApp"))
                1 -> share(Sharer.TELEGRAM, tr("تليجرام", "Telegram"))
                else -> share(emptyList(), "")
            }
        }.show()
    }

    /** مستند جديد من الشريط السفلي */
    private fun newDocument() {
        if (PageStore.pages.isEmpty()) { toast(tr("صوّر صفحة الأول", "Scan a page first")); return }
        AlertDialog.Builder(this)
            .setMessage(tr("تبدأ مستند جديد؟\nالصفحات الحالية هتتحفظ في الفهرس باسم «${currentName()}».", "Start a new document?\nThe current pages will be saved to the archive as \"${currentName()}\"."))
            .setPositiveButton(tr("احفظ وابدأ جديد", "Save and start new")) { _, _ -> waitReady { PageStore.newDocument(true); toast(tr("اتحفظ في الفهرس", "Saved to the archive")) } }
            .setNeutralButton(tr("امسح من غير حفظ", "Delete without saving")) { _, _ ->
                AlertDialog.Builder(this@MainActivity).setMessage(tr("متأكد؟ الصفحات هتتمسح ومش هتتحفظ.", "Are you sure? The pages will be deleted and not saved."))
                    .setPositiveButton(tr("امسح", "Delete")) { _, _ -> PageStore.newDocument(false) }
                    .setNegativeButton(tr("لأ", "No"), null).show()
            }
            .setNegativeButton(tr("إلغاء", "Cancel"), null).show()
    }

    /** فتح الكاميرا = مستند جديد: الحالي بيتحفظ في الفهرس لوحده */
    private fun openCamera() {
        if (PageStore.pages.isNotEmpty()) {
            val name = currentName()
            waitReady {
                PageStore.newDocument(true)
                toast(tr("اتحفظ «$name» في الفهرس", "Saved \"$name\" to the archive"))
                refresh(); startCameraNow()
            }
        } else startCameraNow()
    }

    /** نسخة 25: إذن الإشعارات (أندرويد 13 وأحدث) عشان إشعار «بيحسّن الصفحات» يبان. بنسأل مرة واحدة بس */
    private fun askNotify(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return false
        val prefs = getSharedPreferences("perm", MODE_PRIVATE)
        if (prefs.getBoolean("notify_asked", false)) return false
        prefs.edit().putBoolean("notify_asked", true).apply()
        return true
    }

    private fun startCameraNow() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            val ask = if (askNotify()) arrayOf(Manifest.permission.CAMERA, Manifest.permission.POST_NOTIFICATIONS) else arrayOf(Manifest.permission.CAMERA)
            ActivityCompat.requestPermissions(this, ask, 1)
        } else if (askNotify()) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        } else startActivity(Intent(this, CameraActivity::class.java))
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        if (rc == 2) { startCameraNow(); return }   // الإشعارات اختيارية: الكاميرا تفتح في الحالتين
        if (r.isNotEmpty() && r[0] == PackageManager.PERMISSION_GRANTED) startCameraNow()
        else Toast.makeText(this, tr("البرنامج محتاج إذن الكاميرا", "The app needs camera permission"), Toast.LENGTH_LONG).show()
    }

    // ---------- المشاركة ----------
    private fun share(pkgs: List<String>, appName: String) {
        if (PageStore.pages.isEmpty()) { toast(tr("صوّر صفحة الأول", "Scan a page first")); return }
        waitReady {
            if (PageStore.doneScans().isEmpty()) { toast(tr("مفيش صفحات جاهزة", "No pages are ready")); return@waitReady }
            Sharer.askName(this, tr("اسم الملف", "File name"), currentName(), if (appName.isEmpty()) tr("مشاركة", "Share") else tr("إرسال على $appName", "Send with $appName")) { n ->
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
                background = GradientDrawable().apply { setColor(Ui.CARD); cornerRadius = d(16).toFloat(); setStroke(d(1), Ui.STROKE) }
                setPadding(d(4), d(4), d(4), d(4))
            }
            box.layoutParams = RecyclerView.LayoutParams(-1, d(240)).apply { setMargins(d(6), d(6), d(6), d(6)) }
            val img = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            box.addView(img, FrameLayout.LayoutParams(-1, -1))
            val busy = ProgressBar(c)
            box.addView(busy, FrameLayout.LayoutParams(d(40), d(40), Gravity.CENTER))
            val label = TextView(c).apply {
                setTextColor(Color.WHITE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply { setColor(0xE6222936.toInt()); cornerRadius = d(10).toFloat() }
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
            val prev = PageStore.preview(id)
            val f = if (st == PageStore.DONE && PageStore.scan(id).exists()) PageStore.scan(id)
                else if (st == PageStore.PROCESSING && prev.exists()) prev else PageStore.orig(id)
            // نسخة 24: أول ما الصفحة تتقص وتتبيض بتبان كاملة، والدايرة بتفضل لحد ما التعديل الأخير يخلص
            h.img.alpha = if (st == PageStore.PROCESSING && f == PageStore.orig(id)) 0.35f else 1f
            (h.busy.layoutParams as FrameLayout.LayoutParams).gravity = if (f == prev) Gravity.TOP or Gravity.END else Gravity.CENTER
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
