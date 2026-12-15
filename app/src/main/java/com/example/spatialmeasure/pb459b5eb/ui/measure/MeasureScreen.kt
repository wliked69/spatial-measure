package com.example.spatialmeasure.pb459b5eb.ui.measure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.spatialmeasure.pb459b5eb.content.HomeStage

@Composable
fun MeasureScreen() {
    val app = LocalContext.current.applicationContext
    val factory = remember(app) { MeasureViewModelFactory(app) }
    val model: MeasureViewModel = viewModel(factory = factory)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = model.state.collectAsStateWithLifecycle()
    HomeStage(model, lifecycle, view)
}
