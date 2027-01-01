package app.navigator.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A 4dp spacing unit with an 8dp primary rhythm (mobile DESIGN.md,
 * Adaptive layout). Page gutters live in [LayoutMetrics] because they
 * depend on the window width.
 */
object Spacing {
  val xxs: Dp = 2.dp
  val xs: Dp = 4.dp
  val s: Dp = 8.dp

  /** Gap between a section heading and its rail, and between rail cards. */
  val m: Dp = 12.dp
  val l: Dp = 16.dp
  val xl: Dp = 20.dp
  val xxl: Dp = 24.dp
  val xxxl: Dp = 32.dp
  val huge: Dp = 48.dp
}

/** Corner radii. `--radius` is 0.625rem (10dp) in global.css. */
object Radius {
  /** `rounded-sm`, and the age rating badge. */
  val small: Dp = 6.dp

  /** `rounded-md`. */
  val medium: Dp = 8.dp

  /** `rounded-lg`: poster artwork and episode stills. */
  val large: Dp = 10.dp

  /** `rounded-xl` and ordinary buttons: Continue Watching cards, cards. */
  val card: Dp = 12.dp

  /** Large buttons. */
  val largeButton: Dp = 14.dp

  /** The default glass surface. */
  val surface: Dp = 16.dp

  /** Lifted menu plates, concentric with 10dp artwork. */
  val plate: Dp = 22.dp
}

/** Control sizes shared across screens. */
object ControlMetrics {
  /** Primary controls and touch targets. */
  val minHeight: Dp = 48.dp

  /** Compact buttons (Back) draw 40dp inside a 48dp target. */
  val compactHeight: Dp = 40.dp

  /** Filter chips in the row under a tab's title, inside a 48dp target. */
  val filterHeight: Dp = 36.dp

  /** The hero dot rail keeps a 44dp touch height. */
  val railHeight: Dp = 44.dp

  /** A search field, and what stands beside it. */
  val fieldHeight: Dp = 52.dp

  /** View keeps at least this width. */
  val pillMinWidth: Dp = 128.dp

  /** Pill horizontal padding (`px-6`). */
  val pillPadding: Dp = 24.dp

  /** Icons inside pills and glass buttons. */
  val iconSize: Dp = 20.dp

  /**
   * The Lucide stroke for icon buttons beside the play button: about 2.1dp
   * at 20dp, the stem of its semibold label, so the row reads at one weight.
   */
  const val actionIconStroke: Float = 2.5f

  /** Metadata and genre chips. */
  val chipHeight: Dp = 24.dp
}
