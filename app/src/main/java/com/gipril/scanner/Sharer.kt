package com.gipril.scanner

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

object Sharer {
    val WHATSAPP = listOf("com.whatsapp", "com.whatsapp.w4b")
    val TELEGRAM = listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram")

    /** خانة لكتابة اسم الملف */
    fun askName(a: Activity, title: String, current: String, okText: String, onOk: (String) -> Unit) {
        val et = EditText(a).apply {
            setText(current); setSelection(current.length); setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT
            textSize = 18f
            val p = Ui.dp(a, 20); setPadding(p, p / 2, p, p / 2)
        }
        val dlg = AlertDialog.Builder(a).setTitle(title).setView(et)
            .setPositiveButton(okText) { _, _ -> onOk(et.text.toString().trim().ifEmpty { current }) }
            .setNegativeButton(tr("إلغاء", "Cancel"), null).create()
        dlg.setOnShowListener { et.requestFocus(); et.selectAll() }
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
    }

    /** يبعت ملف PDF باسمه لبرنامج معيّن (pkgs فاضية = اختيار برنامج) */
    fun send(a: Activity, pdf: File, name: String, pkgs: List<String>, appName: String) {
        val dir = File(a.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, Archive.safeFileName(name) + ".pdf")
        pdf.copyTo(out, overwrite = true)
        val uri = FileProvider.getUriForFile(a, a.packageName + ".files", out)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (pkgs.isEmpty()) { a.startActivity(Intent.createChooser(intent, tr("مشاركة الملف", "Share file"))); return }
        val pkg = pkgs.firstOrNull { installed(a, it) }
        if (pkg == null) {
            Toast.makeText(a, tr("$appName مش متسطب — اختار برنامج تاني", "$appName isn't installed. Choose another app"), Toast.LENGTH_LONG).show()
            a.startActivity(Intent.createChooser(intent, tr("مشاركة الملف", "Share file"))); return
        }
        intent.setPackage(pkg)
        try { a.startActivity(intent) } catch (e: Exception) {
            a.startActivity(Intent.createChooser(intent.setPackage(null), tr("مشاركة الملف", "Share file")))
        }
    }

    /** فتح الملف في برنامج قراءة PDF */
    fun view(a: Activity, pdf: File, name: String) {
        val dir = File(a.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, Archive.safeFileName(name) + ".pdf")
        pdf.copyTo(out, overwrite = true)
        val uri = FileProvider.getUriForFile(a, a.packageName + ".files", out)
        try {
            a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) { Toast.makeText(a, tr("مفيش برنامج يفتح PDF على الموبايل", "No app on this phone can open PDF files"), Toast.LENGTH_LONG).show() }
    }

    private fun installed(a: Activity, p: String) = try { a.packageManager.getPackageInfo(p, 0); true } catch (e: Exception) { false }
}
