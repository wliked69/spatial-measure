package com.example.spatialmeasure.pb459b5eb.content

import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.example.spatialmeasure.pb459b5eb.ui.measure.components.MeasureControls
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.spatialmeasure.pb459b5eb.ui.measure.components.WorldReadout
import com.example.spatialmeasure.pb459b5eb.domain.model.LineInk
import com.example.spatialmeasure.pb459b5eb.ui.measure.*
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.content.SpatialView

@Composable
internal fun HomeStage(model: MeasureViewModel, lifecycle: Lifecycle, view: State<MeasureUiState>) {
    val scene = remember(model) { RulerScene() }
    val panelWidth = LocalPhysicalLengthConverter.current.dpToLength(480.dp, LengthUnit.Meters)
    SideEffect { scene.setPanelWidth(panelWidth) }
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> model.startTracking()
                Lifecycle.Event.ON_PAUSE -> model.pauseTracking()
                Lifecycle.Event.ON_STOP -> model.stopTracking()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            model.stopTracking()
        }
    }
    DisposableEffect(scene) { onDispose { scene.dispose() } }
    LaunchedEffect(model, scene) {
        // The latest sample wins. ECS work only runs on the main frame clock, never in sensor callbacks.
        while (true) {
            withFrameNanos { scene.update(model.scene.value, model.panelGrab) }
        }
    }
    SpatialView(
        initial = { content, attachments ->
            scene.attach(content, requireNotNull(attachments.entity("controls")),
                LineInk.entries.associateWith { requireNotNull(attachments.entity(it.name)) })
        },
        attachments = {
            AttachmentPanel("controls") {
                PicoTheme { MeasureControls(view.value, model::onEvent) { delta ->
                    if (model.allowNativePanelDrag()) scene.dragPanel(delta)
                } }
            }
            for (ink in LineInk.entries) {
                AttachmentPanel(ink.name) {
                    val label = remember(view, ink) { derivedStateOf { view.value.labels.find { it.ink == ink } } }
                    PicoTheme { WorldReadout(ink, label.value) }
                }
            }
        },
    )
}
