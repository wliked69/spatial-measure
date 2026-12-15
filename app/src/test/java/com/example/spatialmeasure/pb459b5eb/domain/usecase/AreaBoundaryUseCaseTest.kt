package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.Vec3
import org.junit.Assert.*
import org.junit.Test

class AreaBoundaryUseCaseTest {
    private val origin = Vec3(-.18f,1f,-.52f)
    private val u = Vec3.RIGHT*.26f
    private val v = Vec3(0f,.15f,.11f)
    private val corners = listOf(origin,origin+u,origin+u+v)
    private val normal = u.cross(v).normalizedOrNull()!!

    @Test fun usesTiltedWorkPlaneAndNeverForcesDistantMeasurementsOntoIt() {
        val aim = origin+v
        val aligned = AreaBoundaryUseCase.align(corners,aim+normal*.07f)
        assertEquals(0f,aligned.distanceTo(aim),.00001f)
        val far = aim+normal*.19f
        assertEquals(far,AreaBoundaryUseCase.align(corners,far))
    }

    @Test fun returningToFirstCornerDoesNotIntroduceATinyExtraSide() {
        assertEquals(origin,AreaBoundaryUseCase.align(corners,origin+Vec3.UP*.013f))
        val tiny = listOf(origin,origin+Vec3.RIGHT*.03f,origin+Vec3.UP*.025f)
        val point = origin-Vec3.UP*.014f
        assertEquals(point,AreaBoundaryUseCase.align(tiny,point))
    }

    @Test fun doNotChooseAPlaneFromOnlyTwoOrAlmostCollinearPoints() {
        val next = origin+Vec3.UP*.075f
        assertEquals(next,AreaBoundaryUseCase.align(corners.take(2),next))
        val line = listOf(origin,origin+u,origin+u*.4f+Vec3.FORWARD*.004f)
        assertEquals(next,AreaBoundaryUseCase.align(line,next))
    }
}
