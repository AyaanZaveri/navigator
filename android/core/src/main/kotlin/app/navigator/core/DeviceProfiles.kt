package app.navigator.core

import org.jellyfin.sdk.model.api.DeviceProfile
import org.jellyfin.sdk.model.api.DirectPlayProfile
import org.jellyfin.sdk.model.api.DlnaProfileType
import org.jellyfin.sdk.model.api.EncodingContext
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.SubtitleDeliveryMethod
import org.jellyfin.sdk.model.api.SubtitleProfile
import org.jellyfin.sdk.model.api.TranscodingProfile

/** The device profiles Navigator sends with PlaybackInfo, one per player. */
internal object DeviceProfiles {
  const val maxBitrate: Int = 200_000_000

  fun profile(client: PlaybackClient, streamingQuality: StreamingQuality = StreamingQuality.original): DeviceProfile {
    val profile = when (client) {
      PlaybackClient.aether -> aether
      PlaybackClient.avPlayer -> avPlayer
    }
    // keep the static bitrate limit unchanged for original files and downloads.
    val cap = streamingQuality.maxBitrate ?: return profile
    return profile.copy(maxStreamingBitrate = cap)
  }

  val hlsFallback: TranscodingProfile = TranscodingProfile(
    container = "mp4",
    type = DlnaProfileType.VIDEO,
    videoCodec = "hevc,h264",
    audioCodec = "aac,ac3,eac3",
    protocol = MediaStreamProtocol.HLS,
    context = EncodingContext.STREAMING,
    maxAudioChannels = "6",
    minSegments = 2,
    // the kotlin sdk requires the list; swift leaves it out, which the server reads as none.
    conditions = emptyList(),
  )

  /**
   * AetherEngine demuxes with FFmpeg and decodes with VideoToolbox or
   * dav1d, so it plays the file the server already has. The mobile app
   * direct plays every Jellyfin file for the same reason.
   */
  val aether: DeviceProfile = DeviceProfile(
    name = "Navigator AetherEngine",
    maxStaticBitrate = maxBitrate,
    maxStreamingBitrate = maxBitrate,
    directPlayProfiles = listOf(
      DirectPlayProfile(
        container = "mkv,webm,mp4,m4v,mov,ts,m2ts,mts,mpegts,avi,mpg,mpeg,vob,ogv,ogg,3gp,flv,wmv,asf",
        audioCodec = "aac,ac3,eac3,truehd,dts,dca,flac,alac,opus,vorbis,mp3,mp2,pcm_s16le,pcm_s24le,pcm_s32le,pcm_f32le,pcm_bluray",
        videoCodec = "h264,hevc,av1,vp9,vp8,mpeg2video,mpeg4,vc1,msmpeg4v3,h263",
        type = DlnaProfileType.VIDEO,
      ),
    ),
    subtitleProfiles = listOf(
      // The engine reads text and bitmap subtitles inside the file.
      "srt", "subrip", "ass", "ssa", "vtt", "webvtt", "mov_text", "tx3g", "pgs", "pgssub", "dvdsub", "dvbsub", "dvb_subtitle",
    ).map { SubtitleProfile(format = it, method = SubtitleDeliveryMethod.EMBED) } + listOf(
      // Text files next to the video load as WebVTT.
      "srt", "subrip", "ass", "ssa", "vtt", "webvtt",
    ).map { SubtitleProfile(format = it, method = SubtitleDeliveryMethod.EXTERNAL) },
    transcodingProfiles = listOf(hlsFallback),
    // required by the kotlin sdk; empty matches the swift profile, which leaves them out.
    containerProfiles = emptyList(),
    codecProfiles = emptyList(),
  )

  /**
   * AVPlayer direct plays MP4 and MOV with codecs Apple decodes, and takes
   * the server's HLS transcode for everything else.
   */
  val avPlayer: DeviceProfile = DeviceProfile(
    name = "Navigator AVPlayer",
    maxStaticBitrate = maxBitrate,
    maxStreamingBitrate = maxBitrate,
    directPlayProfiles = listOf(
      DirectPlayProfile(
        container = "mp4,m4v,mov",
        audioCodec = "aac,ac3,eac3,mp3,alac,flac",
        videoCodec = "h264,hevc",
        type = DlnaProfileType.VIDEO,
      ),
    ),
    subtitleProfiles = listOf(
      SubtitleProfile(format = "mov_text", method = SubtitleDeliveryMethod.EMBED),
      SubtitleProfile(format = "tx3g", method = SubtitleDeliveryMethod.EMBED),
      SubtitleProfile(format = "vtt", method = SubtitleDeliveryMethod.HLS),
    ) + listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt")
      .map { SubtitleProfile(format = it, method = SubtitleDeliveryMethod.EXTERNAL) },
    transcodingProfiles = listOf(hlsFallback),
    containerProfiles = emptyList(),
    codecProfiles = emptyList(),
  )
}
