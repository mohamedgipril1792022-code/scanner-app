package com.gipril.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** الفهرس: كل مستند محفوظ في فولدر لوحده فيه doc.pdf + thumb.jpg + name.txt */
object Archive {
    class Doc(val id: Long, val dir: File) {
        val pdf get() = File(dir, "doc.pdf")
        val thumb get() = File(dir, "thumb.jpg")
        var name: String
            get() = File(dir, "name.txt").let { if (it.exists()) it.readText() else defaultName(id) }
            set(v) { File(dir, "name.txt").writeText(v.trim().ifEmpty { defaultName(id) }) }
        val pages get() = File(dir, "pages.txt").let { if (it.exists()) it.readText().trim().toIntOrNull() ?: 0 else 0 }
    }

    private lateinit var root: File
    private lateinit var sessionFile: File

    fun init(ctx: Context) {
        root = File(ctx.filesDir, "docs").apply { mkdirs() }
        sessionFile = File(ctx.filesDir, "session.txt")
    }

    fun defaultName(id: Long): String =
        "سكانر " + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(id))

    /** اسم افتراضي مش مكرر: «سكانر 2026-12-09»، ولو موجود يبقى «سكانر 2026-12-09 2» */
    fun uniqueName(id: Long): String {
        val base = defaultName(id)
        val used = list().map { it.name }.toSet()
        if (base !in used) return base
        var i = 2
        while ("$base $i" in used) i++
        return "$base $i"
    }

    fun list(): List<Doc> = (root.listFiles()?.filter { it.isDirectory && File(it, "doc.pdf").exists() } ?: emptyList())
        .mapNotNull { d -> d.name.toLongOrNull()?.let { Doc(it, d) } }
        .sortedByDescending { it.id }

    /** رقم المستند الحالي (لو اتحفظ قبل كده يتحدّث نفس المستند بدل ما يتكرر) */
    var sessionDocId: Long?
        get() = if (sessionFile.exists()) sessionFile.readText().trim().toLongOrNull() else null
        set(v) { if (v == null) sessionFile.delete() else sessionFile.writeText(v.toString()) }

    /** اسم المستند الحالي (اللي هيتسمّى بيه ملف الـPDF) */
    var sessionName: String?
        get() = File(sessionFile.parentFile, "session_name.txt").let { if (it.exists()) it.readText().trim().ifEmpty { null } else null }
        set(v) { File(sessionFile.parentFile, "session_name.txt").let { if (v.isNullOrBlank()) it.delete() else it.writeText(v.trim()) } }

    /** اسم ينفع يبقى اسم ملف */
    fun safeFileName(n: String) = n.replace(Regex("[\\/:*?\"<>|#&'%]"), " ").replace(Regex("\\s+"), " ").trim().ifEmpty { "مسح" }

    /** يحفظ صفحات جاهزة كمستند في الفهرس ويرجّعه */
    fun save(scans: List<File>, id: Long = sessionDocId ?: System.currentTimeMillis()): Doc? {
        if (scans.isEmpty()) return null
        val dir = File(root, id.toString()).apply { mkdirs() }
        val doc = Doc(id, dir)
        if (!File(dir, "name.txt").exists()) doc.name = uniqueName(id)
        val tmp = File(dir, "doc.pdf.tmp")
        PdfMaker.make(scans, tmp); tmp.renameTo(doc.pdf)
        File(dir, "pages.txt").writeText(scans.size.toString())
        // المصغّر يتعمل في الخلفية مش على الـmain thread
        Thread {
            try {
                val o = BitmapFactory.Options().apply { inSampleSize = 8 }
                BitmapFactory.decodeFile(scans[0].path, o)?.let { b ->
                    doc.thumb.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 70, it) }
                    b.recycle()
                }
            } catch (_: Exception) {}
        }.start()
        return doc
    }

    fun delete(d: Doc) { d.dir.deleteRecursively() }
}
