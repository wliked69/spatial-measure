package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*

/** Used by a single worker; geometry is prepared once per changed anchor, not each frame. */
class MeasureAimResolver(
    private val raycaster: SpatialRaycasterUseCase = SpatialRaycasterUseCase(),
    private val snap: EndpointSnapUseCase = EndpointSnapUseCase(),
) {
    private data class Cached(val input: AnchorMeshSnapshot, val result: SpatialRaycasterUseCase.PreparedSurface?)
    private var anchors: List<AnchorMeshSnapshot>? = null
    private var prepared = emptyList<SpatialRaycasterUseCase.PreparedSurface>()
    private var cache = emptyMap<Pair<SurfaceSource, String>, Cached>()

    fun resolve(
        frame: TrackingFrame,
        selection: InputEdgeTriggerUseCase.Selection,
        session: MeasurementSession,
        retainedKey: String?,
    ): LiveAimSnapshot? {
        if (frame.permissions.space != PermissionState.GRANTED || frame.anchors.isEmpty()) clearCache()
        val pose = selection.pose ?: return null
        val source = selection.source ?: return null
        val ray = if (selection.method == InputMethod.RAY) {
            // All three poses are in Stage metres. -Z is an explicit aiming-axis
            // assumption for 6.1.9 controller/hand/HMD poses; verify on target hardware.
            Ray3(pose.pose.position, pose.pose.rotation.rotate(Vec3.FORWARD))
        } else null
        val surfaces = if ((ray != null || session.settings.surfaceSnap) &&
            frame.permissions.space == PermissionState.GRANTED && frame.surfaces == SurfaceAvailability.AVAILABLE)
            prepare(frame.anchors) else emptyList()
        val hit = if (ray != null) raycaster.castPrepared(ray, surfaces)
            else raycaster.nearestSurface(pose.pose.position, surfaces, retainedKey?.removePrefix("surface:"))
        val head = frame.head?.pose?.position
        fun visible(from: Vec3, point: Vec3): Boolean {
            val delta = point - from
            val maximum = delta.length() - OCCLUSION_MARGIN_M
            return maximum < 0.01f || raycaster.castPrepared(Ray3(from, delta), surfaces, maximum, 0.01f) == null
        }
        val raw = if (ray == null) hit?.point ?: pose.pose.position
            else hit?.point?.takeIf { head == null || visible(head, it) }
        val base = LiveAimSnapshot(frame.epoch, source, selection.method, pose.atMs, ray,
            depthStartedAt = frame.depthStartedAt)
        if (raw == null) return base
        val draft = session.draft
        val draftEndpoints = if (draft.epoch == frame.epoch) draft.points.mapIndexed { i, point ->
            EndpointSnapUseCase.Endpoint("draft_$i", point)
        } else emptyList()
        val saved = if (ray != null) session.history.asSequence().filter { it.epoch == frame.epoch }
            .flatMap { entry ->
                entry.points.asSequence().mapIndexed { i, point -> EndpointSnapUseCase.Endpoint("saved_" + entry.id + "_$i", point) }
            }.toList() else emptyList()
        val cursor = if (session.settings.mode == MeasureMode.AREA && draft.epoch == frame.epoch)
            AreaBoundaryUseCase.align(draft.points,raw) else raw
        val snapped = snap(cursor, draftEndpoints, saved, retainedKey,
            closeArea = session.settings.mode == MeasureMode.AREA, enableSnap = ray != null,
            visible = { point -> ray != null && point.distanceTo(ray.origin) in
                SpatialRaycasterUseCase.MIN_HIT_M..SpatialRaycasterUseCase.MAX_HIT_M &&
                visible(ray.origin, point) && (head == null || visible(head, point)) })
        val link = if (hit?.source == SurfaceSource.DEPTH && frame.bodies != null) {
            // A touching fingertip can temporarily hide an edge. Allow a short acquisition
            // window, but never attach a free-space point or guess a missing object's depth.
            frame.bodies.contact(snapped.point)?.attach(snapped.point)
                ?: BodyLink(0L, Vec3.ZERO, frame.bodies.at + 1400L)
        } else null
        return base.copy(point = snapped.point, hit = hit, link = link, snapKey = snapped.key ?:
            hit?.takeIf { ray == null }?.let { "surface:" + it.anchorId },
            duplicate = snapped.duplicate, closesArea = snapped.closesArea)
    }

    private fun clearCache() {
        if (anchors == null) return
        anchors = null
        prepared = emptyList()
        cache = emptyMap()
    }

    private fun prepare(new: List<AnchorMeshSnapshot>): List<SpatialRaycasterUseCase.PreparedSurface> {
        if (new === anchors) return prepared
        cache = new.associate { anchor ->
            val key = anchor.source to anchor.id
            key to (cache[key]?.takeIf { it.input === anchor } ?: Cached(anchor, raycaster.prepare(anchor)))
        }
        anchors = new
        prepared = cache.values.mapNotNull { it.result }
        return prepared
    }

    companion object { private const val OCCLUSION_MARGIN_M = 0.016f }
}
