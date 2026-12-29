package app.navigator.player

import app.navigator.core.MediaItem
import app.navigator.core.MediaVersion
import app.navigator.core.PlaybackChapter
import app.navigator.core.PlaybackClient
import app.navigator.core.PlaybackPreferenceValues
import app.navigator.core.PlaybackReportSchedule
import app.navigator.core.PlaybackSession
import app.navigator.core.SkipSegment
import app.navigator.core.StillWatchingPreset
import app.navigator.core.StreamingQuality
import app.navigator.core.player.PlayerTextCue
import app.navigator.core.TrackPreferenceStore
import app.navigator.core.TrackPreferences
import app.navigator.core.WatchProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

/**
 * Everything `PlayerModel` needs from the app, the server and the device.
 * The Swift model reads `AppModel`, `DownloadManager.shared` and UIKit
 * directly; here they sit behind this seam so the model's rules run in
 * JVM tests. `AppPlayerEnvironment` is the real one.
 */
interface PlayerEnvironment {
  // MARK: Device

  /** A monotonic clock in seconds, like `ProcessInfo.systemUptime`. */
  fun now(): Double

  /** TalkBack is on. The player then never moves on or hides anything by itself (WCAG 2.2.1). */
  val screenReaderRunning: Boolean

  /**
   * Outlives the model: reports, the played mark and the Home reload must
   * finish after the player closes, like the Swift unstructured tasks.
   */
  val backgroundScope: CoroutineScope

  /** A new engine that asks the server with `client`'s device profile. */
  fun makeEngine(client: PlaybackClient): PlayerEngine

  /** Opens a Jellyfin trickplay tile-sheet preview source for [session], or null when unavailable. */
  suspend fun openTrickplayPreview(
    session: PlaybackSession,
    headers: Map<String, String>,
    playhead: Double,
  ): OriginPreviewSource? = null

  /** Opens an origin scrub-preview reader for [url], or null when unsupported. */
  suspend fun openOriginPreview(
    url: String,
    headers: Map<String, String>,
    playhead: Double,
    duration: Double,
    maxWidthPx: Int = MediaMetadataOriginSession.MAX_DECODE_WIDTH_PX,
  ): OriginPreviewSource? = null

  /**
   * The cues of the WebVTT file at [url] (a server url or a saved file), for the second
   * subtitle track. Empty when it cannot be read.
   */
  suspend fun subtitleCues(url: String): List<PlayerTextCue> = emptyList()

  /** Chapters stored inside the file at [url], for servers that send none. */
  suspend fun readEmbeddedChapters(url: String, headers: Map<String, String>): List<PlaybackChapter> = emptyList()

  suspend fun autoChapters(
    session: PlaybackSession, item: MediaItem, original: List<PlaybackChapter>, segments: List<SkipSegment>, duration: Double,
  ): List<app.navigator.core.player.AutoChapters.Mark> = emptyList()

  // MARK: Settings

  val playbackPreferences: PlaybackPreferenceValues

  /** The still watching preset for a new stay. */
  val stillWatchingPreset: StillWatchingPreset

  /** Saves a quality picked in the player, so later episodes use it too. */
  fun saveStreamingQuality(quality: StreamingQuality)

  // MARK: Server

  /** A server is signed in. */
  val hasService: Boolean

  /** The Jellyfin `Authorization` header for media requests, or null signed out. */
  val authorizationHeader: String?

  /** The server's address, to send the header only to its own urls. */
  val serverAddress: String?

  /** Sized artwork for the loading screen and the next episode. */
  fun imageURL(image: app.navigator.core.ImageRef, maxWidth: Int): String?

  /** Track preferences for the signed-in account; null signed out. */
  fun trackStore(): TrackPreferenceStore?

  /** Starts reading [trackPreferences], so the open does not wait for them later. */
  fun prefetchTrackPreferences() {}

  /** The server's preferences, or null to use the copy in [trackStore]. */
  suspend fun trackPreferences(): TrackPreferences?

  suspend fun playbackSession(item: MediaItem, client: PlaybackClient, mediaSourceID: String?, streamingQuality: StreamingQuality): PlaybackSession

  suspend fun mediaVersions(item: MediaItem): List<MediaVersion>

  // MARK: Prefetch

  /**
   * A session looked up (and its bytes warmed) while the title page or
   * stream list was open, joining one still in flight. Null asks the
   * server. Playing an item drops its other prefetched lookups.
   */
  suspend fun prefetchedSession(item: MediaItem, client: PlaybackClient, mediaSourceID: String?, streamingQuality: StreamingQuality): PlaybackSession? = null

  /** Warms the next episode's opening bytes while this one plays. */
  fun warmNext(session: PlaybackSession, name: String) = Unit

  /** Lets the next episode's open finish its warm, up to the join limit. */
  suspend fun joinNextWarm(session: PlaybackSession, name: String) = Unit

  suspend fun reportPlayback(
    event: PlaybackReportSchedule.Event,
    session: PlaybackSession,
    positionSeconds: Double,
    isPaused: Boolean,
    audioStreamIndex: Int? = null,
    subtitleStreamIndex: Int? = null,
  )

  /** Merged skip plans as the providers answer, from `SkipSegmentLoader`. */
  fun segments(item: MediaItem, session: PlaybackSession, preferences: PlaybackPreferenceValues): Flow<List<SkipSegment>>

  suspend fun nextEpisode(item: MediaItem): MediaItem?

  suspend fun nextEpisodeAutoplay(): Boolean

  suspend fun setPlayed(itemID: String)

  /** Shows where the title stopped on Home and its title page, before the server knows. */
  fun playbackStopped(progress: WatchProgress)

  /** Tells Home and the title page under the player that progress moved. */
  fun watchProgressChanged()

  suspend fun reloadHome()

  /** Loads images ahead of the next episode, best effort. */
  suspend fun warmImages(urls: List<String>)

  // MARK: Downloads

  /** A ready download of this item and version, to play offline. */
  fun downloadID(item: MediaItem, mediaSourceID: String?): String?

  // parity: player.offline
  fun localPlaybackSession(downloadID: String): PlaybackSession?

  fun saveDownloadedProgress(downloadID: String, position: Double, played: Boolean)

  /** Sends saved offline progress to the server when it can. */
  fun flushDownloadProgress()

  // MARK: Debug hooks

  /** Debug builds only: fake Jellyfin segments for every item, like `-NavigatorFakeSegments`. */
  fun debugFakeSegments(duration: Double): List<SkipSegment>? = null

  /** Debug builds only: a start position for one item, like `-NavigatorPlayStart`. */
  fun debugStartOverride(itemID: String, duration: Double?): Double? = null
}
