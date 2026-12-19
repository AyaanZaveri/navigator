package app.navigator.platform

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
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
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.window.SplashScreenView
import androidx.annotation.RequiresApi
import androidx.core.animation.doOnEnd
import androidx.core.graphics.PathParser
import androidx.core.view.updateLayoutParams
import app.navigator.R
import app.navigator.core.AppearancePreference
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.os.HandlerThread
import android.os.Process
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max

// parity: platform.splash
/**
 * The launch splash exit. The mark draws back a little, then grows from the
 * play cutout's center so the cutout opens straight into the app. The static
 * splash comes from the theme (`splash_mark_*`). iOS runs the same reveal in
 * `apple/Navigator/Shell/SplashReveal.swift`; keep the values in step. iOS
 * also settles the needle like a compass while it waits for content.
 * Android shows the splash only until the app is ready, so a settle here
 * would only add time.
 *
 * The app draws its own copy of the splash (the background and the mark) in
 * its window from its very first frame ([install] runs in `onCreate`), so
 * the system splash hands over to an identical picture. When the copy was
 * added only once the system handed over, one frame of the app's loading
 * page showed between the two.
 *
 * As the platform guide asks, the exit waits until the app is visually
 * stable: the mark holds still while the tabs compose, load their first
 * images and compile their shaders behind it. The reveal starts once the
 * tabs have drawn ([contentReady]) and frames run on time again, at most
 * [SETTLE_MS] after that, or after [MAX_HOLD_MS] (swift's 2s limit).
 *
 * The reveal draws its two layers once (the background with the cutout, and
 * the mark) and then only changes their scale and alpha, so a frame costs the
 * main thread almost nothing and the render thread redraws no path it has.
 * A [ValueAnimator] keeps it on schedule through a late frame.
 */
object SplashReveal {
  /** True once the app's content has drawn. [RootView] sets it. */
  @Volatile private var content = false

  private var session: Session? = null

  /** Marks the app's content as drawn, so the reveal can start once frames settle. */
  fun contentReady() {
    content = true
  }

  /**
   * Draws the splash copy and takes over the system splash (android 12+). Call from `onCreate`
   * after `super.onCreate`. [restoring] is true when the activity is recreated (a rotation),
   * which shows no splash. [appearance] picks the colors, as the system's splash theme does.
   */
  fun install(activity: Activity, restoring: Boolean, appearance: AppearancePreference) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    // a warm start keeps the process: the new activity's content has not drawn yet.
    content = false
    session = null
    if (!restoring && ValueAnimator.areAnimatorsEnabled()) {
      session = Session(activity, backgroundColor(activity, appearance)).also { it.attach() }
    }
    activity.splashScreen.setOnExitAnimationListener { splash -> handOff(activity, splash) }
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

  /** The splash background the system shows for [appearance]: the splash themes' colors. */
  private fun backgroundColor(activity: Activity, appearance: AppearancePreference): Int {
    val night = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    return when (appearance) {
      AppearancePreference.light -> LIGHT_BACKGROUND
      AppearancePreference.dark -> DARK_BACKGROUND
      AppearancePreference.system -> if (night) DARK_BACKGROUND else LIGHT_BACKGROUND
    }
  }

  @RequiresApi(Build.VERSION_CODES.S)
  private fun handOff(activity: Activity, splash: SplashScreenView) {
    val icon = splash.iconView
    // with animations removed in system settings the splash just disappears, as the system's does.
    if (icon == null || !ValueAnimator.areAnimatorsEnabled()) {
      splash.remove()
      return
    }
    // read the color from the splash the system showed, in case it differs from the copy's guess.
    val background = (splash.background as? ColorDrawable)?.color ?: Color.BLACK
    // a recreated activity that still got a splash (after the process was killed) has no copy yet.
    val current = session ?: Session(activity, background).also {
      session = it
      it.attach()
    }
    val location = IntArray(2)
    icon.getLocationInWindow(location)
    // the icon view is the 192dp visible circle; the mark spans half of it (96dp).
    current.place(
      centerX = location[0] + icon.width / 2f,
      centerY = location[1] + icon.height / 2f,
      markPx = icon.width * MARK_SHARE,
      background = background,
    )
    splash.remove()
  }

  /** One launch's splash copy: attached in `onCreate`, held, revealed, then removed. */
  private class Session(private val activity: Activity, background: Int) {
    private val root = activity.window.decorView as ViewGroup
    private val hole = HoleView(activity, background)
    private val mark = MarkView(activity, background)
    private var started = false
    private var surface: RevealSurface? = null

    fun attach() {
      root.addView(hole, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
      root.addView(mark, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
      hold()
    }

    /** Moves the copy onto the system splash's icon, should they differ, and matches its color. */
    fun place(centerX: Float, centerY: Float, markPx: Float, background: Int) {
      mark.place(centerX, centerY, markPx / MARK_WIDTH)
      mark.setBackground(background)
      hole.setBackground(background)
      // the reveal's own surface, drawn from its own thread (see RevealSurface). added after the
      // app's first frame, so creating it never delays that frame; the views cover until then.
      if (surface == null && root.width > 0) {
        val scene = Scene(background, mark.pivotX, mark.pivotY, mark.unit, root.width.toFloat(), root.height.toFloat())
        surface = RevealSurface(activity, scene) { dropViews() }.also {
          root.addView(it, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
      }
    }

    /**
     * Removes the views once the surface shows the same still frame, a few window frames after it
     * posted it so it is surely on screen. From then on nothing the reveal shows waits for the
     * main thread: a stall there used to keep the views up while the surface had already played
     * most of the reveal under them.
     */
    private fun dropViews() {
      var frames = 0
      Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
          if (++frames < SWAP_FRAMES) {
            Choreographer.getInstance().postFrameCallback(this)
            // a frame must draw for the count to advance while the page is still.
            mark.invalidate()
            return
          }
          root.removeView(hole)
          root.removeView(mark)
        }
      })
    }

    /**
     * Holds the still mark until the content has drawn and its first frames have run, so they do
     * not run under the reveal. Frames measured end to end with the render thread count as quiet
     * within budget. Once the content has drawn, it waits at most SETTLE_MS for quiet, and never
     * longer than MAX_HOLD_MS in all (a hung session restore).
     */
    private fun hold() {
      val window = activity.window
      val refresh = activity.display?.refreshRate?.takeIf { it > 0f } ?: 60f
      val budgetNanos = (1_000_000_000L / refresh * BUDGET_FRAMES).toLong()
      var contentFrames = 0
      var contentAt = 0L
      var lastLateFrame = SystemClock.uptimeMillis()
      val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        if (content) {
          if (contentFrames == 0) contentAt = SystemClock.uptimeMillis()
          contentFrames++
        }
        if (!content || metrics.getMetric(FrameMetrics.TOTAL_DURATION) > budgetNanos) lastLateFrame = SystemClock.uptimeMillis()
      }
      window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
      val launched = SystemClock.uptimeMillis()
      // polls once a frame without drawing anything: the still mark does not redraw while it holds.
      Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
          if (started) return
          val now = SystemClock.uptimeMillis()
          val drawn = content && contentFrames >= CONTENT_FRAMES
          val quiet = now - lastLateFrame >= QUIET_MS
          if ((drawn && (quiet || now - contentAt >= SETTLE_MS)) || now - launched >= MAX_HOLD_MS) {
            started = true
            runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
            play()
          } else {
            Choreographer.getInstance().postFrameCallback(this)
          }
        }
      })
    }

    /**
     * The reveal: the mark draws back a little, then the cutout opens past the window's corners.
     * A late frame skips ahead rather than stretching the motion, and each frame only sets scale
     * and alpha on the two prepared views.
     */
    private fun play() {
      // the views may already be gone (the surface took over), so ask the window.
      if (!root.isAttachedToWindow) return
      val width = root.width.toFloat()
      val height = root.height.toFloat()
      // the surface already shows the same still frame on top, so the views can go at once.
      surface?.takeIf { it.ready }?.let { revealing ->
        revealing.play { root.removeView(revealing) }
        root.removeView(hole)
        root.removeView(mark)
        return
      }
      surface?.let { root.removeView(it) }
      // the background grows to twice the window's diagonal around the pivot, so it still covers
      // the window while the mark draws back below full size. set with the first scale below, so
      // the larger size and its offset land in the same frame.
      val reach = hypot(width, height)
      val side = (reach * 2).toInt()
      // edit the params the decor view gave it: a plain LayoutParams breaks its layout.
      hole.updateLayoutParams {
        this.width = side
        this.height = side
      }
      hole.translationX = mark.pivotX - reach
      hole.translationY = mark.pivotY - reach
      hole.pivotX = reach
      hole.pivotY = reach
      hole.cut(reach, mark.unit)
      // the cutout must cover the far corners at the end, on a phone or a tablet.
      val openScale = max(MIN_OPEN_SCALE, reach / 2f / (CUTOUT_INRADIUS * mark.unit) * 1.15f)
      val total = DRAW_BACK_MS + OPEN_MS
      ValueAnimator.ofFloat(0f, total).apply {
        duration = total.toLong()
        interpolator = LinearInterpolator()
        addUpdateListener { animator ->
          val elapsed = animator.animatedValue as Float
          val scale: Float
          var bodyAlpha = 1f
          if (elapsed <= DRAW_BACK_MS) {
            scale = 1f - (1f - DRAW_BACK_SCALE) * STANDARD.getInterpolation(elapsed / DRAW_BACK_MS)
          } else {
            // the one redraw: until the cutout opens, the play button stays the background color,
            // as on the system splash, so the app does not show through it early.
            hole.open()
            val e = ((elapsed - DRAW_BACK_MS) / OPEN_MS).coerceIn(0f, 1f)
            // grow on a log scale so the zoom reads as even speed, then accelerate out.
            scale = DRAW_BACK_SCALE * exp(ln(openScale / DRAW_BACK_SCALE) * GROW.getInterpolation(e))
            // fade the body as it covers the corners, so the screen never flashes solid teal.
            bodyAlpha = 1f - ((e - 0.7f) / 0.3f).coerceIn(0f, 1f)
          }
          hole.scaleX = scale
          hole.scaleY = scale
          mark.scaleX = scale
          mark.scaleY = scale
          mark.alpha = bodyAlpha
        }
        doOnEnd {
          root.removeView(hole)
          root.removeView(mark)
        }
        start()
      }
    }
  }

  /**
   * One frame of the reveal at [elapsed] milliseconds: the background with the play cutout and
   * the mark, scaled about the cutout's center. Only the reveal thread draws it.
   */
  private class Scene(
    private val background: Int,
    private val pivotX: Float,
    private val pivotY: Float,
    private val unit: Float,
    private val width: Float,
    private val height: Float,
  ) {
    private val dark = Color.luminance(background) < 0.5f
    private val mark = PathParser.createPathFromPathData(MARK_PATH).apply { fillType = Path.FillType.EVEN_ODD }
    private val needle = PathParser.createPathFromPathData(MARK_PATH.substring(0, MARK_PATH.indexOf("ZM") + 1))
    private val cutout = PathParser.createPathFromPathData(MARK_PATH.substring(MARK_PATH.indexOf("ZM") + 1))
    private val shader = LinearGradient(0f, 8f, 0f, 92f, if (dark) DARK_TOP else LIGHT_TOP, if (dark) DARK_BOTTOM else LIGHT_BOTTOM, Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = this@Scene.shader }
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background }
    private val matrix = Matrix()
    private val shapeOnScreen = Path()
    private val cutoutOnScreen = Path()
    // the cutout must cover the far corners at the end, on a phone or a tablet.
    private val openScale = max(MIN_OPEN_SCALE, hypot(width, height) / 2f / (CUTOUT_INRADIUS * unit) * 1.15f)

    val total = DRAW_BACK_MS + OPEN_MS

    fun draw(canvas: Canvas, elapsed: Float) {
      var scale: Float
      var bodyAlpha = 1f
      val opening = elapsed > DRAW_BACK_MS
      if (!opening) {
        scale = 1f - (1f - DRAW_BACK_SCALE) * STANDARD.getInterpolation(elapsed / DRAW_BACK_MS)
      } else {
        val e = ((elapsed - DRAW_BACK_MS) / OPEN_MS).coerceIn(0f, 1f)
        // grow on a log scale so the zoom reads as even speed, then accelerate out.
        scale = DRAW_BACK_SCALE * exp(ln(openScale / DRAW_BACK_SCALE) * GROW.getInterpolation(e))
        // fade the body as it covers the corners, so the screen never flashes solid teal.
        bodyAlpha = 1f - ((e - 0.7f) / 0.3f).coerceIn(0f, 1f)
      }
      matrix.reset()
      matrix.postTranslate(-ORIGIN_X, -ORIGIN_Y)
      matrix.postScale(unit * scale, unit * scale)
      matrix.postTranslate(pivotX, pivotY)
      cutout.transform(matrix, cutoutOnScreen)
      shader.setLocalMatrix(matrix)
      canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
      if (!opening) {
        // until the cutout opens, the play button stays the background color, as on the
        // system splash, so the app does not show through it early.
        canvas.drawColor(background)
        needle.transform(matrix, shapeOnScreen)
        paint.alpha = 255
        canvas.drawPath(shapeOnScreen, paint)
        canvas.drawPath(cutoutOnScreen, backgroundPaint)
        return
      }
      mark.transform(matrix, shapeOnScreen)
      canvas.save()
      canvas.clipOutPath(cutoutOnScreen)
      canvas.drawColor(background)
      canvas.restore()
      paint.alpha = (bodyAlpha * 255).toInt()
      canvas.drawPath(shapeOnScreen, paint)
    }
  }

  /**
   * The reveal on its own surface above the window, drawn from its own thread with its own frame
   * clock. The app's main thread is busy just then (Home's first images and rows arrive), and a
   * reveal it drives drops every frame the main thread runs late. This one keeps time whatever
   * the main thread does; only the app showing through the cutout can lag. It shows the still
   * frame as soon as it exists ([ready]), on top of the identical views.
   */
  @SuppressLint("ViewConstructor")
  private class RevealSurface(context: Context, private val scene: Scene, private val onStill: () -> Unit) :
    SurfaceView(context), SurfaceHolder.Callback {
    private val thread = HandlerThread("splash-reveal", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    // read on the reveal thread only.
    private var alive = false

    /** True once the still frame is on screen. Main thread. */
    var ready = false
      private set

    init {
      holder.setFormat(PixelFormat.TRANSLUCENT)
      setZOrderOnTop(true)
      holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
      handler.post {
        alive = true
        draw(0f)
        post {
          ready = true
          onStill()
        }
      }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
      // the surface goes when this returns: stop the thread drawing into it first.
      val stopped = CountDownLatch(1)
      handler.post {
        alive = false
        stopped.countDown()
      }
      stopped.await(250, TimeUnit.MILLISECONDS)
      thread.quitSafely()
    }

    /** Runs the reveal on the reveal thread, then [onEnd] on the main thread. */
    fun play(onEnd: () -> Unit) {
      handler.post {
        val choreographer = Choreographer.getInstance()
        var start = 0L
        choreographer.postFrameCallback(object : Choreographer.FrameCallback {
          override fun doFrame(frameTimeNanos: Long) {
            if (!alive) return
            if (start == 0L) start = frameTimeNanos
            val elapsed = (frameTimeNanos - start) / 1_000_000f
            draw(elapsed.coerceAtMost(scene.total))
            if (elapsed >= scene.total) post(onEnd) else choreographer.postFrameCallback(this)
          }
        })
      }
    }

    private fun draw(elapsed: Float) {
      if (!alive) return
      val canvas = runCatching { holder.lockHardwareCanvas() }.getOrNull() ?: return
      try {
        scene.draw(canvas, elapsed)
      } finally {
        holder.unlockCanvasAndPost(canvas)
      }
    }
  }

  /** The splash background; once the reveal starts, with the play cutout at its center. */
  @SuppressLint("ViewConstructor")
  private class HoleView(context: Context, private var background: Int) : View(context) {
    private val cutout = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background }
    private var opened = false

    fun setBackground(color: Int) {
      if (color == background) return
      background = color
      paint.color = color
      invalidate()
    }

    /** Places the cutout with its center (49, 50) at ([reach], [reach]), this view's center. */
    fun cut(reach: Float, unit: Float) {
      val matrix = Matrix().apply {
        postTranslate(-ORIGIN_X, -ORIGIN_Y)
        postScale(unit, unit)
        postTranslate(reach, reach)
      }
      PathParser.createPathFromPathData(MARK_PATH.substring(MARK_PATH.indexOf("ZM") + 1)).transform(matrix, cutout)
    }

    fun open() {
      if (opened) return
      opened = true
      invalidate()
    }

    override fun onDraw(canvas: Canvas) {
      if (!opened) {
        canvas.drawColor(background)
        return
      }
      canvas.save()
      canvas.clipOutPath(cutout)
      canvas.drawPaint(paint)
      canvas.restore()
    }
  }

  /**
   * The mark with its gradient and the play cutout as a hole. Until [place] moves it onto the
   * system splash's icon, it sits where the system centers that icon: the middle of the window,
   * 96dp wide.
   */
  @SuppressLint("ViewConstructor")
  private class MarkView(context: Context, background: Int) : View(context) {
    private val dark = Color.luminance(background) < 0.5f
    private val shape = Path()
    private val source = PathParser.createPathFromPathData(MARK_PATH).apply { fillType = Path.FillType.EVEN_ODD }
    private val shader = LinearGradient(0f, 8f, 0f, 92f, if (dark) DARK_TOP else LIGHT_TOP, if (dark) DARK_BOTTOM else LIGHT_BOTTOM, Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = this@MarkView.shader }
    private var placed = false

    /** Path units to pixels. */
    var unit = MARK_DP * resources.displayMetrics.density / MARK_WIDTH
      private set

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
      if (!placed) position(w / 2f, h / 2f, unit)
    }

    fun place(centerX: Float, centerY: Float, unit: Float) {
      placed = true
      position(centerX, centerY, unit)
    }

    /** The system splash's color can differ from the guess (a stored appearance); match it. */
    fun setBackground(color: Int) {
      val darkNow = Color.luminance(color) < 0.5f
      if (darkNow == dark) return
      paint.shader = LinearGradient(0f, 8f, 0f, 92f, if (darkNow) DARK_TOP else LIGHT_TOP, if (darkNow) DARK_BOTTOM else LIGHT_BOTTOM, Shader.TileMode.CLAMP)
      position(pivotX - (ORIGIN_X - 50f) * unit, pivotY - (ORIGIN_Y - 50f) * unit, unit)
    }

    /** Puts the mark's center (50, 50) at ([centerX], [centerY]); the zoom pivots on the cutout's. */
    private fun position(centerX: Float, centerY: Float, unit: Float) {
      this.unit = unit
      // the zoom is fixed on the play cutout's center (49, 50), so the cutout stays centered.
      pivotX = centerX + (ORIGIN_X - 50f) * unit
      pivotY = centerY + (ORIGIN_Y - 50f) * unit
      val matrix = Matrix().apply {
        postTranslate(-ORIGIN_X, -ORIGIN_Y)
        postScale(unit, unit)
        postTranslate(pivotX, pivotY)
      }
      source.transform(matrix, shape)
      shape.fillType = Path.FillType.EVEN_ODD
      (paint.shader as LinearGradient).setLocalMatrix(matrix)
      invalidate()
    }

    override fun onDraw(canvas: Canvas) {
      canvas.drawPath(shape, paint)
    }
  }

  private const val DRAW_BACK_MS = 180f
  private const val OPEN_MS = 380f
  // the longest the mark holds for the app, as swift's 2s limit.
  private const val MAX_HOLD_MS = 2_000L
  // how long frames must run on time (or not run at all) before the reveal starts.
  private const val QUIET_MS = 150L
  // the longest the mark waits for quiet frames once the content has drawn. a debug build or a
  // busy window never goes quiet, and the mark then held for the full 2s.
  private const val SETTLE_MS = 250L
  // rendered frames of the content before the quiet window can start.
  private const val CONTENT_FRAMES = 2
  // window frames between the surface's still frame and removing the views under it.
  private const val SWAP_FRAMES = 3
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
  // the mark's width on the system splash: half of the 192dp icon circle.
  private const val MARK_DP = 96f
  private val STANDARD = PathInterpolator(0.4f, 0f, 0.2f, 1f)
  private val GROW = PathInterpolator(0.55f, 0f, 0.85f, 1f)


  // keep in step with drawable/splash_mark_light.xml and splash_mark_dark.xml.
  // keep in step with values/splash.xml and values-night/splash.xml.
  private const val LIGHT_BACKGROUND = 0xFFFFFFFF.toInt()
  private const val DARK_BACKGROUND = 0xFF0A0A0A.toInt()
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
