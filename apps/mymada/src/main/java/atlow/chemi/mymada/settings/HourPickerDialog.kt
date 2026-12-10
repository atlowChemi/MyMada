/*
 * Copyright (C) 2013 The Android Open Source Project
 * Copyright (C) 2016 Wouter Dullaert
 *
 * Licensed under Apache-2.0 (assets/licenses/Apache-2.0.txt).
 * Hour-only Kotlin/Compose adaptation of MaterialDateTimePicker 4.2.3.
 * See THIRD_PARTY_NOTICES.md for the upstream source and modifications.
 */
package atlow.chemi.mymada.settings

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atlow.chemi.mymada.R
import atlow.chemi.mymada.fragments.fragmentContent
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Draft belongs to the dialog; only confirmation writes the existing preference key. */
class HourPickerDialog : AppCompatDialogFragment() {
    private var hour by mutableIntStateOf(0)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setStyle(STYLE_NO_TITLE, 0)
        require(requireArguments().getString("key") in listOf("nightStart", "nightEnd"))
        hour = state?.getInt("hour") ?: requireArguments().getInt("hour")
        require(hour in 0..23)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?) =
        fragmentContent(R.id.compose_hour_picker) {
            HourPicker(
                title = getString(if (requireArguments().getString("key") == "nightStart") R.string.nightStart else R.string.nightEnd),
                hour = hour, select = { hour = it }, cancel = { dismiss() }, confirm = {
                    requireContext().getSharedPreferences("Settings", 0).edit()
                        .putInt(requireArguments().getString("key"), hour).apply()
                    dismiss()
                })
        }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("hour", hour)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        val configuration = resources.configuration
        val width = minOf(if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 420 else 270,
            configuration.screenWidthDp - 48)
        requireDialog().window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            setLayout((width * resources.displayMetrics.density).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }
}

private val clockFont = FontFamily(Font(R.font.opensans_hebrew))

@Composable private fun HourPicker(title: String, hour: Int, select: (Int) -> Unit, cancel: () -> Unit, confirm: () -> Unit) {
    val configuration = LocalConfiguration.current
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val width = minOf(if (landscape) 420 else 270, configuration.screenWidthDp - 48).coerceAtLeast(1).dp
    val dialSize = if (landscape) minOf(220.dp, width - 200.dp).coerceAtLeast(120.dp) else width
    val accent = colorResource(R.color.ColorPrimary)
    val darkAccent = Color(accent.red * .8f, accent.green * .8f, accent.blue * .8f)
    val locale = configuration.locales[0]
    val selected = String.format(locale, "%02d", hour)
    val focus = remember { FocusRequester() }
    var typed by rememberSaveable { mutableStateOf("") }
    val currentSelect by rememberUpdatedState(select)
    fun choose(value: Int) { typed = ""; select(value) }
    // The dial remains the primary control; digits are a hardware-keyboard shortcut.
    val keys = Modifier.onKeyEvent {
        if (it.type != KeyEventType.KeyDown) false else when (it.key) {
            Key.DirectionUp, Key.DirectionRight -> { choose((hour + 1) % 24); true }
            Key.DirectionDown, Key.DirectionLeft -> { choose((hour + 23) % 24); true }
            Key.Enter, Key.NumPadEnter -> { confirm(); true }
            Key.Escape -> { cancel(); true }
            Key.Backspace -> {
                typed = typed.dropLast(1)
                typed.toIntOrNull()?.let(select)
                true
            }
            else -> {
                val digit = it.nativeKeyEvent.unicodeChar.toChar().digitToIntOrNull()
                if (digit == null) false else {
                    val next = typed + digit
                    if (typed.length < 2 && next.toInt() <= 23) { typed = next; select(next.toInt()) }
                    true
                }
            }
        }
    }
    Column(Modifier.width(width).heightIn(max = (configuration.screenHeightDp - 48).coerceAtLeast(1).dp)
        .background(Color.White).verticalScroll(rememberScrollState()).testTag("hour-picker")) {
        @Composable fun header(modifier: Modifier) {
            Box(modifier.background(accent), contentAlignment = Alignment.Center) {
                Text(selected, color = Color.White, fontFamily = clockFont, fontSize = 54.sp,
                    modifier = Modifier.testTag("hour-value"), textAlign = TextAlign.Center)
            }
        }
        @Composable fun actions() {
            FlowRow(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(end = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.End) {
                TextButton(onClick = cancel, modifier = Modifier.testTag("hour-cancel").heightIn(min = 48.dp)) {
                    Text(stringResource(android.R.string.cancel).uppercase(locale), color = accent, fontFamily = clockFont, fontSize = 14.sp)
                }
                TextButton(onClick = confirm, modifier = Modifier.testTag("hour-confirm").heightIn(min = 48.dp)) {
                    Text(stringResource(android.R.string.ok).uppercase(locale), color = accent, fontFamily = clockFont, fontSize = 14.sp)
                }
            }
        }
        @Composable fun dial() {
            HourDial(hour, accent, Modifier.size(dialSize).then(keys).focusRequester(focus), select = {
                typed = ""
                currentSelect(it)
            })
        }
        if (landscape) {
            val height = dialSize + 40.dp
            val titleWidth = (30 * configuration.fontScale.coerceAtLeast(1f)).dp
            Row(Modifier.heightIn(min = height)) {
                Box(Modifier.width(titleWidth).height(height).background(darkAccent), contentAlignment = Alignment.Center) {
                    Text(title.uppercase(locale), color = Color.White, fontFamily = clockFont, fontSize = 12.sp,
                        textAlign = TextAlign.Center, modifier = Modifier.requiredWidth(height).rotate(-90f))
                }
                header(Modifier.width(width - dialSize - titleWidth).height(height))
                Column(Modifier.width(dialSize), verticalArrangement = Arrangement.spacedBy((-16).dp)) {
                    dial()
                    // The original landscape footer overlaps the dial's unused bottom margin.
                    actions()
                }
            }
        } else {
            Text(title.uppercase(locale), color = Color.White, fontFamily = clockFont, fontSize = 12.sp,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().background(darkAccent).padding(8.dp))
            header(Modifier.fillMaxWidth().heightIn(min = 96.dp))
            dial()
            actions()
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable private fun HourDial(hour: Int, accent: Color, modifier: Modifier, select: (Int) -> Unit) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val haptic = LocalHapticFeedback.current
    val locale = LocalConfiguration.current.locales[0]
    val description = stringResource(R.string.hour_clock)
    val next = stringResource(R.string.hour_next)
    val previous = stringResource(R.string.hour_previous)
    val currentHour by rememberUpdatedState(hour)
    val currentSelect by rememberUpdatedState(select)
    fun choose(value: Int) {
        if (value != currentHour) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        currentSelect(value)
    }
    Canvas(modifier.testTag("hour-dial").semantics {
        contentDescription = description
        stateDescription = String.format(locale, "%02d:00", hour)
        progressBarRangeInfo = ProgressBarRangeInfo(hour.toFloat(), 0f..23f, 22)
        setProgress { value ->
            if (!value.isFinite() || value !in 0f..23f) false
            else { choose(value.roundToInt()); true }
        }
        customActions = listOf(
            CustomAccessibilityAction(next) { choose((currentHour + 1) % 24); true },
            CustomAccessibilityAction(previous) { choose((currentHour + 23) % 24); true })
    }.focusable().pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val center = Offset(size.width / 2f, size.height / 2f)
            val radius = minOf(size.width, size.height) / 2f * .85f
            val initial = hourAtPoint(down.position.x - center.x, down.position.y - center.y, radius)
            if (initial != null) {
                down.consume()
                choose(initial)
                do {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    hourAtPoint(change.position.x - center.x, change.position.y - center.y, radius, dragging = true)?.let(::choose)
                    change.consume()
                } while (change.pressed)
            }
        }
    }) {
        val radius = size.minDimension / 2 * .85f
        val selectedRadius = radius * .16f
        fun position(value: Int): Offset {
            val angle = value % 12 * Math.PI / 6
            val distance = radius * if (hourIsInner(value)) .60f else .83f
            return center + Offset((distance * sin(angle)).toFloat(), (-distance * cos(angle)).toFloat())
        }
        drawCircle(Color(0xfff5f5f5), radius)
        val point = position(hour)
        drawLine(accent, center, point, strokeWidth = 3f)
        drawCircle(accent, selectedRadius, point)
        drawCircle(accent, 4f)
        for (value in 0..23) {
            val label = if (hourIsInner(value)) String.format(locale, "%02d", value) else value.toString()
            val text = measurer.measure(label, TextStyle(
                fontFamily = clockFont, fontSize = (radius * if (hourIsInner(value)) .08f else .11f).div(density.density).sp,
                color = if (value == hour) Color.White else Color(0xff212121),
                platformStyle = PlatformTextStyle(includeFontPadding = false)))
            drawText(text, topLeft = position(value) - Offset(text.size.width / 2f, text.size.height / 2f))
        }
    }
}
