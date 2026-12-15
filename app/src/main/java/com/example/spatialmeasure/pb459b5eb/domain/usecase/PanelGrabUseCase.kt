package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Main-thread hand capture in Stage metres. An AttachmentPanel need not keep delivering
 * pointer moves after the pinch leaves its hit area. Gaze selects once, never steers.
 */
class PanelGrabUseCase {
    data class Target(val epoch: Long, val pose: TransformPose, val width: Float, val bodyHeightDp: Int, val at: Long) {
        // The centered attachment is bodyHeight + gripHeight tall. The icon's center is
        // exactly half the BODY height below that attachment's center, in panel coordinates.
        val up = pose.rotation.rotate(Vec3.UP)
        val right = pose.rotation.rotate(Vec3.RIGHT)
        val normal = pose.rotation.rotate(-Vec3.FORWARD)
        val icon = pose.position - up * (width * bodyHeightDp / 960f)

        fun hit(frame: TrackingFrame, now: Long): Boolean {
            val finger = frame.rightIndexTip?.takeIf { it.fresh(now) }?.pose?.position
            if (finger != null && finger.distanceTo(icon) < width * .19f &&
                (finger - icon).dot(up) < width * .12f) return true
            val eye = frame.gaze?.takeIf { frame.permissions.eye == PermissionState.GRANTED && it.fresh(now) }
            // The hand ray is a fallback for the handle only, never for creating a measurement.
            val ray = (eye ?: frame.rightAim?.takeIf { it.fresh(now) })?.pose ?: return false
            val dir = ray.rotation.rotate(Vec3.FORWARD)
            val cosine = dir.dot(normal)
            if (cosine >= -.2f) return false
            val distance = (icon - ray.position).dot(normal) / cosine
            if (distance !in .02f..3.2f) return false
            val delta = ray.position + dir * distance - icon
            val radius = if (eye == null) width * .15f else max(width * .17f, distance * .089f)
            // Widen into empty space around the icon, never over the row of panel buttons.
            return abs(delta.dot(right)) <= radius && delta.dot(up) in -radius..(width * .12f)
        }
    }

    private data class Grip(
        val hand: PinchHand, val epoch: Long, val origin: Vec3, val start: Vec3, val gain: Float,
        var last: Vec3, var time: Long, var destination: Vec3,
    )
    var target: Target? = null
    private var active: Grip? = null
    private var lastFocus = -1000L
    private var lastRelease = -1000L
    private var pointerAt = -1000L
    private var epoch = -1L
    private val opened = mutableMapOf<PinchHand, Long>()
    private val closed = mutableMapOf<PinchHand, Long>()
    private var finalMove: Vec3? = null
    val held get() = active != null
    fun hot(now: Long) = held || target != null && (now - lastFocus in 0..135 || now - pointerAt in 0..170)
    fun ignoreNative(now: Long) = held || now - lastRelease in 0..140
    fun pointer(now: Long) { pointerAt = now }

    fun reset() {
        active = null
        target = null
        finalMove = null
        opened.clear()
        closed.clear()
        lastRelease = -1000
        pointerAt = -1000
        lastFocus = -1000
    }

    fun update(frame: TrackingFrame, now: Long, visible: Boolean) {
        if (frame.epoch != epoch || !frame.active) { reset(); epoch = frame.epoch }
        val current = active
        if (current != null && (now - current.time > 165 || frame.head?.fresh(now) != true)) end(now)
        if (!visible && !held) {
            target = null
            lastFocus = -1000
            pointerAt = -1000
            return
        }
        val t = target ?: return
        if (t.epoch == frame.epoch && now - t.at in 0..160 && t.hit(frame, now)) lastFocus = now
    }

    private fun end(now: Long) {
        val grip = active ?: return
        finalMove = grip.destination
        lastRelease = now
        active = null
        pointerAt = -1000
        opened.remove(grip.hand)
        closed.remove(grip.hand)
    }

    fun positionForRender(): Vec3? = active?.destination ?: finalMove.also { finalMove = null }

    /** Consume this pinch only when the grip owns it, so it can never also create a point. */
    fun sample(s: PinchSample, frame: TrackingFrame, now: Long, canGrab: Boolean): Boolean {
        if (!frame.active || s.epoch != frame.epoch || now - s.atMs !in 0..120) return false
        val grip = active
        if (grip != null && grip.hand != s.hand) return true
        val center = s.pinchCenter?.takeIf { it.isFinite() }
        // A true release and an occluded hand are different. Never apply open-finger
        // positions to the panel. Allow a short gap for a dropped joint frame.
        val phase = s.gripPhase()
        if (phase == GripPhase.OPEN) {
            if (grip != null) end(now)
            opened[s.hand] = s.atMs
            closed.remove(s.hand)
            return grip != null
        }
        if (grip != null) {
            if (center == null) return true
            val time = s.atMs - grip.time
            if (grip.epoch != frame.epoch || time !in 0..165 || center.distanceTo(grip.last) > .18f) {
                end(now)
                return true
            }
            val goal = grip.origin + (center - grip.start) * grip.gain
            val blend = 1f - exp(-time / 21f)
            if (goal.distanceTo(grip.destination) > .0012f)
                grip.destination = grip.destination.lerp(goal, blend)
            grip.last = center
            grip.time = s.atMs
            return true
        }
        if (phase != GripPhase.CLOSED || center == null) return false
        if (opened.remove(s.hand) != null) closed[s.hand] = s.atMs
        // A real icon press is itself a down edge (e.g. a hand entered the camera
        // already closing). Hover is not a press and cannot take over a held gesture.
        val pressed = now - pointerAt in 0..170
        val began = closed[s.hand]
        if (!canGrab || !pressed && (began == null || s.atMs - began !in 0..145)) return false
        val t = target ?: return false
        val head = frame.head?.takeIf { it.fresh(now) }?.pose ?: return false
        if (t.epoch != frame.epoch || now - t.at !in 0..180 || (!hot(now) && !t.hit(frame, now))) return false
        val gain = if (center.distanceTo(t.icon) < .09f) 1f else
            (head.position.distanceTo(t.icon) / head.position.distanceTo(center).coerceAtLeast(.24f)).coerceIn(1f, 2.8f)
        active = Grip(s.hand, s.epoch, t.pose.position, center, gain, center, s.atMs, t.pose.position)
        pointerAt = -1000
        finalMove = null
        closed.remove(s.hand)
        return true
    }
}
