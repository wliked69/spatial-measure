package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Connected depth islands, their Stage-space covariance frames and conservative correspondences.
 * Called serially on the depth worker. Refuse clipped, merged, ambiguous or jumping silhouettes.
 * This is shape tracking, not semantic object recognition. Never integrate raw headset motion.
 */
class DepthObjectTracker {
    private data class Seen(val pose: BodyPose, val at: Long, val motion: FollowMotion = STILL)
    private val tracks = mutableMapOf<Long, Seen>()
    private var lastUpdate = Long.MIN_VALUE
    private val pending = mutableMapOf<Long, Seen>()
    private val neighbours = mutableMapOf<Long, List<BodyPose>>()
    private val footprint = DepthFootprint()
    private val queue = IntArray(N)
    private val visited = BooleanArray(N)
    private val horizontal = FloatArray(W) { ((2f * it + 1f) / W - 1f) * DepthLens.tanX }
    private val vertical = FloatArray(H) { 1f - (2f * it + 1f) / H }

    // A one-pixel depth bridge to a desk used to discard an otherwise distinct box
    // with the clipped background. On the second pass retain only measured interior
    // pixels with smooth opposing neighbours. Never synthesize or duplicate samples.
    private fun core(depth: FloatArray, i: Int): Boolean {
        val z = depth[i]
        if (z !in .25f..5f || i < W || i >= N-W || i % W == 0 || i % W == W-1) return false
        val bound = .009f + z * .024f
        for (s in STEPS) if (abs(depth[i+s] - z) > bound) return false
        val bend = .005f + z * .011f
        return abs(depth[i-1] + depth[i+1] - 2*z) < bend &&
            abs(depth[i-W] + depth[i+W] - 2*z) < bend
    }

    private enum class Pass { ISLAND, INTERIOR, RELIEF, FRONT }

    // The box can already touch the same-depth support on the very first frame.
    // Keep strips bracketed by two real depth drops. The desk extending past the
    // image has no such pair. Group the strips and require a third exposed side.
    private fun foregroundStrips(depth: FloatArray, labels: LongArray) {
        visited.fill(true)
        for (step in STRIDES) {
            val rows = if (step == 1) H else W
            val length = if (step == 1) W else H
            for (row in 1 until rows-1) {
                val origin = if (step == 1) row*W else row
                var a = 1
                while (a < length-1) {
                    val start = origin + a*step
                    val front = depth[start]
                    if (front !in .25f..2.5f || labels[start] != 0L ||
                        depth[start-step] !in .25f..5f || depth[start-step]-front <= .005f+.012f*front) {
                        a++
                        continue
                    }
                    var b = a
                    while (b < length-2) {
                        val i = origin+b*step
                        val next = depth[i+step]
                        if (next !in .25f..2.5f || labels[i+step] != 0L ||
                            abs(next-depth[i]) > .005f+.012f*depth[i]) break
                        b++
                    }
                    val last = origin+b*step
                    if (b-a in 2..64 && depth[last+step] in .25f..5f &&
                        depth[last+step]-depth[last] > .005f+.012f*depth[last]) {
                        for (k in a..b) visited[origin+k*step] = false
                    }
                    a = b+1
                }
            }
        }
    }

    private fun detect(depth: FloatArray, head: TransformPose, labels: LongArray,
        detected: MutableList<BodyPose>, pass: Pass) {
        val interior = pass == Pass.INTERIOR
        val relief = pass == Pass.RELIEF || pass == Pass.FRONT
        when (pass) {
            Pass.ISLAND -> visited.fill(false)
            Pass.FRONT -> foregroundStrips(depth,labels)
            else -> for (i in depth.indices) visited[i] = labels[i] != 0L || interior && !core(depth,i)
        }
        val margin = if (interior) 1 else 0
        for (seed in depth.indices) {
            if (visited[seed] || depth[seed] !in .25f..5f) continue
            var read = 0
            var count = 1
            queue[0] = seed
            visited[seed] = true
            var clipped = false
            while (read < count) {
                val i = queue[read++]
                val x = i % W
                val z = depth[i]
                if (x <= margin || x >= W - 1 - margin || i < W*(margin+1) || i >= N-W*(margin+1)) clipped = true
                for (step in STEPS) {
                    val j = i + step
                    if (j !in 0 until N || visited[j] || step == 1 && x == W - 1 || step == -1 && x == 0) continue
                    val neighbour = depth[j]
                    val limit = if (relief) .003f + min(z,neighbour) * .009f else .009f + min(z,neighbour) * .024f
                    if (neighbour !in .25f..5f || abs(z - neighbour) > limit) continue
                    visited[j] = true
                    queue[count++] = j
                }
            }
            if (clipped || count !in 12..10500 || !relief && count < 16) continue
            // A shallow box can be joined to the support by a 1-2 cm step.
            // Keep its full rim, but only with real foreground edges on 3 sides.
            if (relief && (count > 3200 || !raised(depth,labels,count))) continue
            val shape = fit(depth, count, head, interior) ?: continue
            if (pass == Pass.FRONT && (shape.width > .65f || shape.width/shape.height > 6f)) continue
            detected.add(shape)
            val component = detected.size.toLong()
            for (i in 0 until count) labels[queue[i]] = component
        }
    }

    private fun raised(depth: FloatArray, labels: LongArray, count: Int): Boolean {
        var sides = 0
        for (step in STEPS) {
            var support = 0
            for (k in 0 until count) {
                val i = queue[k]
                val d = depth[i]
                val outer = depth[i+step]
                // A leftover rim around the interior pass is not another object.
                if (labels[i+step] != 0L && abs(outer-d) <= .003f+.009f*d) return false
                if (outer in .25f..5f && outer - d > .005f + .012f*d) support++
            }
            if (support >= 3) sides++
        }
        return sides >= 3
    }

    fun update(depth: FloatArray, head: TransformPose, at: Long, targets: Set<Long> = emptySet(),
        finger: Vec3? = null, wrist: Vec3? = null): BodyFrame {
        require(depth.size == N)
        // Keep nearby lookalikes as exclusion zones during a gap. They can expire
        // as anonymous tracks sooner than the bound face, but are not the target.
        neighbours.keys.retainAll(targets)
        for (id in targets) {
            val seen = tracks[id] ?: continue
            if (id !in neighbours || seen.at == lastUpdate) {
                neighbours[id] = tracks.values.filter { it.at == seen.at && it.pose.id != id &&
                    it.pose.center.distanceTo(seen.pose.center) < .31f &&
                    abs(it.pose.width - seen.pose.width) < seen.pose.width*.35f &&
                    abs(it.pose.height - seen.pose.height) < seen.pose.height*.35f
                }.map { it.pose }
            }
        }
        lastUpdate = at
        tracks.entries.removeAll { (id, seen) ->
            at - seen.at !in 0L..(if (id in targets) RECOVERY_MS else MAX_GAP)
        }
        pending.keys.retainAll(targets)
        pending.keys.retainAll(tracks.keys)
        val detected = mutableListOf<BodyPose>()
        val labels = LongArray(N)
        detect(depth,head,labels,detected,Pass.ISLAND)
        detect(depth,head,labels,detected,Pass.INTERIOR)
        detect(depth,head,labels,detected,Pass.RELIEF)
        detect(depth,head,labels,detected,Pass.FRONT)
        val ids = LongArray(detected.size + 1)
        val selected = mutableMapOf<Long, BodyPose>()
        // A new observation and an existing track must agree on a unique match. Keep unmatched
        // tracks briefly for a blink/occlusion, but do not move points while they are missing.
        val prior = tracks.values.toList()
        val leads = prior.map { if (it.pose.id in targets) it.motion.lead(at-it.at,finger,wrist) else null }
        val costs = Array(detected.size) { i -> FloatArray(prior.size) { j ->
            cost(prior[j], detected[i], at, leads[j])
        } }
        val reserved = BooleanArray(detected.size)
        for ((j, seen) in prior.withIndex()) {
            val id = seen.pose.id
            val lead = leads[j] ?: continue
            val expected = seen.pose.copy(center=seen.pose.center+lead)
            val i = detected.indices.minByOrNull { costs[it][j] }
            val candidate = if (i != null && costs[i][j] < 1f) {
                val score = costs[i][j]
                // Never pick one of two competing boxes, or steal an object that
                // is already a better match to another visible track.
                if (reserved[i] || costs.indices.any { it != i && costs[it][j] < score + .12f } ||
                    prior.indices.any { k ->
                        // A stale, unmatched fragment must not veto a newer observation.
                        val stale = leads[k] == null && seen.at - prior[k].at > 145L
                        k != j && !stale && costs[i][k] < score + .12f
                    }) {
                    pending.remove(id)
                    continue
                }
                reserved[i] = true
                val observed = detected[i]
                val distorted = abs(observed.width-seen.pose.width) > .16f*seen.pose.width ||
                    abs(observed.height-seen.pose.height) > .16f*seen.pose.height
                // An occluding hand often changes the centroid and principal axis.
                // Prefer the actual visible edges at the expected scale, never the
                // unverified prediction. Don't rotate on a distorted silhouette.
                val face = if (distorted) footprint.find(expected,depth,head,at-seen.at)
                    ?.takeIf { it.center.distanceTo(observed.center) < min(.055f,seen.pose.height*.55f) } else null
                stabilize(seen.pose,face ?: if (distorted) seen.pose.copy(center=observed.center) else observed)
            } else {
                // The hand and the box can become a single depth island. Search
                // for this specific face rather than using the merged centroid.
                val face = footprint.find(expected,depth,head,at-seen.at)
                if (face == null || prior.any { it.pose.id != id &&
                    it.pose.center.distanceTo(face.center) < min(.05f, face.height*.48f) }) {
                    pending.remove(id)
                    continue
                }
                stabilize(seen.pose,face)
            }
            if (at - seen.at > 250L) {
                if (neighbours[id].orEmpty().any { it.center.distanceTo(candidate.center) <
                        seen.pose.center.distanceTo(candidate.center) + .015f }) {
                    pending.remove(id)
                    continue
                }
                val before = pending.put(id,Seen(candidate,at))
                if (before == null || at - before.at !in 1L..300L) continue
                val step = candidate.center-before.pose.center
                val consistent = step.dot(before.pose.center-seen.pose.center) > 0f
                val maxStep = if (consistent) min(.12f,.025f + (at-before.at)*.00165f) else .046f
                if (step.length() > maxStep) continue
            }
            pending.remove(id)
            selected[id] = candidate
            tracks[id] = Seen(candidate,at,seen.motion.observed(seen.pose,candidate,at-seen.at,finger,wrist))
            if (i != null && costs[i][j] < 1f) ids[i+1] = id
        }
        for ((i, obj) in detected.withIndex()) {
            if (reserved[i]) continue
            val scores = costs[i]
            val j = scores.indices.minByOrNull { scores[it] }
            val old = if (j != null && scores[j] < 1f && prior[j].pose.id !in targets &&
                scores.indices.none { it != j && scores[it] < scores[j] + .12f } &&
                costs.indices.none { it != i && costs[it][j] < scores[j] + .12f }) prior[j].pose else null
            if (old == null && scores.any { it < 1f }) continue
            val body = if (old == null) obj.copy(id = (at + 1L) * 1024L + i)
                else stabilize(old, obj)
            selected[body.id] = body
            ids[i + 1] = body.id
            tracks[body.id] = Seen(body, at)
        }
        for (i in labels.indices) labels[i] = ids[labels[i].toInt()]
        return BodyFrame(at, selected, head, labels, depth.copyOf())
    }

    private fun cost(old: Seen, body: BodyPose, at: Long, lead: Vec3?): Float {
        val before = old.pose
        val dw = abs(body.width - before.width) / before.width
        val dh = abs(body.height - before.height) / before.height
        val distance = body.center.distanceTo(before.center)
        val gap = at - old.at
        val limit = (.047f + gap * .00115f).coerceIn(.06f, .215f)
        if (lead != null) {
            val recovery = gap > 250L
            val reach = if (recovery) .16f else (.042f + gap*.00205f).coerceIn(.075f,.19f)
            val residual = body.center.distanceTo(before.center+lead)
            val distant = distance > reach
            if (distant && (distance > .35f || residual > min(.105f,.65f*reach) ||
                    max(dw,dh) > .22f || abs(body.z.dot(before.z)) < .87f)) return Float.POSITIVE_INFINITY
            if (abs(body.z.dot(before.z)) < (if (recovery) .85f else .73f) ||
                max(dw,dh) > (if (recovery) .24f else .36f)) return Float.POSITIVE_INFINITY
            // The observed centre may stop or reverse abruptly. Keep an alternate
            // gate at the last measured position, but favour coherent motion.
            val error = min(distance + min(lead.length()*.62f,reach*.40f),residual+.08f*distance)
            return .70f * error / reach + (if (recovery) .9f else .67f) * (dw + dh)
        }
        if (dw > .29f || dh > .31f || distance > limit ||
            abs(body.z.dot(before.z)) < .75f) return Float.POSITIVE_INFINITY
        return .76f * distance / limit + .84f * (dw + dh)
    }

    private fun stabilize(old: BodyPose, observed: BodyPose): BodyPose {
        val shift = old.center.distanceTo(observed.center)
        val center = when {
            shift < .0035f -> old.center
            shift < .012f -> old.center.lerp(observed.center, .48f)
            else -> observed.center
        }
        // Near-square patches do not have a reliable long axis. Translate but don't invent roll.
        val x = if (old.x.dot(observed.x) < 0f) -observed.x else observed.x
        val z = if (old.z.dot(observed.z) < 0f) -observed.z else observed.z
        if (observed.width < 1.30f * observed.height || old.x.dot(x) < .82f ||
            old.x.dot(x) > .999f && old.z.dot(z) > .999f)
            return old.copy(center = center)
        return old.copy(center = center, x = x, y = z.cross(x), z = z)
    }

    /** Principal axes are computed in camera metres, then rotated into the Stage. */
    private fun fit(depth: FloatArray, count: Int, head: TransformPose, interior: Boolean): BodyPose? {
        var x = 0.0; var y = 0.0; var z = 0.0
        var xx = 0.0; var xy = 0.0; var xz = 0.0; var yy = 0.0; var yz = 0.0; var zz = 0.0
        for (k in 0 until count) {
            val i = queue[k]
            val d = depth[i].toDouble()
            val a = d * horizontal[i % W]
            val b = d * vertical[i / W]
            x += a; y += b; z -= d
            xx += a*a; xy += a*b; xz -= a*d; yy += b*b; yz -= b*d; zz += d*d
        }
        x /= count; y /= count; z /= count
        xx = xx/count-x*x; xy = xy/count-x*y; xz = xz/count-x*z
        yy = yy/count-y*y; yz = yz/count-y*z; zz = zz/count-z*z
        fun cov(v: Vec3) = Vec3((xx*v.x+xy*v.y+xz*v.z).toFloat(),
            (xy*v.x+yy*v.y+yz*v.z).toFloat(), (xz*v.x+yz*v.y+zz*v.z).toFloat())
        var first = when (maxOf(xx, yy, zz)) { xx -> Vec3.RIGHT; yy -> Vec3.UP; else -> Vec3.FORWARD }
        repeat(9) { first = cov(first).normalizedOrNull() ?: return null }
        fun other(v: Vec3) = cov(v).let { it - first * it.dot(first) }
        var second = listOf(Vec3.RIGHT, Vec3.UP, Vec3.FORWARD).maxBy { other(it).lengthSquared() }
        repeat(6) { second = other(second).normalizedOrNull() ?: return null }
        val normal = first.cross(second).normalizedOrNull() ?: return null
        second = normal.cross(first)
        // Compensate for the one pixel removed on each side for correspondence only.
        val rim = if (interior) -z.toFloat() * 4f / H else 0f
        val width = sqrt(12f * max(0f, first.dot(cov(first)))) + rim
        val height = sqrt(12f * max(0f, second.dot(cov(second)))) + rim
        if (width !in .038f..2.5f || height !in .022f..2f || width / height > 15f) return null
        if (interior && (width > .95f || width / height > 6f)) return null
        val center = head.localToStage(Vec3(x.toFloat(), y.toFloat(), z.toFloat()))
        return BodyPose(0L, center, head.rotation.rotate(first), head.rotation.rotate(second),
            head.rotation.rotate(normal), width, height)
    }

    companion object {
        private val STILL = FollowMotion()
        private const val W = DepthLens.width
        private const val H = DepthLens.height
        private const val N = W * H
        private const val MAX_GAP = 850L
        const val RECOVERY_MS = 5_000L
        private val STRIDES = intArrayOf(1,W)
        private val STEPS = intArrayOf(-W, -1, 1, W)
    }
}
