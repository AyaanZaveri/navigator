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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.View
import android.view.ViewGroup
import android.view.Window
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

// parity: platform.splash
/**
 * The launch splash exit. The mark draws back a little, then grows from the
 * play cutout's center so the cutout opens straight into the app. The static
 * splash comes from the theme (`splash_mark_*`); this view takes over its last
 * frame with the same mark, so the handoff does not jump. iOS runs the same
 * reveal in `apple/Navigator/Shell/SplashReveal.swift`; keep the values in
 * step. iOS also settles the needle like a compass while it waits for content.
 * Android shows the splash only until the app is ready, so a settle here
 * would only add time; it belongs in the system splash once that can animate
 * without blinking at the handoff.
 *
 * The system hands the splash over at the app's first frame, which is the
 * empty launching frame. As the platform guide asks, the exit waits until
 * the app is visually stable: the mark holds still while the tabs compose,
 * load their first images and compile their shaders behind it, and the
 * reveal starts once the tabs have drawn ([contentReady]) and frames run
 * on time again, or after [MAX_HOLD_MS] (swift's 2s limit). Without the
 * wait, the reveal ran through those frames and stuttered.
 */
object SplashReveal {
  /** True once the app's content has drawn. [RootView] sets it. */
  @Volatile private var content = false

  /** Marks the app's content as drawn, so the reveal can start once frames settle. */
  fun contentReady() {
    content = true
  }

  /** Hands the system splash to the reveal. Call from `onCreate` (android 12+ only). */
  fun install(activity: Activity) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    // a warm start keeps the process: the new activity's content has not drawn yet.
    content = false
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

    // hold the still mark until the content has drawn and no frame has run late for QUIET_MS:
    // frames measured end to end with the render thread, or no frames at all once the page
    // stops changing. never hold longer than MAX_HOLD_MS.
    val window = activity.window
    val refresh = activity.display?.refreshRate?.takeIf { it > 0f } ?: 60f
    val budgetNanos = (1_000_000_000L / refresh * BUDGET_FRAMES).toLong()
    // the content's frames are counted once rendered: the first ones compile its shaders and upload
    // its images, so the quiet window only starts after them.
    var contentFrames = 0
    val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
      if (content) contentFrames++
      if (!content || metrics.getMetric(FrameMetrics.TOTAL_DURATION) > budgetNanos) reveal.lastLateFrame = SystemClock.uptimeMillis()
    }
    window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
    reveal.isSettled = {
      content && contentFrames >= CONTENT_FRAMES && SystemClock.uptimeMillis() - reveal.lastLateFrame >= QUIET_MS
    }
    reveal.onReady = { runCatching { window.removeOnFrameMetricsAvailableListener(listener) } }
    reveal.postDelayed({ reveal.start() }, MAX_HOLD_MS)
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
    private val shapeOnScreen = Path()
    private val cutoutOnScreen = Path()
    private var elapsed = 0f

    /** Set once the app is stable (see [isSettled]); the reveal starts then. */
    var ready = false
      private set

    /** When the last frame ran over budget, in uptime milliseconds. */
    var lastLateFrame = SystemClock.uptimeMillis()

    /** True once the content has drawn and frames run on time. */
    var isSettled: () -> Boolean = { true }

    /** Runs once, as the reveal starts. */
    var onReady: () -> Unit = {}

    /** Starts the reveal, from the settle check or the hold limit. */
    fun start() {
      if (ready) return
      ready = true
      onReady()
      invalidate()
    }

    /**
     * Runs the reveal one frame at a time. Each step is capped, so a stalled
     * frame pauses the motion instead of skipping part of it.
     */
    fun play(onEnd: () -> Unit) {
      var last = 0L
      val choreographer = Choreographer.getInstance()
      choreographer.postFrameCallback(object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
          val step = if (last == 0L) 0f else ((frameTimeNanos - last) / 1_000_000f).coerceAtMost(MAX_STEP_MS)
          last = frameTimeNanos
          if (!ready && isSettled()) start()
          // the still mark does not redraw while it holds: a redraw would render the whole window
          // (the glass tab bar too) each frame and keep the app from settling.
          if (ready) {
            elapsed += step
            invalidate()
          }
          if (elapsed >= DRAW_BACK_MS + OPEN_MS) onEnd() else choreographer.postFrameCallback(this)
        }
      })
    }

    override fun onDraw(canvas: Canvas) {
      var scale = 1f
      var bodyAlpha = 1f
      val opening = elapsed > DRAW_BACK_MS
      if (!opening) {
        scale = 1f - (1f - DRAW_BACK_SCALE) * STANDARD.getInterpolation(elapsed / DRAW_BACK_MS)
      } else {
        val e = ((elapsed - DRAW_BACK_MS) / OPEN_MS).coerceIn(0f, 1f)
        // the cutout must cover the far corners at the end, on a phone or a tablet.
        val halfDiagonal = hypot(width.toFloat(), height.toFloat()) / 2f
        val openScale = max(MIN_OPEN_SCALE, halfDiagonal / (CUTOUT_INRADIUS * unit) * 1.15f)
        // grow on a log scale so the zoom reads as even speed, then accelerate out.
        scale = DRAW_BACK_SCALE * exp(ln(openScale / DRAW_BACK_SCALE) * GROW.getInterpolation(e))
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

      if (!opening) {
        // until the cutout opens, the play button stays the background color, as on the
        // system splash, so the app does not show through it early.
        canvas.drawColor(background)
        needle.transform(matrix, shapeOnScreen)
        shader.setLocalMatrix(matrix)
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

  private const val DRAW_BACK_MS = 180f
  private const val OPEN_MS = 380f
  // about one and a half frames at 60hz.
  private const val MAX_STEP_MS = 24f
  // the longest the mark holds for the app, as swift's 2s limit.
  private const val MAX_HOLD_MS = 2_000L
  // how long frames must run on time (or not run at all) before the reveal starts.
  private const val QUIET_MS = 150L
  // rendered frames of the content before the quiet window can start.
  private const val CONTENT_FRAMES = 2
  // a frame counts as on time within one and a half refresh intervals.
  private const val BUDGET_FRAMES = 1.5f
  private const val DRAW_BACK_SCALE = 0.86f
  private const val MIN_OPEN_SCALE = 60f
  // the play cutout's inscribed circle radius, in path units.
  private const val CUTOUT_INRADIUS = 8.2f
  private const val ORIGIN_X = 49f
  private const val ORIGIN_Y = 50f
  private const val MARK_WIDTH = 84f
  private const val MARK_SHARE = 0.5f
  private val STANDARD = PathInterpolator(0.4f, 0f, 0.2f, 1f)
  private val GROW = PathInterpolator(0.55f, 0f, 0.85f, 1f)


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
