package com.example.spatialmeasure.pb459b5eb.platform

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.example.spatialmeasure.pb459b5eb.mainApp
import com.pico.spatial.ui.foundation.dsl.launch

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity !is LaunchActivity) MeasurePermissionBridge.onResumed(activity)
            }
            override fun onActivityPaused(activity: Activity) {
                if (activity !is LaunchActivity) MeasurePermissionBridge.onPaused(activity)
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        launch(::mainApp)
    }
}
