package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.ControllerButtons
import com.example.spatialmeasure.pb459b5eb.domain.model.InputMethod
import com.example.spatialmeasure.pb459b5eb.domain.model.InputSource
import com.example.spatialmeasure.pb459b5eb.domain.model.PermissionState
import com.example.spatialmeasure.pb459b5eb.domain.model.PinchHand
import com.example.spatialmeasure.pb459b5eb.domain.model.PinchSample
import com.example.spatialmeasure.pb459b5eb.domain.model.PoseSample
import com.example.spatialmeasure.pb459b5eb.domain.model.SurfaceAvailability
import com.example.spatialmeasure.pb459b5eb.domain.model.TrackingFrame
import com.example.spatialmeasure.pb459b5eb.domain.model.TrackingStatus
import com.example.spatialmeasure.pb459b5eb.domain.model.Vec3

class InputEdgeTriggerUseCase {
    enum class Edge { ADD, UNDO }
    data class Selection(
        val status: TrackingStatus,
        val method: InputMethod,
        val source: InputSource? = null,
        val pose: PoseSample? = null,
        val canUseTouch: Boolean = false,
        val canUseGaze: Boolean = false,
    )

    private var previousButtons = ControllerButtons()
    private val pinches = PinchHand.entries.associateWith { PinchGate() }
    private var lastPinchAt: Long? = null
    private var lastHand: PinchHand? = null
    private var inputEpoch: Long? = null

    fun buttonEdges(value: ControllerButtons): Set<Edge> {
        resetForEpoch(value.epoch)
        if (value.atMs < previousButtons.atMs) return emptySet()
        val edges = buildSet {
            if (value.trigger && !previousButtons.trigger || value.a && !previousButtons.a) add(Edge.ADD)
            if (value.x && !previousButtons.x) add(Edge.UNDO)
        }
        previousButtons = value
        return edges
    }

    data class PinchEdge(val rightTip: Vec3?, val ownTip: Vec3? = rightTip)
    enum class Phase { HELD, RELEASED, LOST }

    fun phase(hand: PinchHand, now: Long): Phase = pinches.getValue(hand).phase(now)

    fun pinchEdge(value: PinchSample, eligible: Boolean = true, path: Boolean = false): PinchEdge? {
        resetForEpoch(value.epoch)
        val edge = pinches.getValue(value.hand).update(value,path) ?: return null
        // Latch even an ineligible pinch: holding a UI click outside the panel is not a mark.
        val cooldown = if (path && value.hand == lastHand) 95L else COOLDOWN_MS
        if (!eligible || lastPinchAt?.let { value.atMs - it < cooldown } == true) return null
        lastPinchAt = value.atMs
        lastHand = value.hand
        return edge
    }

    private class PinchGate {
        private var armed = false
        private var held = false
        fun phase(now: Long): Phase = when {
            lastAt?.let { now - it in 0..PoseSample.MAX_POSE_AGE_MS } != true -> Phase.LOST
            held -> Phase.HELD
            armed -> Phase.RELEASED
            else -> Phase.LOST
        }
        private var lastAt: Long? = null
        private var closingAt: Long? = null
        private var openAt = 0L
        private var openTip: Vec3? = null
        private var openOwnTip: Vec3? = null

        fun reset() {
            armed = false
            held = false
            lastAt = null
            closingAt = null
            openTip = null
            openOwnTip = null
        }

        fun update(sample: PinchSample, path: Boolean): PinchEdge? {
            val at = sample.atMs
            val previous = lastAt
            if (previous != null && at < previous) return null
            if (previous != null && at - previous > PoseSample.MAX_POSE_AGE_MS) reset()
            val strength = sample.value
            val gap = sample.fingerGapM
            if (strength != null && strength !in 0f..1f) return null
            if (gap != null && gap !in .001f.. .24f) return null
            if (strength == null && gap == null) {
                reset()
                return null
            }
            lastAt = at
            // Firmware may omit HandPinch between gestures. Only actual joint separation
            // or a released SDK gesture can re-arm the hand, never a missing tracking frame.
            // A low or delayed SDK score must not continuously re-arm a real
            // thumb/index contact. Require sustained joints when the SDK disagrees.
            val contact = gap != null && gap <= if (path) .025f else .022f
            val open = gap != null && gap >= WIDE_OPEN_M ||
                !contact && (if (strength != null) strength < PINCH_RESET else gap!! >= OPEN_M)
            if (open) {
                armed = true
                held = false
                closingAt = null
                openAt = at
                openTip = sample.rightTip
                openOwnTip = sample.ownTip
                return null
            }
            if (!armed) return null
            val enter = if (path) .70f else PINCH_ENTER
            if (strength != null && strength >= enter) {
                closingAt = null
            } else {
                if (!contact) {
                    closingAt = null
                    return null
                }
                // A single noisy skeleton frame cannot click.
                val start = closingAt ?: at.also { closingAt = it }
                if (at - start < (if (path) 20L else JOINT_HOLD_MS)) return null
            }
            armed = false
            held = true
            val tip = sample.rightTip?.takeIf { it.isFinite() }
            // With one hand, lock the cursor just before the fingertip bends. A left-hand
            // shutter samples the right index from this very frame, without any offset.
            val before = openTip?.takeIf {
                sample.hand == PinchHand.RIGHT && tip != null && at - openAt <= PoseSample.MAX_POSE_AGE_MS &&
                    it.distanceTo(tip) <= MAX_BEND_M
            }
            val own = sample.ownTip?.takeIf { it.isFinite() }
            val touch = openOwnTip?.takeIf { own != null && at-openAt in 0..PoseSample.MAX_POSE_AGE_MS &&
                it.distanceTo(own) <= .075f }
            return PinchEdge(before ?: tip,touch ?: own)
        }
    }

    private fun resetForEpoch(epoch: Long) {
        if (inputEpoch == epoch) return
        inputEpoch = epoch
        previousButtons = ControllerButtons()
        pinches.values.forEach { it.reset() }
        lastPinchAt = null
        lastHand = null
    }

    fun select(frame: TrackingFrame, requested: InputMethod, preferGaze: Boolean, nowMs: Long): Selection {
        fun PoseSample?.fresh() = this?.takeIf { it.fresh(nowMs) }
        val head = frame.head.fresh()
        if (!frame.active || head == null) return Selection(TrackingStatus.TRACKING_WAIT, requested)
        val handAvailable = frame.permissions.hand == PermissionState.GRANTED && !frame.handProviderDenied
        // A connected idle controller must not replace the fingertip during occlusion.
        val controller = frame.rightController.fresh().takeUnless { handAvailable }
        val handTouch = frame.rightIndexTip.fresh().takeIf { handAvailable }
        val handAim = frame.rightAim.fresh().takeIf { handAvailable }
        val space = frame.permissions.space
        val rayReady = space == PermissionState.GRANTED && frame.surfaces == SurfaceAvailability.AVAILABLE
        val canTouch = controller != null || handTouch != null
        val canGaze = rayReady
        fun touch(status: TrackingStatus) = Selection(status, InputMethod.TOUCH,
            if (handTouch != null) InputSource.RIGHT_HAND else InputSource.RIGHT_CONTROLLER,
            handTouch ?: controller, canTouch, canGaze)
        if (requested == InputMethod.TOUCH) {
            return when {
                canTouch -> touch(if (rayReady) TrackingStatus.AIM else TrackingStatus.TOUCH_LIMITED)
                frame.permissions.hand == PermissionState.DENIED || frame.handProviderDenied ->
                    Selection(TrackingStatus.HAND_BLOCKED, requested, canUseGaze = canGaze)
                else -> Selection(TrackingStatus.TRACKING_WAIT, requested, canUseGaze = canGaze)
            }
        }
        if (space == PermissionState.DENIED) return Selection(TrackingStatus.SPACE_BLOCKED, requested, canUseTouch = canTouch)
        // A missing depth frame must not silently put a remote target on the user's finger.
        if (!rayReady) return Selection(TrackingStatus.TRACKING_WAIT, requested, canUseTouch = canTouch)
        if (handAim != null) return Selection(TrackingStatus.AIM, requested, InputSource.RIGHT_HAND, handAim, canTouch, canGaze)
        if (controller != null) return Selection(TrackingStatus.AIM, requested, InputSource.RIGHT_CONTROLLER, controller, canTouch, canGaze)
        if (!preferGaze && (frame.permissions.hand == PermissionState.DENIED || frame.handProviderDenied)) {
            return Selection(TrackingStatus.HAND_BLOCKED, requested, canUseTouch = canTouch, canUseGaze = true)
        }
        return Selection(TrackingStatus.GAZE_LIMITED, requested, InputSource.HEAD_GAZE, head, canTouch, true)
    }

    companion object {
        const val PINCH_ENTER = 0.85f
        const val PINCH_RESET = 0.50f
        const val COOLDOWN_MS = 180L
        private const val OPEN_M = .036f
        private const val JOINT_HOLD_MS = 32L
        private const val MAX_BEND_M = .055f
    }
}
