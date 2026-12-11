package atlow.chemi.mymada.home

import android.view.View
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.AppCompatTextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import atlow.chemi.mymada.HomePage
import atlow.chemi.mymada.R
import atlow.chemi.mymada.settings.DetectionStateEffect
import atlow.chemi.mymada.ui.DetectionActions
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView

/** Compose presentation backed by the Kotlin launcher and native platform actions. */
object HomeContent {
    @JvmStatic fun install(activity: HomePage) {
        activity.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        val actions = HomeActions(activity)
        val preferences = activity.getSharedPreferences("Settings", 0)
        val menu = PopupMenu(activity, View(activity)).menu
        activity.onCreateOptionsMenu(menu)
        val detection = menu.findItem(R.id.one)
        activity.setContent {
            var detecting by remember { mutableStateOf(detection.isChecked) }
            val banner = remember {
                // Pending banner requests can outlive destroy(), just like interstitial loads.
                AdView(activity.applicationContext).apply {
                    setAdSize(AdSize.SMART_BANNER)
                    adUnitId = activity.getString(R.string.banner_ad_unit_id)
                    loadAd(AdRequest.Builder().build())
                }
            }
            DisposableEffect(banner) { onDispose { banner.destroy() } }
            DetectionStateEffect(preferences, detection) { detecting = it }
            LifecycleResumeEffect(Unit) {
                banner.resume()
                onPauseOrDispose {
                    banner.pause()
                }
            }
            atlow.chemi.mymada.ui.AppTheme {
                HomeScreen(detecting, {
                    activity.onOptionsItemSelected(detection)
                    detecting = detection.isChecked
                }, { activity.onOptionsItemSelected(menu.findItem(R.id.action_settings)) }, actions::open) {
                    AndroidView(factory = { banner }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
internal fun HomeScreen(
    detecting: Boolean,
    onDetection: () -> Unit,
    onSettings: () -> Unit,
    onDestination: (String) -> Unit,
    banner: @Composable () -> Unit = {},
) {
    val appTitle = stringResource(R.string.app_name)
    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { View(it).apply { setBackgroundResource(R.drawable.ic_bgg) } },
            modifier = Modifier.fillMaxSize())
        Scaffold(containerColor = Color.Transparent, topBar = {
            Row(Modifier.fillMaxWidth().shadow(4.dp).background(colorResource(R.color.ColorPrimary))
                .windowInsetsPadding(WindowInsets.statusBars).heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically) {
                AndroidView(factory = { context ->
                    AppCompatTextView(ContextThemeWrapper(context, R.style.AppTheme_AppBarOverlay)).apply {
                        setTextAppearance(androidx.appcompat.R.style.TextAppearance_Widget_AppCompat_Toolbar_Title)
                        typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.opensans_hebrew)
                        setTextColor(android.graphics.Color.WHITE)
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                }, update = { it.text = appTitle },
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp).padding(start = 16.dp)
                        .semantics { text = AnnotatedString(appTitle) })
                DetectionActions(detecting, onDetection, onSettings)
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                Box(Modifier.weight(1f)) {
                    AndroidView(factory = { View(it).apply { setBackgroundResource(R.drawable.curve_toolbar_bg) } },
                        modifier = Modifier.fillMaxWidth().height(130.dp))
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.fillMaxSize().testTag("homeCards"),
                        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item(key = "tol", span = { GridItemSpan(maxLineSpan) }) {
                            HomeTile(R.string.home_tools, R.drawable.ic_home_tools) { onDestination("tol") }
                        }
                        item(key = "mok") {
                            HomeTile(R.string.home_reports, R.drawable.ic_home_reports) { onDestination("mok") }
                        }
                        item(key = "tes") {
                            HomeTile(R.string.home_test_call, R.drawable.ic_home_test_call) { onDestination("tes") }
                        }
                        item(key = "con") {
                            HomeTile(R.string.home_contact, R.drawable.ic_home_contact) { onDestination("con") }
                        }
                        item(key = "inf") {
                            HomeTile(R.string.home_about, R.drawable.ic_info) { onDestination("inf") }
                        }
                    }
                }
                // Approved empty-ad policy: reserve space, exposing the artwork when no ad loads.
                Box(Modifier.fillMaxWidth().heightIn(min = 50.dp)
                    .testTag("homeBanner")) { banner() }
            }
        }
    }
}

@Composable
private fun HomeTile(label: Int, image: Int, onClick: () -> Unit) {
    val title = stringResource(label)
    val shape = RoundedCornerShape(10.dp)
    Column(Modifier.fillMaxWidth().shadow(5.dp, shape).clip(shape).background(Color.White)
        .clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 150.dp).padding(horizontal = 8.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
        Icon(painterResource(image), contentDescription = null,
            modifier = Modifier.size(80.dp), tint = Color(0xFFBD0000))
        // Grow with wrapped/scaled text rather than clipping to the RN reference height.
        Text(title, modifier = Modifier.fillMaxWidth(), color = Color.Black,
            style = MaterialTheme.typography.headlineSmall, fontSize = 20.sp,
            lineHeight = 28.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
    }
}

@Preview(name = "English", locale = "en", showBackground = true)
@Preview(name = "Hebrew RTL large text", locale = "he", fontScale = 1.5f, showBackground = true)
@Preview(name = "English landscape", locale = "en", widthDp = 640, heightDp = 360)
@Composable
private fun HomePreview() {
    atlow.chemi.mymada.ui.AppTheme { HomeScreen(false, {}, {}, {}) }
}
