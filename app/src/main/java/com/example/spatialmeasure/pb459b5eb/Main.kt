package com.example.spatialmeasure.pb459b5eb

import com.example.spatialmeasure.pb459b5eb.ui.measure.MeasureScreen
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.DefaultStage
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        DefaultStage {
            PicoTheme {
                MeasureScreen()
            }
        }
    }
