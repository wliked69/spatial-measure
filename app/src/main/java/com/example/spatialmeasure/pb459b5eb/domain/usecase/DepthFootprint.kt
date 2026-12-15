package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Translation-only fallback for a previously bound face that merged with a hand
 * or table. Reproject its metric axes, not old camera pixels. No dead reckoning:
 * the current frame must supply both the interior and three exposed edges.
 * Workspace reused by the single sensor worker. Never retain a depth image.
 */
internal class DepthFootprint {
    private val sx = FloatArray(45)
    private val sy = FloatArray(45)
    private val sz = FloatArray(45)
    private val scores = FloatArray(SIDE * SIDE)

    fun find(old: BodyPose, depth: FloatArray, head: TransformPose, gap: Long): BodyPose? {
        if (old.width > .6f || old.height > .45f) return null
        val right = head.rotation.rotate(Vec3.RIGHT)
        val up = head.rotation.rotate(Vec3.UP)
        val forward = head.rotation.rotate(Vec3.FORWARD)
        val v = old.center - head.position
        val z0 = v.dot(forward)
        if (z0 !in .25f..2.5f || abs(old.z.dot(forward)) < .55f) return null
        val pitch = z0 / fy
        if (old.height < 2.7f * pitch || old.width < 4f * pitch) return null
        val u0 = cx + fx * v.dot(right) / z0
        val v0 = cy - fy * v.dot(up) / z0
        val reach = if (gap > 250) .12f else (.03f + gap * .00095f).coerceIn(.04f,.115f)
        val r = min(R,(reach / pitch).roundToInt())
        if (u0 !in -r.toFloat()..(W+r).toFloat() || v0 !in -r.toFloat()..(H+r).toFloat()) return null

        fun store(i: Int, x: Float, y: Float) {
            val offset = old.x * x + old.y * y
            sx[i] = offset.dot(right)
            sy[i] = offset.dot(up)
            sz[i] = offset.dot(forward)
        }
        // 5x5 distributed samples and four groups just outside the previous face.
        for (a in 0..4) {
            val x = (a-2) * old.width * .19f
            val y = (a-2) * old.height * .19f
            for (b in 0..4) store(a*5+b,x,(b-2)*old.height*.19f)
            val rimX = old.width * .5f + 1.25f * pitch
            val rimY = old.height * .5f + 1.25f * pitch
            store(25+a, -rimX, y)
            store(30+a, rimX, y)
            store(35+a, x, -rimY)
            store(40+a, x, rimY)
        }
        scores.fill(-1f)
        var best = -1f
        var bestIndex = -1
        var center = old.center
        for (dy in -r..r) for (dx in -r..r) {
            val u = u0 + dx
            val t = v0 + dy
            if (u !in 1f..(W-2f) || t !in 1f..(H-2f)) continue
            val d = depth[t.roundToInt()*W+u.roundToInt()]
            if (d !in .25f..2.5f || abs(d-z0) > reach) continue
            val x = (u-cx)*d/fx
            val y = (cy-t)*d/fy
            val shift = (right*x + up*y + forward*d - v).length()
            if (shift > reach) continue
            val agreement = evidence(depth,x,y,d)
            if (agreement <= 0) continue
            val score = agreement - 3f * shift / reach
            val index = (dy+R)*SIDE + dx+R
            scores[index] = score
            if (score > best) {
                best = score
                bestIndex = index
                center = head.position + right*x + up*y + forward*d
            }
        }
        if (bestIndex < 0) return null
        for (i in scores.indices) {
            if (scores[i] < best-2f) continue
            val dx = (i%SIDE - bestIndex%SIDE) * pitch
            val dy = (i/SIDE - bestIndex/SIDE) * pitch
            if (dx*dx+dy*dy > old.height*old.height*.30f) return null
        }
        return old.copy(center = center)
    }

    private fun evidence(depth: FloatArray, x: Float, y: Float, d: Float): Int {
        val tolerance = .006f + d * .014f
        var inside = 0
        var outside = 0
        var edge = 0
        var sides = 0
        for (i in sx.indices) {
            val expected = d + sz[i]
            if (expected < .20f) return 0
            val u = (cx + fx*(x+sx[i])/expected).roundToInt()
            val v = (cy - fy*(y+sy[i])/expected).roundToInt()
            if (u !in 0 until W || v !in 0 until H) return 0
            val measured = depth[v*W+u]
            if (i < 25) {
                if (abs(measured-expected) <= tolerance) inside++
                if (i+1-inside > 6) return 0
            } else {
                if (measured in .25f..5f && measured-expected > tolerance) {
                    edge++
                    outside++
                }
                if (i%5 == 4) {
                    if (edge >= 3) sides++
                    edge = 0
                }
            }
        }
        return if (sides >= 3) inside + outside else 0
    }

    private companion object {
        const val W = DepthLens.width
        const val H = DepthLens.height
        const val R = 12
        const val SIDE = R*2+1
        const val cx = (W-1)*.5f
        const val cy = (H-1)*.5f
        val fx = W / (2f * DepthLens.tanX)
        const val fy = H*.5f
    }
}
