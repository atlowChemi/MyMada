package atlow.chemi.mymada

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.viewinterop.AndroidView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentPagerAdapter
import androidx.viewpager.widget.ViewPager
import atlow.chemi.mymada.fragments.MainActivity1
import atlow.chemi.mymada.fragments.MainActivity2
import atlow.chemi.mymada.fragments.MainActivity3
import atlow.chemi.mymada.helpers.LocalHelper
import atlow.chemi.mymada.integrations.PushDestination
import atlow.chemi.mymada.integrations.observePushEntry
import atlow.chemi.mymada.settings.DetectionControls
import atlow.chemi.mymada.settings.DetectionStateEffect
import atlow.chemi.mymada.ui.DetectionActions

class MokedPage : AppCompatActivity() {
    private var selected by mutableIntStateOf(1)
    private var prompt by mutableStateOf(false)
    private lateinit var detection: MenuItem
    private lateinit var pager: ViewPager
    private fun page(index: Int) = if (SettingsPage.isRTL()) 2 - index else index
    fun selectPage(index: Int, smooth: Boolean = false) {
        require(index in 0..2)
        pager.setCurrentItem(page(index), smooth)
    }
    val currentPage: Int get() = selected
    private val preferences by lazy { getSharedPreferences("Settings", 0) }
    override fun attachBaseContext(base: Context) = super.attachBaseContext(LocalHelper.onAttach(base))
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        observePushEntry(PushDestination.DISPATCH, savedInstanceState)
        if (!preferences.getBoolean("realM", false)) {
            val official = packageManager.getLaunchIntentForPackage("com.groboot.mdaemergency")
            if (official == null || packageManager.queryIntentActivities(official, PackageManager.MATCH_DEFAULT_ONLY).isEmpty()) {
                startActivity(Intent(this, lockPage::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                finish()
                return
            }
        }
        val label = packageManager.getActivityInfo(componentName, PackageManager.GET_META_DATA).labelRes
        if (label != 0) setTitle(label)
        enableEdgeToEdge()
        val menu = PopupMenu(this, View(this)).menu
        menuInflater.inflate(R.menu.popup_menu, menu)
        detection = menu.findItem(R.id.one).apply { isCheckable = true }
        prompt = savedInstanceState?.getBoolean("dispatch-region-prompt") ?: !preferences.getBoolean("pickedMoked", false)
        pager = ViewPager(this).apply {
            id = R.id.viewpager
            setBackgroundResource(R.drawable.ic_bgg)
        }
        // Native pager is the fragment-state/swipe bridge. Host bars and prompt are Compose.
        // The outer CoordinatorLayout owns system bars; prevent pre-R redispatch loops.
        if (Build.VERSION.SDK_INT < 30) pager.setOnApplyWindowInsetsListener { _, insets -> insets.consumeSystemWindowInsets().consumeStableInsets() }
        val pages = listOf(MainActivity1(), MainActivity2(), MainActivity3())
        pager.adapter = object : FragmentPagerAdapter(supportFragmentManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {
            override fun getCount() = pages.size
            override fun getItem(position: Int): Fragment = pages[page(position)]
        }
        // Reverse physical pages for RTL instead of mirrored Views, which yield zero
        // accessibility bounds for Compose descendants on API24.
        if (savedInstanceState == null) selectPage(if (intent.getBooleanExtra("msg", false)) 0 else 1)
        selected = page(pager.currentItem)
        pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) { selected = page(position) }
        })
        setContent {
          Column(Modifier.fillMaxSize().background(colorResource(R.color.ColorPrimary))
              .windowInsetsPadding(WindowInsets.safeDrawing)) {
            var detecting by remember { mutableStateOf(preferences.getBoolean("Mapp", false)) }
            DetectionStateEffect(preferences, detection) { detecting = it }
            atlow.chemi.mymada.integrations.IntegrationTheme {
                val background = colorResource(R.color.ColorPrimary)
                val foreground = colorResource(R.color.White)
                Column(Modifier.background(background)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        IconButton(onClick = { finish() }) { Icon(painterResource(dev.mymada.ui.R.drawable.ic_back), contentDescription = getString(androidx.appcompat.R.string.abc_action_bar_up_description), tint = foreground) }
                        Text(title.toString(), color = foreground, fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, modifier = Modifier.weight(1f).padding(start = 24.dp))
                        DetectionActions(detecting,
                            { DetectionControls.toggle(this@MokedPage, detection) },
                            { startActivity(Intent(this@MokedPage, SettingsPage::class.java)) },
                            detectionModifier = Modifier.testTag("dispatch-detection"),
                            settingsModifier = Modifier.testTag("dispatch-settings"))
                    }
                    @Suppress("DEPRECATION")
                    TabRow(selectedTabIndex = selected, containerColor = background, contentColor = foreground,
                        divider = {}, indicator = { positions ->
                            Box(Modifier.tabIndicatorOffset(positions[selected]).fillMaxWidth().height(2.dp).background(foreground))
                        }) {
                        listOf(R.string.button_a, R.string.button_b, R.string.button_i).forEachIndexed { index, labelId ->
                            var tabWidth by remember { mutableIntStateOf(0) }
                            Tab(selected == index, onClick = { selectPage(index, true) }, modifier = Modifier.heightIn(min = 48.dp).onSizeChanged { tabWidth = it.width }.testTag("dispatch-tab-$index"),
                                selectedContentColor = foreground, unselectedContentColor = foreground.copy(alpha = .7f)) {
                                Box(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 12.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                    val label = getString(labelId).uppercase()
                                    val style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, lineHeight = 18.sp)
                                    val width = androidx.compose.ui.text.rememberTextMeasurer().measure(label, style).size.width
                                    // TabLayout reduces a label from 14sp to 12sp when it would wrap.
                                    val nativePadding = with(androidx.compose.ui.platform.LocalDensity.current) { 32.dp.roundToPx() }
                                    Text(label, style = style, fontSize = if (tabWidth > 0 && width > tabWidth - nativePadding) 12.sp else 14.sp,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                }
                            }
                        }
                    }
                }
                if (prompt) atlow.chemi.mymada.ui.AppAlertDialog(onDismissRequest = { prompt = false }, title = getString(R.string.pickMokTtl), text = { Text(getString(R.string.pickMokTxt)) },
                    dismissButton = { TextButton(onClick = { prompt = false }, modifier = Modifier.testTag("dispatch-region-skip")) { Text(getString(R.string.skip)) } },
                    confirmButton = { TextButton(onClick = {
                        prompt = false
                        startActivity(Intent(this@MokedPage, SettingsPage::class.java).putExtra("pickMoked", true))
                    }) { Text(getString(R.string.goToSet)) } })
            }
            if (atlow.chemi.mymada.integrations.DispatchConfiguration.phone(this@MokedPage, 0) == null) {
                Row(Modifier.fillMaxWidth().background(colorResource(R.color.White)).padding(12.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(getString(R.string.dispatchConfigurationUnavailable), Modifier.weight(1f).testTag("dispatch-configuration-status"))
                    TextButton(onClick = {
                        atlow.chemi.mymada.integrations.DispatchConfiguration.retry(application)
                    }, modifier = Modifier.testTag("dispatch-configuration-retry")) { Text(getString(R.string.dispatchConfigurationRetry)) }
                }
            }
            AndroidView(factory = { pager }, modifier = Modifier.fillMaxWidth().weight(1f))
          }
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("dispatch-region-prompt", prompt)
        super.onSaveInstanceState(outState)
    }
}
