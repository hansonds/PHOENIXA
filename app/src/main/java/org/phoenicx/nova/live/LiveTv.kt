package org.phoenicx.nova.live

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.i18n.tr
import java.io.BufferedReader
import java.io.File
import java.util.concurrent.TimeUnit

/** An M3U link the owner of this device added */
data class Playlist(val id: String, val name: String, val url: String)

data class Channel(
    val name: String, val url: String, val logo: String?, val group: String,
    /** What some servers insist on */
    val userAgent: String? = null, val referer: String? = null,
)

data class ChannelGroup(val name: String, val channels: List<Channel>)

/**
 * Live TV from the person's own M3U playlists. They belong to this device, not to a profile: everyone who
 * uses PHOENIXA here sees the same one. PHOENIXA itself brings no playlist and no channels.
 */
object LiveTv {
    private val sp by lazy { NovaApp.instance.getSharedPreferences("live", Context.MODE_PRIVATE) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    var playlists by mutableStateOf(readList()); private set
    var activeId by mutableStateOf(sp.getString("active", null)); private set
    val active: Playlist? get() = playlists.firstOrNull { it.id == activeId }

    /** The active playlist's channels by group, in the playlist's own order; null = not read yet */
    var groups by mutableStateOf<List<ChannelGroup>?>(null); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    /** Whose [groups] these are */
    private var shownId: String? = null

    /** The channels the player goes through, and the one it's on (the list shows that one when it's back) */
    var playing: List<Channel> = emptyList()
    var playingIndex by mutableStateOf(-1)

    private fun readList(): List<Playlist> = runCatching {
        val a = JSONArray(sp.getString("list", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Playlist(o.getString("id"), o.getString("name"), o.getString("url")) } }
    }.getOrDefault(emptyList())

    private fun keep(l: List<Playlist>) {
        playlists = l
        sp.edit().putString("list", JSONArray().apply { l.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url)) } }.toString()).apply()
    }

    fun activate(id: String?) {
        activeId = id
        sp.edit().putString("active", id).apply()
        if (shownId != id) { groups = null; error = null; shownId = null }
        if (id != null) open()
    }

    fun remove(id: String) {
        keep(playlists.filter { it.id != id })
        file(id).delete()
        if (activeId == id) activate(null)
    }

    /** What was typed or pasted, as a link that can be opened; null = that isn't a link */
    fun tidy(text: String): String? {
        var t = text.trim().trim('"', '<', '>').trim()
        if (t.isEmpty() || t.any { it.isWhitespace() }) return null
        if (!t.contains("://")) t = "https://$t"
        if (!t.startsWith("http://", true) && !t.startsWith("https://", true)) return null
        // The page of a file on GitHub: the file itself
        Regex("^https?://(?:www\\.)?github\\.com/([^/]+)/([^/]+)/(?:blob|raw)/(.+)$", RegexOption.IGNORE_CASE).find(t)?.let { m ->
            t = "https://raw.githubusercontent.com/${m.groupValues[1]}/${m.groupValues[2]}/${m.groupValues[3].substringBefore('?').removePrefix("refs/heads/")}"
        }
        val host = runCatching { java.net.URI(t.substringBefore('|')).host }.getOrNull() ?: return null
        return t.takeIf { host.contains('.') || host.equals("localhost", true) || host.contains(':') }
    }

    private fun nameFrom(url: String): String =
        java.net.URLDecoder.decode(url.substringBefore('?').trimEnd('/').substringAfterLast('/').ifBlank { url.substringAfter("://") }, "UTF-8")
            .replace(Regex("\\.m3u8?$", RegexOption.IGNORE_CASE), "").take(40).ifBlank { "M3U" }

    /**
     * Adds a playlist (or changes [old]) once its channels could really be read, and makes it the active one.
     * Returns what went wrong, or null.
     */
    suspend fun add(link: String, name: String, old: Playlist? = null): String? {
        var url = tidy(link) ?: return tr("That isn't a link")
        val list = try { read(url) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            // Typed without http(s): perhaps the server only knows the plain one
            val plain = if (!link.contains("://")) url.replaceFirst("https://", "http://") else null
            val second = plain?.let { p -> try { read(p) } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (_: Exception) { null } }
                ?: return why(e)
            url = plain!!; second
        }
        if (list.isEmpty()) return tr("No channels found in this link")
        // The same link again: that one is used, not a second copy
        val same = old ?: playlists.firstOrNull { it.url == url }
        val p = Playlist(same?.id ?: "p${System.currentTimeMillis()}", name.trim().take(60).ifBlank { same?.name?.takeIf { old == null } ?: nameFrom(url) }, url)
        withContext(Dispatchers.IO) { store(p.id, list) }
        keep(if (same != null) playlists.map { if (it.id == p.id) p else it } else playlists + p)
        shownId = p.id; error = null
        groups = byGroup(list)
        activate(p.id)
        return null
    }

    private fun why(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> tr("Can't find that address")
        is Status -> if (e.code == 404) tr("There is no file at that link") else tr("The server answered {0}", e.code)
        else -> tr("Couldn't open that link")
    }

    /** Live TV is opened: what was saved shows at once, and it's looked at for changes now and then */
    fun open(now: Boolean = false) {
        val p = active ?: return
        scope.launch {
            if (shownId != p.id || groups == null) {
                val saved = withContext(Dispatchers.IO) { restore(p.id) }
                if (activeId != p.id) return@launch
                if (saved != null) { groups = byGroup(saved); shownId = p.id }
            }
            val age = System.currentTimeMillis() - file(p.id).lastModified()
            if (now || groups == null || age > 30 * 60_000L || age < 0) refresh(p)
        }
    }

    private val one = Mutex()
    private suspend fun refresh(p: Playlist) = one.withLock {
        if (activeId != p.id) return@withLock
        loading = true
        try {
            val list = read(p.url)
            if (list.isEmpty()) { if (groups == null) error = tr("No channels found in this link") }
            else {
                withContext(Dispatchers.IO) { store(p.id, list) }
                if (activeId == p.id) {
                    val fresh = byGroup(list)
                    if (fresh != groups) groups = fresh
                    shownId = p.id; error = null
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) { if (groups == null && activeId == p.id) error = why(e) // (no internet: the saved ones stay)
        } finally { loading = false }
    }

    private fun byGroup(l: List<Channel>) = l.groupBy { it.group }.map { ChannelGroup(it.key, it.value) }

    // ---- Kept on the device, so it opens at once ----
    private fun file(id: String) = File(NovaApp.instance.filesDir, "live/$id.json")

    private fun store(id: String, l: List<Channel>) {
        val a = JSONArray()
        l.forEach { c -> a.put(JSONObject().put("n", c.name).put("u", c.url).put("g", c.group).put("l", c.logo).put("a", c.userAgent).put("r", c.referer)) }
        val f = file(id); f.parentFile?.mkdirs()
        val t = File(f.path + ".tmp"); t.writeText(a.toString())
        if (!t.renameTo(f)) { f.delete(); t.renameTo(f) }
    }

    private fun restore(id: String): List<Channel>? = runCatching {
        val a = JSONArray(file(id).readText())
        fun JSONObject.text(k: String) = if (has(k)) getString(k) else null
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Channel(o.getString("n"), o.getString("u"), o.text("l"), o.getString("g"), o.text("a"), o.text("r")) } }
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    // ---- Reading the M3U ----
    private class Status(val code: Int) : Exception("HTTP $code")
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build()
    }

    private suspend fun read(url: String): List<Channel> = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("User-Agent", "PHOENIXA").header("Cache-Control", "no-cache").build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw Status(r.code)
            r.body?.charStream()?.buffered()?.let { parse(it) } ?: emptyList()
        }
    }

    /** At most this many (a list of a whole provider can be endless, a TV stick's memory isn't) */
    private const val MOST = 20_000

    fun parse(r: BufferedReader): List<Channel> {
        val out = ArrayList<Channel>()
        var name: String? = null; var logo: String? = null; var group = ""; var ua: String? = null; var ref: String? = null
        var first = true
        while (out.size < MOST) {
            var line = (r.readLine() ?: break).trim()
            if (first) { line = line.removePrefix("\uFEFF"); first = false }
            when {
                line.isEmpty() -> {}
                line.startsWith("#EXTINF", true) -> {
                    // The name comes after the first comma that isn't inside quotes (links to pictures can have commas too)
                    var comma = -1; var quoted = false
                    for (i in line.indices) { if (line[i] == '"') quoted = !quoted else if (line[i] == ',' && !quoted) { comma = i; break } }
                    val head = if (comma >= 0) line.substring(0, comma) else line
                    name = (if (comma >= 0) line.substring(comma + 1).trim() else "").ifEmpty { attr(head, "tvg-name") ?: "?" }
                    logo = attr(head, "tvg-logo")?.takeIf { it.startsWith("http", true) }
                    group = attr(head, "group-title") ?: ""
                    ua = attr(head, "http-user-agent"); ref = attr(head, "http-referrer") ?: attr(head, "http-referer")
                }
                line.startsWith("#EXTGRP:", true) -> group = line.substring(8).trim()
                line.startsWith("#EXTVLCOPT:", true) -> {
                    val k = line.substring(11).substringBefore('=').trim().lowercase(); val v = line.substringAfter('=', "").trim()
                    if (v.isNotEmpty()) { if (k == "http-user-agent") ua = v; if (k == "http-referrer" || k == "http-referer") ref = v }
                }
                line.startsWith("#") -> {}
                name != null -> {
                    // "link|User-Agent=…&Referer=…", as Kodi writes it
                    line.substringAfter('|', "").split('&').forEach { p ->
                        val v = runCatching { java.net.URLDecoder.decode(p.substringAfter('=', "").trim(), "UTF-8") }.getOrDefault("")
                        if (v.isNotEmpty()) when (p.substringBefore('=').trim().lowercase()) { "user-agent" -> ua = v; "referer", "referrer" -> ref = v }
                    }
                    val url = line.substringBefore('|').trim()
                    if (url.contains("://")) out += Channel(name!!, url, logo, group.ifBlank { tr("Other") }, clean(ua), clean(ref))
                    name = null; logo = null; ua = null; ref = null
                }
            }
        }
        return out
    }

    // (A header may only have plain characters: anything else would stop the player)
    private fun clean(h: String?) = h?.filter { it in ' '..'~' }?.trim()?.takeIf { it.isNotEmpty() }

    private fun attr(line: String, key: String): String? {
        val i = line.indexOf("$key=\"", ignoreCase = true); if (i < 0) return null
        val from = i + key.length + 2; val to = line.indexOf('"', from)
        return if (to < 0) null else line.substring(from, to).trim().ifEmpty { null }
    }

    // ---- From the phone to the TV ----
    /** (TV) a playlist sent from the phone: saved, and used right away */
    fun fromPhone(link: String, name: String) {
        scope.launch {
            val e = add(link, name)
            android.widget.Toast.makeText(
                NovaApp.instance, e ?: tr("{0} was added from your phone. It's under Live TV", active?.name ?: name), android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }
}
