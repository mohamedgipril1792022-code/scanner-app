package com.gipril.scanner

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import org.opencv.core.Point
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * نسخة 28: تصحيحاتك للأركان بتتحفظ على الموبايل بس (مفيش أي رفع لوحده):
 * الصورة الأصلية (متصغّرة) + الأركان اللي البرنامج حطها + الأركان اللي إنت ظبطتها.
 * زرار «ابعت تصحيحاتي» بيجمعهم في ملف واحد ويفتح المشاركة عشان تبعتهم وتتصلح النسخة الجاية عليهم.
 */
object Corrections {
    private const val MAX = 60          // أقصى عدد تصحيحات محفوظة (الأقدم بيتمسح)
    private const val SIDE = 1600       // أكبر ضلع للصورة المحفوظة

    fun dir(ctx: Context) = File(ctx.filesDir, "corrections").apply { mkdirs() }

    fun count(ctx: Context) = dir(ctx).listFiles { f -> f.name.endsWith(".json") }?.size ?: 0

    private fun moved(a: Array<Point>?, b: Array<Point>): Boolean {
        if (a == null || a.size != 4) return true
        return (0 until 4).any { Math.abs(a[it].x - b[it].x) > 0.005 || Math.abs(a[it].y - b[it].y) > 0.005 }
    }

    /** بيتنادى لما تدوس «تطبيق» بعد تعديل الأركان */
    fun save(ctx: Context, orig: File, auto: Array<Point>?, user: Array<Point>) {
        if (!moved(auto, user)) return
        val app = ctx.applicationContext
        Thread {
            try {
                val d = dir(app)
                val ts = System.currentTimeMillis()
                val bmp = Processor.loadOriented(orig, SIDE)
                val img = File(d, "c_$ts.jpg")
                img.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                val w = bmp.width; val h = bmp.height
                bmp.recycle()
                fun pts(q: Array<Point>?) = q?.joinToString(",", "[", "]") { "[%.5f,%.5f]".format(Locale.US, it.x, it.y) } ?: "null"
                val now = SimpleDateFormat("dd-MM-yyyy HH:mm", Locale.US).format(Date(ts))
                File(d, "c_$ts.json").writeText(
                    "{\"app_version\": ${BuildConfig.VERSION_NO}, \"app_date\": \"${BuildConfig.BUILD_DATE}\", " +
                    "\"saved\": \"$now\", \"image\": \"c_$ts.jpg\", \"width\": $w, \"height\": $h, " +
                    "\"auto\": ${pts(auto)}, \"user\": ${pts(user)}}\n")
                // الأقدم بيتمسح لو عدّوا الحد
                val all = d.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: emptyList()
                for (f in all.dropLast(MAX)) { f.delete(); File(d, f.name.removeSuffix(".json") + ".jpg").delete() }
            } catch (e: Throwable) { Log.e("scanner", "save correction", e) }
        }.start()
    }

    /** ملف واحد فيه كل التصحيحات، ويفتح شاشة المشاركة */
    fun share(a: Activity) {
        val files = dir(a).listFiles()?.sortedBy { it.name } ?: emptyList()
        if (files.none { it.name.endsWith(".json") }) {
            Toast.makeText(a, tr("مفيش تصحيحات محفوظة لسه", "No saved corrections yet"), Toast.LENGTH_SHORT).show(); return
        }
        try {
            val out = File(File(a.cacheDir, "share").apply { deleteRecursively(); mkdirs() },
                tr("تصحيحات_السكانر_", "scanner_corrections_") + SimpleDateFormat("dd-MM-yyyy", Locale.US).format(Date()) + ".zip")
            ZipOutputStream(out.outputStream()).use { z ->
                for (f in files) { z.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
            }
            val uri = FileProvider.getUriForFile(a, a.packageName + ".files", out)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, out.nameWithoutExtension)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            a.startActivity(Intent.createChooser(intent, tr("ابعت تصحيحاتي", "Send my corrections")))
        } catch (e: Throwable) {
            Log.e("scanner", "share corrections", e)
            Toast.makeText(a, tr("حصلت مشكلة في تجهيز الملف", "Couldn't prepare the file"), Toast.LENGTH_LONG).show()
        }
    }

    fun clear(ctx: Context) { dir(ctx).listFiles()?.forEach { it.delete() } }
}
