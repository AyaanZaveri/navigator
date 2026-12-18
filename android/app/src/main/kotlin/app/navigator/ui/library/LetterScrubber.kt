package app.navigator.ui.library

import androidx.compose.animation.AnimatedVisibility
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
 * finger. Letters with no titles are dimmed.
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
  index: LibraryLetterIndex,
  order: LibrarySortOrder,
  current: () -> String,
  onJump: (letter: String, final: Boolean) -> Unit,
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
  val label = stringResource(R.string.library_letters_label)
  val nextLabel = stringResource(R.string.library_letters_next)
  val previousLabel = stringResource(R.string.library_letters_previous)
  val symbols = stringResource(R.string.library_letter_symbols)
  val shown = current()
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
        // the strip sits over artwork of any color, so it carries a soft backing for the letters to read against.
        .background(palette.background.copy(alpha = 0.75f), RoundedCornerShape(16.dp))
        .pointerInput(letters, pitchPx) {
          awaitEachGesture {
            val down = awaitFirstDown()
            fun select(y: Float) {
              fingerY = y
              val letter = letters[LetterScrubberMath.position(y, pitchPx, letters.size)]
              if (letter == dragging) return
              dragging = letter
              // a dimmed letter still moves the finger's place, without a tick.
              if (index.hasTitles(letter)) haptics.play(HapticFeedback.railDot)
              jump(letter, false)
            }
            select(down.position.y)
            down.consume()
            drag(down.id) { change ->
              select(change.position.y)
              change.consume()
            }
            // lifting the finger lands the jump at once, without the scrub's pause.
            dragging?.let { jump(it, true) }
            dragging = null
          }
        }
        .clearAndSetSemantics {
          contentDescription = label
          stateDescription = spoken(shown)
          customActions = listOf(
            CustomAccessibilityAction(label = nextLabel) {
              LetterScrubberMath.step(letters, shown, 1, index::hasTitles)?.let { jump(it, true) }
              true
            },
            CustomAccessibilityAction(label = previousLabel) {
              LetterScrubberMath.step(letters, shown, -1, index::hasTitles)?.let { jump(it, true) }
              true
            },
          )
        }
        .testTag("library-letter-index"),
    ) {
      letters.forEach { letter ->
        val active = letter == (dragging ?: shown)
        Box(Modifier.width(32.dp).height(pitch.dp), contentAlignment = Alignment.Center) {
          Text(
            letter,
            // a fixed size: the strip must fit the window at any text size.
            style = TypeRole.control.face(NavigatorFace.semibold).style.copy(fontSize = min(11f, pitch * 0.72f).sp, lineHeight = pitch.sp),
            color = when {
              active -> palette.primary
              index.hasTitles(letter) -> palette.foreground
              else -> palette.mutedForeground.copy(alpha = 0.45f)
            },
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
        .padding(end = endInset + 32.dp + Spacing.s)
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
          .size(64.dp)
          .background(palette.popover, RoundedCornerShape(Radius.card + 4.dp)),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          last,
          style = TypeRole.largeTitle.style.copy(fontSize = 34.sp),
          color = palette.popoverForeground,
        )
      }
    }
  }
}
