package com.example.spatialmeasure.pb459b5eb.domain.model

import kotlin.math.sqrt

/** Stage and anchor-local positions are right-handed XYZ in metres. */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(other: Vec3) = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3) = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun unaryMinus() = this * -1f
    operator fun times(scale: Float) = Vec3(x * scale, y * scale, z * scale)
    operator fun div(scale: Float) = this * (1f / scale)
    fun dot(other: Vec3) = x * other.x + y * other.y + z * other.z
    fun cross(other: Vec3) = Vec3(y * other.z - z * other.y, z * other.x - x * other.z, x * other.y - y * other.x)
    fun timesComponents(other: Vec3) = Vec3(x * other.x, y * other.y, z * other.z)
    fun lengthSquared() = dot(this)
    fun length() = sqrt(lengthSquared())
    fun distanceTo(other: Vec3) = (this - other).length()
    fun isFinite() = x.isFinite() && y.isFinite() && z.isFinite()
    fun normalizedOrNull(): Vec3? = length().takeIf { it.isFinite() && it > 1e-8f }?.let { this / it }
    fun lerp(to: Vec3, amount: Float) = this + (to - this) * amount

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        val ONE = Vec3(1f, 1f, 1f)
        val RIGHT = Vec3(1f, 0f, 0f)
        val UP = Vec3(0f, 1f, 0f)
        val FORWARD = Vec3(0f, 0f, -1f)
    }
}

data class Quat4(val x: Float, val y: Float, val z: Float, val w: Float) {
    fun normalizedOrNull(): Quat4? {
        val length = sqrt(x * x + y * y + z * z + w * w)
        return if (length.isFinite() && length > 1e-8f) Quat4(x / length, y / length, z / length, w / length) else null
    }

    fun dot(other: Quat4) = x * other.x + y * other.y + z * other.z + w * other.w

    fun rotate(vector: Vec3): Vec3 {
        val q = normalizedOrNull() ?: IDENTITY
        val v = Vec3(q.x, q.y, q.z)
        val t = v.cross(vector) * 2f
        return vector + t * q.w + v.cross(t)
    }

    /** Shortest-arc normalized lerp; sufficient for the small per-frame panel corrections. */
    fun lerp(to: Quat4, amount: Float): Quat4 {
        val sign = if (dot(to) < 0f) -1f else 1f
        return Quat4(
            x + (sign * to.x - x) * amount, y + (sign * to.y - y) * amount,
            z + (sign * to.z - z) * amount, w + (sign * to.w - w) * amount,
        ).normalizedOrNull() ?: IDENTITY
    }

    companion object {
        val IDENTITY = Quat4(0f, 0f, 0f, 1f)

        fun fromTo(from: Vec3, to: Vec3): Quat4 {
            val a = from.normalizedOrNull() ?: return IDENTITY
            val b = to.normalizedOrNull() ?: return IDENTITY
            val dot = a.dot(b).coerceIn(-1f, 1f)
            if (dot < -0.999999f) {
                val axis = a.cross(if (kotlin.math.abs(a.x) < 0.8f) Vec3.RIGHT else Vec3.UP).normalizedOrNull()!!
                return Quat4(axis.x, axis.y, axis.z, 0f)
            }
            val axis = a.cross(b)
            return Quat4(axis.x, axis.y, axis.z, 1f + dot).normalizedOrNull() ?: IDENTITY
        }

        /** Columns of a right-handed orthonormal rotation matrix. */
        fun fromBasis(right: Vec3, up: Vec3, outward: Vec3): Quat4 {
            val trace = right.x + up.y + outward.z
            val q = when {
                trace > 0f -> {
                    val s = 2f * sqrt(trace + 1f)
                    Quat4((up.z - outward.y) / s, (outward.x - right.z) / s, (right.y - up.x) / s, s / 4f)
                }
                right.x >= up.y && right.x >= outward.z -> {
                    val s = 2f * sqrt(1f + right.x - up.y - outward.z)
                    Quat4(s / 4f, (up.x + right.y) / s, (outward.x + right.z) / s, (up.z - outward.y) / s)
                }
                up.y >= outward.z -> {
                    val s = 2f * sqrt(1f + up.y - right.x - outward.z)
                    Quat4((up.x + right.y) / s, s / 4f, (outward.y + up.z) / s, (outward.x - right.z) / s)
                }
                else -> {
                    val s = 2f * sqrt(1f + outward.z - right.x - up.y)
                    Quat4((outward.x + right.z) / s, (outward.y + up.z) / s, s / 4f, (right.y - up.x) / s)
                }
            }
            return q.normalizedOrNull() ?: IDENTITY
        }
    }
}

data class TransformPose(
    val position: Vec3,
    val rotation: Quat4 = Quat4.IDENTITY,
    val scale: Vec3 = Vec3.ONE,
) {
    fun localToStage(point: Vec3) = position + rotation.rotate(point.timesComponents(scale))
}

data class Ray3(val origin: Vec3, val direction: Vec3) {
    fun at(metres: Float) = origin + direction * metres
}

enum class SurfaceSource { DEPTH, MESH, PLANE }

data class SurfaceHit(
    val point: Vec3,
    val normal: Vec3,
    val distanceM: Float,
    val source: SurfaceSource,
    val semanticLabel: String?,
    val anchorId: String,
)

data class AnchorMeshSnapshot(
    val id: String,
    val source: SurfaceSource,
    val pose: TransformPose,
    val vertices: List<Vec3>,
    val indices: List<Int>,
    val semanticLabel: String? = null,
    val vertexSemantics: List<String?> = emptyList(),
)
