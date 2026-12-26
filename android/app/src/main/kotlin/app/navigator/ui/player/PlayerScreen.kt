package app.navigator.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.SecondarySubtitlePlacement
import app.navigator.core.SkipSegment
import app.navigator.core.player.PlayerChapter
import app.navigator.core.player.PlayerLayoutMetrics
import app.navigator.core.player.PlayerTimelineMath
import app.navigator.core.player.PlayerVideoFit
import app.navigator.platform.LocalHaptics
import app.navigator.player.AppPlayerEnvironment
import app.navigator.player.ExoPlayerEngine
import app.navigator.player.MediaMetadataOriginSession
import app.navigator.player.PlayerDrawer
import app.navigator.player.PlayerEnvironment
import app.navigator.player.PlayerEvent
import app.navigator.player.PlayerModel
import app.navigator.player.PlayerRun
import app.navigator.player.PlayerSessionBridge
import app.navigator.player.PlayerThumbnail
import app.navigator.player.PlayerUiState
import app.navigator.player.PreparedEpisode
import app.navigator.player.upNextLine
import app.navigator.ui.navigation.PlaybackRequest
import app.navigator.ui.player.components.LocalPlayerBackdrop
import app.navigator.ui.player.components.PlayerAdjustKind
import app.navigator.ui.player.components.PlayerBackdrop
import app.navigator.ui.player.components.PlayerBackdropCopier
import app.navigator.ui.player.components.PlayerChaptersPanel
import app.navigator.ui.player.components.PlayerChrome
import app.navigator.ui.player.components.PlayerChromeActions
import app.navigator.ui.player.components.PlayerChromeButton
import app.navigator.ui.player.components.PlayerDrawer
import app.navigator.ui.player.components.PlayerErrorView
import app.navigator.ui.player.components.PlayerFlag
import app.navigator.ui.player.components.PlayerGestureLayer
import app.navigator.ui.player.components.PlayerIcon
import app.navigator.ui.player.components.PlayerIconView
import app.navigator.ui.player.components.PlayerLoadingView
import app.navigator.ui.player.components.PlayerMotion
import app.navigator.ui.player.components.PlayerQualityPicker
import app.navigator.ui.player.components.PlayerScrubPreviewFrame
import app.navigator.ui.player.components.PlayerSeekFeedback
import app.navigator.ui.player.components.PlayerSkipPill
import app.navigator.ui.player.components.PlayerSyncKind
import app.navigator.ui.player.components.PlayerTracksPanel
import app.navigator.ui.player.components.PlayerUpNextCard
import app.navigator.ui.player.components.PlayerUpNextState
import app.navigator.ui.player.components.isHdrVideo
import app.navigator.ui.player.components.playerAnchored
import app.navigator.ui.player.components.rememberPlayerBackdrop
import app.navigator.ui.player.components.rememberPlayerLayoutMetrics
import app.navigator.ui.player.components.skipLabel
import app.navigator.ui.settings.label
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import java.time.Instant
import kotlinx.coroutines.delay

/**
 * The full-screen player, ported from `PlayerScreen.swift`. `RootView`
 * presents it over the app for any `PlaybackRequest`; it fades in, turns a
 * phone to landscape, hides both system bars, and puts everything back on
 * close.
 *
 * It owns one stay ([PlayerRun]) and the current [PlayerModel]. Moving to
 * the next episode swaps the model in place: the screen, orientation and
 * picture in picture stay.
 *
 * The chrome is the stateless set in `ui/player/components`, fed from
 * `PlayerModel.state` through `PlayerChromeBinding` and reporting back to
 * the model's actions. The model alone owns chrome visibility and auto-hide.
 */
@Composable
fun PlayerScreen(request: PlaybackRequest, onDismiss: () -> Unit) {
  val container = LocalAppContainer.current
  val context = LocalContext.current
  val activity = remember(context) { context.findActivity() }
  val environment = remember(container) { AppPlayerEnvironment(context, container) }
  val run = remember(request.id) { PlayerRun(environment.stillWatchingPreset) }
  var owner by remember(request.id) { mutableStateOf(PlayerModelOwner(request, environment, run, prepared = null)) }
  var generation by remember(request.id) { mutableIntStateOf(0) }
  val model = owner.model
  val fade = remember { Animatable(0f) }
  val reduceMotion = NavigatorTheme.reduceMotion

  // RootView keeps a closed player for the 200ms that the page takes to fade in over it.
  var closing by remember { mutableStateOf(false) }
  fun close() {
    if (closing) return
    closing = true
    model.close()
    onDismiss()
  }

  // wiring is redone for every model, so a late callback from a swapped model is ignored.
  DisposableEffect(owner) {
    val current = owner
    current.model.onStop = { close() }
    current.model.onAdvance = advance@{ old, next ->
      if (old !== owner.model) return@advance
      old.close(advancing = true)
      val nextRequest = PlaybackRequest(item = next.item, mediaSourceID = next.mediaSourceID)
      val replaced = owner
      owner = PlayerModelOwner(nextRequest, environment, run, prepared = next)
      generation += 1
      replaced.clear()
    }
    onDispose { }
  }
  DisposableEffect(request.id) {
    onDispose { owner.clear() }
  }

  LaunchedEffect(owner) {
    if (generation == 0) {
      // start once the fade has finished; the loading view covers the wait.
      fade.animateTo(1f, Motion.systemEaseOut(if (reduceMotion) 0 else 250))
    }
    owner.model.start()
  }

  PlayerWindowEffects(activity, closing)

  val state by model.state.collectAsStateWithLifecycle()
  val engine by model.engine.collectAsStateWithLifecycle()
  val player = (engine as? ExoPlayerEngine)?.player
  // brightness and volume swipes; the brightness override goes back when the player leaves.
  val adjustments = rememberPlayerAdjustments(activity, player)

  // the system media controls follow the player on screen, across episodes.
  DisposableEffect(player) {
    if (player != null) PlayerSessionBridge.attach(context, player)
    onDispose { }
  }
  DisposableEffect(closing) {
    onDispose { PlayerSessionBridge.player?.let(PlayerSessionBridge::detach) }
  }

  // keep the screen on while the movie plays, and only then.
  val view = LocalView.current
  DisposableEffect(state.keepScreenOn) {
    view.keepScreenOn = state.keepScreenOn
    onDispose { view.keepScreenOn = false }
  }

  // a video in the background pauses; picture in picture keeps the activity started.
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(lifecycle, model) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_STOP) model.pause()
    }
    lifecycle.addObserver(observer)
    onDispose { lifecycle.removeObserver(observer) }
  }

  val videoSize = rememberVideoSize(player)
  val pictureInPicture = rememberPlayerPictureInPicture(
    activity = activity as? ComponentActivity,
    isPlaying = state.isPlaying,
    videoWidth = videoSize.width,
    videoHeight = videoSize.height,
    onPlay = model::play,
    onPause = model::pause,
  )

  // off once it closes, so a second back reaches the page.
  BackHandler(enabled = !closing) {
    when {
      state.speedMenuOpen -> model.setSpeedMenuOpen(false)
      state.drawer != null -> model.closeDrawer()
      state.upNextVisible -> model.dismissUpNext()
      else -> close()
    }
  }

  val haptics = LocalHaptics.current
  var announcement by remember { mutableStateOf("") }
  val skipped = skippedLabels()
  val skipNames = SkipSegment.Kind.entries.associateWith { skipLabel(it) }
  val upNextFormat = stringResource(R.string.player_up_next_named)
  val availableFormat = stringResource(R.string.player_skip_available)
  val stillWatching = stringResource(R.string.player_still_watching)
  LaunchedEffect(model) {
    model.events.collect { event ->
      when (event) {
        PlayerEvent.SelectionHaptic -> haptics.play(HapticFeedback.selection)
        is PlayerEvent.Haptic -> haptics.play(event.feedback)
        is PlayerEvent.SegmentSkipped -> announcement = skipped.getValue(event.kind)
        is PlayerEvent.SkipAvailable -> announcement = availableFormat.format(skipNames.getValue(event.kind))
        is PlayerEvent.UpNext -> announcement = upNextFormat.format(event.item.upNextLine)
        PlayerEvent.StillWatchingPrompt -> announcement = stillWatching
      }
    }
  }
  LaunchedEffect(announcement) {
    // clear it so the same words can be announced again.
    if (announcement.isNotEmpty()) {
      delay(1500)
      announcement = ""
    }
  }

  // the controls and menus blur a small live copy of the video; copy only while one of them shows.
  val backdrop = rememberPlayerBackdrop()
  val glassVisible = !pictureInPicture.active && (
    state.controlsVisible || state.scrubbing || state.drawer != null || state.speedMenuOpen ||
      state.upNextVisible || state.skipPillVisible || state.seekFeedback != null ||
      state.speedBoost || state.isBuffering || adjustments.kind != null
    )
  PlayerBackdropCopier(backdrop, engine, active = glassVisible, covered = state.loading || state.failed)

  CompositionLocalProvider(LocalPlayerBackdrop provides backdrop) {
    BoxWithConstraints(
      Modifier
        .fillMaxSize()
        .alpha(fade.value)
        .background(Color.Black)
        .testTag("player"),
    ) {
      val layout = rememberPlayerLayoutMetrics(maxWidth, maxHeight)
      val live = state.firstFrame && !state.failed
      PlayerVideoSurface(
        player = player,
        backdrop = backdrop,
        fit = state.videoFit,
        layout = layout,
        raiseSubtitles = state.controlsVisible && live && !pictureInPicture.active,
      )
      val subtitles: @Composable () -> Unit = {
        PlayerSubtitleLayer(player, layout, raised = state.controlsVisible && live && !pictureInPicture.active, secondaryText = state.secondarySubtitleText)
      }
      if (pictureInPicture.active) {
        subtitles()
      } else {
        val videoAspect = if (videoSize.width > 0 && videoSize.height > 0) {
          (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height
        } else {
          16f / 9f
        }
        PlayerOverlay(
          state = state,
          model = model,
          layout = layout,
          width = maxWidth,
          height = maxHeight,
          videoAspect = videoAspect,
          pictureInPicture = pictureInPicture,
          adjustments = adjustments,
          subtitles = subtitles,
          onClose = ::close,
        )
      }
      // one stable polite region for the model's announcements, as `AccessibilityNotification.Announcement`.
      Box(
        Modifier.semantics {
          liveRegion = LiveRegionMode.Polite
          contentDescription = announcement
        },
      )
    }
  }
}

/**
 * Everything over the video, in the Swift stage order: the gesture layer,
 * seek feedback, the error, the loading artwork, the chrome, the skip pill
 * and Up Next card, then the drawer. Each piece maps the model's state
 * through `PlayerChromeBinding` and reports back to the model's actions.
 */
@Composable
private fun BoxScope.PlayerOverlay(
  state: PlayerUiState,
  model: PlayerModel,
  layout: PlayerLayoutMetrics,
  width: Dp,
  height: Dp,
  videoAspect: Float,
  pictureInPicture: PlayerPictureInPictureState,
  adjustments: PlayerAdjustments,
  subtitles: @Composable () -> Unit,
  onClose: () -> Unit,
) {
  val live = state.firstFrame && !state.failed
  // a new episode keeps the screen but brings its own names and artwork.
  val metadata = remember(model) { model.title.toMetadata() }
  val chapters = remember(state.chapters) { state.timelineChapters() }
  val density = LocalDensity.current
  // match native keyframe decode width to the preview's actual pixel width, capped at 640px.
  val previewWidthPx = remember(width, height, layout.horizontalInset, videoAspect, density.density) {
    val trackWidthDp = (width.value.toDouble() - layout.horizontalInset * 2.0).coerceAtLeast(0.0)
    val previewDp = PlayerTimelineMath.scrubPreviewSize(
      trackWidth = trackWidthDp,
      windowHeight = height.value.toDouble(),
      frameWidth = videoAspect.toDouble(),
      frameHeight = 1.0,
    ).width
    MediaMetadataOriginSession.decodeWidthPx(previewDp, density.density)
  }
  LaunchedEffect(model, previewWidthPx) {
    model.setPreviewDecodeWidth(previewWidthPx)
  }
  var cardSize by remember(model) { mutableStateOf(IntSize.Zero) }
  val cardWidth = with(density) { cardSize.width.toDp().value.toDouble() }
  val cardHeight = with(density) { cardSize.height.toDp().value.toDouble() }
  val coversTransport = state.upNextVisible &&
    PlayerContinuationPlacement.coversTransport(layout, width.value.toDouble(), height.value.toDouble(), cardWidth, cardHeight)
  // a stable reader, so a swipe redraws only the status pill.
  val adjustLevel = remember(adjustments) { { adjustments.current } }
  val haptics = LocalHaptics.current
  val actions = remember(model) {
    PlayerChromeActions(
      onClose = onClose,
      onTogglePlay = model::togglePlay,
      onSeekBy = model::seekBy,
      onScrubBegin = model::beginScrub,
      onScrub = model::scrub,
      onScrubEnd = model::endScrub,
      onToggleTimeDisplay = model::toggleTimeDisplay,
      onPlayNext = model::playNext,
      onToggleDrawer = { model.toggleDrawer(it.toDrawer()) },
      onCycleFraming = model::cycleVideoFit,
      onSelectSpeed = model::setSpeed,
      onSpeedMenuOpenChange = model::setSpeedMenuOpen,
      onShowChrome = model::showChrome,
    )
  }

  if (live) {
    // the model owns taps, double taps and the 2x hold; it also owns auto-hide.
    // vertical swipes change brightness (leading half) and volume (trailing half).
    PlayerGestureLayer(
      onTap = model::surfaceTap,
      onDoubleTap = { x, w -> model.surfaceDoubleTap(x.toDouble(), w.toDouble()) },
      holdEnabled = state.canChangeSpeed,
      onHoldBegan = model::beginSpeedBoost,
      onHoldEnded = model::endSpeedBoost,
      onSwipeStart = { zone -> adjustments.begin(PlayerAdjustKind.of(zone)) },
      // one firm tap when the level hits 0 or 100%; none while it moves,
      // since the pill already tracks the finger.
      onSwipe = { _, travel -> if (adjustments.update(travel)) haptics.play(HapticFeedback.endStop) },
      onSwipeEnd = { adjustments.end() },
    )
    PlayerSeekFeedback(feedback = state.seekFeedback?.toState(), layout = layout)
  }

  // once per failure, as the error view appears; a retry that fails again plays it again.
  LaunchedEffect(state.failed) { if (state.failed) haptics.play(HapticFeedback.failure) }
  if (state.failed) {
    PlayerErrorView(onRetry = model::retry, horizontalInset = layout.horizontalInset.dp)
  }

  key(model) {
    PlayerLoadingView(metadata = metadata, active = state.loading)
  }

  PlayerChrome(
    state = state.chromeState(metadata, upNextCoversTransport = coversTransport),
    timeline = state.timelineState(chapters),
    actions = actions,
    layout = layout,
    speedMenuOpen = state.speedMenuOpen,
    windowHeight = height,
    previewAspect = videoAspect,
    scrubPreview = {
      val preview by model.scrubPreview.collectAsStateWithLifecycle()
      // keep the last frame visible while the preview box fades out on release.
      val lastFrame = remember { arrayOfNulls<PlayerThumbnail>(1) }
      if (state.scrubbing) lastFrame[0] = preview.image
      val frame = if (state.scrubbing) preview.image else lastFrame[0]
      PlayerScrubPreviewFrame(
        image = frame?.image,
        loading = state.scrubbing && preview.loading,
      )
    },
    adjustLevel = adjustLevel,
    subtitles = subtitles,
    topTrailing = if (live && pictureInPicture.available) {
      {
        PlayerChromeButton(
          contentDescription = stringResource(R.string.player_pip),
          onClick = pictureInPicture.enter,
          size = layout.chromeButtonSize.dp,
          visible = state.secondaryVisible,
          onWake = model::showChrome,
        ) {
          PlayerIconView(PlayerIcon.pip, size = layout.chromeIconSize.dp)
        }
      }
    } else {
      null
    },
  )

  if (live) {
    val anchor = layout.skipAnchor
    // hidden from talkback while a drawer holds focus, as the swift continuation.
    Box(Modifier.matchParentSize().then(if (state.drawer != null) Modifier.clearAndSetSemantics { } else Modifier)) {
      state.skipPromptState()?.let { prompt ->
        PlayerSkipPill(
          prompt = prompt,
          visible = state.skipPillVisible,
          anchor = anchor,
          onClick = model::activateSkipPrompt,
          onWake = model::showChrome,
          modifier = Modifier
            .align(Alignment.BottomEnd)
            .playerAnchored(trailing = anchor.trailing.dp, centerFromBottom = anchor.centerFromBottom.dp),
        )
      }
      val received = remember(state.countdown, state.countdownRemaining) { Instant.now() }
      val stills = remember(state.nextEpisode) { state.nextEpisode?.let(model::stillSources).orEmpty() }
      val upNext = state.upNextState(stills, received)
      PlayerUpNextVisibility(
        visible = state.upNextVisible && upNext != null,
        modifier = Modifier
          .align(Alignment.BottomEnd)
          .playerAnchored(
            trailing = anchor.trailing.dp,
            centerFromBottom = PlayerContinuationPlacement.upNextCenter(layout, cardHeight).dp,
          ),
      ) { opacity ->
        // the last shown card stays drawn while it fades out. a dismissed card has no countdown, which would
        // turn "Up next" into "Play next" and drop the ring on its way out.
        val kept = remember { arrayOfNulls<PlayerUpNextState>(1) }
        if (state.upNextVisible && upNext != null) kept[0] = upNext
        kept[0]?.let { card ->
          PlayerUpNextCard(
            state = card,
            tablet = layout.tablet,
            availableWidth = width - (anchor.trailing * 2).dp,
            onPlayNext = model::playNext,
            onDismiss = model::dismissUpNext,
            onStop = model::stopWatching,
            modifier = Modifier.onSizeChanged { cardSize = it },
            opacity = opacity,
          )
        }
      }
    }
  }

  val panel = state.drawer
  if (live && panel != null) {
    key(panel) {
      PlayerOpenDrawer(panel = panel, state = state, model = model, layout = layout, chapters = chapters)
    }
  }
}

/**
 * The Up Next card's entrance: a fade with a 0.98 scale from its trailing edge, a fade alone with reduce motion.
 * [content] gets the fade as a value and applies it itself, because the card's shadow fades apart from the card.
 */
@Composable
private fun PlayerUpNextVisibility(visible: Boolean, modifier: Modifier, content: @Composable (opacity: () -> Float) -> Unit) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val origin = TransformOrigin(1f, 0.5f)
  AnimatedVisibility(
    visible = visible,
    modifier = modifier,
    enter = if (reduceMotion) EnterTransition.None else scaleIn(PlayerMotion.ease(240), initialScale = 0.98f, transformOrigin = origin),
    exit = if (reduceMotion) ExitTransition.None else scaleOut(PlayerMotion.ease(160), targetScale = 0.98f, transformOrigin = origin),
  ) {
    // part of this transition, so the card stays until it has faded out.
    val opacity = transition.animateFloat({ PlayerMotion.ease(if (targetState == EnterExitState.Visible) 240 else 160) }, label = "up next") { state ->
      if (state == EnterExitState.Visible) 1f else 0f
    }
    content { opacity.value }
  }
}

/** The open drawer: Audio & subtitles (with the quality picker and timing when the engine allows), or Chapters. */
@Composable
private fun PlayerOpenDrawer(
  panel: PlayerDrawer,
  state: PlayerUiState,
  model: PlayerModel,
  layout: PlayerLayoutMetrics,
  chapters: List<PlayerChapter>,
) {
  val resources = LocalContext.current.resources
  val title = stringResource(if (panel == PlayerDrawer.tracks) R.string.player_tracks else R.string.player_chapters)
  PlayerDrawer(title = title, layout = layout, onDismiss = model::closeDrawer) {
    when (panel) {
      PlayerDrawer.tracks -> PlayerTracksPanel(
        state = state.tracksState(),
        onSelectAudio = model::selectAudio,
        onSelectSubtitle = model::selectSubtitle,
        onSelectSecondarySubtitle = model::selectSecondarySubtitle,
        onTimingStep = { kind, direction, large ->
          // read the latest offsets: a held button repeats faster than this lambda is rebuilt.
          val value = model.state.value.steppedDelay(kind, direction, large)
          when (kind) {
            PlayerSyncKind.subtitles -> model.setSubtitleDelay(value)
            PlayerSyncKind.audio -> model.setAudioDelay(value)
          }
        },
        onTimingReset = {
          val current = model.state.value
          if (current.supportsSubtitleDelay) model.setSubtitleDelay(0.0)
          if (current.supportsAudioDelay) model.setAudioDelay(0.0)
        },
        flagImage = { region -> PlayerFlag(region) },
        videoSection = if (state.canChangeStreamingQuality) {
          {
            PlayerQualityPicker(
              quality = state.streamingQuality,
              label = { it.label(resources) },
              onSelect = model::selectStreamingQuality,
            )
          }
        } else {
          null
        },
      )
      PlayerDrawer.chapters -> {
        val images by model.chapterImages.collectAsStateWithLifecycle()
        val frames = remember(images) { images.mapNotNull { (time, frame) -> frame.image?.let { time to it } }.toMap() }
        PlayerChaptersPanel(
          chapters = chapters,
          activeIndex = state.activeChapterIndex(chapters),
          drawerWidth = layout.drawerWidth,
          onSelect = { chapter ->
            state.chapters.getOrNull(chapters.indexOf(chapter))?.let(model::selectChapter)
          },
          frames = frames,
        )
      }
    }
  }
}

/** Keeps one model in its own store, so clearing it calls `onCleared` and closes playback. */
private class PlayerModelOwner(
  request: PlaybackRequest,
  environment: PlayerEnvironment,
  run: PlayerRun,
  prepared: PreparedEpisode?,
) {
  private val store = ViewModelStore()
  val model: PlayerModel = ViewModelProvider.create(
    store,
    viewModelFactory { initializer { PlayerModel(request, environment, run, prepared) } },
  )[PlayerModel::class]

  fun clear() = store.clear()
}

/**
 * Landscape on phones, both system bars hidden, and a black window behind
 * the fade. Restores the app's rules as soon as the player is [closing], so
 * the page is already in its place while it fades in. Tablets keep every
 * orientation, as the Swift `PlayerOrientation` does.
 */
@Composable
internal fun PlayerWindowEffects(activity: Activity?, closing: Boolean) {
  val view = LocalView.current
  DisposableEffect(activity, closing) {
    if (closing) return@DisposableEffect onDispose { }
    val window = activity?.window
    // parity: player.orientation
    val previousOrientation = activity?.requestedOrientation
    if (activity != null && turnsForPlayer(activity.resources.configuration)) {
      activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    val controller = window?.let { WindowCompat.getInsetsController(it, view) }
    controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    controller?.hide(WindowInsetsCompat.Type.systemBars())
    onDispose {
      controller?.show(WindowInsetsCompat.Type.systemBars())
      if (activity != null && previousOrientation != null) activity.requestedOrientation = previousOrientation
    }
  }
}

/** Phones turn to landscape for the player, and back when it closes. */
internal fun turnsForPlayer(configuration: Configuration): Boolean =
  configuration.smallestScreenWidthDp < TABLET_SMALLEST_WIDTH_DP

private const val TABLET_SMALLEST_WIDTH_DP = 600

/** The picture's coded size, for the picture in picture window's shape. */
@Composable
internal fun rememberVideoSize(player: Player?): VideoSize {
  var size by remember(player) { mutableStateOf(player?.videoSize ?: VideoSize.UNKNOWN) }
  DisposableEffect(player) {
    val listener = object : Player.Listener {
      override fun onVideoSizeChanged(videoSize: VideoSize) {
        size = videoSize
      }
    }
    player?.addListener(listener)
    onDispose { player?.removeListener(listener) }
  }
  return size
}

// parity: player.video-fit
/** The video surface keeps Media3's picture subtitles aligned with the video. */
@OptIn(UnstableApi::class)
@Composable
internal fun BoxWithConstraintsScope.PlayerVideoSurface(
  player: Player?,
  backdrop: PlayerBackdrop,
  fit: PlayerVideoFit,
  layout: PlayerLayoutMetrics,
  raiseSubtitles: Boolean,
  /** Holds the last picture while the player opens a stream again, in place of black. */
  keepsPicture: Boolean = false,
  /** Off while the engine only listens for captions the viewer did not ask for. */
  showsSubtitles: Boolean = true,
) {
  val bottomFraction = subtitleBottomFraction(layout, maxHeight.value.toDouble(), raiseSubtitles)
  DisposableEffect(player, backdrop) {
    // hdr frames copy dim; the backdrop lifts them (see PlayerBackdrop.hdr).
    val listener = object : Player.Listener {
      override fun onTracksChanged(tracks: Tracks) {
        backdrop.hdr = isHdrVideo(tracks)
      }
    }
    backdrop.hdr = player?.let { isHdrVideo(it.currentTracks) } ?: false
    player?.addListener(listener)
    onDispose { player?.removeListener(listener) }
  }
  AndroidView(
    factory = { context ->
      PlayerView(context).apply {
        useController = false
        setShutterBackgroundColor(AndroidColor.BLACK)
        setKeepContentOnPlayerReset(keepsPicture)
        subtitleView?.setApplyEmbeddedStyles(false)
        // the chrome owns every touch; the view only draws.
        isClickable = false
        isFocusable = false
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
      }
    },
    update = { view ->
      if (view.player !== player) view.player = player
      // the glass copies this surface; media3 keeps one surface view per player view.
      backdrop.attach(view.videoSurfaceView as? SurfaceView)
      view.resizeMode = when (fit) {
        PlayerVideoFit.fit -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        PlayerVideoFit.fill -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        PlayerVideoFit.stretch -> AspectRatioFrameLayout.RESIZE_MODE_FILL
      }
      view.subtitleView?.apply {
        setStyle(HiddenNativeText)
        setBottomPaddingFraction(bottomFraction)
        visibility = if (showsSubtitles) android.view.View.VISIBLE else android.view.View.GONE
      }
    },
    onRelease = {
      backdrop.attach(null)
      it.player = null
    },
    modifier = Modifier.fillMaxSize(),
  )
}

/**
 * The text subtitles, a layer of their own so they sit over the scrim and
 * under the controls. The scrim darkens the picture, not the words.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun PlayerSubtitleLayer(
  player: Player?,
  layout: PlayerLayoutMetrics,
  raised: Boolean,
  secondaryText: String = "",
  showsSubtitles: Boolean = true,
  /** A channel's text goes where Navigator puts subtitles, not where the broadcaster did. */
  isLive: Boolean = false,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
  val settings = LocalAppContainer.current.appSettings
  val size by settings.subtitleSize.collectAsStateWithLifecycle()
  val placement by settings.secondarySubtitlePlacement.collectAsStateWithLifecycle()
  val secondarySize by settings.secondarySubtitleSize.collectAsStateWithLifecycle()
  val secondaryOpacity by settings.secondarySubtitleOpacity.collectAsStateWithLifecycle()
  val color by settings.subtitleColor.collectAsStateWithLifecycle()
  val outline by settings.subtitleOutline.collectAsStateWithLifecycle()
  val background by settings.subtitleBackground.collectAsStateWithLifecycle()
  val fontSize = layout.subtitleFontSize.dp * size.scale.toFloat()
  // the words glide clear of the controls, as in swift.
  val bottom by animateDpAsState(
    maxHeight * subtitleBottomFraction(layout, maxHeight.value.toDouble(), raised),
    if (NavigatorTheme.reduceMotion) snap() else PlayerMotion.ease(PlayerMotion.chromeIn),
    label = "subtitle lift",
  )
  val safeTextWidth = (maxWidth - layout.horizontalInset.dp * 2).coerceAtLeast(0.dp)
  val textWidth = minOf(maxWidth * 0.9f, safeTextWidth)
  val secondaryFontSize = layout.subtitleFontSize.dp * secondarySize.scale.toFloat()
  val secondaryLine: @Composable (Modifier) -> Unit = { lineModifier ->
    PlayerSecondarySubtitle(
      text = secondaryText,
      fontSize = secondaryFontSize,
      opacityPercent = secondaryOpacity,
      color = color,
      outline = outline,
      background = background,
      maxTextWidth = textWidth,
      modifier = lineModifier,
    )
  }
  val above = placement == SecondarySubtitlePlacement.above
  if (showsSubtitles) {
    PlayerTextSubtitles(
      player = player,
      fontSize = fontSize,
      color = color,
      outline = outline,
      background = background,
      maxTextWidth = textWidth,
      modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottom),
      above = if (above && secondaryText.isNotEmpty()) {
        { secondaryLine(Modifier.padding(bottom = SecondarySubtitleGap)) }
      } else {
        null
      },
      isLive = isLive,
    )
  }
  if (!above) {
    // the top of the picture, 8% down and clear of a camera cutout.
    val topInset = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    secondaryLine(
      Modifier
        .align(Alignment.TopCenter)
        .padding(top = maxOf(maxHeight * 0.08f, topInset + SecondarySubtitleGap)),
    )
  }
}

/** Air between the second subtitle and what it sits next to. */
private val SecondarySubtitleGap = 4.dp

// Media3 still draws bitmap cues on the original video bounds. Only its text is transparent.
@OptIn(UnstableApi::class)
private val HiddenNativeText = CaptionStyleCompat(
  AndroidColor.TRANSPARENT,
  AndroidColor.TRANSPARENT,
  AndroidColor.TRANSPARENT,
  CaptionStyleCompat.EDGE_TYPE_NONE,
  AndroidColor.TRANSPARENT,
  null,
)

// parity: player.subtitle-bitmap
/** The subtitle baseline or its raised position above the controls, as a share of the height. */
internal fun subtitleBottomFraction(layout: PlayerLayoutMetrics, height: Double, raised: Boolean): Float {
  if (height <= 0) return 0.08f
  val bottom = if (raised) layout.subtitleRaisedBottom else layout.subtitleBaseBottom
  return (bottom / height).toFloat().coerceIn(0f, 0.5f)
}

@Composable
private fun skippedLabels(): Map<SkipSegment.Kind, String> = mapOf(
  SkipSegment.Kind.intro to stringResource(R.string.player_skipped_intro),
  SkipSegment.Kind.recap to stringResource(R.string.player_skipped_recap),
  SkipSegment.Kind.credits to stringResource(R.string.player_skipped_credits),
  SkipSegment.Kind.preview to stringResource(R.string.player_skipped_preview),
  SkipSegment.Kind.commercial to stringResource(R.string.player_skipped_ad),
)

internal tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}
