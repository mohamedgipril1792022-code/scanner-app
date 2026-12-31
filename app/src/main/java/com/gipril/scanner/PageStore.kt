package com.gipril.scanner

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.imgcodecs.Imgcodecs
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/** الصفحات الحالية + طابور المعالجة في الخلفية */
object PageStore {
    const val PROCESSING = 0; const val DONE = 1; const val ERROR = 2

    lateinit var dir: File
    private lateinit var appCtx: Context
    val pages = ArrayList<Long>()
    private val state = ConcurrentHashMap<Long, Int>()
    private val version = ConcurrentHashMap<Long, Int>()
    /** نسخة 24: رقم لكل طلب معالجة، عشان نتيجة قديمة ماتكتبش فوق نتيجة أحدث */
    private val gen = ConcurrentHashMap<Long, Int>()
    private val listeners = ArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    /** نسخة 24: صفحتين في نفس الوقت على الموبايلات اللي فيها أنوية وذاكرة كفاية */
    private val workers = run {
        val cores = Runtime.getRuntime().availableProcessors()
        val mb = Runtime.getRuntime().maxMemory() / (1024 * 1024)
        Executors.newFixedThreadPool(if (cores >= 6 && mb >= 384) 2 else 1)
    }
    private val loaded = CountDownLatch(1)
    private var ready = false

    fun init(ctx: Context) {
        Lang.init(ctx)
        if (ready) return
        appCtx = ctx.applicationContext
        dir = File(appCtx.filesDir, "pages").apply { mkdirs() }
        Archive.init(appCtx)
        migrateOldScans()
        // بقايا معالجة اتقطعت (البرنامج اتقفل في النص)
        dir.listFiles { f -> f.name.contains("_scan.g") || f.name.contains("_prev") || f.name.endsWith(".tmp.jpg") }?.forEach { it.delete() }
        Thread {
            try {
                OpenCVLoader.initLocal()
                Processor.net = CornerNet(appCtx)
                Processor.seg = Segmenter(appCtx)
                try { Processor.up = UpNet(appCtx) } catch (e: Throwable) { Log.e("scanner", "up", e) }
                try { Processor.lens = LensNet(appCtx) } catch (e: Throwable) { Log.e("scanner", "lens", e) }
            } catch (e: Throwable) { Log.e("scanner", "init", e) }
            loaded.countDown()
        }.start()
        dir.listFiles { f -> f.name.endsWith("_orig.jpg") && (f.length() > 0 || !f.delete()) }?.map { it.name.substringBefore("_").toLong() }
            ?.sortedWith(compareBy({ savedOrder().indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it }))?.forEach { id ->
                pages.add(id)
                if (scan(id).exists()) state[id] = DONE else enqueue(id, null)
            }
        ready = true
    }

    /** أول مرة بعد التحديث: الصفحات اللي اتصورت قبل كده تتحفظ في الفهرس */
    private fun migrateOldScans() {
        val flag = File(appCtx.filesDir, "migrated_v3")
        if (flag.exists()) return
        val old = dir.listFiles { f -> f.name.endsWith("_scan.jpg") }?.sortedBy { it.name } ?: emptyList()
        if (old.isNotEmpty()) {
            Archive.save(old, System.currentTimeMillis())?.let { it.name = tr("صفحات اتصورت قبل التحديث", "Pages scanned before the update") }
            dir.listFiles()?.forEach { it.delete() }
        }
        flag.writeText("1")
    }

    fun doneScans() = pages.filter { state(it) == DONE && scan(it).exists() }.map { scan(it) }

    /** يحفظ المستند الحالي في الفهرس (أو يحدّثه لو اتحفظ قبل كده) */
    fun saveToArchive(): Archive.Doc? {
        val d = Archive.save(doneScans()) ?: return null
        Archive.sessionDocId = d.id
        Archive.sessionName?.let { d.name = it }
        return d
    }

    /** مستند جديد: يحفظ الحالي (لو مطلوب) ويفضّي الصفحات */
    fun newDocument(save: Boolean) {
        if (save) saveToArchive()
        Archive.sessionDocId = null
        Archive.sessionName = null
        clear()
    }

    /** صور من معرض الموبايل */
    fun importUris(ctx: Context, uris: List<android.net.Uri>, done: (Int) -> Unit) {
        Thread {
            var n = 0
            for (u in uris) {
                try {
                    val (id, f) = newOrigFile()
                    ctx.contentResolver.openInputStream(u)?.use { inp -> f.outputStream().use { inp.copyTo(it) } } ?: continue
                    if (f.length() < 1000) { f.delete(); continue }
                    main.post { added(id) }
                    n++
                } catch (e: Exception) { Log.e("scanner", "import", e) }
            }
            main.post { done(n) }
        }.start()
    }

    private fun orderFile() = File(dir, "order.txt")
    private fun savedOrder(): List<Long> = try { orderFile().readText().split(",").mapNotNull { it.trim().toLongOrNull() } } catch (e: Exception) { emptyList() }
    fun saveOrder() { try { orderFile().writeText(pages.joinToString(",")) } catch (_: Exception) {} }

    /** تغيير ترتيب الصفحات بالسحب */
    fun move(from: Int, to: Int) {
        if (from !in pages.indices || to !in pages.indices) return
        val id = pages.removeAt(from); pages.add(to, id); saveOrder()
    }

    fun orig(id: Long) = File(dir, "${id}_orig.jpg")
    fun scan(id: Long) = File(dir, "${id}_scan.jpg")
    /** صورة سريعة للصفحة وهي لسه بتتعالج */
    fun preview(id: Long) = File(dir, "${id}_prev.jpg")
    private fun quadFile(id: Long) = File(dir, "${id}.quad")
    private fun autoQuadFile(id: Long) = File(dir, "${id}.autoquad")

    /** الأركان اللي البرنامج حطها تلقائي (قبل أي تعديل منك) */
    fun autoQuad(id: Long): Array<Point>? = try {
        val v = autoQuadFile(id).readText().split(",").map { it.toDouble() }
        Array(4) { Point(v[it * 2], v[it * 2 + 1]) }
    } catch (e: Exception) { null }
    /** نسخة 29: الصفحة دي ألوان؟ (الملف موجود = ألوان) */
    private fun colorFile(id: Long) = File(dir, "${id}.color")
    fun isColor(id: Long) = colorFile(id).exists()

    /** يحوّل صفحات لألوان أو أبيض وأسود، من غير ما القص اللي ظبطته بإيدك يضيع */
    fun setColor(ids: List<Long>, color: Boolean) {
        for (id in ids) {
            if (isColor(id) == color) continue
            if (color) colorFile(id).createNewFile() else colorFile(id).delete()
            val q = quad(id); val a = autoQuad(id)
            val auto = q == null || (a != null && (0 until 4).all { Math.abs(a[it].x - q[it].x) < 1e-6 && Math.abs(a[it].y - q[it].y) < 1e-6 })
            enqueue(id, if (auto) null else q)
        }
    }
    /** لفة الصفحة: «درجات,1» يعني المستخدم لفها بنفسه (التدوير التلقائي مايشتغلش عليها) */
    private fun rotFile(id: Long) = File(dir, "${id}.rot")

    private fun readRot(id: Long): Pair<Int, Boolean>? = try {
        val v = rotFile(id).readText().trim().split(",")
        Pair(v[0].toInt(), v.getOrNull(1) == "1")
    } catch (e: Exception) { null }

    private fun writeRot(id: Long, deg: Int, locked: Boolean) {
        try { rotFile(id).writeText("$deg," + if (locked) "1" else "0") } catch (_: Exception) {}
    }

    fun state(id: Long) = state[id] ?: PROCESSING
    fun version(id: Long) = version[id] ?: 0
    fun busyCount() = pages.count { state(it) == PROCESSING }

    private var lastId = 0L
    @Synchronized
    fun newOrigFile(): Pair<Long, File> {
        var id = maxOf(System.currentTimeMillis(), lastId + 1)
        while (orig(id).exists()) id++
        lastId = id
        orig(id).createNewFile()
        return id to orig(id)
    }

    fun added(id: Long) {
        if (Prefs.color(appCtx)) try { colorFile(id).createNewFile() } catch (_: Exception) {}
        pages.add(id); saveOrder(); enqueue(id, null)
    }

    fun quad(id: Long): Array<Point>? = try {
        val v = quadFile(id).readText().split(",").map { it.toDouble() }
        Array(4) { Point(v[it * 2], v[it * 2 + 1]) }
    } catch (e: Exception) { null }

    /** manual = أركان من المستخدم، null = تلقائي */
    fun enqueue(id: Long, manual: Array<Point>?) {
        state[id] = PROCESSING; notifyChange()
        val g = (gen[id] ?: 0) + 1; gen[id] = g
        fun current() = gen[id] == g
        workers.execute {
            loaded.await()
            if (!current()) return@execute
            val out = File(dir, "${id}_scan.g$g.jpg")
            try {
                if (!orig(id).exists()) return@execute
                val lock = readRot(id)?.takeIf { it.second }?.first
                val r = Processor.process(orig(id), out, manual, lock, isColor(id)) { m -> if (current()) writePreview(id, m) }
                synchronized(this) {
                    if (!current()) { out.delete(); return@execute }
                    val f = scan(id)
                    if (!out.renameTo(f)) { f.delete(); out.renameTo(f) }
                    quadFile(id).writeText(r.quad.joinToString(",") { "${it.x},${it.y}" })
                    // نسخة 28: الأركان اللي البرنامج حطها لوحده (للمقارنة بتصحيحك)
                    if (manual == null) autoQuadFile(id).writeText(r.quad.joinToString(",") { "${it.x},${it.y}" })
                    writeRot(id, r.rotation, lock != null)
                    state[id] = DONE
                }
            } catch (e: Throwable) {
                Log.e("scanner", "process failed", e)
                out.delete()
                if (!current()) return@execute
                state[id] = ERROR
            }
            preview(id).delete()
            version[id] = (version[id] ?: 0) + 1
            notifyChange()
        }
        // نسخة 25: التحسين يكمّل لو خرجت من البرنامج (إشعار صغير لحد ما يخلص)
        ProcessingService.start(appCtx)
    }

    /** خيط لوحده للتدوير اليدوي عشان مايستناش ورا الصفحات اللي لسه بتتعالج */
    private val rotator = Executors.newSingleThreadExecutor()

    /**
     * تدوير يدوي 90° مع عقارب الساعة (نسخة 18: فوري).
     * بنلف الصفحة الجاهزة نفسها من غير ما نعيد المعالجة كلها، ونحفظ اللفة ونقفلها
     * عشان التدوير التلقائي مايرجّعهاش لو الصفحة اتعالجت تاني (مثلاً بعد تعديل الأركان).
     */
    fun rotate(id: Long) {
        val cur = readRot(id)?.first ?: 0
        val next = (cur + 90) % 360
        if (state(id) != DONE || !scan(id).exists()) {
            writeRot(id, next, true); enqueue(id, quad(id)); return
        }
        writeRot(id, next, true)
        rotator.execute {
            try {
                val f = scan(id)
                val g = Imgcodecs.imread(f.path, Imgcodecs.IMREAD_UNCHANGED)   // رمادي أو ألوان زي ما هي
                if (g.empty()) throw IllegalStateException("cannot read scan")
                val r = Mat(); Core.rotate(g, r, Core.ROTATE_90_CLOCKWISE); g.release()
                val tmp = File(f.path + ".rot.jpg")
                Imgcodecs.imwrite(tmp.path, r, MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 88, Imgcodecs.IMWRITE_JPEG_OPTIMIZE, 1))
                r.release()
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
                version[id] = (version[id] ?: 0) + 1
                notifyChange()
            } catch (e: Throwable) {
                Log.e("scanner", "fast rotate", e)
                main.post { enqueue(id, quad(id)) }
            }
        }
    }

    private fun writePreview(id: Long, g: Mat) {
        val sc = 900.0 / maxOf(g.cols(), g.rows())
        val s = Mat(); Imgproc.resize(g, s, Size(), sc, sc, Imgproc.INTER_AREA)
        val tmp = File(dir, "${id}_prev.tmp.jpg")
        Imgcodecs.imwrite(tmp.path, s, MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 70))
        s.release()
        val f = preview(id)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        version[id] = (version[id] ?: 0) + 1
        notifyChange()
    }

    fun delete(id: Long) {
        pages.remove(id); state.remove(id); gen[id] = (gen[id] ?: 0) + 1; saveOrder()
        orig(id).delete(); scan(id).delete(); preview(id).delete(); quadFile(id).delete(); autoQuadFile(id).delete(); colorFile(id).delete(); rotFile(id).delete()
        notifyChange()
    }

    fun clear() { pages.toList().forEach { delete(it) } }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun notifyChange() { main.post { listeners.toList().forEach { it() } } }
}
