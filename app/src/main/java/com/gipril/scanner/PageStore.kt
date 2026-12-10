package com.gipril.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.opencv.android.OpenCVLoader
import org.opencv.core.Point
import java.io.File
import java.util.concurrent.Executors

/** الصفحات الحالية + طابور المعالجة في الخلفية */
object PageStore {
    const val PROCESSING = 0; const val DONE = 1; const val ERROR = 2

    lateinit var dir: File
    private lateinit var appCtx: Context
    val pages = ArrayList<Long>()
    private val state = HashMap<Long, Int>()
    private val version = HashMap<Long, Int>()
    private val listeners = ArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    // خيطين بدل خيط واحد: صفحتين يتعالجوا في نفس الوقت (أسرع من غير ضغط ذاكرة كبير)
    private val worker = Executors.newFixedThreadPool(2)
    private var ready = false

    fun init(ctx: Context) {
        if (ready) return
        appCtx = ctx.applicationContext
        dir = File(appCtx.filesDir, "pages").apply { mkdirs() }
        Archive.init(appCtx)
        migrateOldScans()
        worker.execute {
            OpenCVLoader.initLocal()
            Processor.net = CornerNet(appCtx)
            Processor.seg = Segmenter(appCtx)
        }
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
            Archive.save(old, System.currentTimeMillis())?.let { it.name = "صفحات اتصورت قبل التحديث" }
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
    private fun quadFile(id: Long) = File(dir, "${id}.quad")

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
        pages.add(id); saveOrder(); enqueue(id, null)
    }

    fun quad(id: Long): Array<Point>? = try {
        val v = quadFile(id).readText().split(",").map { it.toDouble() }
        Array(4) { Point(v[it * 2], v[it * 2 + 1]) }
    } catch (e: Exception) { null }

    /** manual = أركان من المستخدم، null = تلقائي */
    fun enqueue(id: Long, manual: Array<Point>?) {
        state[id] = PROCESSING; notifyChange()
        worker.execute {
            try {
                if (!orig(id).exists()) return@execute
                val q = Processor.process(orig(id), scan(id), manual)
                quadFile(id).writeText(q.joinToString(",") { "${it.x},${it.y}" })
                state[id] = DONE
            } catch (e: Throwable) {
                Log.e("scanner", "process failed", e)
                state[id] = ERROR
            }
            version[id] = (version[id] ?: 0) + 1
            notifyChange()
        }
    }

    /**
     * تدوير سريع: لو الصفحة المعالجة موجودة، بنلفها 90° على طول من غير ما نعيد
     * المعالجة الكاملة (كشف أركان + تحسين + تعديل ميل). الأصل والأركان المحفوظة
     * بيتلفوا معاها في الخلفية عشان أي تعديل بعد كده يبقى متسق. لو مفيش صفحة
     * معالجة جاهزة بنرجع للمسار القديم (إعادة معالجة).
     */
    fun rotate(id: Long) {
        if (scan(id).exists() && state(id) == DONE) {
            state[id] = PROCESSING; notifyChange()
            worker.execute {
                try {
                    // 1) لف الصورة المعالجة الجاهزة (دي اللي المستخدم شايفها) — فوري
                    val scanBmp = BitmapFactory.decodeFile(scan(id).path)
                        ?: throw IllegalStateException("cannot decode scan")
                    val m = Matrix().apply { postRotate(90f) }
                    val rotated = Bitmap.createBitmap(scanBmp, 0, 0, scanBmp.width, scanBmp.height, m, true)
                    scan(id).outputStream().use { rotated.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                    scanBmp.recycle(); rotated.recycle()
                    // 2) لف الأصل في الخلفية عشان يفضل متسق مع المعالجة
                    try {
                        val bmp = Processor.loadOriented(orig(id), 3000)
                        val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                        orig(id).outputStream().use { r.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                        bmp.recycle(); r.recycle()
                    } catch (e: Throwable) { Log.e("scanner", "rotate orig", e) }
                    // 3) لف الأركان المحفوظة: 90° يمين => (x, y) -> (1 - y, x)
                    try {
                        quad(id)?.let { q ->
                            val rotatedQuad = Array(4) { Point(1.0 - q[it].y, q[it].x) }
                            quadFile(id).writeText(rotatedQuad.joinToString(",") { "${it.x},${it.y}" })
                        }
                    } catch (e: Throwable) { Log.e("scanner", "rotate quad", e) }
                    state[id] = DONE
                } catch (e: Throwable) {
                    Log.e("scanner", "rotate fast", e)
                    // فشل المسار السريع: إعادة معالجة كاملة كبديل آمن
                    main.post { enqueue(id, null) }
                    return@execute
                }
                version[id] = (version[id] ?: 0) + 1
                notifyChange()
            }
            return
        }
        // مفيش صفحة معالجة جاهزة: المسار القديم (لف الأصل + إعادة معالجة)
        state[id] = PROCESSING; notifyChange()
        worker.execute {
            try {
                val bmp = Processor.loadOriented(orig(id), 3000)
                val m = Matrix().apply { postRotate(90f) }
                val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                orig(id).outputStream().use { r.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                bmp.recycle(); r.recycle()
            } catch (e: Throwable) { Log.e("scanner", "rotate", e) }
        }
        enqueue(id, null)
    }

    fun delete(id: Long) {
        pages.remove(id); state.remove(id); saveOrder()
        orig(id).delete(); scan(id).delete(); quadFile(id).delete()
        notifyChange()
    }

    fun clear() { pages.toList().forEach { delete(it) } }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun notifyChange() { main.post { listeners.toList().forEach { it() } } }
}
