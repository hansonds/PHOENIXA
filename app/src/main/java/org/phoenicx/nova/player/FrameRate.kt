package org.phoenicx.nova.player

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import kotlinx.coroutines.delay
import org.phoenicx.nova.NovaApp
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * TVs: shows films at their own rhythm. Most films have 24 pictures a second and a TV normally shows 60,
 * which makes slow camera moves shake a little. While a film plays, the TV is asked for a matching rate;
 * it goes back by itself when the player closes. The resolution never changes.
 */
object FrameRate {
    class Mode(val id: Int, val width: Int, val height: Int, val hz: Float)

    /** How far [hz] is from showing every picture of a [fps] video equally long (0 = perfect) */
    private fun mismatch(hz: Float, fps: Float): Float {
        val times = (hz / fps).roundToInt()
        return if (times < 1) 1f else abs(hz / (fps * times) - 1f)
    }

    /** 23.976 on 24, or 29.97 on 60, is as good as perfect: not worth a black screen */
    private const val FINE = 0.0015f

    /** The mode to switch to, or null to leave the TV as it is */
    fun pick(modes: List<Mode>, current: Mode, fps: Float): Mode? {
        if (fps !in 20f..61f || mismatch(current.hz, fps) <= FINE) return null
        val good = modes.filter { it.width == current.width && it.height == current.height && mismatch(it.hz, fps) <= FINE }
        // 24: the lowest rate that fits (24 itself). 25 / 30: 50 / 60, which TVs handle better than 25 / 30.
        val floor = if (fps < 24.5f) 0f else 47f
        return good.filter { it.hz >= floor }.ifEmpty { good }
            .minWithOrNull(compareBy({ (it.hz / fps).roundToInt() }, { mismatch(it.hz, fps) }))
    }

    private fun display(c: Context): Display? =
        c.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)

    private fun Display.Mode.toMode() = Mode(modeId, physicalWidth, physicalHeight, refreshRate)

    /** False when the TV (or the box on it) only offers one rate */
    fun canSwitch(c: Context): Boolean = runCatching {
        val d = display(c) ?: return false
        d.supportedModes.any { it.physicalWidth == d.mode.physicalWidth && it.physicalHeight == d.mode.physicalHeight && abs(it.refreshRate - d.mode.refreshRate) > 1f }
    }.getOrDefault(false)

    /** Asks the TV for a rate that fits. True when it's switching (then [settle] waits for the picture). */
    fun match(activity: Activity, fps: Float): Boolean = runCatching {
        if (!NovaApp.instance.isTv || !NovaApp.instance.prefs.matchFrameRate) return false
        val dm = activity.getSystemService(DisplayManager::class.java)
        // Turned off for all apps in the TV's own settings
        if (Build.VERSION.SDK_INT >= 31 && dm.matchContentFrameRateUserPreference == DisplayManager.MATCH_CONTENT_FRAMERATE_NEVER) return false
        val d = display(activity) ?: return false
        val m = pick(d.supportedModes.map { it.toMode() }, d.mode.toMode(), fps) ?: return false
        activity.window.attributes = activity.window.attributes.also { it.preferredDisplayModeId = m.id }
        true
    }.getOrDefault(false)

    /** Waits until the TV has switched and shows a picture again, so nothing of the film is missed */
    suspend fun settle(activity: Activity) {
        val want = activity.window.attributes.preferredDisplayModeId
        for (i in 0 until 30) {
            if (display(activity)?.mode?.modeId == want) { delay(1500); return }
            delay(100)
        }
    }
}
