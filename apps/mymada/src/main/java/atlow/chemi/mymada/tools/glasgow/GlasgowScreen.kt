package atlow.chemi.mymada.tools.glasgow

import android.content.res.Configuration
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import androidx.appcompat.widget.AppCompatTextView
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import atlow.chemi.mymada.R
import atlow.chemi.mymada.tools.ScoreChoice
import atlow.chemi.mymada.tools.Tool
import atlow.chemi.mymada.tools.ToolAnalytics
import androidx.compose.ui.platform.LocalContext
import atlow.chemi.mymada.tools.ScoreInfoCard
import atlow.chemi.mymada.classes.AnimatedColor
import kotlin.math.cos
import kotlin.math.roundToInt

internal val glasgowFields = listOf(
    R.string.eyeOpening to R.array.eyes, R.string.verbal to R.array.verb, R.string.motor to R.array.moto,
)

@Composable
internal fun GlasgowScreen() {
    var choices by rememberSaveable { mutableStateOf(IntArray(3)) }
    val context = LocalContext.current
    val score = glasgowScore(choices)
    val band = glasgowBand(score)
    var color by remember { mutableIntStateOf(band.color) }
    LaunchedEffect(band) {
        val transition = AnimatedColor(color, band.color)
        // Published native HSV transition and AccelerateDecelerateInterpolator, lifecycle-cancelled.
        animate(0f, 1f, animationSpec = tween(1000, easing = { (1 - cos(Math.PI * it)).toFloat() / 2 })) { value, _ ->
            color = transition.with(value)
        }
    }
    val configuration = LocalConfiguration.current
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val options: @Composable (Modifier) -> Unit = { modifier ->
        Column(if (configuration.fontScale > 1.2f && !landscape) modifier else modifier.verticalScroll(rememberScrollState())) {
            glasgowFields.forEachIndexed { index, (label, array) ->
                val title = stringResource(label)
                GlasgowText(title, 21f, Modifier.fillMaxWidth().padding(top = if (index == 1) 4.dp else 0.dp),
                    bold = true, centered = true, color = R.color.ColorAqua)
                ScoreChoice("glasgow-choice-$index", R.style.GlasgowSpinnerTheme, title, stringArrayResource(array), choices[index]) { value ->
                    if (choices[index] != value) ToolAnalytics.edited(context, Tool.GLASGOW, valid = true)
                    choices = choices.copyOf().also { it[index] = value }
                }
            }
        }
    }
    val result: @Composable () -> Unit = {
        val description = stringResource(when (band) {
            GlasgowBand.DEEP -> R.string.GlasgowHigh
            GlasgowBand.MODERATE -> R.string.GlasgowMed
            GlasgowBand.LIGHT -> R.string.GlasgowLow
        })
        GlasgowText(stringResource(R.string.Glasgow, "$score ($description)"), 19f,
            Modifier.fillMaxWidth().testTag("glasgow-score").background(Color(color), RoundedCornerShape(15.dp)).padding(14.dp),
            announce = true)
    }
    // The existing host owns toolbar/system insets and window artwork.
    if (landscape) {
        Row(Modifier.fillMaxSize().padding(16.dp)) {
            options(Modifier.weight(.64f).fillMaxHeight().padding(start = 8.dp, top = 8.dp, bottom = 8.dp))
            Column(Modifier.weight(.36f).fillMaxHeight().padding(8.dp)) {
                result()
                Spacer(Modifier.height(8.dp))
                GlasgowInfo(Modifier.weight(1f))
            }
        }
    } else if (configuration.fontScale > 1.2f) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            options(Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            result()
            Spacer(Modifier.height(8.dp))
            GlasgowInfo()
        }
    } else {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            options(Modifier.weight(1f).fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            result()
            Spacer(Modifier.height(8.dp))
            GlasgowInfo()
        }
    }
}

@Composable
private fun GlasgowInfo(modifier: Modifier = Modifier) {
    ScoreInfoCard(modifier) {
        GlasgowText(stringResource(R.string.GlasgowInfo), 16f, Modifier.weight(1f).verticalScroll(rememberScrollState()))
    }
}

/** Native text metrics and the shipped font are part of the published appearance. */
@Composable
private fun GlasgowText(text: String, size: Float, modifier: Modifier, bold: Boolean = false,
    centered: Boolean = false, color: Int = android.R.color.black, announce: Boolean = false) {
    AndroidView(factory = { context ->
        AppCompatTextView(context).apply {
            // XML TextView textSize uses getDimensionPixelSize (whole pixels), not float SP.
            setTextSize(TypedValue.COMPLEX_UNIT_PX,
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, resources.displayMetrics).roundToInt().toFloat())
            setTypeface(Typeface.createFromAsset(context.assets, "fonts/opensanshebrew.ttf"),
                if (bold) Typeface.BOLD else Typeface.NORMAL)
            gravity = if (centered) Gravity.CENTER else Gravity.START or Gravity.TOP
            setTextColor(context.getColor(color))
            if (announce) accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
    }, update = { it.text = text }, modifier = modifier)
}

@Preview(name = "English", locale = "en", widthDp = 411, heightDp = 600, showBackground = true)
@Preview(name = "Hebrew", locale = "he", widthDp = 411, heightDp = 600, showBackground = true)
@Preview(name = "Hebrew large text", locale = "he", fontScale = 1.5f, widthDp = 411, heightDp = 600, showBackground = true)
@Preview(name = "Landscape", locale = "en", widthDp = 720, heightDp = 330, showBackground = true)
@Composable
private fun GlasgowPreview() = GlasgowScreen()
