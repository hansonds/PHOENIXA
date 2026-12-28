@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package org.phoenicx.nova.live

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent as AKeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.SurroundSound
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.i18n.tr
import org.phoenicx.nova.immersiveOnPhone
import org.phoenicx.nova.player.PanelRow
import org.phoenicx.nova.player.PlayButton
import org.phoenicx.nova.player.RoundIcon
import org.phoenicx.nova.player.SwipeIndicator
import org.phoenicx.nova.player.SwipeLevels
import org.phoenicx.nova.ui.components.FocusSurface
import org.phoenicx.nova.ui.components.NovaButton
import org.phoenicx.nova.ui.components.NovaLoader
import org.phoenicx.nova.ui.components.backStillWorks
import org.phoenicx.nova.ui.theme.Nova
import org.phoenicx.nova.ui.theme.NovaTheme
import org.phoenicx.nova.ui.theme.NovaType

/** The player for live channels: the same look as PHOENIXA's film player, with buttons for the channels */
class LivePlayerActivity : ComponentActivity() {
    private var live: LivePlayer? = null
    private var inPip by mutableStateOf(false)
    private var bar = true
    private var locked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = NovaApp.instance
        if (!app.isTv && !app.isTablet) requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        // (Android closed PHOENIXA in the background: the channels are gone, so back to the list)
        if (LiveTv.playing.isEmpty()) return finish()
        last = java.lang.ref.WeakReference(this)
        full()
        val p = LivePlayer(this, LiveTv.playing, savedInstanceState?.getInt(AT) ?: intent.getIntExtra(AT, 0))
        live = p
        androidx.core.content.ContextCompat.registerReceiver(this, pipButton, android.content.IntentFilter(PIP), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent {
            LaunchedEffect(p.paused, p.trouble) {
                if (!p.paused && p.trouble == null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            LaunchedEffect(p.paused, inPip) { if (inPip) pip()?.let { runCatching { setPictureInPictureParams(it) } } }
            NovaTheme {
                Box {
                    LiveScreen(p, inPip, { finish() }) { b, l -> if (bar != b || locked != l) { bar = b; locked = l; full() } }
                    if (!inPip) org.phoenicx.nova.tv.ServerMessageBanner()
                }
            }
        }
        org.phoenicx.nova.tv.ServerMessages.watch(this)
    }

    private fun full() = immersiveOnPhone(bar, swipesAlways = !locked)
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) full() }

    override fun onStart() { super.onStart(); live?.start() }
    override fun onStop() { super.onStop(); live?.stop() }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); live?.let { outState.putInt(AT, it.index) } }
    override fun onDestroy() { runCatching { unregisterReceiver(pipButton) }; live?.stop(); super.onDestroy() }

    // The remote's own keys for channels and playing, whatever has the highlight
    override fun dispatchKeyEvent(event: AKeyEvent): Boolean {
        val p = live ?: return super.dispatchKeyEvent(event)
        val act: (() -> Unit)? = when (event.keyCode) {
            AKeyEvent.KEYCODE_CHANNEL_UP, AKeyEvent.KEYCODE_MEDIA_NEXT, AKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> ({ p.step(1) })
            AKeyEvent.KEYCODE_CHANNEL_DOWN, AKeyEvent.KEYCODE_MEDIA_PREVIOUS, AKeyEvent.KEYCODE_MEDIA_REWIND -> ({ p.step(-1) })
            AKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, AKeyEvent.KEYCODE_HEADSETHOOK -> ({ p.toggle() })
            AKeyEvent.KEYCODE_MEDIA_PLAY -> ({ p.resume() })
            AKeyEvent.KEYCODE_MEDIA_PAUSE -> ({ p.pause() })
            else -> null
        }
        if (act != null) { if (event.action == AKeyEvent.ACTION_DOWN && event.repeatCount == 0) act(); return true }
        if (org.phoenicx.nova.search.VoiceSearch.isSearchKey(event.keyCode)) {
            if (event.action == AKeyEvent.ACTION_UP) org.phoenicx.nova.search.VoiceSearch.open(this)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ---- Phones: goes on in a small window ----
    private val pipButton = object : android.content.BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent?) { live?.toggle() } }
    private fun pip(): android.app.PictureInPictureParams? {
        val p = live ?: return null
        if (android.os.Build.VERSION.SDK_INT < 26 || NovaApp.instance.isTv) return null
        val r = (p.ratio.takeIf { it > 0f } ?: (16f / 9f)).coerceIn(1f / 2.38f, 2.38f)
        val word = if (p.paused) tr("Play") else tr("Pause")
        val press = android.app.PendingIntent.getBroadcast(this, 2, Intent(PIP).setPackage(packageName), android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        return android.app.PictureInPictureParams.Builder().setAspectRatio(android.util.Rational((r * 1000).toInt(), 1000)).setActions(listOf(android.app.RemoteAction(
            android.graphics.drawable.Icon.createWithResource(this, if (p.paused) org.phoenicx.nova.R.drawable.ic_pip_play else org.phoenicx.nova.R.drawable.ic_pip_pause), word, word, press))).build()
    }
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (live?.playing != true || !packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        pip()?.let { runCatching { enterPictureInPictureMode(it) } }
    }
    override fun onPictureInPictureModeChanged(on: Boolean, c: android.content.res.Configuration) { super.onPictureInPictureModeChanged(on, c); inPip = on }

    companion object {
        private const val AT = "at"
        private const val PIP = "org.phoenicx.nova.LIVE_PIP"
        private var last = java.lang.ref.WeakReference<LivePlayerActivity>(null)
        /** Something else starts to play: a channel still going on in the small window ends */
        fun end() { last.get()?.finish(); last.clear() }
        fun start(context: Context, list: List<Channel>, index: Int) {
            end()
            LiveTv.playing = list; LiveTv.playingIndex = index
            context.startActivity(Intent(context, LivePlayerActivity::class.java).putExtra(AT, index))
        }
    }
}

private enum class Side { None, Channels, Sound, Words }

@Composable
private fun LiveScreen(p: LivePlayer, inPip: Boolean, onExit: () -> Unit, bars: (Boolean, Boolean) -> Unit) {
    val touch = !NovaApp.instance.isTv
    val ctx = LocalContext.current
    var overlay by remember { mutableStateOf(touch) }
    var side by remember { mutableStateOf(Side.None) }
    var info by remember { mutableStateOf(false) }
    var fit by remember { mutableIntStateOf(0) }
    var locked by remember { mutableStateOf(false) }
    var unlockAt by remember { mutableLongStateOf(0L) }
    var lastInput by remember { mutableLongStateOf(0L) }
    var okDown by remember { mutableStateOf(false) }
    val root = remember { FocusRequester() }
    val play = remember { FocusRequester() }
    val retry = remember { FocusRequester() }
    var rootHas by remember { mutableStateOf(false) }
    var anyHas by remember { mutableStateOf(false) }
    val trouble = p.trouble
    fun touched() { lastInput = System.currentTimeMillis() }
    fun nextFit() {
        fit = (fit + 1) % 3
        android.widget.Toast.makeText(ctx, listOf(tr("Fit to screen"), tr("Zoom to fill"), tr("Stretch"))[fit], android.widget.Toast.LENGTH_SHORT).show()
    }
    fun focusNow() {
        val t = when { side != Side.None -> null; trouble != null -> retry; overlay -> play; else -> root } ?: return
        runCatching { t.requestFocus() }.onFailure { runCatching { root.requestFocus() } }
    }
    LaunchedEffect(inPip) { if (inPip) { overlay = false; side = Side.None; info = false } }
    LaunchedEffect(overlay, side, trouble) { delay(70); focusNow() }
    LaunchedEffect(anyHas) { if (!anyHas) { delay(150); if (!anyHas) focusNow() } }
    LaunchedEffect(overlay, lastInput, p.paused, side, info) { if (overlay && !p.paused && side == Side.None && !info) { delay(5000); overlay = false } }
    if (touch) LaunchedEffect(overlay, side, trouble, locked) { bars((overlay || side != Side.None || trouble != null) && !locked, locked) }
    // The channel's name for a moment, when it changes
    var card by remember { mutableStateOf(true) }
    LaunchedEffect(p.index, p.started) { card = true; delay(if (p.started) 3000 else 60_000); card = false }

    BackHandler {
        when {
            locked -> unlockAt = System.currentTimeMillis()
            side != Side.None -> side = Side.None
            info -> info = false
            overlay && !touch -> overlay = false
            else -> onExit()
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).backStillWorks()
            .onPreviewKeyEvent { e ->
                val down = e.type == KeyEventType.KeyDown
                if (down) touched()
                val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                // (Letting go of the OK that opened the buttons is not a press on one of them)
                if (ok && okDown && !down) { okDown = false; overlay = true; return@onPreviewKeyEvent true }
                if (ok && okDown) return@onPreviewKeyEvent true
                if (side != Side.None || !down) return@onPreviewKeyEvent false
                if (e.key == Key.Menu || e.key == Key.Info) { info = !info; return@onPreviewKeyEvent true }
                if (overlay && trouble == null) {
                    if (rootHas) { focusNow(); return@onPreviewKeyEvent true }
                    return@onPreviewKeyEvent false
                }
                when {
                    e.key == Key.DirectionUp -> { p.step(-1); true }
                    e.key == Key.DirectionDown -> { p.step(1); true }
                    trouble != null -> false
                    e.key == Key.DirectionLeft -> { side = Side.Channels; true }
                    e.key == Key.DirectionRight -> { overlay = true; true }
                    ok -> { okDown = true; true }
                    else -> false
                }
            }
            .onFocusChanged { rootHas = it.isFocused; anyHas = it.hasFocus }.focusRequester(root).focusable(),
    ) {
        // A new picture surface for every channel: nothing of the one before can stay on it
        key(p.player) {
            AndroidView(
                factory = { c ->
                    PlayerView(c).apply {
                        useController = false; player = p.player; isFocusable = false; isFocusableInTouchMode = false
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                        subtitleView?.apply {
                            setApplyEmbeddedStyles(false); setFractionalTextSize(0.052f)
                            setStyle(CaptionStyleCompat(android.graphics.Color.WHITE, 0, 0, CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, 0xE6000000.toInt(), android.graphics.Typeface.DEFAULT_BOLD))
                        }
                    }
                },
                update = { v -> v.resizeMode = when (fit) { 1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM; 2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL; else -> AspectRatioFrameLayout.RESIZE_MODE_FIT } },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize(),
            )
        }

        val swipes = remember { SwipeLevels(ctx as android.app.Activity) }
        Box(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val first = awaitFirstDown(requireUnconsumed = false)
                        if (locked || !touch) { do { val ev = awaitPointerEvent() } while (ev.changes.any { it.pressed }); return@awaitEachGesture }
                        var zoom = 1f; var x = 0f; var y = 0f; var way = 0
                        val edge = maxOf(size.height * 0.15f, 72.dp.toPx())
                        val near = first.position.y < edge || first.position.y > size.height - edge
                        do {
                            val ev = awaitPointerEvent()
                            val on = ev.changes.filter { it.pressed }
                            if (on.size >= 2) {
                                zoom *= ev.calculateZoom()
                                if (zoom > 1.2f && fit == 0) { fit = 1; zoom = 1f } else if (zoom < 0.83f && fit != 0) { fit = 0; zoom = 1f }
                                ev.changes.forEach { it.consume() }
                            } else if (on.size == 1 && !near) {
                                val d = on[0].position - on[0].previousPosition
                                x += d.x; y += d.y
                                // Up and down: brightness on the left, loudness on the right
                                if (way == 0 && kotlin.math.abs(y) > viewConfiguration.touchSlop && kotlin.math.abs(y) > kotlin.math.abs(x) * 1.5f) way = if (first.position.x < size.width / 2) 1 else 2
                                if (way != 0) {
                                    val by = -d.y / (size.height * 0.85f)
                                    if (way == 1) swipes.changeBrightness(by) else swipes.changeVolume(by)
                                    on[0].consume()
                                }
                            }
                        } while (ev.changes.any { it.pressed })
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures {
                        touched()
                        when {
                            locked -> unlockAt = System.currentTimeMillis()
                            side != Side.None -> side = Side.None
                            info -> info = false
                            else -> overlay = !overlay
                        }
                    }
                },
        )
        SwipeIndicator(swipes)

        var slow by remember { mutableStateOf(false) }
        val busy = p.buffering && trouble == null && !p.paused
        LaunchedEffect(busy, p.index) { slow = false; if (busy) { delay(400); slow = true } }
        if (slow && !inPip) {
            Box(Modifier.align(Alignment.Center).size(90.dp)) { NovaLoader() }
            if (p.reconnecting) Pill(tr("Connection lost · reconnecting…"), Modifier.align(Alignment.Center).padding(top = 130.dp))
        }
        if (inPip) return@Box

        AnimatedVisibility(overlay && !locked && trouble == null, enter = fadeIn(tween(250)), exit = fadeOut(tween(400))) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                0f to Nova.BgDeep.copy(alpha = 0.80f), 0.3f to Nova.BgDeep.copy(alpha = 0.15f), 0.55f to Nova.BgDeep.copy(alpha = 0.15f), 1f to Nova.BgDeep.copy(alpha = 0.95f)))) {
                Row(Modifier.padding(start = 48.dp, top = 32.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RoundIcon(Icons.AutoMirrored.Outlined.FormatListBulleted, tr("Channels")) { side = Side.Channels }
                    RoundIcon(Icons.Outlined.ClosedCaption, tr("Subtitles")) { side = Side.Words }
                    RoundIcon(Icons.Outlined.SurroundSound, tr("Audio")) { side = Side.Sound }
                    RoundIcon(Icons.Outlined.AspectRatio, tr("Screen size"), active = fit != 0) { touched(); nextFit() }
                    RoundIcon(Icons.Outlined.Info, tr("Info"), active = info) { info = !info }
                    if (touch) RoundIcon(Icons.Outlined.Lock, tr("Lock screen")) { overlay = false; info = false; locked = true; unlockAt = System.currentTimeMillis() }
                }
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 48.dp, vertical = 28.dp)) {
                    ChannelCard(p)
                    Spacer(Modifier.height(16.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                        if (p.channels.size > 1) RoundIcon(Icons.Filled.SkipPrevious, tr("Previous channel"), size = 52) { touched(); p.step(-1) }
                        PlayButton(!p.paused, play) { touched(); p.toggle() }
                        if (p.channels.size > 1) RoundIcon(Icons.Filled.SkipNext, tr("Next channel"), size = 52) { touched(); p.step(1) }
                    }
                }
            }
        }
        // Changing channels without the buttons: only the name
        AnimatedVisibility(card && !overlay && !locked && trouble == null, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomStart)) {
            Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Nova.BgDeep.copy(alpha = 0.9f)))).padding(start = 48.dp, end = 48.dp, top = 60.dp, bottom = 28.dp)) { ChannelCard(p) }
        }

        if (info && trouble == null) {
            var facts by remember { mutableStateOf(emptyList<String>()) }
            LaunchedEffect(Unit) { while (true) { facts = p.facts(); delay(1000) } }
            Column(Modifier.align(Alignment.TopEnd).padding(top = 90.dp, end = 48.dp).background(Nova.BgDeep.copy(alpha = 0.8f), RoundedCornerShape(16.dp)).border(1.dp, Nova.Stroke, RoundedCornerShape(16.dp)).padding(16.dp)) {
                Text(p.channel.name, style = NovaType.Button, color = Nova.Text)
                (facts.ifEmpty { listOf(tr("Loading…")) }).forEach { Text(it, style = NovaType.Label, color = Nova.TextDim) }
            }
        }

        var hint by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(p.hint, p.index) { hint = null; p.hint?.let { (at, s) -> if (android.os.SystemClock.elapsedRealtime() - at < 1500) { hint = s; delay(9000); hint = null } } }
        hint?.let { Pill(it, Modifier.align(Alignment.TopCenter).padding(top = 40.dp)) }

        var unlock by remember { mutableStateOf(false) }
        LaunchedEffect(unlockAt) { if (unlockAt > 0) { unlock = true; delay(3000); unlock = false } }
        AnimatedVisibility(locked && unlock, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter).padding(top = 40.dp)) {
            Row(
                Modifier.clip(RoundedCornerShape(26.dp)).background(Nova.BgDeep.copy(alpha = 0.85f)).border(1.dp, Nova.Stroke, RoundedCornerShape(26.dp))
                    .pointerInput(Unit) { detectTapGestures { locked = false; unlock = false; overlay = true } }.padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.LockOpen, null, tint = Nova.Cyan, modifier = Modifier.size(22.dp)); Spacer(Modifier.width(10.dp))
                Text(tr("Tap to unlock"), style = NovaType.Button, color = Color.White)
            }
        }

        trouble?.let { t ->
            Column(
                Modifier.align(Alignment.Center).padding(24.dp).widthIn(max = 560.dp).background(Nova.Bg.copy(alpha = 0.92f), RoundedCornerShape(22.dp)).border(1.dp, Nova.Stroke, RoundedCornerShape(22.dp)).padding(26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(p.channel.name, style = NovaType.Label, color = Nova.Cyan, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(t.title, style = NovaType.Title, color = Nova.Text, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                Text(t.text, style = NovaType.Body, color = Nova.TextDim, textAlign = TextAlign.Center)
                if (t.detail.isNotEmpty()) Text(t.detail, style = NovaType.Label, color = Nova.TextFaint)
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    NovaButton(tr("Try again"), primary = true, focusRequester = retry, compact = true) { p.retry() }
                    if (p.channels.size > 1) NovaButton(tr("Next channel"), Icons.Filled.SkipNext, compact = true) { p.step(1) }
                    NovaButton(tr("Go back"), compact = true) { onExit() }
                }
            }
        }

        AnimatedVisibility(side != Side.None, enter = slideInHorizontally { it } + fadeIn(), exit = slideOutHorizontally { it } + fadeOut(), modifier = Modifier.align(Alignment.CenterEnd)) {
            // (While it slides away it keeps what it showed)
            val shown = remember { side }
            @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
            Box(Modifier.focusProperties { exit = { if (side != Side.None) FocusRequester.Cancel else FocusRequester.Default } }.focusGroup()) {
                when (shown) {
                    Side.Channels -> ChannelPanel(p) { i -> side = Side.None; overlay = false; if (i != p.index) p.go(i) }
                    Side.Sound -> TrackSide(p, C.TRACK_TYPE_AUDIO) { side = Side.None }
                    Side.Words -> TrackSide(p, C.TRACK_TYPE_TEXT) { side = Side.None }
                    Side.None -> {}
                }
            }
        }
    }
}

@Composable
private fun Pill(text: String, modifier: Modifier) = Text(
    text, style = NovaType.Label, color = Color.White, textAlign = TextAlign.Center,
    modifier = modifier.background(Nova.BgDeep.copy(alpha = 0.78f), RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 8.dp),
)

/** Logo, name, group and "LIVE" */
@Composable
private fun ChannelCard(p: LivePlayer) {
    val c = p.channel
    Row(verticalAlignment = Alignment.CenterVertically) {
        ChannelLogo(c, Modifier.width(84.dp).height(56.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x26FFFFFF)).padding(6.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(c.name, style = NovaType.Title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (p.paused || !p.started) Nova.TextFaint else Color(0xFFFF4D4D)))
                Spacer(Modifier.width(7.dp))
                Text(listOfNotNull(tr("LIVE"), c.now, c.group, "${p.index + 1} / ${p.channels.size}").joinToString("  ·  "), style = NovaType.Label, color = Nova.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SideFrame(title: String, detail: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxHeight().width(400.dp).background(Brush.horizontalGradient(listOf(Nova.Bg.copy(alpha = 0.90f), Nova.Bg.copy(alpha = 0.98f)))).border(1.dp, Nova.Stroke)
            // (A tap between two lines mustn't reach the film behind)
            .pointerInput(Unit) { detectTapGestures { } }.padding(horizontal = 24.dp, vertical = 22.dp),
    ) {
        Text(title, style = NovaType.Title, color = Nova.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (detail.isNotEmpty()) Text(detail, style = NovaType.Label, color = Nova.TextDim)
        Spacer(Modifier.height(14.dp))
        content()
    }
}

@Composable
private fun ChannelPanel(p: LivePlayer, onPick: (Int) -> Unit) {
    val list = rememberLazyListState((p.index - 2).coerceAtLeast(0))
    val here = remember { FocusRequester() }
    val start = remember { p.index }
    LaunchedEffect(Unit) { repeat(6) { delay(80); if (runCatching { here.requestFocus() }.isSuccess) return@LaunchedEffect } }
    SideFrame(p.channel.group, channelCount(p.channels.size)) {
        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(p.channels.size) { i ->
                val c = p.channels[i]
                FocusSurface(onClick = { onPick(i) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), focusedScale = 1.02f, focusRequester = if (i == start) here else null) { focused ->
                    Row(Modifier.fillMaxWidth().background(if (focused) Nova.Cyan.copy(alpha = 0.20f) else Color(0x14FFFFFF)).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ChannelLogo(c, Modifier.width(54.dp).height(36.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(c.name, style = NovaType.Button, color = if (i == p.index) Nova.Cyan else Nova.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (i == p.index) Icon(Icons.Outlined.Check, null, tint = Nova.Cyan)
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackSide(p: LivePlayer, type: Int, onDone: () -> Unit) {
    val options = remember(p.tracksTick, p.player) { p.options(type) }
    val here = remember { FocusRequester() }
    LaunchedEffect(options.size) { repeat(6) { delay(80); if (runCatching { here.requestFocus() }.isSuccess) return@LaunchedEffect } }
    val at = options.indexOfFirst { it.selected }.coerceAtLeast(0)
    SideFrame(if (type == C.TRACK_TYPE_AUDIO) tr("Audio") else tr("Subtitles"), "") {
        if (type == C.TRACK_TYPE_TEXT && options.size == 1) Text(tr("This channel has no subtitles"), style = NovaType.Label, color = Nova.TextDim, modifier = Modifier.padding(bottom = 12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (options.isEmpty()) item { PanelRow(tr("Loading…"), requester = here) { onDone() } }
            items(options.size) { i -> val o = options[i]; PanelRow(o.name, o.detail, selected = o.selected, requester = if (i == at) here else null) { p.choose(type, o); onDone() } }
        }
    }
}
