package app.navigator.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** Unit tests for [ElasticOverscrollMath] and [ElasticOverscrollEffect] scroll mechanics. */
class ElasticOverscrollMathTest {
  private fun assertClose(expected: Float, actual: Float, tolerance: Float = 1e-4f) =
    assertTrue(abs(expected - actual) <= tolerance, "expected $expected, got $actual")

  @Test
  fun `top limit follows artwork height up to 160dp and falls back to 80dp for plain lists`() {
    assertEquals(80f, ElasticOverscrollMath.topLimitDp(0f))
    assertEquals(80f, ElasticOverscrollMath.topLimitDp(-10f))
    assertClose(99f, ElasticOverscrollMath.topLimitDp(300f))
    assertClose(158.4f, ElasticOverscrollMath.topLimitDp(480f))
    assertEquals(160f, ElasticOverscrollMath.topLimitDp(600f))
    assertEquals(1f, ElasticOverscrollMath.topLimitDp(1f))
    assertEquals(0.62f, ElasticOverscrollMath.topGain(450f))
    assertEquals(0.45f, ElasticOverscrollMath.topGain(0f))
  }

  @Test
  fun `top resistance curve is strictly monotonic and approaches its asymptote`() {
    val limit = ElasticOverscrollMath.topLimitDp(500f)
    assertEquals(160f, limit)
    val gain = ElasticOverscrollMath.topGain(500f)
    var previous = 0f
    for (drag in listOf(10f, 30f, 80f, 200f, 500f, 2_000f, 50_000f)) {
      val stretch = ElasticOverscrollMath.pull(0f, drag, limit, gain)
      assertTrue(stretch > previous, "expected stretch($drag)=$stretch > $previous")
      assertTrue(stretch < limit, "expected stretch($drag)=$stretch < $limit")
      previous = stretch
    }
    // Very large pull asymptotically approaches limit without reaching or exceeding it.
    assertTrue(previous > limit * 0.99f)
  }

  @Test
  fun `incremental pulls match a single pull and unwind round-trips cleanly`() {
    val limit = ElasticOverscrollMath.topLimitDp(460f)
    val gain = ElasticOverscrollMath.topGain(460f)

    // Incremental 20dp steps totaling 120dp equal one 120dp pull.
    val oneShot = ElasticOverscrollMath.pull(0f, 120f, limit, gain)
    var stepped = 0f
    repeat(6) { stepped = ElasticOverscrollMath.pull(stepped, 20f, limit, gain) }
    assertClose(oneShot, stepped, tolerance = 1e-3f)

    // Pulling back half the drag lands on the exact 60dp curve point.
    val halfwayExpected = ElasticOverscrollMath.pull(0f, 60f, limit, gain)
    val partialUnwind = ElasticOverscrollMath.unwind(oneShot, -60f, limit, gain)
    assertClose(halfwayExpected, partialUnwind.remainingStretchDp, tolerance = 1e-3f)
    assertClose(-60f, partialUnwind.consumedDeltaDp, tolerance = 1e-3f)

    // Pulling back the remaining 60dp returns exactly to zero.
    val exactUnwind = ElasticOverscrollMath.unwind(partialUnwind.remainingStretchDp, -60f, limit, gain)
    assertEquals(0f, exactUnwind.remainingStretchDp)
    assertClose(-60f, exactUnwind.consumedDeltaDp, tolerance = 1e-3f)

    // Pulling back more than needed consumes only the stretch portion and leaves the rest.
    val overUnwind = ElasticOverscrollMath.unwind(oneShot, -150f, limit, gain)
    assertEquals(0f, overUnwind.remainingStretchDp)
    assertClose(-120f, overUnwind.consumedDeltaDp, tolerance = 1e-3f)
  }

  @Test
  fun `bottom resistance limit caps at 40dp and unwinds cleanly`() {
    assertEquals(40f, ElasticOverscrollMath.bottomLimitDp(0f))
    assertEquals(40f, ElasticOverscrollMath.bottomLimitDp(500f))
    assertClose(25.5f, ElasticOverscrollMath.bottomLimitDp(300f))
    assertEquals(1f, ElasticOverscrollMath.bottomLimitDp(5f))
    assertEquals(0.32f, ElasticOverscrollMath.bottomGain())

    val limit = ElasticOverscrollMath.bottomLimitDp(500f)
    val stretch = ElasticOverscrollMath.pull(0f, 10_000f, limit, ElasticOverscrollMath.bottomGain())
    assertTrue(stretch > 0f && stretch < 40f)

    val pulled = -ElasticOverscrollMath.pull(0f, 80f, limit, ElasticOverscrollMath.bottomGain())
    val unwound = ElasticOverscrollMath.unwind(pulled, 100f, limit, ElasticOverscrollMath.bottomGain())
    assertEquals(0f, unwound.remainingStretchDp)
    assertClose(80f, unwound.consumedDeltaDp, tolerance = 1e-3f)
  }

  @Test
  fun `release velocity absorbs bottom outward momentum and never exceeds critical damping`() {
    val omega = sqrt(ElasticOverscrollMath.RELEASE_STIFFNESS)

    // Zero velocity stays zero.
    assertEquals(0f, ElasticOverscrollMath.releaseVelocity(0f, 40f))
    assertEquals(0f, ElasticOverscrollMath.releaseVelocity(0f, -20f))

    // Bottom pull: outward velocity (negative) is absorbed completely.
    assertEquals(0f, ElasticOverscrollMath.releaseVelocity(-2_000f, -20f))
    assertEquals(0f, ElasticOverscrollMath.releaseVelocity(-150f, -10f))

    // Bottom pull: inward velocity (positive) scales by 0.28 and caps at omega * |stretch|.
    assertClose(28f, ElasticOverscrollMath.releaseVelocity(100f, -20f))
    assertClose(omega * 20f, ElasticOverscrollMath.releaseVelocity(5_000f, -20f))

    // Top pull: outward velocity (positive) scales by 0.28 and caps at 500 dp/s.
    assertClose(280f, ElasticOverscrollMath.releaseVelocity(1_000f, 40f))
    assertEquals(500f, ElasticOverscrollMath.releaseVelocity(4_000f, 40f))

    // Top pull: inward velocity (negative) scales by 0.28 and clamps to -omega * stretch.
    assertClose(-56f, ElasticOverscrollMath.releaseVelocity(-200f, 40f))
    assertClose(-omega * 40f, ElasticOverscrollMath.releaseVelocity(-10_000f, 40f))

    // Horizontal rails absorb outward velocity at both ends.
    assertEquals(0f, ElasticOverscrollMath.horizontalReleaseVelocity(1_000f, 20f))
    assertEquals(0f, ElasticOverscrollMath.horizontalReleaseVelocity(-1_000f, -20f))
    assertClose(-omega * 20f, ElasticOverscrollMath.horizontalReleaseVelocity(-5_000f, 20f))
    assertClose(omega * 20f, ElasticOverscrollMath.horizontalReleaseVelocity(5_000f, -20f))
  }

  @Test
  fun `momentum bounce requires threshold speed and hero artwork and caps at 52dp`() {
    // Below threshold or negative speed (bottom edge): zero bounce.
    assertEquals(0f, ElasticOverscrollMath.momentumPeak(0.34f, 450f))
    assertEquals(0f, ElasticOverscrollMath.momentumPeak(0f, 450f))
    assertEquals(0f, ElasticOverscrollMath.momentumPeak(-2.5f, 450f))

    // Without hero artwork: zero bounce.
    assertEquals(0f, ElasticOverscrollMath.momentumPeak(2.0f, 0f))

    // Just at threshold: speed * 18.
    assertClose(0.35f * 18f, ElasticOverscrollMath.momentumPeak(0.35f, 450f))

    // Mid speed capped by artworkHeight * 0.105 on shorter artwork.
    assertClose(31.5f, ElasticOverscrollMath.momentumPeak(4.0f, 300f))

    // High speed on tall artwork capped at 52dp.
    assertEquals(52f, ElasticOverscrollMath.momentumPeak(10.0f, 600f))
  }

  @Test
  fun `backdrop scale stays 1 at rest and bottom pull and expands top pull by stretch over height`() {
    assertEquals(1f, ElasticOverscrollMath.backdropScale(0f, 1_000f))
    assertEquals(1f, ElasticOverscrollMath.backdropScale(-60f, 1_000f))
    assertClose(1.1f, ElasticOverscrollMath.backdropScale(100f, 1_000f))
    assertClose(1.25f, ElasticOverscrollMath.backdropScale(250f, 1_000f))
    // Guards against zero or negative height.
    assertClose(11f, ElasticOverscrollMath.backdropScale(10f, 0f))
  }

  @Test
  fun `overscroll effect unwinds stretch before forwarding to performScroll and honors reduce motion`() {
    val density = 2f
    val effect = ElasticOverscrollEffect(
      density = density,
      artworkHeightDp = 450f,
      translateContainer = false,
      enabled = true,
      reduceMotion = false,
    )

    // Pull down at top edge by 100px (50dp): performScroll consumes 0, overscroll absorbs it.
    val pulledConsumed = effect.applyToScroll(Offset(0f, 100f), NestedScrollSource.UserInput) { Offset.Zero }
    assertEquals(Offset(0f, 100f), pulledConsumed)
    val expectedPx = ElasticOverscrollMath.pull(
      0f,
      50f,
      ElasticOverscrollMath.topLimitDp(450f),
      ElasticOverscrollMath.topGain(450f),
    ) * density
    assertClose(expectedPx, effect.offsetYPx, tolerance = 1e-2f)
    assertTrue(effect.isInProgress)

    // Drag back up by 140px (70dp): 100px unwinds to 0, remaining -40px goes to performScroll.
    var forwarded = Offset.Zero
    val returnConsumed = effect.applyToScroll(Offset(0f, -140f), NestedScrollSource.UserInput) { remaining ->
      forwarded = remaining
      remaining
    }
    assertEquals(0f, effect.offsetYPx)
    assertClose(-40f, forwarded.y, tolerance = 1e-2f)
    assertClose(-140f, returnConsumed.y, tolerance = 1e-2f)
    assertFalse(effect.isInProgress)

    // Backdrop mode does not consume unconsumed horizontal drags.
    val horizConsumed = effect.applyToScroll(Offset(80f, 0f), NestedScrollSource.UserInput) { Offset.Zero }
    assertEquals(Offset.Zero, horizConsumed)
    assertEquals(0f, effect.offsetXPx)

    // Reduce motion passes through without stretching.
    effect.reduceMotion = true
    val reduced = effect.applyToScroll(Offset(0f, 120f), NestedScrollSource.UserInput) { Offset.Zero }
    assertEquals(Offset.Zero, reduced)
    assertEquals(0f, effect.offsetYPx)
  }

  @Test
  fun `plain container mode handles horizontal rail edge overscroll symmetrically`() {
    val effect = ElasticOverscrollEffect(
      density = 2f,
      artworkHeightDp = 0f,
      translateContainer = true,
      enabled = true,
      reduceMotion = false,
    )

    val startConsumed = effect.applyToScroll(Offset(100f, 0f), NestedScrollSource.UserInput) { Offset.Zero }
    assertEquals(Offset(100f, 0f), startConsumed)
    assertTrue(effect.offsetXPx > 0f && effect.offsetXPx < 40f * 2f)

    // SideEffect deltas do not add drag stretch.
    val beforeSideEffect = effect.offsetXPx
    effect.applyToScroll(Offset(100f, 0f), NestedScrollSource.SideEffect) { Offset.Zero }
    assertEquals(beforeSideEffect, effect.offsetXPx)

    // Unwind past zero into negative end edge when list cannot scroll.
    effect.applyToScroll(Offset(-200f, 0f), NestedScrollSource.UserInput) { Offset.Zero }
    assertTrue(effect.offsetXPx < 0f && effect.offsetXPx > -40f * 2f)
  }

  @Test
  fun edgeBounceCarriesTheFlingSpeedUpToAPeakCap() {
    assertEquals(0f, ElasticOverscrollMath.edgeBounceVelocity(340f, 40f))
    // a gentle arrival keeps its own speed past the edge.
    assertEquals(600f, ElasticOverscrollMath.edgeBounceVelocity(600f, 40f))
    // a hard fling is capped where the spring would pass 28 dp.
    val hard = ElasticOverscrollMath.edgeBounceVelocity(20_000f, 40f)
    assertClose(28f, ElasticOverscrollMath.criticalSpringPeak(hard))
    // a short edge caps at 70% of its drag limit.
    assertClose(14f, ElasticOverscrollMath.criticalSpringPeak(ElasticOverscrollMath.edgeBounceVelocity(20_000f, 20f)))
  }
}
