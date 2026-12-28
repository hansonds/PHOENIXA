package org.phoenicx.nova.player

import android.content.Context
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.MappingTrackSelector.MappedTrackInfo
import androidx.media3.exoplayer.upstream.BandwidthMeter

/**
 * Two subtitles at the same time. ExoPlayer shows one: here it gets a second subtitle reader, and this
 * selector gives that one its own track. Both are read from the video as it plays, so subtitles
 * inside a file (TorBox titles too) need nothing from the server.
 */
class DualTrackSelector private constructor(context: Context, private val second: SecondText) : DefaultTrackSelector(context, second) {
    constructor(context: Context) : this(context, SecondText())

    /** The second subtitle: its group and its place in it (null = off) */
    var secondTrack: Pair<TrackGroup, Int>?
        get() = second.want
        set(v) { if (v != second.want) { second.want = v; invalidate(null) } }

    override fun selectAllTracks(
        definitions: Array<ExoTrackSelection.Definition?>,
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        rendererMixedMimeTypeAdaptationSupports: IntArray,
        params: Parameters,
    ) {
        second.tracks = mappedTrackInfo
        super.selectAllTracks(definitions, mappedTrackInfo, rendererFormatSupports, rendererMixedMimeTypeAdaptationSupports, params)
    }

    /** Called last, when the normal choices (and what's switched off) are final */
    private class SecondText : ExoTrackSelection.Factory {
        private val normal = AdaptiveTrackSelection.Factory()
        @Volatile var want: Pair<TrackGroup, Int>? = null
        @Volatile var tracks: MappedTrackInfo? = null

        override fun createTrackSelections(
            definitions: Array<ExoTrackSelection.Definition?>, bandwidthMeter: BandwidthMeter,
            mediaPeriodId: MediaSource.MediaPeriodId, timeline: Timeline,
        ): Array<ExoTrackSelection?> {
            val info = tracks
            val pick = want
            // One sound at a time, whatever the decoders offer
            if (info != null) (0 until info.rendererCount).filter { info.getRendererType(it) == C.TRACK_TYPE_AUDIO && definitions[it] != null }
                .drop(1).forEach { definitions[it] = null }
            if (info != null && pick != null) {
                val text = (0 until info.rendererCount).filter { info.getRendererType(it) == C.TRACK_TYPE_TEXT }
                val first = text.getOrNull(0)?.let { definitions.getOrNull(it) }
                // Only next to a first subtitle, never the same one twice, and only a track this video has
                if (text.size == 2 && first != null && definitions[text[1]] == null &&
                    info.getTrackGroups(text[0]).indexOf(pick.first) != C.INDEX_UNSET &&
                    !(first.group == pick.first && first.tracks.contains(pick.second))
                ) definitions[text[1]] = ExoTrackSelection.Definition(pick.first, pick.second)
            }
            return normal.createTrackSelections(definitions, bandwidthMeter, mediaPeriodId, timeline)
        }
    }

    companion object {
        /** The second subtitle reader; [onCues] gets what it reads */
        fun secondReader(looper: Looper, onCues: (CueGroup) -> Unit): Renderer = TextRenderer(
            object : TextOutput {
                override fun onCues(cueGroup: CueGroup) = onCues(cueGroup)
            },
            looper,
        )
    }
}
