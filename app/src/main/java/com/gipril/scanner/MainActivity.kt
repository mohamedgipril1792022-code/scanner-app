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
            text = "الماسح"; textSize = 22f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        }, Ui.lp(0, -2, 1f))
        top.addView(TextView(this).apply {
            text = Ui.versionLabel(); textSize = 13f; setTextColor(0xFFC9D6E8.toInt())
            setPadding(d(8), d(6), d(8), d(6))
            setOnClickListener {
                Toast.makeText(this@MainActivity,
                    Ui.ar("النسخة ${BuildConfig.VERSION_NO} اتعملت يوم ${BuildConfig.BUILD_DATE}"), Toast.LENGTH_LONG).show()
            }
        })
        root.addView(top, Ui.lp(-1, -2))

        // زر التصوير
        val cam = Ui.bigButton(this, "📷  تصوير ورقة أو أكتر", Ui.NAVY, 20f)
        cam.setOnClickListener { openCamera() }
        root.addView(cam, Ui.lp(-1, d(72), 0f, d(12)))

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
        empty = TextView(this).apply {
            text = "لسه مفيش صفحات\nدوس «تصوير» وصوّر الورق\nالقص والتعديل بيحصلوا لوحدهم"
            textSize = 17f; setTextColor(Ui.GRAY); gravity = Gravity.CENTER
        }
        frame.addView(empty, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, Ui.lp(-1, 0, 1f))

        // أزرار المشاركة
        val share = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(d(8), d(4), d(8), 0) }
        share.addView(Ui.bigButton(this, "واتساب", Ui.GREEN, 19f).apply {
            setOnClickListener { share(listOf("com.whatsapp", "com.whatsapp.w4b"), "واتساب") }
        }, Ui.lp(0, d(64), 1f, d(4)))
        share.addView(Ui.bigButton(this, "تليجرام", Ui.BLUE, 19f).apply {
            setOnClickListener { share(listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"), "تليجرام") }
        }, Ui.lp(0, d(64), 1f, d(4)))
        root.addView(share, Ui.lp(-1, -2))

        val more = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(d(8), 0, d(8), d(8)) }
        more.addView(Ui.bigButton(this, "مشاركة أخرى", Ui.GRAY, 15f).apply {
            setOnClickListener { share(emptyList(), "") }
        }, Ui.lp(0, d(50), 1f, d(4)))
        more.addView(Ui.bigButton(this, "مسح الكل", Ui.RED, 15f).apply {
            setOnClickListener {
                if (PageStore.pages.isEmpty()) return@setOnClickListener
                AlertDialog.Builder(this@MainActivity).setMessage("تمسح كل الصفحات؟")
                    .setPositiveButton("امسح") { _, _ -> PageStore.clear() }
                    .setNegativeButton("لأ", null).show()
            }
        }, Ui.lp(0, d(50), 1f, d(4)))
        root.addView(more, Ui.lp(-1, -2))

        setContentView(root)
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
        status.text = when {
            n == 0 -> ""
            b > 0 -> Ui.ar("$n صفحة — جاري تحسين $b…")
            else -> Ui.ar("$n صفحة جاهزة")
        }
    }

    private fun openCamera() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 1)
        } else startActivity(Intent(this, CameraActivity::class.java))
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        if (r.isNotEmpty() && r[0] == PackageManager.PERMISSION_GRANTED) openCamera()
        else Toast.makeText(this, "البرنامج محتاج إذن الكاميرا", Toast.LENGTH_LONG).show()
    }

    // ---------- المشاركة ----------
    private fun share(pkgs: List<String>, appName: String) {
        if (PageStore.pages.isEmpty()) { Toast.makeText(this, "صوّر صفحة الأول", Toast.LENGTH_SHORT).show(); return }
        if (PageStore.busyCount() > 0) {
            @Suppress("DEPRECATION")
            val dlg = ProgressDialog(this).apply { setMessage("استنى ثواني… بيخلّص تحسين الصفحات"); setCancelable(true); show() }
            lateinit var l: () -> Unit
            l = {
                if (PageStore.busyCount() == 0) {
                    PageStore.removeListener(l); dlg.dismiss(); share(pkgs, appName)
                }
            }
            PageStore.addListener(l)
            dlg.setOnCancelListener { PageStore.removeListener(l) }
            return
        }
        val files = PageStore.pages.filter { PageStore.state(it) == PageStore.DONE }.map { PageStore.scan(it) }
        if (files.isEmpty()) { Toast.makeText(this, "مفيش صفحات جاهزة", Toast.LENGTH_SHORT).show(); return }
        val dir = File(cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val name = "مسح " + SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.US).format(Date()) + ".pdf"
        val pdf = File(dir, name)
        PdfMaker.make(files, pdf)
        val uri = FileProvider.getUriForFile(this, "$packageName.files", pdf)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (pkgs.isEmpty()) { startActivity(Intent.createChooser(intent, "مشاركة الملف")); return }
        val pkg = pkgs.firstOrNull { installed(it) }
        if (pkg == null) {
            Toast.makeText(this, "$appName مش متسطب — اختار برنامج تاني", Toast.LENGTH_LONG).show()
            startActivity(Intent.createChooser(intent, "مشاركة الملف"))
            return
        }
        intent.setPackage(pkg)
        try { startActivity(intent) } catch (e: Exception) { startActivity(Intent.createChooser(intent.setPackage(null), "مشاركة الملف")) }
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
            h.box.setOnLongClickListener {
                AlertDialog.Builder(this@MainActivity).setMessage(Ui.ar("تمسح صفحة ${pos + 1}؟"))
                    .setPositiveButton("امسح") { _, _ -> PageStore.delete(id) }
                    .setNegativeButton("لأ", null).show(); true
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
