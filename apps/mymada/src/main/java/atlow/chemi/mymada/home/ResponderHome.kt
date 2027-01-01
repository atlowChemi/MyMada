package atlow.chemi.mymada.home

import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import atlow.chemi.mymada.HomePage
import atlow.chemi.mymada.InfoActivityKt
import atlow.chemi.mymada.R
import atlow.chemi.mymada.UtillitiesAndTools
import atlow.chemi.mymada.calls.ListenerAccess
import atlow.chemi.mymada.documents.DocumentKind
import atlow.chemi.mymada.documents.pageCount
import atlow.chemi.mymada.permissions.NotificationPermission
import atlow.chemi.mymada.recieversAndServices.MetroService
import dev.mymada.ui.*
import dev.mymada.ui.R as UiR
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class Shortcut(val route: Int, val label: Int, val image: Int) {
    Oxygen(R.id.oxygenCalc, R.string.button_g, R.drawable.home_cylinder),
    Pulse(R.id.pulseCalc, R.string.button_c, R.drawable.home_timer),
    Contractions(R.id.contractionCalc, R.string.button_f, R.drawable.home_clock),
    Vitals(R.id.vitalCalc, R.string.button_e, UiR.drawable.ic_vitals),
    Apgar(R.id.apgarCalc, R.string.button_ag, R.drawable.home_baby),
    Glasgow(R.id.glazgowCalc, R.string.button_gl, R.drawable.home_brain),
    Dictionary(R.id.dictionary, R.string.button_dict, UiR.drawable.ic_dictionary_book),
    Death(R.id.death, R.string.home_death, R.drawable.home_guide),
}

@Composable
internal fun ResponderHome(activity: HomePage, detecting: Boolean, toggle: () -> Unit,
    settings: () -> Unit, debug: (() -> Unit)?, open: (String) -> Unit, banner: @Composable () -> Unit) {
    val prefs = remember { activity.getSharedPreferences("Settings", 0) }
    val dark = isSystemInDarkTheme()
    DisposableEffect(dark) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        bars.isAppearanceLightStatusBars = !dark
        onDispose { bars.isAppearanceLightStatusBars = false }
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(tab != 0) { tab = 0 }
    val labels = listOf(R.string.home_tab, R.string.tools_tab, R.string.reports_tab, R.string.more_tab)
        .map { stringResource(it) }
    val icons = listOf(UiR.drawable.nav_home, R.drawable.nav_tools, R.drawable.home_headset, UiR.drawable.nav_more)
    val colors = MaterialTheme.colorScheme
    val running = MetroService.running
    fun tool(id: Int) {
        activity.startActivity(Intent(activity, UtillitiesAndTools::class.java).putExtra("homeTool", id))
    }
    var outputs by remember { mutableStateOf(false) }
    var cached by remember { mutableStateOf(emptySet<DocumentKind>()) }
    var resumed by remember { mutableStateOf(false) }
    // Resolve preference and grants in the same frame so enabling never inserts a provisional warning.
    val access = remember(detecting, resumed) {
        detecting && NotificationPermission.granted(activity) && ListenerAccess.selected(activity) != null
    }
    LifecycleResumeEffect(Unit) {
        outputs = prefs.getBoolean("not", true) || prefs.getBoolean("win", true)
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    LaunchedEffect(resumed) {
        if (!resumed) return@LaunchedEffect
        cached = withContext(Dispatchers.IO) {
            DocumentKind.entries.filterTo(mutableSetOf()) { kind ->
                val file = File(activity.filesDir, "documents/${kind.objectName}")
                file.isFile && runCatching { pageCount(file) > 0 }.getOrDefault(false)
            }
        }
    }
    Scaffold(topBar = {
        Row(Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 64.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (tab == 0 && LocalDensity.current.fontScale <= 1.3f) {
                Icon(painterResource(R.drawable.home_heart), null, Modifier.size(26.dp), tint = colors.secondary)
            }
            val fullTitle = if (tab == 0) stringResource(R.string.app_name) else labels[tab]
            Box(Modifier.weight(1f).heightIn(min = 48.dp).testTag("homeTitle")
                .then(if (debug == null) Modifier else Modifier.clickable(
                    onClickLabel = stringResource(R.string.debug_choose), onClick = debug))
                .padding(horizontal = 6.dp), contentAlignment = Alignment.CenterStart) {
                Text(if (tab == 0) stringResource(R.string.home_compact) else fullTitle,
                    Modifier.clearAndSetSemantics { contentDescription = fullTitle },
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            val status = stringResource(if (access) R.string.home_on else R.string.home_off)
            val accents = LocalAppAccents.current
            Surface(onClick = toggle, color = if (access) accents.success else colors.surfaceVariant,
                contentColor = if (access) accents.onSuccess else colors.onSurfaceVariant,
                shape = CircleShape, modifier = Modifier.semantics {
                    toggleableState = if (access) ToggleableState.On else ToggleableState.Off
                }) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val compact = LocalDensity.current.fontScale > 1.3f
                    Icon(painterResource(if (access) R.drawable.home_bell else R.drawable.home_bell_off),
                        if (compact) status else null, Modifier.size(20.dp))
                    if (!compact) Text(status, Modifier.padding(start = 5.dp),
                        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
            }
            IconButton(onClick = settings) {
                Icon(painterResource(R.drawable.home_settings), stringResource(R.string.action_settings))
            }
        }
    }, bottomBar = {
        AppNavigationBar(labels, tab, { if (it == 2) open("mok") else tab = it },
            persistentControls = {
                if (tab == 0) {
                    HorizontalDivider()
                    Column(Modifier.fillMaxWidth().background(colors.surfaceVariant)
                        .padding(vertical = 10.dp).testTag("fixedAd"), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.home_ad), style = MaterialTheme.typography.labelSmall)
                        Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceContainer) {
                            Box(Modifier.widthIn(max = 320.dp).fillMaxWidth().height(50.dp)) { banner() }
                        }
                    }
                }
            }) { Icon(painterResource(icons[it]), null, Modifier.size(24.dp)) }
    }) { padding ->
        key(tab) {
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (tab) {
                    0 -> {
                        CprHero(activity, running, resumed)
                        if (detecting && !access) AppMenuRow(stringResource(R.string.permission_guide_title),
                            R.drawable.home_bell_off, toggle, subtitle = stringResource(R.string.permission_guide_continue))
                        var slots by remember {
                            val saved = prefs.getString("home_shortcuts", null)?.split(",")
                                ?.mapNotNull { name -> Shortcut.entries.find { it.name == name } }?.distinct()
                            mutableStateOf(saved?.takeIf { it.size == 2 } ?: listOf(Shortcut.Oxygen, Shortcut.Pulse))
                        }
                        var editing by remember { mutableStateOf(false) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.home_mine), Modifier.weight(1f).semantics { heading() },
                                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            TextButton(onClick = { editing = true }) {
                                Icon(painterResource(UiR.drawable.ic_pencil), null, Modifier.size(17.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.edit), fontWeight = FontWeight.Bold)
                            }
                        }
                        ShortcutRow(slots, ::tool)
                        if (editing) ShortcutEditor(slots, { editing = false }) { selected ->
                            prefs.edit().putString("home_shortcuts", selected.joinToString(",") { it.name }).apply()
                            slots = selected
                            editing = false
                        }
                        Protocols(cached, includeDeath = false, open = ::tool)
                        AppSimulationButton(stringResource(R.string.home_simulate),
                            stringResource(if (!access) R.string.home_off else if (!outputs) R.string.APP_reco_off else R.string.home_setup),
                            UiR.drawable.simulator, { open("tes") }, Modifier.fillMaxWidth().testTag("homeSimulator"),
                            enabled = access && outputs)
                    }
                    1 -> {
                        AppHomeSection(stringResource(R.string.home_timers)) {
                            AppHomeTile(stringResource(R.string.home_cpr), R.drawable.home_heart,
                                colors.secondaryContainer, { tool(R.id.metronome) })
                        }
                        ShortcutRow(listOf(Shortcut.Pulse, Shortcut.Contractions), ::tool)
                        Text(stringResource(R.string.home_calculators), Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        ShortcutRow(listOf(Shortcut.Oxygen, Shortcut.Vitals), ::tool)
                        ShortcutRow(listOf(Shortcut.Apgar, Shortcut.Glasgow), ::tool)
                        Protocols(cached, includeDeath = true, open = ::tool)
                        ShortcutRow(listOf(Shortcut.Dictionary), ::tool)
                    }
                    3 -> {
                        AppMenuRow(stringResource(R.string.action_settings), R.drawable.home_settings, settings)
                        AppMenuRow(stringResource(R.string.home_contact), UiR.drawable.ic_chats, { open("con") })
                        AppMenuRow(stringResource(R.string.home_about), R.drawable.home_info, {
                            activity.startActivity(Intent(activity, InfoActivityKt::class.java)
                                .putExtra("fromRedesignedHome", true))
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutRow(slots: List<Shortcut>, open: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (slot in slots) {
            val color = when (slot) {
                Shortcut.Contractions, Shortcut.Pulse -> colors.secondaryContainer
                Shortcut.Dictionary, Shortcut.Death -> colors.tertiaryContainer
                else -> colors.primaryContainer
            }
            AppHomeTile(stringResource(slot.label), slot.image, color, { open(slot.route) })
        }
    }
}

@Composable
private fun Protocols(cached: Set<DocumentKind>, includeDeath: Boolean, open: (Int) -> Unit) {
    val fill = MaterialTheme.colorScheme.tertiaryContainer
    val offline = stringResource(R.string.home_offline)
    val third = includeDeath && LocalDensity.current.fontScale <= 1.3f
    AppHomeSection(stringResource(if (includeDeath) R.string.home_medical else R.string.home_protocols), gap = 2.dp) {
        AppHomeTile("ALS", R.drawable.home_book, fill, { open(R.id.als) },
            subtitle = offline.takeIf { DocumentKind.ALS in cached }, position = TilePosition.Start)
        AppHomeTile("BLS", R.drawable.home_book, fill, { open(R.id.bls) },
            subtitle = offline.takeIf { DocumentKind.BLS in cached },
            position = if (third) TilePosition.Middle else TilePosition.End)
        if (third) AppHomeTile(stringResource(R.string.home_death), R.drawable.home_guide, fill, { open(R.id.death) },
            subtitle = offline.takeIf { DocumentKind.KUNTRES in cached }, position = TilePosition.End)
    }
    if (includeDeath && !third) ShortcutRow(listOf(Shortcut.Death), open)
}

@Composable
private fun ShortcutEditor(slots: List<Shortcut>, dismiss: () -> Unit, save: (List<Shortcut>) -> Unit) {
    var chosen by remember { mutableStateOf(slots) }
    AlertDialog(onDismissRequest = dismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = {
            Text(stringResource(R.string.home_pick), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (item in Shortcut.entries) {
                    val selected = item in chosen
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(selected,
                        enabled = selected || chosen.size < 2, role = Role.Checkbox,
                        onValueChange = { chosen = if (it) chosen + item else chosen - item }),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(selected, null, enabled = selected || chosen.size < 2)
                        Text(stringResource(item.label), Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = {
            Column {
                AppPrimaryButton(stringResource(R.string.save), { save(chosen) }, enabled = chosen.size == 2)
                TextButton(dismiss, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.ret), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold)
                }
            }
        })
}

@Composable
private fun CprHero(activity: HomePage, running: Boolean, resumed: Boolean) {
    val accents = LocalAppAccents.current
    val launch = {
        activity.startActivity(Intent(activity, UtillitiesAndTools::class.java)
            .putExtra("homeTool", R.id.metronome).putExtra("start", !running))
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = accents.action, contentColor = Color.White) {
        Row(Modifier.fillMaxWidth().heightIn(min = 130.dp).appHeroBackground()
            .then(if (!running) Modifier.clickable(onClick = launch) else Modifier)
            .padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).then(if (running) Modifier.clickable(onClick = launch) else Modifier)) {
                if (running) {
                    val start = remember(resumed) { activity.getSharedPreferences("metronome", 0).getLong("start", 0) }
                    var seconds by remember { mutableLongStateOf(0) }
                    LaunchedEffect(start, resumed) {
                        while (resumed && start > 0) {
                            seconds = (SystemClock.elapsedRealtime() - start).coerceAtLeast(0) / 1000
                            delay(500)
                        }
                    }
                    Text(stringResource(R.string.home_running), fontWeight = FontWeight.Bold)
                    Text("%02d:%02d".format(seconds / 60, seconds % 60),
                        style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                } else {
                    Text(stringResource(R.string.home_metro), style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.home_for_cpr), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold)
                }
            }
            if (LocalDensity.current.fontScale <= 1.1f) {
                Canvas(Modifier.width(if (running) 44.dp else 74.dp).height(48.dp)) {
                    val points = listOf(0f to .5f, .2f to .5f, .29f to .34f, .4f to .68f,
                        .52f to .04f, .65f to .94f, .77f to .4f, .85f to .5f, 1f to .5f)
                    points.map { (x, y) -> Offset(x * size.width, y * size.height) }.zipWithNext { a, b ->
                        drawLine(Color.White.copy(alpha = .55f), a, b, 2.dp.toPx())
                    }
                }
            }
            if (running) {
                Button({ MetroService.stop(activity) }, Modifier.heightIn(min = 68.dp),
                    colors = ButtonDefaults.buttonColors(Color.White, Color(0xffa51931))) {
                    Text(stringResource(R.string.MetroStop), fontWeight = FontWeight.Bold)
                }
            } else {
                Surface(shape = CircleShape, color = accents.heroIcon, contentColor = accents.onHeroIcon) {
                    Icon(painterResource(R.drawable.home_play), stringResource(R.string.home_start),
                        Modifier.padding(18.dp).size(34.dp))
                }
            }
        }
    }
}
