package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.BodyPose
import com.example.spatialmeasure.pb459b5eb.domain.model.Vec3
import kotlin.math.abs

/**
 * Search centre only. This never produces a BodyPose or moves a measurement.
 * Keep just the last short velocity and a corroborated hand offset, in Stage metres.
 */
internal data class FollowMotion(
    val velocity: Vec3 = Vec3.ZERO,
    private val finger: Vec3? = null,
    private val wrist: Vec3? = null,
    private val carriedByFinger: Boolean = false,
    private val carriedByWrist: Boolean = false,
) {
    fun observed(old: BodyPose, current: BodyPose, dt: Long, tip: Vec3?, left: Vec3?): FollowMotion {
        val delta = current.center - old.center
        val measured = if (dt in 12L..230L) delta * (1000f/dt) else Vec3.ZERO
        val next = when {
            dt !in 12L..230L || measured.lengthSquared() > 9f -> Vec3.ZERO
            delta.lengthSquared() < .004f*.004f -> velocity*.36f
            velocity.dot(measured) < 0f -> measured*.7f
            else -> velocity.lerp(measured,.78f)
        }
        fun close(p: Vec3?, margin: Float): Vec3? {
            val d = (p ?: return null) - current.center
            return p.takeIf { abs(d.dot(current.x)) <= current.width*.5f + margin &&
                abs(d.dot(current.y)) <= current.height*.5f + margin && abs(d.dot(current.z)) <= margin }
        }
        val f = close(tip,.085f)
        val w = close(left,.135f)
        fun carried(now: Vec3?, last: Vec3?, previously: Boolean): Boolean {
            if (dt !in 12L..230L || now == null || last == null) return false
            val travel = now-last
            return travel.distanceTo(delta) <= .019f + .25f * delta.length() &&
                (previously || delta.length() > .009f && travel.dot(delta) > .45f * delta.lengthSquared())
        }
        return FollowMotion(next,f,w,carried(f,finger,carriedByFinger),carried(w,wrist,carriedByWrist))
    }

    fun lead(dt: Long, tip: Vec3?, left: Vec3?): Vec3 {
        if (dt !in 1L..480L) return Vec3.ZERO
        val offset = when {
            carriedByFinger && tip != null && finger != null -> tip-finger
            carriedByWrist && left != null && wrist != null -> left-wrist
            else -> null
        }
        if (offset != null && offset.length() <= minOf(.34f, .032f+dt*.0028f)) return offset
        if (dt > 270L) return Vec3.ZERO
        val forecast = velocity * (minOf(dt,165L)*.001f)
        return if (forecast.length() <= .28f) forecast else forecast.normalizedOrNull()?.times(.28f) ?: Vec3.ZERO
    }
}
