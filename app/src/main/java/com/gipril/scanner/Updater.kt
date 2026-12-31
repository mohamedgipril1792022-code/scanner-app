package com.gipril.scanner

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** التحديث التلقائي: البرنامج بيشوف على GitHub لو فيه نسخة أحدث وينزّلها */
object Updater {
    private const val BASE = "https://github.com/mohamedgipril1792022-code/scanner-app/releases/download/latest/"
    private val main = Handler(Looper.getMainLooper())
    private var checkedThisRun = false

    private fun open(url: String): HttpURLConnection {
        var u = URL(url)
        repeat(6) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("Cache-Control", "no-cache")
            val code = c.responseCode
            if (code in 300..399) { u = URL(u, c.getHeaderField("Location")); c.disconnect() } else return c
        }
        throw Exception("too many redirects")
    }

    /** silent = فحص تلقائي عند الفتح (من غير رسائل لو مفيش جديد) */
    fun check(a: Activity, silent: Boolean) {
        if (silent && checkedThisRun) return
        checkedThisRun = true
        Thread {
            try {
                val c = open(BASE + "version.json")
                val j = JSONObject(c.inputStream.bufferedReader().readText()); c.disconnect()
                val v = j.getInt("version"); val date = Ui.dateText(j.optString("date"))
                main.post {
                    if (a.isFinishing) return@post
                    if (v > BuildConfig.VERSION_NO) {
                        AlertDialog.Builder(a)
                            .setTitle(Ui.ar(tr("فيه نسخة جديدة: نسخة $v", "New version available: version $v")))
                            .setMessage(Ui.ar(tr("اتعملت يوم $date\nأنت على نسخة ${BuildConfig.VERSION_NO}", "Released on $date\nYou have version ${BuildConfig.VERSION_NO}")))
                            .setPositiveButton(tr("حدّث دلوقتي", "Update now")) { _, _ -> download(a) }
                            .setNegativeButton(tr("بعدين", "Later"), null).show()
                    } else if (!silent) Toast.makeText(a, tr("أنت على آخر نسخة", "You have the latest version"), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                if (!silent) main.post { Toast.makeText(a, tr("مفيش إنترنت أو حصلت مشكلة في الفحص", "No internet, or the check failed"), Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    private fun download(a: Activity) {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(a)
                .setMessage(tr("علشان البرنامج يقدر يحدّث نفسه، فعّل «السماح بالتثبيت من المصدر ده» في الشاشة اللي هتفتح، وبعدين ارجع ودوس تحديث تاني.", "To let the app update itself, turn on \"Allow from this source\" on the next screen, then come back and tap update again."))
                .setPositiveButton(tr("افتح الإعدادات", "Open settings")) { _, _ ->
                    a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName)))
                }.setNegativeButton(tr("إلغاء", "Cancel"), null).show()
            return
        }
        @Suppress("DEPRECATION")
        val dlg = ProgressDialog(a).apply {
            setMessage(tr("بينزّل النسخة الجديدة…", "Downloading the new version…")); setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max = 100; setCancelable(false); show()
        }
        Thread {
            try {
                val dir = File(a.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
                val f = File(dir, "Scanner.apk")
                val c = open(BASE + "Scanner.apk")
                val total = c.contentLengthLong
                c.inputStream.use { inp ->
                    f.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024); var done = 0L; var last = -1
                        while (true) {
                            val n = inp.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n
                            if (total > 0) { val p = (done * 100 / total).toInt(); if (p != last) { last = p; main.post { dlg.progress = p } } }
                        }
                    }
                }
                c.disconnect()
                main.post {
                    dlg.dismiss()
                    val uri = FileProvider.getUriForFile(a, a.packageName + ".files", f)
                    a.startActivity(Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }
            } catch (e: Exception) {
                main.post { dlg.dismiss(); Toast.makeText(a, tr("التنزيل فشل، جرّب تاني", "Download failed, try again"), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }
}
