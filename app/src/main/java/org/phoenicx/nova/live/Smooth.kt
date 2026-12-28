@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package org.phoenicx.nova.live

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.upstream.DefaultAllocator
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * How much is collected before a channel (goes on to) play. A second or two is enough on a good connection. On one
 * that is only just fast enough that means playing for two seconds and stopping again, over and over: so each time a
 * channel runs dry, more is collected the next time.
 */
class Gather {
    @Volatile var stalls = 0; private set
    private val need: Long get() = longArrayOf(0, 5_000, 8_000, 10_000)[stalls.coerceIn(0, 3)]
    fun reset(known: Int) { stalls = known }
    fun more() { stalls = (stalls + 1).coerceAtMost(9) }

    /** Reads up to 30 s ahead, never more than 24 MB: a small stick stays quick for hours */
    fun control(): LoadControl = object : DefaultLoadControl(
        DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), 15_000, 15_000, 30_000, 30_000, 1_000, 1_000, 2_000, 2_000,
        24 * 1024 * 1024, false, false, 0, false,
    ) {
        private var since = 0L
        override fun shouldStartPlayback(p: LoadControl.Parameters): Boolean {
            val enough = super.shouldStartPlayback(p)
            val now = SystemClock.elapsedRealtime()
            if (since == 0L) since = now
            // (No more than the server keeps in stock, and not for ever)
            val want = minOf(need * 1000, if (p.targetLiveOffsetUs != C.TIME_UNSET) p.targetLiveOffsetUs * 6 / 10 else Long.MAX_VALUE)
            val go = enough && (p.bufferedDurationUs >= want || now - since > 20_000)
            if (go) since = 0L
            return go
        }
    }
}

/**
 * Fetches the next pieces of a channel while the current one is still arriving. A server far away sends one piece at a
 * time only so fast, however good the connection is; two or three side by side arrive in the time of one. Only for
 * channels with a single quality (otherwise the player measures by itself which one fits).
 */
class Ahead {
    private class Piece(val url: String) {
        val lock = Object()
        var data = ByteArray(256 * 1024)
        var size = 0
        var done = false
        var failed = false
        @Volatile var call: Call? = null
    }

    private val all = Object()
    private var pieces = LinkedHashMap<String, Piece>()
    private var order: List<Pair<String, Long>> = emptyList()
    private var client: OkHttpClient? = null
    private var agent = ""; private var referer: String? = null
    private var on = false

    // For how fast it really comes in: bytes, and the time in which at least one piece was on its way
    private var running = 0; private var busySince = 0L; private var busy = 0L; private var bytes = 0L
    private var need = 0.0

    fun start(c: OkHttpClient, userAgent: String, ref: String?) { stop(); synchronized(all) { client = c; agent = userAgent; referer = ref; bytes = 0; busy = 0; need = 0.0 } }

    fun stop() {
        val old = synchronized(all) { on = false; order = emptyList(); pieces.values.toList().also { pieces = LinkedHashMap() } }
        // (Closing a connection may wait: not on the screen's thread)
        if (old.isNotEmpty()) Thread { old.forEach { it.call?.cancel() } }.start()
    }

    /** The channel's list as the player has just read it */
    fun list(m: HlsManifest) {
        val single = m.multivariantPlaylist.variants.size <= 1 && m.multivariantPlaylist.audios.none { it.url != null }
        val l = m.mediaPlaylist
        synchronized(all) {
            on = single && l.segments.none { it.byteRangeLength != C.LENGTH_UNSET.toLong() }
            if (on) order = l.segments.map { UriUtil.resolve(l.baseUri, it.url) to it.durationUs }
        }
    }

    fun speed(): Double = synchronized(all) {
        val t = busy + if (running > 0) SystemClock.elapsedRealtime() - busySince else 0
        if (t > 1500 && bytes > 300_000) bytes * 8.0 / t / 1000 else 0.0
    }
    fun needs(): Double = synchronized(all) { need }

    private fun begun() = synchronized(all) {
        if (running++ == 0) busySince = SystemClock.elapsedRealtime()
        // (Only the last while counts)
        if (busy > 30_000) { busy /= 2; bytes /= 2 }
    }
    private fun came(n: Int) = synchronized(all) { bytes += n }
    private fun ended() = synchronized(all) { if (--running == 0) busy += SystemClock.elapsedRealtime() - busySince }

    /** This piece is being read now: the two after it can come already */
    private fun reading(url: String): Piece? = synchronized(all) {
        if (!on) return null
        val at = order.indexOfFirst { it.first == url }
        if (at >= 0) {
            val next = order.drop(at + 1).take(2).map { it.first }
            pieces.keys.filter { k -> order.none { it.first == k } }.forEach { pieces.remove(it)?.call?.let { c -> Thread { c.cancel() }.start() } }
            next.forEach { u -> if (u !in pieces && pieces.values.count { !it.done } < 3) Piece(u).also { pieces[u] = it; fetch(it) } }
        }
        pieces.remove(url)?.takeIf { !it.failed }
    }

    private fun fetch(p: Piece) {
        val c = client ?: return
        val r = runCatching { Request.Builder().url(p.url).header("User-Agent", agent).apply { referer?.let { header("Referer", it) } }.build() }.getOrNull() ?: return
        val call = c.newCall(r); p.call = call
        Thread {
            begun()
            try {
                call.execute().use { a ->
                    if (!a.isSuccessful) throw IOException("HTTP ${a.code}")
                    if ((a.body?.contentLength() ?: 0) > 12_000_000) throw IOException("too big")
                    val s = a.body!!.byteStream(); val b = ByteArray(32 * 1024)
                    while (true) {
                        val n = s.read(b); if (n < 0) break
                        came(n)
                        synchronized(p.lock) {
                            if (p.size + n > 12_000_000) throw IOException("too big")
                            if (p.size + n > p.data.size) p.data = p.data.copyOf(maxOf(p.data.size * 2, p.size + n))
                            System.arraycopy(b, 0, p.data, p.size, n); p.size += n; p.lock.notifyAll()
                        }
                    }
                }
                synchronized(p.lock) { p.done = true; p.lock.notifyAll() }
                measure(p.url, p.size)
            } catch (_: Throwable) { synchronized(p.lock) { p.failed = true; p.done = true; p.lock.notifyAll() }
            } finally { ended() }
        }.start()
    }

    private fun measure(url: String, size: Int) = synchronized(all) { order.firstOrNull { it.first == url }?.second?.takeIf { it > 500_000 }?.let { need = size * 8.0 / it } }

    fun over(up: DataSource.Factory) = DataSource.Factory { Source(up.createDataSource()) }

    private inner class Source(private val up: DataSource) : DataSource {
        private var piece: Piece? = null
        private var at = 0
        private var uri: Uri? = null
        private var direct = false
        private var got = 0

        override fun addTransferListener(l: TransferListener) = up.addTransferListener(l)
        override fun getUri(): Uri? = if (direct) up.uri else uri
        override fun getResponseHeaders(): Map<String, List<String>> = if (direct) up.responseHeaders else emptyMap()

        override fun open(spec: DataSpec): Long {
            uri = spec.uri; at = 0; got = 0
            val whole = spec.position == 0L && spec.length == C.LENGTH_UNSET.toLong()
            piece = if (whole) reading(spec.uri.toString()) else null
            piece?.let { p ->
                // Nothing yet, and it failed: the usual way
                synchronized(p.lock) { while (p.size == 0 && !p.done) p.lock.wait(500); if (p.failed && p.size == 0) piece = null }
            }
            if (piece != null) { direct = false; return C.LENGTH_UNSET.toLong() }
            direct = true
            begun()
            try { return up.open(spec) } catch (e: Exception) { ended(); direct = false; runCatching { up.close() }; throw e }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val p = piece ?: return up.read(b, off, len).also { if (it > 0) { came(it); got += it } }
            synchronized(p.lock) {
                while (at >= p.size && !p.done) p.lock.wait(500)
                if (at < p.size) { val n = minOf(len, p.size - at); System.arraycopy(p.data, at, b, off, n); at += n; return n }
                if (p.failed) throw IOException("the connection was cut")
                return C.RESULT_END_OF_INPUT
            }
        }

        override fun close() {
            piece = null
            if (direct) { direct = false; ended(); uri?.toString()?.let { if (got > 100_000) measure(it, got) }; up.close() }
        }
    }
}
