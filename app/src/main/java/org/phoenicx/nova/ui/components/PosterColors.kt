package org.phoenicx.nova.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A title page's own colours, taken from its picture: a deep tint for the page, a bright accent for buttons */
data class PageColors(val tint: Color, val accent: Color)

/** The open title page's colours (main buttons use the accent while that page is showing) */
object PageAccent {
    var accent by mutableStateOf<Color?>(null)
        private set
    private var owner: String? = null
    fun set(id: String, c: Color?) { owner = id; accent = c }
    fun clear(id: String) { if (owner == id) { owner = null; accent = null } }
}

private val cache = HashMap<String, PageColors>()

@Composable
fun rememberPageColors(url: String?): PageColors? {
    val ctx = LocalContext.current
    var colors by remember(url) { mutableStateOf(url?.let { cache[it] }) }
    LaunchedEffect(url) {
        if (url == null || colors != null) return@LaunchedEffect
        colors = withContext(Dispatchers.IO) {
            runCatching {
                val req = ImageRequest.Builder(ctx).data(url).size(160).allowHardware(false).build()
                val bmp = (ctx.imageLoader.execute(req) as? SuccessResult)?.drawable?.toBitmap() ?: return@runCatching null
                val p = androidx.palette.graphics.Palette.from(bmp).maximumColorCount(16).generate()
                val bright = p.vibrantSwatch ?: p.lightVibrantSwatch ?: p.dominantSwatch ?: return@runCatching null
                val deep = p.darkVibrantSwatch ?: p.darkMutedSwatch ?: p.dominantSwatch ?: bright
                PageColors(tint = shade(deep.rgb, light = 0.15f, maxSat = 0.75f), accent = shade(bright.rgb, light = 0.62f, minSat = 0.55f))
            }.getOrNull()
        }?.also { cache[url] = it }
    }
    return colors
}

/** Same hue, set to a given lightness (and a sensible saturation) so text stays readable */
private fun shade(argb: Int, light: Float, minSat: Float = 0f, maxSat: Float = 1f): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(argb, hsl)
    hsl[1] = hsl[1].coerceIn(minSat, maxSat)
    hsl[2] = light
    return Color(ColorUtils.HSLToColor(hsl))
}

/** Keeps the page accent while this title page is open */
@Composable
fun ProvidePageAccent(id: String, accent: Color?) {
    LaunchedEffect(id, accent) { PageAccent.set(id, accent) }
    DisposableEffect(id) { onDispose { PageAccent.clear(id) } }
}
