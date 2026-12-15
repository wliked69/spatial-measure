package com.example.spatialmeasure.pb459b5eb.platform

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import androidx.core.app.ActivityCompat
import com.example.spatialmeasure.pb459b5eb.domain.model.MeasurePermission
import com.example.spatialmeasure.pb459b5eb.domain.model.PermissionState
import com.example.spatialmeasure.pb459b5eb.domain.model.Permissions
import com.example.spatialmeasure.pb459b5eb.domain.usecase.PermissionResult
import com.example.spatialmeasure.pb459b5eb.domain.usecase.RuntimePermissions
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

class LaunchActivity : SpatialLaunchActivity() {
    override fun onResume() {
        super.onResume()
        MeasurePermissionBridge.onResumed(this)
        MeasurePermissionBridge.offerHandAccess(this)
    }

    override fun onPause() {
        MeasurePermissionBridge.onPaused(this)
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        MeasurePermissionBridge.onResult(this, requestCode, grantResults.isNotEmpty())
    }
}

/** Main-thread bridge. Android's current permission check, not local state, is authoritative. */
internal object MeasurePermissionBridge : RuntimePermissions {
    private const val SPACE_REQUEST = 4701
    private const val HAND_REQUEST = 4702
    private const val EYE_REQUEST = 4703
    private val _permissions = MutableStateFlow(Permissions())
    val permissions = _permissions.asStateFlow()
    private val _results = MutableSharedFlow<PermissionResult>(extraBufferCapacity = 4)
    override val results = _results.asSharedFlow()
    private var resumed = WeakReference<Activity>(null)
    private var pending: Pair<MeasurePermission, PermissionState>? = null

    fun onResumed(activity: Activity) {
        resumed = WeakReference(activity)
        refresh(activity)
        val request = pending
        // A runtime-owned Activity does not dispatch its request result to LaunchActivity.
        // After focus resumes, re-read the real Android grant (including unchanged denial).
        if (activity !is LaunchActivity && request != null) {
            pending = null
            _results.tryEmit(PermissionResult(request.first, current(activity, request.first)))
        }
    }

    fun onPaused(activity: Activity) {
        if (resumed.get() === activity) resumed.clear()
        refresh(activity)
    }

    /** Only ask the OS once on first use. Never request room data for fingertip measurement. */
    fun offerHandAccess(activity: LaunchActivity) {
        val hand = MeasurePermission.HAND_TRACKING
        if (pending != null || current(activity, hand) == PermissionState.GRANTED) return
        val prefs = activity.getSharedPreferences("ruler_permissions", Context.MODE_PRIVATE)
        if (prefs.getBoolean("hand_prompted", false)) return
        val info = try {
            activity.packageManager.getPermissionInfo(hand.androidNames.single(), 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return // Older firmware only exposes the provider's support state.
        }
        if (info.protection == PermissionInfo.PROTECTION_DANGEROUS && request(hand)) {
            prefs.edit().putBoolean("hand_prompted", true).apply()
        }
    }

    override fun request(permission: MeasurePermission): Boolean {
        val activity = resumed.get()?.takeUnless { it.isFinishing || it.isDestroyed } ?: return false
        if (pending != null) return false
        refresh(activity)
        val state = current(activity, permission)
        if (state == PermissionState.GRANTED) {
            _results.tryEmit(PermissionResult(permission, state))
            return true
        }
        pending = permission to state
        try {
            val missing = permission.androidNames.filter { activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            ActivityCompat.requestPermissions(activity, missing.toTypedArray(), code(permission))
            return true
        } catch (_: IllegalStateException) {
            pending = null
            return false
        } catch (_: SecurityException) {
            pending = null
            return false
        }
    }

    fun onResult(activity: Activity, requestCode: Int, completed: Boolean) {
        refresh(activity)
        val request = pending ?: return
        if (code(request.first) != requestCode) return
        pending = null
        _results.tryEmit(PermissionResult(request.first,
            if (completed) current(activity, request.first) else PermissionState.UNKNOWN))
    }

    private fun refresh(context: Context) {
        _permissions.value = Permissions(current(context, MeasurePermission.LIVE_DEPTH),
            current(context, MeasurePermission.HAND_TRACKING), current(context, MeasurePermission.EYE_TRACKING))
    }

    private fun current(context: Context, permission: MeasurePermission) =
        if (permission.androidNames.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED })
            PermissionState.GRANTED else PermissionState.DENIED

    private fun code(permission: MeasurePermission) = when (permission) {
        MeasurePermission.LIVE_DEPTH -> SPACE_REQUEST
        MeasurePermission.HAND_TRACKING -> HAND_REQUEST
        MeasurePermission.EYE_TRACKING -> EYE_REQUEST
    }
    private val MeasurePermission.androidNames: List<String>
        get() = when (this) {
            MeasurePermission.LIVE_DEPTH -> listOf("com.picovr.permission.SPATIAL_DATA", android.Manifest.permission.CAMERA)
            MeasurePermission.HAND_TRACKING -> listOf("com.picovr.permission.HAND_TRACKING")
            MeasurePermission.EYE_TRACKING -> listOf("com.picovr.permission.EYE_TRACKING")
        }
}
