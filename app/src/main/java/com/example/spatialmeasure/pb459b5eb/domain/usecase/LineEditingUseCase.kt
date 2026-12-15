package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*

/** Only compare points in the same tracking epoch. A grab never moves the far handle. */
class LineEditingUseCase {
    fun closest(lines: List<Span>, cursor: LiveAimSnapshot?): Handle? {
        val p = cursor?.point ?: return null
        return closest(lines, p, cursor.epoch, if (cursor.method == InputMethod.RAY) .06f else .045f)
    }

    fun closest(lines: List<Span>, p: Vec3, epoch: Long, radius: Float): Handle? {
        var best: Handle? = null
        var distance = radius
        for (line in lines) {
            if (line.epoch != epoch) continue
            val a = line.start.distanceTo(p)
            if (a < distance) {
                best = Handle(line.ink, true)
                distance = a
            }
            val b = line.end.distanceTo(p)
            if (b < distance) {
                best = Handle(line.ink, false)
                distance = b
            }
        }
        return best
    }

    /** Only a current eye ray can select a remote handle. Pick the smallest angular
     * miss, then the nearer endpoint when two handles lie along the same ray. */
    fun gaze(lines: List<Span>, frame: TrackingFrame, now: Long): Handle? {
        if (!frame.active || frame.permissions.eye != PermissionState.GRANTED || lines.isEmpty()) return null
        val head = frame.head?.takeIf { it.fresh(now) }?.pose ?: return null
        val eye = frame.gaze?.takeIf { it.fresh(now) }?.pose ?: return null
        if (head.position.distanceTo(eye.position) > .2f) return null
        val ray = eye.rotation.rotate(Vec3.FORWARD)
        var best: Handle? = null
        var bestScore = Float.POSITIVE_INFINITY
        fun test(line: Span, first: Boolean, p: Vec3) {
            val delta = p - eye.position
            val along = ray.dot(delta)
            if (along < .09f) return
            val miss = (delta - ray * along).length()
            if (miss > .008f + along * .059f) return
            val score = miss / along + along * .0005f
            if (score < bestScore) {
                best = Handle(line.ink, first)
                bestScore = score
            }
        }
        for (line in lines) if (line.epoch == frame.epoch) {
            test(line, true, line.start)
            test(line, false, line.end)
        }
        return best
    }

    fun move(line: Span, first: Boolean, point: Vec3, link: BodyLink? = null): Span? =
        line.moving(first, point, link).takeIf { !line.locked(first) && point.isFinite() && it.length >= EndpointSnapUseCase.DUPLICATE_M }
}
