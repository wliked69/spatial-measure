package com.example.spatialmeasure.pb459b5eb.domain.model

enum class PermissionState { UNKNOWN, GRANTED, DENIED }
enum class MeasurePermission { LIVE_DEPTH, HAND_TRACKING, EYE_TRACKING }
enum class SurfaceAvailability { WAITING, AVAILABLE, UNAVAILABLE }
enum class TrackingStatus { AIM, TOUCH_LIMITED, GAZE_LIMITED, SPACE_BLOCKED, HAND_BLOCKED, TRACKING_WAIT }
enum class InputSource { RIGHT_CONTROLLER, RIGHT_HAND, HEAD_GAZE }

data class Permissions(
    val space: PermissionState = PermissionState.UNKNOWN,
    val hand: PermissionState = PermissionState.UNKNOWN,
    val eye: PermissionState = PermissionState.UNKNOWN,
)

data class PoseSample(val pose: TransformPose, val atMs: Long) {
    fun fresh(nowMs: Long) = nowMs - atMs in 0..MAX_POSE_AGE_MS &&
        pose.position.isFinite() && pose.rotation.normalizedOrNull() != null

    companion object { const val MAX_POSE_AGE_MS = 120L }
}

data class ControllerButtons(
    val trigger: Boolean = false,
    val a: Boolean = false,
    val x: Boolean = false,
    val atMs: Long = 0,
    val epoch: Long = 0,
)

enum class PinchHand { RIGHT, LEFT }

/** Both hands confirm the right cursor. A missing gesture is not evidence of release. */
data class PinchSample(
    val value: Float?,
    val atMs: Long,
    val epoch: Long,
    val hand: PinchHand,
    val fingerGapM: Float?,
    val rightTip: Vec3?,
    val pinchCenter: Vec3? = null,
    // The left shutter also carries the right cursor. Direct edits need the actual
    // index of the pinching hand, not the shared measurement cursor.
    val ownTip: Vec3? = if (hand == PinchHand.RIGHT) rightTip else null,
)

data class TrackingFrame(
    val permissions: Permissions = Permissions(),
    val active: Boolean = false,
    val epoch: Long = 0,
    val observedAtMs: Long = 0,
    val head: PoseSample? = null,
    val leftController: PoseSample? = null,
    val rightController: PoseSample? = null,
    val leftWrist: PoseSample? = null,
    val rightAim: PoseSample? = null,
    val rightIndexTip: PoseSample? = null,
    val surfaces: SurfaceAvailability = SurfaceAvailability.WAITING,
    val anchors: List<AnchorMeshSnapshot> = emptyList(),
    val handProviderDenied: Boolean = false,
    val gaze: PoseSample? = null,
    val bodies: BodyFrame? = null,
    val depthStartedAt: Long? = null,
)

data class LiveAimSnapshot(
    val epoch: Long,
    val source: InputSource,
    val method: InputMethod,
    val sampledAtMs: Long,
    val ray: Ray3? = null,
    val point: Vec3? = null,
    val hit: SurfaceHit? = null,
    val snapKey: String? = null,
    val duplicate: Boolean = false,
    val closesArea: Boolean = false,
    val link: BodyLink? = null,
    val depthStartedAt: Long? = null,
)
