package com.gipril.scanner

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import org.opencv.core.CvType
import org.opencv.core.Mat
import java.nio.FloatBuffer

/** نموذج U2Net-p الصغير: يرجّع قناع الورقة 320×320 (0..255) */
class Segmenter(ctx: Context) {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String

    init {
        val bytes = ctx.assets.open("u2netp.onnx").use { it.readBytes() }
        val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
        session = env.createSession(bytes, opts)
        inputName = session.inputNames.first()
    }

    @Synchronized
    fun mask(src: Bitmap): Mat {
        val s = 320
        val small = Bitmap.createScaledBitmap(src, s, s, true)
        val px = IntArray(s * s)
        small.getPixels(px, 0, s, 0, 0, s, s)
        if (small !== src) small.recycle()
        var mx = 1
        for (p in px) {
            val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
            if (r > mx) mx = r; if (g > mx) mx = g; if (b > mx) mx = b
        }
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        val buf = FloatBuffer.allocate(3 * s * s)
        val plane = s * s
        for (i in 0 until plane) {
            val p = px[i]
            buf.put(i, (((p shr 16) and 255) / mx.toFloat() - mean[0]) / std[0])
            buf.put(plane + i, (((p shr 8) and 255) / mx.toFloat() - mean[1]) / std[1])
            buf.put(2 * plane + i, ((p and 255) / mx.toFloat() - mean[2]) / std[2])
        }
        val tensor = OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, s.toLong(), s.toLong()))
        val out = Mat(s, s, CvType.CV_8U)
        tensor.use { t ->
            session.run(mapOf(inputName to t)).use { res ->
                @Suppress("UNCHECKED_CAST")
                val arr = (res[0].value as Array<Array<Array<FloatArray>>>)[0][0]
                var mn = Float.MAX_VALUE; var ma = -Float.MAX_VALUE
                for (row in arr) for (v in row) { if (v < mn) mn = v; if (v > ma) ma = v }
                val rng = if (ma - mn < 1e-6f) 1f else ma - mn
                val bytes = ByteArray(plane)
                for (y in 0 until s) for (x in 0 until s)
                    bytes[y * s + x] = (((arr[y][x] - mn) / rng) * 255f).toInt().coerceIn(0, 255).toByte()
                out.put(0, 0, bytes)
            }
        }
        return out
    }
}
