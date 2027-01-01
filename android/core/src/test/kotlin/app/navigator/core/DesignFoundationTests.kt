package app.navigator.core

import java.util.stream.Stream
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource

class AppSettingsTests {
  // a fresh store per test, like the Swift suite's UserDefaults suite named by a new UUID.
  private val defaults: SettingsStore = InMemorySettingsStore()

  @Test fun `defaults follow the system with haptics and glass on`() {
    val settings = AppSettings(defaults = defaults)
    assertEquals(AppearancePreference.system, settings.appearance.value)
    assertTrue(settings.hapticsEnabled.value)
    assertTrue(settings.liquidGlassEnabled.value)
    assertTrue(settings.askNavigatorEnabled.value)
    assertTrue(settings.showsLeagueGames.value)
    assertTrue(settings.checksLiveVersions.value)
  }

  @Test fun `search mode persists per account without saving temporary results`() {
    val user = StoredSession("https://jellyfin.example", null, "one", "viewer", "token", "device")
    val settings = AppSettings(defaults)
    assertEquals(SearchMode(), settings.searchMode(user))
    val sports = SearchMode(SearchFilter.live, prefersSports = true)
    settings.setSearchMode(sports, user)
    settings.setSearchMode(SearchMode(SearchFilter.movie), null)
    settings.setShowsLeagueGames(false)
    val reopened = AppSettings(defaults)
    val saved = reopened.searchMode(user.copy(accessToken = "new"))
    assertEquals(sports, saved)
    assertEquals(SearchMode(SearchFilter.movie), reopened.searchMode(null))
    assertEquals(SearchMode(), reopened.searchMode(user.copy(userID = "two")))
    assertEquals(SearchMode(), reopened.searchMode(user.copy(server = "https://other.example")))
    assertEquals(SearchFilter.all, saved.displayed(hasLiveTV = false, linked = false).filter)
    assertEquals(SearchMode(SearchFilter.live), saved.displayed(hasLiveTV = true, linked = true))
    assertEquals(sports, saved.displayed(hasLiveTV = true, linked = false))
    assertEquals(sports, reopened.searchMode(user))
    for (filter in SearchFilter.entries) {
      val choice = SearchMode(filter, prefersSports = filter != SearchFilter.live)
      reopened.setSearchMode(choice, user)
      assertEquals(choice, AppSettings(defaults).searchMode(user))
    }
  }

  @Test fun `changes persist across instances`() {
    val settings = AppSettings(defaults = defaults)
    settings.setAppearance(AppearancePreference.dark)
    settings.setHapticsEnabled(false)
    settings.setLiquidGlassEnabled(false)
    settings.setAskNavigatorEnabled(false)
    settings.setShowsLeagueGames(false)
    settings.setChecksLiveVersions(false)

    val reloaded = AppSettings(defaults = defaults)
    assertEquals(AppearancePreference.dark, reloaded.appearance.value)
    assertFalse(reloaded.hapticsEnabled.value)
    assertFalse(reloaded.liquidGlassEnabled.value)
    assertFalse(reloaded.askNavigatorEnabled.value)
    assertFalse(reloaded.showsLeagueGames.value)
    assertFalse(reloaded.checksLiveVersions.value)
  }

  @Test fun `unknown stored appearance falls back to system`() {
    defaults.setString(AppSettings.Key.appearance, "sepia")
    assertEquals(AppearancePreference.system, AppSettings(defaults = defaults).appearance.value)
  }

  @Test fun `the old choice of IPTV-EPG is automatic`() {
    defaults.setString(AppSettings.Key.channelLogoSource, "iptv-epg")
    assertEquals(ChannelLogoSource.automatic, AppSettings(defaults = defaults).channelLogoSource.value)
    defaults.setString(AppSettings.Key.channelLogoSource, "server")
    assertEquals(ChannelLogoSource.server, AppSettings(defaults = defaults).channelLogoSource.value)
  }

  @Test fun `subtitle appearance defaults persists and resets`() {
    val settings = AppSettings(defaults = defaults)
    assertEquals(SubtitleSize.standard, settings.subtitleSize.value)
    assertEquals(SubtitleColor.white, settings.subtitleColor.value)
    assertEquals(SubtitleOutline.thin, settings.subtitleOutline.value)
    assertEquals(SubtitleBackground.none, settings.subtitleBackground.value)
    assertTrue(settings.subtitleAppearanceIsDefault)

    settings.setSubtitleSize(SubtitleSize.extraLarge)
    settings.setSubtitleColor(SubtitleColor.yellow)
    settings.setSubtitleOutline(SubtitleOutline.strong)
    val reloaded = AppSettings(defaults = defaults)
    assertEquals(SubtitleSize.extraLarge, reloaded.subtitleSize.value)
    assertEquals(SubtitleColor.yellow, reloaded.subtitleColor.value)
    assertEquals(SubtitleOutline.strong, reloaded.subtitleOutline.value)
    assertFalse(reloaded.subtitleAppearanceIsDefault)

    reloaded.resetSubtitleAppearance()
    assertTrue(AppSettings(defaults = defaults).subtitleAppearanceIsDefault)

    settings.setSubtitleBackground(SubtitleBackground.translucent)
    val boxed = AppSettings(defaults = defaults)
    assertEquals(SubtitleBackground.translucent, boxed.subtitleBackground.value)
    assertFalse(boxed.subtitleAppearanceIsDefault)
    boxed.resetSubtitleAppearance()
    assertEquals(SubtitleBackground.none, AppSettings(defaults = defaults).subtitleBackground.value)
  }

  @Test fun `subtitle appearance matches the web values`() {
    // the stored raw values are the web's, so the choices read the same everywhere
    assertEquals(listOf("small", "standard", "large", "extra-large"), SubtitleSize.entries.map { it.rawValue })
    assertEquals(listOf(0.8, 1.0, 1.2, 1.5), SubtitleSize.entries.map { it.scale })
    assertEquals(listOf(0xFFFFFF, 0xFFF4DC, 0xFFE45C, 0xBDE7FF), SubtitleColor.entries.map { it.rgb })
    assertEquals(listOf(1.5, 3.0, 0.0), SubtitleOutline.entries.map { it.strokeWidth })
    assertEquals(listOf("none", "translucent", "solid"), SubtitleBackground.entries.map { it.rawValue })
    assertEquals(listOf(0.0, 0.6, 1.0), SubtitleBackground.entries.map { it.opacity })
    defaults.setString(AppSettings.Key.subtitleSize, "huge")
    assertEquals(SubtitleSize.standard, AppSettings(defaults = defaults).subtitleSize.value)
  }
}

class LiquidGlassPolicyTests {
  @ParameterizedTest
  @CsvSource(
    "true, false, true, true",
    "false, false, true, false",
    "true, true, true, false",
    "true, false, false, false",
  )
  fun `native glass needs support no reduce transparency and the setting`(
    supported: Boolean,
    reduce: Boolean,
    enabled: Boolean,
    expected: Boolean,
  ) {
    assertEquals(
      expected,
      LiquidGlassPolicy.usesNativeGlass(systemSupportsGlass = supported, reduceTransparency = reduce, enabledInSettings = enabled),
    )
  }
}

class HapticFeedbackTests {
  @ParameterizedTest
  @MethodSource("mappings")
  fun `maps like the mobile app`(feedback: HapticFeedback, effect: HapticEffect?) {
    assertEquals(effect, feedback.effect(enabled = true))
  }

  @Test fun `disabled preference silences everything`() {
    for (feedback in listOf(
      HapticFeedback.selection,
      HapticFeedback.impact,
      HapticFeedback.carousel,
      HapticFeedback.railPress,
      HapticFeedback.railDot,
      HapticFeedback.guideTime,
      HapticFeedback.success,
      HapticFeedback.endStop,
      HapticFeedback.reveal,
      HapticFeedback.toggleOn,
      HapticFeedback.toggleOff,
      HapticFeedback.hold,
      HapticFeedback.drop,
      HapticFeedback.failure,
      HapticFeedback.remove,
      HapticFeedback.summon,
    )) {
      assertNull(feedback.effect(enabled = false))
    }
  }

  companion object {
    @JvmStatic
    fun mappings(): Stream<Arguments> =
      Stream.of(
        Arguments.of(HapticFeedback.selection, HapticEffect.selection),
        Arguments.of(HapticFeedback.reveal, HapticEffect.tick),
        Arguments.of(HapticFeedback.guideTime, HapticEffect.tick),
        Arguments.of(HapticFeedback.carousel, HapticEffect.selection),
        Arguments.of(HapticFeedback.railDot, HapticEffect.selection),
        Arguments.of(HapticFeedback.railPress, HapticEffect.softImpact),
        Arguments.of(HapticFeedback.impact, HapticEffect.lightImpact),
        Arguments.of(HapticFeedback.success, HapticEffect.success),
        Arguments.of(HapticFeedback.endStop, HapticEffect.rigidImpact),
        Arguments.of(HapticFeedback.toggleOn, HapticEffect.toggleOn),
        Arguments.of(HapticFeedback.toggleOff, HapticEffect.toggleOff),
        Arguments.of(HapticFeedback.hold, HapticEffect.mediumImpact),
        Arguments.of(HapticFeedback.drop, HapticEffect.softImpact),
        Arguments.of(HapticFeedback.failure, HapticEffect.error),
        Arguments.of(HapticFeedback.remove, HapticEffect.heavyImpact),
        Arguments.of(HapticFeedback.summon, HapticEffect.summon),
        Arguments.of(HapticFeedback.none, null),
      )
  }
}

class HapticThrottleTests {
  @Test fun `a reveal ticks unless the last tick was under the gap ago`() {
    val throttle = HapticThrottle(gap = 70.milliseconds)
    val start = TimeSource.Monotonic.markNow()
    var played = 0
    for (elapsed in listOf(0, 30, 70, 139, 140)) {
      if (throttle.allows(start + elapsed.milliseconds)) played += 1
    }
    // ticks at 0, 70 and 140; the reveals at 30 and 139 stay quiet
    assertEquals(3, played)
  }

  @Test fun `the first reveal always ticks`() {
    val throttle = HapticThrottle()
    assertEquals(70.milliseconds, throttle.gap)
    assertTrue(throttle.allows(TimeSource.Monotonic.markNow()))
  }
}

class HapticDetentTests {
  private fun ticks(vararg values: Double): Int {
    val detent = HapticDetent()
    return values.count { detent.passed(it) }
  }

  @Test fun `plays for each line it passes both ways`() {
    assertEquals(2, ticks(0.0, 0.4, 0.9, 1.1, 1.6, 2.2))
    assertEquals(3, ticks(2.2, 1.6, 1.1, 0.9, 0.4, 0.0))
  }

  @Test fun `a drag that starts on a line is quiet until the next`() {
    assertEquals(0, ticks(1.0, 0.8, 0.5))
    assertEquals(0, ticks(1.0, 1.3, 1.9))
  }

  @Test fun `a finger that rests on a line plays once`() {
    assertEquals(1, ticks(0.9, 1.02, 0.98, 1.01, 0.99, 1.0))
    assertEquals(2, ticks(0.9, 1.02, 1.3, 0.8))
  }

  @Test fun `a fast drag over many lines plays once`() {
    assertEquals(1, ticks(0.2, 4.6))
  }
}

class HapticEndStopTests {
  @Test fun `plays once when the value reaches an end`() {
    val stop = HapticEndStop()
    assertFalse(stop.reached(0.5))
    assertFalse(stop.reached(0.9))
    assertTrue(stop.reached(1.0))
    // pushing on against the end stays quiet
    assertFalse(stop.reached(1.0))
    assertFalse(stop.reached(1.0))
  }

  @Test fun `jitter at the end does not play again`() {
    val stop = HapticEndStop()
    assertTrue(stop.reached(0.0))
    assertFalse(stop.reached(0.01))
    assertFalse(stop.reached(0.0))
  }

  @Test fun `rearms after leaving the end`() {
    val stop = HapticEndStop()
    assertTrue(stop.reached(1.0))
    assertFalse(stop.reached(0.5))
    assertTrue(stop.reached(1.0))
    assertFalse(stop.reached(0.3))
    assertTrue(stop.reached(0.0))
  }

  @Test fun `starting at an end and pushing plays once`() {
    // a swipe that starts at full and pushes up says it is already at the top
    val stop = HapticEndStop()
    assertTrue(stop.reached(1.0))
    assertFalse(stop.reached(1.0))
  }
}

class RouteTests {
  @Test fun `movies and shows open their own page`() {
    val movie = MediaItem(id = "m", kind = MediaKind.movie, name = "Movie")
    val show = MediaItem(id = "s", kind = MediaKind.series, name = "Show")
    assertEquals(Route.Movie(movie), Route.title(movie))
    assertEquals(Route.Series(show), Route.title(show))
  }

  @Test fun `episode opens its show with the episode selected`() {
    val backdrop = ImageRef(itemID = "s", kind = ImageRef.Kind.backdrop, tag = "b")
    val episode =
      MediaItem(
        id = "e",
        kind = MediaKind.episode,
        name = "Pilot",
        seriesID = "s",
        seriesName = "Show",
        seasonNumber = 2,
        episodeNumber = 5,
        backdrop = backdrop,
      )
    val route = Route.title(episode)
    if (route !is Route.Episode) fail("Expected an episode route")
    val (series, season, number) = route
    assertEquals("s", series.id)
    assertEquals(MediaKind.series, series.kind)
    assertEquals("Show", series.name)
    assertEquals(backdrop, series.backdrop)
    assertEquals(2, season)
    assertEquals(5, number)
  }

  @Test fun `episode without numbers opens the show`() {
    val episode = MediaItem(id = "e", kind = MediaKind.episode, name = "Special", seriesID = "s", seriesName = "Show")
    assertEquals("s", Route.title(episode).item?.id)
  }

  @Test fun `go to series leaves the episode unselected`() {
    val episode = MediaItem(
      id = "e", kind = MediaKind.episode, name = "Pilot", seriesID = "s", seriesName = "Show",
      seasonNumber = 2, episodeNumber = 5,
    )
    val show = MediaItem(id = "s", kind = MediaKind.series, name = "Show")
    assertEquals(Route.Series(show), Route.title(episode, selectEpisode = false))
  }

  @Test fun `only the player covers the window`() {
    val movie = MediaItem(id = "m", kind = MediaKind.movie, name = "Movie")
    assertTrue(Route.Player(movie).presentsFullScreen)
    assertFalse(Route.Movie(movie).presentsFullScreen)
    assertFalse(Route.Licenses.presentsFullScreen)
  }

  @Test fun `the player route carries the chosen version`() {
    val movie = MediaItem(id = "m", kind = MediaKind.movie, name = "Movie")
    assertTrue(Route.Player(movie, mediaSourceID = "v2").presentsFullScreen)
    assertEquals("m", Route.Player(movie, mediaSourceID = "v2").item.id)
    assertNotEquals<Route>(Route.Player(movie), Route.Player(movie, mediaSourceID = "v2"))
  }
}

class WordmarkTests {
  @Test fun `alpha bounds find the ink`() {
    val alpha = ByteArray(100)
    for (y in 3..6) for (x in 2..5) alpha[y * 10 + x] = 255.toByte()
    // A faint glow below the threshold does not count.
    alpha[0] = 20
    val bounds = assertNotNull(Wordmark.alphaBounds(alpha = alpha, width = 10, height = 10))
    assertEquals(WordmarkBounds(left = 0.2, top = 0.3, width = 0.4, height = 0.4), bounds)
  }

  @Test fun `empty image has no bounds`() {
    assertNull(Wordmark.alphaBounds(alpha = ByteArray(16), width = 4, height = 4))
  }

  @Test fun `full canvas centers in the slot`() {
    val frame = Wordmark.fit(slot = Size(300.0, 100.0), aspect = 4.0, bounds = WordmarkBounds.full)
    assertRectEquals(Rect(0.0, 12.5, 300.0, 75.0), frame)
  }

  @Test fun `padded canvas fits its visible ink`() {
    // The ink fills the middle half of a 4:1 canvas. With room to spare,
    // the ink (not the canvas) fills the slot and stays centered.
    val bounds = WordmarkBounds(left = 0.25, top = 0.0, width = 0.5, height = 1.0)
    val frame = Wordmark.fit(slot = Size(300.0, 100.0), aspect = 4.0, bounds = bounds, canvasWidth = 600.0)
    assertRectEquals(Rect(-50.0, 0.0, 400.0, 100.0), frame)
  }

  @Test fun `canvas never grows past the real width`() {
    val bounds = WordmarkBounds(left = 0.25, top = 0.0, width = 0.5, height = 1.0)
    val frame = Wordmark.fit(slot = Size(300.0, 100.0), aspect = 4.0, bounds = bounds)
    assertTrue(frame.width == 300.0, "$frame")
    assertTrue(frame.minX == 0.0, "$frame")
  }

  @Test fun `leading alignment keeps the whole image on screen`() {
    // The ink starts 10% into the canvas. The image may not slide past
    // the leading edge to line the ink up, so small details stay visible.
    val bounds = WordmarkBounds(left = 0.1, top = 0.0, width = 0.8, height = 1.0)
    val frame =
      Wordmark.fit(slot = Size(400.0, 100.0), aspect = 2.0, bounds = bounds, alignment = Point(0.0, 1.0), canvasWidth = 400.0)
    assertRectEquals(Rect(0.0, 0.0, 200.0, 100.0), frame)
  }

  @Test fun `empty margins may leave the slot`() {
    // A server logo with 17% empty space on each side: the ink starts at
    // the leading edge, not 17% in.
    val ink = WordmarkBounds(left = 0.17, top = 0.0, width = 0.66, height = 1.0)
    val slot = Size(264.0, 100.0)
    val start = Point(0.0, 1.0)
    val leading = Wordmark.fit(slot = slot, aspect = 4.0, bounds = ink, alignment = start, canvasWidth = 520.0, extent = ink)
    assertTrue(abs(leading.minX + leading.width * 0.17) < 0.001, "$leading")
    assertTrue(abs(leading.width - 400) < 0.001, "$leading")
    // Without room for the empty sides, the ink still fills its slot.
    val centered = Wordmark.fit(slot = slot, aspect = 4.0, bounds = ink, extent = ink)
    assertTrue(abs(centered.width * 0.66 - 264) < 0.001, "$centered")
    // A thin detail outside the ink stays inside the canvas.
    val extent = WordmarkBounds(left = 0.05, top = 0.0, width = 0.78, height = 1.0)
    val detailed = Wordmark.fit(slot = slot, aspect = 4.0, bounds = ink, alignment = start, canvasWidth = 520.0, extent = extent)
    assertTrue(abs(detailed.minX + detailed.width * 0.05) < 0.001, "$detailed")
  }

  @Test fun `extent keeps thin details that the ink bounds skip`() {
    // 200 x 200: a solid block, and one lone pixel far to the left.
    val rgba = ByteArray(200 * 200 * 4)
    for (y in 50 until 150) for (x in 80 until 160) rgba[(y * 200 + x) * 4 + 3] = -1
    rgba[(100 * 200 + 20) * 4 + 3] = -1
    val analysis = assertNotNull(Wordmark.analyze(rgba = rgba, width = 200, height = 200))
    assertEquals(0.4, analysis.bounds.left)
    assertEquals(0.1, analysis.extent.left)
    assertTrue(abs(analysis.extent.width - 0.7) < 0.0001, "$analysis")
  }

  @Test fun `wide marks get more room on title pages`() {
    val wide = Wordmark.detailSize(availableWidth = 1000.0, roomy = true, aspect = 5.0, bounds = null)
    val square = Wordmark.detailSize(availableWidth = 1000.0, roomy = true, aspect = 1.0, bounds = null)
    assertTrue(wide.width > 470 && wide.width <= 480, "$wide")
    assertEquals(120.0, square.height)
    // A very long mark is held to the column width.
    val long = Wordmark.detailSize(availableWidth = 370.0, roomy = false, aspect = 9.0, bounds = null)
    assertTrue(abs(long.width - 340.4) < 0.01, "$long")
  }

  @Test fun `poster card logos keep clear sides and match in weight`() {
    val long = Wordmark.posterCardSize(cardWidth = 200.0, aspect = 6.0, bounds = null)
    val stacked = Wordmark.posterCardSize(cardWidth = 200.0, aspect = 1.2, bounds = null)
    val medium = Wordmark.posterCardSize(cardWidth = 200.0, aspect = 3.0, bounds = null)
    val tall = Wordmark.posterCardSize(cardWidth = 200.0, aspect = 0.8, bounds = null)
    // A long mark stops short of the edges; a tall one stops at the
    // height cap.
    assertTrue(abs(long.width - 160) < 0.01, "$long")
    assertTrue(abs(tall.height - 68) < 0.01, "$tall")
    // Between those, ink area stays close, so no logo shouts.
    val areas = listOf(long, stacked, medium).map { it.width * it.height }
    assertTrue(areas.max() / areas.min() < 1.6, "$areas")
  }

  @Test fun `player loading logos fill by ink not canvas`() {
    // a landscape phone's slot. a logo whose canvas is mostly empty
    // still draws its ink at full size.
    val slot = Size(480.0, 104.0)
    val padded = WordmarkBounds(left = 0.25, top = 0.3, width = 0.5, height = 0.4)
    val plain = Wordmark.playerLoadingSize(slot = slot, shortSide = 402.0, aspect = 5.5, bounds = null)
    val margins = Wordmark.playerLoadingSize(slot = slot, shortSide = 402.0, aspect = 5.5 / 0.5 * 0.4, bounds = padded)
    assertTrue(abs(plain.width - margins.width) < 0.01, "$plain $margins")
    assertTrue(plain.height > 60 && plain.height < 72, "$plain")
    // a very long mark stops at the slot width; a stacked one at its height.
    assertTrue(Wordmark.playerLoadingSize(slot = slot, shortSide = 402.0, aspect = 12.0, bounds = null).width <= 480)
    assertTrue(Wordmark.playerLoadingSize(slot = slot, shortSide = 402.0, aspect = 0.8, bounds = null).height <= 104)
  }

  @Test fun `logo size follows shape without jumps`() {
    // Narrower marks are taller, wider marks shorter, with no step at
    // any aspect, so two similar logos never get very different sizes.
    var previous = Double.POSITIVE_INFINITY
    for (step in 1..40) {
      val aspect = step.toDouble() * 0.25
      val height = Wordmark.opticalHeight(aspect = aspect, reference = 38.0, minimum = 20.0, maximum = 44.0)
      assertTrue(height <= previous, "aspect $aspect")
      assertTrue(previous == Double.POSITIVE_INFINITY || previous - height < 3, "aspect $aspect")
      previous = height
    }
    // A square mark and a 6:1 mark read at a similar size: the square
    // one is taller, but covers less area than the long one.
    val square = Wordmark.opticalHeight(aspect = 1.0, reference = 38.0, minimum = 20.0, maximum = 44.0)
    val long = Wordmark.opticalHeight(aspect = 6.0, reference = 38.0, minimum = 20.0, maximum = 44.0)
    assertEquals(44.0, square)
    assertTrue(long < 38 && long > 30, "$long")
    assertTrue(square * square < long * long * 6)
  }

  @Test fun `only pale colorless marks are inked in light mode`() {
    val white = WordmarkAnalysis(aspect = 3.0, bounds = WordmarkBounds.full, coverage = 0.4, luminance = 0.9, colorfulShare = 0.0)
    // Metallic gold: middle tones near 0.3 with cream highlights near 0.67.
    val gold =
      WordmarkAnalysis(
        aspect = 3.0,
        bounds = WordmarkBounds.full,
        coverage = 0.4,
        luminance = 0.34,
        colorfulShare = 0.95,
        highlightLuminance = 0.67,
      )
    val paleColor = WordmarkAnalysis(aspect = 3.0, bounds = WordmarkBounds.full, coverage = 0.4, luminance = 0.9, colorfulShare = 0.5)
    val gray =
      WordmarkAnalysis(
        aspect = 3.0,
        bounds = WordmarkBounds.full,
        coverage = 0.4,
        luminance = 0.2,
        colorfulShare = 0.0,
        highlightLuminance = 0.3,
      )
    val opaqueTile = WordmarkAnalysis(aspect = 3.0, bounds = WordmarkBounds.full, coverage = 1.0, luminance = 0.9)
    val dark = WordmarkAnalysis(aspect = 3.0, bounds = WordmarkBounds.full, coverage = 0.4, luminance = 0.03, highlightLuminance = 0.05)
    assertEquals(Wordmark.Treatment.ink, Wordmark.treatment(white, light = true))
    assertEquals(Wordmark.Treatment.none, Wordmark.treatment(white, light = false))
    // Colored marks keep their own colors.
    assertEquals(Wordmark.Treatment.none, Wordmark.treatment(gold, light = true))
    assertEquals(Wordmark.Treatment.none, Wordmark.treatment(paleColor, light = true))
    assertEquals(Wordmark.Treatment.none, Wordmark.treatment(opaqueTile, light = true))
    assertEquals(Wordmark.Treatment.none, Wordmark.treatment(dark, light = true))
    // On a dark surface, only a near-black colorless mark flips to white.
    assertEquals(Wordmark.Treatment.ink, Wordmark.treatment(dark, light = false))
    assertEquals(Wordmark.Treatment.none, Wordmark.treatment(gray, light = false))
    assertEquals(Wordmark.Treatment.none, Wordmark.treatment(gold, light = false))
    val darkRed = WordmarkAnalysis(aspect = 3.0, bounds = WordmarkBounds.full, coverage = 0.4, luminance = 0.05, colorfulShare = 0.9)
    assertEquals(Wordmark.Treatment.none, Wordmark.treatment(darkRed, light = false))
    val darkWithWhite =
      WordmarkAnalysis(aspect = 3.0, bounds = WordmarkBounds.full, coverage = 0.4, luminance = 0.06, highlightLuminance = 0.9)
    assertEquals(Wordmark.Treatment.none, Wordmark.treatment(darkWithWhite, light = false))
    // Colored and mid-gray marks look for a plain version; plain ones do not.
    assertTrue(Wordmark.wantsPlainVariant(gold))
    assertTrue(Wordmark.wantsPlainVariant(paleColor))
    assertTrue(Wordmark.wantsPlainVariant(gray))
    assertFalse(Wordmark.wantsPlainVariant(white))
    assertFalse(Wordmark.wantsPlainVariant(dark))
    assertFalse(Wordmark.wantsPlainVariant(opaqueTile))
  }

  @Test fun `plain logos are one color white or black`() {
    val white = WordmarkAnalysis(aspect = 3.0, bounds = WordmarkBounds.full, coverage = 0.3, luminance = 1.0, colorfulShare = 0.0)
    val black =
      WordmarkAnalysis(
        aspect = 3.0,
        bounds = WordmarkBounds.full,
        coverage = 0.3,
        luminance = 0.01,
        colorfulShare = 0.0,
        highlightLuminance = 0.02,
      )
    val gold =
      WordmarkAnalysis(
        aspect = 3.0,
        bounds = WordmarkBounds.full,
        coverage = 0.3,
        luminance = 0.34,
        colorfulShare = 0.95,
        highlightLuminance = 0.65,
      )
    val gray =
      WordmarkAnalysis(
        aspect = 3.0,
        bounds = WordmarkBounds.full,
        coverage = 0.3,
        luminance = 0.2,
        colorfulShare = 0.0,
        highlightLuminance = 0.3,
      )
    assertTrue(Wordmark.isPlain(white))
    assertTrue(Wordmark.isPlain(black))
    assertFalse(Wordmark.isPlain(gold))
    assertFalse(Wordmark.isPlain(gray))
  }

  @Test fun `analysis measures colorful ink by chroma`() {
    // Opaque white, opaque gold (#D4AF37), half-transparent cream
    // (premultiplied), fully transparent.
    val rgba = bytes(255, 255, 255, 255, 212, 175, 55, 255, 118, 113, 103, 128, 0, 0, 0, 0)
    val analysis = assertNotNull(Wordmark.analyze(rgba = rgba, width = 4, height = 1))
    // Gold is colored; white and cream are not.
    assertTrue(abs(analysis.colorfulShare - 1.0 / 3) < 0.0001, "${analysis.colorfulShare}")
    // The brightest tenth of three visible pixels is the white one.
    assertTrue(analysis.highlightLuminance > 0.99, "${analysis.highlightLuminance}")
  }

  @Test fun `analysis reads premultiplied pixels`() {
    // Two pixels: opaque white and fully transparent.
    val rgba = bytes(255, 255, 255, 255, 0, 0, 0, 0)
    val analysis = assertNotNull(Wordmark.analyze(rgba = rgba, width = 2, height = 1))
    assertEquals(0.5, analysis.coverage)
    assertTrue(abs(analysis.luminance - 1) < 0.0001, "${analysis.luminance}")
    assertEquals(WordmarkBounds(left = 0.0, top = 0.0, width = 0.5, height = 1.0), analysis.bounds)
    assertEquals(1.0, analysis.opticalAspect)
  }

  private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

  // CGRect == compares with floating point ==, where -0.0 equals 0.0; a data class
  // compares doubles bit for bit, so compare the four values the way Swift does.
  private fun assertRectEquals(expected: Rect, actual: Rect) {
    assertTrue(
      expected.minX == actual.minX && expected.minY == actual.minY &&
        expected.width == actual.width && expected.height == actual.height,
      "expected $expected, actual $actual",
    )
  }
}

class ArtworkRetryTests {
  @Test fun `two retries spread by identity`() {
    assertEquals(2354.milliseconds, ArtworkRetry.delay(attempt = 0, identity = "abc"))
    assertEquals(6354.milliseconds, ArtworkRetry.delay(attempt = 1, identity = "abc"))
    assertNull(ArtworkRetry.delay(attempt = 2, identity = "abc"))
  }
}

class HeroPresentationTests {
  @Test fun `type two genres and rating`() {
    val show =
      MediaItem(
        id = "s",
        kind = MediaKind.series,
        name = "Show",
        officialRating = " TV-14 ",
        genres = listOf("Drama", " Drama", "Comedy", "Crime"),
      )
    assertEquals(listOf("TV show", "Drama", "Comedy", "TV-14"), HeroPresentation.metadata(show))
    assertEquals(listOf("TV show", "Drama", "Comedy"), HeroPresentation.metadata(show, rating = false))
    val movie = MediaItem(id = "m", kind = MediaKind.movie, name = "Movie")
    assertEquals(listOf("Movie"), HeroPresentation.metadata(movie))
  }
}

class ArtworkSizeTests {
  @ParameterizedTest
  @CsvSource("0.0, 240", "240.0, 240", "241.0, 360", "432.0, 480", "3000.0, 3840", "9000.0, 3840", "NaN, 240")
  fun `rounds up to a tier`(pixels: Double, tier: Int) {
    assertEquals(tier, ArtworkSize.tier(pixels = pixels))
  }
}

class TimeLeftTests {
  @Test fun `minutes only`() {
    assertEquals(TimeLeft.Label("42m left", "42 minutes left"), TimeLeft.format(minutes = 42))
    assertEquals("1 minute left", TimeLeft.format(minutes = 1).spoken)
  }

  @Test fun `hours and minutes`() {
    assertEquals(TimeLeft.Label("1h 5m left", "1 hour 5 minutes left"), TimeLeft.format(minutes = 65))
    assertEquals(TimeLeft.Label("2h left", "2 hours left"), TimeLeft.format(minutes = 120))
  }

  @Test fun `negative is zero`() {
    assertEquals(TimeLeft.Label("0m left", "0 minutes left"), TimeLeft.format(minutes = -3))
  }
}
