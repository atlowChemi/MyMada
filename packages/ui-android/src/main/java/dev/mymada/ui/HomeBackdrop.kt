package dev.mymada.ui

import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/** Native oval/gradient from the published homes; app-specific recovered insets and colors. */
@Composable
fun HomeBackdrop(
    primaryColor: Color,
    startColor: Color,
    modifier: Modifier = Modifier,
    horizontalOverflow: Dp = 130.dp,
    topOverflow: Dp = 80.dp,
) {
    val density = LocalDensity.current
    val background = remember(primaryColor, startColor, horizontalOverflow, topOverflow, density) {
        val oval = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(startColor.toArgb(), primaryColor.toArgb(), primaryColor.toArgb())).apply {
            shape = GradientDrawable.OVAL
        }
        LayerDrawable(arrayOf(oval)).apply {
            with(density) {
                setLayerInset(0, -horizontalOverflow.roundToPx(), -topOverflow.roundToPx(),
                    -horizontalOverflow.roundToPx(), 0)
            }
        }
    }
    AndroidView(factory = { View(it).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO } },
        update = { it.background = background }, modifier = modifier.fillMaxWidth().height(130.dp))
}
