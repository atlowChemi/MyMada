/*
 * Copyright (C) 2013 The Android Open Source Project
 * Copyright (C) 2016 Wouter Dullaert
 *
 * Licensed under the Apache License, Version 2.0.
 * See assets/licenses/Apache-2.0.txt and THIRD_PARTY_NOTICES.md.
 *
 * Adapted from MaterialDateTimePicker 4.2.3 RadialSelectorView/RadialPickerLayout:
 * Kotlin, hour-only VERSION_2 geometry; no minute/second/AM-PM machinery.
 */
package atlow.chemi.mymada.settings

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

internal fun hourIsInner(hour: Int) = hour == 0 || hour > 12

/** Coordinates relative to the clock center; radius excludes its 15% outer padding. */
internal fun hourAtPoint(x: Float, y: Float, radius: Float, dragging: Boolean = false): Int? {
    if (!x.isFinite() || !y.isFinite() || !radius.isFinite() || radius <= 0) return null
    val distance = hypot(x, y)
    // A drag can leave the dial, but a new tap must land in either ring's hit band.
    if (!dragging && (distance < radius * (.60f - .16f) || distance > radius * (.83f + .16f))) return null
    if (distance == 0f) return null
    val inner = distance <= radius * ((.60f + .83f) / 2)
    val tick = ((Math.toDegrees(atan2(x.toDouble(), -y.toDouble())) + 360) / 30).roundToInt() % 12
    return if (inner) if (tick == 0) 0 else tick + 12 else if (tick == 0) 12 else tick
}
