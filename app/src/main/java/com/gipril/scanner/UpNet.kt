package com.gipril.scanner

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.ln

/** نسخة 34: موديل صغير متدرّب على الكلام العربي: حتة الكلام دي معدولة ولا بالجنب ولا مقلوبة؟ */
class UpNet(ctx: Context) {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(ctx.assets.open("upright.onnx").use { it.readBytes() },
        OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) })

    /** [x] = عدد n من الحتت 192×192 ورا بعض (حبر 0..1). يرجّع متوسط اللوغاريتم للأربع اتجاهات (0، 90، 180، 270 مع الساعة) */
    @Synchronized
    fun vote(x: FloatArray, n: Int): DoubleArray {
        val out = DoubleArray(4)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(n.toLong(), 1, 192, 192)).use { t ->
            session.run(mapOf("input" to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                val s = r[0].value as Array<FloatArray>
                for (v in s) {
                    val mx = v.max(); var z = 0.0
                    for (a in v) z += exp((a - mx).toDouble())
                    for (k in 0 until 4) out[k] += ((v[k] - mx) - ln(z)) / n
                }
            }
        }
        return out
    }
}
