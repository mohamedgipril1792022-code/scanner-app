package com.gipril.scanner

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/** نسخة 34: «العدسة»: بتبص على كل ركن من قريب وتقول ركن الورقة اللي فوق فين بالظبط (خريطة 32×32 لكل ركن) */
class LensNet(ctx: Context) {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(ctx.assets.open("lens.onnx").use { it.readBytes() },
        OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) })

    /** [x] = أربع حتت 3×128×128 (BGR متظبطة) ورا بعض. يرجّع 4×32×32 */
    @Synchronized
    fun run(x: FloatArray): FloatArray =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(4, 3, 128, 128)).use { t ->
            session.run(mapOf("input" to t)).use { r ->
                val o = FloatArray(4 * 1024); (r[0] as OnnxTensor).floatBuffer.get(o); o
            }
        }
}
