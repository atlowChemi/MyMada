package atlow.mymadaadmin

import android.app.UiModeManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.firebase.analytics.FirebaseAnalytics
import dev.mymada.ui.AppBrand
import dev.mymada.ui.MyMadaTheme
import dev.mymada.ui.AppAppearance
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions

enum class AdminDestination(val title: Int, val image: Int) {
    FakeCall(R.string.fake_call, R.drawable.fake_call),
    AdminUsers(R.string.admin_users, R.drawable.admin_users),
    AdminCodes(R.string.admin_codes, R.drawable.admin_codes),
    VitalsAdmin(R.string.admin_vitals, dev.mymada.ui.R.drawable.ic_vitals),
    ChatAdmin(R.string.chat_admin, dev.mymada.ui.R.drawable.ic_chats),
    dicAdmin(R.string.dictionary_admin, dev.mymada.ui.R.drawable.ic_dictionary_book),
    LogOut(R.string.logout, R.drawable.logout),
    More(R.string.nav_more, dev.mymada.ui.R.drawable.nav_more),
}

/** Session-owned presentation only; never restored for another identity or after denial. */
internal class AdminNavigation {
    var route by mutableStateOf<AdminDestination?>(null)
    var requests by mutableStateOf<ActivationRequests?>(null)
    var users by mutableStateOf<AdminUsers?>(null)
    var profile by mutableStateOf<AdminProfile?>(null)
    var profileDraft: AdminProfile? = null
    var invitations by mutableStateOf<AdminInvitations?>(null)
    var chats by mutableStateOf<AdminChats?>(null)
    var unread by mutableStateOf<AdminUnread?>(null)
    var vitals by mutableStateOf<AdminVitals?>(null)
    var dictionary by mutableStateOf<AdminDictionary?>(null)
    fun navigate(destination: AdminDestination?) {
        route = destination
        requests = null
        users = null
        profile = null
        profileDraft = null
        invitations = null
        chats = null
        vitals = null
        dictionary = null
    }
    fun clear() {
        unread = null
        navigate(null)
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var session: AdminSession
    private var retainedSession = false
    private var leftForeground = false
    private var invalidInvitation by mutableStateOf(false)
    private var pendingAlert by mutableStateOf<AdminAlert?>(null)
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val googleResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val token = runCatching { GoogleSignIn.getSignedInAccountFromIntent(result.data).result.idToken }.getOrNull()
        if (token != null) session.login(token)
        else if (result.resultCode != RESULT_CANCELED) session.signInUnavailable()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AdminTheme)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        session = sessionOverride ?: AdminFirebase.session(application)
        receiveIntent(intent)
        retainedSession = lastCustomNonConfigurationInstance === session
        val log: (String, Bundle) -> Unit = traceOverride ?: if (BuildConfig.DEBUG) {
            { event, parameters -> Log.d("AdminAnalytics", "$event $parameters") }
        } else {
            FirebaseAnalytics.getInstance(this)::logEvent
        }
        val display = getSharedPreferences("admin-display", MODE_PRIVATE)
        setContent {
            var appearance by remember {
                val saved = display.getString("appearance", null)
                mutableStateOf(AppAppearance.entries.firstOrNull { it.name == saved } ?: AppAppearance.System)
            }
            val dark = appearance.isDark()
            // Android draws the next starting window before Compose can read our preference.
            LaunchedEffect(appearance) {
                if (Build.VERSION.SDK_INT >= 31) {
                    getSystemService(UiModeManager::class.java).setApplicationNightMode(when (appearance) {
                        AppAppearance.System -> UiModeManager.MODE_NIGHT_AUTO
                        AppAppearance.Light -> UiModeManager.MODE_NIGHT_NO
                        AppAppearance.Dark -> UiModeManager.MODE_NIGHT_YES
                    })
                }
            }
            LaunchedEffect(dark) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            MyMadaTheme(AppBrand.Admin, darkTheme = dark) {
                val login = {
                    val google = GoogleSignIn.getClient(this,
                        GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                            .requestIdToken(getString(R.string.default_web_client_id)).requestEmail().build())
                    google.signOut().addOnSuccessListener { googleResult.launch(google.signInIntent) }
                        .addOnFailureListener { session.signInUnavailable() }
                    Unit
                }
                if (session.invitation != null) {
                    InvitationAcceptanceScreen(session, login)
                } else if (session.state == LoginState.Ready || session.state == LoginState.Rechecking) key(session.uid) {
                    LaunchedEffect(pendingAlert, session.state) {
                        val alert = pendingAlert ?: return@LaunchedEffect
                        if (session.state == LoginState.Ready) {
                            pendingAlert = null
                            if (session.navigation.route != alert.destination || alert != AdminAlert.Chat)
                                session.navigation.navigate(alert.destination)
                            if (alert == AdminAlert.Dictionary && "dictionary:view" in session.grants) {
                                session.navigation.dictionary = dictionaryStore().apply { select(DictionaryFilter.Pending) }
                            }
                        }
                    }
                    AdminHome(log, { session.logout() }, requestsOverride ?: {
                        AdminRequestsBackend(application, requireNotNull(session.account()))
                    }, authorized = session.state == LoginState.Ready, users = usersOverride ?: {
                        AdminUsersApi(AdminApi(requireNotNull(session.account())))
                    }, navigation = session.navigation, currentUid = session.uid,
                        accountEmail = session.account()?.email,
                        appearance = appearance, setAppearance = {
                            display.edit().putString("appearance", it.name).apply()
                            appearance = it
                        },
                        grants = session.grants,
                        dictionary = if ("dictionary:view" in session.grants) ::dictionaryStore else null,
                        dictionaryApprove = "dictionary:approve" in session.grants,
                        vitals = if ("vitals:write" in session.grants) ({
                            AdminVitals(AdminApi(requireNotNull(session.account()))::call)
                        }) else null,
                        invitations = invitationsOverride ?: {
                            AdminInvitationsApi(AdminApi(requireNotNull(session.account())))
                        }, chats = chatsOverride ?: if (sessionOverride != null) null else ({
                            AdminChatsApi(application, requireNotNull(session.account()))
                        }))
                    if (session.state == LoginState.Rechecking) Dialog(onDismissRequest = {},
                        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
                        Surface(shape = MaterialTheme.shapes.medium, modifier = Modifier.testTag("session-rechecking")) {
                            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator()
                                Text(stringResource(R.string.login_checking))
                            }
                        }
                    }
                } else Surface { LoginScreen(session, login) }
                if (invalidInvitation) {
                    AlertDialog(onDismissRequest = { invalidInvitation = false },
                        text = { Text(stringResource(R.string.invites_invalid_link)) },
                        confirmButton = { TextButton(onClick = { invalidInvitation = false }) {
                            Text(stringResource(R.string.invites_cancel))
                        } })
                }
            }
        }
    }

    private fun dictionaryStore() = dictionaryOverride?.invoke()
        ?: AdminDictionary(AdminApi(requireNotNull(session.account()))::call)

    private fun receiveIntent(intent: android.content.Intent) {
        AdminAlert.entries.find { it.action == intent.action }?.let {
            pendingAlert = it
            intent.action = android.content.Intent.ACTION_MAIN
            return
        }
        if (intent.action != android.content.Intent.ACTION_VIEW) return
        val link = AdminInvitationLink.parse(intent.data)
        if (link != null) { session.openInvitation(link); invalidInvitation = false }
        else invalidInvitation = true
        // Keep the secret only in session memory across login/recreation, not analytics or saved state.
        intent.data = null
        intent.action = android.content.Intent.ACTION_MAIN
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        receiveIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        if (!retainedSession && sessionOverride == null && android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        if (!retainedSession || session.account() == null) session.refresh()
        retainedSession = false
        leftForeground = false
    }

    override fun onStop() {
        if (!isChangingConfigurations) leftForeground = true
        super.onStop()
    }

    // A deferred rotation after backgrounding must not bypass the foreground recheck.
    override fun onRetainCustomNonConfigurationInstance(): Any? = if (leftForeground) null else session

    companion object {
        // Same injected event-sink pattern as MyMada's SdkAnalytics.
        internal var traceOverride: ((String, Bundle) -> Unit)? = null
        internal var sessionOverride: AdminSession? = null
        internal var requestsOverride: (() -> ActivationRequestsBackend)? = null
        internal var usersOverride: (() -> AdminUsersBackend)? = null
        internal var invitationsOverride: (() -> AdminInvitationsBackend)? = null
        internal var chatsOverride: (() -> AdminChatsBackend)? = null
        internal var dictionaryOverride: (() -> AdminDictionary)? = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdminHome(log: (String, Bundle) -> Unit, logout: () -> Unit = {},
    requests: (() -> ActivationRequestsBackend)? = null, authorized: Boolean = true,
    users: (() -> AdminUsersBackend)? = null,
    navigation: AdminNavigation = remember { AdminNavigation() }, currentUid: String? = null,
    accountEmail: String? = null, grants: Set<String> = emptySet(),
    appearance: AppAppearance = AppAppearance.System, setAppearance: (AppAppearance) -> Unit = {},
    vitals: (() -> AdminVitals)? = null,
    dictionary: (() -> AdminDictionary)? = null,
    dictionaryApprove: Boolean = false,
    invitations: (() -> AdminInvitationsBackend)? = null,
    chats: (() -> AdminChatsBackend)? = null) {
    val route = navigation.route
    if (authorized && route == AdminDestination.dicAdmin && navigation.dictionary == null) {
        navigation.dictionary = dictionary?.invoke()
    }
    val directory = navigation.dictionary?.takeIf { it.detail == null }
    if (authorized && route == AdminDestination.VitalsAdmin && navigation.vitals == null) {
        navigation.vitals = vitals?.invoke()
    }
    var requestStore by navigation::requests
    var userStore by navigation::users
    if (authorized && route == AdminDestination.AdminUsers && users != null && userStore == null) {
        lateinit var owner: AdminUsers
        owner = AdminUsers(users()) { actor, grants ->
            if (navigation.users === owner) navigation.invitations?.authority(actor, grants)
        }
        userStore = owner
    }
    if (authorized && route == AdminDestination.AdminUsers && invitations != null && navigation.invitations == null) {
        val owner = userStore
        navigation.invitations = AdminInvitations(invitations()) {
            if (navigation.users === owner) owner?.refresh()
        }
    }
    if (authorized && route == AdminDestination.AdminCodes && requests != null && requestStore == null) {
        requestStore = ActivationRequests(requests())
    }
    if (authorized && route == AdminDestination.ChatAdmin && chats != null && navigation.chats == null) {
        navigation.chats = AdminChats(chats(), navigation.unread)
    }
    val page = route?.name ?: "Home"
    // Explicit screen_view contract: initial entry, navigation, Back and recreated view.
    // Recomposition alone does not emit a second view.
    LaunchedEffect(page) {
        log(FirebaseAnalytics.Event.SCREEN_VIEW, Bundle().apply {
            putString(FirebaseAnalytics.Param.SCREEN_NAME, page)
            putString(FirebaseAnalytics.Param.SCREEN_CLASS, page)
        })
    }
    val chatList = navigation.chats?.takeIf { it.conversation == null }
    fun select(destination: AdminDestination?) {
        if (!authorized || destination == route) return
        log(FirebaseAnalytics.Event.SELECT_CONTENT, Bundle().apply {
            putString(FirebaseAnalytics.Param.CONTENT_TYPE, "admin_home")
            putString(FirebaseAnalytics.Param.ITEM_ID, destination?.name ?: "Home")
        })
        if (destination == AdminDestination.LogOut) logout() else navigation.navigate(destination)
    }
    fun back() {
        log(FirebaseAnalytics.Event.SELECT_CONTENT, Bundle().apply {
            putString(FirebaseAnalytics.Param.CONTENT_TYPE, "admin_navigation")
            putString(FirebaseAnalytics.Param.ITEM_ID, "Back")
        })
        if (navigation.profile != null) {
            navigation.profileDraft = navigation.profile?.takeIf { it.name != null && it.draft != it.name }
            navigation.profile = null
        }
        else if (navigation.invitations?.let { it.composing || it.selected != null } == true) navigation.invitations?.close()
        else if (navigation.chats?.conversation != null) navigation.chats?.closeConversation()
        else if (chatList?.searchOpen == true) chatList.closeSearch()
        else if (navigation.dictionary?.detail != null) navigation.dictionary?.back()
        else if (directory?.searchOpen == true) directory.closeSearch()
        else if (requestStore?.selected != null) requestStore?.closeDetail()
        else if (userStore?.selected != null) userStore?.close()
        else navigation.navigate(null)
    }
    BackHandler(enabled = route != null) { back() }
    val topBar: @Composable () -> Unit = {
        val detail = navigation.dictionary?.detail
        dev.mymada.ui.AppTopBar(
            title = when {
                detail?.editing == true -> stringResource(if (detail.row == null) R.string.dict_add else R.string.dict_edit)
                detail?.history == true -> stringResource(R.string.dict_history)
                detail?.advice == true -> stringResource(R.string.dict_ai_title)
                detail?.row != null -> detail.row.name
                else -> stringResource(when {
                    requestStore?.selected != null -> R.string.request_details
                    route == AdminDestination.AdminCodes -> R.string.home_codes
                    navigation.invitations?.composing == true -> R.string.invites_new
                    navigation.invitations?.selected != null -> R.string.users_invitation
                    userStore?.selected != null -> R.string.users_permissions
                    else -> route?.title ?: R.string.app_name
                })
            },
            search = if (directory?.searchOpen == true) ({ DictionarySearchField(directory, authorized) }) else null,
            actions = {
                if (directory != null && !directory.searchOpen && directory.error != R.string.requests_denied) {
                    IconButton(onClick = { directory.open(null) }, enabled = authorized,
                        modifier = Modifier.testTag("dictionary-add")) {
                        Icon(painterResource(dev.mymada.ui.R.drawable.ic_add),
                            stringResource(R.string.dict_add), tint = MaterialTheme.colorScheme.primary)
                    }
                }
                if (directory?.searchOpen == false) {
                    IconButton(onClick = { directory.searchOpen = true }, enabled = authorized,
                        modifier = Modifier.testTag("dictionary-search")) {
                        Icon(painterResource(dev.mymada.ui.R.drawable.ic_search),
                            stringResource(R.string.chat_search), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            navigationIcon = {
                if (route != null) {
                    dev.mymada.ui.AppBackButton(stringResource(R.string.back), Modifier.testTag("back"), ::back)
                }
            },
        )
    }
    val profile = navigation.profile ?: userStore?.selfProfile
    if (profile != null) {
        val self = userStore?.detail?.user
        ProfilePage(profile, accountEmail ?: self?.email,
            self?.permissions ?: grants, authorized, ::back)
    } else if (route == null) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val badge = navigation.unread
        val unread = badge?.snapshot?.count ?: 0
        val hint by AdminMessagingService.incoming.collectAsState()
        LaunchedEffect(lifecycle, badge, badge?.loading, badge?.refreshAt, authorized, hint) {
            if (authorized && chats != null && badge != null && !badge.loading) {
                val backend = chats()
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    delay(badge.delayUntilRefresh(hint))
                    badge.refresh(backend, hint)
                }
            }
        }
        AdminLanding(unread, ::select)
    } else if (route == AdminDestination.More) {
        AdminMore(accountEmail, ::select, ::back, appearance, setAppearance) {
            if (authorized) navigation.profile = navigation.profileDraft ?: users?.invoke()?.let { AdminProfile(it).apply { load() } }
        }
    } else if (route == AdminDestination.ChatAdmin && navigation.chats != null) {
        AdminChatScaffold(requireNotNull(navigation.chats), authorized, ::back, ::select)
    } else {
        Scaffold(topBar = topBar, bottomBar = {
            if (route == AdminDestination.AdminCodes && requestStore?.selected == null) AdminTabs(route, ::select)
        }) { padding ->
            val content = Modifier.padding(padding).consumeWindowInsets(padding)
            val invitations = navigation.invitations
            if (invitations != null && (invitations.composing || invitations.selected != null)) {
                AdminInvitationsScreen(invitations, content, authorized)
            } else if (requestStore != null) {
                ActivationRequestsScreen(requireNotNull(requestStore), content, authorized = authorized)
            } else if (userStore != null) {
                AdminUsersScreen(requireNotNull(userStore), content, authorized = authorized,
                    currentUid = currentUid, invitations = invitations)
            } else if (route == AdminDestination.dicAdmin) {
                AdminDictionaryScreen(navigation.dictionary, content, authorized, approve = dictionaryApprove)
            } else if (route == AdminDestination.FakeCall) {
                FakeCallScreen(content, authorized)
            } else if (route == AdminDestination.VitalsAdmin) {
                AdminVitalsScreen(navigation.vitals, content, authorized)
            } else
            Box(Modifier.fillMaxSize().padding(padding).padding(24.dp),
                contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.login_unavailable))
            }
        }
    }
}
