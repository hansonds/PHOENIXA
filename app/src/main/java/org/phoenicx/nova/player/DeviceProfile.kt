package org.phoenicx.nova.player

import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import org.json.JSONArray
import org.json.JSONObject

/** Builds a Jellyfin DeviceProfile from the decoders this TV actually has. */
object DeviceProfile {

    private fun hasDecoder(mime: String): Boolean = try {
        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.any { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
    } catch (e: Exception) {
        false
    }

    /** True when a decoder for [mime] can play one of [profiles] (e.g. 10-bit HEVC for HDR). */
    private fun hasProfile(mime: String, vararg profiles: Int): Boolean = try {
        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.any { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mime, true) } &&
                runCatching { info.getCapabilitiesForType(mime).profileLevels.any { it.profile in profiles } }.getOrDefault(false)
        }
    } catch (e: Exception) {
        false
    }

    /** AV1 decoded by a chip. Newer Androids also have a software decoder: fine up to 1080p, too slow for 4K. */
    private val av1Chip: Boolean by lazy {
        try {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals("video/av01", true) } &&
                    if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated
                    else !info.name.startsWith("OMX.google.", true) && !info.name.startsWith("c2.android.", true)
            }
        } catch (e: Exception) {
            false
        }
    }

    /** True for a video this device can only play by calculating, with too much to calculate */
    fun tooHeavy(codec: String, width: Int, height: Int): Boolean =
        codec.equals("av1", true) && (width > 1920 || height > 1200) && !av1Chip

    /** HDR formats the screen (TV, or the phone's own display) says it can show. */
    private fun screenHdr(): Set<Int> = try {
        val dm = org.phoenicx.nova.NovaApp.instance
            .getSystemService(android.hardware.display.DisplayManager::class.java)
        val d = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val out = mutableSetOf<Int>()
        @Suppress("DEPRECATION")
        d?.hdrCapabilities?.supportedHdrTypes?.let { out += it.toList() }
        if (Build.VERSION.SDK_INT >= 34) d?.mode?.supportedHdrTypes?.let { out += it.toList() }
        out
    } catch (e: Exception) {
        emptySet()
    }

    /** What this device can do with HDR, worked out once (shown nowhere, used for the server profile). */
    data class Hdr(val hevc10: Boolean, val dvDecoder: Boolean, val screen: Set<Int>) {
        val screenHdr10 get() = Display.HdrCapabilities.HDR_TYPE_HDR10 in screen
        val screenDv get() = Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in screen
    }

    fun hdr(): Hdr = Hdr(
        hevc10 = hasProfile("video/hevc", CodecProfileLevel.HEVCProfileMain10, CodecProfileLevel.HEVCProfileMain10HDR10,
            CodecProfileLevel.HEVCProfileMain10HDR10Plus),
        dvDecoder = hasDecoder("video/dolby-vision"),
        screen = screenHdr(),
    )

    @Volatile private var cached: JSONObject? = null
    @Volatile private var cachedProgressive: JSONObject? = null

    /** Built once per app run — scanning the TV's decoders is slow. */
    @Synchronized
    fun get(progressive: Boolean = false): JSONObject =
        if (progressive) cachedProgressive ?: build(true).also { cachedProgressive = it }
        else cached ?: build(false).also { cached = it }

    /** progressive = transcode to a single MPEG-TS stream instead of HLS (last-resort fallback). */
    fun build(progressive: Boolean = false): JSONObject {
        val video = mutableListOf("h264")
        if (hasDecoder("video/hevc")) video += listOf("hevc", "h265")
        if (hasDecoder("video/x-vnd.on2.vp9")) video += "vp9"
        if (hasDecoder("video/av01")) video += "av1"
        if (hasDecoder("video/mp4v-es")) video += "mpeg4"
        if (hasDecoder("video/mpeg2")) video += "mpeg2video"

        // With the FFmpeg decoder built in, the player handles every common audio format itself
        // (passthrough to your TV/receiver when it supports it, otherwise decoded in the app).
        val audio = mutableListOf(
            "aac", "mp3", "mp2", "opus", "flac", "vorbis", "alac", "pcm_s16le", "pcm_s24le",
            "ac3", "eac3", "dts", "dca", "truehd", "mlp",
        )

        val v = video.joinToString(",")
        val a = audio.joinToString(",")

        val directPlay = JSONArray()
            .put(JSONObject().put("Type", "Video").put("Container", "mp4,m4v,mkv,webm,mov,ts,mpegts,avi")
                .put("VideoCodec", v).put("AudioCodec", a))
            .put(JSONObject().put("Type", "Audio").put("Container", "mp3,aac,flac,m4a,ogg,opus,wav"))

        val transcodeAudio = buildList {
            add("aac"); if ("ac3" in audio) add("ac3"); if ("eac3" in audio) add("eac3")
        }.joinToString(",")

        val transcoding = JSONArray()
            .put(
                if (progressive)
                    JSONObject().put("Type", "Video").put("Container", "ts").put("Protocol", "http")
                        .put("VideoCodec", "h264").put("AudioCodec", "aac")
                        .put("Context", "Streaming").put("MaxAudioChannels", "2")
                else
                    JSONObject().put("Type", "Video").put("Container", "ts").put("Protocol", "hls")
                        .put("VideoCodec", "h264")
                        .put("AudioCodec", transcodeAudio)
                        .put("Context", "Streaming")
                        .put("MaxAudioChannels", "6")
                        .put("MinSegments", 1)
                        .put("BreakOnNonKeyFrames", false)
            )
            .put(JSONObject().put("Type", "Audio").put("Container", "mp3").put("AudioCodec", "mp3")
                .put("Protocol", "http").put("Context", "Streaming"))

        val subs = JSONArray()
        listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt", "pgs", "pgssub", "dvdsub", "dvbsub").forEach {
            subs.put(JSONObject().put("Format", it).put("Method", "Embed"))
        }
        listOf("srt", "subrip", "vtt", "webvtt", "ass", "ssa").forEach {
            subs.put(JSONObject().put("Format", it).put("Method", "External"))
        }

        // HDR: tell the server which kinds of HDR this device plays as they are, so HDR10 / HDR10+ /
        // HLG / Dolby Vision files go straight to the player (the TV switches into HDR by itself) and
        // only the kinds it can't show are converted by the server.
        val h = hdr()
        val hevcRanges = buildList {
            add("SDR")
            if (h.hevc10) {
                addAll(listOf("HDR10", "HDR10Plus", "HLG"))
                // Dolby Vision with an HDR10 / HLG / SDR base: phones and TVs without Dolby Vision
                // simply play the base picture
                addAll(listOf("DOVIWithHDR10", "DOVIWithHDR10Plus", "DOVIWithHLG", "DOVIWithSDR", "DOVIWithEL", "DOVIWithELHDR10Plus"))
            }
            // Dolby Vision only (profile 5) shows wrong colours (green / purple) without a Dolby Vision decoder
            if (h.dvDecoder) add("DOVI")
        }.joinToString("|")
        val tenBitRanges = "SDR|HDR10|HDR10Plus|HLG"
        val codecProfiles = JSONArray()
            .put(JSONObject().put("Type", "Video").put("Codec", "hevc,h265").put("Conditions", JSONArray().apply {
                put(JSONObject().put("Condition", "EqualsAny").put("Property", "VideoRangeType")
                    .put("Value", hevcRanges).put("IsRequired", false))
                if (!h.hevc10) put(JSONObject().put("Condition", "LessThanEqual").put("Property", "VideoBitDepth")
                    .put("Value", "8").put("IsRequired", false))
            }))
            .put(JSONObject().put("Type", "Video").put("Codec", "av1,vp9").put("Conditions", JSONArray()
                .put(JSONObject().put("Condition", "EqualsAny").put("Property", "VideoRangeType")
                    .put("Value", tenBitRanges).put("IsRequired", false))))
        // No AV1 chip: up to 1080p as it is, 4K converted (when the server may do that)
        if (!av1Chip) codecProfiles.put(JSONObject().put("Type", "Video").put("Codec", "av1").put("Conditions", JSONArray()
            .put(JSONObject().put("Condition", "LessThanEqual").put("Property", "Width").put("Value", "1920").put("IsRequired", false))
            .put(JSONObject().put("Condition", "LessThanEqual").put("Property", "Height").put("Value", "1200").put("IsRequired", false))))

        return JSONObject()
            .put("Name", "PHOENIXA")
            .put("MaxStreamingBitrate", 200_000_000)
            .put("MaxStaticBitrate", 200_000_000)
            .put("MusicStreamingTranscodingBitrate", 320_000)
            .put("DirectPlayProfiles", directPlay)
            .put("TranscodingProfiles", transcoding)
            .put("SubtitleProfiles", subs)
            .put("ContainerProfiles", JSONArray())
            .put("CodecProfiles", codecProfiles)
    }
}
