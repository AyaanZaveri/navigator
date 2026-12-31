package app.navigator.ui.components

import kotlin.math.max
import kotlin.math.min

/**
 * The pure geometry and drag physics behind [FloatingSheet], kept free of
 * Compose so the unit tests can check every number.
 *
 * Geometry values are in dp and follow the detached account sheets of the
 * Expo app (`mobile/lib/season-sheet.ts`, `mobile/lib/stream-sheet.ts` and
 * mobile DESIGN.md): 12dp side margins, a 440dp maximum width, 12dp below
 * the status bar, the navigation bar inset used once with an 8dp floor on
 * phones (12dp on wide windows), and an 8dp gap above the keyboard.
 *
 * Drag values are in pixels. A drag down moves the sheet 1:1; a pull up past
 * its resting height becomes a rubber-banded stretch.
 */
internal object FloatingSheetMath {
  /** Side margin on phones, and the floor on wider windows. */
  const val sideMargin: Float = 12f

  /** The gap under the status bar. */
  const val topGap: Float = 12f

  /** The floor under the sheet on phones, so the fourth rounded edge stays visible. */
  const val bottomGapCompact: Float = 8f

  /** The floor under the sheet on wide windows. */
  const val bottomGapWide: Float = 12f

  /** Safe width at which a window counts as wide (Expo's 720-point breakpoint). */
  const val wideWidth: Float = 720f

  /** The sheet never grows wider than this (the sign-in form's 440 points). */
  const val defaultMaxWidth: Float = 440f

  /** The gap kept between the sheet and the software keyboard. */
  const val defaultKeyboardGap: Float = 8f

  /** How much of the iOS-style rubber band applies at the first pixel of a pull. */
  const val rubberBandCoefficient: Float = 0.55f

  /** A release past this share of the sheet's height dismisses it. */
  const val dismissFraction: Float = 0.4f

  /** Safe-area insets in dp. */
  data class Insets(val left: Float = 0f, val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f)

  /** Where the sheet sits in the window, in dp. */
  data class Frame(
    /** Distance from the window's left edge. */
    val left: Float,
    /** Distance from the window's right edge. */
    val right: Float,
    /** The lowest the sheet's top edge may sit from the window's top. */
    val top: Float,
    /** Distance from the sheet's bottom edge to the window's bottom. */
    val bottom: Float,
    /** The sheet's width. */
    val width: Float,
    /** The tallest the sheet may grow before its content scrolls. */
    val maxHeight: Float,
  )

  /**
   * The detached frame for a window of [windowWidth] by [windowHeight] dp
   * with system [insets] and a keyboard [imeBottom] dp tall (measured from
   * the window's bottom edge, so it includes the navigation bar).
   */
  fun frame(
    windowWidth: Float,
    windowHeight: Float,
    insets: Insets,
    imeBottom: Float = 0f,
    maxWidth: Float = defaultMaxWidth,
    keyboardGap: Float = defaultKeyboardGap,
  ): Frame {
    val safeWidth = max(1f, windowWidth - insets.left - insets.right)
    val wide = safeWidth >= wideWidth
    // centre a narrower sheet, but never closer than 12dp to the safe edges.
    val margin = max(sideMargin, (safeWidth - maxWidth) / 2f)
    val width = max(1f, safeWidth - margin * 2f)
    val top = insets.top + topGap
    // the system inset already holds the gesture or button bar: use it once, with a small floor.
    val resting = max(insets.bottom, if (wide) bottomGapWide else bottomGapCompact)
    val bottom = if (imeBottom > 0f) max(resting, imeBottom + keyboardGap) else resting
    return Frame(
      left = insets.left + margin,
      right = insets.right + margin,
      top = top,
      bottom = bottom,
      width = width,
      maxHeight = max(1f, windowHeight - top - bottom),
    )
  }

  /**
   * The rubber band: how far the sheet stretches for [distance] of finger
   * travel past its resting height. Each extra pixel moves it less, and it
   * never passes [limit].
   */
  fun rubberBand(distance: Float, limit: Float, coefficient: Float = rubberBandCoefficient): Float {
    if (distance <= 0f || limit <= 0f) return 0f
    return limit * (1f - 1f / (distance * coefficient / limit + 1f))
  }

  /** The finger travel that produces [stretch], the inverse of [rubberBand]. */
  fun rubberBandDistance(stretch: Float, limit: Float, coefficient: Float = rubberBandCoefficient): Float {
    if (stretch <= 0f || limit <= 0f) return 0f
    // a stretch at the limit would need infinite travel; stop just short of it.
    val clamped = min(stretch, limit * 0.999f)
    return limit / coefficient * (1f / (1f - clamped / limit) - 1f)
  }

  /** How much the stretch moves per pixel of finger travel at [distance]: the band's slope. */
  fun rubberBandSlope(distance: Float, limit: Float, coefficient: Float = rubberBandCoefficient): Float {
    if (limit <= 0f) return 0f
    val d = max(0f, distance)
    val base = d * coefficient / limit + 1f
    return coefficient / (base * base)
  }

  /**
   * A drag in progress: [offset] is how far the sheet sits below its resting
   * place, and [pull] the finger travel spent pulling up past it.
   */
  data class DragPosition(val offset: Float = 0f, val pull: Float = 0f)

  /** The result of one drag step: the new position and the part of the delta it used. */
  data class DragStep(val position: DragPosition, val consumed: Float)

  /**
   * Applies a finger move of [delta] pixels (positive is down). A move down
   * first relaxes any stretch, then lowers the sheet 1:1. A move up first
   * raises a lowered sheet back to rest, then pulls against the rubber band,
   * or stops at rest when [stretchEnabled] is false (reduce motion).
   */
  fun drag(position: DragPosition, delta: Float, stretchEnabled: Boolean): DragStep {
    if (delta == 0f) return DragStep(position, 0f)
    var offset = position.offset
    var pull = position.pull
    var remaining = delta
    if (remaining > 0f) {
      val relax = min(remaining, pull)
      pull -= relax
      remaining -= relax
      offset += remaining
      return DragStep(DragPosition(offset, pull), delta)
    }
    if (offset > 0f) {
      val rise = min(-remaining, offset)
      offset -= rise
      remaining += rise
    }
    if (remaining < 0f && stretchEnabled) {
      pull += -remaining
      remaining = 0f
    }
    return DragStep(DragPosition(offset, pull), delta - remaining)
  }

  /**
   * The part of a nested scroll delta the sheet takes before the content
   * scrolls: a move up while the sheet is lowered, or a move down while it
   * is stretched. Everything else goes to the content first.
   */
  fun preScroll(position: DragPosition, delta: Float): DragStep {
    return when {
      delta < 0f && position.offset > 0f -> {
        val rise = min(-delta, position.offset)
        DragStep(position.copy(offset = position.offset - rise), -rise)
      }
      delta > 0f && position.pull > 0f -> {
        val relax = min(delta, position.pull)
        DragStep(position.copy(pull = position.pull - relax), relax)
      }
      else -> DragStep(position, 0f)
    }
  }

  /** What a released drag does next. */
  enum class Release {
    /** Spring back to the resting place. */
    rest,

    /** Carry on down and close. */
    dismiss,
  }

  /**
   * Decides a release from the sheet's [offset] below rest, the finger's
   * [velocity] (pixels per second, positive is down), the sheet's [height]
   * and the [flingVelocity] that counts as a flick. A flick down closes the
   * sheet however short the drag; a flick up keeps it; otherwise it closes
   * past [dismissFraction] of its height.
   */
  fun release(offset: Float, velocity: Float, height: Float, flingVelocity: Float): Release {
    if (offset <= 0f) return Release.rest
    if (velocity >= flingVelocity) return Release.dismiss
    if (velocity <= -flingVelocity) return Release.rest
    return if (offset >= height * dismissFraction) Release.dismiss else Release.rest
  }

  /** The scrim's opacity: full at rest, clear once the sheet has left. */
  fun scrimAlpha(offset: Float, hiddenOffset: Float): Float {
    if (hiddenOffset <= 0f) return 0f
    return (1f - offset / hiddenOffset).coerceIn(0f, 1f)
  }

  /**
   * The scale of the whole sheet during a predictive back gesture: a width
   * of [size] narrows by up to [maxShrink] pixels at full [progress].
   */
  fun backScale(size: Float, progress: Float, maxShrink: Float): Float {
    if (size <= 0f || maxShrink <= 0f) return 1f
    val shrink = min(maxShrink, size) * progress.coerceIn(0f, 1f)
    return 1f - shrink / size
  }

  /** The vertical scale that stretches a sheet of [height] by [stretch] pixels. */
  fun stretchScale(height: Float, stretch: Float): Float {
    if (height <= 0f || stretch <= 0f) return 1f
    return (height + stretch) / height
  }
}
