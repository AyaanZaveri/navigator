package app.navigator.platform

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Looper
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.window.SplashScreenView
import androidx.annotation.RequiresApi
import androidx.core.graphics.PathParser
import app.navigator.R
import app.navigator.core.AppearancePreference
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max

/**
 * The launch splash exit. The mark draws back a little, then grows from the
 * play cutout's center so the cutout opens straight into the app. The static
 * splash comes from the theme (`splash_mark_*`); this view takes over its last
 * frame with the same mark, so the handoff does not jump. Then the needle
 * settles like a compass while the play button holds still, the mark draws
 * back, and the cutout opens. iOS runs the same motion in
 * `apple/Navigator/Shell/SplashReveal.swift`; keep the values in step.
 */
object SplashReveal {
  /** Hands the system splash to the reveal. Call from `onCreate` (android 12+ only). */
  fun install(activity: Activity) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    activity.splashScreen.setOnExitAnimationListener { splash -> start(activity, splash) }
  }

  /**
   * Points the next launch's splash at the person's appearance, so an in-app
   * light or dark choice also colors the splash (android 13+). The system
   * stores the choice, so this only needs to run when it changes.
   */
  fun applyAppearance(activity: Activity, appearance: AppearancePreference) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    activity.splashScreen.setSplashScreenTheme(
      when (appearance) {
        AppearancePreference.system -> Resources.ID_NULL
        AppearancePreference.light -> R.style.Theme_Navigator_SplashLight
        AppearancePreference.dark -> R.style.Theme_Navigator_SplashDark
      },
    )
  }

  @RequiresApi(Build.VERSION_CODES.S)
  private fun start(activity: Activity, splash: SplashScreenView) {
    val root = activity.window.decorView as? ViewGroup
    val icon = splash.iconView
    // with animations removed in system settings the splash just disappears, as the system's does.
    if (root == null || icon == null || !ValueAnimator.areAnimatorsEnabled()) {
      splash.remove()
      return
    }
    // read the colors from the splash the system showed: a stored in-app appearance can
    // differ from the current configuration.
    val background = (splash.background as? ColorDrawable)?.color ?: Color.BLACK
    val dark = Color.luminance(background) < 0.5f
    val location = IntArray(2)
    icon.getLocationInWindow(location)
    val reveal = RevealView(
      context = activity,
      background = background,
      top = if (dark) DARK_TOP else LIGHT_TOP,
      bottom = if (dark) DARK_BOTTOM else LIGHT_BOTTOM,
      // the icon view is the 192dp visible circle; the mark spans half of it (96dp).
      markPx = icon.width * MARK_SHARE,
      centerX = location[0] + icon.width / 2f,
      centerY = location[1] + icon.height / 2f,
    )
    root.addView(reveal, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    splash.remove()

    // the first app frame can hold the main thread for a while (home composes behind the
    // splash). the reveal opens only once the thread goes idle, so the mark holds through
    // that frame instead of jumping ahead, but never waits longer than START_TIMEOUT_MS.
    val ready = { reveal.ready = true }
    Looper.myQueue().addIdleHandler {
      ready()
      false
    }
    reveal.postDelayed(ready, START_TIMEOUT_MS)
    reveal.play { root.removeView(reveal) }
  }

  @SuppressLint("ViewConstructor")
  private class RevealView(
    context: Context,
    private val background: Int,
    top: Int,
    bottom: Int,
    markPx: Float,
    private val centerX: Float,
    private val centerY: Float,
  ) : View(context) {
    private val unit = markPx / MARK_WIDTH
    private val mark = PathParser.createPathFromPathData(MARK_PATH).apply { fillType = Path.FillType.EVEN_ODD }
    private val needle = PathParser.createPathFromPathData(MARK_PATH.substring(0, MARK_PATH.indexOf("ZM") + 1))
    private val cutout = PathParser.createPathFromPathData(MARK_PATH.substring(MARK_PATH.indexOf("ZM") + 1))
    private val shader = LinearGradient(0f, 8f, 0f, 92f, top, bottom, Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = this@RevealView.shader }
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background }
    private val matrix = Matrix()
    private val needleMatrix = Matrix()
    private val shapeOnScreen = Path()
    private val cutoutOnScreen = Path()
    private var elapsed = 0f

    /** Set once the app's first frames are done; the motion starts then. */
    var ready = false

    /**
     * Runs the settle and the reveal one frame at a time. Each step is capped, so a stalled
     * frame pauses the motion instead of skipping part of it.
     */
    fun play(onEnd: () -> Unit) {
      var last = 0L
      val choreographer = Choreographer.getInstance()
      choreographer.postFrameCallback(object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
          val step = if (last == 0L) 0f else ((frameTimeNanos - last) / 1_000_000f).coerceAtMost(MAX_STEP_MS)
          last = frameTimeNanos
          if (ready) elapsed += step
          invalidate()
          if (elapsed >= SETTLE_MS + OPEN_MS) onEnd() else choreographer.postFrameCallback(this)
        }
      })
    }

    override fun onDraw(canvas: Canvas) {
      var scale = 1f
      var bodyAlpha = 1f
      if (elapsed <= SETTLE_MS) {
        // the mark draws back over the settle's last swings, so the settle is the wind-up.
        val drawBack = ((elapsed - (SETTLE_MS - ANTICIPATE_MS)) / ANTICIPATE_MS).coerceIn(0f, 1f)
        scale = 1f - (1f - ANTICIPATE_SCALE) * STANDARD.getInterpolation(drawBack)
      } else {
        val e = ((elapsed - SETTLE_MS) / OPEN_MS).coerceIn(0f, 1f)
        // the cutout must cover the far corners at the end, on a phone or a tablet.
        val halfDiagonal = hypot(width.toFloat(), height.toFloat()) / 2f
        val openScale = max(MIN_OPEN_SCALE, halfDiagonal / (CUTOUT_INRADIUS * unit) * 1.15f)
        // grow on a log scale so the zoom reads as even speed, then accelerate out.
        scale = ANTICIPATE_SCALE * exp(ln(openScale / ANTICIPATE_SCALE) * GROW.getInterpolation(e))
        // fade the body as it covers the corners, so the screen never flashes solid teal.
        bodyAlpha = 1f - ((e - 0.7f) / 0.3f).coerceIn(0f, 1f)
      }
      // the zoom is fixed on the play cutout's center (49, 50), so the cutout stays centered.
      // at rest the mark's own center (50, 50) sits on the splash icon's center.
      matrix.reset()
      matrix.postTranslate(-ORIGIN_X, -ORIGIN_Y)
      matrix.postScale(unit * scale, unit * scale)
      matrix.postTranslate(centerX + (ORIGIN_X - 50f) * unit, centerY + (ORIGIN_Y - 50f) * unit)
      cutout.transform(matrix, cutoutOnScreen)

      val angle = needleAngle(elapsed)
      if (angle != 0f) {
        // mid-settle the needle turns and the play button holds still, drawn over it in the
        // background color.
        canvas.drawColor(background)
        needleMatrix.setRotate(angle, 50f, 50f)
        needleMatrix.postConcat(matrix)
        needle.transform(needleMatrix, shapeOnScreen)
        shader.setLocalMatrix(needleMatrix)
        canvas.drawPath(shapeOnScreen, paint)
        canvas.drawPath(cutoutOnScreen, backgroundPaint)
        return
      }
      mark.transform(matrix, shapeOnScreen)
      shader.setLocalMatrix(matrix)
      canvas.save()
      canvas.clipOutPath(cutoutOnScreen)
      canvas.drawColor(background)
      canvas.restore()
      paint.alpha = (bodyAlpha * 255).toInt()
      canvas.drawPath(shapeOnScreen, paint)
    }
  }

  /** The needle's angle [ms] into the settle: a damped swing back to rest. */
  private fun needleAngle(ms: Float): Float {
    var from = 0f
    var start = 0f
    for ((to, length, curve) in SETTLE) {
      if (ms < start + length) return from + (to - from) * curve.getInterpolation((ms - start) / length)
      start += length
      from = to
    }
    return 0f
  }

  private const val ANTICIPATE_MS = 220f
  private const val OPEN_MS = 380f
  // about one and a half frames at 60hz.
  private const val MAX_STEP_MS = 24f
  private const val START_TIMEOUT_MS = 400L
  private const val ANTICIPATE_SCALE = 0.86f
  private const val MIN_OPEN_SCALE = 60f
  // the play cutout's inscribed circle radius, in path units.
  private const val CUTOUT_INRADIUS = 8.2f
  private const val ORIGIN_X = 49f
  private const val ORIGIN_Y = 50f
  private const val MARK_WIDTH = 84f
  private const val MARK_SHARE = 0.5f
  private val STANDARD = PathInterpolator(0.4f, 0f, 0.2f, 1f)
  private val GROW = PathInterpolator(0.55f, 0f, 0.85f, 1f)

  // the needle settle: a kick that leaves fast, then swings that ease in and out.
  private val NEEDLE_OUT = PathInterpolator(0f, 0f, 0.2f, 1f)
  private val NEEDLE_SWING = PathInterpolator(0.45f, 0f, 0.55f, 1f)
  private val SETTLE = listOf(
    Triple(-12f, 110f, NEEDLE_OUT),
    Triple(7f, 140f, NEEDLE_SWING),
    Triple(-3f, 110f, NEEDLE_SWING),
    Triple(0f, 100f, NEEDLE_SWING),
  )
  private const val SETTLE_MS = 460f

  // keep in step with drawable/splash_mark_light.xml and splash_mark_dark.xml.
  private const val LIGHT_TOP = 0xFF17AB9C.toInt()
  private const val LIGHT_BOTTOM = 0xFF006B66.toInt()
  private const val DARK_TOP = 0xFF74F6E5.toInt()
  private const val DARK_BOTTOM = 0xFF0CC3B3.toInt()
  private const val MARK_PATH =
    "M87.06 8.52A3.2 3.2 0 0 1 91.48 12.94C77.87 33.91 86.5 56.4 67 72C51.85 84.12 33.07 78.41 12.94 91.48" +
      "A3.2 3.2 0 0 1 8.52 87.06C22.13 66.09 13.5 43.6 33 28C48.15 15.88 66.93 21.59 87.06 8.52Z" +
      "M45.66 35.58A3.2 3.2 0 0 0 40.8 38.31L40.8 61.69A3.2 3.2 0 0 0 45.66 64.42L64.9 52.74" +
      "A3.2 3.2 0 0 0 64.9 47.26Z"
}
