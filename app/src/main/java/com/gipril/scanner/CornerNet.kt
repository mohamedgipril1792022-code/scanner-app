package com.gipril.scanner

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import org.opencv.core.Point
import java.nio.FloatBuffer
import kotlin.math.exp

/**
 * DocCornerNet (MIT, من مشروع scanic): نموذج صغير متدرب على المستندات،
 * بيطلّع الأربع أركان بتاعة الورقة اللي فوق مباشرة (نِسَب 0..1).
 */
class CornerNet(ctx: Context) {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String

    init {
        val bytes = ctx.assets.open("doccornernet_lean.ort").use { it.readBytes() }
        session = env.createSession(bytes, OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) })
        inputName = session.inputNames.first()
    }

    /** يرجّع (أركان TL,TR,BR,BL بالنِسَب، احتمال وجود مستند) */
    @Synchronized
    fun detect(src: Bitmap): Pair<Array<Point>, Float> {
        val s = 224
        val small = Bitmap.createScaledBitmap(src, s, s, true)
        val px = IntArray(s * s); small.getPixels(px, 0, s, 0, 0, s, s)
        if (small !== src) small.recycle()
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f); val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        val buf = FloatBuffer.allocate(s * s * 3)
        for (i in 0 until s * s) {          // NHWC, RGB
            val p = px[i]
            buf.put(i * 3, (((p shr 16) and 255) / 255f - mean[0]) / std[0])
            buf.put(i * 3 + 1, (((p shr 8) and 255) / 255f - mean[1]) / std[1])
            buf.put(i * 3 + 2, ((p and 255) / 255f - mean[2]) / std[2])
        }
        OnnxTensor.createTensor(env, buf, longArrayOf(1, s.toLong(), s.toLong(), 3)).use { t ->
            session.run(mapOf(inputName to t)).use { res ->
                var coords: FloatArray? = null; var logit = 0f
                for (e in res) {
                    @Suppress("UNCHECKED_CAST")
                    val v = (e.value.value as Array<FloatArray>)[0]
                    if (e.key == "coords") coords = v else if (e.key == "score_logit") logit = v[0]
                }
                val c = coords ?: return Pair(arrayOf(), 0f)
                val pts = Array(4) { Point(c[it * 2].toDouble().coerceIn(0.0, 1.0), c[it * 2 + 1].toDouble().coerceIn(0.0, 1.0)) }
                return Pair(pts, (1.0 / (1.0 + exp(-logit.toDouble()))).toFloat())
            }
        }
    }
}
