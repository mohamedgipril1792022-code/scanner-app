package com.gipril.scanner

import android.content.Context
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
    private val worker = Executors.newSingleThreadExecutor()
    private var ready = false

    fun init(ctx: Context) {
        if (ready) return
        appCtx = ctx.applicationContext
        dir = File(appCtx.filesDir, "pages").apply { mkdirs() }
        worker.execute {
            OpenCVLoader.initLocal()
            Processor.seg = Segmenter(appCtx)
        }
        dir.listFiles { f -> f.name.endsWith("_orig.jpg") }?.map { it.name.substringBefore("_").toLong() }
            ?.sorted()?.forEach { id ->
                pages.add(id)
                if (scan(id).exists()) state[id] = DONE else enqueue(id, null)
            }
        ready = true
    }

    fun orig(id: Long) = File(dir, "${id}_orig.jpg")
    fun scan(id: Long) = File(dir, "${id}_scan.jpg")
    private fun quadFile(id: Long) = File(dir, "${id}.quad")

    fun state(id: Long) = state[id] ?: PROCESSING
    fun version(id: Long) = version[id] ?: 0
    fun busyCount() = pages.count { state(it) == PROCESSING }

    fun newOrigFile(): Pair<Long, File> {
        var id = System.currentTimeMillis()
        while (orig(id).exists()) id++
        return id to orig(id)
    }

    fun added(id: Long) {
        pages.add(id); enqueue(id, null)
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

    fun rotate(id: Long) {
        state[id] = PROCESSING; notifyChange()
        worker.execute {
            try {
                val bmp = Processor.loadOriented(orig(id), 3000)
                val m = android.graphics.Matrix().apply { postRotate(90f) }
                val r = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                orig(id).outputStream().use { r.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
                bmp.recycle(); r.recycle()
            } catch (e: Throwable) { Log.e("scanner", "rotate", e) }
        }
        enqueue(id, null)
    }

    fun delete(id: Long) {
        pages.remove(id); state.remove(id)
        orig(id).delete(); scan(id).delete(); quadFile(id).delete()
        notifyChange()
    }

    fun clear() { pages.toList().forEach { delete(it) } }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun notifyChange() { main.post { listeners.toList().forEach { it() } } }
}
