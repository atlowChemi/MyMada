package atlow.mymadaadmin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import atlow.mymadaadmin.AdminDestination.*
import dev.mymada.ui.*

private val tabs = listOf(null, ChatAdmin, AdminCodes, More)

@Composable
internal fun AdminTabs(route: AdminDestination?, select: (AdminDestination?) -> Unit) {
    AppNavigationBar(
        labels = listOf(R.string.nav_home, R.string.nav_chats, R.string.nav_requests, R.string.nav_more)
            .map { stringResource(it) },
        selectedIndex = tabs.indexOf(route),
        onSelect = { select(tabs[it]) },
        modifier = Modifier.testTag("admin-tabs"),
    ) { index ->
        Icon(painterResource(tabs[index]?.image ?: R.drawable.nav_home), null, Modifier.size(24.dp))
    }
}

@Composable
internal fun AdminLanding(unread: Int, select: (AdminDestination?) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Scaffold(
        topBar = { AppTopBar(stringResource(R.string.app_name)) },
        bottomBar = { AdminTabs(null, select) },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize().testTag("home-grid"),
            contentPadding = PaddingValues(horizontal = AppSpacing.large, vertical = AppSpacing.small),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.small),
        ) {
            item(key = ChatAdmin.name) {
                AppHomeHero(stringResource(R.string.nav_chats), ChatAdmin.image, { select(ChatAdmin) },
                    Modifier.testTag(ChatAdmin.name),
                    subtitle = if (unread > 0) stringResource(R.string.chat_unread_count, unread) else null)
            }
            item(key = "access") {
                AppHomeSection(stringResource(R.string.home_access)) {
                    Tile(AdminCodes, R.string.home_codes, colors.secondaryContainer, select)
                    Tile(AdminUsers, R.string.home_users, colors.primaryContainer, select)
                }
            }
            item(key = "medical") {
                AppHomeSection(stringResource(R.string.home_medical), gap = 1.dp) {
                    Tile(dicAdmin, R.string.home_dictionary, colors.tertiaryContainer, select, R.string.home_terms,
                        position = TilePosition.Start)
                    Tile(VitalsAdmin, R.string.home_vitals, colors.tertiaryContainer, select, R.string.home_ranges,
                        position = TilePosition.End)
                }
            }
            item(key = FakeCall.name) {
                AppSimulationButton(stringResource(R.string.home_simulation), stringResource(R.string.home_check),
                    R.drawable.simulator, { select(FakeCall) }, Modifier.testTag(FakeCall.name))
            }
        }
    }
}

@Composable
private fun RowScope.Tile(destination: AdminDestination, title: Int, container: Color,
    select: (AdminDestination?) -> Unit, subtitle: Int? = null,
    position: TilePosition = TilePosition.Single) {
    AppHomeTile(stringResource(title), destination.image, container, { select(destination) },
        Modifier.testTag(destination.name), subtitle?.let { stringResource(it) }, position)
}

@Composable
internal fun AdminMore(identity: String?, select: (AdminDestination?) -> Unit, back: () -> Unit, openProfile: () -> Unit) {
    var licenses by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val title = stringResource(R.string.my_account)
    val licenseTitle = stringResource(dev.mymada.ui.R.string.open_source_licenses)
    if (licenses) {
        BackHandler { licenses = false }
        AppLicensesPage(stringResource(R.string.back)) { licenses = false }
        return
    }
    Scaffold(
        topBar = { AppTopBar(stringResource(R.string.nav_more),
            navigationIcon = { AppBackButton(stringResource(R.string.back), Modifier.testTag("back"), back) }) },
        bottomBar = { AdminTabs(More, select) },
    ) { padding ->
        val content = Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding().padding(horizontal = 16.dp)
        Column(content.verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AppMenuRow(title, R.drawable.account, openProfile, Modifier.testTag("my-account"), identity)
            AppMenuRow(licenseTitle, R.drawable.licenses, { licenses = true }, Modifier.testTag("licenses"))
            FilledTonalButton(onClick = { confirm = true }, shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(LogOut.name),
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer)) {
                Text(stringResource(R.string.logout), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        }
    }
    if (confirm) AppConfirmation(stringResource(R.string.logout), stringResource(R.string.logout_prompt),
        stringResource(R.string.logout), stringResource(R.string.requests_cancel),
        onConfirm = { confirm = false; select(LogOut) }, onDismiss = { confirm = false })
}

@Composable
internal fun ProfilePage(profile: AdminProfile, uid: String?, email: String?, grants: Set<String>, authorized: Boolean, back: () -> Unit) {
    Scaffold(
        topBar = { AppTopBar(stringResource(R.string.my_account),
            navigationIcon = { AppBackButton(stringResource(R.string.back), Modifier.testTag("back"), back) }) },
        bottomBar = {
            AppPrimaryButton(stringResource(R.string.users_save_name), profile::save,
                Modifier.navigationBarsPadding().imePadding().padding(16.dp).testTag("profile-save"),
                enabled = authorized && profile.canSave)
        }
    ) { padding ->
        ProfileContent(profile, uid, email, grants, authorized,
            Modifier.padding(padding).fillMaxSize().padding(horizontal = 16.dp).testTag("profile-page"))
    }
}

@Composable
private fun ProfileContent(profile: AdminProfile, uid: String?, email: String?, grants: Set<String>, authorized: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Surface(color = colors.tertiaryContainer, shape = MaterialTheme.shapes.medium) {
                Icon(painterResource(R.drawable.account), null, Modifier.padding(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(profile.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.users_unnamed),
                    fontWeight = FontWeight.Bold)
                email?.let { Text(displayEmail(it), color = colors.onSurfaceVariant) }
            }
            if (uid != null) AppBadge(stringResource(R.string.users_you), modifier = Modifier.testTag("user-badge-$uid"))
        }
        if (profile.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        profile.error?.let {
            AppStatus(stringResource(it), isError = true)
            if (profile.name == null) TextButton(onClick = profile::load, enabled = authorized) { Text(stringResource(R.string.retry)) }
        }
        AppTextField(profile.draft, { if (it.length <= 200) profile.draft = it },
            enabled = authorized && !profile.busy && profile.name != null, singleLine = true,
            label = stringResource(R.string.users_name), modifier = Modifier.testTag("profile-name"))
        Surface(color = colors.secondaryContainer, shape = MaterialTheme.shapes.medium) {
            Text(stringResource(R.string.users_self), Modifier.fillMaxWidth().padding(12.dp))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            (mapOf("chat:view" to R.string.permission_chat_view) + adminPermissionLabels).forEach { (grant, label) ->
                if (grant in grants) AppBadge(stringResource(label), modifier = Modifier.testTag("profile-grant-$grant"))
            }
        }
    }
}
