package org.phoenicx.nova.remote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.VolumeDown
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FastForward
import androidx.compose.material.icons.outlined.FastRewind
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SettingsRemote
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.i18n.tr
import org.phoenicx.nova.ui.Navigator
import org.phoenicx.nova.ui.Screen
import org.phoenicx.nova.ui.components.NovaTextField
import org.phoenicx.nova.ui.components.OptionSheet
import org.phoenicx.nova.ui.components.SheetOption
import org.phoenicx.nova.ui.theme.Nova
import org.phoenicx.nova.ui.theme.NovaType

/** Phones and tablets: a remote for the TV where the same person has PHOENIXA open now */
object PhoneRemote {
    data class Tv(
        val session: String, val name: String, val can: Set<String>, val playing: String?, val paused: Boolean,
        /** What plays there, its picture and its length */
        val item: org.phoenicx.nova.data.Item? = null,
        val typing: Typing? = null,
    ) {
        val durationMs: Long get() = (item?.runTimeTicks ?: 0) / 10_000
    }

    /** The text box that is chosen on the TV; [open]: it was opened for typing */
    data class Typing(val label: String, val password: Boolean, val open: Boolean)

    /** TVs with PHOENIXA on the screen, signed in as this person */
    val tvs = mutableStateOf<List<Tv>>(emptyList())
    private val chosen = mutableStateOf<String?>(null)
    val tv: Tv? get() = tvs.value.firstOrNull { it.session == chosen.value } ?: tvs.value.firstOrNull()
    fun choose(t: Tv) { chosen.value = t.session }

    private val api get() = NovaApp.instance.api

    /** The TV says every few seconds where the film is; in between it's counted on from there */
    private class Mark(val key: String, val said: Long, val ms: Long, val at: Long)
    private var mark: Mark? = null
    fun placeMs(t: Tv): Long {
        val m = mark?.takeIf { it.key == t.session + t.item?.id } ?: return 0
        val gone = if (t.paused) 0 else android.os.SystemClock.elapsedRealtime() - m.at
        return (m.ms + gone).coerceIn(0, t.durationMs.coerceAtLeast(0))
    }
    private fun note(t: Tv, said: Long) {
        val key = t.session + t.item?.id
        val m = mark
        val before = tvs.value.firstOrNull { it.session == t.session }
        val now = android.os.SystemClock.elapsedRealtime()
        mark = when {
            m == null || m.key != key || m.said != said -> Mark(key, said, said, now)
            // Paused or started again meanwhile: from here on it stands still, or runs
            before != null && before.paused != t.paused -> Mark(key, said, placeMs(before), now)
            else -> m
        }
    }

    /** Several TVs are on: asks which one, then does this */
    val asking = mutableStateOf<((Tv) -> Unit)?>(null)
    fun withTv(then: (Tv) -> Unit) {
        when (tvs.value.size) { 0 -> {}; 1 -> then(tvs.value[0]); else -> asking.value = then }
    }

    /** Sent to a TV that hasn't started it yet: the item, and the TV */
    val starting = mutableStateOf<Pair<String, String>?>(null)
    /** The remote's page should open (PHOENIXA's pages are behind the player) */
    val open = mutableStateOf(false)

    /** Starts this on the TV from that place; true when the TV has been told */
    suspend fun playOn(t: Tv, id: String, ticks: Long, sel: org.phoenicx.nova.data.PlaySelection?): Boolean {
        val path = "/Sessions/${t.session}/Playing?playCommand=PlayNow&itemIds=$id&startPositionTicks=${ticks.coerceAtLeast(0)}" +
            (sel?.mediaSourceId?.let { "&mediaSourceId=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "") +
            (sel?.audioIndex?.let { "&audioStreamIndex=$it" } ?: "") + (sel?.subtitleIndex?.let { "&subtitleStreamIndex=$it" } ?: "")
        val ok = try { api.raw("POST", path, once = true).first in 200..299 }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
        if (ok) { choose(t); failed.value = false; starting.value = id.replace("-", "").lowercase() to t.name; open.value = true }
        return ok
    }

    /** Gives a TV one of this phone's M3U playlists; true when the TV has it */
    suspend fun givePlaylist(t: Tv, link: String, name: String): Boolean = try {
        api.raw("POST", "/Sessions/${t.session}/Command", JSONObject().put("Name", "SendString").put("Arguments",
            JSONObject().put("String", "").put("PhoenixaPlaylist", link).put("PhoenixaPlaylistName", name)), once = true).first in 200..299
    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }

    suspend fun look() {
        val prefs = NovaApp.instance.prefs
        val me = prefs.userId ?: return
        val key = prefs.activeKey
        val (code, body) = runCatching { api.raw("GET", "/Sessions?controllableByUserId=$me&activeWithinSeconds=1800") }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull() ?: return // (no answer: as it was)
        if (code != 200 || prefs.activeKey != key) return
        val a = runCatching { JSONArray(body) }.getOrNull() ?: return
        val mine = me.replace("-", "")
        val found = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { s ->
            s.optString("UserId").replace("-", "").equals(mine, true) && s.optString("Client") == "PHOENIXA" &&
                s.optBoolean("SupportsRemoteControl") && s.optString("DeviceId") != prefs.deviceId
        }.mapNotNull { s ->
            val can = s.optJSONArray("SupportedCommands").set() + s.optJSONObject("Capabilities")?.optJSONArray("SupportedCommands").set()
            if ("MoveUp" !in can) return@mapNotNull null
            val now = s.optJSONObject("NowPlayingItem")
            val title = now?.let { n -> listOf(n.optString("SeriesName"), n.optString("Name")).filter { it.isNotBlank() }.joinToString(" · ") }
            val state = s.optJSONObject("PlayState")
            val t = Tv(
                s.optString("Id"), s.optString("DeviceName").ifBlank { "TV" }, can, title, state?.optBoolean("IsPaused") == true,
                now?.let { runCatching { org.phoenicx.nova.data.Item.parse(it) }.getOrNull() },
                s.optJSONObject("Capabilities")?.optString("AppStoreUrl")?.split('|', limit = 4)?.takeIf { it.size == 4 && it[0] == "phoenixa-typing" }
                    ?.let { Typing(it[3], it[2] == "1", it[1] == "1") },
            )
            t to (state?.optLong("PositionTicks", 0) ?: 0) / 10_000
        }
        val here = found.firstOrNull { it.first.session == chosen.value } ?: found.firstOrNull()
        here?.let { (t, said) -> note(t, said) }
        tvs.value = found.map { it.first }
        starting.value?.let { (id, _) -> if (found.any { it.first.item?.id?.replace("-", "").equals(id, true) }) starting.value = null }
    }

    private fun JSONArray?.set(): Set<String> = this?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet()

    // One after another, in the order they were pressed
    private class Ask(val path: String, val body: JSONObject?)
    private val asks = Channel<Ask>(8)
    private val waiting = java.util.concurrent.atomic.AtomicInteger()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The last press didn't reach the TV */
    val failed = mutableStateOf(false)

    init {
        scope.launch {
            for (a in asks) {
                val code = runCatching { api.raw("POST", a.path, a.body).first }.getOrDefault(-1)
                failed.value = code !in 200..299
                waiting.decrementAndGet()
            }
        }
    }

    private fun send(path: String, body: JSONObject? = null) {
        waiting.incrementAndGet()
        if (!asks.trySend(Ask(path, body)).isSuccess) waiting.decrementAndGet()
    }

    /** [held]: the finger stays on the button; then only when the one before has arrived, so the TV stops when the finger does */
    fun press(command: String, held: Boolean = false) {
        val t = tv ?: return
        if (held && waiting.get() > 0) return
        send("/Sessions/${t.session}/Command/$command")
        // It may be on a text box now: seen here soon after
        if (command.startsWith("Volume") || command == "ToggleMute") return
        soon?.cancel(); soon = scope.launch { delay(700); look(); delay(1000); look() }
    }

    private var soon: kotlinx.coroutines.Job? = null
    fun play(command: String) {
        tv?.let { send("/Sessions/${it.session}/Playing/$command") }
        // What it did shows here soon after
        soon?.cancel(); soon = scope.launch { delay(1600); look() }
    }

    fun seek(ms: Long) {
        val t = tv ?: return
        mark = Mark(t.session + t.item?.id, mark?.said ?: 0, ms, android.os.SystemClock.elapsedRealtime())
        play("Seek?seekPositionTicks=${ms * 10_000}")
    }

    /** What stands in the text box here goes into the one on the TV; only the newest matters */
    private val typed = Channel<Ask>(Channel.CONFLATED)
    init { scope.launch { for (a in typed) { val code = runCatching { api.raw("POST", a.path, a.body).first }.getOrDefault(-1); failed.value = code !in 200..299; delay(120) } } }

    /** No [text]: nothing was typed here, what stands on the TV stays */
    fun type(text: String?, done: Boolean) {
        val t = tv ?: return
        val args = JSONObject().put("String", "")
        if (text != null) args.put("PhoenixaText", text)
        if (done) args.put("PhoenixaDone", "true")
        typed.trySend(Ask("/Sessions/${t.session}/Command", JSONObject().put("Name", "SendString").put("Arguments", args)))
        if (done) { soon?.cancel(); soon = scope.launch { delay(900); look() } }
    }
}

/** The small button at the side of every page (not over a film): there only while such a TV is on */
@Composable
fun RemoteTab(nav: Navigator, modifier: Modifier = Modifier) {
    val show = PhoneRemote.tvs.value.isNotEmpty() && nav.current !in listOf(Screen.Login, Screen.Profiles, Screen.Remote)
    var up by rememberSaveable { mutableFloatStateOf(0f) }
    val on = PhoneRemote.tvs.value.isNotEmpty()
    var words by remember { mutableStateOf(true) }
    var asked by remember { mutableStateOf(0) }
    // The words are there for three seconds, when the TV comes on and when the small one is tapped; then only the picture stays
    LaunchedEffect(on, asked) { if (on) { words = true; delay(3_000); words = false } }
    val view = LocalView.current
    AnimatedVisibility(
        show, modifier.offset { IntOffset(0, up.toInt()) },
        enter = fadeIn() + slideInHorizontally { it }, exit = fadeOut() + slideOutHorizontally { it },
    ) {
        val shape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp)
        Row(
            Modifier.height(46.dp).clip(shape).background(Nova.BgDeep.copy(alpha = 0.92f)).border(1.dp, Nova.Cyan.copy(alpha = 0.55f), shape)
                // In the way? It can be pulled up or down
                .pointerInput(Unit) {
                    detectVerticalDragGestures { change, dy -> change.consume(); up = (up + dy).coerceIn(-view.height * 0.38f, view.height * 0.2f) }
                }
                // Small: a tap brings the words back. With its words: it opens the remote
                .clickable { if (words) { words = false; nav.push(Screen.Remote) } else asked++ }
                .padding(start = 13.dp, end = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.SettingsRemote, tr("Use as remote"), tint = Nova.Cyan, modifier = Modifier.size(24.dp))
            AnimatedVisibility(words, enter = fadeIn() + expandHorizontally(), exit = fadeOut() + shrinkHorizontally()) {
                Text(tr("Use as remote"), style = NovaType.Button, color = Nova.Text, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

@Composable
fun RemoteScreen(nav: Navigator) {
    val list = PhoneRemote.tvs.value
    val tv = PhoneRemote.tv
    var pick by remember { mutableStateOf(false) }
    val on = tv != null
    // The keyboard opens by itself when a text box is opened on the TV, or the Search button here brought it to one
    val ctx = LocalContext.current
    val box = tv?.typing
    var typing by rememberSaveable { mutableStateOf(false) }
    var wanted by remember { mutableStateOf(0L) }
    LaunchedEffect(box, wanted) {
        if (box == null) return@LaunchedEffect
        if (box.open || android.os.SystemClock.elapsedRealtime() - wanted < 6_000) typing = true
        wanted = 0
    }
    // (Closed there: a moment's patience, the TV's box changes while it opens)
    LaunchedEffect(box == null) { if (box == null) { delay(2500); typing = false } }
    if (typing) TypeOnTv(box ?: PhoneRemote.Typing("", false, false)) { typing = false }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(enabled = list.size > 1) { pick = true }.padding(vertical = 6.dp)) {
                Text(tr("Remote"), style = NovaType.Title, color = Nova.Text, maxLines = 1)
                Text(
                    if (tv == null) tr("The TV isn't connected. Open PHOENIXA there with the same profile")
                    else if (PhoneRemote.failed.value) tr("The TV isn't answering")
                    else if (list.size > 1) tr("Connected to {0}", tv.name) + "  ▾" else tr("Connected to {0}", tv.name),
                    style = NovaType.Label, color = if (on && !PhoneRemote.failed.value) Nova.Cyan else Nova.TextDim, maxLines = 3,
                )
            }
            Spacer(Modifier.width(12.dp))
            Round(Icons.Outlined.Close, tr("Close"), 46.dp) { nav.back() }
        }
        // (Everything keeps its place when the TV goes away for a moment)
        Column(Modifier.widthIn(max = 420.dp).alpha(if (on) 1f else 0.4f), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(18.dp))
            Pad()
            Spacer(Modifier.height(22.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Named(Icons.AutoMirrored.Outlined.ArrowBack, tr("Back")) { PhoneRemote.press("Back") }
                Named(Icons.Outlined.Home, tr("Home")) { PhoneRemote.press("GoHome") }
                Named(Icons.Outlined.Search, tr("Search")) { wanted = android.os.SystemClock.elapsedRealtime(); PhoneRemote.press("GoToSearch") }
                Named(Icons.Outlined.Keyboard, tr("Keyboard")) {
                    if (box != null) typing = true
                    else android.widget.Toast.makeText(ctx, tr("Go to a text box on the TV first"), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            Spacer(Modifier.height(18.dp))
            // What plays there
            val starting = PhoneRemote.starting.value
            LaunchedEffect(starting) { if (starting != null) { delay(25_000); PhoneRemote.starting.value = null } }
            val playing = tv?.playing.takeIf { starting == null }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color(0x14FFFFFF)).border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(22.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val art = tv?.item?.takeIf { playing != null }?.let { NovaApp.instance.api.poster(it, 160) }
                    if (art != null) {
                        coil.compose.AsyncImage(art, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.width(42.dp).height(62.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x1FFFFFFF)))
                        Spacer(Modifier.width(12.dp))
                    }
                    Text(
                        playing ?: starting?.let { tr("Starting on {0}…", it.second) } ?: tr("Nothing is playing"), style = NovaType.Button,
                        color = if (playing != null) Nova.Text else Nova.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    if (playing != null) {
                        Spacer(Modifier.width(10.dp))
                        Round(Icons.Outlined.Stop, tr("Stop"), 42.dp) { PhoneRemote.play("Stop") }
                    }
                }
                if (tv != null && playing != null && tv.durationMs > 0) Place(tv)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth().alpha(if (playing != null || !on) 1f else 0.4f), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    Round(Icons.Outlined.FastRewind, tr("Rewind"), 52.dp, repeats = true) { PhoneRemote.play("Rewind") }
                    Round(if (tv?.paused == false && playing != null) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, tr("Play"), 62.dp, strong = true) { PhoneRemote.play("PlayPause") }
                    Round(Icons.Outlined.FastForward, tr("Fast forward"), 52.dp, repeats = true) { PhoneRemote.play("FastForward") }
                    Round(Icons.Outlined.SkipNext, tr("Next episode"), 52.dp) { PhoneRemote.play("NextTrack") }
                }
            }
            if (tv != null && "VolumeUp" in tv.can) {
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Round(Icons.AutoMirrored.Outlined.VolumeDown, tr("Quieter"), 52.dp, repeats = true) { PhoneRemote.press("VolumeDown") }
                    Round(Icons.AutoMirrored.Outlined.VolumeOff, tr("Mute"), 52.dp) { PhoneRemote.press("ToggleMute") }
                    Round(Icons.AutoMirrored.Outlined.VolumeUp, tr("Louder"), 52.dp, repeats = true) { PhoneRemote.press("VolumeUp") }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
    if (pick) OptionSheet(
        title = tr("Choose the TV"), options = list.map { SheetOption(it.name, it.playing ?: "", it.session == tv?.session) },
        onSelect = { i -> list.getOrNull(i)?.let { PhoneRemote.choose(it) }; pick = false }, onDismiss = { pick = false },
    )
}

/** Where the film on the TV is: tap or pull to go somewhere else */
@Composable
private fun Place(tv: PhoneRemote.Tv) {
    var at by remember(tv.item?.id) { mutableStateOf(PhoneRemote.placeMs(tv)) }
    var pulled by remember(tv.item?.id) { mutableStateOf<Float?>(null) }
    LaunchedEffect(tv) { while (true) { at = PhoneRemote.placeMs(tv); delay(500) } }
    val long = tv.durationMs
    fun go(f: Float) { val ms = (long * f).toLong().coerceIn(0, (long - 1000).coerceAtLeast(0)); at = ms; PhoneRemote.seek(ms) }
    val part = pulled ?: (at.toFloat() / long).coerceIn(0f, 1f)
    Box(
        Modifier.fillMaxWidth().padding(top = 6.dp).height(34.dp)
            .semantics { contentDescription = "Seek" }
            .pointerInput(tv.item?.id, long) { detectTapGestures { o -> go((o.x / size.width).coerceIn(0f, 1f)) } }
            .pointerInput(tv.item?.id, long) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> pulled = (o.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { pulled?.let { go(it) }; pulled = null }, onDragCancel = { pulled = null },
                ) { change, _ -> change.consume(); pulled = (change.position.x / size.width).coerceIn(0f, 1f) }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(Color(0x33FFFFFF)))
        Box(Modifier.fillMaxWidth(part).height(5.dp).clip(CircleShape).background(Nova.AccentBrushH))
        Row(Modifier.fillMaxWidth(part.coerceAtLeast(0.045f)), horizontalArrangement = Arrangement.End) {
            Box(Modifier.size(if (pulled != null) 20.dp else 14.dp).clip(CircleShape).background(Color.White))
        }
    }
    Row(Modifier.fillMaxWidth()) {
        val now = pulled?.let { (long * it).toLong() } ?: at
        Text(org.phoenicx.nova.ui.components.formatTime(now), style = NovaType.Label, color = Nova.TextDim)
        Spacer(Modifier.weight(1f))
        Text("-" + org.phoenicx.nova.ui.components.formatTime(long - now), style = NovaType.Label, color = Nova.TextDim)
    }
    Spacer(Modifier.height(8.dp))
}

/** "Which TV?", when more than one is on */
@Composable
fun AskWhichTv() {
    val then = PhoneRemote.asking.value ?: return
    val list = PhoneRemote.tvs.value
    LaunchedEffect(list.isEmpty()) { if (list.isEmpty()) PhoneRemote.asking.value = null }
    if (list.isNotEmpty()) OptionSheet(
        title = tr("Choose the TV"), options = list.map { SheetOption(it.name, it.playing ?: "", false) },
        onSelect = { i -> PhoneRemote.asking.value = null; list.getOrNull(i)?.let(then) }, onDismiss = { PhoneRemote.asking.value = null },
    )
}

/** In the phone's player: the small button that sends the film to the TV */
@Composable
fun ContinueOnTv(shown: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val list = PhoneRemote.tvs.value
    // Comes and goes with the player's other buttons, at the same pace
    AnimatedVisibility(list.isNotEmpty() && shown, modifier, enter = fadeIn(androidx.compose.animation.core.tween(250)), exit = fadeOut(androidx.compose.animation.core.tween(400))) {
        val shape = RoundedCornerShape(24.dp)
        // In one line with the player's other buttons: the words take what those leave free (none on a very small screen)
        val room = (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp - 500 - 48 - 12 - 60).coerceAtMost(240)
        Row(
            Modifier.height(46.dp).clip(shape).background(Nova.BgDeep.copy(alpha = 0.85f)).border(1.dp, Nova.Cyan.copy(alpha = 0.6f), shape)
                .clickable(onClick = onClick).padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Cast, if (room < 70) tr("Continue on TV") else null, tint = Nova.Cyan, modifier = Modifier.size(24.dp))
            if (room >= 70) Spacer(Modifier.width(10.dp))
            if (room >= 70) Column(Modifier.widthIn(max = room.dp)) {
                org.phoenicx.nova.ui.components.FitText(tr("Continue on TV"), NovaType.Button, Color.White)
                Text(list.joinToString(" · ") { it.name }, style = NovaType.Label.copy(fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    color = Nova.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The phone's keyboard for the text box that is chosen on the TV: every letter appears there at once */
@Composable
private fun TypeOnTv(box: PhoneRemote.Typing, onClose: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var touched by rememberSaveable { mutableStateOf(false) }
    fun done() { PhoneRemote.type(text.takeIf { touched }, true); onClose() }
    val here = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.ui.window.Dialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        val kb = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        LaunchedEffect(Unit) { delay(150); runCatching { here.requestFocus() }; delay(100); kb?.show() }
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onClose() } }.windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Nova.Surface).border(1.dp, Nova.Cyan.copy(alpha = 0.5f), RoundedCornerShape(22.dp))
                    .pointerInput(Unit) { detectTapGestures { } }.padding(16.dp),
            ) {
                Text(tr("Type here. It appears on the TV"), style = NovaType.Button, color = Nova.Text)
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NovaTextField(
                        text, { if (it != text) { text = it; touched = true; PhoneRemote.type(it, false) } }, label = "", modifier = Modifier.weight(1f), placeholder = box.label, password = box.password,
                        imeAction = ImeAction.Done, focusRequester = here, onDone = { done() },
                    )
                    Spacer(Modifier.width(10.dp))
                    Round(Icons.Outlined.Check, tr("Done"), 52.dp, strong = true) { done() }
                }
            }
        }
    }
}

/** The ring of arrows with OK in the middle */
@Composable
private fun Pad() {
    Box(
        Modifier.size(272.dp).clip(CircleShape)
            .background(Brush.radialGradient(listOf(Color(0x33FFFFFF), Color(0x14FFFFFF)))).border(1.dp, Color(0x33FFFFFF), CircleShape),
    ) {
        Arrow(Icons.Outlined.KeyboardArrowUp, tr("Up"), "MoveUp", Modifier.align(Alignment.TopCenter).width(120.dp).height(84.dp))
        Arrow(Icons.Outlined.KeyboardArrowDown, tr("Down"), "MoveDown", Modifier.align(Alignment.BottomCenter).width(120.dp).height(84.dp))
        Arrow(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, tr("Left"), "MoveLeft", Modifier.align(Alignment.CenterStart).width(84.dp).height(120.dp))
        Arrow(Icons.AutoMirrored.Outlined.KeyboardArrowRight, tr("Right"), "MoveRight", Modifier.align(Alignment.CenterEnd).width(84.dp).height(120.dp))
        Box(
            Modifier.align(Alignment.Center).size(100.dp).clip(CircleShape).background(Nova.AccentBrush).pressed("OK", false) { PhoneRemote.press("Select") },
            contentAlignment = Alignment.Center,
        ) { Text("OK", style = NovaType.Title, color = Nova.OnFocus) }
    }
}

@Composable
private fun Arrow(icon: ImageVector, name: String, command: String, modifier: Modifier) {
    Box(modifier.pressed(name, true) { held -> PhoneRemote.press(command, held) }, contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = Nova.Text, modifier = Modifier.size(44.dp))
    }
}

@Composable
private fun Round(icon: ImageVector, name: String, size: Dp, strong: Boolean = false, repeats: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(size).clip(CircleShape).background(if (strong) Nova.Cyan.copy(alpha = 0.28f) else Color(0x1FFFFFFF))
            .border(1.dp, if (strong) Nova.Cyan.copy(alpha = 0.6f) else Color(0x26FFFFFF), CircleShape)
            .pressed(name, repeats) { onClick() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = Nova.Text, modifier = Modifier.size(size * 0.48f)) }
}

@Composable
private fun Named(icon: ImageVector, name: String, onClick: () -> Unit) {
    Column(Modifier.width(80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Round(icon, name, 58.dp, onClick = onClick)
        Spacer(Modifier.height(6.dp))
        Text(name, style = NovaType.Label, color = Nova.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Works the moment the finger touches (as a real button does), with a small tick; again and again while it's held */
@Composable
private fun Modifier.pressed(name: String, repeats: Boolean, action: (Boolean) -> Unit): Modifier {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var down by remember { mutableStateOf(false) }
    val act = androidx.compose.runtime.rememberUpdatedState(action)
    return this.background(if (down) Color(0x33FFFFFF) else Color.Transparent)
        .semantics { contentDescription = name; role = androidx.compose.ui.semantics.Role.Button; onClick { act.value(false); true } }
        .pointerInput(repeats) {
            awaitEachGesture {
                awaitFirstDown().consume()
                down = true
                view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                act.value(false)
                val hold = if (repeats) scope.launch { delay(450); while (true) { act.value(true); delay(170) } } else null
                waitForUpOrCancellation()
                hold?.cancel()
                down = false
            }
        }
}
