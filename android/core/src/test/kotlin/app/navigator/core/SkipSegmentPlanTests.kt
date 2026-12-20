package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

// Ported from the desktop tests: scripts/test-skip-segments.cjs,
// test-skip-providers.cjs, test-skip-button-recovery.cjs and
// test-playback-completion.cjs.

private fun segment(
  kind: SkipSegment.Kind,
  start: Double,
  end: Double,
  source: SkipSegment.Source = SkipSegment.Source.jellyfin,
  trust: SkipSegment.Trust = SkipSegment.Trust.exact,
  confidence: Double? = null,
): SkipSegment = SkipSegment(kind = kind, start = start, end = end, source = source, trust = trust, confidence = confidence)

private val intro = SkipSegment.Kind.intro
private val recap = SkipSegment.Kind.recap
private val credits = SkipSegment.Kind.credits
private val preview = SkipSegment.Kind.preview
private val commercial = SkipSegment.Kind.commercial
private val jellyfin = SkipSegment.Source.jellyfin
private val theIntroDB = SkipSegment.Source.theIntroDB
private val skipDB = SkipSegment.Source.skipDB
private val introDB = SkipSegment.Source.introDB
private val exact = SkipSegment.Trust.exact
private val verified = SkipSegment.Trust.verified
private val unverified = SkipSegment.Trust.unverified
private const val infinity = Double.POSITIVE_INFINITY

private val askAll: Map<SkipSegment.Kind, SkipSegmentAction> =
  SkipSegment.Kind.entries.associateWith { SkipSegmentAction.ask }
private val skipAll: Map<SkipSegment.Kind, SkipSegmentAction> =
  SkipSegment.Kind.entries.associateWith { SkipSegmentAction.skip }

class SkipSegmentMergeTests {
  // scripts/fixtures/modern-family-s08e16-skips.json, as the providers
  // return it after their own checks. The runtime is 22:22.1.
  private val modernFamilyDuration = 1342.1

  /** TheIntroDB averages credits from 10:41 with no end and confidence 0. */
  private val theIntroDBCredits = segment(credits, 641.366, infinity, theIntroDB, verified, confidence = 0.0)
  private val skipDBExact = listOf(
    segment(intro, 65.7, 78.0, skipDB, exact, confidence = 0.9),
    segment(credits, 1263.0, 1342.1, skipDB, exact, confidence = 0.9),
  )
  private val skipDBOtherRelease = listOf(
    segment(intro, 65.7, 78.0, skipDB, unverified, confidence = 0.6),
    segment(credits, 1263.0, 1342.1, skipDB, unverified, confidence = 0.6),
  )

  @Test
  fun `modern family exact release gets a real intro and closing credits`() {
    val plan = SkipSegmentPlan.merge(jellyfin = emptyList(), online = listOf(theIntroDBCredits) + skipDBExact, duration = modernFamilyDuration)
    assertEquals(
      listOf(listOf("intro", "65.7", "78.0", "skipDB"), listOf("credits", "1263.0", "1342.1", "skipDB")),
      plan.map { listOf(it.kind.rawValue, "${it.start}", "${it.end}", it.source.rawValue) },
    )
    assertNull(
      SkipSegmentPlan.active(15.0 * 60 + 50, segments = plan, actions = askAll),
      "Half the episode must never become skippable",
    )
  }

  @Test
  fun `modern family credits without an end are never skippable`() {
    // Null end, low confidence and a start before half the runtime.
    for (confidence in listOf(0.0, 0.3, null)) {
      val credits = theIntroDBCredits.copy(confidence = confidence)
      val plan = SkipSegmentPlan.merge(jellyfin = emptyList(), online = listOf(credits), duration = 1290.0)
      assertTrue(plan.isEmpty())
    }
  }

  @Test
  fun `other release keeps only its short opening range`() {
    val plan = SkipSegmentPlan.merge(jellyfin = emptyList(), online = listOf(theIntroDBCredits) + skipDBOtherRelease, duration = 1290.0)
    assertEquals(1, plan.size)
    assertEquals(intro, plan.firstOrNull()?.kind)
    assertEquals(unverified, plan.firstOrNull()?.trust)
    assertEquals(65.7, plan.firstOrNull()?.start, "A runtime difference never shifts the intro")
  }

  @Test
  fun `credits from zero are dropped`() {
    val plan = SkipSegmentPlan.merge(
      jellyfin = emptyList(),
      online = listOf(
        segment(intro, 76.618, 89.131, theIntroDB, verified),
        segment(credits, 0.0, infinity, theIntroDB, verified),
      ),
      duration = 1292.0,
    )
    assertEquals(listOf(intro), plan.map { it.kind }, "A valid intro survives invalid credits")
    assertNull(SkipSegmentPlan.active(950.0, segments = plan, actions = askAll))
    assertEquals(intro, SkipSegmentPlan.active(80.0, segments = plan, actions = askAll)?.kind)
  }

  @Test
  fun `invalid primary credits let a valid fallback through`() {
    val plan = SkipSegmentPlan.merge(
      jellyfin = emptyList(),
      online = listOf(
        segment(credits, 0.0, infinity, theIntroDB, verified),
        segment(credits, 1260.0, infinity, introDB, verified),
      ),
      duration = 1292.0,
    )
    assertEquals(introDB, SkipSegmentPlan.active(1265.0, segments = plan, actions = askAll)?.source)
  }

  @Test
  fun `opening titles labelled as credits are dropped`() {
    // Breaking Bad S5E14.
    val plan = SkipSegmentPlan.merge(
      jellyfin = emptyList(),
      online = listOf(
        segment(credits, 291.0, 307.0, theIntroDB, verified, confidence = 0.1),
        segment(credits, 2787.0, 2846.0, theIntroDB, verified, confidence = 0.175),
      ),
      duration = 2847.0,
    )
    assertEquals(listOf(2787.0), plan.map { it.start })
  }

  @Test
  fun `credits must start in the second half`() {
    assertTrue(SkipSegmentPlan.merge(jellyfin = listOf(segment(credits, 999.0, 2000.0)), online = emptyList(), duration = 2000.0).isEmpty())
    assertEquals(
      listOf(2000.0),
      SkipSegmentPlan.merge(jellyfin = listOf(segment(credits, 1000.0, 2100.0)), online = emptyList(), duration = 2000.0).map { it.end },
    )
  }

  @Test
  fun `intros and recaps after half the runtime are dropped`() {
    val plan = SkipSegmentPlan.merge(
      jellyfin = listOf(segment(intro, 1100.0, 1160.0), segment(recap, 10.0, 40.0)),
      online = emptyList(),
      duration = 2000.0,
    )
    assertEquals(listOf(recap), plan.map { it.kind })
  }

  @Test
  fun `clamps to the runtime and drops empty ranges`() {
    val plan = SkipSegmentPlan.merge(
      jellyfin = listOf(
        segment(intro, -3.0, 60.0),
        segment(credits, 1900.0, 2050.0),
        segment(recap, 70.0, 70.0),
        segment(preview, 90.0, 80.0),
      ),
      online = emptyList(),
      duration = 2000.0,
    )
    assertEquals(listOf(listOf(0.0, 60.0), listOf(1900.0, 2000.0)), plan.map { listOf(it.start, it.end) })
    assertTrue(SkipSegmentPlan.merge(jellyfin = listOf(segment(intro, 0.0, 60.0)), online = emptyList(), duration = 0.0).isEmpty())
  }

  @Test
  fun `joins touching segments of one kind`() {
    val plan = SkipSegmentPlan.merge(
      jellyfin = listOf(segment(intro, 30.0, 60.0), segment(intro, 60.2, 90.0), segment(recap, 90.0, 100.0)),
      online = emptyList(),
      duration = 2000.0,
    )
    assertEquals(listOf(listOf(30.0, 90.0), listOf(90.0, 100.0)), plan.map { listOf(it.start, it.end) })
  }

  @Test
  fun `post credits scene between two credits ranges gets no pill`() {
    val plan = SkipSegmentPlan.merge(
      jellyfin = emptyList(),
      online = listOf(
        segment(intro, 0.0, 90.0, theIntroDB, verified),
        segment(credits, 3200.0, 3300.0, theIntroDB, verified),
        segment(credits, 3500.0, infinity, theIntroDB, verified),
        segment(intro, 2.0, 95.0, introDB, verified),
        segment(recap, 100.0, 130.0, introDB, verified),
        segment(credits, 3000.0, 3600.0, introDB, verified),
      ),
      duration = 3600.0,
    )
    assertEquals(setOf(theIntroDB), plan.filter { it.kind == intro }.map { it.source }.toSet(), "Never two sources for one kind")
    assertEquals(introDB, plan.firstOrNull { it.kind == recap }?.source, "A lower source fills a missing kind")
    assertEquals(2, plan.filter { it.kind == credits }.size)
    assertNull(SkipSegmentPlan.active(92.0, segments = plan, actions = askAll), "The fallback intro cannot come back")
    assertEquals(3300.0, SkipSegmentPlan.active(3250.0, segments = plan, actions = askAll)?.end)
    assertNull(SkipSegmentPlan.active(3300.0, segments = plan, actions = askAll))
    assertNull(SkipSegmentPlan.active(3400.0, segments = plan, actions = askAll), "No pill during the post-credits scene")
    assertEquals(3600.0, SkipSegmentPlan.active(3500.0, segments = plan, actions = askAll)?.end)
    assertNull(SkipSegmentPlan.active(90.0, segments = plan, actions = askAll), "Hide at the exact end")
  }

  @Test
  fun `jellyfin wins and overlapping online ranges are dropped`() {
    val plan = SkipSegmentPlan.merge(
      jellyfin = listOf(segment(intro, 60.0, 120.0)),
      online = listOf(
        segment(intro, 58.0, 118.0, skipDB, exact),
        // Overlaps the Jellyfin intro by 10 s: dropped even as a recap.
        segment(recap, 110.0, 140.0, skipDB, exact),
        segment(credits, 1800.0, 1900.0, skipDB, exact),
      ),
      duration = 2000.0,
    )
    assertEquals(listOf(jellyfin, skipDB), plan.map { it.source })
    assertEquals(listOf(intro, credits), plan.map { it.kind })

    val touching = SkipSegmentPlan.merge(
      jellyfin = listOf(segment(intro, 60.0, 120.0)),
      online = listOf(segment(recap, 118.5, 140.0, skipDB, exact)),
      duration = 2000.0,
    )
    assertEquals(listOf(intro, recap), touching.map { it.kind }, "An overlap of 2 s or less is kept")
  }

  @Test
  fun `skip db beats sound the intro db per kind`() {
    val plan = SkipSegmentPlan.merge(
      jellyfin = emptyList(),
      online = skipDBExact + listOf(
        segment(intro, 80.0, 92.0, theIntroDB, verified),
        segment(recap, 1.0, 12.0, theIntroDB, verified),
      ),
      duration = modernFamilyDuration,
    )
    assertEquals(skipDB, plan.firstOrNull { it.kind == intro }?.source)
    assertEquals(skipDB, plan.firstOrNull { it.kind == credits }?.source)
    assertEquals(theIntroDB, plan.firstOrNull { it.kind == recap }?.source, "Priority is per kind")
  }

  @Test
  fun `viewer order picks the provider within a tier`() {
    fun winner(online: List<SkipSegment>, order: List<SkipSegment.Source>): SkipSegment.Source? =
      SkipSegmentPlan.merge(jellyfin = emptyList(), online = online, duration = 1342.1, order = order)
        .firstOrNull { it.kind == intro }?.source
    val sound = listOf(skipDBExact[0], segment(intro, 80.0, 92.0, theIntroDB, verified), segment(intro, 74.0, 87.0, introDB, verified))
    assertEquals(skipDB, winner(sound, listOf(skipDB, theIntroDB, introDB)))
    assertEquals(introDB, winner(sound, listOf(introDB, skipDB, theIntroDB)))
    assertEquals(theIntroDB, winner(sound, listOf(theIntroDB, introDB, skipDB)))
    assertEquals(introDB, winner(sound.drop(1), listOf(skipDB, introDB)), "A missing provider goes last")
  }

  @Test
  fun `order never lifts an unverified timing above a sound one`() {
    val unverifiedSkipDB = segment(intro, 72.7, 85.3, skipDB, unverified, confidence = 0.6)
    val weak = segment(intro, 80.0, 100.0, theIntroDB, verified, confidence = 0.3)
    val introDBIntro = segment(intro, 200.0, 215.0, introDB, verified)
    val plan = SkipSegmentPlan.merge(
      jellyfin = emptyList(), online = listOf(unverifiedSkipDB, weak), duration = 1342.1,
      order = listOf(skipDB, theIntroDB, introDB),
    )
    assertEquals(theIntroDB, plan.firstOrNull()?.source)
    val first = SkipSegmentPlan.merge(
      jellyfin = emptyList(), online = listOf(weak, introDBIntro), duration = 1342.1,
      order = listOf(theIntroDB, introDB, skipDB),
    )
    assertEquals(introDB, first.firstOrNull()?.source, "Weak TheIntroDB consensus stays below sound timings")
    val server = SkipSegmentPlan.merge(
      jellyfin = listOf(segment(intro, 60.0, 90.0)), online = listOf(introDBIntro), duration = 1342.1,
      order = listOf(introDB),
    )
    assertEquals(listOf(jellyfin), server.map { it.source }, "Jellyfin always comes first")
  }

  @Test
  fun `priority order`() {
    fun winner(online: List<SkipSegment>): SkipSegment.Source? =
      SkipSegmentPlan.merge(jellyfin = emptyList(), online = online, duration = 1342.1).firstOrNull { it.kind == intro }?.source
    val weak = segment(intro, 80.0, 92.0, theIntroDB, verified, confidence = 0.2)
    val introDBIntro = segment(intro, 74.0, 87.0, introDB, verified)
    assertEquals(skipDB, winner(listOf(weak, skipDBExact[0])), "A release-matched alternative beats weak consensus")
    assertEquals(theIntroDB, winner(listOf(weak)), "Weak consensus stays when nothing is better")
    assertEquals(introDB, winner(listOf(weak, introDBIntro)), "IntroDB beats TheIntroDB under 0.5")
    assertEquals(theIntroDB, winner(listOf(segment(intro, 80.0, 92.0, theIntroDB, verified, confidence = 0.5), introDBIntro)))
    assertEquals(theIntroDB, winner(listOf(segment(intro, 80.0, 92.0, theIntroDB, verified), introDBIntro)), "No confidence counts as sound")
    val unverifiedSkipDB = segment(intro, 72.7, 85.3, skipDB, unverified, confidence = 0.6)
    assertEquals(skipDB, winner(listOf(unverifiedSkipDB, segment(intro, 300.0, 320.0, theIntroDB, unverified))))
    assertEquals(
      theIntroDB,
      winner(listOf(unverifiedSkipDB, segment(intro, 80.0, 100.0, theIntroDB, verified, confidence = 0.3))),
      "An uncertain SkipDB intro never beats sound timing",
    )
  }

  @Test
  fun `corroboration promotes an unverified intro`() {
    val unverifiedIntro = segment(intro, 72.7, 85.3, skipDB, unverified, confidence = 0.6)
    val agreeing = SkipSegmentPlan.merge(
      jellyfin = emptyList(),
      online = listOf(unverifiedIntro, segment(intro, 73.0, 85.0, theIntroDB, unverified, confidence = 0.4)),
      duration = 1290.0,
    )
    assertEquals(skipDB, agreeing.firstOrNull()?.source)
    assertEquals(verified, agreeing.firstOrNull()?.trust)

    val introDBPlan = SkipSegmentPlan.merge(
      jellyfin = emptyList(),
      online = listOf(unverifiedIntro, segment(intro, 74.0, 87.0, introDB, verified)),
      duration = 1290.0,
    )
    assertEquals(skipDB, introDBPlan.firstOrNull()?.source)
    assertEquals(verified, introDBPlan.firstOrNull()?.trust)

    val oneEdge = SkipSegmentPlan.merge(
      jellyfin = emptyList(),
      online = listOf(unverifiedIntro, segment(intro, 73.0, 96.0, introDB, verified)),
      duration = 1290.0,
    )
    assertEquals(introDB, oneEdge.firstOrNull()?.source, "Both edges must agree")

    val sameProvider = SkipSegmentPlan.merge(
      jellyfin = emptyList(),
      online = listOf(segment(intro, 100.0, 120.0, theIntroDB, unverified), segment(intro, 101.0, 121.0, theIntroDB, unverified)),
      duration = 1309.5,
    )
    assertEquals(2, sameProvider.size)
    assertTrue(sameProvider.all { it.trust == unverified }, "One provider cannot corroborate itself")
  }

  @Test
  fun `unverified segments must be short concrete early intros`() {
    fun kept(item: SkipSegment): Boolean =
      SkipSegmentPlan.merge(jellyfin = emptyList(), online = listOf(item), duration = 1290.0).isNotEmpty()
    assertTrue(kept(segment(intro, 72.7, 85.3, skipDB, unverified)))
    assertFalse(kept(segment(intro, Double.NEGATIVE_INFINITY, 85.3, skipDB, unverified)), "Open start")
    assertFalse(kept(segment(intro, 72.7, infinity, skipDB, unverified)), "Open end")
    assertFalse(kept(segment(intro, 72.7, 250.0, skipDB, unverified)), "Longer than 120 s")
    assertFalse(kept(segment(intro, 600.0, 660.0, skipDB, unverified)), "Ends after half the runtime")
    assertFalse(kept(segment(recap, 72.7, 85.3, skipDB, unverified)))
    assertFalse(kept(segment(credits, 1260.0, 1290.0, theIntroDB, unverified)))
  }

  @Test
  fun `online segments auto skip only on exact confident matches`() {
    assertEquals(SkipSegmentAction.skip, SkipSegmentPlan.action(segment(intro, 0.0, 60.0), preferred = SkipSegmentAction.skip))
    assertEquals(
      SkipSegmentAction.skip,
      SkipSegmentPlan.action(segment(intro, 0.0, 60.0, skipDB, exact, confidence = 0.9), preferred = SkipSegmentAction.skip),
    )
    assertEquals(SkipSegmentAction.skip, SkipSegmentPlan.action(segment(intro, 0.0, 60.0, skipDB, exact), preferred = SkipSegmentAction.skip))
    assertEquals(
      SkipSegmentAction.ask,
      SkipSegmentPlan.action(segment(intro, 0.0, 60.0, skipDB, exact, confidence = 0.79), preferred = SkipSegmentAction.skip),
    )
    assertEquals(SkipSegmentAction.ask, SkipSegmentPlan.action(segment(intro, 0.0, 60.0, theIntroDB, verified), preferred = SkipSegmentAction.skip))
    assertEquals(SkipSegmentAction.ask, SkipSegmentPlan.action(segment(intro, 0.0, 60.0, theIntroDB, unverified), preferred = SkipSegmentAction.skip))
    assertEquals(SkipSegmentAction.off, SkipSegmentPlan.action(segment(intro, 0.0, 60.0, theIntroDB, unverified), preferred = SkipSegmentAction.off))
  }
}

class SkipSegmentActiveTests {
  private val segments = listOf(
    segment(intro, 30.0, 90.0, theIntroDB, verified),
    segment(recap, 100.0, 120.0, introDB, verified),
    segment(credits, 1800.0, 1850.0, theIntroDB, verified),
    segment(credits, 1900.0, 2000.0, theIntroDB, verified),
  )

  @Test
  fun `intro is offered two seconds early`() {
    assertNull(SkipSegmentPlan.active(27.99, segments = segments, actions = askAll))
    assertEquals(intro, SkipSegmentPlan.active(28.0, segments = segments, actions = askAll)?.kind)
    assertNull(SkipSegmentPlan.active(1799.0, segments = segments, actions = askAll), "Credits are never offered early")
    val overlapping = listOf(segment(recap, 0.0, 30.0)) + segments
    assertEquals(
      recap,
      SkipSegmentPlan.active(29.0, segments = overlapping, actions = askAll)?.kind,
      "A playing recap wins over an upcoming intro",
    )
  }

  @Test
  fun `off respects the viewer and short segments are ignored`() {
    val actions = askAll + (intro to SkipSegmentAction.off)
    assertNull(SkipSegmentPlan.active(45.0, segments = segments, actions = actions))
    val short = listOf(segment(intro, 10.0, 12.5), segment(recap, 20.0, 20.8))
    assertNull(SkipSegmentPlan.active(11.0, segments = short, actions = askAll), "Ask needs 3 s")
    assertEquals(intro, SkipSegmentPlan.active(11.0, segments = short, actions = skipAll)?.kind, "Skip needs 1 s")
    assertNull(SkipSegmentPlan.active(20.5, segments = short, actions = skipAll))
  }

  @Test
  fun `default actions leave previews and commercials off`() {
    val plan = listOf(segment(preview, 1950.0, 2000.0), segment(commercial, 500.0, 560.0))
    assertNull(SkipSegmentPlan.active(1960.0, segments = plan, actions = emptyMap()))
    assertNull(SkipSegmentPlan.active(520.0, segments = plan, actions = emptyMap()))
    assertEquals(intro, SkipSegmentPlan.active(45.0, segments = segments, actions = emptyMap())?.kind)
  }
}

class SkipSegmentStateTests {
  private val segments = listOf(
    segment(intro, 30.0, 90.0),
    segment(recap, 100.0, 120.0),
    segment(credits, 1800.0, 1850.0),
    segment(credits, 1900.0, 2000.0),
  )

  @Test
  fun `rearm after seek and stale seek echo`() {
    val state = SkipSegmentState(position = 45.0)
    val introSegment = segments[0]
    state.markSkipped(introSegment)
    assertNull(state.active(45.0, segments = segments, actions = askAll), "A stale playhead echo cannot bring it back")
    assertNull(state.active(29.0, segments = segments, actions = askAll), "Nor can the lead-in")
    state.rearm(afterSeekTo = 89.95)
    assertNull(state.active(89.95, segments = segments, actions = askAll), "A seek landing just before the end does not re-arm the intro")
    state.rearm(afterSeekTo = 130.0)
    state.rearm(afterSeekTo = 50.0)
    assertEquals(intro, state.active(50.0, segments = segments, actions = askAll)?.kind, "A deliberate rewind re-arms it")

    state.markSkipped(introSegment)
    state.markSkipped(segments[1])
    assertNull(state.active(119.95, segments = segments, actions = askAll))
    state.markSkipped(segments[2])
    state.rearm(afterSeekTo = 1849.95)
    assertNull(state.active(1849.95, segments = segments, actions = askAll))
    assertNull(state.active(1870.0, segments = segments, actions = askAll), "No pill for the scene between credits")
    assertEquals(2000.0, state.active(1920.0, segments = segments, actions = askAll)?.end, "Later credits stay skippable")

    state.rearm(afterSeekTo = 0.0)
    assertEquals(intro, state.active(45.0, segments = segments, actions = askAll)?.kind, "Rewinding to the start re-arms every segment")
    assertTrue(state.skipped.isEmpty())
  }

  @Test
  fun `auto skip only when playback crosses the start`() {
    val state = SkipSegmentState(position = 29.8)
    assertEquals(segments[0], state.autoSkip(advancingTo = 30.05, segments = segments, actions = skipAll))
    assertTrue(state.isSkipped(segments[0]))
    assertNull(state.autoSkip(advancingTo = 30.3, segments = segments, actions = skipAll), "Only once")

    val seeked = SkipSegmentState(position = 10.0)
    seeked.rearm(afterSeekTo = 50.0)
    assertNull(seeked.autoSkip(advancingTo = 50.25, segments = segments, actions = skipAll), "Never after a seek into the middle")
    assertEquals(intro, seeked.active(50.25, segments = segments, actions = skipAll)?.kind, "It asks instead")

    val jumped = SkipSegmentState(position = 10.0)
    assertNull(jumped.autoSkip(advancingTo = 50.0, segments = segments, actions = skipAll), "A jump between ticks is a seek")

    val asking = SkipSegmentState(position = 29.8)
    assertNull(asking.autoSkip(advancingTo = 30.05, segments = segments, actions = askAll))

    val fromStart = SkipSegmentState(position = 0.0)
    val opening = listOf(segment(intro, 0.0, 60.0))
    assertEquals(opening[0], fromStart.autoSkip(advancingTo = 0.25, segments = opening, actions = skipAll), "An intro at 0 skips from the start")

    val online = SkipSegmentState(position = 29.8)
    val verifiedSegments = listOf(segment(intro, 30.0, 90.0, theIntroDB, verified))
    assertNull(
      online.autoSkip(advancingTo = 30.05, segments = verifiedSegments, actions = skipAll),
      "Online timings that are not exact only ask",
    )
  }

  @Test
  fun `undo asks from then on`() {
    val state = SkipSegmentState(position = 29.8)
    val skipped = state.autoSkip(advancingTo = 30.05, segments = segments, actions = skipAll)
    val introSegment = assertNotNull(skipped)
    state.undoSkip(introSegment)
    assertFalse(state.isSkipped(introSegment))
    assertEquals(SkipSegmentAction.ask, state.action(introSegment, actions = skipAll))
    assertNull(state.autoSkip(advancingTo = 30.25, segments = segments, actions = skipAll))
    assertEquals(introSegment, state.active(30.25, segments = segments, actions = skipAll))
  }
}

class UpNextTests {
  @ParameterizedTest
  @MethodSource("fallbackCases")
  fun `fallback times`(minutes: Double, expected: Double) {
    assertEquals(expected, SkipSegmentPlan.upNextTime(segments = emptyList(), duration = minutes * 60))
  }

  @Test
  fun `short episodes have no fallback`() {
    assertNull(SkipSegmentPlan.upNextTime(segments = emptyList(), duration = 9.0 * 60))
    assertNull(SkipSegmentPlan.upNextTime(segments = emptyList(), duration = 0.0))
    // Credits that reach the end still work for a short episode.
    assertEquals(500.0, SkipSegmentPlan.upNextTime(segments = listOf(segment(credits, 500.0, 538.0)), duration = 540.0))
  }

  @Test
  fun `credits that reach the end win`() {
    val duration = 1342.1
    val creditsSegment = segment(credits, 1263.0, 1340.0)
    assertEquals(1263.0, SkipSegmentPlan.upNextTime(segments = listOf(creditsSegment), duration = duration))
    assertTrue(SkipSegmentPlan.creditsReachEnd(creditsSegment, duration = duration))
    val early = segment(credits, 1200.0, 1300.0)
    assertFalse(SkipSegmentPlan.creditsReachEnd(early, duration = duration))
    assertEquals(duration - 30, SkipSegmentPlan.upNextTime(segments = listOf(early), duration = duration))
    // With a post-credits scene, the last credits range counts.
    val split = listOf(segment(credits, 3200.0, 3300.0), segment(credits, 3500.0, 3600.0))
    assertEquals(3500.0, SkipSegmentPlan.endCredits(split, duration = 3600.0)?.start)
    assertEquals(3500.0, SkipSegmentPlan.upNextTime(segments = split, duration = 3600.0))
  }

  @Test
  fun `fallback needs twenty seconds left`() {
    val duration = 25.0 * 60
    assertFalse(SkipSegmentPlan.offersUpNext(duration - 31, segments = emptyList(), duration = duration))
    assertTrue(SkipSegmentPlan.offersUpNext(duration - 30, segments = emptyList(), duration = duration))
    assertTrue(SkipSegmentPlan.offersUpNext(duration - 20, segments = emptyList(), duration = duration))
    assertFalse(SkipSegmentPlan.offersUpNext(duration - 19, segments = emptyList(), duration = duration))
    val creditsSegments = listOf(segment(credits, duration - 15, duration))
    assertTrue(SkipSegmentPlan.offersUpNext(duration - 10, segments = creditsSegments, duration = duration))
  }

  @Test
  fun countdowns() {
    assertEquals(10.0, SkipSegmentPlan.countdownLength(remaining = 40.0))
    assertEquals(6.5, SkipSegmentPlan.countdownLength(remaining = 6.5))
    assertEquals(0.0, SkipSegmentPlan.countdownLength(remaining = -1.0))
    assertEquals(5.0, SkipSegmentPlan.endCountdown)
  }

  companion object {
    @JvmStatic
    fun fallbackCases(): List<Arguments> = listOf(
      Arguments.of(25.0, 1470.0),
      Arguments.of(45.0, 2665.0),
      Arguments.of(55.0, 3260.0),
      Arguments.of(40.0, 2365.0),
      Arguments.of(50.0, 2960.0),
      Arguments.of(10.0, 570.0),
    )
  }
}

class PlaybackCompletionTests {
  private val runtime = 100.0 * 60

  @Test
  fun `completion rules`() {
    fun minutes(value: Double): Double = value * 60
    assertFalse(SkipSegmentPlan.completesItem(position = minutes(89.0), duration = runtime), "Before 90 % is not finished")
    assertTrue(SkipSegmentPlan.completesItem(position = minutes(90.0), duration = runtime))
    assertTrue(
      SkipSegmentPlan.completesItem(position = minutes(85.0), duration = runtime, creditsStart = minutes(84.0)),
      "Earlier credits finish it",
    )
    assertFalse(SkipSegmentPlan.completesItem(position = minutes(83.0), duration = runtime, creditsStart = minutes(84.0)))
    assertTrue(
      SkipSegmentPlan.completesItem(position = minutes(90.0), duration = runtime, creditsStart = minutes(95.0)),
      "Late credits never delay 90 %",
    )
    assertFalse(
      SkipSegmentPlan.completesItem(position = minutes(45.0), duration = runtime, creditsStart = minutes(40.0)),
      "Credits before half the runtime are ignored",
    )
    assertFalse(SkipSegmentPlan.completesItem(position = 0.0, duration = runtime))
    assertFalse(SkipSegmentPlan.completesItem(position = 10.0, duration = 0.0))
  }

  @Test
  fun `an ended event at 47 percent does not complete`() {
    assertFalse(SkipSegmentPlan.completesItem(position = 470.0, duration = 1000.0))
    assertFalse(SkipSegmentPlan.completesItem(position = 470.0, duration = 1000.0, creditsStart = 460.0))
  }
}
