package atlow.chemi.mymada.ui

import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.Toolbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.paint
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import atlow.chemi.mymada.R

/** Compose host; AppCompat still owns the existing activity menu callbacks. */
internal fun AppCompatActivity.activityContent(back: Boolean = true, padded: Boolean = false,
    content: @Composable () -> Unit) {
    enableEdgeToEdge()
    setContent {
        AppTheme {
            Column(Modifier.fillMaxSize().background(colorResource(R.color.ColorPrimary))
                .windowInsetsPadding(WindowInsets.safeDrawing)) {
                AndroidView(factory = {
                    Toolbar(ContextThemeWrapper(this@activityContent, R.style.AppTheme_AppBarOverlay)).apply {
                        id = R.id.toolbar
                        popupTheme = R.style.AppTheme_PopupOverlay
                        setBackgroundColor(context.getColor(R.color.ColorPrimary))
                        setSupportActionBar(this)
                        supportActionBar?.setDisplayHomeAsUpEnabled(back)
                    }
                }, modifier = Modifier.fillMaxWidth().height(56.dp))
                Box(Modifier.weight(1f).fillMaxWidth().imePadding()
                    .paint(painterResource(R.drawable.ic_bgg), sizeToIntrinsics = false, contentScale = ContentScale.FillBounds)
                    .then(if (padded) Modifier.padding(
                        horizontal = androidx.compose.ui.res.dimensionResource(R.dimen.activity_horizontal_margin),
                        vertical = androidx.compose.ui.res.dimensionResource(R.dimen.activity_vertical_margin)) else Modifier)) { content() }
            }
        }
    }
}
