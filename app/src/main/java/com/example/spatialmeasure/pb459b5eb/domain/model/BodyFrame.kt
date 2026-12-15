package com.example.spatialmeasure.pb459b5eb.domain.model

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/** A point in one visible object's rigid frame. No image or sensor data is retained in history. */
data class BodyLink(val id: Long, val local: Vec3, val seekUntil: Long = 0L)

/** Only for the user's explicit whole-line attachment. No raw depth is retained. */
data class BodyMatch(val body: BodyPose, val correction: Vec3)

data class BodyPose(
    val id: Long, val center: Vec3, val x: Vec3, val y: Vec3, val z: Vec3,
    val width: Float, val height: Float,
) {
    fun unproject(local: Vec3) = center + x * local.x + y * local.y + z * local.z
    fun attach(p: Vec3): BodyLink {
        val d = p - center
        return BodyLink(id, Vec3(x.dot(d), y.dot(d), z.dot(d)))
    }
}

/** Head-calibrated lookup for just the current depth frame. Labels expire with the frame. */
class BodyFrame(
    val at: Long,
    val bodies: Map<Long, BodyPose>,
    private val pose: TransformPose,
    private val labels: LongArray,
    private val depth: FloatArray,
) {
    fun locate(link: BodyLink?): Vec3? = link?.let { bodies[it.id]?.unproject(it.local) }

    /**
     * Compare the entire finite segment to measured pixels, not just its ends and
     * midpoint. A deliberate look can disambiguate two nearby objects but can never
     * bind a distant background. Automatic point snapping keeps its tighter limits.
     */
    fun match(line: Span, gaze: TransformPose? = null, hands: List<Vec3> = emptyList()): BodyMatch? {
        if (bodies.isEmpty() || line.startLocked && line.endLocked) return null
        val delta = line.end - line.start
        val length2 = delta.lengthSquared()
        if (!length2.isFinite() || length2 < .000064f) return null
        val w = DepthLens.width
        val h = DepthLens.height
        val xAxis = pose.rotation.rotate(Vec3.RIGHT)
        val yAxis = pose.rotation.rotate(Vec3.UP)
        val forward = pose.rotation.rotate(Vec3.FORWARD)
        val eye = gaze?.takeIf { it.position.distanceTo(pose.position) < .20f }
        val ray = eye?.rotation?.rotate(Vec3.FORWARD)?.normalizedOrNull()
        if (gaze != null && ray == null) return null
        class Candidate(val body: BodyPose) {
            var distance2 = Float.POSITIVE_INFINITY
            var correction = Vec3.ZERO
            var support = 0
            var nearestEye = Float.POSITIVE_INFINITY
            var nearHand = 0
            var pixels = 0
            val rank get() = sqrt(distance2) + if (ray != null) .58f * sqrt(nearestEye) else 0f
        }
        // Do not bind an entire wall/table for a short line on a small box.
        val candidates = bodies.filterValues {
            it.width <= maxOf(.65f, sqrt(length2) * 2.5f) && it.height <= maxOf(.42f, sqrt(length2) * 1.8f)
        }.mapValues { Candidate(it.value) }
        for (i in labels.indices) {
            val id = labels[i]
            if (id == 0L) continue
            val c = candidates[id] ?: continue
            val z = depth[i]
            if (z !in .25f..5f) continue
            val x = ((2f * (i % w) + 1f) / w - 1f) * DepthLens.tanX * z
            val y = (1f - (2f * (i / w) + 1f) / h) * z
            val point = pose.position + forward * z + xAxis * x + yAxis * y
            c.pixels++
            if (hands.any { point.distanceTo(it) < .046f }) {
                c.nearHand++
                continue
            }
            // Check the whole visible face. The user can look at its centre while
            // measuring an edge. Looking at the panel must not pick a nearby speck.
            if (eye != null && ray != null) {
                val v = point - eye.position
                val along = v.dot(ray)
                if (along > .1f) c.nearestEye = minOf(c.nearestEye,
                    (v - ray * along).lengthSquared() / (along * along))
            }
            val d = point - line.start
            val correction = d - delta * (d.dot(delta) / length2).coerceIn(0f,1f)
            val distance2 = correction.lengthSquared()
            if (distance2 > .11f * .11f) continue
            c.support++
            if (distance2 < c.distance2) {
                c.distance2 = distance2
                c.correction = correction
            }
        }
        val valid = candidates.values.filter {
            it.support >= 6 && it.nearHand * 3 < it.pixels &&
                (if (ray != null) it.nearestEye <= .008f else it.distance2 <= .07f * .07f)
        }.sortedBy { it.rank }
        val winner = valid.firstOrNull() ?: return null
        if (valid.size > 1 && valid[1].rank - winner.rank < .012f) return null
        // Even a 1 cm gap is conspicuous on a small object. Snap to a real
        // surface sample, translating both free endpoints by the same vector.
        val normal = winner.body.z
        val correction = winner.correction
        val across = (normal - delta * (normal.dot(delta)/length2)).normalizedOrNull()
        val normalShift = across?.let { it * it.dot(correction) }
        // Sampling between two pixel centres must not shift an already flush
        // line sideways. Preserve the measured normal component even below 1 cm.
        val halfPixel = (winner.body.center-pose.position).dot(forward) * DepthLens.tanX / w
        return BodyMatch(winner.body, if (normalShift != null &&
            normalShift.distanceTo(correction) <= 1.5f*halfPixel) normalShift else correction)
    }

    /** Require measured depth *and* a nearby supported pixel on the same component. */
    fun contact(point: Vec3): BodyPose? {
        if (bodies.isEmpty() || !point.isFinite()) return null
        val d = point - pose.position
        val forward = d.dot(pose.rotation.rotate(Vec3.FORWARD))
        if (forward !in .22f..6f) return null
        val sx = d.dot(pose.rotation.rotate(Vec3.RIGHT)) / (forward * DepthLens.tanX)
        val sy = d.dot(pose.rotation.rotate(Vec3.UP)) / forward
        val x0 = ((1 + sx) * DepthLens.width / 2 - .5f).roundToInt()
        val y0 = ((1 - sy) * DepthLens.height / 2 - .5f).roundToInt()
        val pixel = forward * 2 * DepthLens.tanX / DepthLens.width
        var best = .035f * .035f
        var match: BodyPose? = null
        for (y in y0 - 3..y0 + 3) for (x in x0 - 3..x0 + 3) {
            if (x !in 0 until DepthLens.width || y !in 0 until DepthLens.height) continue
            val i = y * DepthLens.width + x
            val id = labels[i]
            if (id == 0L) continue
            val dz = abs(forward - depth[i])
            val score = dz*dz + pixel*pixel*((x-x0)*(x-x0)+(y-y0)*(y-y0))
            if (score < best) { best = score; match = bodies[id] }
        }
        return match
    }
}

object DepthLens {
    const val width = 160
    const val height = 128
    val tanX = tan(Math.toRadians(109.0 / 2)).toFloat()
}
