package com.example.spatialmeasure.pb459b5eb.content

import com.example.spatialmeasure.pb459b5eb.domain.model.LineInk
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RulerPaletteTest {
    private fun luminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val s = ((argb shr shift) and 255L) / 255.0
            return if (s <= .04045) s / 12.92 else ((s + .055) / 1.055).pow(2.4)
        }
        return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
    }

    @Test fun swatchesAreDistinctAndReadoutsContrastAgainstBothDarkSurfaces() {
        val inks = LineInk.entries.map(RulerPalette::line)
        assertEquals(LineInk.entries.size, inks.distinct().size)
        for (ink in inks) {
            assertEquals(255L, ink shr 24)
            for (base in listOf(RulerPalette.Panel, RulerPalette.Night)) {
                val contrast = (luminance(ink) + .05) / (luminance(base) + .05)
                assertTrue("Ink ${ink.toString(16)} contrast: $contrast", contrast >= 6.0)
            }
        }
    }
}
