package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Unscaled Stage-space spans. Decoration changes apparent size, never the measurement. */
class RulerGeometryUseCase {
    enum class Kind { ENDPOINT, EDGE, RING, HALO, UNDERLAY }
    data class Mark(val kind: Kind, val pose: TransformPose, val ink: LineInk?)
    data class Label(val ink: LineInk, val center: Vec3, val scale: Float)
    data class Layout(val marks: List<Mark>, val labels: List<Label>)

    operator fun invoke(frame: MeasureSceneFrame): Layout {
        val head = frame.head?.position ?: return Layout(emptyList(), emptyList())
        val out = ArrayList<Mark>(80)
        val labels = ArrayList<Label>(LineInk.entries.size)
        fun apparent(p: Vec3) = p.distanceTo(head).coerceIn(.5f, 4f)
        fun bar(a: Vec3, b: Vec3, width: Float, kind: Kind, ink: LineInk?) {
            val delta = b - a
            val length = delta.length()
            if (!length.isFinite() || length < .00001f) return
            out += Mark(kind, TransformPose((a + b) * .5f, Quat4.fromTo(Vec3.RIGHT, delta),
                Vec3(length, width, width)), ink)
        }
        fun ring(point: Vec3, radius: Float, ink: LineInk?, fraction: Float = 1f, thickness: Float = .16f) {
            val normal = (head - point).normalizedOrNull() ?: -Vec3.FORWARD
            val right = Vec3.UP.cross(normal).normalizedOrNull() ?: Vec3.RIGHT
            val up = normal.cross(right)
            var last = point + right * radius
            for (i in 1..(16 * fraction).toInt()) {
                val angle = i * (PI.toFloat() / 8f)
                val next = point + (right * cos(angle) + up * sin(angle)) * radius
                bar(last, next, radius * thickness, Kind.RING, ink)
                last = next
            }
        }
        fun dot(point: Vec3, ink: LineInk, focus: Boolean = false, locked: Boolean = false, progress: Float = 0f) {
            val size = apparent(point) * if (focus) .023f else .015f
            val back = head + (point - head) * 1.027f
            out += Mark(Kind.HALO, TransformPose(back, scale = Vec3.ONE * (size * 1.4f)), null)
            out += Mark(Kind.ENDPOINT, TransformPose(point, scale = Vec3.ONE * size), ink)
            if (locked) {
                ring(point, size * .87f, null, thickness = .36f)
                ring(point, size * .87f, ink)
            }
            if (focus) ring(point, size * 1.2f, ink)
            if (progress > 0f) ring(point, size * 1.55f, ink, progress, .2f)
        }
        fun edge(a: Vec3, b: Vec3, ink: LineInk, preview: Boolean = false) {
            val width = apparent((a + b) * .5f) * if (preview) .0027f else .0042f
            // A wider dark stroke behind the same projection preserves contrast on white surfaces.
            bar(head + (a - head) * 1.012f, head + (b - head) * 1.012f, width * 1.86f, Kind.UNDERLAY, null)
            bar(a, b, width, Kind.EDGE, ink)
        }
        fun label(a: Vec3, b: Vec3, ink: LineInk) {
            // Use the midpoint unless another label occupies that sightline. Alternatives
            // are still points ON this same segment, never a detached floating readout.
            var center = a.lerp(b, .5f)
            var best = -1f
            for (ratio in LABEL_FRACTIONS) {
                val p = a.lerp(b, ratio)
                val direction = (p - head).normalizedOrNull() ?: continue
                var space = 4f
                for (other in labels) {
                    val ray = (other.center - head).normalizedOrNull() ?: continue
                    space = minOf(space, (direction - ray).lengthSquared())
                }
                if (space > best) { best = space; center = p }
                if (space > .013f) break
            }
            val depth = center.distanceTo(head).coerceIn(.28f, 10f)
            val scale = depth * .57f * (a.distanceTo(b) * 6f / depth).coerceIn(.58f, 1f)
            labels += Label(ink, center, scale)
        }

        for (line in frame.lines) {
            if (line.epoch != frame.epoch) continue
            edge(line.start, line.end, line.ink)
            val first = frame.handle == Handle(line.ink, true) || frame.secondHandle == Handle(line.ink, true)
            val last = frame.handle == Handle(line.ink, false) || frame.secondHandle == Handle(line.ink, false)
            dot(line.start, line.ink, first, line.startLocked, if (first) frame.lockProgress else 0f)
            dot(line.end, line.ink, last, line.endLocked, if (last) frame.lockProgress else 0f)
            label(line.start, line.end, line.ink)
        }
        for ((color, saved) in frame.completedPaths) {
            if (saved.epoch != frame.epoch || saved.mode != frame.mode || saved.mode == MeasureMode.DISTANCE) continue
            val path = saved.points
            if (path.size < 2) continue
            for ((index, p) in path.withIndex()) {
                dot(p,color,frame.highlightedVertex?.let { it.recordId == saved.id && it.index == index } == true)
                if (index > 0) edge(path[index-1],p,color)
            }
            if (saved.mode == MeasureMode.AREA && path.size >= 3) edge(path.last(),path.first(),color)
            label(path[path.lastIndex-1],path.last(),color)
        }
        val ink = frame.nextInk ?: return Layout(out, labels)
        val points = frame.points
        for ((index, p) in points.withIndex()) {
            dot(p, ink, focus = frame.highlightedVertex?.let { it.recordId == null && it.index == index } == true,
                locked = index == 0 && frame.draftLocked,
                progress = if (index == 0 && frame.handle == null) frame.lockProgress else 0f)
            if (index > 0) edge(points[index - 1], p, ink)
        }
        val aim = frame.aim?.takeIf { it.epoch == frame.epoch && points.size < frame.mode.maxPoints }
        val candidate = aim?.point
        if (candidate != null && frame.handle == null) {
            val size = apparent(candidate)
            if (aim.ray != null && aim.source != InputSource.HEAD_GAZE)
                bar(aim.ray.origin, candidate, .0012f * size, Kind.RING, ink)
            ring(candidate, .013f * size, null)
            ring(candidate, .010f * size, if (frame.gazeOnPoint) ink else null)
            if (frame.gazeOnPoint) {
                out += Mark(Kind.ENDPOINT, TransformPose(candidate, scale = Vec3.ONE * (.006f * size)), ink)
                if (aim.hit != null || aim.snapKey != null) ring(candidate, .017f * size, ink)
            }
        }
        val preview = frame.previewSegment && candidate != null && !aim.duplicate && points.isNotEmpty()
        if (preview) {
            edge(points.last(), requireNotNull(candidate), ink, true)
            if (frame.closePreview) edge(candidate, points.first(), ink, true)
            label(points.last(), candidate, ink)
        } else if (points.size >= 2) {
            if (frame.closeConfirmed) edge(points.last(), points.first(), ink)
            label(points[points.lastIndex - 1], points.last(), ink)
        }
        return Layout(out, labels)
    }

    companion object {
        private val LABEL_FRACTIONS = floatArrayOf(.5f, .30f, .70f, .18f, .82f)
    }
}
