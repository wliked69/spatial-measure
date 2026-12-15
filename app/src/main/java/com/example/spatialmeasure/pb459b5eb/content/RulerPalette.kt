package com.example.spatialmeasure.pb459b5eb.content

import com.example.spatialmeasure.pb459b5eb.domain.model.LineInk

/** sRGB colors shared by wrist swatches, inline readouts and the linear-light 3D materials. */
internal object RulerPalette {
    const val Panel = 0xFF101722
    const val Surface = 0xFF253043
    const val Light = 0xFFF7FAFF
    const val Muted = 0xFFB4C1D3
    const val Night = 0xFF08111C
    const val Dangerous = 0xFF93354A

    fun line(ink: LineInk): Long = when (ink) {
        LineInk.MINT -> 0xFF25F1CF
        LineInk.TANGERINE -> 0xFFFF9636
        LineInk.LILAC -> 0xFFAC94FF
        LineInk.LIME -> 0xFFADF540
        LineInk.CORAL -> 0xFFFF6175
        LineInk.SKY -> 0xFF42B5FF
        LineInk.GOLD -> 0xFFFFE250
        LineInk.ORCHID -> 0xFFF371ED
    }
}
