package app.navigator.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.LibraryLetterIndex
import app.navigator.core.LibrarySortOrder
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.outsetShadow
import app.navigator.ui.theme.NavigatorFace
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Motion
import app.navigator.ui.theme.Radius
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The strip's geometry, apart from drawing so it can be tested. */
internal object LetterScrubberMath {
  /** At most 18dp a letter, smaller on a short window, so all 27 fit. */
  fun pitch(heightDp: Float, count: Int): Float = max(8f, min(18f, (heightDp - 32f) / count))

  /** The letter under a touch [y] pixels from the strip's top. */
  fun position(y: Float, pitchPx: Float, count: Int): Int = min(count - 1, max(0, (y / pitchPx).toInt()))

  /** The position of the letter with titles closest to [position], the earlier one on a tie. Null with none. */
  fun nearestWithTitles(letters: List<String>, position: Int, hasTitles: (String) -> Boolean): Int? {
    for (distance in 0 until letters.size) {
      val before = position - distance
      if (before in letters.indices && hasTitles(letters[before])) return before
      val after = position + distance
      if (after in letters.indices && hasTitles(letters[after])) return after
    }
    return null
  }

  /** The next letter that has titles in [direction], or null at the end. */
  fun step(letters: List<String>, current: String, direction: Int, hasTitles: (String) -> Boolean): String? {
    var position = letters.indexOf(current)
    if (position < 0) return null
    do {
      position += direction
    } while (position in letters.indices && !hasTitles(letters[position]))
    return letters.getOrNull(position)
  }
}

/**
 * The A to Z strip on the grid's trailing edge, ported from
 * `LibraryLetterScrubber.swift`. Touching or dragging a letter jumps to
 * it, with a tick on each new letter and a large letter beside the
 * finger. Letters with no titles are lighter, and a drag over one snaps to
 * the nearest letter that has titles. The grid keeps a gutter as wide as the
 * strip, so no letter sits on a poster.
 *
 * - The strip is 32dp wide and sits [endInset] from the screen edge, clear
 *   of the system back gesture.
 * - TalkBack reads one control, "Jump to letter", whose state is the
 *   current letter. Its actions step to the next and previous letter that
 *   has titles.
 * - [current] is read in the strip only, so the grid does not recompose
 *   as the letter changes while it scrolls.
 */
@Composable
internal fun LetterScrubber(
  index: LibraryLetterIndex?,
  order: LibrarySortOrder,
  current: () -> String?,
  onJump: (letter: String) -> Unit,
  modifier: Modifier = Modifier,
  endInset: androidx.compose.ui.unit.Dp = 20.dp,
) {
  val palette = NavigatorTheme.palette
  val haptics = LocalHaptics.current
  val density = LocalDensity.current
  val reduceMotion = NavigatorTheme.reduceMotion
  // the order the letters run down the screen: Z first when descending.
  val letters = remember(order) {
    if (order == LibrarySortOrder.ascending) LibraryLetterIndex.letters else LibraryLetterIndex.letters.reversed()
  }
  var dragging by remember { mutableStateOf<String?>(null) }
  var fingerY by remember { mutableFloatStateOf(0f) }
  val jump by rememberUpdatedState(onJump)
  // the gesture outlives the composition that started it, so it reads the counts here, not the ones it began with.
  val counts by rememberUpdatedState(index)
  val label = stringResource(R.string.library_letters_label)
  val nextLabel = stringResource(R.string.library_letters_next)
  val previousLabel = stringResource(R.string.library_letters_previous)
  val symbols = stringResource(R.string.library_letter_symbols)
  val shown = current()
  // before the counts arrive every letter is the same, and no letter is the current one.
  fun hasTitles(letter: String) = counts?.hasTitles(letter) ?: true
  fun spoken(letter: String) = if (letter == "#") symbols else letter

  BoxWithConstraints(modifier.fillMaxSize()) {
    val pitch = LetterScrubberMath.pitch(maxHeight.value, letters.size)
    val pitchPx = with(density) { pitch.dp.toPx() }
    val stripHeight = pitch.dp * letters.size
    Column(
      Modifier
        .align(Alignment.CenterEnd)
        .padding(end = endInset)
        .width(32.dp)
        .height(stripHeight)
        .pointerInput(letters, pitchPx) {
          awaitEachGesture {
            val down = awaitFirstDown()
            fun select(y: Float) {
              fingerY = y
              val touched = LetterScrubberMath.position(y, pitchPx, letters.size)
              // a letter with no titles snaps to the nearest one that has some.
              val letter = letters[LetterScrubberMath.nearestWithTitles(letters, touched, ::hasTitles) ?: return]
              if (letter == dragging) return
              dragging = letter
              if (counts != null) haptics.play(HapticFeedback.railDot)
              jump(letter)
            }
            select(down.position.y)
            down.consume()
            drag(down.id) { change ->
              select(change.position.y)
              change.consume()
            }
            dragging = null
          }
        }
        .clearAndSetSemantics {
          contentDescription = label
          shown?.let { stateDescription = spoken(it) }
          customActions = listOf(
            CustomAccessibilityAction(label = nextLabel) {
              LetterScrubberMath.step(letters, shown ?: letters.first(), 1, ::hasTitles)?.let { jump(it) }
              true
            },
            CustomAccessibilityAction(label = previousLabel) {
              LetterScrubberMath.step(letters, shown ?: letters.last(), -1, ::hasTitles)?.let { jump(it) }
              true
            },
          )
        }
        .testTag("library-letter-index"),
    ) {
      letters.forEach { letter ->
        val active = letter == (dragging ?: shown)
        val target = when {
          active -> palette.foreground
          hasTitles(letter) -> palette.mutedForeground
          else -> palette.mutedForeground.copy(alpha = 0.55f)
        }
        // the counts landing only tints the letters: a short crossfade, none with reduced motion.
        val tint by animateColorAsState(target, if (reduceMotion) snap() else Motion.easeOut(150), label = "letter tint")
        Box(Modifier.width(32.dp).height(pitch.dp), contentAlignment = Alignment.Center) {
          Text(
            letter,
            // a fixed size: the strip must fit the window at any text size. one weight for every letter, so only color
            // tells them apart: the accent for the current one, then the secondary text color, then a lighter tint.
            style = TypeRole.control.face(NavigatorFace.medium).style.copy(fontSize = min(11f, pitch * 0.72f).sp, lineHeight = pitch.sp),
            color = tint,
            textAlign = TextAlign.Center,
          )
        }
      }
    }
    val callout = dragging
    AnimatedVisibility(
      visible = callout != null,
      modifier = Modifier
        .align(Alignment.CenterEnd)
        // the shadow's room is part of the popup, so the gap to the strip is that much less.
        .padding(end = endInset + 32.dp + Spacing.s - CalloutShadowRoom)
        .offset {
          val half = stripHeight.toPx() / 2f
          val y = (fingerY - half).coerceIn(-half + 36.dp.toPx(), half - 36.dp.toPx())
          IntOffset(0, y.roundToInt())
        },
      // a small popup scales from 0.96 and leaves faster than it came.
      enter = if (reduceMotion) fadeIn(tween(100)) else fadeIn(tween(150)) + scaleIn(tween(150), initialScale = 0.96f),
      exit = if (reduceMotion) fadeOut(tween(100)) else fadeOut(tween(100)) + scaleOut(tween(100), targetScale = 0.96f),
    ) {
      var last by remember { mutableStateOf(callout ?: "") }
      if (callout != null) last = callout
      Box(
        Modifier
          // room for the shadow inside the fading layer, which would cut it off at the letter's square.
          .padding(CalloutShadowRoom)
          .size(64.dp)
          .outsetShadow(CalloutRadius, blur = 16.dp, offsetY = 2.dp, color = Color.Black.copy(alpha = 0.18f))
          .background(palette.popover, RoundedCornerShape(CalloutRadius)),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          last,
          style = TypeRole.largeTitle.style.copy(fontSize = 34.sp),
          // the foreground on the popover, as the current letter in the strip.
          color = palette.popoverForeground,
        )
      }
    }
  }
}

private val CalloutRadius = Radius.card + 4.dp

/** Clear room around the callout for its shadow, which is gone 24dp out. */
private val CalloutShadowRoom = 24.dp
