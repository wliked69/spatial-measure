package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.PanelPlacement
import com.example.spatialmeasure.pb459b5eb.domain.model.Quat4
import com.example.spatialmeasure.pb459b5eb.domain.model.TransformPose
import com.example.spatialmeasure.pb459b5eb.domain.model.Vec3
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

class PanelPoseUseCase {
    data class State(
        val pose: TransformPose,
        val fixedPosition: Vec3?,
        val lastHandTarget: Vec3?,
        val lastHandAtMs: Long?,
        val nowMs: Long,
        val manualPin: Vec3? = null,
    )

    /** Attachment faces outward along local +Z; panel roll remains level relative to Stage. */
    fun facePanelAtHead(position: Vec3, head: Vec3): Quat4 {
        val outward = (head - position).normalizedOrNull() ?: return Quat4.IDENTITY
        val right = Vec3.UP.cross(outward).normalizedOrNull() ?: Vec3.RIGHT
        return Quat4.fromBasis(right, outward.cross(right), outward)
    }

    fun advance(
        previous: State?,
        placement: PanelPlacement,
        head: TransformPose?,
        leftWrist: TransformPose?,
        leftController: TransformPose?,
        nowMs: Long,
    ): State {
        val fixed = previous?.fixedPosition ?: head?.let { h ->
            if (placement == PanelPlacement.FIXED) fixedFromHead(h) else
                h.position.lerp(fixedFromHead(h), .31f)
        }
        val fallback = fixed ?: Vec3(-.14f, 1.38f, -.50f)
        val left = if (placement == PanelPlacement.HAND) leftWrist else null
        val handTarget = if (left != null && head != null) {
            // Anchor the panel itself to the wrist, not a direction projected out from the eyes.
            // Lift the lower edge just clear of the palm. Never clamp reach to a remote shell.
            val towardHead = (head.position - left.position).normalizedOrNull() ?: -Vec3.FORWARD
            val lateral = Vec3.UP.cross(towardHead).normalizedOrNull() ?: Vec3.RIGHT
            val above = towardHead.cross(lateral)
            left.position + above * .062f + towardHead * .022f
        } else null
        // While the hand is absent, hold the last displayed position, not a projected
        // controller or a remote default. A user-dragged pin survives later wrist visits.
        val onHand = handTarget != null
        val starting = previous?.pose
        val offWrist = previous?.lastHandTarget != null
        // Lowering a hand often leaves the last wrist sample below the field of view.
        // Only recover on that transition. Do not chase the head or override a manual pin.
        val pinned = previous?.manualPin ?: if (offWrist && starting != null) {
            val relative = head?.let { starting.position - it.position }
            if (placement == PanelPlacement.HAND && head != null && relative != null &&
                relative.y < -.22f && relative.dot(head.rotation.rotate(Vec3.FORWARD)) < .72f * relative.length())
                head.position.lerp(fixedFromHead(head), .31f)
            else starting.position
        } else fallback
        val dt = (nowMs - (previous?.nowMs ?: nowMs)).coerceIn(0L, 150L)
        val amount = if (starting == null || onHand && !offWrist) 1f
            else 1f - exp(-dt.toFloat() / if (onHand) 34f else DAMPING_MS)
        val position = if (handTarget == null) pinned else starting?.position?.lerp(handTarget, amount) ?: handTarget
        val targetRotation = if (head != null) facePanelAtHead(position, head.position) else starting?.rotation
            ?: facePanelAtHead(position, Vec3(0f, 1.60f, 0f))
        val rotation = if (head == null) targetRotation
            else starting?.rotation?.lerp(targetRotation, amount) ?: targetRotation
        return State(TransformPose(position, rotation), if (head == null) fixed else pinned, handTarget,
            if (onHand) nowMs else null, nowMs, previous?.manualPin)
    }

    /** Delta in the panel's physical local axes, including push/pull towards the viewer. */
    fun drag(state: State, local: Vec3, head: Vec3): State {
        if (state.lastHandTarget != null || !local.isFinite() || local.length() > .35f) return state
        return pin(state, state.pose.position + state.pose.rotation.rotate(local), head)
    }

    fun pin(state: State, destination: Vec3, head: Vec3): State {
        if (!destination.isFinite()) return state
        val offset = destination - head
        val direction = offset.normalizedOrNull() ?: return state
        val p = head + direction * offset.length().coerceIn(.22f, 2.5f)
        return state.copy(pose = TransformPose(p, facePanelAtHead(p, head)), fixedPosition = p, manualPin = p,
            lastHandAtMs = null, lastHandTarget = null)
    }

    private fun headAxes(head: TransformPose): Pair<Vec3, Vec3> {
        val direction = head.rotation.rotate(Vec3.FORWARD)
        val flat = Vec3(direction.x, 0f, direction.z).normalizedOrNull() ?: Vec3.FORWARD
        return flat to (flat.cross(Vec3.UP).normalizedOrNull() ?: Vec3.RIGHT)
    }

    private fun fixedFromHead(head: TransformPose): Vec3 {
        val (forward, right) = headAxes(head)
        val yaw = 14f * (Math.PI / 180).toFloat()
        val pitch = 4f * (Math.PI / 180).toFloat()
        return head.position + (forward * cos(yaw) - right * sin(yaw)) * (1.75f * cos(pitch)) -
            Vec3.UP * (1.75f * sin(pitch))
    }

    companion object { private const val DAMPING_MS = 110f }
}
