package org.phoenicx.nova.player

import org.phoenicx.nova.i18n.tr
import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.data.Item

object Launcher {
    /** A film or an episode is itself; for a series or season: the next episode to watch */
    private suspend fun whatToPlay(item: Item): Item? {
        val api = NovaApp.instance.api
        return when (item.type) {
            "Series" -> org.phoenicx.nova.data.WatchPosition.unsentEpisode(item.id)?.let { runCatching { api.item(it) }.getOrNull() }
                ?: api.nextUpForSeries(item.id)
                ?: api.episodes(item.id).let { eps -> eps.firstOrNull { !it.played } ?: eps.firstOrNull() }
            "Season" -> api.episodes(item.seriesId ?: "", item.id).let { eps -> eps.firstOrNull { !it.played } ?: eps.firstOrNull() }
            else -> item
        }
    }

    /** Phones: starts it on the TV (from where it was left), and the phone becomes the remote */
    fun playOnTv(context: Context, scope: CoroutineScope, item: Item, sel: org.phoenicx.nova.data.PlaySelection? = null) {
        org.phoenicx.nova.remote.PhoneRemote.withTv { tv ->
            scope.launch {
                try {
                    val target = whatToPlay(item) ?: return@launch Toast.makeText(context, tr("Nothing to play"), Toast.LENGTH_SHORT).show()
                    val ticks = org.phoenicx.nova.data.WatchPosition.resumeMs(target.id)?.times(10_000)
                        ?: if (target.played) 0L else target.playbackPositionTicks
                    if (!org.phoenicx.nova.remote.PhoneRemote.playOn(tv, target.id, ticks, if (target.id == item.id) sel else null))
                        Toast.makeText(context, tr("The TV isn't answering"), Toast.LENGTH_LONG).show()
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                    Toast.makeText(context, e.message ?: tr("Playback failed"), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Plays a movie/episode directly; for a series or season it finds the next episode to watch. */
    fun play(context: Context, scope: CoroutineScope, item: Item, fromStart: Boolean = false, sel: org.phoenicx.nova.data.PlaySelection? = null) {
        // In a watch party, Play starts it for everyone in the group
        if (org.phoenicx.nova.syncplay.SyncPlay.inGroup) {
            // The title the group is already watching: just go back to it, in sync
            if (item.id.replace("-", "").lowercase() == org.phoenicx.nova.syncplay.SyncPlay.currentItemId &&
                org.phoenicx.nova.syncplay.SyncPlay.rejoinPlayer(context)) return
            scope.launch { org.phoenicx.nova.syncplay.SyncPlay.playForEveryone(item, fromStart) }
            return
        }
        scope.launch {
            try {
                val target = whatToPlay(item)
                if (target == null) {
                    Toast.makeText(context, tr("Nothing to play"), Toast.LENGTH_SHORT).show()
                    return@launch
                }
                // What this device remembers comes first: the page may still show the position from before
                val kept = org.phoenicx.nova.data.WatchPosition.resumeMs(target.id)?.times(10_000)
                val ticks = if (fromStart) 0L else kept ?: if (target.played) 0L else target.playbackPositionTicks
                // Downloaded on this phone: play the file (no data used); start where you got furthest
                val local = org.phoenicx.nova.download.Downloads.playable(target.id)
                if (local != null) {
                    val startTicks = if (fromStart) 0L else kept ?: maxOf(ticks, local.resumeMs * 10_000)
                    PlayerActivity.startLocal(context, target.id, startTicks)
                    return@launch
                }
                PlayerActivity.start(context, target.id, ticks, if (target.id == item.id) sel else null)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e // (the page was left: nothing went wrong)
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: tr("Playback failed"), Toast.LENGTH_LONG).show()
            }
        }
    }
}
