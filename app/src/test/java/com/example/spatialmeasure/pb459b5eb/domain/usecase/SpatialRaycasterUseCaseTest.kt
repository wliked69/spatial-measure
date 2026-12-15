package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class SpatialRaycasterUseCaseTest {
    private val cast = SpatialRaycasterUseCase()
    private val ray = Ray3(Vec3.ZERO, Vec3.FORWARD * 2f)
    private fun surface(z: Float, type: SurfaceSource) = AnchorMeshSnapshot("surface", type,
        TransformPose(Vec3(0f,0f,z)), listOf(Vec3(-1f,-1f,0f), Vec3(1f,-1f,0f), Vec3.UP),
        listOf(0,1,2))
    @Test fun closestRealSurfaceAndMeshTieBreak() {
        val near = surface(-1f,SurfaceSource.PLANE)
        val far = surface(-2f,SurfaceSource.MESH)
        val hit = requireNotNull(cast(ray, listOf(far, near)))
        assertEquals(1f, hit.distanceM, 0f)
        assertEquals(Vec3.FORWARD, hit.point)
        assertEquals(SurfaceSource.MESH, cast(ray, listOf(near,surface(-1f,SurfaceSource.MESH)))?.source)
    }
    @Test fun noGhostDepthForMissCorruptionAndBehind() {
        val room = surface(-1f,SurfaceSource.MESH)
        assertNull(cast(ray, emptyList()))
        assertNull(cast(ray,listOf(room.copy(indices = listOf(0,1,6)))))
        assertNull(cast(ray.copy(direction = -Vec3.FORWARD),listOf(room)))
        assertNull(cast(ray.copy(origin = Vec3.UP * 3f),listOf(room)))
    }
}
