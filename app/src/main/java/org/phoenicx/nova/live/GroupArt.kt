package org.phoenicx.nova.live

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Checkroom
import androidx.compose.material.icons.outlined.ChildCare
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material.icons.outlined.Pets
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.SelfImprovement
import androidx.compose.material.icons.outlined.SentimentVerySatisfied
import androidx.compose.material.icons.outlined.ShoppingBag
import androidx.compose.material.icons.outlined.SportsCricket
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.SportsSoccer
import androidx.compose.material.icons.outlined.TheaterComedy
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.TrendingUp
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import org.phoenicx.nova.i18n.tr
import org.phoenicx.nova.ui.theme.Nova

/** What a group's tile shows: a letter of its language or a picture of its subject, in a colour of its own */
class GroupLook(val color: Color, val letter: String?, val icon: ImageVector)

/** One look for each group; groups about the same subject get neighbouring colours, so no two tiles are the same */
fun groupLooks(names: List<String>): List<GroupLook> {
    val seen = HashMap<Any, Int>()
    return names.map { n ->
        val base = lookOf(n)
        val again = seen.merge(base.letter ?: base.icon.name, 1, Int::plus)!! - 1
        if (again == 0) base else GroupLook(turned(base.color, 34f * again), base.letter, base.icon)
    }
}

private class Subject(val icon: ImageVector, val color: Long, vararg val words: String)

/** (The first that fits: "Malayalam News" is about news, "Malayalam" alone is a language) */
private val subjects by lazy {
    listOf(
        Subject(Icons.Outlined.Radio, 0xFFFF8F5A, "radio"),
        Subject(Icons.Outlined.Newspaper, 0xFF4FA3FF, "news", "nachrichten", "noticias"),
        Subject(Icons.Outlined.MusicNote, 0xFFFF5FA8, "music", "song", "musik"),
        Subject(Icons.Outlined.AutoAwesome, 0xFFB07CFF, "anime"),
        Subject(Icons.Outlined.ChildCare, 0xFFFFC93C, "kid", "cartoon", "child", "kinder"),
        Subject(Icons.Outlined.SportsCricket, 0xFF5BD96A, "cricket"),
        Subject(Icons.Outlined.SportsSoccer, 0xFF3FD67E, "sport", "football", "soccer"),
        Subject(Icons.Outlined.Movie, 0xFF9B7BFF, "movie", "cinema", "film", "vod"),
        Subject(Icons.Outlined.TravelExplore, 0xFF2FD0D8, "infotain", "document", "science", "knowledge", "discover", "culture", "history"),
        Subject(Icons.Outlined.Pets, 0xFF8BD450, "animal", "nature", "wild", "outdoor"),
        Subject(Icons.Outlined.Checkroom, 0xFFFF7BD0, "fashion", "lifestyle", "beauty"),
        Subject(Icons.Outlined.SelfImprovement, 0xFFFFB45A, "relig", "devotion", "spirit", "bhakti", "faith"),
        Subject(Icons.Outlined.Restaurant, 0xFFFF7D55, "food", "cook"),
        Subject(Icons.Outlined.SentimentVerySatisfied, 0xFFFFD24A, "comedy"),
        Subject(Icons.Outlined.TrendingUp, 0xFF46D3A0, "business", "finance"),
        Subject(Icons.Outlined.Flight, 0xFF56C2FF, "travel"),
        Subject(Icons.Outlined.WbSunny, 0xFFFFC04A, "weather"),
        Subject(Icons.Outlined.School, 0xFF6FA8FF, "educat", "learn"),
        Subject(Icons.Outlined.ShoppingBag, 0xFFFF8A8A, "shop"),
        Subject(Icons.Outlined.DirectionsCar, 0xFFFF6B5E, "auto", "motor"),
        Subject(Icons.Outlined.SportsEsports, 0xFF8C86FF, "game", "gaming"),
        Subject(Icons.Outlined.TheaterComedy, 0xFFFF6FA0, "entertain", "drama", "series", "classic"),
    )
}

/** Language → a letter of its own alphabet, and a colour */
private val languages = listOf(
    Triple("malayalam", "മ", 0xFF2FD28F), Triple("tamil", "த", 0xFFFF5D5D), Triple("telugu", "తె", 0xFF35C6E8),
    Triple("kannada", "ಕ", 0xFFFFB52E), Triple("hindi", "हि", 0xFFFF7F3F), Triple("bengali", "অ", 0xFF56CF7C),
    Triple("bangla", "অ", 0xFF56CF7C), Triple("marathi", "म", 0xFFFF9340), Triple("gujarati", "ગ", 0xFFE96BFF),
    Triple("punjabi", "ਪ", 0xFFFFCF3F), Triple("odia", "ଓ", 0xFF5AB4FF), Triple("oriya", "ଓ", 0xFF5AB4FF),
    Triple("urdu", "ع", 0xFF36CFA0), Triple("arabic", "ع", 0xFF36CFA0), Triple("english", "En", 0xFF5C9DFF),
    Triple("german", "De", 0xFFFFC23F), Triple("deutsch", "De", 0xFFFFC23F), Triple("french", "Fr", 0xFF6F9BFF),
    Triple("spanish", "Es", 0xFFFF8656), Triple("italian", "It", 0xFF58CF7F), Triple("portuguese", "Pt", 0xFF4FCB8B),
    Triple("russian", "Я", 0xFF7FA6FF), Triple("chinese", "中", 0xFFFF6464), Triple("japanese", "あ", 0xFFFF7FA5),
    Triple("korean", "한", 0xFF6FB2FF),
)

private fun lookOf(name: String): GroupLook {
    if (name == tr("Favorites")) return GroupLook(Color(0xFFFF5F86), null, Icons.Outlined.Favorite)
    if (name == tr("Radio")) return GroupLook(Color(0xFFFF8F5A), null, Icons.Outlined.Radio)
    val words = name.lowercase().split(Regex("[^\\p{L}\\p{M}]+")).filter { it.isNotEmpty() }
    subjects.firstOrNull { s -> s.words.any { w -> words.any { it.startsWith(w) } } }?.let { return GroupLook(Color(it.color), null, it.icon) }
    // (Only a letter this device has a font for)
    languages.firstOrNull { it.first in words }?.takeIf { l -> val p = android.graphics.Paint(); l.second.all { p.hasGlyph(it.toString()) } }
        ?.let { return GroupLook(Color(it.third), it.second, Icons.Outlined.LiveTv) }
    // Anything else: a colour that always belongs to this name
    return GroupLook(turned(Color(0xFFFF6F6F), (name.hashCode() and 0xFFFF) % 360f), null, Icons.Outlined.LiveTv)
}

private fun turned(c: Color, degrees: Float): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt(), hsv)
    hsv[0] = (hsv[0] + degrees) % 360f
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/**
 * The tile behind a group's name: coloured light on the theme's own dark, the letter or picture glowing over its
 * reflection, and a glass shine that wanders as the page is scrolled (so it costs nothing while the page is still).
 * All but the shine is painted once into a picture: the graphics chip only has to show it, whatever it can do.
 */
@Composable
fun Modifier.groupArt(look: GroupLook, focused: Boolean, index: Int, grid: LazyGridState): Modifier {
    val painter = rememberVectorPainter(look.icon)
    val texts = rememberTextMeasurer()
    // The group's colour, with a little of the theme in it
    val c = lerp(look.color, Nova.Cyan, 0.14f)
    val deep = Nova.BgDeep; val surface = Nova.Surface; val second = Nova.Violet
    val white = Color.White
    val lit = rememberUpdatedState(focused)
    return drawWithCache {
        val w = size.width; val h = size.height
        val mark = h * 0.40f
        val at = Offset(w - h * 0.33f, h * 0.34f)
        val base = Brush.linearGradient(listOf(lerp(surface, c, 0.52f), lerp(deep, c, 0.20f)), Offset(w, 0f), Offset(0f, h))
        val light = Brush.radialGradient(listOf(c.copy(alpha = 0.62f), c.copy(alpha = 0.20f), Color.Transparent), at, h * 0.95f)
        val corner = Brush.radialGradient(listOf(lerp(c, second, 0.3f).copy(alpha = 0.26f), Color.Transparent), Offset(0f, h * 1.05f), h * 0.9f)
        val floor = Brush.radialGradient(listOf(c.copy(alpha = 0.55f), Color.Transparent), Offset.Zero, h * 0.34f)
        val edge = Brush.linearGradient(listOf(white.copy(alpha = 0.10f), c.copy(alpha = 0.65f)), Offset(0f, h), Offset(w, 0f))
        val line = 1.dp.toPx()
        val ink = lerp(white, c, 0.12f)
        val letter = look.letter?.let { l ->
            var t = texts.measure(l, TextStyle(fontSize = (mark * 0.98f).toSp(), fontWeight = FontWeight.Bold, color = ink), softWrap = false)
            // (Two signs side by side: no wider than the ring)
            if (t.size.width > mark * 1.15f) t = texts.measure(l, TextStyle(fontSize = (mark * 0.98f * mark * 1.15f / t.size.width).toSp(), fontWeight = FontWeight.Bold, color = ink), softWrap = false)
            t
        }
        fun DrawScope.emblem(alpha: Float) {
            if (letter != null) drawText(letter, topLeft = Offset(at.x - letter.size.width / 2f, at.y - letter.size.height / 2f), alpha = alpha)
            else translate(at.x - mark / 2, at.y - mark / 2) { with(painter) { draw(Size(mark, mark), alpha, ColorFilter.tint(ink)) } }
        }
        val art = ImageBitmap(w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1))
        CanvasDrawScope().draw(this, layoutDirection, Canvas(art), size) {
            drawRect(base); drawRect(corner); drawRect(light)
            // Rings, as on the library's covers
            drawCircle(white.copy(alpha = 0.10f), h * 0.36f, at, style = Stroke(line))
            drawCircle(white.copy(alpha = 0.05f), h * 0.50f, at, style = Stroke(line))
            val ring = h * 0.36f
            drawArc(ink.copy(alpha = 0.55f), 195f, 62f, false, Offset(at.x - ring, at.y - ring), Size(ring * 2, ring * 2), style = Stroke(line * 1.4f))
            drawArc(ink.copy(alpha = 0.30f), 20f, 34f, false, Offset(at.x - ring, at.y - ring), Size(ring * 2, ring * 2), style = Stroke(line * 1.4f))
            // The light on the floor, the reflection in it, and the emblem itself
            val ground = at.y + mark * 0.56f
            translate(at.x, ground) { scale(1f, 0.22f, Offset.Zero) { drawCircle(floor, h * 0.34f, Offset.Zero) } }
            scale(1f, -0.8f, Offset(at.x, ground)) { emblem(0.13f) }
            emblem(1f)
        }
        onDrawBehind {
            drawImage(art)
            if (lit.value) drawRect(c.copy(alpha = 0.22f))
            // Glass: a slanted shine whose place follows the page
            val y = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.offset?.y ?: 0
            val view = grid.layoutInfo.viewportSize.height.coerceAtLeast(1)
            val x = w * (-0.15f + 1.1f * (y.toFloat() / view).coerceIn(-0.2f, 1.1f))
            drawRect(Brush.linearGradient(
                0f to Color.Transparent, 0.42f to white.copy(alpha = 0.03f), 0.5f to white.copy(alpha = 0.15f), 0.53f to white.copy(alpha = 0.05f), 1f to Color.Transparent,
                start = Offset(x - h * 0.55f, 0f), end = Offset(x + h * 0.55f, h * 0.5f),
            ))
            drawRoundRect(edge, Offset(line / 2, line / 2), Size(w - line, h - line), CornerRadius(16.dp.toPx() - line / 2), style = Stroke(line))
        }
    }
}
