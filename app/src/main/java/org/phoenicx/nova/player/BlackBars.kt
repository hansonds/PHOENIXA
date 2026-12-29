package org.phoenicx.nova.player

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.phoenicx.nova.NovaApp
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Black bars that are part of the film's file: such a film looks small, with black all around, although the
 * player shows it as large as it can. [x]: left and right each, [y]: top and bottom each, as parts of the
 * picture's width and height; [shape]: the whole picture's width / height.
 */
data class Bars(val x: Float, val y: Float, val shape: Float)

/** Where the whole picture (with its bars) goes, so that the film itself fits, fills or is stretched to the screen */
private class Place(val left: Float, val top: Float, val width: Float, val height: Float)

private fun place(b: Bars, fit: Int, sw: Float, sh: Float): Place {
    val cw = b.shape * (1 - 2 * b.x); val ch = 1 - 2 * b.y
    var sx = sw / cw; var sy = sh / ch
    if (fit == 0) { sx = min(sx, sy); sy = sx } else if (fit == 1) { sx = max(sx, sy); sy = sx }
    val w = b.shape * sx; val h = sy
    return Place((sw - w) / 2, (sh - h) / 2, w, h)
}

/** How much larger the film gets without its bars */
private fun gain(x: Float, y: Float, shape: Float, sw: Float, sh: Float): Float =
    min(sw / (shape * (1 - 2 * x)), sh / (1 - 2 * y)) / min(sw / shape, sh)

/** The bars go over the screen's edge; both directions grow alike, so nothing is stretched. No bars: as always */
fun Modifier.withoutBars(b: Bars?, fit: Int): Modifier = if (b == null) this else layout { m, c ->
    val p = place(b, fit, c.maxWidth.toFloat(), c.maxHeight.toFloat())
    val it = m.measure(Constraints.fixed(p.width.roundToInt().coerceAtLeast(1), p.height.roundToInt().coerceAtLeast(1)))
    layout(c.maxWidth, c.maxHeight) { it.place(p.left.roundToInt(), p.top.roundToInt()) }
}

/** Picture subtitles are often written into the lower bar: they move up to where the screen ends */
fun cuesOnScreen(cues: List<Cue>, b: Bars?, fit: Int, sw: Int, sh: Int): List<Cue> {
    if (b == null || sw <= 0 || sh <= 0) return cues
    val p = place(b, fit, sw.toFloat(), sh.toFloat())
    val top = max(0f, -p.top / p.height); val bottom = min(1f, (sh - p.top) / p.height)
    if (top <= 0f && bottom >= 1f) return cues
    return cues.map { c ->
        if (c.lineType != Cue.LINE_TYPE_FRACTION || c.line == Cue.DIMEN_UNSET) return@map c
        val h = if (c.bitmap != null && c.bitmapHeight != Cue.DIMEN_UNSET) c.bitmapHeight else 0.08f
        val above = when (c.lineAnchor) { Cue.ANCHOR_TYPE_END -> h; Cue.ANCHOR_TYPE_MIDDLE -> h / 2; else -> 0f }
        val start = (c.line - above).coerceAtMost(bottom - h - 0.02f).coerceAtLeast(top)
        if (abs(start + above - c.line) < 0.001f) c else c.buildUpon().setLine(start + above, Cue.LINE_TYPE_FRACTION).build()
    }
}

/**
 * Looks at the playing picture now and then, and tells the player when the film has bars of its own. Careful in both
 * directions: several scenes must show the same straight edges (a dark scene or a title on black proves nothing), and
 * whatever appears in a bar (a subtitle written into the film, a scene in another shape) is on the screen again at once.
 * Costs nothing for ordinary films: one picture that reaches the edges ends it.
 */
@Composable
fun WatchBars(c: PlayerController, surface: () -> SurfaceView?) {
    val id = c.item?.id
    LaunchedEffect(id, c.player) {
        c.showBars(null)
        if (id == null) return@LaunchedEffect
        val sp = NovaApp.instance.getSharedPreferences("bars", android.content.Context.MODE_PRIVATE)
        val thread = HandlerThread("bars").apply { start() }
        val handler = Handler(thread.looper)
        val small = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val px = IntArray(W * H)
        try {
            var key = ""; var shape = 0f
            var ux = 1f; var uy = 1f          // The smallest bars seen: the film's own
            var hits = 0; var firstHit = 0L; var fails = 0
            var shown = false
            while (true) {
                delay(if (shown) 2500 else 1200)
                val p = c.player
                val v = p.videoSize
                val s = surface()
                if (v.width <= 0 || v.height <= 0 || s == null || s.width <= 0 || !p.isPlaying || p.playbackState != Player.STATE_READY || c.inPip) continue
                val k = "$id:${v.width}x${v.height}"
                if (k != key) {
                    key = k; shape = v.width * v.pixelWidthHeightRatio / v.height
                    ux = 1f; uy = 1f; hits = 0; shown = false; c.showBars(null)
                    val known = sp.getString(k, null)?.split(',')?.mapNotNull { it.toFloatOrNull() }
                    if (known?.size == 2) {
                        if (known[0] < LEAST && known[1] < LEAST) return@LaunchedEffect
                        ux = known[0]; uy = known[1]; shown = true; c.showBars(Bars(ux, uy, shape))
                    }
                }
                val d = s.resources.displayMetrics
                val screen = (s.rootView?.width?.takeIf { it > 0 } ?: d.widthPixels).toFloat() to (s.rootView?.height?.takeIf { it > 0 } ?: d.heightPixels).toFloat()
                // Known by now, and the film wouldn't get larger (bars above and below only, on a TV): nothing to do
                if (ux < 1f && gain(ux, uy, shape, screen.first, screen.second) < 1.02f) {
                    if (NovaApp.instance.isTv) return@LaunchedEffect
                    delay(4000); if (!shown) continue
                }
                if (!copy(s, small, handler)) { android.util.Log.i("PXBAR", "copy failed $fails"); if (++fails >= 5) return@LaunchedEffect; continue }
                fails = 0
                val f = withContext(Dispatchers.Default) { small.getPixels(px, 0, W, 0, 0, W, H); look(px) } ?: continue
                android.util.Log.i("PXBAR", "${p.currentPosition/1000} seen ${f.x} ${f.y} ${f.straight} have $ux $uy shown $shown hits $hits fit ${c.videoFit}")
                val was = ux to uy
                ux = min(ux, f.x); uy = min(uy, f.y)
                if (ux < LEAST && uy < LEAST) { c.showBars(null); sp.edit().putString(key, "0,0").apply(); return@LaunchedEffect }
                if (abs(was.first - ux) > 2.5f / W || abs(was.second - uy) > 2.5f / H) hits = 0
                if (shown) {
                    if (was != ux to uy) { c.showBars(Bars(ux, uy, shape)); sp.edit().putString(key, "$ux,$uy").apply() }
                    continue
                }
                if (!f.straight || f.x - ux > 2.5f / W || f.y - uy > 2.5f / H) continue
                if (hits++ == 0) firstHit = SystemClock.elapsedRealtime()
                if (hits >= 4 && SystemClock.elapsedRealtime() - firstHit > 3500 && gain(ux, uy, shape, screen.first, screen.second) >= 1.02f) {
                    shown = true; c.showBars(Bars(ux, uy, shape))
                    if (sp.all.size > 600) sp.edit().clear().apply()
                    sp.edit().putString(key, "$ux,$uy").apply()
                }
            }
        } finally { android.util.Log.i("PXBAR", "ended ${c.item?.id} ${c.bars}"); thread.quitSafely() }
    }
}

private const val W = 480
private const val H = 270
/** Thinner than this isn't worth a change */
private const val LEAST = 0.008f

private suspend fun copy(s: SurfaceView, to: Bitmap, h: Handler): Boolean = suspendCancellableCoroutine { k ->
    try { PixelCopy.request(s, to, { r -> if (k.isActive) k.resume(r == PixelCopy.SUCCESS) }, h) }
    catch (_: Exception) { if (k.isActive) k.resume(false) }
}

private class Seen(val x: Float, val y: Float, val straight: Boolean)

/** The bars in one picture; null when it's (nearly) black */
private fun look(px: IntArray): Seen? {
    val cols = IntArray(W); val rows = IntArray(H); var bright = 0
    for (y in 0 until H) for (x in 0 until W) {
        val c = px[y * W + x]
        val m = max((c shr 16) and 255, max((c shr 8) and 255, c and 255))
        if (m > 26) { cols[x]++; rows[y]++; if (m > 48) bright++ }
    }
    val l = cols.indexOfFirst { it > 3 }; val r = W - 1 - cols.indexOfLast { it > 3 }
    val t = rows.indexOfFirst { it > 3 }; val b = H - 1 - rows.indexOfLast { it > 3 }
    if (l < 0 || t < 0) return null
    val x = min(l, r); val y = min(t, b)
    val w = W - l - r; val h = H - t - b
    // A bar ends in a straight line: right beside it most of the picture's height (or width) is lit, on both sides
    fun side(n: IntArray, at: Int, step: Int, of: Int) = (0..2).maxOf { n[(at + it * step).coerceIn(n.indices)] } >= of * 0.45f
    val okX = x < W * LEAST || abs(l - r) <= 3 && side(cols, l, 1, h) && side(cols, W - 1 - r, -1, h)
    val okY = y < H * LEAST || abs(t - b) <= 3 && side(rows, t, 1, w) && side(rows, H - 1 - b, -1, w)
    // (Never more than a real film leaves black)
    val sane = w > W * 0.45f && h > H * 0.45f
    return Seen(x.toFloat() / W, y.toFloat() / H, okX && okY && sane && bright > W * H / 12)
}
