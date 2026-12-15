package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class MeasurementCalculatorUseCaseTest {
    private val calc = MeasurementCalculatorUseCase()

    @Test fun diagonalAndSignedHeight() {
        val a = Vec3(1f, 2f, -1f)
        val b = Vec3(4f, -10f, -5f)
        val d = calc(MeasureMode.DISTANCE, listOf(a, b)).readout as MeasureReadout.Distance
        assertEquals(13f, d.metres, 1e-6f)
        assertEquals(5f, d.horizontalM, 1e-6f)
        assertEquals(-12f, d.verticalM, 1e-6f)
    }

    @Test fun displaysConvertLengthsAndAreasWithoutMutatingSource() {
        assertEquals("30.5 cm", calc.length(.3048f, MeasureUnit.CM))
        assertEquals("1.00 ft", calc.length(.3048f, MeasureUnit.FT))
        assertEquals("1000 mm", calc.length(1f, MeasureUnit.MM))
        assertEquals("10000.0 cm²", calc.area(1f, MeasureUnit.CM))
    }

    @Test fun verticalRectangleAndOpenPath() {
        val pts = listOf(Vec3.ZERO, Vec3.RIGHT * 3f, Vec3(3f, 2f, 0f), Vec3.UP * 2f)
        val poly = calc(MeasureMode.POLYLINE, pts).readout as MeasureReadout.Polyline
        val area = calc(MeasureMode.AREA, pts).readout as MeasureReadout.Area
        assertEquals(listOf(3f, 2f, 3f), poly.segmentsM)
        assertEquals(8f, poly.totalM, 0f)
        assertEquals(6f, area.squareMetres, 1e-6f)
        assertEquals(10f, area.perimeterM, 1e-6f)
    }

    @Test fun refuseCrossedWarpedOrRepeatedVertices() {
        val a = Vec3.ZERO
        val b = Vec3.RIGHT
        val c = Vec3.RIGHT + Vec3.UP
        val d = Vec3.UP
        fun issue(vararg p: Vec3) = calc(MeasureMode.AREA, p.toList()).issue
        assertEquals(MeasurementIssue.SELF_INTERSECTION, issue(a,c,b,d))
        assertEquals(MeasurementIssue.NON_PLANAR, issue(a,b,c,d + Vec3.FORWARD))
        assertEquals(MeasurementIssue.DUPLICATE, issue(a,b,c,b))
        assertEquals(MeasurementIssue.INVALID_POINT, issue(a,b,c,d * Float.NaN))
    }
}
