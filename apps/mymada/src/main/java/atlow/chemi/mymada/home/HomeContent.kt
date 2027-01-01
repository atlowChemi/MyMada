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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.withResumed
import atlow.chemi.mymada.BuildConfig
import atlow.chemi.mymada.Experience
import atlow.chemi.mymada.HomePage
import atlow.chemi.mymada.R
import atlow.chemi.mymada.settings.DetectionStateEffect
import atlow.chemi.mymada.ui.DetectionActions
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import dev.mymada.ui.HomeLayout
import dev.mymada.ui.HomeTile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Compose presentation backed by the Kotlin launcher and native platform actions. */
object HomeContent {
    @JvmStatic fun install(activity: HomePage) {
        activity.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        val preferences = activity.getSharedPreferences("Settings", 0)
        val menu = PopupMenu(activity, View(activity)).menu
        activity.onCreateOptionsMenu(menu)
        val detection = menu.findItem(R.id.one)
        activity.setContent {
            var detecting by remember { mutableStateOf(detection.isChecked) }
            DetectionStateEffect(preferences, detection) { detecting = it }
            val redesigned = activity.assignment != Experience.Legacy
            val actions = remember(redesigned) { HomeActions(activity) }
            val toggle = {
                activity.onOptionsItemSelected(detection)
                detecting = detection.isChecked
            }
            val settings: () -> Unit = { activity.onOptionsItemSelected(menu.findItem(R.id.action_settings)) }
            val debug = if (BuildConfig.DEBUG && !atlow.chemi.mymada.recieversAndServices.MetroService.running)
                activity::chooseDebugMode else null
            if (redesigned) {
                dev.mymada.ui.MyMadaTheme(dev.mymada.ui.AppBrand.Responder) {
                    val banner = if (homeAdsReady(activity, actions, interstitial = false))
                        rememberBanner(activity, AdSize.BANNER) else null
                    ResponderHome(activity, detecting, toggle, settings, debug, actions::open) {
                        if (banner != null) HomeBanner(banner)
                    }
                }
            } else atlow.chemi.mymada.ui.AppTheme {
                HomeScreen(detecting, toggle, settings, actions::open, onDebugMode = debug) {
                    if (homeAdsReady(activity, actions)) HomeBanner(rememberBanner(activity, AdSize.SMART_BANNER))
                }
            }
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
internal fun homeAdsReady(activity: FragmentActivity, actions: HomeActions, interstitial: Boolean = true): Boolean {
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(actions) {
        // Chromium still uses the UI thread. Give immediate navigation priority over ad startup.
        activity.lifecycle.currentStateFlow.debounce(1_000).first { it == Lifecycle.State.RESUMED }
        withContext(Dispatchers.IO) { actions.initializeSdk() }
        activity.withResumed {
            if (!activity.isFinishing) {
                if (interstitial) actions.loadInterstitial()
                ready = true
            }
        }
    }
    return ready
}

@Composable
private fun rememberBanner(activity: HomePage, size: AdSize): AdView {
    val banner = remember {
        // Pending banner requests can outlive destroy(), just like interstitial loads.
        AdView(activity.applicationContext).apply {
            setAdSize(size)
            adUnitId = activity.getString(R.string.banner_ad_unit_id)
            loadAd(AdRequest.Builder().build())
        }
    }
    DisposableEffect(banner) { onDispose { banner.destroy() } }
    return banner
}

@Composable
private fun HomeBanner(banner: AdView) {
    LifecycleResumeEffect(banner) {
        banner.resume()
        onPauseOrDispose { banner.pause() }
    }
    AndroidView(factory = { banner }, modifier = Modifier.fillMaxWidth())
}

@Composable
internal fun HomeScreen(
    detecting: Boolean,
    onDetection: () -> Unit,
    onSettings: () -> Unit,
    onDestination: (String) -> Unit,
    onDebugMode: (() -> Unit)? = null,
    banner: @Composable () -> Unit = {},
) {
    val appTitle = stringResource(R.string.app_name)
    HomeLayout(
        gridModifier = Modifier.testTag("homeCards"),
        background = {
            AndroidView(factory = { View(it).apply { setBackgroundResource(R.drawable.ic_bgg) } },
                modifier = Modifier.fillMaxSize())
        },
        topBar = {
            Row(Modifier.fillMaxWidth().shadow(4.dp).background(colorResource(R.color.ColorPrimary))
                .windowInsetsPadding(WindowInsets.statusBars).heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically) {
                AndroidView(factory = { context ->
                    AppCompatTextView(ContextThemeWrapper(context, R.style.AppTheme_AppBarOverlay)).apply {
                        setTextAppearance(androidx.appcompat.R.style.TextAppearance_Widget_AppCompat_Toolbar_Title)
                        typeface = androidx.core.content.res.ResourcesCompat.getFont(context, dev.mymada.ui.R.font.opensans_hebrew)
                        setTextColor(android.graphics.Color.WHITE)
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                }, update = { it.text = appTitle },
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag("homeTitle")
                        .then(if (onDebugMode == null) Modifier else Modifier.clickable(
                            onClickLabel = stringResource(R.string.debug_choose), onClick = onDebugMode))
                        .padding(start = 16.dp)
                        .semantics { text = AnnotatedString(appTitle) })
                DetectionActions(detecting, onDetection, onSettings)
            }
        },
        gridBackground = {
            dev.mymada.ui.HomeBackdrop(primaryColor = colorResource(R.color.ColorPrimary),
                startColor = Color(0xff1f425f))
        },
        banner = {
            // Approved empty-ad policy: reserve space, exposing the artwork when no ad loads.
            Box(Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("homeBanner")) { banner() }
        },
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

@Composable
private fun HomeTile(label: Int, image: Int, onClick: () -> Unit) {
    HomeTile(stringResource(label), painterResource(image), iconTint = Color(0xFFBD0000), onClick = onClick)
}

@Preview(name = "English", locale = "en", showBackground = true)
@Preview(name = "Hebrew RTL large text", locale = "he", fontScale = 1.5f, showBackground = true)
@Preview(name = "English landscape", locale = "en", widthDp = 640, heightDp = 360)
@Composable
private fun HomePreview() {
    atlow.chemi.mymada.ui.AppTheme { HomeScreen(false, {}, {}, {}) }
}
