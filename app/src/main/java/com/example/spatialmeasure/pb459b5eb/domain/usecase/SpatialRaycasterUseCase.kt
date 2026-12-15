package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.AnchorMeshSnapshot
import com.example.spatialmeasure.pb459b5eb.domain.model.Ray3
import com.example.spatialmeasure.pb459b5eb.domain.model.SurfaceHit
import com.example.spatialmeasure.pb459b5eb.domain.model.SurfaceSource
import com.example.spatialmeasure.pb459b5eb.domain.model.Vec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class SpatialRaycasterUseCase {
    class PreparedSurface internal constructor(
        internal val source: SurfaceSource,
        internal val id: String,
        internal val bounds: Bounds,
        internal val triangles: List<Triangle>,
    )
    internal data class Triangle(val a: Vec3, val u: Vec3, val v: Vec3, val normal: Vec3, val label: String?)
    internal data class Bounds(val min: Vec3, val max: Vec3) {
        fun hit(ray: Ray3, minimum: Float, maximum: Float): Boolean {
            var low = minimum
            var high = maximum
            fun axis(origin: Float, dir: Float, start: Float, end: Float): Boolean {
                if (dir == 0f) return origin >= start && origin <= end
                val a = (start - origin) / dir
                val b = (end - origin) / dir
                low = max(low, min(a, b))
                high = min(high, max(a, b))
                return low <= high
            }
            return axis(ray.origin.x, ray.direction.x, min.x, max.x) &&
                axis(ray.origin.y, ray.direction.y, min.y, max.y) &&
                axis(ray.origin.z, ray.direction.z, min.z, max.z)
        }
    }

    fun prepare(anchor: AnchorMeshSnapshot): PreparedSurface? {
        val pose = anchor.pose
        if (!pose.position.isFinite() || !pose.scale.isFinite() || pose.rotation.normalizedOrNull() == null) return null
        val world = anchor.vertices.map(pose::localToStage)
        var loX = Float.POSITIVE_INFINITY; var loY = loX; var loZ = loX
        var hiX = Float.NEGATIVE_INFINITY; var hiY = hiX; var hiZ = hiX
        fun include(p: Vec3) {
            loX = min(loX, p.x); loY = min(loY, p.y); loZ = min(loZ, p.z)
            hiX = max(hiX, p.x); hiY = max(hiY, p.y); hiZ = max(hiZ, p.z)
        }
        val triangles = buildList {
            for (i in 0 until anchor.indices.size - 2 step 3) {
                val ia = anchor.indices[i]
                val ib = anchor.indices[i + 1]
                val ic = anchor.indices[i + 2]
                val a = world.getOrNull(ia) ?: continue
                val b = world.getOrNull(ib) ?: continue
                val c = world.getOrNull(ic) ?: continue
                if (!a.isFinite() || !b.isFinite() || !c.isFinite()) continue
                val u = b - a
                val v = c - a
                val n = u.cross(v).normalizedOrNull() ?: continue
                include(a); include(b); include(c)
                val la = anchor.vertexSemantics.getOrNull(ia)
                val lb = anchor.vertexSemantics.getOrNull(ib)
                val lc = anchor.vertexSemantics.getOrNull(ic)
                val label = anchor.semanticLabel ?: when {
                    la != null && (la == lb || la == lc) -> la
                    lb != null && lb == lc -> lb
                    la != null && lb == null && lc == null -> la
                    lb != null && la == null && lc == null -> lb
                    lc != null && la == null && lb == null -> lc
                    else -> null
                }
                add(Triangle(a, u, v, n, label))
            }
        }
        if (triangles.isEmpty()) return null
        return PreparedSurface(anchor.source, anchor.id, Bounds(Vec3(loX, loY, loZ), Vec3(hiX, hiY, hiZ)), triangles)
    }

    operator fun invoke(ray: Ray3, anchors: List<AnchorMeshSnapshot>) =
        castPrepared(ray, anchors.mapNotNull(::prepare))

    fun castPrepared(
        ray: Ray3,
        surfaces: List<PreparedSurface>,
        maxDistance: Float = MAX_HIT_M,
        minDistance: Float = MIN_HIT_M,
    ): SurfaceHit? {
        if (!ray.origin.isFinite() || !minDistance.isFinite() || !maxDistance.isFinite() ||
            minDistance < 0f || maxDistance < minDistance
        ) return null
        val dir = ray.direction.normalizedOrNull() ?: return null
        val unitRay = Ray3(ray.origin, dir)
        var nearest = maxDistance
        var result: SurfaceHit? = null
        for (surface in surfaces) {
            if (!surface.bounds.hit(unitRay, minDistance, nearest)) continue
            for (triangle in surface.triangles) {
                // Inner loop runs over room meshes for every ray. Avoid allocating a Vec3 per triangle.
                val e1 = triangle.u
                val e2 = triangle.v
                val px = dir.y * e2.z - dir.z * e2.y
                val py = dir.z * e2.x - dir.x * e2.z
                val pz = dir.x * e2.y - dir.y * e2.x
                val determinant = e1.x * px + e1.y * py + e1.z * pz
                if (abs(determinant) < 1e-8f) continue
                val inv = 1f / determinant
                val tx = ray.origin.x - triangle.a.x
                val ty = ray.origin.y - triangle.a.y
                val tz = ray.origin.z - triangle.a.z
                val u = (tx * px + ty * py + tz * pz) * inv
                if (u < 0f || u > 1f) continue
                val qx = ty * e1.z - tz * e1.y
                val qy = tz * e1.x - tx * e1.z
                val qz = tx * e1.y - ty * e1.x
                val v = (dir.x * qx + dir.y * qy + dir.z * qz) * inv
                if (v < 0f || u + v > 1f) continue
                val distance = (e2.x * qx + e2.y * qy + e2.z * qz) * inv
                if (!distance.isFinite() || distance < minDistance || distance > nearest) continue
                if (result != null && distance == nearest &&
                    (surface.source != SurfaceSource.MESH || result.source == SurfaceSource.MESH)
                ) continue
                val normal = if (triangle.normal.dot(dir) > 0f) -triangle.normal else triangle.normal
                result = SurfaceHit(unitRay.at(distance), normal, distance, surface.source, triangle.label, surface.id)
                nearest = distance
            }
        }
        return result
    }

    /** Shortest distance to a finite Stage-space triangle, including its edges. No
     * guessed depth or extension outside the room scan. Tick runs on the aim worker. */
    fun nearestSurface(point: Vec3, surfaces: List<PreparedSurface>, retained: String?): SurfaceHit? {
        if (!point.isFinite()) return null
        var best: SurfaceHit? = null
        var bestDistance = RELEASE_M
        for (surface in surfaces) {
            val b = surface.bounds
            val limit = min(bestDistance, if (surface.id == retained) RELEASE_M else SNAP_M)
            if (point.x < b.min.x - limit || point.x > b.max.x + limit ||
                point.y < b.min.y - limit || point.y > b.max.y + limit ||
                point.z < b.min.z - limit || point.z > b.max.z + limit) continue
            for (t in surface.triangles) {
                val a = t.a
                val x = point.x - a.x
                val y = point.y - a.y
                val z = point.z - a.z
                if (x < min(0f, min(t.u.x, t.v.x)) - limit || x > max(0f, max(t.u.x, t.v.x)) + limit ||
                    y < min(0f, min(t.u.y, t.v.y)) - limit || y > max(0f, max(t.u.y, t.v.y)) + limit ||
                    z < min(0f, min(t.u.z, t.v.z)) - limit || z > max(0f, max(t.u.z, t.v.z)) + limit) continue
                val signed = x * t.normal.x + y * t.normal.y + z * t.normal.z
                if (abs(signed) > limit || abs(signed) >= bestDistance) continue
                val projected = point - t.normal * signed
                val q = projected - a
                val inside = t.u.cross(q).dot(t.normal) >= 0f && q.cross(t.v).dot(t.normal) >= 0f &&
                    (t.v - t.u).cross(q - t.u).dot(t.normal) >= 0f
                val candidate = if (inside) projected else {
                    fun edge(origin: Vec3, delta: Vec3) =
                        origin + delta * (((point - origin).dot(delta) / delta.lengthSquared()).coerceIn(0f, 1f))
                    val e1 = edge(a, t.u)
                    val e2 = edge(a, t.v)
                    val e3 = edge(a + t.u, t.v - t.u)
                    val near = if ((point - e1).lengthSquared() < (point - e2).lengthSquared()) e1 else e2
                    if ((point - near).lengthSquared() < (point - e3).lengthSquared()) near else e3
                }
                val distance = point.distanceTo(candidate)
                if (!distance.isFinite() || distance > limit || distance >= bestDistance) continue
                bestDistance = distance
                best = SurfaceHit(candidate, if (signed < 0f) -t.normal else t.normal,
                    distance, surface.source, t.label, surface.id)
            }
        }
        return best
    }

    companion object {
        const val MIN_HIT_M = 0.15f
        const val MAX_HIT_M = 15f
        const val SNAP_M = .025f
        const val RELEASE_M = .035f
    }
}
