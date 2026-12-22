package app.navigator.player

import app.navigator.core.ExternalSubtitle
import app.navigator.core.PlaybackClient
import app.navigator.core.PlaybackSession
import app.navigator.core.TrackOption
import app.navigator.core.player.PlayerTrackDisplay
import app.navigator.core.player.PlayerTrackLanguage
import app.navigator.core.player.PlayerVideoFit

/** Where playback is. `Failed` carries a short kind for logs, never a URL. */
sealed interface PlayerStatus {
  data object Idle : PlayerStatus

  data object Loading : PlayerStatus

  data object Playing : PlayerStatus

  data object Paused : PlayerStatus

  data object Ended : PlayerStatus

  data class Failed(val kind: String) : PlayerStatus

  val isFailed: Boolean get() = this is Failed
}

/** An audio or subtitle track as the engine reports it. */
data class PlayerTrack(
  val id: Int,
  val name: String?,
  val language: String?,
  val codec: String?,
  val isDefault: Boolean = false,
  val isForced: Boolean = false,
  val isExternal: Boolean = false,
  val serverStreamIndex: Int? = null,
) {
  val selectionOption: TrackOption
    get() = TrackOption(
      id = id, language = language, codec = codec, title = name,
      isDefault = isDefault, isForced = isForced, isExternal = isExternal, serverIndex = serverStreamIndex,
    )

  /** Captions a broadcaster hides in the picture (CEA-608 and CEA-708). */
  val isCaptions: Boolean get() = codec == CEA_608 || codec == CEA_708

  /** The label, detail and flag the drawer shows. */
  fun display(index: Int): PlayerTrackDisplay =
    PlayerTrackLanguage.display(name = name, language = language, codec = codec, index = index)

  companion object {
    const val CEA_608 = "eia_608"
    const val CEA_708 = "eia_708"
  }
}

/** What the system shows in its media controls and on the lock screen. */
data class PlayerNowPlaying(
  val title: String,
  val subtitle: String? = null,
  val artwork: String? = null,
)

/** Everything an engine needs to open one stream. */
data class PlayerLoadRequest(
  val url: String,
  val headers: Map<String, String> = emptyMap(),
  val startSeconds: Double = 0.0,
  val externalSubtitles: List<ExternalSubtitle> = emptyList(),
  val nowPlaying: PlayerNowPlaying,
  val autoplay: Boolean = true,
  /** A direct play url, so the engine reads warmed opening bytes from the prefetch cache. */
  val readsWarmBytes: Boolean = false,
  /**
   * A TV channel: it has no length, and the player can go back only as far
   * as it has watched.
   */
  val isLive: Boolean = false,
) {
  constructor(session: PlaybackSession, nowPlaying: PlayerNowPlaying, autoplay: Boolean = true, headers: Map<String, String> = session.httpHeaders) : this(
    url = session.url,
    headers = headers,
    startSeconds = session.startSeconds,
    externalSubtitles = session.externalSubtitles,
    nowPlaying = nowPlaying,
    autoplay = autoplay,
    readsWarmBytes = PlaybackPrefetch.canWarmBytes(session),
  )
}

/**
 * One reading of the engine. The Swift engines are `@Observable`; here the
 * model reads a snapshot on its clock tick, so the engine never pushes
 * state at 60 Hz into compose.
 */
data class PlayerEngineSnapshot(
  val status: PlayerStatus = PlayerStatus.Idle,
  /** The playback clock in seconds. */
  val position: Double = 0.0,
  val duration: Double = 0.0,
  /** The end of the buffered range, in seconds. */
  val buffered: Double = 0.0,
  val hasFirstFrame: Boolean = false,
  val isBuffering: Boolean = false,
  val canSeek: Boolean = false,
  val rate: Double = 1.0,
  /** The highest speed this session supports. */
  val maxRate: Double = 1.0,
  val audioTracks: List<PlayerTrack> = emptyList(),
  val subtitleTracks: List<PlayerTrack> = emptyList(),
  val selectedAudioTrackID: Int? = null,
  val selectedSubtitleTrackID: Int? = null,
  val videoFit: PlayerVideoFit = PlayerVideoFit.fit,
  /** The viewer's subtitle timing in seconds, positive for later. */
  val subtitleDelay: Double = 0.0,
  val supportsSubtitleDelay: Boolean = false,
  val audioDelay: Double = 0.0,
  val supportsAudioDelay: Boolean = false,
  /** The picture's size and rate, once the stream has said. */
  val videoFacts: PlayerVideoFacts? = null,
  /** The times a live stream can seek to, or null when it cannot go back. */
  val liveRange: ClosedFloatingPointRange<Double>? = null,
  /** How far behind the broadcast playback is, in seconds. */
  val secondsBehindLive: Double = 0.0,
  /** The live stream broke, and only a new load can bring it back. */
  val liveBroken: Boolean = false,
) {
  val isPlaying: Boolean get() = status == PlayerStatus.Playing
  val ended: Boolean get() = status == PlayerStatus.Ended
  val failed: Boolean get() = status.isFailed
}

/** What the picture on screen is. */
data class PlayerVideoFacts(val width: Int, val height: Int, val frameRate: Double? = null) {
  /** Such as "1080p · 60 fps". 4K goes by width, since a wide film has fewer lines. */
  val label: String
    get() {
      val size = if (width >= 3840 || height >= 2160) "4K" else "${height}p"
      val rate = frameRate?.takeIf { it >= 1 } ?: return size
      return "$size · ${Math.round(rate)} fps"
    }
}

/** The engine could not open the stream. */
class PlayerLoadException(val kind: String, cause: Throwable? = null) : Exception("Playback failed: $kind", cause)

/**
 * The small surface the player model drives, ported from the Swift
 * `PlayerEngine` protocol. `ExoPlayerEngine` is the Android implementation;
 * the JVM tests use a fake. Every call happens on the main thread.
 */
interface PlayerEngine {
  /** The device profile to ask the server for. */
  val client: PlaybackClient

  /** The engine as it is now. */
  fun snapshot(): PlayerEngineSnapshot

  /** Opens the stream. Returns once it is ready to play; throws [PlayerLoadException] when it cannot open. */
  suspend fun load(request: PlayerLoadRequest)

  fun play()

  fun pause()

  fun seek(seconds: Double)

  fun setRate(rate: Double)

  fun selectAudioTrack(id: Int)

  /** Null turns subtitles off. */
  fun selectSubtitleTrack(id: Int?)

  fun setVideoFit(fit: PlayerVideoFit)

  fun setSubtitleDelay(seconds: Double)

  fun setAudioDelay(seconds: Double)

  /** True when [thumbnail] can extract frames for this stream. */
  val supportsThumbnails: Boolean get() = false

  /** One frame near [at] seconds, scaled to fit [maxWidth] px. Null when unavailable. */
  suspend fun thumbnail(at: Double, maxWidth: Int): PlayerThumbnail? = null

  /** Opens what the engine's first thumbnail reads from. */
  fun prewarmThumbnails() = Unit

  /** Back to what is on air now. */
  fun seekToLive() = Unit

  /** Stops the stream and drops its picture, but keeps the engine for another [load]. */
  fun unload() = Unit

  /** Stops playback and releases the decoder. The engine cannot load again. */
  fun stop()
}
