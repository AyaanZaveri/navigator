package app.navigator.ui.player.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.SkipSegment
import app.navigator.core.player.PlayerClockFormat
import app.navigator.core.player.PlayerTimelineMath
import app.navigator.platform.LocalHaptics
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.textShadow
import kotlinx.coroutines.delay

/** Sizes of the pill timeline, from `PlayerTimelineView.swift`. */
object PlayerTimelineMetrics {
  val hitHeight: Dp = 44.dp
  val restTrack: Dp = 7.dp
  val activeTrack: Dp = 11.dp

  /** The preview image's bottom sits this far above the hit area's bottom, clear of the finger. */
  val previewBottom: Dp = 88.dp
  val previewRadiusPhone: Dp = 12.dp
  val previewRadiusTablet: Dp = 16.dp
  val previewInsetPhone: Dp = 8.dp
  val previewInsetTablet: Dp = 12.dp
  val previewGroupGap: Dp = 6.dp
  /** Shared placeholder delay before showing a loading sweep or stale indicator (DESIGN.md). */
  const val loadingDelayMillis: Long = 180L

  /** Segment ranges as fractions of the runtime. */
  fun segmentRanges(segments: List<SkipSegment>, duration: Double): List<ClosedFloatingPointRange<Double>> {
    if (duration <= 0) return emptyList()
    return segments.mapNotNull { segment ->
      val start = (segment.start / duration).coerceIn(0.0, 1.0)
      val end = (segment.end / duration).coerceIn(0.0, 1.0)
      if (end > start) start..end else null
    }
  }
}

/**
 * The pill timeline: a 7dp track that grows to 11dp while held, the
 * buffered range, faint skip segment ranges, a square-ended progress fill
 * and chapter notches, with no thumb dot (mobile DESIGN.md).
 *
 * Pressing gives the rail press haptic and calls [onScrubBegin]; dragging
 * calls [onScrub] once per second of video and ticks on each chapter notch
 * crossed; release calls [onScrubEnd] with the commit time. While held, a
 * preview floats 88dp above the bar: the [scrubPreview] frame slot (a gray
 * shape until a frame shows) when [PlayerTimelineState.previewsEnabled],
 * otherwise a small time bubble.
 *
 * While [visible] is false the bar takes no touches but stays reachable by
 * TalkBack, which adjusts it in 10 second steps through [onSeekBy].
 */
@Composable
fun PlayerTimeline(
  state: PlayerTimelineState,
  onScrubBegin: (Double) -> Unit,
  onScrub: (Double) -> Unit,
  onScrubEnd: (Double?) -> Unit,
  onSeekBy: (Double) -> Unit,
  modifier: Modifier = Modifier,
  visible: Boolean = true,
  tablet: Boolean = false,
  windowHeight: Dp = 400.dp,
  previewAspect: Float = 16f / 9f,
  scrubPreview: (@Composable BoxScope.(time: Double) -> Unit)? = null,
) {
  val haptics = LocalHaptics.current
  val reduceMotion = NavigatorTheme.reduceMotion
  val density = LocalDensity.current
  val duration = maxOf(0.0, state.duration)
  val playback = if (duration > 0) (state.currentTime / duration).coerceIn(0.0, 1.0) else 0.0
  val buffered = if (duration > 0) (state.buffered / duration).coerceIn(0.0, 1.0) else 0.0
  val marks = remember(state.chapters, duration) { PlayerTimelineMath.chapterMarks(state.chapters, duration) }
  val ranges = remember(state.segments, duration) { PlayerTimelineMetrics.segmentRanges(state.segments, duration) }

  var widthPx by remember { mutableIntStateOf(0) }
  var holding by remember { mutableStateOf(false) }
  var fraction by remember { mutableDoubleStateOf(0.0) }
  var scrubSecondTime by remember { mutableDoubleStateOf(0.0) }
  val track by animateDpAsState(
    targetValue = if (holding) PlayerTimelineMetrics.activeTrack else PlayerTimelineMetrics.restTrack,
    animationSpec = if (reduceMotion) snap() else PlayerMotion.ease(if (holding) 110 else 150),
    label = "timeline track",
  )
  val previewAlpha by animateFloatAsState(
    targetValue = if (holding && widthPx > 0) 1f else 0f,
    animationSpec = Motion.systemEaseOut(if (holding) 150 else 100),
    label = "scrub preview alpha",
  )
  val previewScale = remember { Animatable(1f) }
  LaunchedEffect(holding, reduceMotion) {
    if (reduceMotion) {
      previewScale.snapTo(1f)
    } else if (holding) {
      previewScale.snapTo(0.92f)
      previewScale.animateTo(1f, Motion.systemEaseOut(150))
    }
    // exit is opacity-only: keep scale at 1f while previewAlpha fades out.
  }
  val interactive = state.canSeek && duration > 0 && visible
  val latestDuration by rememberUpdatedState(duration)
  val latestMarks by rememberUpdatedState(marks)
  val begin by rememberUpdatedState(onScrubBegin)
  val scrub by rememberUpdatedState(onScrub)
  val end by rememberUpdatedState(onScrubEnd)

  val timelineLabel = stringResource(R.string.player_timeline)
  val value = stringResource(R.string.player_timeline_value, PlayerClockFormat.spoken(state.currentTime), PlayerClockFormat.spoken(duration))
  val backLabel = stringResource(R.string.player_seek_back_action)
  val forwardLabel = stringResource(R.string.player_seek_forward_action)

  Box(
    modifier = modifier
      .fillMaxWidth()
      .height(PlayerTimelineMetrics.hitHeight)
      .testTag("player-timeline")
      .onSizeChanged { widthPx = it.width }
      .semantics {
        contentDescription = timelineLabel
        stateDescription = value
        progressBarRangeInfo = ProgressBarRangeInfo(playback.toFloat(), 0f..1f)
        if (state.canSeek && duration > 0) {
          // talkback's adjust gestures move 10 seconds, the swift adjustable action.
          setProgress { target ->
            onSeekBy(if (target >= playback) PlayerTimelineMath.seekStep else -PlayerTimelineMath.seekStep)
            true
          }
          customActions = listOf(
            CustomAccessibilityAction(backLabel) { onSeekBy(-PlayerTimelineMath.seekStep); true },
            CustomAccessibilityAction(forwardLabel) { onSeekBy(PlayerTimelineMath.seekStep); true },
          )
        }
      }
      .then(
        if (interactive) {
          Modifier.pointerInput(Unit) {
            fun fractionAt(x: Float): Double {
              val w = size.width.toFloat()
              if (w <= 0f) return 0.0
              return (x / w).toDouble().coerceIn(0.0, 1.0)
            }
            awaitEachGesture {
              val down = awaitFirstDown(requireUnconsumed = false)
              down.consume()
              val first = fractionAt(down.position.x)
              holding = true
              fraction = first
              var segment = PlayerTimelineMath.chapterSegment(first, latestMarks)
              var lastSecond = (first * latestDuration).toInt()
              val firstTarget = PlayerTimelineMath.seekTarget(latestDuration, first) ?: 0.0
              scrubSecondTime = firstTarget
              haptics.play(HapticFeedback.railPress)
              begin(firstTarget)
              while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                change.consume()
                val next = fractionAt(change.position.x)
                fraction = next
                val nextSegment = PlayerTimelineMath.chapterSegment(next, latestMarks)
                if (nextSegment != segment) {
                  segment = nextSegment
                  haptics.play(HapticFeedback.railDot)
                }
                val second = (next * latestDuration).toInt()
                if (second != lastSecond) {
                  lastSecond = second
                  val target = PlayerTimelineMath.seekTarget(latestDuration, next) ?: 0.0
                  scrubSecondTime = target
                  scrub(target)
                }
              }
              holding = false
              // the drop marks the seek landing, the pair to the press on touch-down.
              haptics.play(HapticFeedback.drop)
              end(PlayerTimelineMath.seekTarget(latestDuration, fraction))
            }
          }
        } else {
          Modifier
        },
      ),
    contentAlignment = Alignment.CenterStart,
  ) {
    Canvas(
      Modifier
        .fillMaxWidth()
        .height(track),
    ) {
      val w = size.width
      val h = size.height
      if (w <= 0f) return@Canvas
      val pill = Path().apply {
        addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, w, h, CornerRadius(h / 2, h / 2)))
      }
      clipPath(pill) {
        drawRect(PlayerColors.track)
        drawRect(PlayerColors.trackLoaded, size = Size(w * buffered.toFloat(), h))
        // intros, credits and the rest, under the fill.
        for (range in ranges) {
          val x = (range.start * w).toFloat()
          val rw = maxOf(2f, ((range.endInclusive - range.start) * w).toFloat())
          drawRect(Color.White.copy(alpha = 0.2f), topLeft = Offset(x, 0f), size = Size(rw, h))
        }
        // the fill ends square inside the rounded track; read fraction in draw so drags do not recompose.
        val shown = if (holding) fraction else playback
        drawRect(Color.White, size = Size(w * shown.toFloat(), h))
        val notch = 2.dp.toPx()
        for (mark in marks) {
          drawRect(Color.Black.copy(alpha = 0.55f), topLeft = Offset((mark * w).toFloat() - notch / 2, 0f), size = Size(notch, h))
        }
      }
    }

    if ((holding || previewAlpha > 0f) && widthPx > 0) {
      val trackWidth = with(density) { widthPx.toDp() }
      val edgeInset = if (tablet) PlayerTimelineMetrics.previewInsetTablet else PlayerTimelineMetrics.previewInsetPhone
      if (state.previewsEnabled && scrubPreview != null) {
        val previewSize = PlayerTimelineMath.scrubPreviewSize(
          trackWidth = trackWidth.value.toDouble(),
          windowHeight = windowHeight.value.toDouble(),
          frameWidth = previewAspect.toDouble(),
          frameHeight = 1.0,
        )
        val cornerRadius = if (tablet) PlayerTimelineMetrics.previewRadiusTablet else PlayerTimelineMetrics.previewRadiusPhone
        val shape = RoundedCornerShape(cornerRadius)
        // the pill sits at 56dp (hitHeight + 12dp), putting the image bottom right at 88dp.
        val groupBottomOffset = PlayerTimelineMetrics.hitHeight + 12.dp
        Column(
          modifier = Modifier
            .align(Alignment.BottomStart)
            .wrapContentSize(Alignment.BottomStart, unbounded = true)
            // read fraction in placement so dragging moves the group without recomposing it.
            .offset {
              val left = PlayerTimelineMath.scrubTooltipOffset(
                fraction = fraction,
                trackWidth = trackWidth.value.toDouble(),
                tooltipWidth = previewSize.width,
                inset = edgeInset.value.toDouble(),
              )
              IntOffset(left.dp.roundToPx(), -groupBottomOffset.roundToPx())
            }
            .graphicsLayer {
              alpha = previewAlpha
              scaleX = previewScale.value
              scaleY = previewScale.value
              transformOrigin = TransformOrigin(0.5f, 1f)
            }
            .width(previewSize.width.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          if (state.chapters.isNotEmpty()) {
            // before the first chapter, its title shows, as on ios.
            val chapter = PlayerTimelineMath.activeChapterIndex(state.chapters, scrubSecondTime) ?: 0
            Crossfade(
              targetState = chapter,
              animationSpec = if (reduceMotion) snap() else Motion.systemEaseOut(120),
              label = "scrub chapter title",
            ) { index ->
              // number untitled chapters, so the scrub label matches the drawer, iOS and desktop.
              val title = state.chapters.getOrNull(index)?.title?.trim()?.ifEmpty { stringResource(R.string.player_chapter_number, index + 1) }
              // crossfade lines its contents up at the start and is as wide as the longest. at the full
              // preview width each title stays centered, and none moves when the other one leaves.
              Box(
                Modifier
                  .fillMaxWidth()
                  // the gap sits inside the fading layer, which would cut the shadow off at the text's edge.
                  .padding(top = 2.dp, bottom = PlayerTimelineMetrics.previewGroupGap),
                contentAlignment = Alignment.Center,
              ) {
                Text(
                  text = title.orEmpty(),
                  style = PlayerType.status.copy(shadow = textShadow(alpha = 0.65f, radius = 3.dp, offsetY = 1.dp)),
                  color = Color.White,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  textAlign = TextAlign.Center,
                )
              }
            }
          }
          Box(
            Modifier
              .size(previewSize.width.dp, previewSize.height.dp)
              .clip(shape)
              .background(Color(180, 180, 180).copy(alpha = 0.24f))
              // a one-pixel hairline, as the swift 1 / displayScale stroke.
              .border(1.dp / density.density, Color.White.copy(alpha = 0.28f), shape)
              .testTag("player-scrub-preview"),
          ) {
            scrubPreview(scrubSecondTime)
          }
          // separate glass time pill centered under the image; exact finger time in tabular figures.
          Box(
            Modifier
              .padding(top = PlayerTimelineMetrics.previewGroupGap)
              .clip(CircleShape)
              .videoGlass(veil = PlayerColors.statusGlass, fallback = PlayerColors.statusFill)
              .padding(horizontal = 10.dp, vertical = 5.dp),
          ) {
            Text(
              text = PlayerClockFormat.clock(scrubSecondTime, duration),
              style = PlayerType.status,
              color = Color.White,
              maxLines = 1,
            )
          }
        }
      } else {
        PlayerTimeBubble(
          text = PlayerClockFormat.clock(scrubSecondTime, duration),
          fraction = { fraction },
          trackWidth = trackWidth,
          inset = edgeInset,
          alpha = { previewAlpha },
          scale = { previewScale.value },
        )
      }
    }
  }
}

/**
 * Draws the decoded scrub thumbnail (snapping with no cross-fade) and the
 * DESIGN.md loading treatments after the shared 180ms placeholder delay:
 * a soft highlight sweep across an empty frame, or a flush-bottom 3px rounded
 * white sliding segment while an out-of-date nearby frame stays visible.
 */
@Composable
fun BoxScope.PlayerScrubPreviewFrame(
  image: ImageBitmap?,
  loading: Boolean,
) {
  val reduceMotion = NavigatorTheme.reduceMotion
  var showLoading by remember { mutableStateOf(false) }
  LaunchedEffect(loading, image == null) {
    if (!loading) {
      showLoading = false
    } else {
      delay(PlayerTimelineMetrics.loadingDelayMillis)
      showLoading = true
    }
  }

  if (image != null) {
    Image(
      bitmap = image,
      contentDescription = null,
      // the box already matches the video aspect ratio; crop avoids 2-4px slivers from codec alignment.
      contentScale = ContentScale.Crop,
      modifier = Modifier
        .fillMaxSize()
        .testTag("player-scrub-thumbnail"),
    )
    if (showLoading) {
      OutOfDateFrameIndicator(reduceMotion = reduceMotion)
    }
  } else if (showLoading) {
    EmptyFrameSweep(reduceMotion = reduceMotion)
  }
}

private val EmptySweepColors = listOf(Color.Transparent, Color.White.copy(alpha = 0.16f), Color.Transparent)

@Composable
private fun EmptyFrameSweep(reduceMotion: Boolean) {
  val transition = rememberInfiniteTransition(label = "empty preview sweep")
  val progress = transition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = if (reduceMotion) 2200 else 1200, easing = LinearEasing),
      repeatMode = if (reduceMotion) RepeatMode.Reverse else RepeatMode.Restart,
    ),
    label = "sweep progress",
  )
  Canvas(Modifier.fillMaxSize()) {
    val t = progress.value
    if (reduceMotion) {
      drawRect(Color.White.copy(alpha = 0.06f + 0.08f * t))
      return@Canvas
    }
    val w = size.width
    val h = size.height
    val band = w * 0.65f
    val startX = -band + (w + band * 2f) * t
    drawRect(
      brush = Brush.linearGradient(
        colors = EmptySweepColors,
        start = Offset(startX, 0f),
        end = Offset(startX + band, h * 0.35f),
      ),
    )
  }
}

@Composable
private fun BoxScope.OutOfDateFrameIndicator(reduceMotion: Boolean) {
  val transition = rememberInfiniteTransition(label = "stale preview bar")
  val progress = transition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = if (reduceMotion) 2200 else 1100, easing = LinearEasing),
      repeatMode = RepeatMode.Reverse,
    ),
    label = "bar progress",
  )
  Canvas(
    Modifier
      .align(Alignment.BottomCenter)
      .fillMaxWidth()
      .height(6.dp),
  ) {
    val barHeight = 3f
    val y = size.height - barHeight
    val radius = CornerRadius(barHeight / 2f, barHeight / 2f)
    if (reduceMotion) {
      val alpha = 0.35f + 0.45f * progress.value
      drawRoundRect(
        color = Color.Black.copy(alpha = 0.3f * alpha),
        topLeft = Offset(0f, y - 1f),
        size = Size(size.width, barHeight + 1f),
        cornerRadius = radius,
      )
      drawRoundRect(
        color = Color.White.copy(alpha = alpha),
        topLeft = Offset(0f, y),
        size = Size(size.width, barHeight),
        cornerRadius = radius,
      )
      return@Canvas
    }
    val segmentWidth = size.width * 0.28f
    val x = (size.width - segmentWidth) * progress.value
    // soft shadow for contrast on bright frames; no track or ring.
    drawRoundRect(
      color = Color.Black.copy(alpha = 0.38f),
      topLeft = Offset((x - 1f).coerceAtLeast(0f), y - 1f),
      size = Size((segmentWidth + 2f).coerceAtMost(size.width), barHeight + 1f),
      cornerRadius = radius,
    )
    drawRoundRect(
      color = Color.White.copy(alpha = 0.92f),
      topLeft = Offset(x, y),
      size = Size(segmentWidth, barHeight),
      cornerRadius = radius,
    )
  }
}

/** The time bubble shown while scrubbing without frame previews. */
@Composable
private fun BoxScope.PlayerTimeBubble(
  text: String,
  fraction: () -> Double,
  trackWidth: Dp,
  inset: Dp,
  alpha: () -> Float,
  scale: () -> Float,
) {
  val density = LocalDensity.current
  var bubbleWidth by remember { mutableIntStateOf(0) }
  val widthDp = with(density) { bubbleWidth.toDp() }
  Box(
    Modifier
      .align(Alignment.BottomStart)
      .wrapContentSize(Alignment.BottomStart, unbounded = true)
      // closer than the frame preview: a small label needs less room above the finger.
      .offset {
        val left = PlayerTimelineMath.scrubTooltipOffset(
          fraction = fraction(),
          trackWidth = trackWidth.value.toDouble(),
          tooltipWidth = widthDp.value.toDouble(),
          inset = inset.value.toDouble(),
        )
        IntOffset(left.dp.roundToPx(), -(PlayerTimelineMetrics.hitHeight + 12.dp).roundToPx())
      }
      .graphicsLayer {
        this.alpha = alpha()
        val s = scale()
        scaleX = s
        scaleY = s
        transformOrigin = TransformOrigin(0.5f, 1f)
      }
      .onSizeChanged { bubbleWidth = it.width }
      .clip(CircleShape)
      .videoGlass(veil = PlayerColors.statusGlass, fallback = PlayerColors.statusFill)
      .padding(horizontal = 10.dp, vertical = 5.dp),
  ) {
    Text(text, style = PlayerType.status, color = Color.White, maxLines = 1)
  }
}

/** The elapsed clock. Pass the model's `displayTime`, which follows the scrub. */
@Composable
fun PlayerElapsedTime(
  currentTime: Double,
  duration: Double,
  modifier: Modifier = Modifier,
  width: Dp? = null,
) {
  val label = stringResource(R.string.player_elapsed, PlayerClockFormat.spoken(currentTime))
  Text(
    text = PlayerClockFormat.clock(currentTime, duration),
    modifier = modifier
      .then(if (width != null) Modifier.width(width) else Modifier)
      .semantics { contentDescription = label },
    style = PlayerType.time,
    color = PlayerColors.time,
    maxLines = 1,
    softWrap = false,
    textAlign = TextAlign.Start,
  )
}

/** Remaining time, or the total when tapped. */
@Composable
fun PlayerTrailingTime(
  currentTime: Double,
  duration: Double,
  showTotalDuration: Boolean,
  onToggle: () -> Unit,
  modifier: Modifier = Modifier,
  width: Dp? = null,
  visible: Boolean = true,
  minHeight: Dp = 28.dp,
) {
  val text = when {
    duration <= 0 -> "--:--"
    showTotalDuration -> PlayerClockFormat.playbackTime(duration)
    else -> PlayerClockFormat.remaining(currentTime, duration)
  }
  val label = stringResource(if (showTotalDuration) R.string.player_total else R.string.player_remaining, text)
  val hint = stringResource(R.string.player_time_toggle)
  Box(
    modifier = modifier
      .then(if (width != null) Modifier.width(width) else Modifier)
      // expo's 28dp tap row (44 beside an inline bar, which is that tall anyway).
      .heightIn(min = minHeight)
      .then(
        if (visible) {
          Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            role = Role.Button,
            onClickLabel = hint,
            onClick = onToggle,
          )
        } else {
          // hidden: taps fall through to the video, talkback can still toggle it.
          Modifier.semantics {
            role = Role.Button
            onClick(label = hint) { onToggle(); true }
          }
        },
      )
      .semantics { contentDescription = label },
    contentAlignment = Alignment.CenterEnd,
  ) {
    Text(text, style = PlayerType.time, color = PlayerColors.time, maxLines = 1, softWrap = false, textAlign = TextAlign.End)
  }
}

/**
 * The timeline with its two clocks. With [inline] (landscape and tablets),
 * the clocks sit in fixed columns either side of the bar so the bar stays
 * centered; otherwise they sit in the corners below a full-width bar.
 */
@Composable
fun PlayerTimelineRow(
  state: PlayerTimelineState,
  inline: Boolean,
  onScrubBegin: (Double) -> Unit,
  onScrub: (Double) -> Unit,
  onScrubEnd: (Double?) -> Unit,
  onSeekBy: (Double) -> Unit,
  onToggleTimeDisplay: () -> Unit,
  modifier: Modifier = Modifier,
  visible: Boolean = true,
  tablet: Boolean = false,
  windowHeight: Dp = 400.dp,
  previewAspect: Float = 16f / 9f,
  scrubPreview: (@Composable BoxScope.(time: Double) -> Unit)? = null,
) {
  val fontScale = LocalDensity.current.fontScale.toDouble()
  val columns = remember(state.duration, fontScale) { PlayerClockFormat.columnWidths(state.duration, fontScale) }
  // the clock reads left to right in every language, like the bar.
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    if (inline) {
      Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(PlayerTimelineMath.timeGap.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        PlayerElapsedTime(state.currentTime, state.duration, width = columns.elapsed.dp)
        PlayerTimeline(
          state = state,
          onScrubBegin = onScrubBegin,
          onScrub = onScrub,
          onScrubEnd = onScrubEnd,
          onSeekBy = onSeekBy,
          modifier = Modifier.weight(1f),
          visible = visible,
          tablet = tablet,
          windowHeight = windowHeight,
          previewAspect = previewAspect,
          scrubPreview = scrubPreview,
        )
        PlayerTrailingTime(
          state.currentTime, state.duration, state.showTotalDuration, onToggleTimeDisplay,
          width = columns.trailing.dp, visible = visible, minHeight = 44.dp,
        )
      }
    } else {
      Column(modifier.fillMaxWidth()) {
        PlayerTimeline(
          state = state,
          onScrubBegin = onScrubBegin,
          onScrub = onScrub,
          onScrubEnd = onScrubEnd,
          onSeekBy = onSeekBy,
          visible = visible,
          tablet = tablet,
          windowHeight = windowHeight,
          previewAspect = previewAspect,
          scrubPreview = scrubPreview,
        )
        Row(
          Modifier
            .fillMaxWidth()
            // tucked 6dp under the bar's touch row, as expo's -6 top margin, in layout and not only drawing.
            .layout { measurable, constraints ->
              val placeable = measurable.measure(constraints)
              val tuck = 6.dp.roundToPx().coerceAtMost(placeable.height)
              layout(placeable.width, placeable.height - tuck) { placeable.place(0, -tuck) }
            },
          verticalAlignment = Alignment.CenterVertically,
        ) {
          PlayerElapsedTime(state.currentTime, state.duration)
          Spacer(Modifier.weight(1f).widthIn(min = 8.dp))
          PlayerTrailingTime(state.currentTime, state.duration, state.showTotalDuration, onToggleTimeDisplay, visible = visible)
        }
      }
    }
  }
}

