package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Measured forward-Z, top row first. Rebuild a small patch around the user's gaze every
 * acquisition. No system room model, no hole filling or temporal fusion with old objects.
 */
class DepthMeshUseCase {
    fun build(depth: FloatArray, head: TransformPose, focus: Vec3?, tip: Vec3? = null): AnchorMeshSnapshot? {
        if (depth.size != WIDTH * HEIGHT || !head.position.isFinite() ||
            head.rotation.normalizedOrNull() == null) return null
        val forward = head.rotation.rotate(Vec3.FORWARD)
        val right = head.rotation.rotate(Vec3.RIGHT)
        val up = head.rotation.rotate(Vec3.UP)
        val aim = focus?.normalizedOrNull()?.takeIf { it.dot(forward) > .15f } ?: forward
        val x0 = ((aim.dot(right) / (aim.dot(forward) * TAN_X) + 1f) * WIDTH / 2 - .5f).roundToInt()
        val y0 = ((1f - aim.dot(up) / aim.dot(forward)) * HEIGHT / 2 - .5f).roundToInt()
        val minX = max(1, x0 - HALF)
        val maxX = min(WIDTH - 2, x0 + HALF)
        val minY = max(1, y0 - HALF)
        val maxY = min(HEIGHT - 2, y0 + HALF)
        if (maxX <= minX || maxY <= minY) return null
        val stride = maxX - minX + 1
        val ids = IntArray(stride * (maxY - minY + 1)) { -1 }
        val vertices = ArrayList<Vec3>(ids.size)
        val indices = ArrayList<Int>(ids.size * 6)
        val finger = tip?.minus(head.position)
        val fingerDepth = finger?.dot(forward) ?: -1f
        val fx = finger?.dot(right) ?: 0f
        val fy = finger?.dot(up) ?: 0f
        for (y in minY..maxY) for (x in minX..maxX) {
            val i = y * WIDTH + x
            val z = depth[i]
            if (z !in MIN_M..MAX_M) continue
            // Reject isolated speckle and depth edges without smearing a foreground hand
            // into the table behind it. No invalid pixel is synthesized.
            val tolerance = .010f + .035f * z
            var neighbours = 0
            for (j in OFFSETS) {
                val other = depth[i + j]
                if (other in MIN_M..MAX_M && abs(other - z) < tolerance) neighbours++
            }
            if (neighbours < 3) continue
            val px = ((2f * x + 1f) / WIDTH - 1f) * TAN_X * z
            val py = (1f - (2f * y + 1f) / HEIGHT) * z
            val dx = px - fx
            val dy = py - fy
            if (z < fingerDepth - .008f && dx * dx + dy * dy < .021f * .021f) continue
            ids[(y - minY) * stride + x - minX] = vertices.size
            vertices.add(Vec3(px, py, -z))
        }
        fun triangle(a: Int, b: Int, c: Int) {
            if (a < 0 || b < 0 || c < 0) return
            val za = -vertices[a].z
            val zb = -vertices[b].z
            val zc = -vertices[c].z
            val near = minOf(za, zb, zc)
            if (maxOf(za, zb, zc) - near > .012f + .042f * near) return
            indices.add(a); indices.add(b); indices.add(c)
        }
        for (y in 0 until maxY - minY) for (x in 0 until stride - 1) {
            val i = y * stride + x
            val a = ids[i]; val b = ids[i + 1]; val c = ids[i + stride]; val d = ids[i + stride + 1]
            if (a >= 0 && d >= 0 && (b < 0 || c < 0 ||
                    abs(vertices[a].z - vertices[d].z) < abs(vertices[b].z - vertices[c].z))) {
                triangle(a, c, d); triangle(a, d, b)
            } else {
                triangle(a, c, b); triangle(b, c, d)
            }
        }
        if (indices.isEmpty()) return null
        return AnchorMeshSnapshot("live-depth", SurfaceSource.DEPTH, head, vertices, indices)
    }

    companion object {
        const val WIDTH = DepthLens.width
        const val HEIGHT = DepthLens.height
        const val MAX_AGE_MS = 180L
        private const val HALF = 20
        private const val MIN_M = .25f
        private const val MAX_M = 6f
        // SpatialML getDepthMap: 109 degrees horizontal, 90 vertical (tan(45) = 1).
        private val TAN_X = DepthLens.tanX
        private val OFFSETS = intArrayOf(-1, 1, -WIDTH, WIDTH)
    }
}

/** Depth has no public exposure timestamp. Reject motion throughout acquisition + sensor lead-in. */
class DepthPoseWindow {
    private val samples = ArrayDeque<PoseSample>()
    private var epoch = -1L

    @Synchronized
    fun add(atEpoch: Long, sample: PoseSample) {
        if (epoch != atEpoch) {
            samples.clear()
            epoch = atEpoch
        }
        if (samples.isNotEmpty() && samples.last().atMs > sample.atMs) return
        samples.addLast(sample)
        while (samples.size > 96 || sample.atMs - samples.first().atMs > 450) samples.removeFirst()
    }

    @Synchronized
    fun stable(atEpoch: Long, began: Long, now: Long): TransformPose? {
        if (epoch != atEpoch || now - began !in 0..DepthMeshUseCase.MAX_AGE_MS) return null
        val last = samples.lastOrNull()?.takeIf { now - it.atMs in 0..65 } ?: return null
        val index = samples.indexOfLast { it.atMs <= began - 95 }
        if (index < 0) return null
        for (i in index until samples.size) {
            val s = samples[i]
            if (i > index && s.atMs - samples[i - 1].atMs > 65) return null
            if (s.pose.position.distanceTo(last.pose.position) > .023f ||
                abs(s.pose.rotation.dot(last.pose.rotation)) < .99965f) return null
        }
        return last.pose
    }
}
