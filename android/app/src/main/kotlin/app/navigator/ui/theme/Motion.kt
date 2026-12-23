package app.navigator.ui.theme

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import kotlin.math.PI

/**
 * Shared curves and durations from the mobile app, ported from
 * `Motion.swift` as Compose animation specs:
 *
 *     val alpha by animateFloatAsState(if (shown) 1f else 0f, Motion.reveal())
 *
 * Compose already scales every duration by the system animator duration
 * scale, and "Remove animations" makes them finish at once. Views that move
 * also check `NavigatorTheme.reduceMotion` and drop the movement (scale,
 * slide) while keeping the fade, as the Swift views do.
 *
 * SwiftUI's `spring(duration:bounce:)` maps to a Compose spring with damping
 * ratio `1 - bounce` and stiffness `(2 pi / duration)^2`, so the springs
 * settle in the same time as on iOS.
 */
object Motion {
  /** The ease-out curve used across the app: cubic-bezier(0.23, 1, 0.32, 1). */
  val easeOutCurve: Easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

  /** Material standard easing, cubic-bezier(0.4, 0, 0.2, 1): gentle reveals and dissolves. */
  val standardCurve: Easing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

  /** The button press curve on solid fallbacks: cubic-bezier(0.33, 1, 0.68, 1). */
  val buttonCurve: Easing = CubicBezierEasing(0.33f, 1f, 0.68f, 1f)

  /** The ease-out curve over [durationMillis]. */
  fun <T> easeOut(durationMillis: Int): TweenSpec<T> = tween(durationMillis, easing = easeOutCurve)

  /** A SwiftUI-style spring that settles in [durationSeconds], with optional [bounce]. */
  fun <T> spring(durationSeconds: Float, bounce: Float = 0f): SpringSpec<T> {
    val omega = 2f * PI.toFloat() / durationSeconds
    return androidx.compose.animation.core.spring(dampingRatio = 1f - bounce, stiffness = omega * omega)
  }

  /** Cold artwork, wordmarks and backdrop composites fade in over 300ms. */
  fun <T> reveal(): TweenSpec<T> = easeOut(300)

  /**
   * Channel logos, which bring a whole tile of color with them. [reveal] does half its change in
   * two frames, and on a flat bright tile that is a blink.
   */
  fun <T> revealTile(): TweenSpec<T> = tween(300, easing = standardCurve)

  /** Episode composites and late detail backdrops use a gentler 500ms. */
  fun <T> revealGentle(): TweenSpec<T> = tween(500, easing = standardCurve)

  /** Late blur planes and glass dissolve over 180ms. */
  fun <T> layerDissolve(): TweenSpec<T> = tween(180, easing = standardCurve)

  /** Direct dot taps and other small selection moves. */
  fun <T> select(): TweenSpec<T> = easeOut(220)

  /** Media card press: a 120ms critically damped spring. */
  fun <T> pressIn(): SpringSpec<T> = spring(0.12f)

  /** Media card release: a 300ms critically damped spring. */
  fun <T> pressOut(): SpringSpec<T> = spring(0.3f)

  /** Button press on solid surfaces: 110ms in. */
  fun <T> buttonPressIn(): TweenSpec<T> = tween(110, easing = buttonCurve)

  /** Button release on solid surfaces: 150ms out. */
  fun <T> buttonPressOut(): TweenSpec<T> = tween(150, easing = buttonCurve)

  /** Segmented selection glide (Search filter, tab indicator): 240ms, critically damped. */
  fun <T> segment(): SpringSpec<T> = spring(0.24f)

  /** Synopsis expand and collapse. */
  fun <T> expand(): TweenSpec<T> = easeOut(300)

  /** A card leaving a list while its neighbors close the gap: one critically damped spring. */
  fun <T> removal(): SpringSpec<T> = spring(0.35f)

  /** Something new arriving in a conversation: a spring with a small overshoot. */
  fun <T> arrive(): SpringSpec<T> = spring(0.5f, bounce = 0.22f)

  /** A container growing around arriving content: the same length, without the overshoot. */
  fun <T> arriveFrame(): SpringSpec<T> = spring(0.5f)

  /** Page pushes and pops: Material Shared Axis Z over 280ms (mobile DESIGN.md, "Native navigation"). */
  const val pageTransitionMillis: Int = 280

  /** Poster press scale (DESIGN.md: the 0.97 press scale). */
  const val cardPressScale: Float = 0.97f

  /** Episode and stream card press scale. */
  const val episodePressScale: Float = 0.985f

  /** A pressed tab or filter segment dims to 70%. */
  const val pressedOpacity: Float = 0.7f

  /**
   * How far a hero backdrop lags behind the page as it scrolls up: at 0.3
   * the image moves at 70 percent of the scroll speed.
   */
  const val backdropParallax: Float = 0.3f

  /** The backdrop's downward offset for a scroll position. Zero at rest and during a pull past the top. */
  fun backdropParallaxOffset(scrolled: Float): Float = maxOf(0f, scrolled) * backdropParallax
}

/**
 * True when the person turned animations off ("Remove animations", which
 * sets the animator duration scale to zero). Android has no separate reduce
 * motion switch; this is the closest system signal. Follows changes live.
 */
@Composable
internal fun rememberReduceMotion(): Boolean {
  if (LocalInspectionMode.current) return false
  val context = LocalContext.current
  val resolver = context.contentResolver
  var reduce by remember { mutableStateOf(animatorScale(resolver) == 0f) }
  DisposableEffect(resolver) {
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) {
        reduce = animatorScale(resolver) == 0f
      }
    }
    resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
    onDispose { resolver.unregisterContentObserver(observer) }
  }
  return reduce
}

private fun animatorScale(resolver: android.content.ContentResolver): Float =
  Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
