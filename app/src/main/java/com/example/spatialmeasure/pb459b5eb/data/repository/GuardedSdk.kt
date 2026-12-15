package com.example.spatialmeasure.pb459b5eb.data.repository

import android.util.Log
import kotlinx.coroutines.CancellationException

/** Contain SDK provider failures without swallowing coroutine cancellation. */
internal inline fun <T> guardedSdk(operation: String, fallback: T, block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: RuntimeException) {
    Log.w("SpatialMeasureSdk", operation, e)
    fallback
}
