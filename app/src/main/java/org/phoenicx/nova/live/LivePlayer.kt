@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package org.phoenicx.nova.live

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.Util
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import okhttp3.OkHttpClient
import kotlinx.coroutines.launch
import org.phoenicx.nova.data.Lang
import org.phoenicx.nova.i18n.I18n
import org.phoenicx.nova.i18n.tr
import java.util.concurrent.TimeUnit

/**
 * Plays one live channel after another and keeps it going by itself: a stream that drops, stalls or whose
 * picture freezes is opened again; a link that doesn't start is tried in the other ways it could be meant.
 * Every channel gets a new player, so nothing of the one before is left behind.
 */
class LivePlayer(private val context: Context, val channels: List<Channel>, start: Int) {
    var index by mutableIntStateOf(start.coerceIn(0, (channels.size - 1).coerceAtLeast(0))); private set
    val channel: Channel get() = channels[index]

    var player by mutableStateOf<ExoPlayer?>(null); private set
    var playing by mutableStateOf(false); private set
    /** Pause was pressed (not: loading) */
    var paused by mutableStateOf(false); private set
    var buffering by mutableStateOf(true); private set
    var reconnecting by mutableStateOf(false); private set
    /** The channel's picture (or its sound, for radio) is there */
    var started by mutableStateOf(false); private set
    var trouble by mutableStateOf<Trouble?>(null); private set
    /** A word to the viewer that goes away by itself */
    var hint by mutableStateOf<Pair<Long, String>?>(null); private set
    /** Goes up when the channel's sounds and subtitles have changed */
    var tracksTick by mutableIntStateOf(0); private set
    var ratio = 0f; private set

    class Trouble(val title: String, val text: String, val detail: String)

    private class Way(val url: String, val mime: String?)
    private val main = Handler(Looper.getMainLooper())
    private var ways = ArrayDeque<Way>()
    private var way: Way? = null
    private var on = false
    private var patient = false
    private var hasPlayed = false
    private var reconnects = 0
    private var lastError: PlaybackException? = null
    // Chosen once, kept for the next channels
    private var audioLang: String? = null
    private var textLang: String? = null
    private var textOff = true
    private var pausedAt = 0L

    // What the look every second goes by
    private var bufferingSince = 0L
    private var lastBuffered = -1L
    private var bufferedAt = 0L
    private var lastPosition = -1L
    private var movedAt = 0L
    private var lastFrames = -1
    private var framesAt = 0L
    private var freezes = 0
    private var told = false

    private fun now() = SystemClock.elapsedRealtime()

    fun start() {
        if (on || channels.isEmpty()) return
        on = true
        play()
        main.post(watch)
    }

    fun stop() {
        on = false
        main.removeCallbacksAndMessages(null)
        letGo()
        player?.release(); player = null; playing = false
        ahead.stop()
    }

    /** The name changes at once; the stream only starts when the button has been still for a moment */
    fun go(to: Int) {
        if (channels.isEmpty()) return
        index = ((to % channels.size) + channels.size) % channels.size
        LiveTv.playingIndex = index
        patient = false; reopened = false
        main.removeCallbacks(begin); main.removeCallbacks(again)
        way = null
        letGo()
        player?.release(); player = null
        playing = false; paused = false; started = false; trouble = null; reconnecting = false; buffering = true
        main.postDelayed(begin, 350)
    }
    fun step(by: Int) { if (channels.size > 1) go(index + by) }
    fun retry() { patient = true; reopened = false; play() }

    fun toggle() { if (paused) resume() else pause() }
    fun pause() { if (paused) return; paused = true; pausedAt = now(); player?.playWhenReady = false }
    fun resume() {
        if (trouble != null) { retry(); return }
        val p = player ?: return
        // After a longer pause: on with what's on now
        if (paused && now() - pausedAt > 15_000) p.seekToDefaultPosition()
        paused = false
        if (p.playbackState == Player.STATE_IDLE) p.prepare()
        p.playWhenReady = true
    }

    private val begin = Runnable { play() }
    private val again = Runnable { reconnect() }

    private fun play() {
        main.removeCallbacks(begin); main.removeCallbacks(again)
        val url = channel.url
        LiveTv.playingIndex = index
        letGo()
        trouble = null; reconnecting = false; started = false; paused = false
        hasPlayed = false; reconnects = 0; freezes = 0; told = false; lastError = null
        gather.reset(weak[url] ?: 0)
        channel.itemId?.let { return fromServer(it) }
        // As it is; as a stream list (links that don't say so); with the other ending
        val low = url.substringBefore('?').lowercase()
        val dash = url.lowercase().contains(".mpd")
        ways = ArrayDeque<Way>().apply {
            add(Way(url, if (dash) MimeTypes.APPLICATION_MPD else null))
            if (!url.lowercase().contains(".m3u8") && !dash) add(Way(url, MimeTypes.APPLICATION_M3U8))
            if (url.lowercase().endsWith(".ts")) add(Way(url.dropLast(3) + ".m3u8", null))
            else if (low.endsWith(".m3u8") && low.length == url.length) add(Way(url.dropLast(5) + ".ts", null))
        }
        next()
    }

    // ---- A channel of the server's own Live TV ----
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    private var opening: kotlinx.coroutines.Job? = null
    private var held: Pair<String, org.phoenicx.nova.data.JellyfinApi.LiveStream>? = null
    private val api get() = org.phoenicx.nova.NovaApp.instance.api

    private fun fromServer(id: String) {
        buffering = true
        player?.release(); player = null; way = null
        opening = scope.launch {
            try {
                val profile = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { org.phoenicx.nova.player.DeviceProfile.build() }
                val me = coroutineContext[kotlinx.coroutines.Job]
                // Left while the server is still tuning in: it's told as soon as it has the channel, or it would keep it
                val s = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    api.openChannel(id, profile).also { if (me?.isActive == false) api.reportLive("/Stopped", id, it) }
                }
                kotlinx.coroutines.currentCoroutineContext().let { if (it[kotlinx.coroutines.Job]?.isActive == false) throw kotlinx.coroutines.CancellationException() }
                held = id to s
                ways = ArrayDeque<Way>().apply { add(Way(s.url, if (s.hls) MimeTypes.APPLICATION_M3U8 else null)) }
                next()
                api.reportLive("", id, s)
                while (true) { kotlinx.coroutines.delay(30_000); api.reportLive("/Progress", id, s, paused) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                buffering = false
                trouble = Trouble(tr("Channel unavailable"), tr("Your server couldn't open this channel."), e.message ?: "")
            }
        }
    }

    /** The server can free the channel */
    private fun letGo() {
        opening?.cancel(); opening = null
        val (id, s) = held ?: return
        held = null
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { api.reportLive("/Stopped", id, s) }
    }

    private fun next() { ways.removeFirst().let { way = it; build(); load(it) } }

    private fun build() {
        player?.release()
        val renderers = LiveRenderers(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        // Starts with a second of picture, reads up to 30 s ahead, never more than 24 MB: a small stick stays quick for hours
        val load = gather.control()
        ahead.stop()
        // Good quality from the start; it goes down by itself when the connection can't keep up
        val speed = DefaultBandwidthMeter.Builder(context).setInitialBitrateEstimate(6_000_000L).build()
        val p = ExoPlayer.Builder(context, renderers).setLoadControl(load).setBandwidthMeter(speed)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK).build()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(audioLang).setPreferredTextLanguage(textLang).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, textOff).build()
        p.addListener(object : Player.Listener {
            private val mine get() = player === p
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (mine) playing = isPlaying }
            override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) {
                // Headphones pulled out, another app plays: that's a pause too
                if (mine && !ready && !paused) { paused = true; pausedAt = now() }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (!mine) return
                buffering = state == Player.STATE_BUFFERING
                // It ran dry while playing: from now on more is collected before it goes on
                if (state == Player.STATE_BUFFERING && hasPlayed && !reconnecting && !paused && steady && now() - readyAt > 500) ranDry()
                if (state == Player.STATE_BUFFERING) {
                    if (bufferingSince == 0L) { bufferingSince = now(); lastBuffered = -1; bufferedAt = now() }
                } else bufferingSince = 0L
                if (state == Player.STATE_READY) {
                    readyAt = now(); steady = true
                    hasPlayed = true; reconnects = 0; reconnecting = false; reopened = false
                    lastPosition = -1; movedAt = now(); lastFrames = -1; framesAt = now()
                    if (p.videoFormat == null) started = true
                }
                // Something live doesn't end: the connection was cut
                if (state == Player.STATE_ENDED && way != null) later()
            }
            // One quality only: the next pieces are fetched side by side, which is faster over a long distance
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (mine) (p.currentManifest as? androidx.media3.exoplayer.hls.HlsManifest)?.let { ahead.list(it) }
            }
            override fun onRenderedFirstFrame() { if (mine) { started = true; lastFrames = -1; framesAt = now() } }
            override fun onVideoSizeChanged(v: androidx.media3.common.VideoSize) {
                if (mine && v.width > 0 && v.height > 0) ratio = v.width * v.pixelWidthHeightRatio / v.height
            }
            override fun onTracksChanged(t: Tracks) {
                if (!mine) return
                tracksTick++
                val video = t.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                if (video.isNotEmpty() && video.none { g -> (0 until g.length).any { g.isTrackSupported(it) } })
                    { told = true; hint = now() to tr("This device can't show this channel's picture ({0})", codec(video.first().getTrackFormat(0).sampleMimeType)) }
                // Once per channel: there is something to choose
                else if (!told && options(C.TRACK_TYPE_AUDIO).size > 1) { told = true; hint = now() to tr("This channel has more than one language: press the Audio button") }
            }
            override fun onPlayerError(e: PlaybackException) { if (mine) failed(e) }
        })
        // For "Info": which decoders really work
        videoBy = null; audioBy = null; meter = speed
        p.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onVideoDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String, at: Long, took: Long) { if (player === p) videoBy = name }
            override fun onAudioDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String, at: Long, took: Long) { if (player === p) audioBy = name }
        })
        p.addAnalyticsListener(androidx.media3.exoplayer.util.EventLogger("PXLOG"))
        player = p
    }
    private var videoBy: String? = null
    private var audioBy: String? = null
    private var meter: DefaultBandwidthMeter? = null

    private fun load(w: Way) {
        val p = player ?: return
        val c = channel
        buffering = true
        now().let { bufferingSince = it; bufferedAt = it; movedAt = it; framesAt = it }
        lastPosition = -1; lastBuffered = -1; lastFrames = -1
        steady = false
        val client = if (patient) slowHttp else Companion.http
        val http = OkHttpDataSource.Factory(client).setUserAgent(c.userAgent ?: BROWSER)
        c.referer?.let { http.setDefaultRequestProperties(mapOf("Referer" to it)) }
        ahead.start(client, c.userAgent ?: BROWSER, c.referer)
        try {
            val item = MediaItem.Builder().setUri(w.url).setMimeType(w.mime)
                // Always at its own speed (small changes to catch up sound wrong on many TVs)
                .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build()).build()
            val retries = Quick(if (hasPlayed) 3 else 1)
            val source = if (Util.inferContentTypeForUriAndMimeType(android.net.Uri.parse(w.url), w.mime) == C.CONTENT_TYPE_HLS)
                HlsMediaSource.Factory(ahead.over(http))
                    // Looks into the stream itself: many lists only name the picture, and then there would be no sound
                    .setAllowChunklessPreparation(false)
                    .setExtractorFactory(DefaultHlsExtractorFactory())
                    .setLoadErrorHandlingPolicy(retries).createMediaSource(item)
            else DefaultMediaSourceFactory(http, DefaultExtractorsFactory().setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS))
                .setLoadErrorHandlingPolicy(retries).createMediaSource(item)
            p.setMediaSource(source)
            p.prepare()
            p.playWhenReady = true
        } catch (e: Exception) {
            main.post { failed(PlaybackException(e.message, e, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)) }
        }
    }

    private val ahead = Ahead()
    private val gather = Gather()
    private var steady = false
    private var readyAt = 0L

    private fun ranDry() {
        gather.more()
        weak[channel.url] = gather.stalls
        val need = ahead.needs(); val got = ahead.speed()
        // More than once: say why, when it's the connection
        if (gather.stalls >= 2 && need > 0 && got > 0 && got < need * 1.15) hint = now() to tr("This channel needs {0} Mbps and has only one quality. The connection to its server gives {1} Mbps now",
            String.format(java.util.Locale.US, "%.1f", need), String.format(java.util.Locale.US, "%.1f", got))
    }

    private val watch = object : Runnable {
        override fun run() {
            look()
            if (on) main.postDelayed(this, 1000)
        }
    }

    private fun look() {
        val p = player ?: return
        val t = now()
        if (way == null || !p.playWhenReady || p.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
            bufferedAt = t; movedAt = t; framesAt = t
            return
        }
        when (p.playbackState) {
            Player.STATE_BUFFERING -> if (hasPlayed) {
                // Slow but still arriving: only needs time. Nothing arriving any more: open it again
                if (p.bufferedPosition != lastBuffered) { lastBuffered = p.bufferedPosition; bufferedAt = t }
                if (t - bufferedAt > 8_000) { bufferedAt = t; reconnect() }
            } else if (bufferingSince != 0L && t - bufferingSince > (if (patient) 30_000 else 12_000)) { bufferingSince = 0L; nextOr(null) }
            Player.STATE_READY -> {
                if (p.currentPosition != lastPosition) { lastPosition = p.currentPosition; movedAt = t }
                else if (t - movedAt > 5_000) { movedAt = t; reconnect(); return }
                // The sound goes on but the picture stands still: a new decoder helps
                val frames = if (p.videoFormat != null) p.videoDecoderCounters else null
                if (frames != null && p.isPlaying) {
                    frames.ensureUpdated()
                    if (frames.renderedOutputBufferCount != lastFrames) { lastFrames = frames.renderedOutputBufferCount; framesAt = t }
                    else if (t - framesAt > 6_000) {
                        framesAt = t; freezes++
                        if (freezes <= 3) reconnect() else if (freezes == 4) hint = t to tr("This channel's video is too heavy for this device")
                    }
                } else framesAt = t
            }
        }
    }

    private fun later() {
        main.removeCallbacks(again)
        if (reconnects >= 12) { giveUp(lastError); return }
        reconnecting = true; buffering = true
        main.postDelayed(again, if (reconnects < 5) 1000L else 3000L)
    }

    private fun reconnect() {
        val w = way ?: return
        if (reconnects >= 12) { giveUp(lastError); return }
        reconnects++
        reconnecting = true
        build(); load(w)
    }

    private fun failed(e: PlaybackException) {
        lastError = e
        when {
            // Too far behind what's on now: jump there
            e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> player?.run { seekToDefaultPosition(); prepare() }
            hasPlayed -> later()
            else -> nextOr(e)
        }
    }

    private fun nextOr(e: PlaybackException?) { if (ways.isNotEmpty()) next() else giveUp(e ?: lastError) }

    /** The server's own channel was opened a second time already */
    private var reopened = false

    private fun giveUp(e: PlaybackException?) {
        // The server ended its stream meanwhile (restarted, or somebody stopped it): asked once for a new one
        if (channel.itemId != null && !reopened) { reopened = true; play(); return }
        main.removeCallbacks(again)
        way = null; player?.stop(); buffering = false; reconnecting = false; playing = false
        trouble = explain(e)
    }

    private fun explain(e: PlaybackException?): Trouble {
        var code = 0; var slow = e == null; var lost = false; var refused = false
        var c: Throwable? = e?.cause
        while (c != null) {
            when (c) {
                is HttpDataSource.InvalidResponseCodeException -> code = c.responseCode
                is java.net.SocketTimeoutException -> slow = true
                is java.net.UnknownHostException -> lost = true
                is java.net.ConnectException -> refused = true
            }
            c = c.cause
        }
        val n = e?.errorCode ?: 0
        val detail = when {
            code != 0 -> "HTTP $code"
            e != null -> e.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')
            else -> ""
        }
        val (a, b) = when {
            n in 6000..6999 -> tr("Protected channel") to tr("It only plays in the broadcaster's own app.")
            code in listOf(401, 403, 451, 458) -> tr("Channel unavailable") to tr("Its server doesn't allow it here. Some channels only work in certain countries.")
            code in listOf(404, 410) -> tr("Channel offline") to tr("Its link doesn't work any more, or it isn't broadcasting now.")
            code >= 500 -> tr("The channel's server has a problem") to tr("Try again a little later.")
            lost || refused -> tr("Can't reach the channel") to tr("Its server is switched off, or there is no internet.")
            slow || n == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT || n == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                tr("The channel doesn't answer") to tr("Its server is very slow or off. Try again waits longer.")
            n in 4000..4999 -> tr("This device can't play this channel") to tr("Its video or sound is in a form this device doesn't know.")
            else -> tr("Channel unavailable") to tr("What its server sent can't be played.")
        }
        return Trouble(a, b, detail)
    }

    // ---- Sound and subtitles ----
    class Option(val name: String, val detail: String, val selected: Boolean, internal val group: Tracks.Group?, internal val at: Int)

    fun options(type: Int): List<Option> {
        val p = player ?: return emptyList()
        val off = p.trackSelectionParameters.disabledTrackTypes.contains(type)
        val out = ArrayList<Option>()
        for (g in p.currentTracks.groups) if (g.type == type) for (i in 0 until g.length) if (g.isTrackSupported(i)) {
            val f = g.getTrackFormat(i)
            val lang = f.language?.takeIf { it != C.LANGUAGE_UNDETERMINED }?.let { Lang.name(it) }?.let { I18n.spoken(it) }
            val label = f.label?.takeIf { it.isNotBlank() }
            val main = lang ?: label ?: ((if (type == C.TRACK_TYPE_AUDIO) tr("Audio") else tr("Subtitles")) + " " + (out.size + 1))
            val more = listOfNotNull(label?.takeIf { it != main }, sound(f), "CC".takeIf { f.sampleMimeType == MimeTypes.APPLICATION_CEA608 || f.sampleMimeType == MimeTypes.APPLICATION_CEA708 })
            out += Option(main, more.joinToString(" · "), !off && g.isTrackSelected(i), g, i)
        }
        if (type == C.TRACK_TYPE_TEXT) out.add(0, Option(tr("Off"), "", out.none { it.selected }, null, -1))
        return out
    }

    private fun sound(f: Format): String? = when (f.channelCount) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> null }

    fun choose(type: Int, o: Option) {
        val p = player ?: return
        val b = p.trackSelectionParameters.buildUpon()
        if (o.group == null) { b.setTrackTypeDisabled(type, true); textOff = true }
        else {
            val lang = o.group.getTrackFormat(o.at).language
            b.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, o.at))
            if (type == C.TRACK_TYPE_AUDIO) { audioLang = lang; b.setPreferredAudioLanguage(lang) }
            else { textLang = lang; textOff = false; b.setPreferredTextLanguage(lang) }
        }
        p.trackSelectionParameters = b.build()
        tracksTick++
    }

    /** For "Info": what is really playing */
    fun facts(): List<String> {
        val p = player ?: return emptyList()
        val v = p.videoFormat; val a = p.audioFormat
        fun mbit(n: Int) = if (n > 0) String.format(java.util.Locale.US, "%.1f Mbps", n / 1e6) else null
        return listOfNotNull(
            v?.let { listOfNotNull("${it.width}×${it.height}", it.frameRate.takeIf { r -> r > 0 }?.let { r -> "${Math.round(r)} fps" }, codec(it.sampleMimeType), mbit(it.bitrate)).joinToString(" · ") },
            a?.let { listOfNotNull(codec(it.sampleMimeType), sound(it), it.sampleRate.takeIf { r -> r > 0 }?.let { r -> "${r / 1000} kHz" }, audioBy).joinToString(" · ") },
            videoBy?.let { n -> tr("Decoder: {0}", n) + " · " + if (n.contains("ffmpeg", true) || n.startsWith("c2.android", true) || n.startsWith("OMX.google", true)) tr("in the app") else tr("in the device") },
            p.videoDecoderCounters?.let { c -> c.ensureUpdated(); tr("Pictures shown: {0}, lost: {1}", c.renderedOutputBufferCount, c.droppedBufferCount) },
            tr("Read ahead: {0} s", String.format(java.util.Locale.US, "%.1f", (p.bufferedPosition - p.currentPosition).coerceAtLeast(0) / 1000.0)) +
                " · " + tr("Connection: {0} Mbps", String.format(java.util.Locale.US, "%.1f", ahead.speed().takeIf { it > 0 } ?: ((meter?.bitrateEstimate ?: 0) / 1e6))),
        )
    }

    private fun codec(m: String?) = when (m) {
        MimeTypes.VIDEO_MPEG2 -> "MPEG-2"; MimeTypes.VIDEO_H264 -> "H.264"; MimeTypes.VIDEO_H265 -> "HEVC"; MimeTypes.VIDEO_AV1 -> "AV1"
        MimeTypes.AUDIO_AAC -> "AAC"; MimeTypes.AUDIO_AC3 -> "AC-3"; MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "E-AC-3"; MimeTypes.AUDIO_MPEG_L2 -> "MP2"; MimeTypes.AUDIO_MPEG -> "MP3"
        else -> m?.substringAfter('/')?.uppercase() ?: "?"
    }

    private class Quick(tries: Int) : DefaultLoadErrorHandlingPolicy(tries) {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            super.getRetryDelayMsFor(info).let { if (it == C.TIME_UNSET) it else 1000L }
    }

    private companion object {
        /** Channels that ran dry since PHOENIXA was opened: they start with more in hand */
        val weak = HashMap<String, Int>()
        // Some servers turn away players they don't know
        const val BROWSER = "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
        val http by lazy { OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build() }
        val slowHttp by lazy { http.newBuilder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build() }
    }
}

/** The device's own decoders first; MPEG-1/2 pictures (old satellite channels) it doesn't know are decoded in the app */
private class LiveRenderers(context: Context) : DefaultRenderersFactory(context) {
    override fun buildVideoRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
        enableDecoderFallback: Boolean, eventHandler: Handler, eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long, out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
    ) {
        super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
        out.removeAll { it.javaClass.name.contains("FfmpegVideoRenderer") }
        runCatching { out.add(androidx.media3.decoder.ffmpeg.ExperimentalFfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, 50)) }
    }
}
