package com.example.spatialmeasure.pb459b5eb.data.repository

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import com.example.spatialmeasure.pb459b5eb.domain.model.*
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.controller.ControllerTrackingProvider
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandPinch
import com.pico.spatial.tracking.hand.HandPose
import com.pico.spatial.tracking.hand.HandTrackingProvider
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import com.pico.spatial.tracking.eye.EyeTrackingProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/** start/pause/stop/refresh/close are called by the Stage owner on Main. SDK callbacks
 * never touch UI or ECS. A cycle token prevents late callbacks repopulating a paused Stage. */
class PicoSpatialTrackingRepository(
    context: Context,
    private val permissionNotifications: Flow<Permissions>,
) : SpatialTrackingRepository {
    private val app = context.applicationContext
    // Some firmware exposes only the provider's permission gate for hand tracking.
    private val hasHandPermission = try {
        app.packageManager.getPermissionInfo(HAND_TRACKING, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val live = MutableStateFlow(TrackingFrame())
    override val frames = live.asStateFlow()
    private val buttonEvents = MutableSharedFlow<ControllerButtons>(extraBufferCapacity = 64)
    override val buttons = buttonEvents.asSharedFlow()
    private val pinchEvents = MutableSharedFlow<PinchSample>(extraBufferCapacity = 64)
    override val pinches = pinchEvents.asSharedFlow()
    private val controller by lazy { ControllerTrackingProvider() }
    private val hand by lazy { HandTrackingProvider() }
    private val hmd by lazy { HMDTrackingProvider() }
    private var loop: Job? = null
    private var permissionObserver: Job? = null
    private var closed = false
    @Volatile private var cycle = 0L
    @Volatile private var seenTipCycle = -1L
    @Volatile private var seenLeftCycle = -1L
    private var handStatus: DataProvider.SupportState? = null
    private var sensorEpoch: Long? = null
    private var depthEnabled = false
    private val depth = PicoDepthStream(app, scope, ::depthAllowed, ::pushFollowFrame) { live.value }
    private var eyeStatus: DataProvider.SupportState? = null
    @Volatile private var lastEyeTime = Long.MIN_VALUE
    @Volatile private var seenEyeCycle = -1L
    private val eyeBinding = lazy {
        ProviderBinding(EyeTrackingProvider(), "eye") { ownCycle, data ->
            val frame = live.value
            if (!frame.active || cycle != ownCycle || frame.permissions.eye != PermissionState.GRANTED)
                return@ProviderBinding
            val at = now()
            // UTC in the SDK contract. Some firmware delivers a monotonic source stamp:
            // never refresh duplicates; age known UTC samples before crossing into elapsed time.
            val stamp = data.timestamp
            if (stamp <= 0L || stamp <= lastEyeTime) return@ProviderBinding
            lastEyeTime = stamp
            val age = if (stamp in 1_000_000_000_000L..9_999_999_999_999L)
                System.currentTimeMillis() - stamp else 0L
            val gaze = if (age in -45..PoseSample.MAX_POSE_AGE_MS)
                sample(data.eyePose.position, data.eyePose.rotation, at - age.coerceAtLeast(0L)) else null
            publish(ownCycle) {
                if (it.epoch != frame.epoch || it.permissions.eye != PermissionState.GRANTED) it
                else it.copy(gaze = gaze, observedAtMs = maxOf(at, it.observedAtMs))
            }
            if (gaze != null && seenEyeCycle != ownCycle) {
                seenEyeCycle = ownCycle
                Log.i(TAG, "Eye tracking active")
            }
        }
    }

    private val headBinding by lazy {
        ProviderBinding(hmd, "head") { ownCycle, data ->
            publishHead(ownCycle, sample(data.hmdPose.position, data.hmdPose.rotation, now()))
        }
    }
    private val controllerBinding by lazy {
        ProviderBinding(controller, "controller", onStart = { ownCycle -> addButtonListener(ownCycle) }) { ownCycle, data ->
            val at = now()
            publish(ownCycle) { frame ->
                frame.copy(leftController = data.left?.let { sample(it.position, it.rotation, at) },
                    rightController = data.right?.let { sample(it.position, it.rotation, at) }, observedAtMs = at)
            }
        }
    }
    private val handBinding by lazy {
        ProviderBinding(hand, "hand") { ownCycle, data ->
            val frame = live.value
            if (ownCycle != cycle || !frame.active || handPermission() != PermissionState.GRANTED) return@ProviderBinding
            val at = now()
            fun HandPose?.joint(name: HandJoint.Index) = this?.handJoints?.firstOrNull { it.index == name }
                ?.position?.vec()?.takeIf { it.isFinite() && it != Vec3.ZERO }
            // A partially occluded wrist does not mean that the left hand has gone away.
            val wrist = data.left.joint(HandJoint.Index.WRIST)
            val left = wrist ?: data.left.joint(HandJoint.Index.PALM)
                ?: data.left.joint(HandJoint.Index.MIDDLE_METACARPAL)
            val tip = data.right.joint(HandJoint.Index.INDEX_TIP)
            val aim = data.rightAim?.takeIf { it.isReady }?.aimPose?.let { sample(it.position, it.rotation, at) }
            // Both joints are already in Stage metres. Direct touch needs position only.
            val result = publish(ownCycle) {
                if (it.epoch != frame.epoch) it else it.copy(
                    // Bridge a missing packet without refreshing its original timestamp.
                    leftWrist = left?.let { p -> PoseSample(TransformPose(p), at) }
                        ?: it.leftWrist?.takeIf { sample -> sample.fresh(at) },
                    rightIndexTip = tip?.let { p -> PoseSample(TransformPose(p), at) },
                    rightAim = aim, observedAtMs = maxOf(at, it.observedAtMs))
            }
            if (!result || frame.epoch != live.value.epoch) return@ProviderBinding
            if (left != null && seenLeftCycle != ownCycle) {
                seenLeftCycle = ownCycle
                Log.i(TAG, "Left hand tracking active; wrist=${wrist != null}")
            }
            if (tip != null && seenTipCycle != ownCycle) {
                seenTipCycle = ownCycle
                Log.i(TAG, "Right index tracking active")
            }
            fun emit(side: PinchHand, pinch: HandPinch?, pose: HandPose?, index: Vec3?) {
                val thumb = pose.joint(HandJoint.Index.THUMB_TIP)
                val gap = thumb?.let { index?.distanceTo(it) }
                val ready = pinch?.takeIf { it.isReady }
                val center = if (index != null && thumb != null) index.lerp(thumb, .5f)
                    else ready?.pinchPose?.position?.vec()?.takeIf { it.isFinite() && it != Vec3.ZERO }
                        ?: index?.takeIf { ready != null }
                pinchEvents.tryEmit(PinchSample(ready?.pinchValue, at, frame.epoch,
                    side, gap, tip, center, index))
            }
            emit(PinchHand.RIGHT, data.rightPinch, data.right, tip)
            emit(PinchHand.LEFT, data.leftPinch, data.left, data.left.joint(HandJoint.Index.INDEX_TIP))
        }
    }

    override fun start() {
        if (closed || live.value.active) return
        cycle++
        live.value = TrackingFrame(permissions = permissions(), active = true, epoch = live.value.epoch + 1, observedAtMs = now())
        loop = scope.launch {
            while (isActive) {
                tick()
                delay(50L)
            }
        }
        permissionObserver = scope.launch { permissionNotifications.collect { tick() } }
    }

    // The 50 ms permission/provider tick is not the rendering clock. Publish a
    // fresh matched frame immediately on Main, rechecking epoch and head motion.
    private fun pushFollowFrame(epoch: Long) {
        if (!depthEnabled || sensorEpoch != epoch || !depthAllowed()) return
        val at = now()
        val patch = depth.poll(epoch,at) ?: return
        live.update { current ->
            if (!current.active || current.epoch != epoch || current.permissions.space != PermissionState.GRANTED ||
                current.permissions.eye != PermissionState.GRANTED || (current.depthStartedAt ?: -1L) >= patch.began)
                current
            else current.copy(observedAtMs = maxOf(current.observedAtMs,at), bodies = patch.bodies,
                anchors = patch.surfaces, depthStartedAt = patch.began,
                surfaces = if (patch.surfaces.isEmpty()) SurfaceAvailability.WAITING else SurfaceAvailability.AVAILABLE)
        }
    }

    private fun tick() {
        val before = live.value
        if (!before.active) return
        val at = now()
        val grants = permissions()
        val hmdSupported = headBinding.sync(cycle, true)
        val handSupported = handBinding.sync(cycle, grants.hand != PermissionState.DENIED)
        if (handSupported != handStatus) {
            handStatus = handSupported
            Log.i(TAG, "Hand provider: $handSupported, permission=${grants.hand}")
        }
        // Keep the old hardware fallback only for denied hand access. No controller
        // dependency for startup, pointing, selection or undo in a hand session.
        val controllerSupported = controllerBinding.sync(cycle,
            handSupported == DataProvider.SupportState.WITHOUT_PERMISSION)
        val eyeSupported = if (grants.eye == PermissionState.GRANTED)
            eyeBinding.value.sync(cycle, true)
        else {
            if (eyeBinding.isInitialized()) eyeBinding.value.stop()
            DataProvider.SupportState.WITHOUT_PERMISSION
        }
        if (eyeStatus != eyeSupported) {
            eyeStatus = eyeSupported
            Log.i(TAG, "Eye provider: $eyeSupported, permission=${grants.eye}")
        }
        val enabled = depthEnabled && grants.space == PermissionState.GRANTED &&
            hmdSupported == DataProvider.SupportState.SUPPORTED && eyeSupported == DataProvider.SupportState.SUPPORTED
        if (!enabled || sensorEpoch != before.epoch) stopSensing()
        if (enabled && sensorEpoch == null) {
            sensorEpoch = before.epoch
            depth.start(before.epoch)
        }
        val sample = if (enabled) depth.poll(before.epoch, at) else null
        live.update { current ->
            if (!current.active) current else {
                val patch = sample?.takeIf { it.epoch == current.epoch }
                current.copy(
                    permissions = grants,
                    observedAtMs = maxOf(current.observedAtMs, at),
                    gaze = current.gaze?.takeIf { eyeSupported == DataProvider.SupportState.SUPPORTED && it.fresh(at) },
                    anchors = patch?.surfaces.orEmpty(),
                    depthStartedAt = patch?.began, bodies = patch?.bodies,
                    surfaces = when {
                        !patch?.surfaces.isNullOrEmpty() -> SurfaceAvailability.AVAILABLE
                        !enabled || depth.failed -> SurfaceAvailability.UNAVAILABLE
                        else -> SurfaceAvailability.WAITING
                    },
                    leftController = current.leftController.takeIf { controllerSupported == DataProvider.SupportState.SUPPORTED },
                    rightController = current.rightController.takeIf { controllerSupported == DataProvider.SupportState.SUPPORTED },
                    leftWrist = current.leftWrist.takeIf { handSupported == DataProvider.SupportState.SUPPORTED },
                    rightAim = current.rightAim.takeIf { handSupported == DataProvider.SupportState.SUPPORTED },
                    rightIndexTip = current.rightIndexTip.takeIf { handSupported == DataProvider.SupportState.SUPPORTED },
                    handProviderDenied = handSupported == DataProvider.SupportState.WITHOUT_PERMISSION,
                )
            }
        }
    }

    private fun addButtonListener(ownCycle: Long): () -> Unit {
        val listener = ControllerTrackingProvider.ControllerActionListener { data ->
            val frame = live.value
            if (ownCycle == cycle && frame.active) {
                buttonEvents.tryEmit(ControllerButtons(data.right.triggerPressed, data.right.aButtonPressed,
                    data.left.xButtonPressed, now(), frame.epoch))
            }
        }
        controller.addControllerActionListener(listener)
        return { controller.removeControllerActionListener(listener) }
    }

    private fun publishHead(ownCycle: Long, head: PoseSample?) {
        // Leave invalid samples to age out; the first valid sample following a gap
        // breaks continuity. Also reject jumps that are implausible head motion.
        if (head == null) return
        publish(ownCycle) { frame ->
            val prior = frame.head
            if (prior != null && head.atMs < prior.atMs) return@publish frame
            val discontinuity = prior != null && (
                head.atMs - prior.atMs > PoseSample.MAX_POSE_AGE_MS ||
                    prior.pose.position.distanceTo(head.pose.position) > 0.35f ||
                    abs(prior.pose.rotation.dot(head.pose.rotation)) < 0.79f
                )
            if (discontinuity) {
                frame.copy(epoch = frame.epoch + 1, observedAtMs = head.atMs, head = head,
                    leftController = null, rightController = null, leftWrist = null, rightAim = null,
                    rightIndexTip = null, gaze = null, anchors = emptyList(), depthStartedAt = null, bodies = null,
                    surfaces = SurfaceAvailability.WAITING)
            } else frame.copy(head = head, observedAtMs = maxOf(frame.observedAtMs, head.atMs))
        }
        val frame = live.value
        if (ownCycle == cycle && frame.active && frame.head === head) depth.head(frame.epoch, head)
    }

    private inline fun publish(ownCycle: Long, change: (TrackingFrame) -> TrackingFrame): Boolean {
        live.update { if (ownCycle == cycle && it.active) change(it) else it }
        return ownCycle == cycle && live.value.active
    }

    override fun setFollowTargets(ids: Set<Long>) = depth.follow(ids)

    override fun setDepthEnabled(enabled: Boolean) {
        if (depthEnabled == enabled) return
        depthEnabled = enabled
        if (!enabled) stopSensing()
        if (live.value.active) tick()
    }

    override fun refresh() {
        if (!live.value.active) return
        stopSensing()
        tick()
    }

    override fun pause() = stop()
    override fun stop() {
        if (!live.value.active) return
        cycle++
        handStatus = null
        live.value = TrackingFrame(permissions = permissions(), epoch = live.value.epoch, observedAtMs = now())
        loop?.cancel(); loop = null
        permissionObserver?.cancel(); permissionObserver = null
        stopSensing()
        if (eyeBinding.isInitialized()) eyeBinding.value.stop()
        eyeStatus = null
        lastEyeTime = Long.MIN_VALUE
        controllerBinding.stop(); handBinding.stop(); headBinding.stop()
    }

    override fun close() {
        if (closed) return
        stop()
        closed = true
        scope.cancel()
    }

    private fun stopSensing() {
        if (sensorEpoch != null) depth.stop()
        sensorEpoch = null
    }

    private fun now() = SystemClock.elapsedRealtime()
    private fun depthAllowed() = granted(SPATIAL_DATA) && granted(android.Manifest.permission.CAMERA)
    private fun handPermission() = if (hasHandPermission) granted(HAND_TRACKING).permission()
        else when (guardedSdk("hand support", DataProvider.SupportState.UNKNOWN) { hand.supportState }) {
            DataProvider.SupportState.SUPPORTED -> PermissionState.GRANTED
            DataProvider.SupportState.WITHOUT_PERMISSION -> PermissionState.DENIED
            else -> PermissionState.UNKNOWN
        }
    private fun permissions() = Permissions(depthAllowed().permission(), handPermission(), granted(EYE_TRACKING).permission())
    private fun granted(name: String) = app.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
    private fun Boolean.permission() = if (this) PermissionState.GRANTED else PermissionState.DENIED

    private class ProviderBinding<T>(
        private val provider: DataProvider<T>,
        private val name: String,
        private val onStart: (Long) -> (() -> Unit)? = { null },
        private val receive: (Long, T) -> Unit,
    ) {
        private var listener: DataProvider.DataListener<T>? = null
        private var unsubscribeAction: (() -> Unit)? = null

        fun sync(cycle: Long, allowed: Boolean): DataProvider.SupportState {
            val support = if (allowed) guardedSdk("$name support", DataProvider.SupportState.UNKNOWN) { provider.supportState }
                else DataProvider.SupportState.WITHOUT_PERMISSION
            if (support != DataProvider.SupportState.SUPPORTED) stop()
            else if (listener == null) {
                val callback = DataProvider.DataListener<T> { data -> receive(cycle, data) }
                listener = callback
                val started = guardedSdk("$name start", false) {
                    provider.addListener(callback)
                    unsubscribeAction = onStart(cycle)
                    provider.start()
                    true
                }
                if (!started) {
                    stop()
                    return DataProvider.SupportState.UNKNOWN
                }
            }
            return support
        }

        fun stop() {
            val callback = listener ?: return
            listener = null
            unsubscribeAction?.let { guardedSdk("$name remove action", Unit, it) }
            unsubscribeAction = null
            guardedSdk("$name remove listener", Unit) { provider.removeListener(callback) }
            guardedSdk("$name stop", Unit) { provider.stop() }
        }
    }

    companion object {
        private const val TAG = "SpatialRuler"
        private const val EYE_TRACKING = "com.picovr.permission.EYE_TRACKING"
        private const val SPATIAL_DATA = "com.picovr.permission.SPATIAL_DATA"
        private const val HAND_TRACKING = "com.picovr.permission.HAND_TRACKING"
    }
}

private fun Vector3.vec() = Vec3(x, y, z)
private fun Quat.quat() = Quat4(x, y, z, w)
private fun sample(position: Vector3, rotation: Quat, at: Long): PoseSample? {
    val p = position.vec().takeIf { it.isFinite() } ?: return null
    val q = rotation.quat().normalizedOrNull() ?: return null
    return PoseSample(TransformPose(p, q), at)
}
