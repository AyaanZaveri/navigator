package app.navigator.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.exoplayer.video.VideoRendererEventListener
import app.navigator.core.ExternalSubtitle
import app.navigator.core.PlaybackClient
import app.navigator.core.PlayerVideoFacts
import app.navigator.core.player.PlayerSyncMath
import app.navigator.core.player.PlayerVideoFit
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient

// parity: player.engine
/**
 * The Android engine: Media3 ExoPlayer with Jellyfin's FFmpeg audio
 * decoder, set up as the Expo app's `patch-expo-video-android.cjs` did.
 * Media goes through the app's OkHttp client; local downloads open as
 * files. Create and call it on the main thread.
 */
@OptIn(UnstableApi::class)
class ExoPlayerEngine(
  context: Context,
  override val client: PlaybackClient,
  private val http: OkHttpClient,
  /** The prefetch's byte cache; null reads every url from the network. */
  private val byteCache: Cache? = null,
) : PlayerEngine {
  private val context: Context = context.applicationContext

  /** The subtitle and audio timing the renderers read; see [PlayerSyncOffsets]. */
  private val sync = PlayerSyncOffsets()
  // asked once, on the loading thread: the decoder list does not change while the app runs.
  private val showsProfile7 by lazy { DolbyVisionFallback.deviceShowsProfile7(context) }

  /** The player, for the video surface and the media session. */
  val player: ExoPlayer = ExoPlayer.Builder(this.context, renderersFactory(this.context, sync))
    // the default buffer target is 131 MB of java heap, which fills a 192 MB heap on a high bitrate file.
    .setLoadControl(
      DefaultLoadControl.Builder()
        .setTargetBufferBytes(PlayerBufferBudget.targetBytes(Runtime.getRuntime().maxMemory()))
        .build(),
    )
    // audio focus: other apps pause for the movie, and calls pause it.
    .setAudioAttributes(
      AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
      true,
    )
    // unplugged headphones pause instead of playing aloud.
    .setHandleAudioBecomingNoisy(true)
    .build()

  private var loaded = false
  private var firstFrame = false
  private var error: PlaybackException? = null
  private var released = false
  private var videoFit = PlayerVideoFit.fit
  private var externals: List<ExternalSubtitle> = emptyList()
  private var subtitleDelay = 0.0
  private var audioDelay = 0.0

  /** The output's passthrough support, read at each load: a receiver can be plugged in between files. */
  private var outputCapabilities: AudioCapabilities? = null
  private var pendingLoad: ((Throwable?) -> Unit)? = null

  /** The channel being recorded, for a live stream that is not a playlist. */
  private var recording: LiveRecording? = null
  @Volatile private var isLive = false
  private val frameRate = FrameRateMeter()

  /** The subtitle track the viewer chose on a channel, by ID. Films keep the player's own selection. */
  private var liveSubtitle: Int? = null

  /** The channel's caption track has shown words. An empty one looks the same until then. */
  private var captionsHeard = false

  /** Told when a frame goes to the surface, with the `System.nanoTime` it shows at. Called off the main thread. */
  @Volatile var onFrameReleased: ((Long) -> Unit)? = null
  // the player takes one listener, so the meter and the glass share it.
  private val frameListener = VideoFrameMetadataListener { presentationTimeUs, releaseTimeNs, _, _ ->
    if (isLive) frameRate.add(presentationTimeUs)
    onFrameReleased?.invoke(releaseTimeNs)
  }

  private val listener = object : Player.Listener {
    override fun onRenderedFirstFrame() {
      firstFrame = true
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
      // a start that never plays is rare and hard to catch, so each state change leaves a
      // log line (no urls or tokens) for `adb logcat -s NavigatorPlayer`.
      Log.i(LOG_TAG, "state ${stateName(playbackState)} playWhenReady=${player.playWhenReady} at ${player.currentPosition}ms")
      if (playbackState == Player.STATE_READY) finishLoad(null)
    }

    override fun onCues(cueGroup: CueGroup) {
      if (!isLive || captionsHeard || !readsCaptions()) return
      if (cueGroup.cues.none { !it.text.isNullOrBlank() }) return
      captionsHeard = true
      Log.i(LOG_TAG, "captions found at ${player.currentPosition}ms")
    }

    override fun onTracksChanged(tracks: Tracks) {
      if (isLive) selectLiveSubtitle()
      // a video no decoder here can take (dolby vision profile 5 on a phone
      // without a dolby vision decoder) still plays its audio, so the loading
      // art would wait forever for a first frame. failing the load lets the
      // player try the server's hls, then show the error.
      if (pendingLoad == null || !unplayableVideo(tracks)) return
      Log.w(LOG_TAG, "video unsupported: ${videoFormats(tracks)}")
      // stop now so the sound does not play on behind the error.
      player.stop()
      finishLoad(PlayerLoadException(VIDEO_UNSUPPORTED))
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
      Log.i(LOG_TAG, "playWhenReady=$playWhenReady reason=$reason")
    }

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
      // audio focus held by a call or another app keeps playWhenReady on but plays nothing.
      Log.i(LOG_TAG, "suppression=$playbackSuppressionReason")
    }

    override fun onPlayerError(error: PlaybackException) {
      Log.w(LOG_TAG, "error ${error.errorCodeName}", error)
      this@ExoPlayerEngine.error = error
      finishLoad(PlayerLoadException(error.errorCodeName, error))
    }
  }

  init {
    // films need it too: the glass over the video copies each frame as it goes out.
    player.setVideoFrameMetadataListener(frameListener)
    player.addListener(listener)
  }

  private fun finishLoad(failure: Throwable?) {
    val pending = pendingLoad ?: return
    pendingLoad = null
    pending(failure)
  }

  override fun snapshot(): PlayerEngineSnapshot {
    if (released) return PlayerEngineSnapshot(status = PlayerStatus.Idle, videoFit = videoFit)
    val state = player.playbackState
    val failure = error
    val status = when {
      failure != null -> PlayerStatus.Failed(failure.errorCodeName)
      !loaded -> if (pendingLoad != null) PlayerStatus.Loading else PlayerStatus.Idle
      state == Player.STATE_ENDED -> PlayerStatus.Ended
      state == Player.STATE_IDLE -> PlayerStatus.Loading
      player.playWhenReady -> PlayerStatus.Playing
      else -> PlayerStatus.Paused
    }
    val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { it / 1000.0 } ?: 0.0
    val (audio, selectedAudio) = tracks(C.TRACK_TYPE_AUDIO)
    val (subtitles, selectedSubtitle) = if (isLive) liveSubtitles() else tracks(C.TRACK_TYPE_TEXT)
    return PlayerEngineSnapshot(
      status = status,
      position = player.currentPosition.coerceAtLeast(0) / 1000.0,
      duration = duration,
      buffered = player.bufferedPosition.coerceAtLeast(0) / 1000.0,
      hasFirstFrame = firstFrame,
      isBuffering = state == Player.STATE_BUFFERING,
      canSeek = player.isCurrentMediaItemSeekable,
      rate = player.playbackParameters.speed.toDouble(),
      maxRate = 2.0,
      audioTracks = audio,
      subtitleTracks = subtitles,
      selectedAudioTrackID = selectedAudio,
      selectedSubtitleTrackID = selectedSubtitle,
      videoFit = videoFit,
      subtitleDelay = subtitleDelay,
      // every text track, picture subtitles included, goes through the delayed text renderer.
      supportsSubtitleDelay = true,
      audioDelay = audioDelay,
      supportsAudioDelay = supportsAudioDelay(),
      videoFacts = videoFacts(),
    ).let { if (isLive) live(it) else it }
  }

  // a transport stream seldom says its frame rate, so it is counted.
  private fun videoFacts(): PlayerVideoFacts? {
    val format = player.videoFormat ?: return null
    if (format.width <= 0 || format.height <= 0) return null
    // the count beats what the stream says, which changed from minute to minute on one channel.
    val counted = frameRate.rate
    if (counted != null) return PlayerVideoFacts(format.width, format.height, counted, isCounted = true)
    return PlayerVideoFacts(format.width, format.height, format.frameRate.takeIf { it > 0 }?.toDouble())
  }

  /** Adds how far a live stream can go back. */
  private fun live(snapshot: PlayerEngineSnapshot): PlayerEngineSnapshot {
    recording?.let { recording ->
      val range = recording.range
      return snapshot.copy(
        liveRange = range,
        secondsBehindLive = maxOf(0.0, range.endInclusive - snapshot.position),
        liveBroken = recording.broken,
      )
    }
    // a playlist lists the last half minute or so; the player's clock counts from its start.
    if (!player.isCurrentMediaItemLive || !player.isCurrentMediaItemSeekable || snapshot.duration <= 0) return snapshot
    return snapshot.copy(liveRange = 0.0..snapshot.duration, secondsBehindLive = maxOf(0.0, snapshot.duration - snapshot.position))
  }

  /**
   * Sound sent to a receiver untouched skips the audio processor that
   * applies the delay, so the control is offered only for decoded sound.
   */
  private fun supportsAudioDelay(): Boolean {
    val format = player.audioFormat ?: return true
    return outputCapabilities?.isPassthroughPlaybackSupported(format, AudioAttributes.DEFAULT) != true
  }

  /**
   * The supported tracks of one type. A track's ID is its group's position
   * times 1000 plus its place in the group, stable while the tracks are.
   */
  private fun tracks(type: Int): Pair<List<PlayerTrack>, Int?> {
    val result = mutableListOf<PlayerTrack>()
    var selected: Int? = null
    player.currentTracks.groups.forEachIndexed { groupIndex, group ->
      if (group.type != type) return@forEachIndexed
      for (index in 0 until group.length) {
        if (!group.isTrackSupported(index)) continue
        val format = group.getTrackFormat(index)
        val id = groupIndex * 1000 + index
        // parity: player.subtitle-external
        val external = external(format)
        result += PlayerTrack(
          id = id,
          name = format.label ?: external?.title ?: codec(format)?.takeIf { it == PlayerTrack.CEA_608 || it == PlayerTrack.CEA_708 }?.let { "Closed captions" },
          language = format.language ?: external?.language,
          codec = codec(format),
          isDefault = format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0,
          isForced = format.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
          isExternal = external != null,
          serverStreamIndex = external?.streamIndex,
        )
        if (group.isTrackSelected(index)) selected = id
      }
    }
    return result to selected
  }

  // media3 lists a caption track for every channel, with words in it or not. so the
  // track stays selected without being shown, and counts once its first words arrive.

  /** The tracks a channel really has, one for each language, and the viewer's choice. */
  private fun liveSubtitles(): Pair<List<PlayerTrack>, Int?> {
    val (all, _) = tracks(C.TRACK_TYPE_TEXT)
    val (captions, others) = all.partition { it.isCaptions }
    // the same words often come twice, as cea-608 and cea-708.
    val found = others + if (captionsHeard) captions.distinctBy { it.language } else emptyList()
    return found to liveSubtitle?.takeIf { id -> found.any { it.id == id } }
  }

  /** Plays the viewer's choice, or listens to the captions when there is none. */
  private fun selectLiveSubtitle() {
    val id = liveSubtitle ?: tracks(C.TRACK_TYPE_TEXT).first.firstOrNull { it.isCaptions }?.id
    if (id != null) select(C.TRACK_TYPE_TEXT, id) else disableText()
  }

  /** The selected text track is a caption track. */
  private fun readsCaptions(): Boolean {
    val (all, selected) = tracks(C.TRACK_TYPE_TEXT)
    return all.any { it.id == selected && it.isCaptions }
  }

  /** The sidecar file a text track came from, by the ID the load gave it. */
  private fun external(format: Format): ExternalSubtitle? {
    val id = format.id ?: return null
    return externals.firstOrNull { id.contains(externalID(it)) }
  }

  /** A codec name in the server's words (`eac3`, `subrip`), so the track labels read the same. */
  private fun codec(format: Format): String? = when (format.sampleMimeType) {
    MimeTypes.AUDIO_AAC -> "aac"
    MimeTypes.AUDIO_AC3 -> "ac3"
    MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "eac3"
    MimeTypes.AUDIO_TRUEHD -> "truehd"
    MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS, MimeTypes.AUDIO_DTS_X -> "dts"
    MimeTypes.AUDIO_FLAC -> "flac"
    MimeTypes.AUDIO_OPUS -> "opus"
    MimeTypes.AUDIO_VORBIS -> "vorbis"
    MimeTypes.AUDIO_MPEG -> "mp3"
    MimeTypes.AUDIO_ALAC -> "alac"
    MimeTypes.APPLICATION_SUBRIP -> "subrip"
    MimeTypes.TEXT_SSA -> "ass"
    MimeTypes.TEXT_VTT -> "webvtt"
    MimeTypes.APPLICATION_PGS -> "pgs"
    MimeTypes.APPLICATION_VOBSUB -> "dvdsub"
    MimeTypes.APPLICATION_TX3G -> "mov_text"
    MimeTypes.APPLICATION_CEA608, MimeTypes.APPLICATION_MP4CEA608 -> PlayerTrack.CEA_608
    MimeTypes.APPLICATION_CEA708 -> PlayerTrack.CEA_708
    MimeTypes.APPLICATION_DVBSUBS -> "dvb_subtitle"
    // sideloaded subtitles are parsed while loading, so they report media3's cue format.
    MimeTypes.APPLICATION_MEDIA3_CUES -> format.codecs?.let { codecFromMime(it) }
    else -> format.codecs ?: format.sampleMimeType?.substringAfter('/')
  }

  private fun codecFromMime(mime: String): String? = when (mime) {
    MimeTypes.TEXT_VTT -> "webvtt"
    MimeTypes.APPLICATION_SUBRIP -> "subrip"
    MimeTypes.TEXT_SSA -> "ass"
    else -> null
  }

  override suspend fun load(request: PlayerLoadRequest) {
    check(!released) { "The engine was stopped." }
    externals = request.externalSubtitles
    // timing belongs to one file, as on iOS: another release is cut differently.
    setSubtitleDelay(0.0)
    setAudioDelay(0.0)
    outputCapabilities = AudioCapabilities.getCapabilities(context, AudioAttributes.DEFAULT, null)
    if (request.isLive) return loadLive(request)
    val subtitles = request.externalSubtitles.map { subtitle ->
      var flags = 0
      if (subtitle.isDefault) flags = flags or C.SELECTION_FLAG_DEFAULT
      if (subtitle.isForced) flags = flags or C.SELECTION_FLAG_FORCED
      MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle.url))
        .setId(externalID(subtitle))
        // jellyfin serves every sidecar text file as webvtt.
        .setMimeType(MimeTypes.TEXT_VTT)
        .setLanguage(subtitle.language)
        .setLabel(subtitle.title)
        .setSelectionFlags(flags)
        .build()
    }
    val item = MediaItem.Builder()
      .setUri(request.url)
      .setSubtitleConfigurations(subtitles)
      .setMediaMetadata(metadata(request.nowPlaying))
      .build()
    val network = network(request)
    // file:// downloads open from disk; http goes through the shared okhttp client.
    val upstream = DefaultDataSource.Factory(context, network)
    // a direct play url may have its opening bytes warmed on disk by the
    // prefetch; hls and files skip the cache lookup.
    val cache = byteCache
    val factory = if (request.readsWarmBytes && cache != null) PlaybackByteCache.readThrough(cache, upstream) else upstream
    val extractors = DolbyVisionFallback.extractorsFactory(DefaultExtractorsFactory()) { showsProfile7 }
    val source = DefaultMediaSourceFactory(factory, extractors).createMediaSource(item)
    open(source, request)
  }

  private fun metadata(nowPlaying: PlayerNowPlaying): MediaMetadata = MediaMetadata.Builder()
    .setTitle(nowPlaying.title)
    .setSubtitle(nowPlaying.subtitle)
    .setArtworkUri(nowPlaying.artwork?.let(Uri::parse))
    .build()

  private fun network(request: PlayerLoadRequest): OkHttpDataSource.Factory = OkHttpDataSource.Factory(http)
    .setUserAgent(Util.getUserAgent(context, "Navigator"))
    .setDefaultRequestProperties(request.headers)

  /**
   * Opens a channel. A plain stream goes through [LiveRecording], so the
   * viewer can go back; a playlist keeps its own last half minute.
   */
  private suspend fun loadLive(request: PlayerLoadRequest) {
    isLive = true
    recording?.close()
    recording = null
    firstFrame = false
    frameRate.reset()
    liveSubtitle = null
    captionsHeard = false
    disableText()
    val item = MediaItem.Builder().setUri(request.url).setMediaMetadata(metadata(request.nowPlaying))
    if (Uri.parse(request.url).lastPathSegment?.endsWith(".m3u8", ignoreCase = true) == true) return openPlaylist(item, request)
    val folder = File(context.cacheDir, LIVE_FOLDER)
    // one channel plays at a time, so anything here is left from a crash.
    folder.deleteRecursively()
    val opened = LiveRecording(
      http, request.url, request.headers,
      parent = folder,
      userAgent = Util.getUserAgent(context, "Navigator"),
    )
    recording = opened
    opened.start()
    val kind = try {
      opened.kind.await()
    } catch (failure: IOException) {
      throw PlayerLoadException("liveUnavailable", failure)
    }
    if (recording !== opened || released) throw PlayerLoadException("stopped")
    if (kind == LiveRecording.Kind.transport) return open(opened.mediaSource(item.build()), request)
    // the answer is not one to record, so the player asks for it itself.
    opened.close()
    recording = null
    if (kind == LiveRecording.Kind.playlist) return openPlaylist(item, request)
    open(DefaultMediaSourceFactory(network(request)).createMediaSource(item.build()), request)
  }

  private suspend fun openPlaylist(item: MediaItem.Builder, request: PlayerLoadRequest) {
    open(HlsMediaSource.Factory(network(request)).createMediaSource(item.setMimeType(MimeTypes.APPLICATION_M3U8).build()), request)
  }

  /** Hands the stream to the player and waits until it can play. */
  private suspend fun open(source: MediaSource, request: PlayerLoadRequest) {
    error = null
    suspendCancellableCoroutine { continuation ->
      pendingLoad = { failure ->
        if (failure == null) {
          loaded = true
          continuation.resume(Unit)
        } else {
          continuation.resumeWithException(failure)
        }
      }
      continuation.invokeOnCancellation { pendingLoad = null }
      // a playlist starts near its end, not at the oldest part it still lists.
      if (request.isLive) player.setMediaSource(source) else player.setMediaSource(source, (request.startSeconds.coerceAtLeast(0.0) * 1000).toLong())
      player.playWhenReady = request.autoplay
      player.prepare()
    }
  }

  override fun play() {
    if (released) return
    // play at the end starts over, as the replay button does.
    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
    player.play()
  }

  override fun pause() {
    if (!released) player.pause()
  }

  override fun seek(seconds: Double) {
    if (!released) player.seekTo((seconds * 1000).toLong())
  }

  override fun seekToLive() {
    if (released) return
    val recording = recording ?: return player.seekToDefaultPosition()
    // channels arrive in bursts, so right at the edge the picture would stop until the next one.
    player.seekTo(((recording.range.endInclusive - LIVE_MARGIN).coerceAtLeast(recording.range.start) * 1000).toLong())
  }

  override fun unload() {
    if (released) return
    finishLoad(PlayerLoadException("stopped"))
    player.stop()
    player.clearMediaItems()
    recording?.close()
    recording = null
    loaded = false
    firstFrame = false
    error = null
  }

  override fun setRate(rate: Double) {
    if (!released) player.playbackParameters = PlaybackParameters(rate.toFloat())
  }

  override fun selectAudioTrack(id: Int) = select(C.TRACK_TYPE_AUDIO, id)

  override fun selectSubtitleTrack(id: Int?) {
    if (released) return
    if (isLive) {
      liveSubtitle = id
      return selectLiveSubtitle()
    }
    if (id == null) disableText() else select(C.TRACK_TYPE_TEXT, id)
  }

  private fun disableText() {
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
      .clearOverridesOfType(C.TRACK_TYPE_TEXT)
      .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
      .build()
  }

  private fun select(type: Int, id: Int) {
    if (released) return
    val group: Tracks.Group = player.currentTracks.groups.getOrNull(id / 1000) ?: return
    val index = id % 1000
    if (group.type != type || index >= group.length) return
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
      .setTrackTypeDisabled(type, false)
      .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
      .build()
  }

  override fun setVideoFit(fit: PlayerVideoFit) {
    videoFit = fit
  }

  override fun setSubtitleDelay(seconds: Double) {
    subtitleDelay = PlayerSyncMath.normalize(seconds)
    sync.subtitleDelayUs = microseconds(subtitleDelay)
  }

  override fun setAudioDelay(seconds: Double) {
    audioDelay = PlayerSyncMath.normalize(seconds)
    // applied as the next decoded sound reaches the sink; paused, on play.
    sync.audio.delayUs = microseconds(audioDelay)
  }

  override fun stop() {
    if (released) return
    released = true
    finishLoad(PlayerLoadException("stopped"))
    player.removeListener(listener)
    player.release()
    recording?.close()
    recording = null
  }

  internal companion object {
    const val LOG_TAG = "NavigatorPlayer"

    /** The [PlayerLoadException.kind] for a video track this device cannot decode. */
    const val VIDEO_UNSUPPORTED = "videoUnsupported"

    /** Recorded channels, in the cache folder. */
    const val LIVE_FOLDER = "Navigator/LiveTV"

    /** How far from the newest second "live" is. */
    const val LIVE_MARGIN = 8.0

    /**
     * The file has a video track and no renderer can play any of them.
     * Tracks over the decoder's stated limits still count as playable,
     * since exoplayer tries them anyway.
     */
    fun unplayableVideo(tracks: Tracks): Boolean = unplayableVideo(
      tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.map { it.isSupported(/* allowExceedsCapabilities = */ true) },
    )

    /** [unplayableVideo] for each video group's support, kept free of media3 types for tests. */
    fun unplayableVideo(videoGroupsSupported: List<Boolean>): Boolean =
      videoGroupsSupported.isNotEmpty() && videoGroupsSupported.none { it }

    /** The video codecs for the log, such as `video/dolby-vision dvhe.05.06`. */
    fun videoFormats(tracks: Tracks): String = tracks.groups
      .filter { it.type == C.TRACK_TYPE_VIDEO }
      .flatMap { group -> (0 until group.length).map(group::getTrackFormat) }
      .joinToString { listOfNotNull(it.sampleMimeType, it.codecs).joinToString(" ") }

    fun stateName(state: Int): String = when (state) {
      Player.STATE_IDLE -> "idle"
      Player.STATE_BUFFERING -> "buffering"
      Player.STATE_READY -> "ready"
      Player.STATE_ENDED -> "ended"
      else -> state.toString()
    }

    fun externalID(subtitle: ExternalSubtitle): String = "navigator-external-${subtitle.streamIndex}"

    fun microseconds(seconds: Double): Long = Math.round(seconds * 1_000_000)

    /**
     * The Expo patch's renderer setup. FFmpeg must precede the platform
     * decoders on PCM-only outputs: some vendor decoders claim DTS support
     * but silently produce no audio. The platform renderer goes first when
     * the output takes surround bitstreams, so passthrough still works.
     * Text renderers run behind by the subtitle delay, and decoded sound
     * passes the audio delay processor; see [PlayerSyncOffsets].
     */
    fun renderersFactory(context: Context, sync: PlayerSyncOffsets): DefaultRenderersFactory {
      val capabilities = AudioCapabilities.getCapabilities(context, AudioAttributes.DEFAULT, null)
      val bitstream = listOf(
        C.ENCODING_AC3, C.ENCODING_E_AC3, C.ENCODING_E_AC3_JOC, C.ENCODING_DTS, C.ENCODING_DTS_HD, C.ENCODING_DOLBY_TRUEHD,
      ).any { capabilities.supportsEncoding(it) }
      return SyncRenderersFactory(context, sync)
        .forceEnableMediaCodecAsynchronousQueueing()
        .setEnableDecoderFallback(true)
        .setExtensionRendererMode(
          if (bitstream) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER,
        )
    }
  }
}

/** Counts frames from the times the renderer shows them at. */
internal class FrameRateMeter {
  private val gaps = ArrayDeque<Long>()
  private var last = C.TIME_UNSET

  /** Frames a second, once enough have shown. */
  @Volatile var rate: Double? = null
    private set

  @Synchronized fun add(presentationTimeUs: Long) {
    val gap = presentationTimeUs - last
    if (last != C.TIME_UNSET && gap in 1..200_000) gaps.addLast(gap)
    last = presentationTimeUs
    if (gaps.size < SAMPLE) return
    // the middle gap, since a dropped frame doubles one.
    val measured = 1_000_000.0 / gaps.sorted()[SAMPLE / 2]
    // some channels stamp their frames a little unevenly, which made 60 frames read as 59.
    val found = STANDARD.minBy { Math.abs(it - measured) }.takeIf { Math.abs(it - measured) < it * 0.03 } ?: measured
    gaps.clear()
    // a change of one frame is the clock's rounding, and would make the badge flicker.
    if (rate.let { it == null || Math.abs(it - found) > 1.5 }) rate = found
  }

  @Synchronized fun reset() {
    gaps.clear()
    last = C.TIME_UNSET
    rate = null
  }

  private companion object {
    const val SAMPLE = 25
    val STANDARD = listOf(24.0, 25.0, 30.0, 50.0, 60.0)
  }
}

/** [DefaultRenderersFactory] with the subtitle and audio delay hooks. */
@OptIn(UnstableApi::class)
private class SyncRenderersFactory(
  context: Context,
  private val sync: PlayerSyncOffsets,
) : DefaultRenderersFactory(context) {
  override fun createRenderers(
    eventHandler: Handler,
    videoRendererEventListener: VideoRendererEventListener,
    audioRendererEventListener: AudioRendererEventListener,
    textRendererOutput: TextOutput,
    metadataRendererOutput: MetadataOutput,
  ): Array<Renderer> {
    val renderers = super.createRenderers(
      eventHandler, videoRendererEventListener, audioRendererEventListener, textRendererOutput, metadataRendererOutput,
    )
    sync.mediaRenderers = renderers.filter { it.trackType == C.TRACK_TYPE_VIDEO || it.trackType == C.TRACK_TYPE_AUDIO }
    return renderers
  }

  override fun buildTextRenderers(
    context: Context,
    output: TextOutput,
    outputLooper: Looper,
    extensionRendererMode: Int,
    out: ArrayList<Renderer>,
  ) {
    val start = out.size
    super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
    for (index in start until out.size) out[index] = DelayedTextRenderer(out[index], sync)
  }

  // the default sink, as DefaultRenderersFactory builds it, plus the delay.
  override fun buildAudioSink(
    context: Context,
    enableFloatOutput: Boolean,
    enableAudioOutputPlaybackParameters: Boolean,
  ): AudioSink = DefaultAudioSink.Builder(context)
    .setEnableFloatOutput(enableFloatOutput)
    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParameters)
    .setAudioProcessors(arrayOf(sync.audio))
    .build()
}

/**
 * How many bytes of media the player may buffer ahead. ExoPlayer holds them
 * in 64 KB byte arrays on the java heap, and its default of 131 MB is more
 * than a 192 MB heap can take next to the app's own memory.
 */
internal object PlayerBufferBudget {
  private const val MIN_BYTES = 16 shl 20

  /**
   * 40% of the heap limit, from 16 MB up to ExoPlayer's own default, so a
   * large heap buffers as before and only a small one gets less.
   */
  fun targetBytes(maxHeapBytes: Long): Int =
    (maxHeapBytes * 2 / 5).coerceIn(MIN_BYTES.toLong(), DefaultLoadControl.DEFAULT_VIDEO_BUFFER_SIZE.toLong()).toInt()
}
