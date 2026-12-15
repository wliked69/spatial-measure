package com.example.spatialmeasure.pb459b5eb.ui.measure

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.spatialmeasure.pb459b5eb.data.repository.InMemoryMeasurementSessionRepository
import com.example.spatialmeasure.pb459b5eb.data.repository.PicoSpatialTrackingRepository
import com.example.spatialmeasure.pb459b5eb.platform.MeasurePermissionBridge

internal class MeasureViewModelFactory(context: Context) : ViewModelProvider.Factory {
    private val app = context.applicationContext

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass == MeasureViewModel::class.java)
        return MeasureViewModel(InMemoryMeasurementSessionRepository(),
            PicoSpatialTrackingRepository(app, MeasurePermissionBridge.permissions),
            MeasurePermissionBridge, SystemClock::elapsedRealtime,
            report = { android.util.Log.i("SpatialRuler",it) }) as T
    }
}
