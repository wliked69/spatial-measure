package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.Vec3

class EndpointSnapUseCase {
    data class Endpoint(val key: String, val position: Vec3)
    data class Result(val point: Vec3, val key: String?, val duplicate: Boolean, val closesArea: Boolean)

    operator fun invoke(
        raw: Vec3,
        draft: List<Endpoint>,
        history: List<Endpoint>,
        retainedKey: String? = null,
        closeArea: Boolean = false,
        enableSnap: Boolean = true,
        visible: (Vec3) -> Boolean = { true },
    ): Result {
        val candidates = if (enableSnap) draft + history else emptyList()
        val retained = candidates.firstOrNull {
            it.key == retainedKey && it.position.distanceTo(raw) <= RELEASE_M && visible(it.position)
        }
        val selected = retained ?: candidates.asSequence()
            .map { it to it.position.distanceTo(raw) }
            .filter { (_, distance) -> distance <= ENTER_M }
            .sortedBy { it.second }
            .firstOrNull { (endpoint, _) -> visible(endpoint.position) }?.first
        val point = selected?.position ?: raw
        val duplicate = draft.indexOfFirst { it.position.distanceTo(point) < DUPLICATE_M }
        return Result(point, selected?.key, duplicate >= 0, closeArea && duplicate == 0 && draft.size >= 3)
    }

    companion object {
        const val ENTER_M = 0.035f
        const val RELEASE_M = 0.05f
        const val DUPLICATE_M = 0.008f
    }
}
