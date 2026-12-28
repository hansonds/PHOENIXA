package org.phoenicx.nova

import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.lifecycleScope
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import org.phoenicx.nova.ui.Navigator
import org.phoenicx.nova.ui.components.GlassLayer
import org.phoenicx.nova.ui.Screen
import org.phoenicx.nova.ui.screens.DetailScreen
import org.phoenicx.nova.ui.screens.HomeScreen
import org.phoenicx.nova.ui.screens.HomeState
import org.phoenicx.nova.ui.screens.LibraryScreen
import org.phoenicx.nova.ui.screens.LoginScreen
import org.phoenicx.nova.ui.screens.SearchScreen
import org.phoenicx.nova.ui.screens.PersonScreen
import org.phoenicx.nova.ui.screens.FavoritesScreen
import org.phoenicx.nova.ui.screens.SettingsScreen
import org.phoenicx.nova.ui.theme.NovaTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Draw behind the system bars and camera cut-out (Android 15+ default), handled with insets
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        org.phoenicx.nova.i18n.I18n.refresh() // (the device's language may have changed)
        org.phoenicx.nova.ui.theme.Lay.update(resources.configuration)
        if (!NovaApp.instance.isTv) {
            requestedOrientation = if (NovaApp.instance.isTablet) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            @Suppress("DEPRECATION")
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        immersiveOnPhone()
        setContent {
            NovaTheme {
                androidx.compose.foundation.layout.Box {
                    NovaRoot()
                    // SyncPlay: its menu, its short messages, and opening the player when the group starts something
                    org.phoenicx.nova.syncplay.SyncPlaySheet()
                    org.phoenicx.nova.syncplay.SyncPlayNotice(
                        androidx.compose.ui.Alignment.BottomCenter,
                        androidx.compose.ui.Modifier.padding(bottom = if (org.phoenicx.nova.ui.theme.Lay.phone) 96.dp else 40.dp),
                    )
                    val pending = org.phoenicx.nova.syncplay.SyncPlay.pendingStart.value
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    androidx.compose.runtime.LaunchedEffect(pending) {
                        if (pending != null) {
                            org.phoenicx.nova.syncplay.SyncPlay.pendingStart.value = null
                            org.phoenicx.nova.player.PlayerActivity.start(ctx, pending.first, pending.second, sync = true)
                        }
                    }
                    // TVs: messages from the server owner
                    org.phoenicx.nova.tv.ServerMessageBanner()
                }
            }
        }
        org.phoenicx.nova.tv.ServerMessages.watch(this)
        // (Not when Android sets the app up again: that would open the same title a second time)
        if (savedInstanceState == null) {
            openFromTvHome(intent)
            openFromNotification(intent)
        }
        askNotifyPermission()
    }

    override fun onStart() {
        super.onStart()
        org.phoenicx.nova.season.Season.lookAgain() // (perhaps in another country, or a new SIM)
        // Back in the app: send positions that are still waiting (does nothing when there are none)
        runCatching { org.phoenicx.nova.data.WatchPosition.sync() }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        openFromTvHome(intent)
        openFromNotification(intent)
    }

    /** Tapped a "New on PHOENIXA" notification: open that title */
    private fun openFromNotification(intent: android.content.Intent?) {
        // The download progress notification: open Settings → Downloads
        if (intent?.getBooleanExtra(org.phoenicx.nova.download.Downloads.OPEN_DOWNLOADS, false) == true) {
            intent.removeExtra(org.phoenicx.nova.download.Downloads.OPEN_DOWNLOADS)
            pendingOpen.value = DOWNLOADS
            return
        }
        val id = intent?.getStringExtra(org.phoenicx.nova.notify.NewTitles.EXTRA_OPEN_ID) ?: return
        intent.removeExtra(org.phoenicx.nova.notify.NewTitles.EXTRA_OPEN_ID)
        intent.getStringExtra(org.phoenicx.nova.notify.NewTitles.EXTRA_NAME)?.let { name ->
            org.phoenicx.nova.notify.NewTitles.hints[id] = org.phoenicx.nova.notify.NewTitles.Hint(
                name, intent.getIntExtra(org.phoenicx.nova.notify.NewTitles.EXTRA_YEAR, 0).takeIf { it > 0 },
                intent.getBooleanExtra(org.phoenicx.nova.notify.NewTitles.EXTRA_SERIES, false),
                intent.getStringExtra(org.phoenicx.nova.notify.NewTitles.EXTRA_USER),
            )
        }
        // (Kept until someone is chosen in "Who's watching?")
        if (NovaApp.instance.api.isLoggedIn || NovaApp.instance.prefs.profiles.isNotEmpty()) pendingOpen.value = id
    }

    private val notifyPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { }

    /** Phones (Android 13+): ask once if PHOENIXA may show notifications for new titles */
    /** Phones, Android 13+: ask once, as soon as someone is signed in (first sign-in included) */
    fun askNotifyPermission() {
        val app = NovaApp.instance
        if (app.isTv || android.os.Build.VERSION.SDK_INT < 33 || app.prefs.askedNotify || !app.prefs.notifyNewTitles) return
        if (!app.api.isLoggedIn) return
        app.prefs.askedNotify = true
        runCatching { notifyPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
    }

    /** Starting a download (Android 13+): notifications must be allowed to see its progress */
    fun askNotifyForDownloads() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        runCatching { notifyPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
    }

    companion object {
        /** A title to open as soon as the app is showing (from a notification) */
        val pendingOpen = androidx.compose.runtime.mutableStateOf<String?>(null)
        /** pendingOpen value meaning "the Downloads page" */
        const val DOWNLOADS = "#downloads"
    }

    /** Picked from the TV home screen's "Continue watching" row: start playing straight away */
    private fun openFromTvHome(intent: android.content.Intent?) {
        val id = intent?.getStringExtra(org.phoenicx.nova.tv.WatchNext.EXTRA_PLAY_ID) ?: return
        intent.removeExtra(org.phoenicx.nova.tv.WatchNext.EXTRA_PLAY_ID)
        if (!NovaApp.instance.api.isLoggedIn) return
        val ticks = intent.getLongExtra(org.phoenicx.nova.tv.WatchNext.EXTRA_PLAY_TICKS, 0L)
        // The row can be a little behind: go by what's saved now, and use its own position only when that can't be read
        lifecycleScope.launch {
            val item = runCatching { kotlinx.coroutines.withTimeoutOrNull(4000) { NovaApp.instance.api.item(id) } }.getOrNull()
            if (item != null) org.phoenicx.nova.player.Launcher.play(this@MainActivity, lifecycleScope, item)
            else {
                val kept = org.phoenicx.nova.data.WatchPosition.resumeMs(id)?.times(10_000)
                org.phoenicx.nova.player.PlayerActivity.start(this@MainActivity, id, kept ?: ticks)
            }
        }
    }

    /** The remote's Search / mic key, anywhere in PHOENIXA: PHOENIXA's own Search, listening */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (org.phoenicx.nova.search.VoiceSearch.isSearchKey(event.keyCode)) {
            if (event.action == android.view.KeyEvent.ACTION_UP && NovaApp.instance.api.isLoggedIn) {
                org.phoenicx.nova.search.VoiceSearch.open(this)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onSearchRequested(): Boolean {
        if (NovaApp.instance.api.isLoggedIn) org.phoenicx.nova.search.VoiceSearch.open(this)
        return true
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        org.phoenicx.nova.i18n.I18n.refresh()
        org.phoenicx.nova.ui.theme.Lay.update(newConfig)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersiveOnPhone()
    }
}

@Composable
fun NovaRoot() {
    val app = NovaApp.instance
    val activity = androidx.compose.ui.platform.LocalContext.current as? MainActivity
    val prefs = app.prefs
    val nav = remember {
        val profiles = prefs.profiles
        val start = when {
            // More than one person on this device: ask who's watching
            profiles.size > 1 -> Screen.Profiles
            app.api.isLoggedIn -> Screen.Home
            profiles.size == 1 -> { prefs.switchTo(profiles[0]); Screen.Home }
            else -> Screen.Login
        }
        Navigator(start)
    }
    var homeState by remember { mutableStateOf(HomeState()) }

    // Everything that belongs to the signed-in person starts fresh
    fun freshSession() {
        org.phoenicx.nova.tv.WatchNext.sync(app, newPerson = true)
        org.phoenicx.nova.notify.Push.syncLater(app)
        // Downloads and watch positions this person left waiting
        if (!app.isTv) runCatching { org.phoenicx.nova.download.Downloads.resumePending() }
        org.phoenicx.nova.data.WatchPosition.sync()
        // A different person now: leave any watch party the previous one was in
        if (org.phoenicx.nova.syncplay.SyncPlay.inGroup) org.phoenicx.nova.syncplay.SyncPlay.leave()
        activity?.askNotifyPermission()
        homeState = HomeState()
        org.phoenicx.nova.remote.PhoneRemote.tvs.value = emptyList()
        nav.libraries.value = emptyList()
        nav.librariesKnown.value = false
        nav.torvia.value = null
        nav.libraryPos.clear()
    }

    BackHandler(enabled = nav.stack.size > 1) { nav.back() }

    // Opened from a "New on PHOENIXA" notification: show that title
    val toOpen = MainActivity.pendingOpen.value
    androidx.compose.runtime.LaunchedEffect(toOpen, nav.current) {
        val id = toOpen ?: return@LaunchedEffect
        if (nav.current == Screen.Login || nav.current == Screen.Profiles) return@LaunchedEffect
        MainActivity.pendingOpen.value = null
        nav.push(if (id == MainActivity.DOWNLOADS) Screen.Downloads else Screen.Detail(id))
    }

    // Voice search (remote mic / assistant): go to the Search page, which then listens or searches
    // Search & Add (Torvia) status as soon as someone is signed in, whatever page opens first
    // (a notification can open a title directly, before Home ever loads)
    val onAppPage = nav.current != Screen.Login && nav.current != Screen.Profiles
    // TV: while Home or a library is on the screen, look every minute for newly added titles
    val browsing = nav.current.let { it == Screen.Home || it == Screen.Libraries || it is Screen.Lib }
    val life = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.LaunchedEffect(prefs.activeKey, browsing) {
        if (!app.isTv || !browsing || !app.api.isLoggedIn) return@LaunchedEffect
        // (Stops while a film plays or the app is in the background)
        life.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) { org.phoenicx.nova.notify.Push.look(); kotlinx.coroutines.delay(60_000) }
        }
    }
    androidx.compose.runtime.LaunchedEffect(prefs.activeKey, onAppPage) {
        if (onAppPage && app.api.isLoggedIn && nav.torvia.value == null) nav.refreshTorvia()
    }

    // The person's libraries, whatever page opens first (a notification opens a title before Home has loaded);
    // asked again until the server answers
    androidx.compose.runtime.LaunchedEffect(prefs.activeKey, onAppPage, nav.librariesKnown.value) {
        if (!onAppPage || nav.librariesKnown.value) return@LaunchedEffect
        // (Home asks for them itself: only step in when it hasn't got them)
        if (nav.current == Screen.Home) kotlinx.coroutines.delay(1500)
        var wait = 1500L
        while (app.api.isLoggedIn) {
            val got = try { app.api.libraries() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
            if (got != null) { nav.showLibraries(got); break }
            kotlinx.coroutines.delay(wait)
            wait = (wait * 2).coerceAtMost(15_000)
        }
    }
    androidx.compose.runtime.LaunchedEffect(prefs.activeKey, onAppPage) {
        if (onAppPage && app.api.isLoggedIn) org.phoenicx.nova.season.Season.share()
    }

    // Phones: is this person's TV on? (Then it can be used as its remote)
    val remoteOpen = nav.current == Screen.Remote
    androidx.compose.runtime.LaunchedEffect(prefs.activeKey, onAppPage, remoteOpen) {
        if (app.isTv) return@LaunchedEffect
        if (!onAppPage || !app.api.isLoggedIn) { org.phoenicx.nova.remote.PhoneRemote.tvs.value = emptyList(); return@LaunchedEffect }
        life.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) { org.phoenicx.nova.remote.PhoneRemote.look(); kotlinx.coroutines.delay(if (remoteOpen) 3000 else 10_000) }
        }
    }
    // A film was sent to the TV: this phone is its remote now
    val toRemote = org.phoenicx.nova.remote.PhoneRemote.open.value
    androidx.compose.runtime.LaunchedEffect(toRemote, nav.current) {
        if (!toRemote || !onAppPage) return@LaunchedEffect
        org.phoenicx.nova.remote.PhoneRemote.open.value = false
        if (nav.current != Screen.Remote) nav.push(Screen.Remote)
    }
    // Live TV the server has for this person: at once as last time, then asked now and every few minutes
    remember(prefs.activeKey) { org.phoenicx.nova.live.LiveTv.person(prefs.activeKey); 0 }
    androidx.compose.runtime.LaunchedEffect(prefs.activeKey, onAppPage) {
        if (!onAppPage || !app.api.isLoggedIn) return@LaunchedEffect
        life.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) { org.phoenicx.nova.live.LiveTv.askServer(); kotlinx.coroutines.delay(180_000) }
        }
    }
    // TV: "Home" on the phone
    val goHome = org.phoenicx.nova.remote.TvRemote.home.intValue
    val homeSeen = remember { intArrayOf(goHome) }
    androidx.compose.runtime.LaunchedEffect(goHome) {
        if (goHome == homeSeen[0]) return@LaunchedEffect
        homeSeen[0] = goHome
        if (nav.current != Screen.Login && nav.current != Screen.Profiles) nav.tab(Screen.Home)
    }

    val voiceAsk = org.phoenicx.nova.search.VoiceSearch.pending.value
    androidx.compose.runtime.LaunchedEffect(voiceAsk, nav.current) {
        val ask = voiceAsk ?: return@LaunchedEffect
        if (nav.current == Screen.Login || nav.current == Screen.Profiles) return@LaunchedEffect
        ask.query?.let { nav.searchQuery = it }
        if (nav.current != Screen.Search) nav.push(Screen.Search)
    }

    // Phones: a bottom bar (Home · Movies · Shows · Search · Profile) on the main pages
    val showBottom = org.phoenicx.nova.ui.theme.Lay.phone &&
        nav.current != Screen.Login && nav.current != Screen.Profiles && nav.current != Screen.Remote
    // TV: the shared glass pane that glides between highlighted cards
    val glass = remember { org.phoenicx.nova.ui.components.GlassState() }
    // Opening another page: the glass must not stay on the picked card while the old page fades away
    remember(nav.current) { glass.leavePage(); 0 }
    androidx.compose.runtime.CompositionLocalProvider(
        org.phoenicx.nova.ui.components.LocalGlass provides (if (app.isTv) glass else null)
    ) {
    // Every list and grid scrolls calmly: only when the next tile would be off-screen, and just enough.
    // (Android TV's default keeps the highlight pinned a third of the way down, so the whole screen
    // jumped on every move.) Home and movie pages set their own margins on top of this.
    org.phoenicx.nova.ui.components.EdgeScroll(48.dp, 48.dp) {
    // Phones: the menu bar floats over the page as frosted glass (the page shows through, blurred)
    val haze = remember { dev.chrisbanes.haze.HazeState() }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
    @OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
    androidx.compose.animation.SharedTransitionLayout(Modifier.fillMaxSize()) {
    androidx.compose.runtime.CompositionLocalProvider(org.phoenicx.nova.ui.components.LocalSharedScope provides this) {
    AnimatedContent(
        targetState = nav.current,
        transitionSpec = {
            // Phones: a little longer, so a tapped poster can grow smoothly into its page
            if (org.phoenicx.nova.ui.theme.Lay.phone) fadeIn(tween(320)) togetherWith fadeOut(tween(260))
            else fadeIn(tween(180)) togetherWith fadeOut(tween(120))
        },
        label = "screens",
        modifier = Modifier.fillMaxSize().then(if (showBottom) Modifier.hazeSource(haze) else Modifier),
    ) { screen ->
        androidx.compose.runtime.CompositionLocalProvider(org.phoenicx.nova.ui.components.LocalAnimScope provides this) {
        when (screen) {
            Screen.Login -> LoginScreen(
                onLoggedIn = { freshSession(); nav.reset(Screen.Home) },
                // Adding a profile: Back returns to "Who's watching?" (and keeps the previous sign-in)
                onCancel = if (prefs.profiles.isNotEmpty()) ({
                    prefs.profiles.firstOrNull { it.key == prefs.activeKey }?.let { prefs.switchTo(it) }
                        ?: prefs.profiles.firstOrNull()?.let { prefs.switchTo(it) }
                    nav.reset(Screen.Profiles)
                }) else null,
            )
            Screen.Profiles -> org.phoenicx.nova.ui.screens.ProfilesScreen(
                onChoose = { p ->
                    val same = p.key == prefs.activeKey && app.api.isLoggedIn
                    prefs.switchTo(p)
                    if (!same) freshSession()
                    if (same && nav.stack.size > 1) nav.back() else nav.reset(Screen.Home)
                },
                onAdd = { prefs.prepareNewSignIn(); nav.reset(Screen.Login) },
                onBack = if (nav.stack.size > 1) ({ if (app.api.isLoggedIn) nav.back() }) else null,
            )
            Screen.Home -> HomeScreen(nav, homeState)
            is Screen.Lib -> LibraryScreen(nav, screen.library)
            Screen.Search -> SearchScreen(nav)
            Screen.Favorites -> FavoritesScreen(nav)
            Screen.Libraries -> org.phoenicx.nova.ui.screens.LibrariesScreen(nav)
            Screen.Settings -> SettingsScreen(nav, onSignOut = {
                val tok = prefs.token
                val me = prefs.profiles.firstOrNull { it.key == prefs.activeKey }
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    me?.let { org.phoenicx.nova.notify.Push.unregister(it) }
                    app.api.logout(tok)
                }
                if (me != null) prefs.removeProfile(me) else prefs.signOut()
                freshSession()
                nav.reset(if (prefs.profiles.isNotEmpty()) Screen.Profiles else Screen.Login)
            })
            is Screen.Detail -> DetailScreen(nav, screen.itemId)
            Screen.Remote -> org.phoenicx.nova.remote.RemoteScreen(nav)
            Screen.Downloads -> org.phoenicx.nova.ui.screens.DownloadsScreen(nav)
            Screen.Playlists -> org.phoenicx.nova.live.PlaylistsScreen(nav)
            Screen.LiveTv -> org.phoenicx.nova.live.LiveTvScreen(nav)
            is Screen.LiveGroup -> org.phoenicx.nova.live.LiveGroupScreen(nav, screen.name)
            Screen.Seasons -> org.phoenicx.nova.ui.screens.SeasonsScreen(nav)
            Screen.Dashboard -> org.phoenicx.nova.ui.screens.DashboardScreen(nav)
            is Screen.Person -> PersonScreen(nav, screen.id, screen.name)
            Screen.Torvia -> org.phoenicx.nova.ui.screens.TorviaScreen(nav)
            is Screen.TorviaTitle -> org.phoenicx.nova.ui.screens.TorviaTitleScreen(nav, screen.type, screen.tmdbId, screen.name)
        }
        }
    }
    }
    }
    if (showBottom) org.phoenicx.nova.ui.components.BottomNav(nav, haze, Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
    if (app.isTv) GlassLayer(glass)
    else org.phoenicx.nova.remote.RemoteTab(nav, Modifier.align(androidx.compose.ui.BiasAlignment(1f, 0.35f)))
    if (!app.isTv) org.phoenicx.nova.remote.AskWhichTv()
    org.phoenicx.nova.season.SeasonTrialNotice(nav, Modifier.align(androidx.compose.ui.Alignment.BottomCenter)
        .padding(start = 16.dp, end = 16.dp, bottom = if (showBottom) 128.dp else 28.dp))
    }
    }
    }
}
