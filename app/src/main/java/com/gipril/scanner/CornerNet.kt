package com.gipril.scanner

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import org.opencv.core.Point
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.hypot

/**
 * DocCornerNet (MIT, من مشروع scanic): نموذج صغير متدرب على المستندات،
 * نسخة 31: اتدرّب تاني على عشرات الآلاف من صور الورق الصعبة (رزم، ظل، إضاءة ضعيفة، ورق خارج من الكادر).
 * بيطلّع الأربع أركان بتاعة الورقة اللي فوق مباشرة (نِسَب 0..1).
 */
class CornerNet(ctx: Context) {
    private val env = OrtEnvironment.getEnvironment()
    // نسخة 41: التلاتة الأولانيين بيصوّتوا (متدرّبين على ملفات مفتوحة ورزم أبيض على أبيض)، والرابع (المتوازن) بيقترح أركان لوحده
    private val sessions: List<OrtSession> = listOf("corners_file.onnx", "corners_stack.onnx", "corners_hard.onnx", "corners_mix.onnx").map { f ->
        env.createSession(ctx.assets.open(f).use { it.readBytes() }, OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) })
    }

    private val S = 224

    private fun input(src: Bitmap): FloatArray {
        val small = Bitmap.createScaledBitmap(src, S, S, true)
        val px = IntArray(S * S); small.getPixels(px, 0, S, 0, 0, S, S)
        if (small !== src) small.recycle()
        val buf = FloatArray(S * S * 3)
        for (i in 0 until S * S) {          // NHWC, RGB
            val p = px[i]
            buf[i * 3] = (((p shr 16) and 255) / 255f - 0.485f) / 0.229f
            buf[i * 3 + 1] = (((p shr 8) and 255) / 255f - 0.456f) / 0.224f
            buf[i * 3 + 2] = ((p and 255) / 255f - 0.406f) / 0.225f
        }
        return buf
    }

    /** الصورة معكوسة يمين/شمال */
    private fun mirror(a: FloatArray): FloatArray {
        val o = FloatArray(a.size)
        for (y in 0 until S) for (x in 0 until S) {
            val i = (y * S + x) * 3; val j = (y * S + S - 1 - x) * 3
            o[j] = a[i]; o[j + 1] = a[i + 1]; o[j + 2] = a[i + 2]
        }
        return o
    }

    /** (8 أرقام x,y للأركان، احتمال وجود ورقة) */
    private fun run(session: OrtSession, x: FloatArray): Pair<FloatArray, Float> {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1, S.toLong(), S.toLong(), 3)).use { t ->
            session.run(mapOf("input" to t)).use { res ->
                var c = FloatArray(0); var logit = 0f
                for (e in res) {
                    @Suppress("UNCHECKED_CAST")
                    val v = (e.value.value as Array<FloatArray>)[0]
                    if (e.key == "coords") c = v.copyOf() else if (e.key == "score_logit") logit = v[0]
                }
                return Pair(c, (1.0 / (1.0 + exp(-logit.toDouble()))).toFloat())
            }
        }
    }

    private fun points(c: FloatArray) = Array(4) { Point(c[it * 2].toDouble().coerceIn(0.0, 1.0), c[it * 2 + 1].toDouble().coerceIn(0.0, 1.0)) }

    /** يرجّع (اقتراحات الأركان TL,TR,BR,BL بالنِسَب، احتمال وجود مستند). الأول رأي التصويت والتاني رأي الموديل المتوازن */
    @Synchronized
    fun detect(src: Bitmap): Pair<List<Array<Point>>, Float> {
        val x = input(src)
        val m = mirror(x)
        val all = ArrayList<FloatArray>(); val scores = ArrayList<Float>()
        for (s in sessions) {
            val (a, p) = run(s, x); val (b, _) = run(s, m)
            if (a.size != 8 || b.size != 8) return Pair(emptyList(), 0f)
            // المعكوسة: يمين بيبقى شمال
            val f = floatArrayOf(1 - b[2], b[3], 1 - b[0], b[1], 1 - b[6], b[7], 1 - b[4], b[5])
            all.add(FloatArray(8) { (a[it] + f[it]) / 2 }); scores.add(p)
        }
        val votes = all.take(3)
        fun mid(v: List<Float>) = v.sorted()[v.size / 2]
        val m0 = FloatArray(8) { i -> mid(votes.map { it[i] }) }
        // لو اختلفوا جامد (ورقة خارجة من الكادر مثلًا) التصويت بيقص كلام: ناخد رأي الأول لوحده
        val spread = votes.maxOf { v -> (0 until 4).maxOf { k -> hypot(v[k * 2] - m0[k * 2], v[k * 2 + 1] - m0[k * 2 + 1]) } }
        // التصويت مش شايف ورقة (مقاس غريب زي قصاصة مجلة) والمتوازن شايفها: ناخد رأيه لوحده
        val sure = mid(scores.take(3))
        if (sure <= 0.5f && scores[3] > 0.5f) return Pair(listOf(points(all[3])), scores[3])
        return Pair(listOf(points(if (spread > 0.18f) votes[0] else m0), points(all[3])), sure)
    }
}
