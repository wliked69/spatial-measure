package com.example.spatialmeasure.pb459b5eb.data.repository

import android.content.Context
import android.os.SharedMemory
import android.os.SystemClock
import android.util.Log
import com.example.spatialmeasure.pb459b5eb.domain.model.*
import com.example.spatialmeasure.pb459b5eb.domain.usecase.DepthMeshUseCase
import com.example.spatialmeasure.pb459b5eb.domain.usecase.DepthPoseWindow
import com.example.spatialmeasure.pb459b5eb.domain.usecase.DepthObjectTracker
import com.example.spatialmeasure.pb459b5eb.domain.usecase.FollowCadence
import com.pico.spatial.ml.readback.readbackContentSuspend
import com.pico.spatial.ml.securemr.BaseHandle
import com.pico.spatial.ml.securemr.SpatialMLInstance
import com.pico.spatial.ml.securemr.SpatialMLSession
import com.pico.spatial.ml.securemr.Tensor
import java.nio.ByteOrder
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Single-owner depth pipeline. Only local, short-lived geometry crosses the worker boundary. */
internal class PicoDepthStream(
    private val context: Context,
    private val scope: CoroutineScope,
    private val allowed: () -> Boolean,
    private val onFollowFrame: (Long) -> Unit,
    private val current: () -> TrackingFrame,
) {
    private val poses = DepthPoseWindow()
    private val builder = DepthMeshUseCase()
    private var job: Job? = null
    @Volatile private var generation = 0L
    @Volatile private var latest: Patch? = null
    @Volatile private var targets: Set<Long> = emptySet()
    @Volatile var failed = false
        private set

    class Patch(val epoch: Long, val began: Long, val surfaces: List<AnchorMeshSnapshot>, val bodies: BodyFrame)

    fun head(epoch: Long, pose: PoseSample) = poses.add(epoch, pose)

    fun follow(ids: Set<Long>) {
        if (targets != ids) targets = ids.toSet()
    }

    fun poll(epoch: Long, now: Long): Patch? =
        latest?.takeIf { it.epoch == epoch && now - it.began in 0..DepthMeshUseCase.MAX_AGE_MS &&
            poses.stable(epoch, it.began, now) != null }

    fun start(epoch: Long) {
        if (job != null) return
        val token = ++generation
        failed = false
        job = scope.launch(Dispatchers.IO) {
            try {
                sensorOwner.withLock { runSensor(token, epoch) }
            } catch (e: CancellationException) {
                if (!isActive || token != generation) throw e
                if (token == generation) {
                    latest = null
                    failed = true
                    Log.w(TAG, "Depth request timed out")
                }
            } catch (e: Exception) {
                if (token == generation) {
                    latest = null
                    failed = true
                    Log.w(TAG, "Depth unavailable: " + e.javaClass.simpleName)
                }
            }
        }
    }

    fun stop() {
        generation++
        job?.cancel()
        job = null
        latest = null
        targets = emptySet()
        failed = false
    }

    private fun now() = SystemClock.elapsedRealtime()

    private suspend fun runSensor(token: Long, epoch: Long) {
        suspend fun checkActive() {
            currentCoroutineContext().ensureActive()
            val frame = current()
            if (token != generation || !frame.active || epoch != frame.epoch || !allowed())
                throw CancellationException("Depth disabled")
        }
        suspend fun awaitView() {
            while (true) {
                checkActive()
                val time = now()
                if (poses.stable(epoch, time, time) != null) return
                latest = null
                delay(32)
            }
        }

        val handles = mutableListOf<BaseHandle>()
        try {
            awaitView()
            val instance = SpatialMLInstance.create(context)
            withTimeout(15_000) { while (!instance.ready) { checkActive(); delay(70) } }
            // Never construct the native camera session until tracking and both readback grants are live.
            awaitView()
            val width = DepthMeshUseCase.WIDTH
            val height = DepthMeshUseCase.HEIGHT
            val session = checkNotNull(instance.createSession(SpatialMLSession.InitInfo(
                width, height, 0, 0, 0, SpatialMLSession.ContainerType.DISABLED)))
            handles.add(session)
            val depth = session.newGlobalTensor(Tensor.MultiDimensionalInitInfo(
                Tensor.DataType.FLOAT32, intArrayOf(height, width)))
            handles.add(depth)
            val done = session.newGlobalTensor(Tensor.FloatArrayInitInfo(1))
            handles.add(done)
            val pipeline = session.newPipeline()
            handles.add(pipeline)
            val output = pipeline.newPlaceholderLike(depth)
            val finished = pipeline.newPlaceholderLike(done)
            pipeline.getDepthMap(output)
            pipeline.copy(pipeline.newLocalTensor(floatArrayOf(1f)), finished)
            val bindings = mapOf(output to depth, finished to done)
            val metres = FloatArray(width * height)
            var received = 0
            var meshes = 0
            val tracker = DepthObjectTracker()
            val cadence = FollowCadence()
            var targetFrames = 0
            var matchedFrames = 0
            var missingPose = 0
            var lastHash: Int? = null
            var lastDistinct = Long.MIN_VALUE
            var loggedAt = 0L
            while (true) {
                awaitView()
                // One in-flight request. The completion tensor is reset for each submit;
                // never treat the previous contents of a reused tensor as a new sample.
                SharedMemory.create("ruler_depth_ready", 4).use { memory ->
                    val bytes = memory.mapReadWrite()
                    try { bytes.order(ByteOrder.nativeOrder()).putFloat(0f) }
                    finally { SharedMemory.unmap(bytes) }
                    done.tensorResource = memory
                }
                checkActive()
                val began = now()
                pipeline.submit(bindings, null, null)
                withTimeout(1500) {
                    while (true) {
                        checkActive()
                        val ready = done.readbackContentSuspend().use {
                            it.buffer.order(ByteOrder.nativeOrder()).getFloat(0) >= .5f
                        }
                        if (ready) break
                        delay(9)
                    }
                }
                checkActive()
                depth.readbackContentSuspend().use {
                    val buffer = it.buffer.order(ByteOrder.nativeOrder()).asFloatBuffer()
                    check(buffer.remaining() == metres.size)
                    buffer.get(metres)
                }
                val at = now()
                val frame = current()
                val wanted = targets
                // Faster requests may read the exact same hardware image twice.
                // Do not let a duplicate confirm recovery or cancel the velocity.
                if (wanted.isNotEmpty()) {
                    val hash = metres.contentHashCode()
                    if (lastHash == hash && began-lastDistinct in 0..60) {
                        delay((FollowCadence.FAST_MS - (now()-began)).coerceAtLeast(10L))
                        continue
                    }
                    lastHash = hash
                    lastDistinct = began
                }
                val head = poses.stable(epoch, began, at)
                val gaze = frame.gaze?.takeIf { it.fresh(at) }
                val tip = frame.rightIndexTip?.takeIf { it.fresh(at) }?.pose?.position
                val patch = if (head == null) null else {
                    val focus = gaze?.pose?.rotation?.rotate(Vec3.FORWARD)
                    val finger = tip?.minus(head.position)?.normalizedOrNull()
                    val surfaces = buildList {
                        builder.build(metres, head, focus ?: finger, tip)?.let { add(it) }
                        // Moving an existing endpoint does not require looking at it.
                        if (finger != null && focus != null && finger.dot(focus) < .976f)
                            builder.build(metres, head, finger, tip)?.let { add(it.copy(id = "finger-depth")) }
                    }
                    val wrist = frame.leftWrist?.takeIf { it.fresh(at) }?.pose?.position
                    val bodies = tracker.update(metres, head, began, wanted, tip, wrist)
                    if (poses.stable(epoch, began, now()) != null) Patch(epoch, began, surfaces, bodies) else null
                }
                checkActive()
                latest = patch
                val seen = patch?.bodies?.bodies.orEmpty()
                val period = cadence.period(began,wanted,seen.keys)
                if (wanted.isNotEmpty()) {
                    targetFrames++
                    if (patch == null) missingPose++
                    if (wanted.any { it in seen }) matchedFrames++
                    if (patch != null) scope.launch(Dispatchers.Main.immediate) {
                        if (token == generation && latest === patch) onFollowFrame(epoch)
                    }
                }
                received++
                if (!patch?.surfaces.isNullOrEmpty()) meshes++
                if (at - loggedAt > 4000 || meshes == 1 && patch != null) {
                    Log.i(TAG, "Depth frames=$received localMeshes=$meshes objects=${seen.size} readMs=${at-began}" +
                        " tracked=${wanted.count { it in seen }}/${wanted.size} patch=${patch != null}" +
                        " interval=${period}ms matched=$matchedFrames/$targetFrames noPose=$missingPose")
                    matchedFrames = 0
                    targetFrames = 0
                    missingPose = 0
                    loggedAt = at
                }
                delay((period - (now() - began)).coerceAtLeast(10L))
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                handles.asReversed().forEach { handle ->
                    runCatching { handle.destructor.let { it.clear(); it.destroy() } }
                        .onFailure { Log.w(TAG, "Depth handle cleanup failed") }
                }
            }
        }
    }

    companion object {
        private const val TAG = "SpatialRuler"
        private val sensorOwner = Mutex()
    }
}
