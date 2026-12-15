package com.example.spatialmeasure.pb459b5eb.domain.usecase

import com.example.spatialmeasure.pb459b5eb.domain.model.ControllerButtons
import com.example.spatialmeasure.pb459b5eb.domain.model.LiveAimSnapshot
import com.example.spatialmeasure.pb459b5eb.domain.model.MeasurePermission
import com.example.spatialmeasure.pb459b5eb.domain.model.MeasureReadout
import com.example.spatialmeasure.pb459b5eb.domain.model.MeasurementSession
import com.example.spatialmeasure.pb459b5eb.domain.model.PermissionState
import com.example.spatialmeasure.pb459b5eb.domain.model.PinchSample
import com.example.spatialmeasure.pb459b5eb.domain.model.SessionSettings
import com.example.spatialmeasure.pb459b5eb.domain.model.Span
import com.example.spatialmeasure.pb459b5eb.domain.model.LineInk
import com.example.spatialmeasure.pb459b5eb.domain.model.TrackingFrame
import com.example.spatialmeasure.pb459b5eb.domain.model.BodyFrame
import com.example.spatialmeasure.pb459b5eb.domain.model.BodyMatch
import com.example.spatialmeasure.pb459b5eb.domain.model.VertexEdit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface SessionStore {
    val state: StateFlow<MeasurementSession>
    fun settings(change: (SessionSettings) -> SessionSettings)
    fun add(aim: LiveAimSnapshot): Boolean
    fun moveLine(original: Span, replacement: Span): Boolean
    fun moveVertex(edit: VertexEdit): Boolean
    fun follow(frame: BodyFrame, epoch: Long, skip: LineInk? = null)
    fun toggleBinding(ink: LineInk, frame: BodyFrame?, epoch: Long, match: BodyMatch? = null): Boolean
    fun toggleLock(line: Span, first: Boolean): Boolean
    fun addLine(line: Span): Boolean
    fun removeLine(ink: LineInk)
    fun archivePreviousEpoch(epoch: Long)
    fun undo(epoch: Long? = null)
    fun save(epoch: Long, readout: MeasureReadout): Boolean
    fun clear()
}

interface TrackingFeed : AutoCloseable {
    val frames: StateFlow<TrackingFrame>
    val buttons: Flow<ControllerButtons>
    val pinches: Flow<PinchSample>
    fun start()
    fun pause()
    fun stop()
    fun refresh()
    fun setDepthEnabled(enabled: Boolean) {}
    fun setFollowTargets(ids: Set<Long>) {}
}

data class PermissionResult(val permission: MeasurePermission, val state: PermissionState)
interface RuntimePermissions {
    val results: Flow<PermissionResult>
    fun request(permission: MeasurePermission): Boolean
}
