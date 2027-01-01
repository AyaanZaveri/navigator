package app.navigator.ui.player

import app.navigator.player.AndroidPrefetchNetwork
import app.navigator.player.StreamMeter
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.onSizeChanged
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
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.navigator.LocalAppContainer
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.LiveChannel
import app.navigator.core.MatchupTile
import app.navigator.core.PlaybackClient
import app.navigator.core.feedName
import app.navigator.core.player.PlayerLayoutMetrics
import app.navigator.core.player.PlayerTimelineMath
import app.navigator.core.rowName
import app.navigator.platform.LocalHaptics
import app.navigator.player.AppPlayerEnvironment
import app.navigator.player.ExoPlayerEngine
import app.navigator.player.JellyfinLivePlayerSource
import app.navigator.player.LiveDrawer
import app.navigator.player.LivePlayerModel
import app.navigator.player.LivePlayerState
import app.navigator.player.LiveRequest
import app.navigator.player.PlayerSessionBridge
import app.navigator.ui.live.LiveChannelLogo
import app.navigator.ui.live.LiveChannelLogoState
import app.navigator.ui.live.LiveGameArt
import app.navigator.ui.live.LiveLogoTiles
import app.navigator.ui.live.LiveRowPicture
import app.navigator.ui.live.gamePlace
import app.navigator.ui.live.rememberLiveChannelLogo
import app.navigator.ui.live.rememberLiveTime
import app.navigator.ui.live.rememberMatchupTile
import app.navigator.ui.components.RefreshGlyph
import app.navigator.ui.components.ShimmerText
import app.navigator.ui.player.components.LocalPlayerBackdrop
import app.navigator.ui.player.components.PlayerAdjustKind
import app.navigator.ui.player.components.PlayerBackdropCopier
import app.navigator.ui.player.components.PlayerChromeButton
import app.navigator.ui.player.components.PlayerChromePill
import app.navigator.ui.player.components.PlayerColors
import app.navigator.ui.player.components.PlayerDrawer
import app.navigator.ui.player.components.PlayerDrawerButton
import app.navigator.ui.player.components.PlayerDrawerMetrics
import app.navigator.ui.player.components.PlayerDrawerRow
import app.navigator.ui.player.components.PlayerFlag
import app.navigator.ui.player.components.PlayerFraming
import app.navigator.ui.player.components.PlayerGestureLayer
import app.navigator.ui.player.components.PlayerIcon
import app.navigator.ui.player.components.PlayerIconView
import app.navigator.ui.player.components.PlayerMotion
import app.navigator.ui.player.components.PlayerScrim
import app.navigator.ui.player.components.PlayerSeekFeedback
import app.navigator.ui.player.components.PlayerStatusText
import app.navigator.ui.player.components.PlayerTimelineMetrics
import app.navigator.ui.player.components.PlayerTopBar
import app.navigator.ui.player.components.PlayerTracksPanel
import app.navigator.ui.player.components.PlayerTracksState
import app.navigator.ui.player.components.PlayerTransport
import app.navigator.ui.player.components.PlayerType
import app.navigator.ui.player.components.centerItem
import app.navigator.ui.player.components.framingLabel
import app.navigator.ui.player.components.rememberPlayerBackdrop
import app.navigator.ui.player.components.rememberPlayerLayoutMetrics
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import java.time.Instant
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// parity: browse.live-tv
/**
 * The full-screen live player, ported from `LivePlayerScreen.swift`. It
 * looks and moves as the main player does, with what a channel needs in
 * place of a timeline: the program's own progress, channel up and down, and
 * the way back to live.
 *
 * It opens in steps, so that nothing is seen turning or blinking: the player
 * fades in as one flat color, a phone turns under it, and then the light and
 * the controls fade in. Closing goes through black the other way.
 */
@Composable
fun LivePlayerScreen(request: LiveRequest, onDismiss: () -> Unit) {
  val container = LocalAppContainer.current
  val context = LocalContext.current
  val activity = remember(context) { context.findActivity() }
  val scope = rememberCoroutineScope()
  val view = LocalView.current
  // the controls blur a small live copy of the video.
  val backdrop = rememberPlayerBackdrop()
  val still = remember(request) { LiveStill(view) }
  DisposableEffect(still) { onDispose { still.release() } }
  val window = remember(request) { LiveWindow(activity, view) }
  DisposableEffect(window) {
    window.attach()
    onDispose { window.restore() }
  }
  val model = remember(request) {
    val environment = AppPlayerEnvironment(context, container)
    val service = container.appModel.service.value
    val live = container.appModel.liveTV.value
    val meter = StreamMeter(folder = File(context.cacheDir, "Navigator/StreamMeter"))
    val network = AndroidPrefetchNetwork(context)
    LivePlayerModel(
      request = request,
      source = service?.let { JellyfinLivePlayerSource(it, live) },
      live = live,
      measureStream = meter::measure,
      checksVersions = container.appSettings.checksLiveVersions.value,
      mayMeasureAfterClose = { !network.isExpensive && !network.isConstrained },
      scope = scope,
      backgroundScope = environment.backgroundScope,
      makeEngine = { environment.makeEngine(PlaybackClient.aether) },
      uptime = environment::now,
      screenReaderRunning = { environment.screenReaderRunning },
      artwork = { LiveLogoTiles.shared?.artworkURL(it, service) },
      wantsSubtitles = container.appSettings.liveSubtitlesEnabled.value,
      onSubtitlesChange = container.appSettings::setLiveSubtitlesEnabled,
      keepPicture = { still.keep(window.size, isHdr = backdrop.hdr) },
    )
  }
  DisposableEffect(model) { onDispose { model.close() } }
  // the server's lookup need not wait for the screen. the engine does.
  LaunchedEffect(model) { model.start() }

  val state by model.state.collectAsStateWithLifecycle()
  val shown = remember { Animatable(0f) }
  val curtain = remember { Animatable(0f) }
  // the video at the moment of closing, where nothing turns and no black covers it.
  var leaving by remember { mutableStateOf<LivePicture?>(null) }
  // one effect for both ways, so a close stops an opening that still runs.
  LaunchedEffect(model, state.isClosing) {
    if (!state.isClosing) {
      shown.animateTo(1f, tween(FADE_MILLIS, easing = LiveEaseOut))
      // the player covers the page now.
      window.cover()
      window.turn()
      model.isSettled = true
      return@LaunchedEffect
    }
    if (window.turned) {
      curtain.animateTo(1f, tween(CURTAIN_MILLIS, easing = LiveEaseOut))
      window.turnBack()
    } else if (model.state.value.live) {
      // a video surface cannot fade. a copy of it can, or else black goes over it.
      still.keep(window.size, isHdr = backdrop.hdr)
      leaving = still.picture
      if (leaving == null) curtain.animateTo(1f, tween(CURTAIN_MILLIS, easing = LiveEaseOut))
    }
    // what covers the video is on the screen first, or one frame would show neither.
    withFrameNanos { }
    withFrameNanos { }
    still.hideVideo()
    window.uncover()
    shown.animateTo(0f, tween(FADE_MILLIS, easing = LiveEaseOut))
    onDismiss()
  }
  val engine by model.engine.collectAsStateWithLifecycle()
  val player = (engine as? ExoPlayerEngine)?.player
  val adjustments = rememberPlayerAdjustments(activity, player)

  DisposableEffect(player) {
    if (player != null) PlayerSessionBridge.attach(context, player)
    onDispose { PlayerSessionBridge.player?.let(PlayerSessionBridge::detach) }
  }

  // on while the channel plays or loads; a paused or broken one lets the screen sleep.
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
    isPlaying = state.isPlaying && !state.isClosing,
    videoWidth = videoSize.width,
    videoHeight = videoSize.height,
    onPlay = { model.play(true) },
    onPause = { model.play(false) },
  )
  // a second close while one runs does nothing.
  BackHandler { model.leave() }

  val haptics = LocalHaptics.current
  LaunchedEffect(model) { model.haptics.collect(haptics::play) }
  LaunchedEffect(state.failed) { if (state.failed) haptics.play(HapticFeedback.failure) }

  // copy the video for the controls' blur only while one of them shows.
  PlayerBackdropCopier(
    backdrop,
    engine,
    active = !pictureInPicture.active &&
      (state.controlsVisible || state.seekFeedback != null || state.isBuffering || state.reconnecting || adjustments.kind != null),
    covered = !state.live,
  )
  // the guide's tile, which also gives the wait its color.
  val logo = rememberLiveChannelLogo(state.channel)

  CompositionLocalProvider(LocalPlayerBackdrop provides backdrop) {
    Box(
      Modifier
        .fillMaxSize()
        .onSizeChanged { window.size = it }
        // a tap while the player fades must not reach the page under it.
        .pointerInput(Unit) { }
        .graphicsLayer { alpha = shown.value }
        .background(Color.Black)
        .testTag("live-player"),
    ) {
      BoxWithConstraints(Modifier.fillMaxSize()) {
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
        leaving?.let { LiveStillImage(it) }
        val subtitles: @Composable () -> Unit = {
          PlayerSubtitleLayer(
            player,
            layout,
            raised = state.live && state.controlsVisible && !pictureInPicture.active,
            showsSubtitles = state.selectedSubtitleTrackID != null,
            isLive = true,
          )
        }
        if (pictureInPicture.active) {
          subtitles()
        } else {
          LiveOverlay(state, model, layout, pictureInPicture, adjustments, still, logo, subtitles, model::leave)
        }
      }
      Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = curtain.value) })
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
  still: LiveStill,
  logo: LiveChannelLogoState,
  subtitles: @Composable () -> Unit,
  onClose: () -> Unit,
) {
  val haptics = LocalHaptics.current
  val reduceMotion = NavigatorTheme.reduceMotion
  val live = state.live
  LiveHeldPicture(state, still)
  // on through a channel change, for the controls over the held picture.
  val scrim by animateFloatAsState(
    if (state.controlsVisible) 1f else 0f,
    if (reduceMotion) snap() else PlayerMotion.ease(if (state.controlsVisible) PlayerMotion.chromeIn else PlayerMotion.chromeOut),
    label = "live scrim",
  )
  PlayerScrim { scrim }
  // over the video and under the controls, until the picture is up.
  // parity: search.live-games
  // Use the same artwork for the loading glow and the tile. The guide can
  // move on to a different program while the game is still in the lineup.
  val art = rememberMatchupTile(if (state.gameTitle != null) state.place.game else null)
  LiveLight(
    tint = logo.logo?.dark,
    art = art,
    shown = state.loading,
    flat = !state.isSettled,
    alone = rememberWhile(!state.live, !state.holdsPicture || state.slow),
  )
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
    subtitles()
    PlayerSeekFeedback(feedback = state.seekFeedback?.toState(), layout = layout)
  }
  PlayerTransport(
    // the old channel stops as its buttons fade, and must not flip the icon on its way out.
    isPlaying = state.isPlaying || !live,
    ended = false,
    canSeek = state.canGoBack,
    canSeekForward = state.isBehind,
    visible = live && state.controlsVisible && state.drawer == null,
    layout = layout,
    onTogglePlay = model::togglePlay,
    onSeekBy = { model.seek(it) },
    onWake = model::showChrome,
    // it stays only to fade out, so talkback must not find a pause button with nothing to pause.
    modifier = Modifier.align(Alignment.Center).then(if (live) Modifier else Modifier.clearAndSetSemantics {}),
  )

  // dim backdrop only until the phone has turned.
  if (state.failed && state.isSettled) LiveError(state.channel, model.neighbor(1), layout, model)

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
  if (!state.failed) LiveBottomBar(state, model, layout, logo, art, Modifier.align(Alignment.BottomCenter))
  when (state.drawer) {
    LiveDrawer.tracks -> LiveTracksDrawer(state, model, layout)
    // also over a channel that loads or did not open.
    LiveDrawer.channels -> LiveChannelsDrawer(state.place, model, layout)
    // parity: browse.live-versions
    LiveDrawer.versions -> LiveVersionsDrawer(state, model, layout)
    null -> Unit
  }
}

/**
 * The channels of the list the player opened from, each with what is on it
 * now. It opens at the channel on screen, as the chapters do.
 */
@Composable
private fun LiveChannelsDrawer(channel: LiveChannel, model: LivePlayerModel, layout: PlayerLayoutMetrics) {
  val lineup = model.lineup
  val programs by lineup.programs.collectAsStateWithLifecycle()
  val time = rememberLiveTime()
  var now by remember { mutableStateOf(Instant.now()) }
  val current = remember { lineup.channels.indexOfFirst { it.id == channel.id } }
  val list = rememberLazyListState(initialFirstVisibleItemIndex = current.coerceAtLeast(0))
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(model, lifecycle) {
    // the programs change while the list is open.
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) {
        now = Instant.now()
        lineup.refresh(around = model.state.value.place.id, now = now)
        delay(60_000 - System.currentTimeMillis() % 60_000)
      }
    }
  }
  val channelTile = DpSize(layout.drawerSizes.channelLogoWidth.dp, layout.drawerSizes.channelLogoHeight.dp)
  PlayerDrawer(title = stringResource(R.string.live_player_channels), layout = layout, onDismiss = model::closeDrawer) {
    LaunchedEffect(Unit) { if (current >= 0) list.centerItem(current) }
    LazyColumn(
      state = list,
      modifier = Modifier.weight(1f, fill = false).selectableGroup().testTag("live-player-channel-list"),
      contentPadding = PlayerDrawerMetrics.listPadding,
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      // no keys: the list never changes, and a server that lists a channel twice would crash it.
      itemsIndexed(lineup.channels, contentType = { _, _ -> "channel" }) { index, row ->
        val program = programs[row.id]?.firstOrNull { it.isAiring(now) }
        // parity: search.live-games
        val detail = row.gamePlace() ?: program?.name
        PlayerDrawerRow(
          label = row.rowName,
          labelLines = 1,
          detail = detail,
          progress = program?.progress(now)?.toFloat(),
          spokenDetail = program?.let { stringResource(R.string.live_player_channel_program, detail ?: it.name, time.clock(it.end)) },
          selected = row.id == channel.id,
          onClick = { model.selectChannel(row) },
          modifier = Modifier.testTag("live-player-channel-$index"),
          thumbnail = { LiveRowPicture(row, channelTile, cornerRadius = PlayerDrawerMetrics.frameRadius, hasEdge = false) },
        )
      }
    }
  }
}

// parity: browse.live-versions
/** Every version of the channel, each with its picture and its provider. For a game, every channel that has it. */
@Composable
private fun LiveVersionsDrawer(state: LivePlayerState, model: LivePlayerModel, layout: PlayerLayoutMetrics) {
  val live = model.live
  val pictures by (live?.pictures ?: MutableStateFlow(emptyMap())).collectAsStateWithLifecycle()
  val measuringIDs by (live?.measuringIDs ?: MutableStateFlow(emptySet())).collectAsStateWithLifecycle()
  val checking by (live?.isChecking ?: MutableStateFlow(false)).collectAsStateWithLifecycle()
  val misses by (live?.misses ?: MutableStateFlow(emptyMap())).collectAsStateWithLifecycle()
  // the provider of each version, as far as the server has said.
  val sources = remember { mutableStateMapOf<String, String>() }
  val ids = state.versions.map { it.id }
  LaunchedEffect(ids) {
    if (live == null) return@LaunchedEffect
    // a server in trouble gets two more looks while the list is open.
    for (wait in listOf(0L, 3_000L, 10_000L)) {
      delay(wait)
      val missing = state.versions.filter { it.id !in sources }
      val complete = live.loadProviders(missing) { id, name ->
        if (name != null) sources[id] = name
      }
      if (complete) return@LaunchedEffect
    }
  }
  val tile = DpSize(layout.drawerSizes.channelLogoWidth.dp, layout.drawerSizes.channelLogoHeight.dp)
  // parity: search.live-games
  val game = state.game
  val shared = remember(game) { game?.channels.orEmpty().groupBy { it.name }.filterValues { it.size > 1 }.keys }
  PlayerDrawer(
    title = game?.let { stringResource(R.string.live_player_game_channels, it.channels.size) } ?: stringResource(R.string.live_player_versions),
    layout = layout,
    onDismiss = model::closeDrawer,
    modifier = Modifier.testTag("player-drawer-versions"),
    accessory = {
      PlayerDrawerButton(
        label = stringResource(
          when {
            game != null -> if (checking) R.string.live_player_game_checking else R.string.live_player_game_check
            else -> if (checking) R.string.live_player_versions_checking else R.string.live_player_versions_check
          },
        ),
        enabled = live != null && !checking && !state.loading,
        onClick = model::checkVersions,
        modifier = Modifier.testTag("live-player-versions-check"),
      ) { size -> RefreshGlyph(spinning = checking, tint = Color.White, size = size) }
    },
  ) {
    LazyColumn(
      modifier = Modifier.weight(1f, fill = false).selectableGroup(),
      contentPadding = PlayerDrawerMetrics.listPadding,
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      itemsIndexed(state.versions, key = { _, version -> version.id }) { index, version ->
        val selected = version.id == state.versionID
        // the picture, then the provider. the space keeps the row's height while there is nothing to say.
        val status = when {
          version.id in measuringIDs -> stringResource(R.string.live_player_version_checking)
          version.id in misses && live?.didNotOpen(version.id) == true -> stringResource(R.string.live_player_version_closed)
          else -> pictures[version.id]?.label ?: version.quality.label
        }
        val facts = listOfNotNull(status, sources[version.id])
        val channel = state.channelOf(version)
        PlayerDrawerRow(
          // the provider's own name for it, so two versions from one provider differ.
          label = when {
            game == null -> version.serverName
            channel.name in shared -> channel.nameWithCountry
            else -> channel.feedName
          },
          labelLines = 1,
          detail = if (facts.isEmpty()) " " else facts.joinToString(" · "),
          detailShimmers = version.id in measuringIDs,
          selected = selected,
          onClick = { model.selectVersion(version) },
          modifier = Modifier.testTag(if (selected) "live-player-version-active" else "live-player-version-$index"),
          thumbnail = { LiveChannelLogo(channel, tile, cornerRadius = PlayerDrawerMetrics.frameRadius, hasEdge = false) },
        )
      }
    }
  }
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
private fun LiveBottomBar(
  state: LivePlayerState,
  model: LivePlayerModel,
  layout: PlayerLayoutMetrics,
  logo: LiveChannelLogoState,
  art: MatchupTile?,
  modifier: Modifier = Modifier,
) {
  val visible = state.controlsVisible
  val reduceMotion = NavigatorTheme.reduceMotion
  val shown by animateFloatAsState(
    if (visible) 1f else 0f,
    if (reduceMotion) snap() else PlayerMotion.ease(if (visible) PlayerMotion.secondaryIn else PlayerMotion.secondaryOut),
    label = "live identity",
  )
  Column(modifier.fillMaxWidth().padding(horizontal = layout.horizontalInset.dp).padding(bottom = layout.chromeBottomPadding.dp)) {
    if (layout.stackTitleAndTools) {
      LiveIdentity(state, layout, logo, art, { shown }, Modifier.fillMaxWidth())
      Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { LiveUtilities(state, model, layout, visible) }
    } else {
      Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LiveIdentity(state, layout, logo, art, { shown }, Modifier.weight(1f).padding(bottom = 6.dp))
        LiveUtilities(state, model, layout, visible)
      }
    }
    LiveProgress(state, Modifier.fillMaxWidth().height(44.dp).graphicsLayer { alpha = shown })
  }
}

/**
 * The channel's name over the program's title, as in the guide. The name is
 * there from the first frame and keeps its place, so a late program only
 * fades in under it.
 */
@Composable
private fun LiveIdentity(
  state: LivePlayerState,
  layout: PlayerLayoutMetrics,
  logo: LiveChannelLogoState,
  art: MatchupTile?,
  alpha: () -> Float,
  modifier: Modifier = Modifier,
) {
  val fade = Modifier.graphicsLayer { this.alpha = alpha() }
  val titleStyle = PlayerType.title(layout.titleFontSize.toFloat(), layout.titleLineHeight.toFloat())
  val text = rememberLiveIdentityMetrics(titleStyle)
  val program = state.program
  // the title is a program, so the channel's name has the line over it. nothing changes places
  // later: a channel that no schedule knows has its name as the title.
  // parity: search.live-games
  val game = state.gameTitle
  val namesProgram = program != null || state.channel.hasSchedule || game != null
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
    val middle = fade.alignBy { it.measuredHeight / 2 }
    if (game != null && art != null) {
      // over a game's title, it is the game's art: the line above the title already names the channel.
      LiveGameArt(art, text.art, middle, hasEdge = false)
    } else {
      // the guide's tile, so the channel looks the same in both places.
      LiveChannelLogo(state.channel, text.tile, middle, hasEdge = false, state = logo)
    }
    // centered on the letters, from the top of the name's capitals to the last baseline: the line boxes have uneven air.
    Column(
      Modifier.alignBy { (it[FirstBaseline] - text.capHeight + it[LastBaseline]) / 2 },
      verticalArrangement = Arrangement.spacedBy(IDENTITY_GAP),
    ) {
      Row(fade) {
        if (namesProgram) {
          Text(
            if (game == null) state.channel.name else state.channel.feedName,
            Modifier.weight(1f, fill = false).alignByBaseline().testTag("live-player-channel"),
            style = PlayerType.channel,
            color = PlayerColors.metadata,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        val quality = state.videoFacts.takeIf { state.live }?.label
        LiveStatusText(
          text = quality ?: if (state.loading && state.slow) stringResource(R.string.live_player_connecting) else null,
          spoken = if (quality != null) {
            stringResource(R.string.live_player_quality, quality.replace(" ·", ","))
          } else {
            stringResource(R.string.live_player_connecting_spoken)
          },
          connecting = quality == null,
          joins = namesProgram,
          modifier = Modifier.alignByBaseline(),
        )
      }
      val title = game ?: program?.name ?: when {
        !namesProgram -> state.channel.name
        state.knowsProgram -> stringResource(R.string.live_no_schedule)
        else -> null
      }
      // another channel's words change at once, like its name.
      key(state.place.id) {
        LiveTitle(LiveTitleWords(title, faint = program == null && namesProgram && game == null), titleStyle, layout.titleMaxLines, fade)
      }
    }
  }
}

private data class LiveTitleWords(
  /** Null until the schedule has answered. */
  val text: String?,
  /** It stands in for a program. */
  val faint: Boolean,
)

/** A title that changes for the same channel cross-fades in its place. */
@Composable
private fun LiveTitle(words: LiveTitleWords, style: TextStyle, maxLines: Int, modifier: Modifier) {
  Crossfade(
    words,
    modifier
      .clearAndSetSemantics {
        val title = words.text ?: return@clearAndSetSemantics
        heading()
        text = AnnotatedString(title)
      }
      .testTag("player-title"),
    animationSpec = PlayerMotion.ease(240),
    label = "live title",
  ) { shown ->
    Text(
      // a space holds the line until the schedule answers.
      shown.text ?: " ",
      style = style,
      color = Color.White.copy(alpha = if (shown.faint) 0.6f else 1f),
      maxLines = maxLines,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

/**
 * The end of the line over the title: the picture's size and frame rate, or
 * that a slow channel is still coming. Until there is a [text], a space holds
 * the line's height, so the tile does not move. [joins] is true after a
 * channel's name. [connecting] text shimmers, and TalkBack says it by itself.
 */
@Composable
private fun LiveStatusText(text: String?, spoken: String, connecting: Boolean, joins: Boolean, modifier: Modifier = Modifier) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val shown by animateFloatAsState(
    if (text != null) 1f else 0f,
    if (reduceMotion) snap() else PlayerMotion.ease(PlayerMotion.secondaryIn),
    label = "live status",
  )
  Row(
    modifier
      .graphicsLayer { alpha = shown }
      .clearAndSetSemantics {
        if (text != null) contentDescription = spoken
        if (connecting) liveRegion = LiveRegionMode.Polite
      }
      .testTag("live-player-quality"),
  ) {
    // a long channel name gets shorter, these never do.
    if (joins && text != null) Text(" · ", style = PlayerType.metadata, color = PlayerColors.metadata, maxLines = 1, softWrap = false)
    if (text != null && connecting) {
      // the glint says that it is still trying. the words alone looked stuck.
      ShimmerText(
        text,
        style = PlayerType.metadata,
        color = Color.White.copy(alpha = 0.58f),
        highlight = Color.White,
        maxLines = 1,
        softWrap = false,
        // the row says it.
        announcePolite = false,
      )
    } else {
      Text(text ?: " ", style = PlayerType.metadata, color = PlayerColors.metadata, maxLines = 1, softWrap = false)
    }
  }
}

private val IDENTITY_GAP = 3.dp

/**
 * The size of the logo tile, from the text beside it: as tall as a title of
 * one line and the line over it.
 */
private class LiveIdentityMetrics(
  val tile: DpSize,
  /** The same for a game. Two crests need more width than one logo. */
  val art: DpSize,
  /** The height of the capitals on the first line, in pixels. */
  val capHeight: Int,
)

@Composable
private fun rememberLiveIdentityMetrics(title: TextStyle): LiveIdentityMetrics {
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  return remember(measurer, density, title) {
    with(density) {
      val lines = measurer.measure("H", title, maxLines = 1).size.height + measurer.measure("H", PlayerType.channel, maxLines = 1).size.height
      // at the largest text sizes the title needs the width more than the logo does.
      val tile = (lines.toDp() + IDENTITY_GAP).coerceAtMost(64.dp)
      LiveIdentityMetrics(DpSize(tile * 1.5f, tile), DpSize(tile * 16 / 9, tile), (PlayerType.channel.fontSize.toPx() * NavigatorFace.capHeight).roundToInt())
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
    if (model.lineup.channels.size > 1) {
      val previous = remember(state.place) { model.neighbor(-1) }
      val next = remember(state.place) { model.neighbor(1) }
      PlayerChromeButton(
        contentDescription = previous?.let { stringResource(R.string.live_player_previous, it.rowName) } ?: stringResource(R.string.live_player_previous_none),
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
        contentDescription = next?.let { stringResource(R.string.live_player_next, it.rowName) } ?: stringResource(R.string.live_player_next_none),
        onClick = { next?.let(model::tune) },
        size = size,
        visible = visible,
        enabled = next != null,
        onWake = model::showChrome,
        modifier = Modifier.testTag("live-player-next"),
      ) {
        PlayerIconView(PlayerIcon.skipForward, size = icon)
      }
      // the film player's chapters button: a list of places to jump to.
      PlayerChromeButton(
        contentDescription = stringResource(R.string.live_player_channels),
        stateDescription = stringResource(if (state.drawer == LiveDrawer.channels) R.string.player_expanded else R.string.player_collapsed),
        onClick = { model.openDrawer(LiveDrawer.channels) },
        on = state.drawer == LiveDrawer.channels,
        size = size,
        visible = visible,
        onWake = model::showChrome,
        modifier = Modifier.testTag("live-player-channels"),
      ) {
        PlayerIconView(PlayerIcon.listVideo, size = icon)
      }
    }
    // parity: browse.live-versions
    if (state.versions.size > 1) {
      val expanded = stringResource(if (state.drawer == LiveDrawer.versions) R.string.player_expanded else R.string.player_collapsed)
      PlayerChromeButton(
        contentDescription = stringResource(if (state.game == null) R.string.live_player_versions else R.string.live_player_game_button),
        stateDescription = stringResource(
          if (state.game == null) R.string.live_player_versions_state else R.string.live_player_game_state, state.versions.size, expanded,
        ),
        onClick = { model.openDrawer(LiveDrawer.versions) },
        on = state.drawer == LiveDrawer.versions,
        size = size,
        visible = visible,
        onWake = model::showChrome,
        modifier = Modifier.testTag("live-player-versions"),
      ) {
        PlayerIconView(PlayerIcon.layers, size = icon)
      }
    }
    // both are here before the picture is, or they would push next channel away from the finger when it comes.
    val framing = state.videoFit.toFraming()
    PlayerChromeButton(
      contentDescription = stringResource(R.string.player_framing, framingLabel(framing), framingLabel(framing.next)),
      onClick = model::cycleVideoFit,
      // fit is the default; fill and stretch read as on.
      on = framing != PlayerFraming.fit,
      size = size,
      visible = visible,
      enabled = state.live,
      onWake = model::showChrome,
    ) {
      PlayerIconView(framing.icon, size = icon)
    }
    val subtitlesOn = state.live && state.selectedSubtitleTrackID != null
    val subtitles = stringResource(if (subtitlesOn) R.string.player_subtitles_on else R.string.player_subtitles_off)
    val drawer = stringResource(if (state.drawer == LiveDrawer.tracks) R.string.player_expanded else R.string.player_collapsed)
    PlayerChromeButton(
      contentDescription = stringResource(R.string.player_tracks),
      stateDescription = "$subtitles, $drawer",
      onClick = { model.openDrawer(LiveDrawer.tracks) },
      size = size,
      visible = visible,
      enabled = state.live,
      on = subtitlesOn || state.drawer == LiveDrawer.tracks,
      onWake = model::showChrome,
      modifier = Modifier.testTag("player-tracks"),
    ) {
      PlayerIconView(PlayerIcon.captions, size = icon + 1.dp)
    }
  }
}

/**
 * How far the program has run, between its start and end times. It is a
 * gauge and not a slider: a viewer can go back only over what they have
 * watched, which the program's length does not show.
 *
 * While the channel loads, the same bar is the loader.
 */
@Composable
private fun LiveProgress(state: LivePlayerState, modifier: Modifier = Modifier) {
  val program = state.program
  // no guide data: the bar shows how far back the viewer can go.
  val rewind = state.rewind.takeIf { state.live && program == null }
  val time = rememberLiveTime()
  val now = remember(state.channel) { Instant.now() }
  val start = time.clock(program?.start ?: rewind?.start ?: now)
  val spoken = when {
    state.loading -> stringResource(R.string.live_player_loading, state.channel.name)
    program != null -> stringResource(R.string.live_player_progress) + ", " +
      stringResource(R.string.live_player_progress_value, Math.round(state.progress * 100), time.clock(program.end))
    rewind != null -> stringResource(if (state.isBehind) R.string.live_player_rewind_behind else R.string.live_player_rewind, start)
    else -> stringResource(R.string.live_player_live)
  }
  LiveBar(
    start = start,
    end = program?.let { time.clock(it.end) } ?: stringResource(R.string.live_player_live),
    showsStart = program != null || rewind != null,
    showsEnd = program != null || state.live,
    progress = if (program != null) state.progress else rewind?.progress ?: 1f,
    loaded = if (program != null) state.broadcast else 1f,
    loading = state.loading,
    modifier = modifier.clearAndSetSemantics { contentDescription = spoken },
  )
}

/**
 * The film player's bar at rest, without its touch. [loaded] is what the
 * viewer can jump ahead over. While a channel loads, a light runs along the
 * empty track, and then the bar fills to the time.
 */
@Composable
private fun LiveBar(
  start: String,
  end: String,
  showsStart: Boolean,
  showsEnd: Boolean,
  progress: Float,
  loaded: Float,
  loading: Boolean,
  modifier: Modifier = Modifier,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  // the old channel's time goes at once, the new one's grows from the start.
  val growing by animateFloatAsState(
    if (loading) 0f else 1f,
    if (loading) snap() else PlayerMotion.ease(if (reduceMotion) PlayerMotion.secondaryIn else FILL_MILLIS),
    label = "live fill",
  )
  // even a snap lands a frame late, with the new channel's time already on the bar.
  val filled = if (loading) 0f else growing
  // most channels change faster than the delay, and need no loader.
  val sweep by animateFloatAsState(
    if (loading) 1f else 0f,
    if (loading) tween(SWEEP_IN_MILLIS, delayMillis = SWEEP_DELAY_MILLIS, easing = LinearOutSlowInEasing) else tween(PlayerMotion.chromeOut),
    label = "live sweep",
  )
  // one clock, so quick channel changes do not start the light over.
  val clock = remember { mutableLongStateOf(0L) }
  LaunchedEffect(loading) { while (loading) withFrameMillis { clock.longValue = it } }
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(PlayerTimelineMath.timeGap.dp), verticalAlignment = Alignment.CenterVertically) {
    LiveBarTime(start, showsStart)
    Box(
      Modifier
        .weight(1f)
        .height(PlayerTimelineMetrics.restTrack)
        .clip(CircleShape)
        .background(PlayerColors.track)
        .drawBehind {
          fun fill(color: Color, from: Float, to: Float, radius: Float = 0f) {
            val width = size.width * (to - from)
            if (width <= 0f) return
            val left = if (layoutDirection == LayoutDirection.Rtl) size.width * (1f - to) else size.width * from
            drawRoundRect(color, Offset(left, 0f), Size(width, size.height), CornerRadius(radius))
          }
          fill(PlayerColors.trackLoaded.copy(alpha = PlayerColors.trackLoaded.alpha * filled), 0f, loaded)
          if (reduceMotion) fill(Color.White.copy(alpha = filled), 0f, progress) else fill(Color.White, 0f, progress * filled)
          if (sweep > 0f) {
            if (reduceMotion) {
              // a pulse, and a dim one: a bright full bar means live.
              val wave = (1f - cos((clock.longValue % PULSE_MILLIS) / PULSE_MILLIS.toFloat() * 2f * PI.toFloat())) / 2f
              fill(Color.White.copy(alpha = 0.2f * wave * sweep), 0f, 1f)
            } else {
              val phase = (clock.longValue % SWEEP_MILLIS) / SWEEP_MILLIS.toFloat()
              fill(Color.White.copy(alpha = 0.9f * sweep), SWEEP_BACK.transform(phase), SWEEP_FRONT.transform(phase), size.height / 2)
            }
          }
        },
    )
    LiveBarTime(end, showsEnd)
  }
}

/** A time beside the bar. It keeps its place while hidden, or the track would change its width. */
@Composable
private fun LiveBarTime(text: String, shows: Boolean) {
  val alpha by animateFloatAsState(if (shows) 1f else 0f, PlayerMotion.ease(PlayerMotion.secondaryIn), label = "live time")
  Text(text, Modifier.graphicsLayer { this.alpha = alpha }, style = PlayerType.time, color = PlayerColors.time, maxLines = 1)
}

private const val FILL_MILLIS = 400
private const val SWEEP_DELAY_MILLIS = 400
private const val SWEEP_IN_MILLIS = 300
private const val SWEEP_MILLIS = 1_800L
private const val PULSE_MILLIS = 2_400L

/** The light's front pulls away early and its back catches up, as in the film loader, but calmer on this longer track. */
private val SWEEP_FRONT = CubicBezierEasing(0.38f, 0.1f, 0.38f, 1f)
private val SWEEP_BACK = CubicBezierEasing(0.62f, 0f, 0.62f, 0.9f)

/**
 * What the video surface shows until the next picture: the last one, dimmed,
 * so a channel change does not flash black. It melts from the middle down
 * toward the new tile's colors. Black when there is none, or when the wait
 * gets long enough for an old picture to mislead.
 */
@Composable
private fun LiveHeldPicture(state: LivePlayerState, still: LiveStill) {
  // held once the picture is up: what leaves must not change on the way out.
  val holds = rememberWhile(!state.live, state.holdsPicture)
  val gone = rememberWhile(!state.live, !state.holdsPicture || state.slow)
  val picture = still.picture.takeIf { holds }
  // it takes over from the video between two frames, and gives way to the new one slowly.
  val cover by animateFloatAsState(if (state.live) 0f else 1f, if (state.live) PlayerMotion.ease(240) else snap(), label = "live cover")
  // an old picture goes slowly when the wait gets long. a newer one is there at once.
  val old by animateFloatAsState(if (gone) 0f else 1f, if (gone) tween(600, easing = LiveEaseOut) else snap(), label = "live old picture")
  val dim by animateFloatAsState(if (state.live) 0f else HELD_DIM, PlayerMotion.ease(240), label = "live dim")
  // without a copy the surface itself shows the last picture, so no black lies under it.
  val surfaceShows = holds && picture == null
  var planes by remember(picture) { mutableStateOf<ImageBitmap?>(null) }
  val melt = remember(picture) { Animatable(0f) }
  LaunchedEffect(picture) {
    if (picture == null) return@LaunchedEffect
    planes = withContext(Dispatchers.Default) { meltPlanes(picture) }?.asImageBitmap() ?: return@LaunchedEffect
    melt.animateTo(1f, PlayerMotion.ease(240))
  }
  // the new picture is up, or there will be none: the copy goes once it has faded.
  LaunchedEffect(state.loading) {
    if (state.loading) return@LaunchedEffect
    delay(STILL_FADE_MILLIS)
    still.clear()
  }
  // a snapped value lands a frame late, and that frame would flash. so what comes is read as it is.
  val covered = { if (state.live) cover else 1f }
  val kept = { if (gone) old else 1f }
  Box(Modifier.fillMaxSize().graphicsLayer { alpha = covered() }) {
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (surfaceShows) 1f - kept() else 1f }.background(Color.Black))
    if (picture != null) {
      // one layer, so the sharp copy and the soft ones fade as one picture.
      Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = kept() }) {
        drawStill(picture)
        planes?.let { drawImage(it, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), alpha = melt.value) }
      }
    }
  }
  Box(Modifier.fillMaxSize().graphicsLayer { alpha = dim }.background(Color.Black))
}

/** A copy of the video where the video was. */
@Composable
private fun LiveStillImage(picture: LivePicture) {
  Canvas(Modifier.fillMaxSize()) { drawStill(picture) }
}

private fun DrawScope.drawStill(picture: LivePicture) {
  // after a turn the video is somewhere else, and the old place would be wrong.
  if (picture.screen != IntSize(size.width.roundToInt(), size.height.roundToInt())) return
  drawImage(picture.image, dstOffset = picture.bounds.topLeft, dstSize = picture.bounds.size, filterQuality = FilterQuality.Medium)
}

private const val HELD_DIM = 0.4f
private const val STILL_FADE_MILLIS = 300L
private const val FADE_MILLIS = 200
private const val CURTAIN_MILLIS = 160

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
            contentDescription = stringResource(R.string.live_player_next, next.rowName),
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
