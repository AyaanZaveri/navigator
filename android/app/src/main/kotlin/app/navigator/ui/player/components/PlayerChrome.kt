package app.navigator.ui.player.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.SkipInterval
import app.navigator.core.SkipSegment
import app.navigator.core.player.PlayerChapter
import app.navigator.core.player.PlayerInsets
import app.navigator.core.player.PlayerLayoutMetrics
import app.navigator.core.player.PlayerMetadata
import app.navigator.core.player.PlayerTimelineMath
import app.navigator.ui.theme.NavigatorTheme
import java.time.Instant

/** What the chrome's controls do. The integration forwards each to `PlayerModel`. */
@Stable
class PlayerChromeActions(
  val onClose: () -> Unit,
  val onTogglePlay: () -> Unit,
  /** A 10 second step from the transport or the timeline's TalkBack actions. */
  val onSeekBy: (Double) -> Unit,
  val onScrubBegin: (Double) -> Unit = {},
  val onScrub: (Double) -> Unit = {},
  /** The scrub ended; the time to commit, or null when it cannot seek. */
  val onScrubEnd: (Double?) -> Unit = {},
  val onToggleTimeDisplay: () -> Unit = {},
  val onPlayNext: () -> Unit = {},
  val onToggleDrawer: (PlayerDrawerPanel) -> Unit = {},
  val onCycleFraming: () -> Unit = {},
  val onSelectSpeed: (Double) -> Unit = {},
  val onSpeedMenuOpenChange: (Boolean) -> Unit = {},
  /** A hidden control was activated by TalkBack: bring the chrome back (`showChrome`). */
  val onShowChrome: () -> Unit = {},
)

/**
 * The player's layout metrics for a window of [width] by [height], with
 * the display cutout and system bar insets. Call inside the full-screen
 * player box.
 */
@Composable
fun rememberPlayerLayoutMetrics(width: Dp, height: Dp): PlayerLayoutMetrics {
  val density = LocalDensity.current
  val direction = LocalLayoutDirection.current
  val insets = WindowInsets.safeDrawing
  val top = with(density) { insets.getTop(this).toDp().value.toDouble() }
  val bottom = with(density) { insets.getBottom(this).toDp().value.toDouble() }
  val left = with(density) { insets.getLeft(this, direction).toDp().value.toDouble() }
  val right = with(density) { insets.getRight(this, direction).toDp().value.toDouble() }
  val rtl = direction == LayoutDirection.Rtl
  val fontScale = density.fontScale.toDouble()
  return remember(width, height, top, bottom, left, right, rtl, fontScale) {
    PlayerLayoutMetrics(
      width = width.value.toDouble(),
      height = height.value.toDouble(),
      insets = PlayerInsets(top = top, leading = if (rtl) right else left, bottom = bottom, trailing = if (rtl) left else right),
      fontScale = fontScale,
    )
  }
}

/**
 * The assembled chrome over the video: the legibility scrim, the top bar
 * (Close, the 2x and buffering status pills, an optional trailing slot),
 * the center transport, and the bottom bar (the title, the utility circles
 * and the timeline with its clocks).
 *
 * Stateless: it shows [state] and [timeline] and reports through [actions].
 * The only state it keeps is whether the timeline is held, which fades the
 * title, utilities and transport so the preview has room (mobile DESIGN.md).
 * Put [PlayerGestureLayer] under it and the drawer, menus and continuation
 * overlays over it. While a drawer is open the chrome is hidden from
 * TalkBack, so focus stays in the drawer.
 */
@Composable
fun PlayerChrome(
  state: PlayerChromeState,
  timeline: PlayerTimelineState,
  actions: PlayerChromeActions,
  layout: PlayerLayoutMetrics,
  modifier: Modifier = Modifier,
  speedMenuOpen: Boolean = false,
  windowHeight: Dp = 400.dp,
  previewAspect: Float = 16f / 9f,
  scrubPreview: (@Composable BoxScope.(time: Double) -> Unit)? = null,
  topTrailing: (@Composable RowScope.() -> Unit)? = null,
  adjustLevel: () -> PlayerAdjustLevel? = { null },
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  var scrubbing by remember { mutableStateOf(false) }
  val controls = state.controlsVisible || scrubbing
  val secondary = controls && !scrubbing
  val center = secondary && state.live && state.openDrawer == null && !state.upNextCoversTransport
  val scrimAlpha by animateFloatAsState(
    targetValue = if (controls) 1f else 0f,
    animationSpec = PlayerMotion.ease(if (controls) PlayerMotion.chromeIn else PlayerMotion.chromeOut),
    label = "scrim",
  )

  Box(
    modifier
      .fillMaxSize()
      .then(if (state.openDrawer != null) Modifier.clearAndSetSemantics { } else Modifier),
  ) {
    if (state.live) {
      Box(
        Modifier
          .fillMaxSize()
          .graphicsLayer { alpha = if (reduceMotion) (if (controls) 1f else 0f) else scrimAlpha }
          .background(PlayerColors.scrim),
      )
      PlayerTransport(
        isPlaying = state.isPlaying,
        ended = state.ended,
        canSeek = state.canSeek,
        skipBackward = state.skipBackward,
        skipForward = state.skipForward,
        visible = center,
        layout = layout,
        onTogglePlay = actions.onTogglePlay,
        onSeekBy = actions.onSeekBy,
        onWake = actions.onShowChrome,
        modifier = Modifier.align(Alignment.Center),
      )
    }

    PlayerTopBar(
      layout = layout,
      controlsVisible = controls,
      speedBoost = state.live && state.speedBoost,
      buffering = state.live && state.buffering,
      onClose = actions.onClose,
      onWake = actions.onShowChrome,
      trailing = topTrailing,
      adjustLevel = adjustLevel,
    )

    if (state.live) {
      PlayerBottomBar(
        state = state,
        timeline = timeline,
        actions = actions,
        layout = layout,
        controlsVisible = controls,
        secondaryVisible = secondary,
        speedMenuOpen = speedMenuOpen,
        windowHeight = windowHeight,
        previewAspect = previewAspect,
        scrubPreview = scrubPreview,
        onScrubbingChange = { scrubbing = it },
        modifier = Modifier.align(Alignment.BottomCenter),
      )
    }
  }
}

/**
 * The top bar: Close at the leading safe edge, the status pill centered on
 * the whole bar, and an optional [trailing] slot (picture in picture or a
 * cast button later). Close also shows while loading and on errors.
 */
@Composable
fun PlayerTopBar(
  layout: PlayerLayoutMetrics,
  controlsVisible: Boolean,
  speedBoost: Boolean,
  buffering: Boolean,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
  onWake: () -> Unit = {},
  trailing: (@Composable RowScope.() -> Unit)? = null,
  adjustLevel: () -> PlayerAdjustLevel? = { null },
) {
  val chrome = layout.chromeButtonSize.dp
  Box(
    modifier
      .fillMaxWidth()
      .padding(top = layout.topPadding.dp)
      // the 48dp target starts at the inset, so the circle sits 6dp in, as on expo android.
      .padding(horizontal = layout.horizontalInset.dp),
  ) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      PlayerChromeButton(
        contentDescription = stringResource(R.string.player_close),
        onClick = onClose,
        size = chrome,
        visible = controlsVisible,
        onWake = onWake,
      ) {
        PlayerIconView(PlayerIcon.close, size = layout.chromeIconSize.dp)
      }
      Spacer(Modifier.weight(1f))
      if (trailing != null) trailing() else Spacer(Modifier.size(48.dp))
    }
    // centered on the whole bar, so a trailing control does not push it off center;
    // 104dp clears two 48dp controls on either side.
    Box(
      Modifier
        .align(Alignment.Center)
        .padding(horizontal = 104.dp),
    ) {
      PlayerStatusPills(speedBoost = speedBoost, buffering = buffering, adjustLevel = adjustLevel)
    }
  }
}

/**
 * The center status pills: the 2x hold (filled fast-forward glyph, as on
 * web) or buffering. Only one shows; both announce politely to TalkBack.
 * A brightness or volume level from [adjustLevel] takes the slot over both
 * while a swipe runs and a moment after; it is decorative, so TalkBack
 * still hears the 2x and buffering labels.
 */
@Composable
fun PlayerStatusPills(
  speedBoost: Boolean,
  buffering: Boolean,
  modifier: Modifier = Modifier,
  adjustLevel: () -> PlayerAdjustLevel? = { null },
) {
  // read the level only where it is drawn, so a swipe redraws the pill and not the chrome.
  val currentAdjust by rememberUpdatedState(adjustLevel)
  val adjusting by remember { derivedStateOf { currentAdjust() != null } }
  // opacity only, also with reduce motion: nothing moves, so the fade stays.
  val adjustFade = PlayerMotion.ease<Float>(PlayerMotion.adjustFade)
  val statusAlpha by animateFloatAsState(
    targetValue = if (adjusting) 0f else 1f,
    animationSpec = adjustFade,
    label = "status under level",
  )
  val boostLabel = stringResource(R.string.player_speed_boost)
  val bufferingLabel = stringResource(R.string.player_buffering)
  val label = when {
    speedBoost -> boostLabel
    buffering -> bufferingLabel
    else -> null
  }
  // the live region stays mounted and only its text changes; talkback skips
  // a region that appears already holding its text.
  Box(
    modifier.clearAndSetSemantics {
      liveRegion = LiveRegionMode.Polite
      if (label != null) contentDescription = label
    },
    contentAlignment = Alignment.Center,
  ) {
    Box(Modifier.graphicsLayer { alpha = statusAlpha }, contentAlignment = Alignment.Center) {
      if (speedBoost) {
        PlayerStatusPill {
          PlayerIconView(PlayerIcon.fastForward, size = 15.dp)
          PlayerStatusText(boostLabel)
        }
      } else if (buffering) {
        PlayerStatusPill {
          // the native indicator, sized as the 15dp icon in the 2x pill with the player's 1.75dp
          // icon stroke: at 20dp it outweighed the 13sp label beside it.
          CircularProgressIndicator(Modifier.size(14.dp), color = Color.White, strokeWidth = 1.75.dp, trackColor = Color.Transparent)
          PlayerStatusText(bufferingLabel)
        }
      }
    }
    AnimatedVisibility(
      visible = adjusting,
      enter = fadeIn(adjustFade),
      exit = fadeOut(adjustFade),
    ) {
      // the last level stays drawn while the pill fades out.
      val kept = remember { arrayOfNulls<PlayerAdjustLevel>(1) }
      currentAdjust()?.let { kept[0] = it }
      kept[0]?.let { PlayerAdjustLevelPill(it) }
    }
  }
}

/** Skip backward, Play, Pause or Replay, and skip forward, centered over the video. */
@Composable
fun PlayerTransport(
  isPlaying: Boolean,
  ended: Boolean,
  canSeek: Boolean,
  visible: Boolean,
  layout: PlayerLayoutMetrics,
  onTogglePlay: () -> Unit,
  onSeekBy: (Double) -> Unit,
  modifier: Modifier = Modifier,
  skipBackward: SkipInterval = SkipInterval.default,
  skipForward: SkipInterval = SkipInterval.default,
  onWake: () -> Unit = {},
) {
  val seekIcon = (layout.seekButtonSize * 0.5).toInt().dp
  val playIcon = (layout.playButtonSize * 0.42).toInt().dp
  Row(
    modifier,
    horizontalArrangement = Arrangement.spacedBy(layout.transportGap.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    PlayerChromeButton(
      contentDescription = stringResource(R.string.player_back_seconds, skipBackward.rawValue),
      onClick = { onSeekBy(-skipBackward.seconds) },
      size = layout.seekButtonSize.dp,
      visible = visible,
      enabled = canSeek,
      onWake = onWake,
    ) {
      PlayerSeekIntervalIcon(forward = false, seconds = skipBackward.rawValue, size = seekIcon)
    }
    PlayerChromeButton(
      contentDescription = stringResource(
        when {
          isPlaying -> R.string.player_pause
          ended -> R.string.player_replay
          else -> R.string.player_play
        },
      ),
      onClick = onTogglePlay,
      size = layout.playButtonSize.dp,
      visible = visible,
      onWake = onWake,
      // play and pause are the player's primary action, firmer than the seek ticks beside them.
      haptic = HapticFeedback.impact,
    ) {
      when {
        isPlaying -> PlayerIconView(PlayerIcon.pause, size = playIcon)
        ended -> PlayerIconView(PlayerIcon.replay, size = playIcon - 2.dp)
        // the triangle's optical center sits right of its box.
        else -> PlayerIconView(PlayerIcon.play, Modifier.padding(start = 3.dp), size = playIcon)
      }
    }
    PlayerChromeButton(
      contentDescription = stringResource(R.string.player_forward_seconds, skipForward.rawValue),
      onClick = { onSeekBy(skipForward.seconds) },
      size = layout.seekButtonSize.dp,
      visible = visible,
      enabled = canSeek,
      onWake = onWake,
    ) {
      PlayerSeekIntervalIcon(forward = true, seconds = skipForward.rawValue, size = seekIcon)
    }
  }
}

/**
 * The bottom bar: the metadata line and title on the leading edge, the
 * utility circles on the trailing edge, and the timeline with its clocks.
 * The title and circles stack only in very narrow portrait windows or at
 * large text sizes.
 */
@Composable
fun PlayerBottomBar(
  state: PlayerChromeState,
  timeline: PlayerTimelineState,
  actions: PlayerChromeActions,
  layout: PlayerLayoutMetrics,
  controlsVisible: Boolean,
  secondaryVisible: Boolean,
  modifier: Modifier = Modifier,
  speedMenuOpen: Boolean = false,
  windowHeight: Dp = 400.dp,
  previewAspect: Float = 16f / 9f,
  scrubPreview: (@Composable BoxScope.(time: Double) -> Unit)? = null,
  onScrubbingChange: (Boolean) -> Unit = {},
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val timelineAlpha by animateFloatAsState(
    targetValue = if (controlsVisible) 1f else 0f,
    animationSpec = PlayerMotion.ease(if (controlsVisible) PlayerMotion.chromeIn else PlayerMotion.chromeOut),
    label = "timeline row",
  )
  Column(
    modifier
      .fillMaxWidth()
      .padding(horizontal = layout.horizontalInset.dp)
      .padding(bottom = layout.chromeBottomPadding.dp),
  ) {
    val utilities: @Composable () -> Unit = {
      PlayerUtilities(
        state = state,
        actions = actions,
        layout = layout,
        visible = secondaryVisible,
        speedMenuOpen = speedMenuOpen,
      )
    }
    // the row overlaps the timeline's touch row by 4dp, as expo's -4 bottom margin.
    if (layout.stackTitleAndTools) {
      Column(Modifier.overlapBelow(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PlayerIdentity(state.metadata, layout, secondaryVisible)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { utilities() }
      }
    } else {
      Row(Modifier.overlapBelow(4.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PlayerIdentity(state.metadata, layout, secondaryVisible, Modifier.weight(1f).padding(bottom = 6.dp))
        utilities()
      }
    }
    PlayerTimelineRow(
      state = timeline,
      inline = layout.inlineSideTimes,
      onScrubBegin = {
        onScrubbingChange(true)
        actions.onScrubBegin(it)
      },
      onScrub = actions.onScrub,
      onScrubEnd = {
        onScrubbingChange(false)
        actions.onScrubEnd(it)
      },
      onSeekBy = actions.onSeekBy,
      onToggleTimeDisplay = actions.onToggleTimeDisplay,
      visible = controlsVisible,
      tablet = layout.tablet,
      windowHeight = windowHeight,
      previewAspect = previewAspect,
      scrubPreview = scrubPreview,
      modifier = Modifier
        .graphicsLayer { alpha = if (reduceMotion) (if (controlsVisible) 1f else 0f) else timelineAlpha },
    )
  }
}

/** The 14sp metadata line (`S1 E2 · Episode title` or the year) above the show or movie name. */
@Composable
fun PlayerIdentity(
  metadata: PlayerMetadata,
  layout: PlayerLayoutMetrics,
  visible: Boolean,
  modifier: Modifier = Modifier,
) {
  val alpha by animateFloatAsState(
    targetValue = if (visible) 1f else 0f,
    animationSpec = PlayerMotion.ease(if (visible) PlayerMotion.secondaryIn else PlayerMotion.secondaryOut),
    label = "identity",
  )
  Column(
    modifier.graphicsLayer { this.alpha = alpha },
    verticalArrangement = Arrangement.spacedBy(3.dp),
  ) {
    metadata.metadataLine?.let { line ->
      Text(line, style = PlayerType.metadata, color = PlayerColors.metadata, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Text(
      metadata.title,
      modifier = Modifier.semantics { heading() },
      style = PlayerType.title(layout.titleFontSize.toFloat(), layout.titleLineHeight.toFloat()),
      color = Color.White,
      maxLines = layout.titleMaxLines,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

/**
 * The trailing utility circles: Next episode (first, so the others keep
 * their places), Chapters, Video framing, Playback speed, and Audio &
 * subtitles (white while subtitles are on).
 */
@Composable
fun PlayerUtilities(
  state: PlayerChromeState,
  actions: PlayerChromeActions,
  layout: PlayerLayoutMetrics,
  visible: Boolean,
  modifier: Modifier = Modifier,
  speedMenuOpen: Boolean = false,
) {
  val size = layout.chromeButtonSize.dp
  val icon = layout.chromeIconSize.dp
  val expanded = stringResource(R.string.player_expanded)
  val collapsed = stringResource(R.string.player_collapsed)
  Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    state.nextEpisodeName?.let { name ->
      PlayerChromeButton(
        contentDescription = stringResource(R.string.player_next_episode, name),
        onClick = actions.onPlayNext,
        haptic = HapticFeedback.impact,
        size = size,
        visible = visible,
        onWake = actions.onShowChrome,
      ) {
        PlayerIconView(PlayerIcon.skipForward, size = icon)
      }
    }
    if (state.hasChapters) {
      PlayerChromeButton(
        contentDescription = stringResource(R.string.player_chapters),
        stateDescription = if (state.openDrawer == PlayerDrawerPanel.chapters) expanded else collapsed,
        onClick = { actions.onToggleDrawer(PlayerDrawerPanel.chapters) },
        on = state.openDrawer == PlayerDrawerPanel.chapters,
        size = size,
        visible = visible,
        onWake = actions.onShowChrome,
      ) {
        PlayerIconView(PlayerIcon.listVideo, size = icon)
      }
    }
    state.framing?.let { framing ->
      PlayerChromeButton(
        contentDescription = stringResource(R.string.player_framing, framingLabel(framing), framingLabel(framing.next)),
        onClick = actions.onCycleFraming,
        // fit is the default; fill and stretch read as on.
        on = framing != PlayerFraming.fit,
        size = size,
        visible = visible,
        onWake = actions.onShowChrome,
      ) {
        PlayerIconView(framing.icon, size = icon)
      }
    }
    state.speed?.let { speed ->
      PlayerSpeedMenu(
        state = speed,
        open = speedMenuOpen,
        onOpenChange = actions.onSpeedMenuOpenChange,
        onSelect = actions.onSelectSpeed,
        size = size,
        iconSize = icon,
        visible = visible,
        onWake = actions.onShowChrome,
      )
    }
    if (state.hasTracks) {
      val subtitles = stringResource(if (state.subtitlesOn) R.string.player_subtitles_on else R.string.player_subtitles_off)
      PlayerChromeButton(
        contentDescription = stringResource(R.string.player_tracks),
        stateDescription = "$subtitles, ${if (state.openDrawer == PlayerDrawerPanel.tracks) expanded else collapsed}",
        onClick = { actions.onToggleDrawer(PlayerDrawerPanel.tracks) },
        size = size,
        visible = visible,
        // on while its drawer is open or subtitles show, as expo.
        on = state.subtitlesOn || state.openDrawer == PlayerDrawerPanel.tracks,
        onWake = actions.onShowChrome,
      ) {
        PlayerIconView(PlayerIcon.captions, size = icon + 1.dp)
      }
    }
  }
}

@Composable
private fun framingLabel(framing: PlayerFraming): String = stringResource(
  when (framing) {
    PlayerFraming.fit -> R.string.player_framing_fit
    PlayerFraming.fill -> R.string.player_framing_fill
    PlayerFraming.stretch -> R.string.player_framing_stretch
  },
)

// previews: a landscape phone with fake values, so the layout checks in the ide.

internal object PlayerPreviewData {
  val metadata = PlayerMetadata.build(title = "Severance", episodeTitle = "Good News About Hell", episodeCode = "S1 E1")
  val chapters = listOf(
    PlayerChapter("Cold open", 0.0),
    PlayerChapter("Lumon", 610.0),
    PlayerChapter("The break room", 1650.0),
    PlayerChapter("Credits", 3120.0),
  )
  val timeline = PlayerTimelineState(
    currentTime = 1312.0,
    duration = 3300.0,
    buffered = 1600.0,
    chapters = chapters,
    segments = listOf(SkipSegment(SkipSegment.Kind.intro, 40.0, 130.0, SkipSegment.Source.jellyfin)),
  )
  val chrome = PlayerChromeState(
    metadata = metadata,
    controlsVisible = true,
    live = true,
    isPlaying = true,
    ended = false,
    canSeek = true,
    nextEpisodeName = "Half Loop",
    hasChapters = true,
    framing = PlayerFraming.fit,
    speed = PlayerSpeedState(1.0, PlayerTimelineMath.speeds),
    hasTracks = true,
    subtitlesOn = true,
  )
  val actions = PlayerChromeActions(onClose = {}, onTogglePlay = {}, onSeekBy = {})
  val upNext = PlayerUpNextState(
    mode = PlayerUpNextMode.upNext,
    line = "S1 E2 · Half Loop",
    episodeName = "Half Loop",
    countdown = PlayerCountdownState(total = 10.0, remaining = 6.0, anchor = Instant.EPOCH, running = false),
    inCredits = true,
  )
}

@Preview(name = "Player chrome", widthDp = 852, heightDp = 393, showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun PlayerChromePreview() {
  NavigatorTheme(darkTheme = true) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF2B3A44))) {
      val layout = rememberPlayerLayoutMetrics(maxWidth, maxHeight)
      PlayerGestureLayer(onTap = {}, onDoubleTap = { _, _ -> })
      PlayerChrome(
        state = PlayerPreviewData.chrome.copy(speedBoost = true),
        timeline = PlayerPreviewData.timeline,
        actions = PlayerPreviewData.actions,
        layout = layout,
        windowHeight = maxHeight,
      )
      PlayerSkipPill(
        prompt = PlayerSkipPromptState(SkipSegment.Kind.intro, undo = false),
        visible = true,
        anchor = layout.skipAnchor,
        onClick = {},
      )
      PlayerSubtitleText(
        text = "Please try to enjoy each fact equally.",
        fontSize = layout.subtitleFontSize.dp,
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .padding(bottom = layout.subtitleRaisedBottom.dp),
      )
    }
  }
}

@Preview(name = "Player chrome, portrait", widthDp = 393, heightDp = 852, showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun PlayerChromePortraitPreview() {
  NavigatorTheme(darkTheme = true) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF2B3A44))) {
      val layout = rememberPlayerLayoutMetrics(maxWidth, maxHeight)
      PlayerChrome(
        state = PlayerPreviewData.chrome.copy(isPlaying = false, buffering = true),
        timeline = PlayerPreviewData.timeline.copy(showTotalDuration = true),
        actions = PlayerPreviewData.actions,
        layout = layout,
        windowHeight = maxHeight,
      )
      PlayerUpNextCard(
        state = PlayerPreviewData.upNext,
        tablet = layout.tablet,
        availableWidth = maxWidth - (layout.skipAnchor.trailing * 2).dp,
        onPlayNext = {},
        onDismiss = {},
        onStop = {},
        modifier = Modifier
          .align(Alignment.BottomEnd)
          .padding(end = layout.skipAnchor.trailing.dp, bottom = (layout.skipAnchor.centerFromBottom + 80).dp),
      )
    }
  }
}

/** Lays the content out [amount] shorter at the bottom, so what follows rises under it, as a negative margin. */
internal fun Modifier.overlapBelow(amount: Dp): Modifier = layout { measurable, constraints ->
  val placeable = measurable.measure(constraints)
  val overlap = amount.roundToPx().coerceAtMost(placeable.height)
  layout(placeable.width, placeable.height - overlap) { placeable.place(0, 0) }
}
