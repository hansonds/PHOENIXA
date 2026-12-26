package org.phoenicx.nova.season

import androidx.compose.runtime.mutableStateOf
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.ui.Navigator
import org.phoenicx.nova.ui.Screen
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

/** A festival PHOENIXA dresses up for. [id] names its scene in assets/seasons.json. */
enum class Fest(val id: String, val title: String, val local: String, val greeting: String) {
    NewYear("newyear", "New Year", "പുതുവത്സരം", "Happy New Year"),
    Republic("republic", "Republic Day", "റിപ്പബ്ലിക് ദിനം", "Happy Republic Day"),
    Valentine("valentine", "Valentine's Day", "പ്രണയദിനം", "Happy Valentine's Day"),
    EidFitr("eid", "Eid al-Fitr", "ചെറിയ പെരുന്നാൾ", "Eid Mubarak"),
    Easter("easter", "Easter", "ഈസ്റ്റർ", "Happy Easter"),
    Vishu("vishu", "Vishu", "വിഷു", "വിഷു ആശംസകൾ"),
    Pooram("pooram", "Thrissur Pooram", "തൃശ്ശൂർ പൂരം", "പൂരം ആശംസകൾ"),
    EidAdha("eid", "Eid al-Adha", "ബലി പെരുന്നാൾ", "Eid Mubarak"),
    Monsoon("monsoon", "Monsoon", "മഴക്കാലം", "മഴക്കാലം വന്നു"),
    Independence("independence", "Independence Day", "സ്വാതന്ത്ര്യദിനം", "Happy Independence Day"),
    Onam("onam", "Onam", "ഓണം", "ഓണാശംസകൾ"),
    Diwali("diwali", "Diwali", "ദീപാവലി", "Happy Diwali"),
    Halloween("halloween", "Halloween", "ഹാലോവീൻ", "Happy Halloween"),
    Piravi("piravi", "Kerala Piravi", "കേരളപ്പിറവി", "കേരളപ്പിറവി ആശംസകൾ"),
    Christmas("christmas", "Christmas", "ക്രിസ്മസ്", "Merry Christmas"),
}

/** Which festivals someone sees. Every region also has the worldwide ones; its own come first when two meet. */
enum class Region(val key: String, val title: String, val own: List<Fest>) {
    Off("", "Off", emptyList()),
    International("international", "International", emptyList()),
    Kerala("kerala", "Kerala", listOf(
        Fest.Vishu, Fest.Pooram, Fest.Monsoon, Fest.Onam, Fest.Piravi, Fest.Republic, Fest.Independence, Fest.Diwali,
    ));

    val fests: List<Fest> get() = if (this == Off) emptyList() else own + WORLD

    companion object {
        val WORLD = listOf(Fest.NewYear, Fest.Valentine, Fest.EidFitr, Fest.Easter, Fest.EidAdha, Fest.Halloween, Fest.Christmas)
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: Off
    }
}

object Season {
    /** Days are counted from 1970, without a time of day */
    private fun day(y: Int, m: Int, d: Int): Int =
        (GregorianCalendar(TimeZone.getTimeZone("UTC")).apply { clear(); set(y, m - 1, d) }.timeInMillis / 86_400_000L).toInt()

    private fun today(): Int = Calendar.getInstance().let { day(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH)) }
    private fun year(): Int = Calendar.getInstance().get(Calendar.YEAR)

    /**
     * Main days of the festivals that move, as month * 100 + day, from 2026 to 2032. (Those that follow the moon
     * can differ by a day from place to place; the days around them are included below.)
     */
    private const val FIRST = 2026
    private val moving = mapOf(
        Fest.EidFitr to intArrayOf(321, 310, 227, 215, 205, 125, 115),
        Fest.Easter to intArrayOf(405, 328, 416, 401, 421, 413, 328),
        Fest.Vishu to intArrayOf(415, 415, 414, 414, 415, 415, 414),
        Fest.Pooram to intArrayOf(426, 417, 504, 424, 512, 502, 421),
        Fest.EidAdha to intArrayOf(528, 517, 506, 425, 414, 403, 322),
        Fest.Onam to intArrayOf(826, 912, 901, 822, 909, 830, 916),
        Fest.Diwali to intArrayOf(1108, 1029, 1017, 1105, 1026, 1114, 1102),
    )

    /** First and last day of [f] in the year [y] (New Year starts in the December before) */
    private fun span(f: Fest, y: Int): IntRange? {
        fun near(before: Int, after: Int): IntRange? {
            val md = moving[f]?.getOrNull(y - FIRST) ?: return null
            val main = day(y, md / 100, md % 100)
            return main - before..main + after
        }
        return when (f) {
            Fest.NewYear -> day(y - 1, 12, 30)..day(y, 1, 2)
            Fest.Republic -> day(y, 1, 25)..day(y, 1, 26)
            Fest.Valentine -> day(y, 2, 13)..day(y, 2, 14)
            Fest.EidFitr -> near(1, 2)
            Fest.Easter -> near(1, 1)
            Fest.Vishu -> near(2, 1)
            Fest.Pooram -> near(1, 1)
            Fest.EidAdha -> near(1, 2)
            Fest.Monsoon -> day(y, 6, 1)..day(y, 6, 7)
            Fest.Independence -> day(y, 8, 14)..day(y, 8, 15)
            Fest.Onam -> near(9, 2) // Atham to the fourth Onam
            Fest.Diwali -> near(2, 1)
            Fest.Halloween -> day(y, 10, 29)..day(y, 10, 31)
            Fest.Piravi -> day(y, 11, 1)..day(y, 11, 2)
            Fest.Christmas -> day(y, 12, 15)..day(y, 12, 26)
        }
    }

    /** Now, or the next time [f] comes */
    fun next(f: Fest): IntRange? {
        val now = today()
        return (year()..year() + 2).firstNotNullOfOrNull { y -> span(f, y)?.takeIf { it.last >= now } }
    }

    fun isNow(f: Fest) = next(f)?.contains(today()) == true

    /** The festival of today for [r], if there is one */
    fun now(r: Region): Fest? = r.fests.firstOrNull { isNow(it) }

    /** Onam: which of the ten days from Atham it is */
    fun dayOf(f: Fest): Int = next(f)?.takeIf { f == Fest.Onam && today() in it }?.let { (today() - it.first + 1).coerceIn(1, 10) } ?: 10

    /** "30 Dec – 2 Jan 2027" */
    fun dates(f: Fest): String {
        val s = next(f) ?: return ""
        val names = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        fun cal(d: Int) = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply { timeInMillis = d * 86_400_000L }
        val a = cal(s.first); val b = cal(s.last)
        val ma = a.get(Calendar.MONTH); val mb = b.get(Calendar.MONTH)
        val start = "${a.get(Calendar.DAY_OF_MONTH)}" + if (ma != mb) " ${names[ma]}" else ""
        return "$start – ${b.get(Calendar.DAY_OF_MONTH)} ${names[mb]}" + if (b.get(Calendar.YEAR) != year()) " ${b.get(Calendar.YEAR)}" else ""
    }

    /** What was chosen in Settings → Seasonal themes */
    val region = mutableStateOf(Region.of(NovaApp.instance.prefs.seasonRegion))
    fun choose(r: Region) { region.value = r; NovaApp.instance.prefs.seasonRegion = r.key }

    /** The banner picture last seen on Home, to show previews on something familiar */
    var picture: String? = null

    // ---- Trying one on Home for 20 seconds ----

    class Trial(val fest: Fest, val endsAt: Long)
    const val TRIAL_MS = 20_000L
    val trial = mutableStateOf<Trial?>(null)

    fun startTrial(f: Fest, nav: Navigator) {
        trial.value = Trial(f, android.os.SystemClock.elapsedRealtime() + TRIAL_MS)
        nav.tab(Screen.Home)
        nav.focusNavOnEnter = false
    }

    /** Everything as it was; back on the festival list if you stayed on Home */
    fun endTrial(nav: Navigator) {
        if (trial.value == null) return
        trial.value = null
        if (nav.stack.size == 1 && nav.current == Screen.Home) { nav.push(Screen.Settings); nav.push(Screen.Seasons) }
    }

    /** What Home wears at this moment */
    fun showing(): Fest? = trial.value?.fest ?: now(region.value)
}
