@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package org.phoenicx.nova.player

import org.phoenicx.nova.i18n.tr
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.phoenicx.nova.syncplay.SyncPlay
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.data.Item
import org.phoenicx.nova.data.PlaybackSource
import org.phoenicx.nova.data.PlaySelection
import org.phoenicx.nova.data.Lang
import org.phoenicx.nova.data.MediaStreamInfo
import java.util.Locale

data class TrackOption(
    val label: String,
    val detail: String,
    val selected: Boolean,
    val group: Tracks.Group?,
    val index: Int,
    val language: String? = null,
    /** Jellyfin's number for this audio / subtitle stream (used to keep the choice when the player reloads) */
    val streamIndex: Int? = null,
)

/** How the video reaches the TV, tried in this order until one works. */
enum class StreamMode(val label: String) { Direct("Direct play"), Hls("Transcoding"), Progressive("Transcoding (compat)") }

class PlayerController(private val context: Context) : org.phoenicx.nova.syncplay.SyncTarget {
    private val api = NovaApp.instance.api
    private val prefs = NovaApp.instance.prefs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** What the first and the second subtitle say right now */
    var cues by mutableStateOf<List<androidx.media3.common.text.Cue>>(emptyList()); private set
    var secondCues by mutableStateOf<List<androidx.media3.common.text.Cue>>(emptyList()); private set
    private var selector: DualTrackSelector? = null
    /** Counts the players built: a player that was replaced must not write any more */
    private var builds = 0

    /** Rebuilt once with the app's own (FFmpeg) audio decoders if the device's decoder crashes. */
    var player: ExoPlayer by mutableStateOf(buildPlayer(preferExtensions = false)); private set
    private var preferExtensions = false

    /** Lets "Alexa, pause", Google Assistant, and headset / Bluetooth buttons control the video */
    private var session: androidx.media3.session.MediaSession? = runCatching {
        androidx.media3.session.MediaSession.Builder(context, player).setId("phoenixa-${System.nanoTime()}").build()
    }.getOrNull()

    /** Swap in a freshly built player (keeps the media session pointing at it) */
    private fun replacePlayer(p: ExoPlayer) {
        player = p
        runCatching { session?.player = p }
    }

    var item by mutableStateOf<Item?>(null); private set
    var nextEpisode by mutableStateOf<Item?>(null); private set
    var isPlaying by mutableStateOf(false); private set
    var buffering by mutableStateOf(true); private set
    var position by mutableLongStateOf(0L); private set
    var duration by mutableLongStateOf(0L); private set
    var error by mutableStateOf<String?>(null); private set
    var finished by mutableStateOf(false); private set
    var tracksVersion by mutableLongStateOf(0L); private set
    var transcoding by mutableStateOf(false); private set
    var mode by mutableStateOf(StreamMode.Direct); private set

    private var source: PlaybackSource? = null
    private var progressJob: Job? = null

    /** Network trouble: tries again on its own a few times before showing an error */
    private var netRetries = 0
    var reconnecting by mutableStateOf(false); private set
    private var currentId: String? = null
    private var lastPos = 0L
    private var stallJob: Job? = null
    private val maxRetries = 3
    private val lastErrors = mutableListOf<String>()
    var speed by mutableStateOf(1f); private set

    /** True while the video is in the small picture-in-picture window (no controls shown) */
    var inPip by mutableStateOf(false)

    /** Picture size: 0 = Fit (whole picture), 1 = Zoom (fills the screen, edges cut), 2 = Stretch */
    /** Every video starts "Fit to screen"; a change (button, pinch) lasts for this video only */
    var videoFit by mutableStateOf(0); private set
    val videoFitLabel: String get() = listOf(tr("Fit to screen"), tr("Zoom to fill"), tr("Stretch"), tr("With its black bars"))[videoFit]

    /** Black bars found in the film itself: they're left off the screen, unless you choose "With its black bars" (3) */
    var bars by mutableStateOf<Bars?>(null); private set
    fun showBars(b: Bars?) { bars = b; if (b == null && videoFit == 3) videoFit = 0 }
    val barsOff: Bars? get() = bars.takeIf { videoFit != 3 }

    fun setFit(mode: Int) {
        android.util.Log.i("PXBAR", "fit $mode " + Throwable().stackTrace.take(5).joinToString { it.toString().takeLast(60) })
        videoFit = mode.coerceIn(0, 3)
    }

    fun cycleFit() = setFit((videoFit + 1) % (if (bars != null) 4 else 3))

    fun changeSpeed(v: Float) {
        // SyncPlay: everyone has to move at the same pace
        if (SyncPlay.inGroup && v != 1f) { SyncPlay.notice.value = System.nanoTime() to tr("Speed stays at 1× in SyncPlay"); return }
        speed = v
        player.setPlaybackSpeed(v)
        // Dolby / DTS sent straight to the TV or soundbar can't be sped up or slowed down.
        // Switch to decoding the sound in the app (and carry on from the same moment).
        // (Phones decode it in the app already, so only TVs need this.)
        if (v != 1f && !pcmOnly && NovaApp.instance.isTv && player.audioFormat?.sampleMimeType in passthroughTypes) switchToPcm()
    }

    /** Audio decoded in the app (no passthrough), so the speed can be changed */
    private var pcmOnly = false
    private val passthroughTypes = setOf(
        MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC, MimeTypes.AUDIO_AC4,
        MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS, MimeTypes.AUDIO_TRUEHD,
    )

    private fun switchToPcm() {
        val current = item ?: return
        val pos = player.currentPosition.coerceAtLeast(0)
        val keepMode = mode
        val keepErrors = lastErrors.toList()
        val paused = staysPaused(current.id)
        runCatching { player.release() }
        pcmOnly = true
        replacePlayer(buildPlayer(preferExtensions))
        player.setPlaybackSpeed(speed)
        load(current.id, pos * 10_000, keepMode, startPaused = paused)
        lastErrors.clear()
        lastErrors += keepErrors
    }

    private fun buildPlayer(preferExtensions: Boolean): ExoPlayer {
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: android.content.Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean,
            ): androidx.media3.exoplayer.audio.AudioSink? =
                if (pcmOnly) {
                    // No context = no passthrough: everything is decoded to normal audio, which can change speed
                    @Suppress("DEPRECATION")
                    androidx.media3.exoplayer.audio.DefaultAudioSink.Builder().build()
                } else super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)

            // (MPEG-2 decoding in the app is only for live channels: films keep the device's own decoders)
            override fun buildVideoRenderers(
                context: android.content.Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                enableDecoderFallback: Boolean, eventHandler: android.os.Handler, eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long, out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
                out.removeAll { it.javaClass.name.contains("FfmpegVideoRenderer") }
            }

            override fun buildTextRenderers(
                context: android.content.Context, output: androidx.media3.exoplayer.text.TextOutput, outputLooper: android.os.Looper,
                extensionRendererMode: Int, out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
                val mine = ++builds
                out += DualTrackSelector.secondReader(outputLooper) { if (mine == builds) secondCues = it.cues }
            }
        }
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(
                if (preferExtensions) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            )
        cues = emptyList(); secondCues = emptyList()
        val selector = DualTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    .setPreferredAudioLanguage(Locale.getDefault().language)
                    .setPreferredTextLanguage(null)
            )
        }
        this.selector = selector
        // All video requests carry the Jellyfin token as a header (works with Jellyfin 10.11+)
        val http = OkHttpDataSource.Factory(api.http)
            .setDefaultRequestProperties(
                mapOf(
                    "Authorization" to api.authHeader(),
                    "X-Emby-Authorization" to api.authHeader(),
                )
            )
            .setUserAgent("PHOENIXA/${org.phoenicx.nova.data.clientVersion} (Android)")
        // Read-ahead buffer is capped by the app's memory, not just by time. A time-only limit let
        // high-bitrate 4K files fill the memory on Fire TV Sticks and crash the app back to Home.
        val heap = Runtime.getRuntime().maxMemory()
        val bufferBytes = (heap / 3).coerceIn(32L * 1024 * 1024, 160L * 1024 * 1024).toInt()
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 50_000, 1_000, 2_500)
            .setTargetBufferBytes(bufferBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            // Keep the last 2 seconds of every sound track: another language can then start from what's
            // already loaded. Without it a switch could throw everything away and load the film again.
            .setBackBuffer(2_000, /* retainBackBufferFromKeyframe = */ false)
            .build()
        val player = ExoPlayer.Builder(context, renderers)
            // Pause for phone calls / other apps playing sound, and when headphones are unplugged
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus= */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            // Keeps the device and Wi-Fi awake during playback (stops the screensaver / Wi-Fi sleep cutting in)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Internet streams go through OkHttp; downloads on this phone (file://) are read straight from storage
            .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(context, http)))
            .setLoadControl(loadControl)
            .setTrackSelector(selector)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackParametersChanged(p: androidx.media3.common.PlaybackParameters) {
                // The chosen speed didn't take (sound going straight to the TV): decode it in the app instead
                if (!pcmOnly && speed != 1f && kotlin.math.abs(p.speed - speed) > 0.01f) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post { if (!pcmOnly) switchToPcm() }
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                report(paused = !playing)
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_BUFFERING || state == Player.STATE_READY) {
                    SyncPlay.onPlayerState(this@PlayerController, state == Player.STATE_BUFFERING)
                }
                if (state == Player.STATE_READY) {
                    duration = player.duration.coerceAtLeast(0)
                    netRetries = 0
                    reconnecting = false
                    checkRateFromFile()
                }
                if (state == Player.STATE_ENDED) onEnded()
                // Stuck loading for a long time (slow or unreachable server): treat it like a dropped connection
                stallJob?.cancel()
                if (state == Player.STATE_BUFFERING) {
                    stallJob = scope.launch {
                        // (Transcoding can take a while to start on a small server, so wait longer then)
                        delay(if (transcoding) 90_000 else 45_000)
                        if (player.playbackState == Player.STATE_BUFFERING && player.playWhenReady && error == null) {
                            networkTrouble(tr("The server is taking too long to respond."))
                        }
                    }
                }
            }

            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) { cues = cueGroup.cues }

            override fun onTracksChanged(tracks: Tracks) {
                tracksVersion++
                // Wait for the item details (to know its series) unless a choice was passed in
                if (!pendingApplied && !tracks.isEmpty && (selection != null || item?.id == loadingId)) applySelection()
                applySecond()
            }

            override fun onPlayerError(e: PlaybackException) {
                val pos = player.currentPosition.coerceAtLeast(0)
                // Too large a picture for this device (not a lost connection)
                if (!isNetworkError(e) && (!transcoding || isDecoderCrash(e)) && tooBigText() != null) { tooBig(); return }
                // A download plays only from this phone: never fall back to the server (the title may
                // be gone from the server or TorBox, and there may be no internet)
                if (offline) {
                    val rec = currentId?.let { org.phoenicx.nova.download.Downloads.playable(it) }
                    if (!preferExtensions && rec != null && isDecoderCrash(e)) {
                        lastErrors += "Download: ${e.errorCodeName} (retrying with app decoders)"
                        runCatching { player.release() }
                        this@PlayerController.preferExtensions = true
                        replacePlayer(buildPlayer(preferExtensions = true))
                        player.setPlaybackSpeed(speed)
                        loadLocal(rec, pos)
                        return
                    }
                    lastErrors += "Download: ${e.errorCodeName} ${e.cause?.message?.take(80) ?: ""}"
                    error = lastErrors.joinToString("\n")
                    return
                }
                // Some devices (e.g. Fire TV Stick 3rd gen) have a hardware decoder that crashes on
                // certain files (Dolby Digital Plus, ...). Like the official Jellyfin app: rebuild the
                // player once with the app's own decoders preferred and continue at the same spot.
                val current = item
                // Network dropped / timed out: try the same way again a few times before anything else
                if (isNetworkError(e) && netRetries < maxRetries) {
                    networkTrouble("${mode.label}: ${e.errorCodeName}")
                    return
                }
                if (!preferExtensions && current != null && isDecoderCrash(e)) {
                    lastErrors += "${mode.label}: ${e.errorCodeName} (retrying with app decoders)"
                    switchToAppDecoders(current.id, pos * 10_000)
                    return
                }
                val next = when (mode) {
                    StreamMode.Direct -> if (prefs.directPlayOnly) null else StreamMode.Hls
                    StreamMode.Hls -> StreamMode.Progressive
                    StreamMode.Progressive -> null
                }
                val it = item
                if (next != null && it != null) {
                    lastErrors += "${mode.label}: ${e.errorCodeName}"
                    load(it.id, pos * 10_000, next, startPaused = staysPaused(it.id))
                } else {
                    lastErrors += "${mode.label}: ${e.errorCodeName} ${e.cause?.message?.take(80) ?: ""}"
                    error = lastErrors.joinToString("\n")
                }
            }
        })
        return player
    }

    /** The TV's rate was looked at for this video */
    private var rateChecked = true
    private var rateJob: Job? = null

    /** Starts the video; on a TV that has to change its rate first, once the picture is back */
    private fun startAtRightRate(fps: Float, itemId: String, startPaused: Boolean) {
        rateJob?.cancel()
        val activity = context as? androidx.activity.ComponentActivity
        if (fps > 0f) rateChecked = true
        val switching = fps > 0f && activity != null && FrameRate.match(activity, fps)
        // (In a watch party the group decides when it starts)
        if (!switching || startPaused) { player.playWhenReady = !startPaused; return }
        player.playWhenReady = false
        rateJob = scope.launch {
            FrameRate.settle(activity)
            if (currentId == itemId && inFront()) player.playWhenReady = true
        }
    }

    /** The server didn't know the rate (some TorBox titles): go by the file itself */
    private fun checkRateFromFile() {
        if (rateChecked) return
        rateChecked = true
        val fps = player.videoFormat?.frameRate ?: return
        val id = currentId ?: return
        if (fps > 0f && player.playWhenReady && !SyncPlay.inGroup) startAtRightRate(fps, id, startPaused = false)
    }

    /** What to say when the video now loaded is larger than this device can play, else null */
    private fun tooBigText(): String? {
        val v = source?.streams?.firstOrNull { it.type == "Video" } ?: return null
        return if (DeviceProfile.tooBig(v.codec, v.width, v.height)) DeviceProfile.tooBigText(v.codec, v.width, v.height) else null
    }

    private var bigJob: Job? = null

    /**
     * A video larger than the device says it can play is still tried as it is. Some devices give no error
     * then, only a black or jerky picture: watch for that, and go on to [tooBig].
     */
    private fun watchBig(src: PlaybackSource) {
        bigJob?.cancel()
        if (tooBigText() == null) return
        val id = currentId
        bigJob = scope.launch {
            var shown = 0; var dropped = 0; var black = 0; var jerky = 0; var ticks = 0
            // (About a minute of playing is enough to know)
            while (isActive && ticks < 60) {
                delay(1000)
                if (currentId != id || source !== src || error != null) return@launch
                // Converted to a size that fits: fine (some servers send the original when they may not convert)
                if (src.isTranscoding) {
                    val f = player.videoFormat ?: continue
                    if (f.width <= 1920) return@launch
                }
                val loaded = player.playbackState == Player.STATE_BUFFERING && player.totalBufferedDuration > 5_000
                if (!player.isPlaying && !loaded) continue
                ticks++
                val c = player.videoDecoderCounters
                c?.ensureUpdated()
                val s = c?.renderedOutputBufferCount ?: 0
                val d = c?.droppedBufferCount ?: 0
                if (s <= shown) black++ else black = 0
                if (s > shown && d - dropped > s - shown) jerky++ else if (s > shown) jerky = 0
                shown = s; dropped = d
                if (black >= 8 || jerky >= 8) { tooBig(); return@launch }
            }
        }
    }

    /** It can't be played as it is: the server converts it if you and the server allow that, else say why */
    private fun tooBig() {
        val why = tooBigText() ?: return
        val id = currentId ?: return
        bigJob?.cancel()
        val pos = player.currentPosition.takeIf { it > 0 } ?: lastPos
        lastPos = pos
        if (!offline && !prefs.directPlayOnly && mode == StreamMode.Direct) {
            val paused = staysPaused(id)
            player.stop()
            buffering = true
            bigJob = scope.launch {
                val may = api.mayConvert()
                if (currentId != id) return@launch
                if (!may) { buffering = false; error = tr("{0} The server doesn't convert videos for you. Choose a smaller version.", why); return@launch }
                android.widget.Toast.makeText(context, tr("{0} The server is converting it.", why), android.widget.Toast.LENGTH_LONG).show()
                load(id, pos * 10_000, StreamMode.Hls, startPaused = paused)
            }
            return
        }
        player.stop()
        error = why + when {
            offline -> " " + tr("Delete this download and download a smaller version.")
            prefs.directPlayOnly -> " " + tr("Choose a smaller version, or turn off Direct play only in Settings if your server can convert videos.")
            else -> " " + tr("The server couldn't convert it for this device. Choose a smaller version.")
        }
    }

    /** 4K AV1 without a decoder chip for it: say why it may stutter */
    private fun warnHeavyAv1(src: PlaybackSource) {
        if (src.isTranscoding || av1Warned == currentId) return
        val v = src.streams.firstOrNull { it.type == "Video" } ?: return
        if (!DeviceProfile.heavyAv1(v.codec, v.width, v.height)) return
        av1Warned = currentId
        android.widget.Toast.makeText(context, tr("This is a 4K AV1 file and this device has no AV1 chip, so it may stutter. Another version will play better."), android.widget.Toast.LENGTH_LONG).show()
    }
    private var av1Warned: String? = null

    private fun isNetworkError(e: PlaybackException): Boolean =
        e.errorCode in 2000..2999 || e.errorCode == PlaybackException.ERROR_CODE_TIMEOUT

    /**
     * Connection trouble: wait a moment and start again at the same spot, the same way (direct play stays
     * direct play). After a few tries, show the error with "Try again".
     */
    private fun networkTrouble(reason: String) {
        val id = currentId ?: return
        val pos = player.currentPosition.takeIf { it > 0 } ?: lastPos
        if (netRetries >= maxRetries) {
            reconnecting = false
            lastErrors += reason
            error = lastErrors.joinToString("\n")
            return
        }
        netRetries++
        reconnecting = true
        buffering = true
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(2_000L * netRetries)
            // (Unless another video was picked meanwhile)
            if (currentId == id) load(id, pos * 10_000, mode, startPaused = staysPaused(id))
        }
    }

    /** "Try again" on the error box: same way as before, from where it stopped */
    fun retry() {
        val id = currentId ?: return
        if (offline) {
            org.phoenicx.nova.download.Downloads.playable(id)?.let { loadLocal(it, lastPos) }
            return
        }
        netRetries = 0
        lastErrors.clear()
        load(id, lastPos * 10_000, if (prefs.directPlayOnly) StreamMode.Direct else mode)
    }

    /** "Try with transcoding" (only offered when Direct play only is off) */
    fun retryTranscoding() {
        val id = currentId ?: return
        netRetries = 0
        load(id, lastPos * 10_000, StreamMode.Hls)
    }

    private fun isDecoderCrash(e: PlaybackException): Boolean {
        if (e.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED) return true
        var c: Throwable? = e
        while (c != null) {
            if (c is android.media.MediaCodec.CodecException ||
                c.javaClass.name.contains("MediaCodec", ignoreCase = true)
            ) return true
            c = c.cause
        }
        return false
    }

    private fun switchToAppDecoders(itemId: String, startTicks: Long) {
        val keepMode = mode
        val keepErrors = lastErrors.toList()
        val paused = staysPaused(itemId)
        runCatching { player.release() }
        preferExtensions = true
        replacePlayer(buildPlayer(preferExtensions = true))
        player.setPlaybackSpeed(speed)
        load(itemId, startTicks, keepMode, startPaused = paused)
        lastErrors.clear()
        lastErrors += keepErrors
    }

    /** Version / audio / subtitle chosen on the details page (null = server defaults) */
    private var selection: PlaySelection? = null
    private var pendingApplied = true
    private var loadingId: String? = null

    private var loadJob: Job? = null
    private var retryJob: Job? = null
    /** The current video was asked to wait before starting (SyncPlay) */
    private var pausedStart = false

    /** The player is what's on the screen (or in the small floating window), not behind something else */
    private fun inFront(): Boolean {
        val a = context as? androidx.activity.ComponentActivity ?: return true
        return inPip || a.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    }

    /** When a video has to be set up again: was it paused? Then it stays paused. */
    private fun staysPaused(id: String?): Boolean = when {
        rateJob?.isActive == true -> false
        player.currentMediaItem?.mediaId == id -> !player.playWhenReady
        else -> pausedStart
    }

    /** What's playing (it moves on from the title the player was opened with) */
    val nowId: String? get() = currentId

    fun load(
        itemId: String, startTicks: Long, streamMode: StreamMode = StreamMode.Direct, sel: PlaySelection? = selection,
        /** SyncPlay: load and wait; the group starts together */
        startPaused: Boolean = false,
    ) {
        // While switching videos, don't save progress (it could land on the wrong episode)
        progressJob?.cancel()
        // Only the newest request counts: a slow answer for the video before must not replace this one
        loadJob?.cancel()
        retryJob?.cancel()
        rateJob?.cancel()
        pausedStart = startPaused
        offline = false   // streaming from the server (a download goes through loadLocal)
        currentId = itemId
        lastPos = startTicks / 10_000
        selection = sel
        loadingId = itemId
        pendingApplied = false
        if (streamMode == StreamMode.Direct) lastErrors.clear()
        mode = streamMode
        error = null
        finished = false
        buffering = true
        loadJob = scope.launch {
            try {
                val prev = source
                val prevItem = item
                if (prev != null && prevItem != null && prevItem.id != itemId && player.currentMediaItem?.mediaId == prevItem.id) {
                    // The episode before: keep where it was left (or that it's finished)
                    closeOut(prevItem, prev, player.currentPosition, ended = player.playbackState == Player.STATE_ENDED)
                }
                // Ask the server for the item and the stream at the same time (faster start)
                val itemD = scope.async { api.item(itemId) }
                val srcD = scope.async {
                    val direct = streamMode == StreamMode.Direct
                    val progressive = streamMode == StreamMode.Progressive
                    val first = api.playbackInfo(
                        itemId, startTicks,
                        if (direct) DeviceProfile.get() else DeviceProfile.converting(progressive),
                        allowDirect = direct,
                        forceDirect = direct && prefs.directPlayOnly,
                        sel = sel,
                    )
                    // The server wants to convert it: ask again, with the largest size this device can play
                    if (direct && first.isTranscoding && !DeviceProfile.converts4k)
                        api.playbackInfo(itemId, startTicks, DeviceProfile.converting(false), allowDirect = false, sel = sel)
                    else first
                }
                val src = srcD.await()
                // If the server can't direct play it, we're really transcoding (HLS)
                if (streamMode == StreamMode.Direct && src.isTranscoding) mode = StreamMode.Hls
                source = src
                transcoding = src.isTranscoding
                // Asked to convert a video that's too large, but the server may not or can't: no use trying it again
                if (streamMode != StreamMode.Direct && !src.isTranscoding && tooBigText() != null) { tooBig(); return@launch }

                val subs = src.externalSubs.map { s ->
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(s.url))
                        .setMimeType(MimeTypes.TEXT_VTT)
                        .setLanguage(s.language)
                        .setLabel(s.title)
                        .setId("ext${s.index}")
                        .build()
                }
                val mi = MediaItem.Builder()
                    .setUri(src.url)
                    .setMediaId(itemId)
                    .apply {
                        when {
                            src.url.contains(".m3u8", ignoreCase = true) -> setMimeType(MimeTypes.APPLICATION_M3U8)
                            src.isTranscoding -> setMimeType(MimeTypes.VIDEO_MP2T)
                        }
                    }
                    .setSubtitleConfigurations(subs)
                    .build()
                player.setMediaItem(mi, startTicks / 10_000)
                player.setPlaybackSpeed(speed)
                player.prepare()
                rateChecked = false
                startAtRightRate(src.streams.firstOrNull { s -> s.type == "Video" }?.fps ?: 0f, itemId, startPaused || !inFront())
                warnHeavyAv1(src)
                watchBig(src)
                val it = itemD.await()
                item = it
                if (!pendingApplied && !player.currentTracks.isEmpty) applySelection()
                applySecond()
                // Watching a finished title again: take the "watched" tick off first, so the new
                // progress is saved and it shows under Continue watching (newer Jellyfin servers
                // no longer do this by themselves when playback starts)
                if (!offline && it.played) {
                    runCatching { api.setPlayed(itemId, false, byHand = false) }
                    if (!isActive) return@launch
                    item = it.copy(played = false)
                }
                api.reportStart(itemId, src, startTicks)
                startProgressLoop()
                nextEpisode = null
                if (it.isEpisode && it.seriesId != null) {
                    val next = runCatching {
                        val all = api.episodes(it.seriesId)
                        // Specials (season 0) aren't "next" after a normal episode
                        val eps = if (it.parentIndexNumber == 0) all else all.filter { e -> e.parentIndexNumber != 0 }
                        val i = eps.indexOfFirst { e -> e.id == it.id }
                        if (i >= 0) eps.getOrNull(i + 1) else null
                    }.getOrNull()
                    if (isActive) nextEpisode = next
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Couldn't reach the server: try again a few times, then show the error
                if (e is java.io.IOException && netRetries < maxRetries) networkTrouble(e.message ?: tr("Network error"))
                else error = (lastErrors + (e.message ?: tr("Couldn't start playback"))).joinToString("\n")
            }
        }
    }

    /** Playing a downloaded file (no server needed) */
    var offline by mutableStateOf(false); private set

    /** Play a download from this phone's private storage */
    fun loadLocal(rec: org.phoenicx.nova.download.DownloadRec, startMs: Long) {
        val src = org.phoenicx.nova.download.Downloads.sourceFor(rec) ?: run { error = tr("This download is missing. Delete it and download it again."); return }
        progressJob?.cancel()
        loadJob?.cancel()
        retryJob?.cancel()
        rateJob?.cancel()
        offline = true
        currentId = rec.id
        lastPos = startMs
        selection = PlaySelection(mediaSourceId = rec.mediaSourceId, audioIndex = rec.audioIndex, subtitleIndex = rec.subtitleIndex)
            .takeIf { rec.audioIndex != null || rec.subtitleIndex != null }
        loadingId = rec.id
        pendingApplied = false
        mode = StreamMode.Direct
        error = null; finished = false; buffering = true
        source = src
        transcoding = false
        pendingSeriesId = rec.seriesId
        item = Item(
            id = rec.id, name = rec.name, type = rec.type, overview = rec.overview, year = rec.year,
            runTimeTicks = rec.runTimeTicks, seriesId = rec.seriesId, seriesName = rec.seriesName,
            indexNumber = rec.episode, parentIndexNumber = rec.season,
        )
        val subs = src.externalSubs.map { s ->
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(s.url))
                .setMimeType(MimeTypes.TEXT_VTT).setLanguage(s.language).setLabel(s.title).setId("ext${s.index}").build()
        }
        player.setMediaItem(MediaItem.Builder().setUri(src.url).setMediaId(rec.id).setSubtitleConfigurations(subs).build(), startMs)
        player.prepare()
        player.playWhenReady = true
        nextEpisode = null
        watchBig(src)
        // Save where you are, now and then
        progressJob = scope.launch {
            var n = 0
            while (isActive) {
                delay(5_000)
                if (player.currentMediaItem?.mediaId == rec.id && !finished) {
                    // (The whole downloads list is written each time, so not too often)
                    if (++n % 4 == 0) org.phoenicx.nova.download.Downloads.saveResume(rec.id, player.currentPosition)
                    keepPosition()
                }
            }
        }
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            var n = 0
            while (isActive) {
                delay(5_000)
                keepPosition()
                if (++n % 2 == 0) report(paused = !player.isPlaying)
            }
        }
    }

    private fun report(paused: Boolean) {
        if (offline) return
        val src = source ?: return
        val it = item ?: return
        // Only for the video that's really in the player (not the previous episode while the next one loads)
        if (player.currentMediaItem?.mediaId != it.id) return
        val ticks = player.currentPosition * 10_000
        // The server doesn't know how long this title is (new TorBox titles): given a position it would mark
        // it "watched" straight away. So only say it's playing, and write the position itself.
        val unknown = it.runTimeTicks <= 0
        val chosen = selection?.takeIf { s -> s.mediaSourceId == null || s.mediaSourceId == src.mediaSourceId }
        scope.launch {
            api.reportProgress(it.id, src, if (unknown) null else ticks, paused, chosen)
            if (unknown && ticks > 150_000_000L) runCatching { api.setPosition(it.id, ticks, System.currentTimeMillis()) }
        }
    }

    /** Where the video really is. While a stream is being set up again the player says 0: then the last known place. */
    private fun placeNow(): Long? {
        val it = item ?: return null
        val inPlayer = player.currentMediaItem?.mediaId == it.id
        val p = if (inPlayer) player.currentPosition else 0L
        if (inPlayer && (p > 0 || player.playbackState == Player.STATE_READY)) return p.coerceAtLeast(0)
        return if (currentId == it.id) lastPos else null
    }

    // ---- Going on on another device, and the phone as the TV's remote ----
    val placeMs: Long? get() = placeNow()

    /** The version, sound and subtitles in use, so the other device goes on with the same */
    fun chosenNow(): PlaySelection? {
        val src = source?.takeIf { !offline } ?: return null
        val sound = tracks(C.TRACK_TYPE_AUDIO).firstOrNull { it.selected }?.streamIndex
        val sub = tracks(C.TRACK_TYPE_TEXT).firstOrNull { it.selected }
        return PlaySelection(src.mediaSourceId, sound, sub?.let { s -> s.streamIndex?.takeIf { it >= 0 } ?: if (s.group == null) -1 else null })
    }

    /** As far as it can be moved: a second before the end */
    private val lastPlace: Long get() = if (duration > 0) (duration - 1000).coerceAtLeast(0) else Long.MAX_VALUE

    fun goTo(ms: Long) {
        val target = ms.coerceIn(0, lastPlace)
        position = target
        if (SyncPlay.inGroup) SyncPlay.requestSeek(target) else player.seekTo(target)
    }

    fun tellPlace() = report(paused = !player.playWhenReady)

    /** Remember the place on this device ([now]: written at once, the app may be closing) */
    private fun keepPosition(now: Boolean = false) {
        val it = item ?: return
        if (finished) return
        val pos = placeNow() ?: return
        org.phoenicx.nova.data.WatchPosition.save(it, pos, player.duration.takeIf { d -> d > 0 } ?: duration, now = now)
    }

    /** Done with a title: remember the place, tell the server, and make sure it has it */
    private fun closeOut(it: Item, src: PlaybackSource?, positionMs: Long, ended: Boolean) {
        org.phoenicx.nova.data.WatchPosition.save(it, positionMs, player.duration.takeIf { d -> d > 0 } ?: duration, ended = ended, now = true)
        org.phoenicx.nova.data.WatchPosition.stopped(it, src, positionMs)
    }

    /** Home pressed, TV switched off, another app opened: from here on the app can be closed at any moment */
    fun onBackground() {
        if (item == null || finished) return
        keepPosition(now = true)
        if (offline) org.phoenicx.nova.data.WatchPosition.sync()
        else {
            report(paused = true)
            org.phoenicx.nova.data.WatchPosition.later()
        }
    }

    fun tick() {
        position = player.currentPosition.coerceAtLeast(0)
        if (position > 0 && player.playbackState == Player.STATE_READY) lastPos = position
        val d = player.duration
        if (d > 0) duration = d
        else if (duration == 0L) duration = (item?.runTimeTicks ?: 0) / 10_000
    }

    private fun onEnded() {
        if (offline) {
            currentId?.let { id ->
                org.phoenicx.nova.download.Downloads.saveResume(id, 0)
                // Tell the server it's watched (later, when there's no internet now)
                item?.let { closeOut(it, null, player.currentPosition, ended = true) }
            }
            finished = true
            return
        }
        if (SyncPlay.inGroup) {
            // The group moves on together (or stops at the end)
            if (!(prefs.autoPlayNext && SyncPlay.onEnded())) finished = true
            return
        }
        val next = nextEpisode
        if (next != null && prefs.autoPlayNext) playNext() else finished = true
    }

    /** Series of the episode being loaded (tracks can be ready before the item details arrive) */
    private var pendingSeriesId: String? = null

    fun playNext() {
        if (SyncPlay.inGroup) { SyncPlay.requestNext(); return }
        val next = nextEpisode ?: return
        pendingSeriesId = next.seriesId
        if (pcmOnly && speed == 1f) {
            // Speed is back to normal: let Dolby / DTS go straight to the TV or soundbar again
            pcmOnly = false
            // Tell the server the finished episode stopped (the new player won't know about it)
            val src = source; val done = item
            if (src != null && done != null) closeOut(done, src, player.currentPosition, ended = player.playbackState == Player.STATE_ENDED)
            runCatching { player.release() }
            replacePlayer(buildPlayer(preferExtensions))
        }
        load(next.id, 0, StreamMode.Direct, sel = null)
    }

    fun togglePlay() {
        if (SyncPlay.inGroup) {
            // Ask the group; the server tells everyone (us too) when to pause or play
            if (player.playWhenReady) SyncPlay.requestPause() else SyncPlay.requestUnpause()
            return
        }
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.playWhenReady = !player.playWhenReady
    }

    /** Jump to a point of the video (0 = start, 1 = end); used by the touch seek bar */
    fun seekTo(fraction: Float) {
        if (duration <= 0) return
        val target = (duration * fraction).toLong().coerceIn(0, lastPlace)
        position = target
        if (SyncPlay.inGroup) { SyncPlay.requestSeek(target); return }
        player.seekTo(target)
    }

    fun seekBy(ms: Long) {
        val target = (player.currentPosition + ms).coerceIn(0, lastPlace)
        position = target
        if (SyncPlay.inGroup) { SyncPlay.requestSeek(target); return }
        player.seekTo(target)
    }

    /** Jellyfin stream info for an ExoPlayer track (matched by order / external id), for proper names */
    private fun streamFor(type: Int, ordinal: Int, formatId: String?): MediaStreamInfo? {
        val src = source ?: return null
        val idx = if (type == C.TRACK_TYPE_TEXT && formatId?.contains("ext") == true) {
            formatId!!.substringAfterLast("ext").toIntOrNull()
        } else if (type == C.TRACK_TYPE_AUDIO) src.embeddedAudio.getOrNull(ordinal)
        else src.embeddedSubs.getOrNull(ordinal)
        return src.streams.firstOrNull { it.index == idx }
    }

    /**
     * The file's tracks in the file's own order, as the server lists them. ExoPlayer groups sounds by the
     * decoder that plays them, so with mixed formats (Dolby + AAC…) its order named the wrong languages.
     */
    private fun groupsInFileOrder(type: Int): List<Tracks.Group> {
        val groups = player.currentTracks.groups.filter { it.type == type }
        val map = selector?.currentMappedTrackInfo
        if (type != C.TRACK_TYPE_AUDIO || groups.size < 2 || map == null) return groups
        val decoders = (0 until map.rendererCount).count { map.getRendererType(it) == type && map.getTrackGroups(it).length > 0 }
        if (decoders < 2) return groups
        val places = groups.map { g -> Regex("\\d+").findAll(g.getTrackFormat(0).id.orEmpty()).map { it.value.toLongOrNull() ?: 0L }.toList() }
        if (places.any { it.isEmpty() } || places.toSet().size != places.size) return groups
        return groups.indices.sortedWith { a, b ->
            val x = places[a]; val y = places[b]
            x.zip(y).map { (m, n) -> m.compareTo(n) }.firstOrNull { it != 0 } ?: x.size.compareTo(y.size)
        }.map { groups[it] }
    }

    fun tracks(type: Int): List<TrackOption> {
        source?.let { if (it.isTranscoding) return transcodeTracks(type, it) }
        val out = mutableListOf<TrackOption>()
        val disabled = player.trackSelectionParameters.disabledTrackTypes.contains(type)
        var anySelected = false
        var embeddedOrdinal = 0
        groupsInFileOrder(type).forEach { g ->
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val isExt = f.id?.contains("ext") == true
                val js = streamFor(type, embeddedOrdinal, f.id)
                if (!isExt) embeddedOrdinal++
                if (!g.isTrackSupported(i)) continue
                val (label, detail) = if (js != null) Lang.label(js) else {
                    val lang = Lang.name(f.language)
                    val name = f.label?.takeIf { l -> !Lang.isJunkTitle(l) }
                    val main = name ?: lang?.let { org.phoenicx.nova.i18n.I18n.spoken(it) } ?: tr("Unknown language")
                    main to buildList {
                        if (name != null && lang != null && !name.contains(lang, true)) add(org.phoenicx.nova.i18n.I18n.spoken(lang))
                        f.sampleMimeType?.substringAfter('/')?.uppercase()?.let { add(it.replace("X-", "")) }
                        if (f.channelCount > 0) add(if (f.channelCount >= 6) "${f.channelCount - 1}.1" else "${f.channelCount}ch")
                        if ((f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0) add(tr("Forced"))
                    }.joinToString(" · ")
                }
                val sel = !disabled && g.isTrackSelected(i)
                if (sel) anySelected = true
                out += TrackOption(label, detail, sel, g, i, js?.language ?: f.language,
                    streamIndex = js?.index ?: f.id?.takeIf { isExt }?.substringAfterLast("ext")?.toIntOrNull())
            }
        }
        if (type == C.TRACK_TYPE_TEXT) {
            out.add(0, TrackOption(tr("Off"), "", disabled || !anySelected, null, -1))
        }
        return out
    }

    /**
     * While transcoding the server sends one sound track (and burns picture subtitles into the video),
     * so list every track the file has; picking one asks the server again from the same spot.
     */
    private fun transcodeTracks(type: Int, src: PlaybackSource): List<TrackOption> {
        // (The server's own words, not to be translated)
        val kind = if (type == C.TRACK_TYPE_AUDIO) "Audio" else "Subtitle"
        val streams = src.streams.filter { it.type == kind }
        val cur = selection
        val chosen: Int = if (type == C.TRACK_TYPE_AUDIO) {
            cur?.audioIndex ?: src.defaultAudioIndex ?: streams.firstOrNull()?.index ?: -1
        } else {
            val textOff = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
            val shownExt = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
                .flatMap { g -> (0 until g.length).filter { g.isTrackSelected(it) }.map { g.getTrackFormat(it) } }
                .firstNotNullOfOrNull { f -> f.id?.takeIf { it.contains("ext") }?.substringAfterLast("ext")?.toIntOrNull() }
            when {
                cur?.subtitleIndex != null && cur.subtitleIndex >= 0 &&
                    streams.any { it.index == cur.subtitleIndex && !it.isTextSubtitle } -> cur.subtitleIndex
                !textOff && shownExt != null -> shownExt
                else -> -1
            }
        }
        val out = streams.map { st ->
            val (label, detail) = Lang.label(st)
            TrackOption(label, detail, st.index == chosen, null, -1, st.language, streamIndex = st.index)
        }.toMutableList()
        if (type == C.TRACK_TYPE_TEXT) out.add(0, TrackOption(tr("Off"), "", chosen == -1, null, -1, streamIndex = -1))
        return out
    }

    /** Start again from the current spot with the current choices (transcoding track changes) */
    private fun reloadHere() {
        val it = item ?: return
        load(it.id, player.currentPosition.coerceAtLeast(0) * 10_000, mode, selection, startPaused = staysPaused(it.id))
    }

    private var soundJob: Job? = null

    /**
     * Some sounds can't be played on some devices, and the player then waits for them without an error.
     * The film is loaded and still nothing starts: begin again on the spot, then go back to [before].
     */
    private fun watchSound(chosen: TrackOption, before: TrackOption?) {
        soundJob?.cancel()
        val id = currentId
        soundJob = scope.launch {
            var stuck = 0
            var again = false
            repeat(40) {
                delay(500)
                if (currentId != id || error != null) return@launch
                val waiting = player.playbackState == Player.STATE_BUFFERING && player.totalBufferedDuration > 3_000
                stuck = if (waiting) stuck + 1 else 0
                if (stuck < 7) return@repeat
                stuck = 0
                if (!again) { again = true; player.seekTo(player.currentPosition); return@repeat }
                val text = if (before != null) tr("This device can't play that sound ({0}). Back to {1}.", chosen.label, before.label)
                    else tr("This device can't play that sound ({0}). Please choose another.", chosen.label)
                android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
                if (before != null) select(C.TRACK_TYPE_AUDIO, before, watch = false)
                return@launch
            }
        }
    }

    fun select(type: Int, opt: TrackOption, watch: Boolean = true) {
        val before = if (type == C.TRACK_TYPE_AUDIO) tracks(type).firstOrNull { it.selected } else null
        // Keep the choice, so it survives any reload (speed change, switching to transcoding, retries…)
        val base = selection ?: PlaySelection(mediaSourceId = source?.mediaSourceId)
        val src = source
        val sid = item?.seriesId
        if (type == C.TRACK_TYPE_AUDIO) {
            Lang.rememberAudio(opt.language, sid)
            selection = base.copy(audioIndex = opt.streamIndex ?: base.audioIndex)
            if (src?.isTranscoding == true) { reloadHere(); return }
        } else if (type == C.TRACK_TYPE_TEXT) {
            val off = opt.group == null && (opt.streamIndex == null || opt.streamIndex < 0)
            Lang.rememberSubtitle(opt.language, off = off, seriesId = sid)
            val newSub = if (off) -1 else opt.streamIndex
            val wasBurnedIn = src?.isTranscoding == true && (base.subtitleIndex ?: -1) >= 0 &&
                src.streams.any { it.index == base.subtitleIndex && !it.isTextSubtitle }
            selection = base.copy(subtitleIndex = newSub ?: base.subtitleIndex)
            if (src?.isTranscoding == true) {
                val picture = newSub != null && newSub >= 0 && src.streams.any { it.index == newSub && !it.isTextSubtitle }
                // Picture subtitles are drawn into the video by the server: ask it again
                if (picture || wasBurnedIn) { reloadHere(); return }
                val b = player.trackSelectionParameters.buildUpon()
                if (newSub == null || newSub < 0) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                else {
                    val pick = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
                        .flatMap { g -> (0 until g.length).map { g to it } }
                        .firstOrNull { (g, i) -> g.getTrackFormat(i).id?.endsWith("ext$newSub") == true }
                    if (pick != null) {
                        b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        b.setOverrideForType(TrackSelectionOverride(pick.first.mediaTrackGroup, pick.second))
                    }
                }
                player.trackSelectionParameters = b.build()
                return
            }
        }
        if (opt.group == null && type != C.TRACK_TYPE_TEXT) return
        val b = player.trackSelectionParameters.buildUpon()
        if (opt.group == null) {
            b.setTrackTypeDisabled(type, true)
        } else {
            b.setTrackTypeDisabled(type, false)
            b.setOverrideForType(TrackSelectionOverride(opt.group.mediaTrackGroup, opt.index))
        }
        player.trackSelectionParameters = b.build()
        if (type == C.TRACK_TYPE_AUDIO && watch) watchSound(opt, before?.takeIf { it.group != opt.group || it.index != opt.index })
    }

    /** Turns the details-page choice into ExoPlayer track picks once the file's tracks are known. */
    private fun applySelection() {
        pendingApplied = true
        val src = source ?: return
        // No explicit choice (next episode, Continue Watching…): use your remembered languages
        val sid = item?.seriesId ?: pendingSeriesId
        val sel = selection ?: PlaySelection(
            audioIndex = Lang.pickAudio(src.streams, src.defaultAudioIndex, sid),
            subtitleIndex = Lang.pickSubtitle(src.streams, src.defaultSubtitleIndex, sid),
        )
        val b = player.trackSelectionParameters.buildUpon()

        sel.audioIndex?.let { want ->
            val k = src.embeddedAudio.indexOf(want)
            val audio = groupsInFileOrder(C.TRACK_TYPE_AUDIO)
                .flatMap { g -> (0 until g.length).map { g to it } }
            if (k >= 0 && k < audio.size) {
                val (g, i) = audio[k]
                b.setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
            }
        }

        when (val want = sel.subtitleIndex) {
            null -> {}
            -1 -> b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            else -> {
                val text = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
                    .flatMap { g -> (0 until g.length).map { g to it } }
                val ext = text.firstOrNull { (g, i) -> g.getTrackFormat(i).id?.endsWith("ext$want") == true }
                val pick = ext ?: run {
                    val k = src.embeddedSubs.indexOf(want)
                    val embedded = text.filter { (g, i) -> g.getTrackFormat(i).id?.contains("ext") != true }
                    if (k >= 0 && k < embedded.size) embedded[k] else null
                }
                if (pick != null) {
                    b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    b.setOverrideForType(TrackSelectionOverride(pick.first.mediaTrackGroup, pick.second))
                }
            }
        }
        player.trackSelectionParameters = b.build()
    }

    // ---- The second subtitle ----
    /** A first subtitle is on (the second one is shown next to it) */
    fun firstSubOn(): Boolean = tracks(C.TRACK_TYPE_TEXT).any { it.selected && (it.group != null || (it.streamIndex ?: -1) >= 0) }

    /** One is chosen and shown together with the first */
    var secondOn by mutableStateOf(false); private set
    /** The first one is made of pictures (Blu-ray, DVD): those can't be moved */
    var firstIsPicture by mutableStateOf(false); private set
    private fun isPicture(f: androidx.media3.common.Format) =
        ((f.sampleMimeType ?: "") + " " + (f.codecs ?: "")).let { k -> listOf("pgs", "vobsub", "dvbsub").any { k.contains(it, true) } }

    /** A film remembers its own choice, a series one for all its episodes */
    private fun secondKey(): String? = item?.takeIf { it.id == currentId }?.let { it.seriesId ?: it.id }

    /** Subtitles that can be shown as the second one: text ones, except the one already shown first */
    fun secondTracks(): List<TrackOption> {
        val src = source ?: return emptyList()
        val groups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        val firstOn = groups.any { it.isSelected }
        if (!firstOn || player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return emptyList()
        val all = if (src.isTranscoding) groups.flatMap { g ->
            // (While transcoding the text subtitles come next to the video)
            (0 until g.length).mapNotNull { i ->
                val f = g.getTrackFormat(i)
                val js = f.id?.takeIf { it.contains("ext") }?.let { streamFor(C.TRACK_TYPE_TEXT, 0, it) } ?: return@mapNotNull null
                val (label, detail) = Lang.label(js)
                TrackOption(label, detail, g.isTrackSelected(i), g, i, js.language, js.index)
            }
        } else tracks(C.TRACK_TYPE_TEXT).filter { it.group != null }
        return all.filter { o ->
            val g = o.group!!
            !g.isTrackSelected(o.index) && src.streams.firstOrNull { it.index == o.streamIndex }?.isTextSubtitle != false && !isPicture(g.getTrackFormat(o.index))
        }.map { it.copy(selected = selector?.secondTrack == it.group!!.mediaTrackGroup to it.index) }
    }

    /** Subtitles this video has that can't be the second one, because they're pictures (PGS, DVD) */
    fun secondPictures(): List<Pair<String, String>> {
        val src = source ?: return emptyList()
        val first = tracks(C.TRACK_TYPE_TEXT).firstOrNull { it.selected }
        val known = src.streams.filter { it.type == "Subtitle" }
        if (known.isNotEmpty()) return known.filter { !it.isTextSubtitle && it.index != first?.streamIndex }.map { Lang.label(it) }
        // The server doesn't know this file's subtitles (some TorBox titles): go by the file itself
        return tracks(C.TRACK_TYPE_TEXT).filter { o -> o.group != null && !o.selected && isPicture(o.group.getTrackFormat(o.index)) }.map { it.label to it.detail }
    }

    /** Picked in the player: null = off */
    fun selectSecond(opt: TrackOption?) {
        secondPick = opt?.streamIndex
        secondKey()?.let { prefs.setSecondSubFor(it, if (opt == null) "off" else opt.language ?: "?") }
        secondFor = secondKey()?.let { it to (if (opt == null) "off" else opt.language ?: "?") }
        setSecond(opt)
    }
    /** The very track picked (a language can be there more than once); the language counts for the next episode */
    private var secondPick: Int? = null
    private var secondFor: Pair<String, String>? = null

    private fun setSecond(opt: TrackOption?) {
        selector?.secondTrack = opt?.let { it.group!!.mediaTrackGroup to it.index }
        secondOn = opt != null
        if (opt == null) secondCues = emptyList()
        tracksVersion++
    }

    /** Once the tracks are known (and after every change to them): show the second subtitle that belongs to this title */
    private fun applySecond() {
        firstIsPicture = player.currentTracks.groups.any { g -> g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { g.isTrackSelected(it) && isPicture(g.getTrackFormat(it)) } }
        val key = secondKey()
        if (key == null || !pendingApplied || player.currentTracks.isEmpty) return
        val want = secondFor?.takeIf { it.first == key }?.second ?: prefs.secondSubFor(key) ?: prefs.secondSubLang ?: "off"
        val list = if (want == "off") emptyList() else secondTracks()
        val same = list.filter { if (want == "?") it.language == null else Lang.same(it.language, want) }
        val pick = same.firstOrNull { it.streamIndex != null && it.streamIndex == secondPick }
            ?: same.firstOrNull { o -> source?.streams?.firstOrNull { it.index == o.streamIndex }?.isForced != true } ?: same.firstOrNull()
        if ((pick != null) != secondOn || selector?.secondTrack != pick?.let { it.group!!.mediaTrackGroup to it.index }) setSecond(pick)
    }

    // ---- Subtitles from the internet (the server's OpenSubtitles plugin) ----
    suspend fun searchSubtitles(lang3: String): Pair<List<org.phoenicx.nova.data.RemoteSubs.Result>, String?> {
        val it = item ?: return emptyList<org.phoenicx.nova.data.RemoteSubs.Result>() to tr("Still loading, try again in a moment")
        return org.phoenicx.nova.data.RemoteSubs.search(it.id, lang3)
    }

    /** Download it to the server, then switch to it right here. Returns an error message, or null. */
    suspend fun downloadSubtitle(sub: org.phoenicx.nova.data.RemoteSubs.Result, asSecond: Boolean = false): String? {
        val cur = item ?: return tr("Still loading")
        val (added, err) = org.phoenicx.nova.data.RemoteSubs.download(cur.id, source?.mediaSourceId, sub)
        if (added == null) return err
        // Every track may have a new number now: keep the sound and the first subtitle on the same ones
        source?.streams?.let { old ->
            val now = org.phoenicx.nova.data.RemoteSubs.streamsNow
            val base = selection ?: PlaySelection(mediaSourceId = source?.mediaSourceId)
            val sound = base.audioIndex ?: tracks(C.TRACK_TYPE_AUDIO).firstOrNull { it.selected }?.streamIndex
            val first = base.subtitleIndex ?: tracks(C.TRACK_TYPE_TEXT).firstOrNull { it.selected }?.streamIndex
            selection = base.copy(
                audioIndex = org.phoenicx.nova.data.RemoteSubs.renumber(sound, old, now),
                subtitleIndex = org.phoenicx.nova.data.RemoteSubs.renumber(first, old, now),
            )
        }
        if (asSecond) {
            val lang = added.language ?: "?"
            secondPick = added.index
            secondKey()?.let { prefs.setSecondSubFor(it, lang); secondFor = it to lang }
            reloadHere()
            return null
        }
        Lang.rememberSubtitle(added.language, off = false, seriesId = cur.seriesId)
        selection = (selection ?: PlaySelection(mediaSourceId = source?.mediaSourceId)).copy(subtitleIndex = added.index)
        reloadHere()
        return null
    }

    // ---- SyncPlay: the server drives the player ----
    /** Called when the group wants us to stop (the activity closes the player) */
    var onSyncStop: (() -> Unit)? = null

    override val syncItemId: String? get() = if (player.currentMediaItem?.mediaId == currentId) currentId else null
    override val syncPositionMs: Long get() = player.currentPosition.coerceAtLeast(0)
    override val syncPlayWhenReady: Boolean get() = player.playWhenReady
    override val syncReady: Boolean get() = player.playbackState == Player.STATE_READY
    override fun syncLoad(itemId: String, startMs: Long) {
        if (speed != 1f) { speed = 1f; player.setPlaybackSpeed(1f) }
        load(itemId, startMs * 10_000, StreamMode.Direct, sel = null, startPaused = true)
    }
    override fun syncPlay() { player.playWhenReady = true }
    override fun syncPause() { player.playWhenReady = false }
    override fun syncSeek(ms: Long) { player.seekTo(ms); position = ms }
    override fun syncStop() { player.playWhenReady = false; onSyncStop?.invoke() }

    fun release() {
        stallJob?.cancel(); soundJob?.cancel(); bigJob?.cancel()
        if (offline) currentId?.let { id ->
            val pos = player.currentPosition
            if (!finished && pos > 0) org.phoenicx.nova.download.Downloads.saveResume(id, pos)
        }
        progressJob?.cancel()
        val it = item
        val pos = placeNow()
        // (A finished download has already been closed)
        if (it != null && pos != null && !(offline && finished)) {
            closeOut(it, source.takeIf { !offline }, pos, ended = finished || player.playbackState == Player.STATE_ENDED)
        }
        runCatching { session?.release() }
        session = null
        player.release()
        scope.cancel()
    }
}
