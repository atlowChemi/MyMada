package atlow.chemi.mymada.tools.apgar

import android.content.res.Configuration
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import androidx.appcompat.widget.AppCompatTextView
import androidx.compose.animation.animateColorAsState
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

internal val apgarFields = listOf(
    R.string.Appe to R.array.Appes, R.string.Puls to R.array.Pulss,
    R.string.Grim to R.array.Grims, R.string.Acti to R.array.Actis,
    R.string.Resp to R.array.Resps,
)

@Composable
internal fun ApgarScreen() {
    var choices by rememberSaveable { mutableStateOf(IntArray(5)) }
    val context = LocalContext.current
    val score = apgarScore(choices)
    val color by animateColorAsState(Color(apgarColor(score)), tween(1000), label = "APGAR score")
    val configuration = LocalConfiguration.current
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val options: @Composable (Modifier) -> Unit = { modifier ->
        Column(if (configuration.fontScale > 1.2f && !landscape) modifier else modifier.verticalScroll(rememberScrollState())) {
            apgarFields.forEachIndexed { index, (label, array) ->
                val title = stringResource(label)
                ApgarText(title, 21f, Modifier.fillMaxWidth().padding(top = if (index == 1) 4.dp else 0.dp),
                    bold = true, centered = true, color = R.color.ColorAqua)
                ScoreChoice("apgar-choice-$index", R.style.ApgarSpinnerTheme, title, stringArrayResource(array), choices[index]) { value ->
                    if (choices[index] != value) ToolAnalytics.edited(context, Tool.APGAR, valid = true)
                    choices = choices.copyOf().also { it[index] = value }
                }
            }
        }
    }
    val result: @Composable () -> Unit = {
        ApgarText(stringResource(R.string.Apgar, score), 19f,
            Modifier.fillMaxWidth().testTag("apgar-score").background(color, RoundedCornerShape(15.dp)).padding(14.dp),
            announce = true)
        Spacer(Modifier.height(8.dp))
        ApgarInfo()
    }
    // The existing host owns toolbar/system insets. Keep its window artwork visible.
    if (landscape) {
        Row(Modifier.fillMaxSize().padding(16.dp)) {
            options(Modifier.weight(.64f).fillMaxHeight().padding(start = 8.dp, top = 8.dp, bottom = 8.dp))
            Column(Modifier.weight(.36f).fillMaxHeight().padding(8.dp).verticalScroll(rememberScrollState())) { result() }
        }
    } else if (configuration.fontScale > 1.2f) {
        // Allow all copy and choices to remain reachable when the explanatory card grows.
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            options(Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            result()
        }
    } else {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            options(Modifier.weight(1f).fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            result()
        }
    }
}

@Composable
private fun ApgarInfo() {
    ScoreInfoCard {
        ApgarText(stringResource(R.string.ApgarInfo), 16f, Modifier.weight(1f))
    }
}

/** Native text metrics and the shipped font are part of the published screen's appearance. */
@Composable
private fun ApgarText(text: String, size: Float, modifier: Modifier, bold: Boolean = false,
    centered: Boolean = false, color: Int = android.R.color.black, announce: Boolean = false) {
    AndroidView(factory = { context ->
        AppCompatTextView(context).apply {
            textSize = size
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
private fun ApgarPreview() = ApgarScreen()
