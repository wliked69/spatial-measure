package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.Vec3
import kotlin.math.abs
import kotlin.math.min

/** Only adjust the incoming vertex, never move the already measured corners.
 * The work plane is in Stage space, including for a vertical or tilted surface. */
internal object AreaBoundaryUseCase {
    fun align(points: List<Vec3>, incoming: Vec3): Vec3 {
        if (points.size < 3 || !incoming.isFinite()) return incoming
        val first = points.first()
        val axis = points.maxBy { (it-first).lengthSquared() } - first
        val span = axis.length()
        val unit = axis.normalizedOrNull() ?: return incoming
        // A nearly straight run is not a reliable plane. Wait for a wider corner.
        val cross = points.maxBy { unit.cross(it-first).lengthSquared() }.let { unit.cross(it-first) }
        if (cross.length() < maxOf(.012f,span*.035f)) return incoming
        val normal = cross.normalizedOrNull() ?: return incoming
        if (points.any { abs((it-first).dot(normal)) > MeasurementCalculatorUseCase.PLANAR_TOLERANCE_M })
            return incoming
        val offset = (incoming-first).dot(normal)
        // Do not flatten a point on an unrelated surface. Leave large errors for
        // the normal planarity check, so a misleading area cannot be saved.
        if (abs(offset) > min(.09f,.035f+span*.20f)) return incoming
        val flat = if (abs(offset) < .0001f) incoming else incoming-normal*offset
        // Returning close to the start closes the contour, not a tiny extra edge.
        // Scale the catch radius down for small details and keep nearby vertices.
        val nearest = points.drop(1).minOf { it.distanceTo(first) }
        val radius = min(.024f,nearest*.25f).coerceAtLeast(EndpointSnapUseCase.DUPLICATE_M)
        return if (flat.distanceTo(first) < radius) first else flat
    }
}
