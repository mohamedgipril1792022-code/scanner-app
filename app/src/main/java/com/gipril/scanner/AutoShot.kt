package com.gipril.scanner

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * نسخة 29: إمتى الكاميرا تصوّر لوحدها (الفكرة من برنامج «سطر»).
 * بتصوّر لما الورقة تبقى كلها جوه الكادر وثابتة وواضحة، وبعد كل لقطة بتستنى الورقة تتغير أو الموبايل يتحرك
 * عشان ماتصوّرش نفس الورقة مرتين.
 */
class AutoShot {
    enum class State { NO_PAGE, OUTSIDE, FAR, MOVING, HOLD, TAKEN, SHOOT }

    private var last: FloatArray? = null
    private var stableSince = 0L
    private var coolUntil = 0L
    private var armed = true
    private var miss = 0
    private var changed = 0
    private var sharpMax = 0.0
    private var sharpAt = 0L
    private var lastLook: IntArray? = null
    private var shotLook: IntArray? = null
    private var shotQuad: FloatArray? = null

    /** بعد أي لقطة (تلقائي أو بالزرار) */
    @Synchronized
    fun taken(now: Long) {
        armed = false; coolUntil = now + 900; stableSince = 0; changed = 0
        shotLook = lastLook; shotQuad = last
    }

    /**
     * @param q الأركان x,y ×4 بالنسب (أو null)، @param sharp وضوح الصورة، @param look صورة مصغرة جدًا رمادي
     */
    @Synchronized
    fun feed(q: FloatArray?, sharp: Double, look: IntArray, now: Long): State {
        lastLook = look
        if (now - sharpAt > 900) { sharpMax *= 0.7; sharpAt = now }
        sharpMax = max(sharpMax, sharp)
        if (q == null) {
            stableSince = 0
            if (++miss >= 3) { last = null; armed = true }
            return State.NO_PAGE
        }
        miss = 0
        val prev = last; last = q
        if (!armed) {
            // الورقة اتغيرت: مكانها أو اللي مكتوب فيها، في كذا صورة ورا بعض
            val sq = shotQuad; val sl = shotLook
            val diff = (sq != null && far(sq, q) >= 0.06f) || (sl != null && lookDiff(sl, look) >= 14)
            changed = if (diff) changed + 1 else 0
            // ورقة جديدة: وضوحها يتقاس عليها هي، مش على اللي قبلها (ورقة كلامها قليل وضوحها أقل)
            if (changed >= 3) { armed = true; sharpMax = sharp; sharpAt = now }
        }
        if (prev == null || far(prev, q) >= 0.025f) stableSince = 0
        else if (stableSince == 0L) stableSince = now
        if (!armed) return State.TAKEN
        if (q.any { it < 0.004f || it > 0.996f }) return State.OUTSIDE
        if (area(q) < 0.15f) return State.FAR
        if (stableSince == 0L) return State.MOVING
        if (now - stableSince < 450 || now < coolUntil || sharp < 15 || sharp < sharpMax * 0.55) return State.HOLD
        return State.SHOOT
    }

    companion object {
        fun far(a: FloatArray, b: FloatArray): Float {
            var m = 0f
            for (i in 0 until 4) m = max(m, hypot(a[i * 2] - b[i * 2], a[i * 2 + 1] - b[i * 2 + 1]))
            return m
        }

        fun area(q: FloatArray): Float {
            var a = 0f
            for (i in 0 until 4) { val j = (i + 1) % 4; a += q[i * 2] * q[j * 2 + 1] - q[j * 2] * q[i * 2 + 1] }
            return abs(a) / 2
        }

        /** متوسط الفرق بعد شيل فرق الإضاءة العام */
        fun lookDiff(a: IntArray, b: IntArray): Double {
            if (a.size != b.size || a.isEmpty()) return 0.0
            val d = a.average() - b.average()
            var s = 0.0
            for (i in a.indices) s += abs(a[i] - b[i] - d)
            return s / a.size
        }
    }
}
