package app.navigator.ui.player.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.SkipSegment
import app.navigator.core.player.PlayerSkipAnchor
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.ArtworkImage
import app.navigator.ui.components.cardButton
import app.navigator.ui.components.glassShadow
import app.navigator.ui.theme.NavigatorTheme
import java.time.Instant
import kotlinx.coroutines.delay

/**
 * Places a control at the layout's thumb anchor: its trailing edge
 * [trailing] from the parent's end and its vertical center [centerFromBottom]
 * above the parent's bottom. Use after `Modifier.align(Alignment.BottomEnd)`
 * in a full-screen Box.
 */
fun Modifier.playerAnchored(trailing: Dp, centerFromBottom: Dp): Modifier =
  this
    .padding(end = trailing)
    .layout { measurable, constraints ->
      val placeable = measurable.measure(constraints)
      // extra room below, so the bottom-aligned box puts the center on the anchor.
      val below = (centerFromBottom.roundToPx() - placeable.height / 2).coerceAtLeast(0)
      layout(placeable.width, placeable.height + below) { placeable.place(0, 0) }
    }

// parity: player.skip-segments
/** The pill label for each skip kind, in sentence case. */
@Composable
fun skipLabel(kind: SkipSegment.Kind): String = stringResource(
  when (kind) {
    SkipSegment.Kind.intro -> R.string.player_skip_intro
    SkipSegment.Kind.recap -> R.string.player_skip_recap
    SkipSegment.Kind.credits -> R.string.player_skip_credits
    SkipSegment.Kind.preview -> R.string.player_skip_preview
    SkipSegment.Kind.commercial -> R.string.player_skip_ad
  },
)

/**
 * "Skip intro" in a capsule, which turns into "Undo" for 5 seconds after an
 * auto-skip. It stays composed while its prompt exists and fades with
 * [visible], entering from 96% at its trailing edge (a fade alone with
 * reduce motion). Sized by the thumb [anchor]: 40dp tall on a phone, 45 on
 * a tablet. Place it with [playerAnchored].
 */
@Composable
fun PlayerSkipPill(
  prompt: PlayerSkipPromptState,
  visible: Boolean,
  anchor: PlayerSkipAnchor,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  onWake: () -> Unit = {},
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val label = if (prompt.undo) stringResource(R.string.player_undo) else skipLabel(prompt.kind)
  val spoken = if (prompt.undo) stringResource(R.string.player_undo_skip) else label
  val scale by animateFloatAsState(
    targetValue = if (visible || reduceMotion) 1f else 0.96f,
    animationSpec = PlayerMotion.ease(if (visible) 240 else 160),
    label = "skip pill scale",
  )
  PlayerChromePill(
    contentDescription = spoken,
    onClick = onClick,
    modifier = modifier.graphicsLayer {
      scaleX = scale
      scaleY = scale
      transformOrigin = TransformOrigin(1f, 0.5f)
    },
    height = anchor.pillHeight.dp,
    visible = visible,
    fadeInMillis = 240,
    onWake = onWake,
  ) {
    // the contextual icon cross-fade: from 25%, on the 0.3 s spring; a fade with reduce motion.
    AnimatedContent(
      targetState = prompt.undo,
      transitionSpec = {
        if (reduceMotion) {
          fadeIn(PlayerMotion.ease(200)) togetherWith fadeOut(PlayerMotion.ease(200))
        } else {
          (fadeIn(PlayerMotion.ease(300)) + scaleIn(app.navigator.ui.theme.Motion.spring(0.3f), initialScale = 0.25f)) togetherWith
            (fadeOut(PlayerMotion.ease(300)) + scaleOut(app.navigator.ui.theme.Motion.spring(0.3f), targetScale = 0.25f))
        }
      },
      label = "skip icon",
    ) { undo ->
      if (undo) {
        PlayerIconView(PlayerIcon.replay, size = (anchor.fontSize * 1.13).toInt().dp, strokeWidth = 2.75f)
      } else {
        PlayerIconView(PlayerIcon.chevronsRight, size = anchor.iconSize.dp, strokeWidth = anchor.iconStroke.toFloat())
      }
    }
    Text(label, style = PlayerType.skipPill(anchor.fontSize.toFloat()), color = Color.White, maxLines = 1, softWrap = false)
  }
}

// parity: player.up-next
/** Card sizes from `PlayerUpNextCard` in `PlayerUpNext.swift`. */
object PlayerUpNextMetrics {
  val padding: Dp = 14.dp
  val stillRadius: Dp = 12.dp

  /** Concentric with the still: its radius plus the padding. */
  val radius: Dp = stillRadius + padding
  val phoneWidth: Dp = 352.dp
  val tabletWidth: Dp = 400.dp
  val phoneStill: Dp = 128.dp
  val tabletStill: Dp = 152.dp
  val glyph: Dp = 40.dp
  const val ringWidth: Float = 2.5f
}

/**
 * The next episode, offered from the credits: the caption ("Up next", or
 * "Play next" with autoplay off), "S1 E3 · Title" and a text button, with
 * the still and a play button on the trailing side, where the thumb rests.
 * With a countdown, a ring around the play glyph drains; with reduce
 * motion the ring holds full and a "Plays in 8 s" label counts instead.
 *
 * In [PlayerUpNextMode.stillWatching] it is the ask-if-still-watching
 * prompt: "Still watching?" with Continue and Stop, and no countdown.
 *
 * The card blurs the video under a dark veil ([videoGlass]), or is opaque
 * where it cannot. It fades itself with [opacity]: one layer over the card
 * and its shadow would cut the shadow off at the card's edge until the fade
 * ends.
 */
@Composable
fun PlayerUpNextCard(
  state: PlayerUpNextState,
  tablet: Boolean,
  availableWidth: Dp,
  onPlayNext: () -> Unit,
  onDismiss: () -> Unit,
  onStop: () -> Unit,
  modifier: Modifier = Modifier,
  opacity: () -> Float = { 1f },
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  val stillWatching = state.mode == PlayerUpNextMode.stillWatching
  val countdown = if (stillWatching) null else state.countdown
  val caption = stringResource(
    when (state.mode) {
      PlayerUpNextMode.stillWatching -> R.string.player_still_watching
      PlayerUpNextMode.playNext -> R.string.player_play_next
      PlayerUpNextMode.upNext -> if (countdown == null) R.string.player_play_next else R.string.player_up_next
    },
  )
  val now = rememberCountdownClock(countdown, tick = if (reduceMotion) 250 else 0)
  val shape = RoundedCornerShape(PlayerUpNextMetrics.radius)
  val width = minOf(availableWidth, if (tablet) PlayerUpNextMetrics.tabletWidth else PlayerUpNextMetrics.phoneWidth)

  Row(
    modifier
      .width(width)
      .glassShadow(PlayerUpNextMetrics.radius, alpha = opacity)
      .graphicsLayer { alpha = opacity() }
      .clip(shape)
      .videoGlass(veil = PlayerColors.drawerGlass, fallback = PlayerColors.drawerFill)
      .padding(PlayerUpNextMetrics.padding)
      .semantics { paneTitle = caption },
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
          caption,
          modifier = Modifier.semantics { heading() },
          style = PlayerType.upNextCaption,
          color = Color.White.copy(alpha = 0.7f),
          maxLines = 1,
        )
        if (reduceMotion && countdown != null) {
          Spacer(Modifier.weight(1f))
          Text(
            stringResource(R.string.player_plays_in, countdown.seconds(now)),
            // the play button reads the same value.
            modifier = Modifier.clearAndSetSemantics { },
            style = PlayerType.upNextTimer,
            color = Color.White.copy(alpha = 0.7f),
            maxLines = 1,
          )
        }
      }
      Text(
        state.line,
        modifier = Modifier.padding(top = 2.dp),
        style = PlayerType.upNextTitle,
        color = Color.White,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (stillWatching) {
          PlayerUpNextTextButton(stringResource(R.string.player_continue), prominent = true, onClick = onPlayNext)
          PlayerUpNextTextButton(stringResource(R.string.player_stop), onClick = onStop)
        } else {
          PlayerUpNextTextButton(
            stringResource(if (state.inCredits) R.string.player_watch_credits else R.string.player_cancel),
            onClick = onDismiss,
          )
        }
      }
    }
    PlayerUpNextPlay(state, countdown, now, tablet, reduceMotion, onPlayNext)
  }
}

/** The still with a play glyph in a draining ring. */
@Composable
private fun PlayerUpNextPlay(
  state: PlayerUpNextState,
  countdown: PlayerCountdownState?,
  now: Instant,
  tablet: Boolean,
  reduceMotion: Boolean,
  onPlayNext: () -> Unit,
) {
  val stillWidth = if (tablet) PlayerUpNextMetrics.tabletStill else PlayerUpNextMetrics.phoneStill
  val stillShape = RoundedCornerShape(PlayerUpNextMetrics.stillRadius)
  val label = stringResource(R.string.player_next_episode, state.episodeName)
  val seconds = countdown?.takeIf { it.running }?.seconds(now)
  val timer = seconds?.let { pluralStringResource(R.plurals.player_plays_in_spoken, it, it) }
  Box(
    Modifier
      .size(stillWidth, (stillWidth.value * 9 / 16).toInt().dp)
      // a media still presses like a card: 0.97, no ripple.
      .cardButton(onClick = onPlayNext, haptic = HapticFeedback.impact)
      .clip(stillShape)
      .border(1.dp, Color.White.copy(alpha = 0.1f), stillShape)
      .semantics {
        contentDescription = label
        role = Role.Button
        if (timer != null) stateDescription = timer
      },
    contentAlignment = Alignment.Center,
  ) {
    ArtworkImage(
      sources = state.stillSources,
      modifier = Modifier.fillMaxSize(),
      placeholder = Color.White.copy(alpha = 0.08f),
      identity = state.episodeName,
      symbol = false,
      outline = false,
    )
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.24f)))
    Box(
      Modifier
        .size(PlayerUpNextMetrics.glyph)
        .clip(CircleShape)
        .background(Color.Black.copy(alpha = 0.36f)),
      contentAlignment = Alignment.Center,
    ) {
      if (countdown != null) {
        val fraction = if (reduceMotion) 1f else countdown.fraction(now).toFloat()
        Canvas(Modifier.fillMaxSize()) {
          val stroke = PlayerUpNextMetrics.ringWidth.dp.toPx()
          val inset = stroke / 2
          val arcSize = Size(size.width - stroke, size.height - stroke)
          drawArc(Color.White.copy(alpha = 0.26f), 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
          drawArc(Color.White, -90f, 360f * fraction, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        }
      }
      // the triangle's optical center sits right of its box.
      PlayerIconView(PlayerIcon.play, Modifier.padding(start = 2.dp), size = 16.dp)
    }
  }
}

/**
 * The wall clock for a running countdown: every frame for the ring, or
 * every [tick] milliseconds for the reduce motion label. Still when the
 * countdown is paused or missing.
 */
@Composable
private fun rememberCountdownClock(countdown: PlayerCountdownState?, tick: Int): Instant {
  var now by remember { mutableStateOf(Instant.now()) }
  LaunchedEffect(countdown, tick) {
    now = Instant.now()
    if (countdown == null || !countdown.running) return@LaunchedEffect
    while (true) {
      if (tick > 0) delay(tick.toLong()) else withFrameMillis { }
      now = Instant.now()
    }
  }
  return now
}

/**
 * A text button in the card: white for the main choice, a faint fill
 * otherwise. A 32dp capsule in a 48dp target, with a bounded ripple
 * (Android action buttons ripple and do not scale).
 */
@Composable
private fun PlayerUpNextTextButton(title: String, onClick: () -> Unit, prominent: Boolean = false) {
  val haptics = LocalHaptics.current
  val interaction = remember { MutableInteractionSource() }
  Box(
    Modifier
      .heightIn(min = 48.dp)
      .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
        // the white main choice starts playback; the others only change the card.
        haptics.play(if (prominent) HapticFeedback.impact else HapticFeedback.selection)
        onClick()
      },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier
        .heightIn(min = 32.dp)
        .clip(CircleShape)
        .background(if (prominent) Color.White else Color.White.copy(alpha = 0.16f))
        .indication(interaction, ripple(bounded = true, color = if (prominent) Color.Black else Color.White))
        .padding(horizontal = 14.dp),
      contentAlignment = Alignment.Center,
    ) {
      Text(title, style = PlayerType.upNextAction, color = if (prominent) Color.Black else Color.White, maxLines = 1)
    }
  }
}
