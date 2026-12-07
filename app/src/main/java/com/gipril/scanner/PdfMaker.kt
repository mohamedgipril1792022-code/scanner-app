package com.gipril.scanner

import java.io.ByteArrayOutputStream
import java.io.File

/** PDF صغير: يحط ملفات الـJPEG زي ما هي من غير إعادة ضغط (حجم صغير) */
object PdfMaker {
    private class Jpg(val bytes: ByteArray, val w: Int, val h: Int, val comps: Int)

    private fun readJpg(f: File): Jpg? {
        val b = f.readBytes()
        var i = 2
        while (i + 9 < b.size) {
            if (b[i].toInt() and 0xFF != 0xFF) { i++; continue }
            val m = b[i + 1].toInt() and 0xFF
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) {
                val h = ((b[i + 5].toInt() and 0xFF) shl 8) or (b[i + 6].toInt() and 0xFF)
                val w = ((b[i + 7].toInt() and 0xFF) shl 8) or (b[i + 8].toInt() and 0xFF)
                return Jpg(b, w, h, b[i + 9].toInt() and 0xFF)
            }
            i += 2 + len
        }
        return null
    }

    fun make(files: List<File>, out: File) {
        val imgs = files.mapNotNull { readJpg(it) }
        val buf = ByteArrayOutputStream()
        val offsets = ArrayList<Int>()
        fun w(s: String) = buf.write(s.toByteArray(Charsets.ISO_8859_1))
        fun obj(n: Int) { while (offsets.size < n) offsets.add(0); offsets[n - 1] = buf.size(); w("$n 0 obj\n") }
        w("%PDF-1.4\n%âãÏÓ\n")
        val n = imgs.size
        // 1 catalog, 2 pages, then per page: page, content, image
        obj(1); w("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        obj(2); w("<< /Type /Pages /Count $n /Kids [" + (0 until n).joinToString(" ") { "${3 + it * 3} 0 R" } + "] >>\nendobj\n")
        imgs.forEachIndexed { k, im ->
            val pw = 595.0
            val ph = pw * im.h / im.w
            val p = 3 + k * 3
            obj(p); w("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${"%.2f".format(java.util.Locale.US, pw)} ${"%.2f".format(java.util.Locale.US, ph)}] " +
                    "/Resources << /XObject << /Im$k ${p + 2} 0 R >> >> /Contents ${p + 1} 0 R >>\nendobj\n")
            val content = "q ${"%.2f".format(java.util.Locale.US, pw)} 0 0 ${"%.2f".format(java.util.Locale.US, ph)} 0 0 cm /Im$k Do Q"
            obj(p + 1); w("<< /Length ${content.length} >>\nstream\n$content\nendstream\nendobj\n")
            val cs = if (im.comps == 1) "/DeviceGray" else if (im.comps == 4) "/DeviceCMYK" else "/DeviceRGB"
            obj(p + 2); w("<< /Type /XObject /Subtype /Image /Width ${im.w} /Height ${im.h} /ColorSpace $cs " +
                    "/BitsPerComponent 8 /Filter /DCTDecode /Length ${im.bytes.size} >>\nstream\n")
            buf.write(im.bytes); w("\nendstream\nendobj\n")
        }
        val xref = buf.size()
        w("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { w("%010d 00000 n \n".format(it)) }
        w("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        out.writeBytes(buf.toByteArray())
    }
}
