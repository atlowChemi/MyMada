package atlow.chemi.mymada.about

import android.graphics.Typeface
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atlow.chemi.mymada.BuildConfig
import atlow.chemi.mymada.R
import atlow.chemi.mymada.ui.ScreenToolbar

@Composable
internal fun AboutScreen(
    detecting: Boolean,
    onBack: () -> Unit,
    onDetection: () -> Unit,
    onSettings: () -> Unit,
    onPrivacy: () -> Unit,
) {
    val context = LocalContext.current
    val assets = context.assets
    val configuration = LocalConfiguration.current
    val resources = LocalResources.current
    val font = remember(assets) { FontFamily(Typeface.createFromAsset(assets, "fonts/opensanshebrew.ttf")) }
    // Compose scales to the tile bounds; density-upscaling first wastes ~7x bitmap memory at 420dpi.
    val artwork = remember(resources, configuration) {
        BitmapFactory.decodeResource(resources, R.drawable.privacy,
            BitmapFactory.Options().apply { inScaled = false }).asImageBitmap()
    }
    // Let the existing window's ic_bgg artwork show through, as in the published native layout.
    Scaffold(containerColor = Color.Transparent, topBar = {
        ScreenToolbar(stringResource(R.string.title_activity_info), detecting, onBack, onDetection, onSettings)
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.TversionNumber, BuildConfig.VERSION_NAME), color = Color.Black,
                style = TextStyle(fontFamily = font, fontSize = 18.sp, lineBreak = LineBreak.Paragraph, hyphens = Hyphens.None,
                    platformStyle = PlatformTextStyle(includeFontPadding = true)))
            // Original 8dp text margin plus CardView's radius/elevation compatibility inset.
            Spacer(Modifier.height(22.dp))
            AboutButton(onPrivacy) {
                Image(artwork, stringResource(R.string.title_activity_privacy),
                    modifier = Modifier.fillMaxWidth().height(85.dp), contentScale = ContentScale.FillBounds)
            }
            Spacer(Modifier.height(14.dp))
            MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = colorResource(R.color.ColorPrimary))) {
                dev.mymada.ui.LicenseButton { title, open ->
                    AboutButton(open, Modifier.testTag("licenses")) {
                        Text(title, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(onClick = onClick, modifier = modifier.widthIn(max = 340.dp).fillMaxWidth().heightIn(min = 85.dp),
        shape = RoundedCornerShape(23.dp), color = Color.White, shadowElevation = 5.dp) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

@Preview(name = "English", locale = "en", showBackground = true)
@Preview(name = "Hebrew RTL large text", locale = "he", fontScale = 1.5f, showBackground = true)
@Composable
private fun AboutPreview() {
    atlow.chemi.mymada.ui.AppTheme { AboutScreen(true, {}, {}, {}, {}) }
}
