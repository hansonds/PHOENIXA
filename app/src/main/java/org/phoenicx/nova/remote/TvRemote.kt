package org.phoenicx.nova.remote

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import org.phoenicx.nova.MainActivity
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.player.PlayerActivity
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * TVs: while PHOENIXA is on the screen it stays connected to the server, so a phone signed in as the same
 * person can be its remote. The phone's buttons come through the server and are pressed here like those of
 * the TV's own remote (only inside PHOENIXA).
 */
object TvRemote {
    private val main = Handler(Looper.getMainLooper())
    private val keys = Executors.newSingleThreadExecutor()
    private val keyboard = Instrumentation()

    private var top: Activity? = null
    private var showing = 0
    private var ws: WebSocket? = null
    /** Whose connection it is */
    private var who: String? = null
    private var tries = 0
    private var beat = 30_000L

    fun start(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { showing++; main.removeCallbacks(gone); look() }
            override fun onActivityResumed(a: Activity) { top = a }
            override fun onActivityStopped(a: Activity) {
                showing--
                // (A moment later: opening the player stops one page while the next starts)
                if (showing <= 0) main.postDelayed(gone, 1500)
            }
            override fun onActivityDestroyed(a: Activity) { if (top === a) top = null }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        })
    }

    private val gone = Runnable { if (showing <= 0) close() }
    private val again = Runnable { look() }
    private val alive = object : Runnable {
        override fun run() {
            ws?.send("{\"MessageType\":\"KeepAlive\"}") ?: return
            main.postDelayed(this, beat)
        }
    }

    private fun close() {
        main.removeCallbacks(again); main.removeCallbacks(alive)
        ws?.close(1000, null); ws = null; who = null
    }

    /** Connected as the person who is signed in now? Looked at every few seconds, as profiles can be switched */
    private fun look() {
        main.removeCallbacks(again)
        if (showing <= 0) return
        val app = NovaApp.instance
        val now = app.prefs.activeKey?.takeIf { app.api.isLoggedIn }?.let { it + app.prefs.token }
        if (now != who) { close(); who = now; tries = 0 }
        if (ws == null && now != null) open()
        main.postDelayed(again, 5000)
    }

    private fun open() {
        // After failures: less and less often, at most every minute
        if (tries > 0 && System.currentTimeMillis() < notBefore) return
        val app = NovaApp.instance
        val token = app.prefs.token ?: return
        val url = app.prefs.server.trimEnd('/').replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") +
            "/socket?ApiKey=$token&api_key=$token&deviceId=${app.prefs.deviceId}"
        val req = runCatching { Request.Builder().url(url).header("Authorization", app.api.authHeader()).build() }.getOrNull() ?: return
        val client = app.api.http.newBuilder().pingInterval(25, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()
        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { main.post { if (ws === webSocket) { tries = 0; introduce() } } }
            override fun onMessage(webSocket: WebSocket, text: String) {
                main.post { if (ws === webSocket) runCatching { heard(JSONObject(text), text) } }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { main.post { lost(webSocket) } }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { main.post { lost(webSocket) } }
        })
    }

    private var notBefore = 0L
    private fun lost(w: WebSocket) {
        if (ws !== w) return
        ws = null; main.removeCallbacks(alive)
        tries++
        notBefore = System.currentTimeMillis() + (3000L * tries * tries).coerceAtMost(60_000L)
    }

    private val audio get() = NovaApp.instance.getSystemService(AudioManager::class.java)

    /** Tells the server which buttons this TV understands */
    private fun introduce() {
        main.removeCallbacks(tellField)
        val can = mutableListOf("MoveUp", "MoveDown", "MoveLeft", "MoveRight", "Select", "Back", "GoHome", "GoToSearch", "SendString", "DisplayContent")
        if (audio?.isVolumeFixed == false) can += listOf("VolumeUp", "VolumeDown", "ToggleMute")
        val body = JSONObject().put("PlayableMediaTypes", JSONArray(listOf("Video"))).put("SupportedCommands", JSONArray(can)).put("SupportsMediaControl", true)
            // (The one free text of a device that others see: which text box is chosen here, never what's in it)
            .put("AppStoreUrl", field?.let { "phoenixa-typing|" + (if (it.editing) "1" else "0") + "|" + (if (it.password) "1" else "0") + "|" + it.label } ?: "")
        posts.execute { runCatching { kotlinx.coroutines.runBlocking { NovaApp.instance.api.raw("POST", "/Sessions/Capabilities/Full", body) } } }
    }

    // ---- Typing with the phone's keyboard ----

    /** A text box the highlight is on; [editing]: OK was pressed and it's open for typing */
    class Field(val label: String, val password: Boolean, val editing: Boolean, val set: (String) -> Unit, val done: () -> Unit)
    private var field: Field? = null
    private val posts = Executors.newSingleThreadExecutor()
    private val tellField = Runnable { if (ws != null) introduce() }

    fun chosen(f: Field) { field = f; main.removeCallbacks(tellField); main.postDelayed(tellField, 150) }
    fun left(f: Field) { if (field === f) { field = null; main.removeCallbacks(tellField); main.postDelayed(tellField, 250) } }

    private fun heard(m: JSONObject, text: String) {
        when (m.optString("MessageType")) {
            "ForceKeepAlive" -> {
                beat = (m.optLong("Data", 60).coerceAtLeast(10) * 1000) / 2
                main.removeCallbacks(alive); main.post(alive)
            }
            // (The server uses only one of a TV's connections: a watch party's messages can come here)
            "SyncPlayGroupUpdate", "SyncPlayCommand" -> org.phoenicx.nova.syncplay.SyncPlay.heardElsewhere(text)
            else -> command(m)
        }
    }

    /** A button of the phone (or "Play on" of another Jellyfin app); true when it was one */
    fun command(m: JSONObject): Boolean {
        if (!NovaApp.instance.isTv || showing <= 0) return false
        val d = m.optJSONObject("Data") ?: return false
        when (m.optString("MessageType")) {
            "GeneralCommand" -> general(d.optString("Name"), d.optJSONObject("Arguments") ?: JSONObject())
            "Playstate" -> { main.removeCallbacks(tell); main.postDelayed(tell, 900); when (d.optString("Command")) {
                "PlayPause" -> press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                "Pause" -> press(KeyEvent.KEYCODE_MEDIA_PAUSE)
                "Unpause" -> press(KeyEvent.KEYCODE_MEDIA_PLAY)
                "Rewind" -> press(KeyEvent.KEYCODE_MEDIA_REWIND)
                "FastForward" -> press(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
                "NextTrack" -> press(KeyEvent.KEYCODE_MEDIA_NEXT)
                "PreviousTrack" -> press(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                "Seek" -> (top as? PlayerActivity)?.goTo(d.optLong("SeekPositionTicks", 0) / 10_000)
                "Stop" -> leavePlayer()
            } }
            "Play" -> {
                val id = d.optJSONArray("ItemIds")?.let { it.optString(d.optInt("StartIndex", 0)) }?.takeIf { it.isNotBlank() } ?: return true
                if (d.optString("PlayCommand", "PlayNow") == "PlayNow") top?.let { startHere(it, id, d) }
            }
            else -> return false
        }
        return true
    }

    /** The phone sees at once where the film is now */
    private val tell = Runnable { (top as? PlayerActivity)?.tellPlace() }

    private fun startHere(a: Activity, id: String, d: JSONObject) {
        fun index(k: String) = if (d.isNull(k)) null else d.optInt(k)
        val sel = org.phoenicx.nova.data.PlaySelection(
            mediaSourceId = if (d.isNull("MediaSourceId")) null else d.optString("MediaSourceId").takeIf { it.isNotBlank() },
            audioIndex = index("AudioStreamIndex"), subtitleIndex = index("SubtitleStreamIndex"),
        ).takeIf { it.mediaSourceId != null || it.audioIndex != null || it.subtitleIndex != null }
        val ticks = if (d.isNull("StartPositionTicks")) 0 else d.optLong("StartPositionTicks", 0)
        // This TV is in a watch party: it starts for the whole group
        if (org.phoenicx.nova.syncplay.SyncPlay.inGroup) {
            org.phoenicx.nova.syncplay.SyncPlay.startFromPhone(id); return
        }
        if (a is org.phoenicx.nova.live.LivePlayerActivity) a.finish()
        if (a is PlayerActivity && !a.isFinishing) a.playInstead(id, ticks, sel) else PlayerActivity.start(a, id, ticks, sel)
    }

    private fun general(name: String, args: JSONObject) {
        when (name) {
            "MoveUp" -> press(KeyEvent.KEYCODE_DPAD_UP)
            "MoveDown" -> press(KeyEvent.KEYCODE_DPAD_DOWN)
            "MoveLeft" -> press(KeyEvent.KEYCODE_DPAD_LEFT)
            "MoveRight" -> press(KeyEvent.KEYCODE_DPAD_RIGHT)
            "Select" -> press(KeyEvent.KEYCODE_DPAD_CENTER)
            "Back" -> press(KeyEvent.KEYCODE_BACK)
            "VolumeUp" -> volume(AudioManager.ADJUST_RAISE)
            "VolumeDown" -> volume(AudioManager.ADJUST_LOWER)
            "ToggleMute" -> volume(AudioManager.ADJUST_TOGGLE_MUTE)
            "GoHome" -> home.value++
            "GoToSearch" -> top?.let { org.phoenicx.nova.search.VoiceSearch.open(it, null, listen = false) }
            // A playlist sent from the phone (Settings → IPTV M3U)
            "SendString" -> if (args.optString("PhoenixaPlaylist").isNotBlank()) org.phoenicx.nova.live.LiveTv.fromPhone(args.optString("PhoenixaPlaylist"), args.optString("PhoenixaPlaylistName"))
            // Typed on the phone: into the text box that's chosen here
            else if (args.has("PhoenixaText") || args.has("PhoenixaDone")) field?.let { f ->
                if (args.has("PhoenixaText")) f.set(args.optString("PhoenixaText").take(4000))
                if (args.optString("PhoenixaDone") == "true") main.post { f.done() }
            }
            else args.optString("String").trim().take(120).takeIf { it.isNotEmpty() }?.let { q ->
                top?.let { org.phoenicx.nova.search.VoiceSearch.open(it, q) }
            }
            "DisplayContent" -> args.optString("ItemId").takeIf { it.isNotBlank() }?.let { MainActivity.pendingOpen.value = it; leavePlayer() }
        }
        if (name == "GoHome") leavePlayer()
    }

    /** Counts up when the phone asks for Home (NovaRoot goes there) */
    val home = androidx.compose.runtime.mutableIntStateOf(0)

    private fun leavePlayer() { top?.takeIf { it is PlayerActivity || it is org.phoenicx.nova.live.LivePlayerActivity }?.finish() }

    private fun volume(how: Int) { runCatching { audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, how, AudioManager.FLAG_SHOW_UI) } }

    /** Exactly what the TV's own remote does: a real press in PHOENIXA's window (menus and questions included) */
    private fun press(code: Int) = keys.execute {
        if (showing <= 0) return@execute
        // Back on the first page would leave PHOENIXA, and the phone couldn't open it again: not from there
        if (code == KeyEvent.KEYCODE_BACK) {
            val stay = java.util.concurrent.FutureTask {
                val a = top as? MainActivity
                a != null && a.hasWindowFocus() && !a.onBackPressedDispatcher.hasEnabledCallbacks()
            }
            main.post(stay)
            if (runCatching { stay.get(2, TimeUnit.SECONDS) }.getOrDefault(false)) return@execute
        }
        val sent = runCatching {
            keyboard.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, code))
            keyboard.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, code))
        }.isSuccess
        // (Not allowed on this TV, or something else is in front: straight to the page)
        if (!sent) main.post {
            val a = top ?: return@post
            a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
    }
}
