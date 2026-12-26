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
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.VolumeDown
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FastForward
import androidx.compose.material.icons.outlined.FastRewind
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SettingsRemote
import androidx.compose.material.icons.outlined.SkipNext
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
    data class Tv(val session: String, val name: String, val can: Set<String>, val playing: String?, val paused: Boolean)

    /** TVs with PHOENIXA on the screen, signed in as this person */
    val tvs = mutableStateOf<List<Tv>>(emptyList())
    private val chosen = mutableStateOf<String?>(null)
    val tv: Tv? get() = tvs.value.firstOrNull { it.session == chosen.value } ?: tvs.value.firstOrNull()
    fun choose(t: Tv) { chosen.value = t.session }

    private val api get() = NovaApp.instance.api

    suspend fun look() {
        val prefs = NovaApp.instance.prefs
        val me = prefs.userId ?: return
        val key = prefs.activeKey
        val (code, body) = runCatching { api.raw("GET", "/Sessions?controllableByUserId=$me&activeWithinSeconds=1800") }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull() ?: return // (no answer: as it was)
        if (code != 200 || prefs.activeKey != key) return
        val a = runCatching { JSONArray(body) }.getOrNull() ?: return
        val mine = me.replace("-", "")
        tvs.value = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { s ->
            s.optString("UserId").replace("-", "").equals(mine, true) && s.optString("Client") == "PHOENIXA" &&
                s.optBoolean("SupportsRemoteControl") && s.optString("DeviceId") != prefs.deviceId
        }.mapNotNull { s ->
            val can = s.optJSONArray("SupportedCommands").set() + s.optJSONObject("Capabilities")?.optJSONArray("SupportedCommands").set()
            if ("MoveUp" !in can) return@mapNotNull null
            val now = s.optJSONObject("NowPlayingItem")
            val title = now?.let { n -> listOf(n.optString("SeriesName"), n.optString("Name")).filter { it.isNotBlank() }.joinToString(" · ") }
            Tv(s.optString("Id"), s.optString("DeviceName").ifBlank { "TV" }, can, title, s.optJSONObject("PlayState")?.optBoolean("IsPaused") == true)
        }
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
    }

    fun play(command: String) { tv?.let { send("/Sessions/${it.session}/Playing/$command") } }

    fun type(text: String) {
        val t = tv ?: return
        send("/Sessions/${t.session}/Command", JSONObject().put("Name", "SendString").put("Arguments", JSONObject().put("String", text)))
    }
}

/** The small button at the side of every page (not over a film): there only while such a TV is on */
@Composable
fun RemoteTab(nav: Navigator, modifier: Modifier = Modifier) {
    val show = PhoneRemote.tvs.value.isNotEmpty() && nav.current !in listOf(Screen.Login, Screen.Profiles, Screen.Remote)
    var up by rememberSaveable { mutableFloatStateOf(0f) }
    var words by remember { mutableStateOf(true) }
    // The words are there for a moment, then only the picture stays, out of the way
    LaunchedEffect(show) { if (show) { words = true; delay(15_000); words = false } }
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
                .clickable { nav.push(Screen.Remote) }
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
                Named(Icons.Outlined.Search, tr("Search")) { PhoneRemote.press("GoToSearch") }
            }
            Spacer(Modifier.height(18.dp))
            // What plays there
            val playing = tv?.playing
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color(0x14FFFFFF)).border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(22.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(playing ?: tr("Nothing is playing"), style = NovaType.Label, color = if (playing != null) Nova.Text else Nova.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            Spacer(Modifier.height(16.dp))
            Find()
            Spacer(Modifier.height(20.dp))
        }
    }
    if (pick) OptionSheet(
        title = tr("Choose the TV"), options = list.map { SheetOption(it.name, it.playing ?: "", it.session == tv?.session) },
        onSelect = { i -> list.getOrNull(i)?.let { PhoneRemote.choose(it) }; pick = false }, onDismiss = { pick = false },
    )
}

/** Type or say a title here, and it's searched on the TV */
@Composable
private fun Find() {
    val ctx = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    fun go() { val q = text.trim(); if (q.isNotEmpty()) { PhoneRemote.type(q); text = "" } }
    val listen = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { text = it; go() }
    }
    val canListen = remember { org.phoenicx.nova.search.VoiceSearch.canListen(ctx) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        NovaTextField(
            text, { text = it }, label = "", modifier = Modifier.weight(1f), placeholder = tr("Search on the TV…"),
            icon = Icons.Outlined.Search, imeAction = ImeAction.Search, onDone = { go() },
        )
        Spacer(Modifier.width(10.dp))
        if (text.isBlank() && canListen) Round(Icons.Outlined.Mic, tr("Voice"), 52.dp) {
            runCatching { listen.launch(org.phoenicx.nova.search.VoiceSearch.listenIntent()) }
        } else Round(Icons.AutoMirrored.Outlined.Send, tr("Send"), 52.dp) { go() }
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
    Column(Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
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
