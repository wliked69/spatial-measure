package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*

/** All three positions are in the same Stage. Looking forward with the HMD is NOT eye contact. */
class LookAtPointUseCase {
    operator fun invoke(frame: TrackingFrame, point: Vec3?, now: Long): Boolean {
        if (!frame.active || frame.permissions.eye != PermissionState.GRANTED ||
            point == null || !point.isFinite()) return false
        val head = frame.head?.takeIf { it.fresh(now) }?.pose ?: return false
        val gaze = frame.gaze?.takeIf { it.fresh(now) }?.pose ?: return false
        if (head.position.distanceTo(gaze.position) > .20f) return false
        val ray = gaze.rotation.rotate(Vec3.FORWARD).normalizedOrNull() ?: return false
        val delta = point - gaze.position
        val along = delta.dot(ray)
        if (!along.isFinite() || along < .09f) return false
        // About six degrees plus the physical target radius, not a broad head-forward cone.
        val radius = .008f + along * .1051f
        return (delta - ray * along).lengthSquared() <= radius * radius
    }
}
