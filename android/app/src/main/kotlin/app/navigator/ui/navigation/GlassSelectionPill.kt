/*
 * The selection pill's motion — the travel spring, the held lift, the
 * acceleration squash, elastic overdrag and the glass-to-flat hand-off —
 * adapts liquid_glass_easy's LiquidGlassLensMotion (MIT) and Kyant0's
 * LiquidBottomTabs (Apache-2.0) to match iOS 26/27 tab bar physics.
 *
 * Rendering runs on the vendored backdrop library: the lifted droplet lens
 * refracts the tab bar's exported glass and a magnified active tab row, with
 * crisp rim lighting, subtle inner shadow, and a radial internal highlight.
 */
package app.navigator.ui.navigation

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import app.navigator.ui.components.LocalGlassBackdrop
import app.navigator.ui.components.backdrop.Backdrop
import app.navigator.ui.components.backdrop.backdrops.LayerBackdrop
import app.navigator.ui.components.backdrop.drawBackdrop
import app.navigator.ui.components.backdrop.effects.lens
import app.navigator.ui.components.backdrop.highlight.Highlight
import app.navigator.ui.components.backdrop.highlight.HighlightStyle
import app.navigator.ui.components.backdrop.shadow.InnerShadow
import app.navigator.ui.components.backdrop.shadow.Shadow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.tanh

/** How much taller than the bar the pill stands while lifted (5dp proud top and bottom). */
internal val PILL_GROW_HEIGHT = 10.dp

/**
 * The selection pill's physics, owned by the tab bar and handed to whichever
 * pill is drawing it.
 *
 * Touching down on the active tab immediately lifts the pill into a clear
 * liquid glass lens within ~50ms (as on iOS 26/27). Dragging tracks the finger
 * with velocity-driven gel deformation and elastic edge rubber-banding
 * ([overdrag]), which also shifts the parent bar subtly. Tapping another tab
 * launches the lifted droplet across on a crisp spring and settles it smoothly
 * back into the resting capsule on landing.
 *
 * Positions are in tab steps: `0` is the first tab, `1` the second.
 */
@Stable
internal class GlassPillMotion(
  private val scope: CoroutineScope,
  initialIndex: Int,
) {
  /** Where the pill is drawn, in tab steps. */
  var position by mutableFloatStateOf(initialIndex.toFloat())
    private set

  /** The width lift, `0` at rest and `1` at the raised size; overshoots both. */
  var liftX by mutableFloatStateOf(0f)
    private set

  /** The height lift; see [liftX]. */
  var liftY by mutableFloatStateOf(0f)
    private set

  /** How much of the glass lens material is on, `0`..`1`. */
  var material by mutableFloatStateOf(0f)
    private set

  /** Acceleration squash: width scales by `1 + this`, height by `1 - this`. */
  var deviation by mutableFloatStateOf(0f)
    private set

  /** How much of the pill still reads as glass, `1` lifted to `0` flat. */
  var glassPresence by mutableFloatStateOf(0f)
    private set

  /**
   * Rubber-band pull past the first or last tab, in `-1f..1f`. Drives subtle
   * elastic shift of the whole tab bar container during end-stop drags.
   */
  var overdrag by mutableFloatStateOf(0f)
    private set

  /**
   * True when there is nothing left in the pill but a flat resting capsule at
   * rest size, where [FlatSelectionPill] draws with zero shader overhead.
   */
  var isFlat by mutableStateOf(true)
    private set

  /** The tab the pill is headed for. */
  var index: Int = initialIndex
    private set

  /** One tab step in dp, which the squash model samples the pill's travel in. */
  var stepDp: Float = 0f

  /** "Reduce animation": every move lands at once, with no lift. */
  var reduceMotion: Boolean = false

  private var travelPos = initialIndex.toDouble()
  private var travelVel = 0.0
  private var travelTarget = travelPos
  private var travelFrom = travelPos
  private var travelActive = false

  private var lifted = false
  private var liftXPos = 0.0
  private var liftXVel = 0.0
  private var liftYPos = 0.0
  private var liftYVel = 0.0
  private var liftPos = 0.0
  private var liftVel = 0.0

  private var dragging = false
  private var dragTarget = 0.0
  private var dragFollow = 0.0
  private var overdragPos = 0.0
  private var overdragVel = 0.0
  private var overdragTarget = 0.0

  private var travelSign = 0.0
  private var travelSignEased = 0.0
  private var handover = 1.0
  private var squash = 0.0
  private val squashModel = PillSquashModel()

  private var running = false

  /** A tab was chosen: travel there, lifted. Re-choosing the current tab is a no-op. */
  fun animateTo(next: Int) {
    if (next == index && !dragging && !lifted) return
    if (reduceMotion) {
      snapTo(next)
      return
    }
    dragging = false
    overdragTarget = 0.0
    index = next
    travelActive = true
    lifted = true
    // Retarget from wherever the pill is; the spring keeps its velocity.
    travelFrom = travelPos
    travelTarget = next.toDouble()
    travelSign = signOfTravel(travelTarget - travelFrom)
    isFlat = false
    start()
  }

  /** Place the pill on [target] at rest, with no travel and no lift. */
  fun snapTo(target: Int) {
    index = target
    travelPos = target.toDouble()
    travelTarget = travelPos
    travelFrom = travelPos
    travelVel = 0.0
    travelActive = false
    dragging = false
    lifted = false
    liftXPos = 0.0; liftXVel = 0.0
    liftYPos = 0.0; liftYVel = 0.0
    liftPos = 0.0; liftVel = 0.0
    overdragPos = 0.0; overdragVel = 0.0; overdragTarget = 0.0
    handover = 1.0
    squash = 0.0
    squashModel.stop()
    travelSign = 0.0
    travelSignEased = 0.0
    publish()
    isFlat = true
  }

  /**
   * A finger pressed down on the bar or started dragging: immediately lift the
   * glass lens where it stands (or at [initialPosition] if already grabbing).
   */
  fun startDrag(initialPosition: Float = travelPos.toFloat()) {
    dragging = true
    travelActive = false
    lifted = !reduceMotion
    travelSign = 0.0
    dragFollow = travelPos
    dragTarget = initialPosition.toDouble()
    overdragTarget = 0.0
    travelVel = 0.0
    isFlat = false
    start()
  }

  /**
   * The finger is over [clampedPosition] tab steps, with [rawOverdrag] in tab
   * steps beyond the first/last tab (0 when inside bounds).
   */
  fun dragTo(clampedPosition: Float, rawOverdrag: Float = 0f) {
    if (!dragging) return
    dragTarget = clampedPosition.toDouble()
    overdragTarget = if (reduceMotion) 0.0 else tanh(rawOverdrag.toDouble() * 1.1)
  }

  /**
   * The finger let go and the pill is to settle on [next]. It stays lifted
   * through the snap and comes down cleanly on landing, as on iOS 26/27.
   */
  fun release(next: Int) {
    if (!dragging) return
    val from = dragFollow
    dragging = false
    overdragTarget = 0.0
    index = next
    if (reduceMotion) {
      snapTo(next)
      return
    }
    travelActive = true
    travelPos = from
    travelVel = 0.0
    travelFrom = from
    travelTarget = next.toDouble()
    travelSign = signOfTravel(travelTarget - travelFrom)
    start()
  }

  private fun start() {
    if (running) return
    running = true
    scope.launch {
      var last = -1L
      try {
        while (true) {
          val now = withFrameNanos { it }
          val dt = if (last < 0) 0.0 else ((now - last) / 1e9).coerceAtMost(0.05)
          last = now
          if (!tick(dt, now / 1e9)) break
        }
      } finally {
        running = false
      }
    }
  }

  /** One frame of everything. False once all of it has settled. */
  private fun tick(dt: Double, now: Double): Boolean {
    // 1) Travel spring.
    var travelSettled = true
    if (travelActive) {
      val r = springStep(travelPos, travelVel, travelTarget, dt, TRAVEL_STIFFNESS, TRAVEL_DAMPING)
      travelPos = r.first
      travelVel = r.second
      travelSettled = abs(travelPos - travelTarget) < 0.0025 && abs(travelVel) < 0.04
      if (travelSettled) {
        travelPos = travelTarget
        travelVel = 0.0
      }
    }

    // 2) Under a finger, chase it crisply.
    if (dragging) {
      dragFollow += if (reduceMotion) {
        dragTarget - dragFollow
      } else {
        (dragTarget - dragFollow) * (1 - exp(-dt / FOLLOW_TAU))
      }
      travelPos = dragFollow
    }

    // 2b) Elastic rubber-band pull at the bar's ends.
    val overdragSettled: Boolean
    if (dragging) {
      overdragPos += (overdragTarget - overdragPos) * (1 - exp(-dt / OVERDRAG_FOLLOW_TAU))
      overdragVel = 0.0
      overdragSettled = false
    } else {
      val r = stepLift(overdragPos, overdragVel, 0.0, dt, OVERDRAG_STIFFNESS, OVERDRAG_DAMPING)
      overdragPos = r.first
      overdragVel = r.second
      overdragSettled = overdragPos == 0.0 && overdragVel == 0.0
    }

    // 3) The lift, held while finger is down or traveling, released near landing.
    if (!dragging && (travelSettled || travelProgress() >= HANDOVER_START)) {
      lifted = false
    }
    val liftTarget = if (lifted) 1.0 else 0.0
    stepLift(liftXPos, liftXVel, liftTarget, dt, LIFT_STIFFNESS, LIFT_DAMPING_X).let {
      liftXPos = it.first; liftXVel = it.second
    }
    stepLift(liftYPos, liftYVel, liftTarget, dt, LIFT_STIFFNESS, LIFT_DAMPING_Y).let {
      liftYPos = it.first; liftYVel = it.second
    }
    stepLift(liftPos, liftVel, liftTarget, dt, MATERIAL_STIFFNESS, MATERIAL_DAMPING).let {
      liftPos = it.first; liftVel = it.second
    }
    val liftSettled = !lifted && liftXPos == 0.0 && liftYPos == 0.0 && liftPos == 0.0

    // 4) Deflation outlives the travel spring.
    if (travelActive && travelSettled && liftSettled && overdragSettled && !dragging) {
      travelActive = false
    }

    // 5) Sample drawn position for gel acceleration squash/stretch.
    val frac = if (dragging) dragFollow else travelPos
    if (stepDp > 0f && !reduceMotion) {
      if (!squashModel.isTracking) squashModel.start()
      squash = squashModel.track(frac * stepDp, now, dt)
      if (travelSignEased == 0.0) {
        travelSignEased = travelSign
      } else if (travelSignEased != travelSign) {
        travelSignEased += (travelSign - travelSignEased) * (1 - exp(-dt / SIGN_TAU))
        if (abs(travelSign - travelSignEased) < 0.01) travelSignEased = travelSign
      }
      val key = travelSignEased
      if (key != 0.0) squash = squash * (1 - abs(key)) - key * abs(squash)
    } else {
      squash = 0.0
    }

    // 6) Smooth glass-to-resting handoff on landing.
    val handoverTarget = if (lifted) 0.0 else 1.0
    val tau = if (handoverTarget > handover) HANDOVER_TAU else GLASS_RETURN_TAU
    handover += (handoverTarget - handover) * (1 - exp(-dt / tau))
    if (abs(handoverTarget - handover) < 0.002) handover = handoverTarget

    val settled = !travelActive && !dragging && liftSettled && overdragSettled &&
      abs(squash) < 0.0005 && handover >= 1.0
    if (settled) {
      squashModel.stop()
      squash = 0.0
      travelSign = 0.0
      travelSignEased = 0.0
    }
    publish()
    isFlat = settled
    return !settled
  }

  private fun publish() {
    position = (if (dragging) dragFollow else travelPos).toFloat()
    liftX = liftXPos.toFloat()
    liftY = liftYPos.toFloat()
    material = liftPos.coerceIn(0.0, 1.0).toFloat()
    deviation = squash.toFloat()
    glassPresence = (1 - handover).coerceIn(0.0, 1.0).toFloat()
    overdrag = overdragPos.toFloat()
  }

  private fun travelProgress(): Double {
    val span = abs(travelTarget - travelFrom)
    if (span < 1e-6) return 1.0
    return (1 - abs(travelTarget - travelPos) / span).coerceIn(0.0, 1.0)
  }

  private fun signOfTravel(span: Double): Double = if (abs(span) < 1e-6) 0.0 else sign(span)

  /** The size the pill is drawn at this frame, between [rest] and [lifted]. */
  fun liveSize(rest: Size, lifted: Size): Size {
    val w = rest.width + (lifted.width - rest.width) * liftX
    val h = rest.height + (lifted.height - rest.height) * liftY
    // Subtle extra horizontal stretch when pulling against the bar's ends.
    val edgeStretch = abs(overdrag) * 0.06f
    return Size(w * (1f + deviation + edgeStretch), h * (1f - deviation - edgeStretch * 0.5f))
  }

  internal companion object {
    // Crisp iOS-matched springs: ~260ms travel, ~50ms lens formation, lively droplet rebound.
    const val TRAVEL_STIFFNESS = 440.0
    const val TRAVEL_DAMPING = 33.5

    /** Damping ratio ~0.58 across, ~0.68 down, so width has a subtle liquid rebound. */
    const val LIFT_STIFFNESS = 340.0
    const val LIFT_DAMPING_X = 21.5
    const val LIFT_DAMPING_Y = 25.0

    /** Critically damped and fast: the lens materializes in ~2 frames on touch-down. */
    const val MATERIAL_STIFFNESS = 1200.0
    const val MATERIAL_DAMPING = 69.3

    /** Elastic rebound when releasing a drag pulled past an end tab. */
    const val OVERDRAG_STIFFNESS = 380.0
    const val OVERDRAG_DAMPING = 24.0
    const val OVERDRAG_FOLLOW_TAU = 0.035

    const val HANDOVER_START = 0.90
    const val HANDOVER_TAU = 0.085
    const val GLASS_RETURN_TAU = 0.035
    const val FOLLOW_TAU = 0.032
    const val SIGN_TAU = 0.20

    /** Semi-implicit Euler in 1/240 s substeps, so a long frame cannot blow it up. */
    fun springStep(
      x: Double,
      vel: Double,
      target: Double,
      dt: Double,
      stiffness: Double,
      damping: Double,
    ): Pair<Double, Double> {
      var t = dt
      var px = x
      var pv = vel
      while (t > 0) {
        val step = if (t > 1 / 240.0) 1 / 240.0 else t
        val accel = -stiffness * (px - target) - damping * pv
        pv += accel * step
        px += pv * step
        t -= step
      }
      return px to pv
    }

    /** A spring step snapped to its target once it has nothing left to say. */
    fun stepLift(
      x: Double,
      vel: Double,
      target: Double,
      dt: Double,
      stiffness: Double,
      damping: Double,
    ): Pair<Double, Double> {
      val r = springStep(x, vel, target, dt, stiffness, damping)
      return if (abs(r.first - target) < 0.0008 && abs(r.second) < 0.01) target to 0.0 else r
    }
  }
}

/**
 * Acceleration to deformation: the pill's position over a short window,
 * differentiated twice and averaged, scaled and clamped, then eased so a
 * single noisy frame cannot flick it. Tuned in dp/s².
 */
private class PillSquashModel {
  private val history = ArrayList<Pair<Double, Double>>()
  var isTracking = false
    private set
  private var value = 0.0

  fun start() {
    history.clear()
    value = 0.0
    isTracking = true
  }

  fun stop() {
    isTracking = false
    history.clear()
    value = 0.0
  }

  fun track(x: Double, now: Double, dt: Double): Double {
    if (!isTracking) return value
    history.add(x to now)
    val cutoff = now - SAMPLE_WINDOW
    history.removeAll { it.second < cutoff }
    val raw = (averageAcceleration() * SENSITIVITY).coerceIn(-MAX_DEFORMATION, MAX_DEFORMATION)
    val ease = (dt / RESPONSE_TIME).coerceIn(0.0, 1.0)
    value += (raw - value) * ease
    return value
  }

  private fun averageAcceleration(): Double {
    if (history.size < 3) return 0.0
    val velocities = ArrayList<Pair<Double, Double>>(history.size)
    for (i in 1 until history.size) {
      val dt = history[i].second - history[i - 1].second
      if (dt <= 0) continue
      velocities.add(
        (history[i].first - history[i - 1].first) / dt to
          (history[i].second + history[i - 1].second) / 2,
      )
    }
    if (velocities.size < 2) return 0.0
    var total = 0.0
    var count = 0
    for (i in 1 until velocities.size) {
      val dt = velocities[i].second - velocities[i - 1].second
      if (dt <= 0) continue
      total += (velocities[i].first - velocities[i - 1].first) / dt
      count++
    }
    return if (count == 0) 0.0 else total / count
  }

  private companion object {
    const val SAMPLE_WINDOW = 0.22
    const val SENSITIVITY = 0.00008
    const val MAX_DEFORMATION = 0.13
    const val RESPONSE_TIME = 0.14
  }
}

/**
 * Places a pill-sized child centred on [center] at [size], inside a parent it
 * matches the size of — so the pill can move and grow past that parent's
 * edges without ever changing its measured size. Both read on layout, not
 * composition, so a frame of motion is a relayout and nothing more.
 */
internal fun Modifier.pillPlacement(center: () -> Offset, size: () -> Size): Modifier =
  layout { measurable, constraints ->
    val s = size()
    val w = s.width.roundToInt().coerceAtLeast(1)
    val h = s.height.roundToInt().coerceAtLeast(1)
    val placeable = measurable.measure(Constraints.fixed(w, h))
    layout(constraints.minWidth, constraints.minHeight) {
      val c = center()
      placeable.place((c.x - w / 2f).roundToInt(), (c.y - h / 2f).roundToInt())
    }
  }

/**
 * The resting selection capsule. On dark liquid glass it deepens bright posters
 * slightly under a soft top-lit sheen so the selected tab reads cleanly over
 * both pure black and vivid artwork without turning milky.
 */
@Composable
internal fun FlatSelectionPill(
  color: Color,
  isDark: Boolean,
  glass: Boolean,
  modifier: Modifier,
) {
  Canvas(modifier) {
    val r = size.minDimension / 2f
    val corner = CornerRadius(r, r)
    if (glass && isDark) {
      // Soft frameless capsule (matching iOS 26/27 resting selection pill): lifts
      // charcoal glass over black without adding milky haze over vivid posters.
      drawRoundRect(
        color = Color.Black.copy(alpha = 0.10f),
        cornerRadius = corner,
      )
      drawRoundRect(
        brush = Brush.verticalGradient(
          0f to Color.White.copy(alpha = 0.13f),
          1f to Color.White.copy(alpha = 0.09f),
        ),
        cornerRadius = corner,
      )
    } else if (glass) {
      drawRoundRect(
        brush = Brush.verticalGradient(
          0f to Color.Black.copy(alpha = 0.09f),
          1f to Color.Black.copy(alpha = 0.06f),
        ),
        cornerRadius = corner,
      )
    } else {
      drawRoundRect(
        color = color,
        cornerRadius = corner,
      )
    }
  }
}

/**
 * The lifted pill: a clear liquid glass droplet lens over the tab bar that
 * refracts the bar's own tone-mapped glass and its active tab row, drawn above
 * both and free to stand 5dp proud of the bar's edges.
 */
@Composable
internal fun GlassSelectionPill(
  motion: GlassPillMotion,
  fillColor: Color,
  isDark: Boolean,
  barGlass: LayerBackdrop,
  tabRow: LayerBackdrop,
  modifier: Modifier,
) {
  val page = LocalGlassBackdrop.current ?: return
  val shape = remember { RoundedCornerShape(percent = 50) }
  val backdrop = remember(page, barGlass, tabRow, fillColor, isDark) {
    SelectionPillBackdrop(
      page = page,
      bar = barGlass,
      tabs = tabRow,
      isDark = isDark,
      fillAlpha = { 1f - motion.material },
      fillColor = fillColor,
      magnification = { 1f + 0.06f * motion.glassPresence },
    )
  }
  Box(
    modifier.drawBackdrop(
      backdrop = backdrop,
      shape = { shape },
      effects = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          lens(
            refractionHeight = LENS_HEIGHT.toPx() * motion.glassPresence,
            refractionAmount = LENS_AMOUNT.toPx() * motion.material,
            chromaticAberration = true,
            dispersionStrength = 1.15f,
          )
        }
      },
      highlight = {
        val alpha = motion.material * rimOf(motion.glassPresence)
        if (alpha > 0f) PILL_HIGHLIGHT.copy(alpha = alpha) else null
      },
      shadow = {
        val alpha = motion.material * rimOf(motion.glassPresence)
        if (alpha > 0f) PILL_SHADOW.copy(alpha = alpha) else null
      },
      innerShadow = {
        val alpha = motion.material * rimOf(motion.glassPresence)
        if (alpha > 0f) PILL_INNER_SHADOW.copy(alpha = alpha) else null
      },
      onDrawSurface = {
        val glow = motion.material * motion.glassPresence
        if (glow > 0.01f) {
          // Subtle internal illumination inside the lifted droplet (matching iOS touch glow).
          drawRect(
            brush = Brush.radialGradient(
              0f to Color.White.copy(alpha = (if (isDark) 0.11f else 0.18f) * glow),
              1f to Color.Transparent,
              center = Offset(size.width / 2f, size.height * 0.42f),
              radius = size.maxDimension * 0.72f,
            ),
            blendMode = BlendMode.Plus,
          )
        }
      },
    ),
  )
}

/** The rim and its shadow are gone by the time the hand-off is 55% through. */
private fun rimOf(presence: Float): Float = ((presence - 0.45f) / 0.55f).coerceIn(0f, 1f)

private val LENS_HEIGHT = 11.dp
private val LENS_AMOUNT = 15.dp

private val PILL_HIGHLIGHT = Highlight(
  width = 0.9.dp,
  blurRadius = 0.3.dp,
  style = HighlightStyle.Default(color = Color.White.copy(alpha = 0.55f), falloff = 1.45f),
)

private val PILL_SHADOW = Shadow(
  radius = 14.dp,
  offset = DpOffset(0.dp, 3.dp),
  color = Color.Black.copy(alpha = 0.28f),
)

private val PILL_INNER_SHADOW = InnerShadow(
  radius = 6.dp,
  offset = DpOffset(0.dp, 1.5.dp),
  color = Color.Black.copy(alpha = 0.14f),
)

/**
 * What the lifted droplet refracts, bottom to top: the page, the bar's
 * tone-mapped glass, the resting fill (fading out as the lens forms), and the
 * tab row with subtle optical magnification.
 */
private class SelectionPillBackdrop(
  private val page: Backdrop,
  private val bar: Backdrop,
  private val tabs: Backdrop,
  private val isDark: Boolean,
  private val fillAlpha: () -> Float,
  private val fillColor: Color,
  private val magnification: () -> Float,
) : Backdrop {

  override val isCoordinatesDependent: Boolean = true

  override fun DrawScope.drawBackdrop(
    density: Density,
    coordinates: LayoutCoordinates?,
    layerBlock: (GraphicsLayerScope.() -> Unit)?,
  ) {
    with(page) { drawBackdrop(density, coordinates, layerBlock) }
    with(bar) { drawBackdrop(density, coordinates, layerBlock) }
    val restShare = fillAlpha().coerceIn(0f, 1f)
    if (restShare > 0.005f) {
      val topLeft = Offset(-size.width, -size.height)
      val bigSize = Size(size.width * 3f, size.height * 3f)
      if (isDark) {
        drawRect(Color.Black.copy(alpha = 0.14f * restShare), topLeft = topLeft, size = bigSize)
        drawRect(Color.White.copy(alpha = 0.11f * restShare), topLeft = topLeft, size = bigSize)
      } else {
        drawRect(fillColor.copy(alpha = fillColor.alpha * restShare), topLeft = topLeft, size = bigSize)
      }
    }
    val zoom = magnification()
    if (zoom > 1.001f) {
      scale(zoom, zoom, pivot = Offset(size.width / 2f, size.height / 2f)) {
        with(tabs) { drawBackdrop(density, coordinates, layerBlock) }
      }
    } else {
      with(tabs) { drawBackdrop(density, coordinates, layerBlock) }
    }
  }
}
