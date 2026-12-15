package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.MeasureMode
import com.example.spatialmeasure.pb459b5eb.domain.model.MeasureReadout
import com.example.spatialmeasure.pb459b5eb.domain.model.MeasureUnit
import com.example.spatialmeasure.pb459b5eb.domain.model.MeasurementIssue
import com.example.spatialmeasure.pb459b5eb.domain.model.MeasurementResult
import com.example.spatialmeasure.pb459b5eb.domain.model.Vec3
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

class MeasurementCalculatorUseCase {
    operator fun invoke(mode: MeasureMode, points: List<Vec3>): MeasurementResult {
        if (points.size < if (mode == MeasureMode.AREA) 3 else 2) return issue(MeasurementIssue.TOO_FEW_POINTS)
        if (points.size > mode.maxPoints || points.any { !it.isFinite() }) return issue(MeasurementIssue.INVALID_POINT)
        if (points.indices.any { i ->
                (0 until i).any { j -> points[i].distanceTo(points[j]) < EndpointSnapUseCase.DUPLICATE_M }
            }
        ) return issue(MeasurementIssue.DUPLICATE)
        return when (mode) {
            MeasureMode.DISTANCE -> {
                val delta = points[1] - points[0]
                MeasurementResult(MeasureReadout.Distance(delta.length(), sqrt(delta.x * delta.x + delta.z * delta.z), delta.y))
            }
            MeasureMode.POLYLINE -> {
                val segments = points.zipWithNext { a, b -> a.distanceTo(b) }
                MeasurementResult(MeasureReadout.Polyline(segments, segments.sum()))
            }
            MeasureMode.AREA -> area(points)
        }
    }

    private fun area(points: List<Vec3>): MeasurementResult {
        val centre = points.reduce(Vec3::plus) / points.size.toFloat()
        val local = points.map { it - centre }
        val newell = local.indices.fold(Vec3.ZERO) { sum, i -> sum + local[i].cross(local[(i + 1) % local.size]) }
        // Opposite lobes may cancel (bow tie). Find a diagnostic plane for the crossing test first.
        val diagnosticNormal = newell.normalizedOrNull() ?: local.indices.flatMap { i ->
            (i + 1 until local.size).map { j -> local[i].cross(local[j]) }
        }.maxByOrNull(Vec3::lengthSquared)?.normalizedOrNull() ?: return issue(MeasurementIssue.DEGENERATE)
        val normal = diagnosticNormal
        if (local.any { abs(it.dot(normal)) > PLANAR_TOLERANCE_M }) return issue(MeasurementIssue.NON_PLANAR)
        val guide = if (abs(normal.dot(Vec3.UP)) < 0.9f) Vec3.UP else Vec3.RIGHT
        val u = guide.cross(normal).normalizedOrNull()!!
        val v = normal.cross(u)
        val flat = local.map { Point2(it.dot(u).toDouble(), it.dot(v).toDouble()) }
        for (i in flat.indices) {
            val iNext = (i + 1) % flat.size
            val prior = flat[(i + flat.size - 1) % flat.size]
            if (backtracks(prior, flat[i], flat[iNext])) return issue(MeasurementIssue.SELF_INTERSECTION)
            for (j in i + 1 until flat.size) {
                val jNext = (j + 1) % flat.size
                if (iNext == j || jNext == i) continue
                if (intersects(flat[i], flat[iNext], flat[j], flat[jNext])) return issue(MeasurementIssue.SELF_INTERSECTION)
            }
        }
        // The Newell vector is the sum of 3D cross products. Its normal component
        // is twice the signed area of the planar footprint (never the XZ projection).
        val squareMetres = abs(newell.dot(normal)) / 2f
        if (squareMetres < MIN_AREA_M2) return issue(MeasurementIssue.DEGENERATE)
        val perimeter = points.indices.sumOf { i -> points[i].distanceTo(points[(i + 1) % points.size]).toDouble() }
        return MeasurementResult(MeasureReadout.Area(squareMetres, perimeter.toFloat(), normal))
    }

    private fun issue(issue: MeasurementIssue) = MeasurementResult(issue = issue)
    private data class Point2(val x: Double, val y: Double)
    private fun turn(a: Point2, b: Point2, c: Point2) =
        (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
    private fun backtracks(a: Point2, b: Point2, c: Point2) =
        abs(turn(a, b, c)) <= EPS && (a.x - b.x) * (c.x - b.x) + (a.y - b.y) * (c.y - b.y) > EPS
    private fun on(a: Point2, b: Point2, p: Point2) =
        p.x >= minOf(a.x, b.x) - EPS && p.x <= maxOf(a.x, b.x) + EPS &&
            p.y >= minOf(a.y, b.y) - EPS && p.y <= maxOf(a.y, b.y) + EPS
    private fun intersects(a: Point2, b: Point2, c: Point2, d: Point2): Boolean {
        val abC = turn(a, b, c); val abD = turn(a, b, d)
        val cdA = turn(c, d, a); val cdB = turn(c, d, b)
        if (abs(abC) <= EPS && on(a, b, c) || abs(abD) <= EPS && on(a, b, d) ||
            abs(cdA) <= EPS && on(c, d, a) || abs(cdB) <= EPS && on(c, d, b)
        ) return true
        return ((abC > EPS && abD < -EPS) || (abD > EPS && abC < -EPS)) &&
            ((cdA > EPS && cdB < -EPS) || (cdB > EPS && cdA < -EPS))
    }

    fun length(metres: Float, unit: MeasureUnit, signed: Boolean = false): String {
        val sign = if (signed) "+" else ""
        val value = String.format(Locale.ROOT, "%$sign." + unit.decimals + "f", metres * unit.unitsPerMetre)
        return "$value " + unit.symbol
    }

    fun area(squareMetres: Float, unit: MeasureUnit): String =
        String.format(Locale.ROOT, "%." + unit.decimals + "f %s²",
            squareMetres * unit.unitsPerMetre * unit.unitsPerMetre, unit.symbol)

    companion object {
        const val PLANAR_TOLERANCE_M = 0.015f
        const val MIN_AREA_M2 = 0.0001f
        private const val EPS = 1e-9
    }
}
