package app.navigator.ui.player

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.LiveChannel
import app.navigator.core.PlaybackClient
import app.navigator.core.player.PlayerLayoutMetrics
import app.navigator.core.player.PlayerMetadata
import app.navigator.core.player.PlayerTimelineMath
import app.navigator.platform.LocalHaptics
import app.navigator.player.AppPlayerEnvironment
import app.navigator.player.ExoPlayerEngine
import app.navigator.player.JellyfinLivePlayerSource
import app.navigator.player.LivePlayerModel
import app.navigator.player.LivePlayerState
import app.navigator.player.LiveRequest
import app.navigator.player.PlayerSessionBridge
import app.navigator.ui.live.LiveChannelLogo
import app.navigator.ui.live.LiveLogoTiles
import app.navigator.ui.live.rememberLiveTime
import app.navigator.ui.player.components.LocalPlayerBackdrop
import app.navigator.ui.player.components.PlayerAdjustKind
import app.navigator.ui.player.components.PlayerBackdropCopier
import app.navigator.ui.player.components.PlayerChromeButton
import app.navigator.ui.player.components.PlayerChromePill
import app.navigator.ui.player.components.PlayerColors
import app.navigator.ui.player.components.PlayerDrawer
import app.navigator.ui.player.components.PlayerFlag
import app.navigator.ui.player.components.PlayerFraming
import app.navigator.ui.player.components.PlayerGestureLayer
import app.navigator.ui.player.components.PlayerIcon
import app.navigator.ui.player.components.PlayerIconView
import app.navigator.ui.player.components.PlayerLoadingView
import app.navigator.ui.player.components.PlayerMotion
import app.navigator.ui.player.components.PlayerScrim
import app.navigator.ui.player.components.PlayerSeekFeedback
import app.navigator.ui.player.components.PlayerStatusPill
import app.navigator.ui.player.components.PlayerStatusPillCompactPadding
import app.navigator.ui.player.components.PlayerStatusText
import app.navigator.ui.player.components.PlayerTimelineMetrics
import app.navigator.ui.player.components.PlayerTopBar
import app.navigator.ui.player.components.PlayerTracksPanel
import app.navigator.ui.player.components.PlayerTracksState
import app.navigator.ui.player.components.PlayerTransport
import app.navigator.ui.player.components.PlayerType
import app.navigator.ui.player.components.framingLabel
import app.navigator.ui.player.components.rememberPlayerBackdrop
import app.navigator.ui.player.components.rememberPlayerLayoutMetrics
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import kotlin.math.roundToInt

// parity: browse.live-tv
/**
 * The full-screen live player, ported from `LivePlayerScreen.swift`. It
 * looks and moves as the main player does, with what a channel needs in
 * place of a timeline: the program's own progress, channel up and down, and
 * the way back to live.
 */
@Composable
fun LivePlayerScreen(request: LiveRequest, onDismiss: () -> Unit) {
  val container = LocalAppContainer.current
  val context = LocalContext.current
  val activity = remember(context) { context.findActivity() }
  val scope = rememberCoroutineScope()
  val reduceMotion = NavigatorTheme.reduceMotion
  val model = remember(request) {
    val environment = AppPlayerEnvironment(context, container)
    val service = container.appModel.service.value
    LivePlayerModel(
      request = request,
      source = service?.let(::JellyfinLivePlayerSource),
      scope = scope,
      backgroundScope = environment.backgroundScope,
      makeEngine = { environment.makeEngine(PlaybackClient.aether) },
      uptime = environment::now,
      screenReaderRunning = { environment.screenReaderRunning },
      artwork = { LiveLogoTiles.shared?.artworkURL(it, service) },
      wantsSubtitles = container.appSettings.liveSubtitlesEnabled.value,
      onSubtitlesChange = container.appSettings::setLiveSubtitlesEnabled,
    )
  }
  DisposableEffect(model) { onDispose { model.close() } }
  fun close() {
    model.close()
    onDismiss()
  }

  val fade = remember { Animatable(0f) }
  LaunchedEffect(model) {
    // the engine starts after the fade, as in the main player: its set-up drops frames.
    fade.animateTo(1f, tween(if (reduceMotion) 0 else 250))
    model.start()
  }

  PlayerWindowEffects(activity)
  val state by model.state.collectAsStateWithLifecycle()
  val engine by model.engine.collectAsStateWithLifecycle()
  val player = (engine as? ExoPlayerEngine)?.player
  val adjustments = rememberPlayerAdjustments(activity, player)

  DisposableEffect(player) {
    if (player != null) PlayerSessionBridge.attach(context, player)
    onDispose { PlayerSessionBridge.player?.let(PlayerSessionBridge::detach) }
  }

  // on while the channel plays or loads; a paused or broken one lets the screen sleep.
  val view = LocalView.current
  val keepsScreenOn = !state.failed && (state.isPlaying || !state.firstFrame || state.reconnecting)
  DisposableEffect(keepsScreenOn) {
    view.keepScreenOn = keepsScreenOn
    onDispose { view.keepScreenOn = false }
  }

  // a channel in the background pauses; picture in picture keeps the activity started.
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(lifecycle, model) {
    val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) model.play(false) }
    lifecycle.addObserver(observer)
    onDispose { lifecycle.removeObserver(observer) }
  }

  val videoSize = rememberVideoSize(player)
  val pictureInPicture = rememberPlayerPictureInPicture(
    activity = activity as? ComponentActivity,
    isPlaying = state.isPlaying,
    videoWidth = videoSize.width,
    videoHeight = videoSize.height,
    onPlay = { model.play(true) },
    onPause = { model.play(false) },
  )
  BackHandler { close() }

  val haptics = LocalHaptics.current
  LaunchedEffect(model) { model.haptics.collect(haptics::play) }
  LaunchedEffect(state.failed) { if (state.failed) haptics.play(HapticFeedback.failure) }

  // the controls blur a small live copy of the video; copy only while one of them shows.
  val backdrop = rememberPlayerBackdrop()
  PlayerBackdropCopier(
    backdrop,
    engine,
    active = !pictureInPicture.active &&
      (state.controlsVisible || state.seekFeedback != null || state.isBuffering || state.reconnecting || adjustments.kind != null),
    covered = !state.live,
  )

  CompositionLocalProvider(LocalPlayerBackdrop provides backdrop) {
    BoxWithConstraints(Modifier.fillMaxSize().alpha(fade.value).background(Color.Black).testTag("live-player")) {
      val layout = rememberPlayerLayoutMetrics(maxWidth, maxHeight)
      PlayerVideoSurface(
        player = player,
        backdrop = backdrop,
        fit = state.videoFit,
        layout = layout,
        raiseSubtitles = state.live && state.controlsVisible && !pictureInPicture.active,
        // the last picture stays while a broken channel reconnects.
        keepsPicture = true,
        showsSubtitles = state.selectedSubtitleTrackID != null,
      )
      val subtitles: @Composable () -> Unit = {
        PlayerSubtitleLayer(
          player,
          layout,
          raised = state.live && state.controlsVisible && !pictureInPicture.active,
          showsSubtitles = state.selectedSubtitleTrackID != null,
          isLive = true,
        )
      }
      if (pictureInPicture.active) subtitles() else LiveOverlay(state, model, layout, pictureInPicture, adjustments, subtitles, ::close)
    }
  }
}

@Composable
private fun BoxScope.LiveOverlay(
  state: LivePlayerState,
  model: LivePlayerModel,
  layout: PlayerLayoutMetrics,
  pictureInPicture: PlayerPictureInPictureState,
  adjustments: PlayerAdjustments,
  subtitles: @Composable () -> Unit,
  onClose: () -> Unit,
) {
  val haptics = LocalHaptics.current
  val reduceMotion = NavigatorTheme.reduceMotion
  val live = state.live
  if (live) {
    PlayerGestureLayer(
      onTap = model::surfaceTap,
      onDoubleTap = { x, width -> model.surfaceDoubleTap(x.toDouble(), width.toDouble()) },
      // no 2x: a channel has nothing ahead to speed into.
      holdEnabled = false,
      onSwipeStart = { zone -> adjustments.begin(PlayerAdjustKind.of(zone)) },
      onSwipe = { _, travel -> if (adjustments.update(travel)) haptics.play(HapticFeedback.endStop) },
      onSwipeEnd = { adjustments.end() },
    )
    val scrim by animateFloatAsState(
      if (state.controlsVisible) 1f else 0f,
      if (reduceMotion) snap() else PlayerMotion.ease(if (state.controlsVisible) PlayerMotion.chromeIn else PlayerMotion.chromeOut),
      label = "live scrim",
    )
    PlayerScrim { scrim }
    subtitles()
    PlayerTransport(
      isPlaying = state.isPlaying,
      ended = false,
      canSeek = state.canGoBack,
      canSeekForward = state.isBehind,
      visible = state.controlsVisible && !state.drawerOpen,
      layout = layout,
      onTogglePlay = model::togglePlay,
      onSeekBy = { model.seek(it) },
      onWake = model::showChrome,
      modifier = Modifier.align(Alignment.Center),
    )
    PlayerSeekFeedback(feedback = state.seekFeedback?.toState(), layout = layout)
  }

  if (state.failed) LiveError(state.channel, model.neighbor(1), layout, model)

  val service = LocalAppContainer.current.appModel.service.collectAsStateWithLifecycle().value
  // another channel brings its own logo.
  key(state.channel.id) {
    val metadata = remember { PlayerMetadata(title = state.channel.name, logo = LiveLogoTiles.shared?.artworkURL(state.channel, service)) }
    PlayerLoadingView(metadata = metadata, active = !live && !state.failed)
  }

  // a stable reader, so a swipe redraws only the status pill.
  val adjustLevel = remember(adjustments) { { adjustments.current } }
  PlayerTopBar(
    layout = layout,
    controlsVisible = state.controlsVisible,
    speedBoost = false,
    buffering = live && (state.reconnecting || state.isBuffering),
    bufferingLabel = stringResource(if (state.reconnecting) R.string.live_player_reconnecting else R.string.player_buffering),
    onClose = onClose,
    onWake = model::showChrome,
    adjustLevel = adjustLevel,
    trailing = if (live && pictureInPicture.available) {
      {
        PlayerChromeButton(
          contentDescription = stringResource(R.string.player_pip),
          onClick = pictureInPicture.enter,
          size = layout.chromeButtonSize.dp,
          visible = state.controlsVisible,
          onWake = model::showChrome,
        ) {
          PlayerIconView(PlayerIcon.pip, size = layout.chromeIconSize.dp)
        }
      }
    } else {
      null
    },
  )
  // stays through a channel change, so a viewer can keep moving through the list.
  if (!state.failed) LiveBottomBar(state, model, layout, Modifier.align(Alignment.BottomCenter))
  if (state.drawerOpen) LiveTracksDrawer(state, model, layout)
}

// parity: player.tracks
/** The main player's drawer with a channel's tracks. No timing: a channel's sound and words come together. */
@Composable
private fun LiveTracksDrawer(state: LivePlayerState, model: LivePlayerModel, layout: PlayerLayoutMetrics) {
  PlayerDrawer(title = stringResource(R.string.player_tracks), layout = layout, onDismiss = model::closeDrawer) {
    PlayerTracksPanel(
      state = PlayerTracksState(
        audio = state.audioTracks.map { it.toOption(it.id == state.selectedAudioTrackID) },
        subtitles = state.subtitleTracks.map { it.toOption(it.id == state.selectedSubtitleTrackID) },
        subtitlesOff = state.selectedSubtitleTrackID == null,
      ),
      onSelectAudio = model::selectAudio,
      onSelectSubtitle = model::selectSubtitle,
      onSelectSecondarySubtitle = {},
      onTimingStep = { _, _, _ -> },
      onTimingReset = {},
      flagImage = { PlayerFlag(it) },
      noSubtitles = stringResource(R.string.live_player_no_subtitles),
    )
  }
}

@Composable
private fun LiveBottomBar(state: LivePlayerState, model: LivePlayerModel, layout: PlayerLayoutMetrics, modifier: Modifier = Modifier) {
  val visible = state.controlsVisible
  val reduceMotion = NavigatorTheme.reduceMotion
  val shown by animateFloatAsState(
    if (visible) 1f else 0f,
    if (reduceMotion) snap() else PlayerMotion.ease(if (visible) PlayerMotion.secondaryIn else PlayerMotion.secondaryOut),
    label = "live identity",
  )
  Column(modifier.fillMaxWidth().padding(horizontal = layout.horizontalInset.dp).padding(bottom = layout.chromeBottomPadding.dp)) {
    if (layout.stackTitleAndTools) {
      LiveIdentity(state, layout, visible, { shown }, Modifier.fillMaxWidth())
      Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { LiveUtilities(state, model, layout, visible) }
    } else {
      Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LiveIdentity(state, layout, visible, { shown }, Modifier.weight(1f).padding(bottom = 6.dp))
        LiveUtilities(state, model, layout, visible)
      }
    }
    LiveProgress(state, Modifier.fillMaxWidth().height(44.dp).graphicsLayer { alpha = shown })
  }
}

/** The channel over the program, as an episode sits over its show. */
@Composable
private fun LiveIdentity(state: LivePlayerState, layout: PlayerLayoutMetrics, visible: Boolean, alpha: () -> Float, modifier: Modifier = Modifier) {
  val fade = Modifier.graphicsLayer { this.alpha = alpha() }
  val titleStyle = PlayerType.title(layout.titleFontSize.toFloat(), layout.titleLineHeight.toFloat())
  val text = rememberLiveIdentityMetrics(titleStyle)
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
    // the guide's tile, so the channel looks the same in both places.
    LiveChannelLogo(state.channel, text.tile, fade.alignBy { it.measuredHeight / 2 }, hasEdge = false)
    // centered on the letters and not on the title's line box, so both edges line up. a second title line moves the center down.
    Column(
      Modifier.alignBy { (it[LastBaseline] + text.descent) / 2 },
      verticalArrangement = Arrangement.spacedBy(IDENTITY_GAP),
    ) {
      val program = state.program
      // as tall as the quality pill from the start, or the text would move when the pill comes.
      Row(
        Modifier.heightIn(min = text.nameRow),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (program != null) {
          Text(
            state.channel.name,
            fade.weight(1f, fill = false).testTag("live-player-channel"),
            style = PlayerType.metadata,
            color = PlayerColors.metadata,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        val facts = state.videoFacts
        if (state.live && facts != null) {
          val spoken = stringResource(R.string.live_player_quality, facts.label.replace(" ·", ","))
          PlayerStatusPill(
            Modifier.clearAndSetSemantics { contentDescription = spoken }.testTag("live-player-quality"),
            visible = visible,
            compact = true,
          ) {
            Text(facts.label, style = PlayerType.speedBadge, color = Color.White, maxLines = 1)
          }
        }
      }
      Text(
        program?.name ?: state.channel.name,
        fade.semantics { heading() }.testTag("player-title"),
        style = titleStyle,
        color = Color.White,
        maxLines = layout.titleMaxLines,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

private val IDENTITY_GAP = 3.dp

/**
 * The size of the logo tile, from the text beside it: as tall as the space
 * from the top of the quality pill to the bottom of the title's letters.
 */
private class LiveIdentityMetrics(
  val tile: DpSize,
  /** The row of the channel name and the quality pill. */
  val nameRow: Dp,
  /** From the title's baseline to the bottom of its letters, in pixels. */
  val descent: Int,
)

@Composable
private fun rememberLiveIdentityMetrics(title: TextStyle): LiveIdentityMetrics {
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  return remember(measurer, density, title) {
    with(density) {
      val name = measurer.measure("H", PlayerType.metadata, maxLines = 1)
      val pill = measurer.measure("H", PlayerType.speedBadge, maxLines = 1).size.height + PlayerStatusPillCompactPadding.toPx() * 2
      val row = maxOf(name.size.height.toFloat(), pill)
      val descent = title.fontSize.toPx() * NavigatorFace.descent
      val height = row + IDENTITY_GAP.toPx() + measurer.measure("H", title, maxLines = 1).firstBaseline + descent
      // at the largest text sizes the title needs the width more than the logo does.
      val tile = height.toDp().coerceAtMost(64.dp)
      LiveIdentityMetrics(DpSize(tile * 1.5f, tile), row.toDp(), descent.roundToInt())
    }
  }
}

@Composable
private fun LiveUtilities(state: LivePlayerState, model: LivePlayerModel, layout: PlayerLayoutMetrics, visible: Boolean) {
  val size = layout.chromeButtonSize.dp
  val icon = layout.chromeIconSize.dp
  Row(verticalAlignment = Alignment.CenterVertically) {
    if (state.live && state.isBehind) {
      PlayerChromePill(
        contentDescription = stringResource(R.string.live_player_go_live),
        onClick = model::goLive,
        height = size,
        visible = visible,
        onWake = model::showChrome,
        modifier = Modifier.testTag("live-player-go-live"),
      ) {
        PlayerStatusText(stringResource(R.string.live_player_go_live), Modifier.clearAndSetSemantics { })
      }
    }
    if (model.lineup.size > 1) {
      val previous = remember(state.channel) { model.neighbor(-1) }
      val next = remember(state.channel) { model.neighbor(1) }
      PlayerChromeButton(
        contentDescription = previous?.let { stringResource(R.string.live_player_previous, it.name) } ?: stringResource(R.string.live_player_previous_none),
        onClick = { previous?.let(model::tune) },
        size = size,
        visible = visible,
        enabled = previous != null,
        onWake = model::showChrome,
        modifier = Modifier.testTag("live-player-previous"),
      ) {
        // lucide draws skip-back as the mirror of skip-forward.
        PlayerIconView(PlayerIcon.skipForward, Modifier.graphicsLayer { scaleX = -1f }, size = icon)
      }
      PlayerChromeButton(
        contentDescription = next?.let { stringResource(R.string.live_player_next, it.name) } ?: stringResource(R.string.live_player_next_none),
        onClick = { next?.let(model::tune) },
        size = size,
        visible = visible,
        enabled = next != null,
        onWake = model::showChrome,
        modifier = Modifier.testTag("live-player-next"),
      ) {
        PlayerIconView(PlayerIcon.skipForward, size = icon)
      }
    }
    if (state.live) {
      val framing = state.videoFit.toFraming()
      PlayerChromeButton(
        contentDescription = stringResource(R.string.player_framing, framingLabel(framing), framingLabel(framing.next)),
        onClick = model::cycleVideoFit,
        // fit is the default; fill and stretch read as on.
        on = framing != PlayerFraming.fit,
        size = size,
        visible = visible,
        onWake = model::showChrome,
      ) {
        PlayerIconView(framing.icon, size = icon)
      }
      // always here, so the row does not move when a channel's captions turn up.
      val subtitlesOn = state.selectedSubtitleTrackID != null
      val subtitles = stringResource(if (subtitlesOn) R.string.player_subtitles_on else R.string.player_subtitles_off)
      val drawer = stringResource(if (state.drawerOpen) R.string.player_expanded else R.string.player_collapsed)
      PlayerChromeButton(
        contentDescription = stringResource(R.string.player_tracks),
        stateDescription = "$subtitles, $drawer",
        onClick = model::openDrawer,
        size = size,
        visible = visible,
        on = subtitlesOn || state.drawerOpen,
        onWake = model::showChrome,
        modifier = Modifier.testTag("player-tracks"),
      ) {
        PlayerIconView(PlayerIcon.captions, size = icon + 1.dp)
      }
    }
  }
}

/**
 * How far the program has run, between its start and end times. It is a
 * gauge and not a slider: a viewer can go back only over what they have
 * watched, which the program's length does not show.
 */
@Composable
private fun LiveProgress(state: LivePlayerState, modifier: Modifier = Modifier) {
  val program = state.program
  val rewind = state.rewind
  val time = rememberLiveTime()
  if (program != null) {
    val label = stringResource(R.string.live_player_progress)
    val value = stringResource(R.string.live_player_progress_value, Math.round(state.progress * 100), time.clock(program.end))
    LiveGauge(time.clock(program.start), time.clock(program.end), state.progress, state.broadcast, "$label, $value", modifier)
  } else if (state.live && rewind != null) {
    // no guide data: the bar shows how far back the viewer can go.
    val oldest = time.clock(rewind.start)
    val spoken = stringResource(if (state.isBehind) R.string.live_player_rewind_behind else R.string.live_player_rewind, oldest)
    LiveGauge(oldest, stringResource(R.string.live_player_live), rewind.progress, 1f, spoken, modifier)
  } else {
    Box(modifier)
  }
}

/** The film player's bar at rest, without its touch. [loaded] is what the viewer can jump ahead over. */
@Composable
private fun LiveGauge(start: String, end: String, progress: Float, loaded: Float, spoken: String, modifier: Modifier) {
  Row(
    modifier.clearAndSetSemantics { contentDescription = spoken },
    horizontalArrangement = Arrangement.spacedBy(PlayerTimelineMath.timeGap.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(start, style = PlayerType.time, color = PlayerColors.time, maxLines = 1)
    Box(
      Modifier
        .weight(1f)
        .height(PlayerTimelineMetrics.restTrack)
        .clip(CircleShape)
        .background(PlayerColors.track)
        .drawBehind {
          fun fill(color: Color, share: Float) {
            val width = size.width * share
            val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
            drawRect(color, Offset(left, 0f), Size(width, size.height))
          }
          fill(PlayerColors.trackLoaded, loaded)
          fill(Color.White, progress)
        },
    )
    Text(end, style = PlayerType.time, color = PlayerColors.time, maxLines = 1)
  }
}

/** The channel does not play. It says which one, and offers the next. */
@Composable
private fun LiveError(channel: LiveChannel, next: LiveChannel?, layout: PlayerLayoutMetrics, model: LivePlayerModel) {
  Box(
    Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.92f)).padding(horizontal = layout.horizontalInset.dp),
    contentAlignment = Alignment.Center,
  ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      Text(
        stringResource(R.string.live_player_unavailable, channel.name),
        Modifier
          .semantics {
            heading()
            liveRegion = LiveRegionMode.Assertive
          }
          .testTag("player-error"),
        style = PlayerType.errorTitle,
        color = Color.White,
        textAlign = TextAlign.Center,
      )
      Text(
        stringResource(R.string.live_player_unavailable_hint),
        Modifier.padding(top = 10.dp, bottom = 18.dp).widthIn(max = 320.dp),
        style = PlayerType.errorDetail,
        color = Color.White.copy(alpha = 0.68f),
        textAlign = TextAlign.Center,
      )
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PlayerChromePill(
          contentDescription = stringResource(R.string.live_try_again),
          onClick = model::retry,
          modifier = Modifier.testTag("player-retry"),
        ) {
          Text(stringResource(R.string.live_try_again), Modifier.clearAndSetSemantics { }, style = PlayerType.retry, color = Color.White)
        }
        if (next != null) {
          PlayerChromePill(
            contentDescription = stringResource(R.string.live_player_next, next.name),
            onClick = { model.tune(next) },
            modifier = Modifier.testTag("live-player-error-next"),
          ) {
            Text(stringResource(R.string.live_player_next_none), Modifier.clearAndSetSemantics { }, style = PlayerType.retry, color = Color.White)
          }
        }
      }
    }
  }
}
