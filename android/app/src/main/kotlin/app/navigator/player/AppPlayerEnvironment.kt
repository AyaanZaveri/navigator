package app.navigator.player

import android.content.Context
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import app.navigator.AppContainer
import app.navigator.ask.AskAvailability
import app.navigator.core.ImageRef
import app.navigator.core.JellyfinService
import app.navigator.core.MediaItem
import app.navigator.core.MediaVersion
import app.navigator.core.PlaybackChapter
import app.navigator.core.PlaybackClient
import app.navigator.core.PlaybackPreferenceValues
import app.navigator.core.PlaybackReportSchedule
import app.navigator.core.PlaybackSession
import app.navigator.core.SkipSegment
import app.navigator.core.SkipSegmentLoader
import app.navigator.core.SkipTimingProviders
import app.navigator.core.StillWatchingPreset
import app.navigator.core.StreamingQuality
import app.navigator.core.TrackPreferenceStore
import app.navigator.core.TrackPreferences
import app.navigator.core.player.PlayerTextCue
import app.navigator.core.player.WebVTT
import app.navigator.core.authorizationHeader
import app.navigator.core.DownloadManager
import app.navigator.core.DownloadProgressSync
import app.navigator.core.DownloadState
import app.navigator.core.mediaVersions
import app.navigator.core.nextEpisode
import app.navigator.core.nextEpisodeAutoplay
import app.navigator.core.playbackSession
import app.navigator.core.reportPlayback
import app.navigator.core.setPlayed
import app.navigator.core.trickplayTileURL
import app.navigator.core.sharedTrackPreferences
import app.navigator.core.playbackTrackPreferences
import app.navigator.core.WatchProgress
import app.navigator.ui.title.LibraryTitleMemory
import coil3.request.ImageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * The real [PlayerEnvironment]: the app container's session, settings and
 * image loader, Media3 engines and the download manager. Network calls run
 * on IO, as the walkthrough's Android-only bug list asks.
 */
class AppPlayerEnvironment(
  context: Context,
  private val container: AppContainer,
) : PlayerEnvironment {
  private val context: Context = context.applicationContext
  private val accessibility = this.context.getSystemService(AccessibilityManager::class.java)

  private val service: JellyfinService? get() = container.appModel.service.value

  override fun now(): Double = SystemClock.elapsedRealtime() / 1000.0

  override val screenReaderRunning: Boolean
    get() = accessibility?.isTouchExplorationEnabled == true

  override val backgroundScope: CoroutineScope get() = Companion.backgroundScope

  override fun makeEngine(client: PlaybackClient): PlayerEngine =
    ExoPlayerEngine(context, client, container.http, byteCache = PlaybackByteCache.get(context))

  override suspend fun openTrickplayPreview(
    session: PlaybackSession,
    headers: Map<String, String>,
    playhead: Double,
  ): OriginPreviewSource? {
    val info = session.trickplay ?: return null
    val activeService = service ?: return null
    return TrickplayPreviewSession.open(
      info = info,
      tileUrl = { sheet -> activeService.trickplayTileURL(session.itemID, session.mediaSourceID, info.width, sheet) },
      headers = headers,
      http = container.http,
      playhead = playhead,
    )
  }

  override suspend fun openOriginPreview(
    url: String,
    headers: Map<String, String>,
    playhead: Double,
    duration: Double,
    maxWidthPx: Int,
  ): OriginPreviewSource? =
    // the keyframe index costs one keyframe per still; the retriever scans 20 s of video first.
    IndexedOriginSession.open(url, headers, playhead, maxWidthPx, container.http)
      ?: MediaMetadataOriginSession.open(url, headers, playhead, duration, maxWidthPx, container.http)

  override suspend fun subtitleCues(url: String): List<PlayerTextCue> = withContext(Dispatchers.IO) {
    // a download keeps its subtitle as a file; the server's is an http url that carries the key.
    val text = if (url.startsWith("file:")) {
      java.io.File(java.net.URI(url)).readText()
    } else {
      // the first request can make the server read the whole video to pull the track out, so wait as long as ios does.
      container.http.newBuilder().readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build().newCall(okhttp3.Request.Builder().url(url).build()).execute().use { response ->
        if (response.isSuccessful) response.body.string() else null
      }
    }
    text?.let(WebVTT::parse) ?: emptyList()
  }

  override suspend fun readEmbeddedChapters(url: String, headers: Map<String, String>): List<PlaybackChapter> =
    EmbeddedChapters.read(url, headers, container.http)

  override suspend fun autoChapters(
    session: PlaybackSession, item: MediaItem, original: List<PlaybackChapter>, segments: List<SkipSegment>, duration: Double,
  ): List<app.navigator.core.player.AutoChapters.Mark> {
    val account = service?.session?.let { "${it.server}|${it.userID}" } ?: "offline"
    return PlayerAutoChapters({
      container.askEngines.availability.first { it != AskAvailability.Checking }
      container.askEngines.engine()
    }, container.settingsStore, ::subtitleCues)
      .load(session, account, item, original, segments, duration)
  }

  override val playbackPreferences: PlaybackPreferenceValues get() = container.playbackPreferences.values

  override val stillWatchingPreset: StillWatchingPreset get() = container.playbackPreferences.stillWatching.value

  override fun saveStreamingQuality(quality: StreamingQuality) {
    container.playbackPreferences.setStreamingQuality(quality)
  }

  override val hasService: Boolean get() = service != null

  override val authorizationHeader: String? get() = service?.authorizationHeader

  override val serverAddress: String? get() = service?.session?.server

  override fun imageURL(image: ImageRef, maxWidth: Int): String? = service?.imageURL(image, maxWidth)

  override fun trackStore(): TrackPreferenceStore? =
    service?.session?.let { TrackPreferenceStore(session = it, defaults = container.settingsStore) }

  override fun prefetchTrackPreferences() {
    service?.sharedTrackPreferences()
  }

  override suspend fun trackPreferences(): TrackPreferences? {
    val service = service ?: return null
    val store = trackStore() ?: return null
    return service.playbackTrackPreferences(store, backgroundScope)
  }

  override suspend fun playbackSession(item: MediaItem, client: PlaybackClient, mediaSourceID: String?, streamingQuality: StreamingQuality): PlaybackSession {
    val service = service ?: throw JellyfinService.ServiceError.NoPlayableSource
    return withContext(Dispatchers.IO) { service.playbackSession(item, client, mediaSourceID, streamingQuality) }
  }

  override suspend fun mediaVersions(item: MediaItem): List<MediaVersion> {
    val service = service ?: return emptyList()
    return withContext(Dispatchers.IO) { service.mediaVersions(item) }
  }

  override suspend fun prefetchedSession(
    item: MediaItem,
    client: PlaybackClient,
    mediaSourceID: String?,
    streamingQuality: StreamingQuality,
  ): PlaybackSession? {
    val prefetch = PlaybackPrefetch.shared ?: return null
    val service = service ?: return null
    // the prefetch asks for the original file with the aether profile, so
    // a capped quality or the hls fallback looks up its own session.
    if (client != PlaybackClient.aether || streamingQuality != StreamingQuality.original) {
      PlaybackPrefetch.note("play: prefetch not used (needs direct play at Original quality)")
      prefetch.forget(item.id)
      return null
    }
    return prefetch.take(item, mediaSourceID, PlaybackPrefetch.JellyfinServer(service))
  }

  override fun warmNext(session: PlaybackSession, name: String) {
    val preferences = container.playbackPreferences
    PlaybackPrefetch.shared?.warmNext(
      session,
      name,
      enabled = preferences.prefetchPlayback.value,
      streamingQuality = session.streamingQuality,
    )
  }

  override suspend fun joinNextWarm(session: PlaybackSession, name: String) {
    PlaybackPrefetch.shared?.joinNextWarm(session, name)
  }

  override suspend fun reportPlayback(
    event: PlaybackReportSchedule.Event,
    session: PlaybackSession,
    positionSeconds: Double,
    isPaused: Boolean,
    audioStreamIndex: Int?,
    subtitleStreamIndex: Int?,
  ) {
    val service = service ?: return
    withContext(Dispatchers.IO) {
      service.reportPlayback(event, session, positionSeconds, isPaused, audioStreamIndex, subtitleStreamIndex)
    }
  }

  override fun segments(item: MediaItem, session: PlaybackSession, preferences: PlaybackPreferenceValues): Flow<List<SkipSegment>> {
    val service = service ?: return emptyFlow()
    return SkipSegmentLoader.segments(
      service = service,
      item = item,
      session = session,
      preferences = preferences,
      providers = SkipTimingProviders.lookups(enabled = preferences.activeOnlineSources),
    ).flowOn(Dispatchers.IO)
  }

  override suspend fun nextEpisode(item: MediaItem): MediaItem? {
    val service = service ?: return null
    return withContext(Dispatchers.IO) { service.nextEpisode(item) }
  }

  override suspend fun nextEpisodeAutoplay(): Boolean {
    val service = service ?: return true
    return withContext(Dispatchers.IO) { service.nextEpisodeAutoplay() }
  }

  override suspend fun setPlayed(itemID: String) {
    val service = service ?: return
    withContext(Dispatchers.IO) { service.setPlayed(true, itemID) }
  }

  override fun playbackStopped(progress: WatchProgress) {
    LibraryTitleMemory.apply(progress)
    container.appModel.playbackStopped(progress)
  }

  override fun watchProgressChanged() {
    container.appModel.watchProgressChanged()
  }

  override suspend fun reloadHome() {
    container.appModel.loadHome(force = true)
  }

  override suspend fun warmImages(urls: List<String>) {
    for (url in urls) {
      container.imageLoader.execute(ImageRequest.Builder(context).data(url).build())
    }
  }

  // MARK: Downloads

  // the downloads driver installs the manager at launch; before that there is nothing to play offline.
  private val downloads: DownloadManager?
    get() = try {
      DownloadManager.shared
    } catch (_: UninitializedPropertyAccessException) {
      null
    }

  override fun downloadID(item: MediaItem, mediaSourceID: String?): String? =
    downloads?.records?.value?.firstOrNull { record ->
      record.item.id == item.id && record.state == DownloadState.ready &&
        (mediaSourceID == null || record.mediaSourceID == mediaSourceID) &&
        downloads?.localURL(record.id) != null
    }?.id

  override fun localPlaybackSession(downloadID: String): PlaybackSession? = downloads?.localPlaybackSession(downloadID)

  override fun saveDownloadedProgress(downloadID: String, position: Double, played: Boolean) {
    downloads?.saveProgress(downloadID, position, played)
  }

  override fun flushDownloadProgress() {
    val manager = downloads ?: return
    DownloadProgressSync.shared.flush(service, manager)
  }

  private companion object {
    // one scope for every player: reports outlive the model that sent them.
    val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  }
}
