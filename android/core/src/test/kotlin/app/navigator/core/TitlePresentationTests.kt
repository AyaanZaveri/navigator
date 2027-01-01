package app.navigator.core

import java.time.Instant
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class TitleLayoutTests {
  @Test
  fun `artwork height matches mobile`() {
    // iPhone 17 Pro portrait: 402 x 874.
    assertEquals(minOf(480.0, 402 * 1.16, 874 * 0.54), TitleLayout.artworkHeight(width = 402.0, height = 874.0, roomy = false))
    // A phone turned sideways keeps the compact height.
    assertEquals(400.0, TitleLayout.artworkHeight(width = 874.0, height = 402.0, roomy = false))
    // iPad Pro 13-inch portrait and landscape.
    assertEquals(520.0, TitleLayout.artworkHeight(width = 1032.0, height = 1376.0, roomy = true))
    assertEquals(520.0, TitleLayout.artworkHeight(width = 1376.0, height = 1032.0, roomy = true))
    assertEquals(260.0, TitleLayout.artworkHeight(width = 800.0, height = 400.0, roomy = true))
  }

  @Test
  fun `overlap and gaps follow the window`() {
    assertEquals(48.0, TitleLayout.artworkOverlap(roomy = true, height = 1032.0))
    assertEquals(0.0, TitleLayout.artworkOverlap(roomy = true, height = 430.0))
    assertEquals(0.0, TitleLayout.artworkOverlap(roomy = false, height = 900.0))
    assertEquals(30.0, TitleLayout.identityGap(roomy = true))
    assertEquals(26.0, TitleLayout.identityGap(roomy = false))
    assertTrue(TitleLayout.isTablet(width = 1032.0, height = 1376.0))
    assertFalse(TitleLayout.isTablet(width = 874.0, height = 402.0))
  }

  @Test
  fun `compact wordmark clears back`() {
    val phone = TitleLayout.compactWordmark(safeWidth = 402.0, gutter = 16.0, roomy = false, aspect = 4.0, bounds = null, leadingTablet = false)
    assertEquals(76.0, phone.inset)
    assertEquals(250.0, phone.width)
    assertEquals(38.0, phone.height)
    val tablet = TitleLayout.compactWordmark(safeWidth = 1032.0, gutter = 32.0, roomy = true, aspect = 2.0, bounds = null, leadingTablet = true)
    assertEquals(280.0, tablet.width)
    assertEquals(36.0, tablet.height)
    // A square stacked logo grows to the Back control's height.
    val square = TitleLayout.compactWordmark(safeWidth = 402.0, gutter = 16.0, roomy = false, aspect = 1.1, bounds = null, leadingTablet = false)
    assertEquals(44.0, square.height)
  }

  @Test
  fun compactWordmarkClearsAWideTrailingControl() {
    // ask and the picture in one 80dp pill, on a 448dp window.
    val slot = TitleLayout.compactWordmark(safeWidth = 448.0, gutter = 16.0, roomy = false, aspect = 10.0, bounds = null, leadingTablet = false, trailingControl = 80.0)
    assertEquals(108.0, slot.inset)
    assertEquals(232.0, slot.width)
    // a control smaller than back leaves the slot as it was.
    val lone = TitleLayout.compactWordmark(safeWidth = 402.0, gutter = 16.0, roomy = false, aspect = 4.0, bounds = null, leadingTablet = false, trailingControl = 40.0)
    assertEquals(76.0, lone.inset)
    // a leading title clears back only.
    val tablet = TitleLayout.compactWordmark(safeWidth = 1032.0, gutter = 32.0, roomy = true, aspect = 2.0, bounds = null, leadingTablet = true, trailingControl = 88.0)
    assertEquals(92.0, tablet.inset)
    assertEquals(280.0, tablet.width)
  }
}

class ArtworkToolbarTests {
  @Test
  fun `phone and tablet metrics`() {
    val phone = ArtworkToolbar(topInset = 62.0, fontScale = 1.0, gutter = 16.0, tablet = false)
    assertEquals(68.0, phone.paddingTop)
    assertEquals(18.0, phone.paddingBottom)
    assertEquals(134.0, phone.height)
    assertEquals(16.0, phone.backGutter)
    val tablet = ArtworkToolbar(topInset = 24.0, fontScale = 1.0, gutter = 32.0, tablet = true)
    assertEquals(32.0, tablet.paddingTop)
    assertEquals(16.0, tablet.paddingBottom)
    assertEquals(16.0, tablet.backGutter)
  }

  @Test
  fun `tablet back centers on the tab bar on iPadOS 27`() {
    // iPadOS 27 reports a 32-point top inset, and the tab bar runs 32 to 76.
    val row = ArtworkToolbar(topInset = 96.0, fontScale = 1.0, gutter = 48.0, tablet = true, windowTopInset = 32.0)
    assertEquals(54.0, row.paddingTop + 24)
    assertEquals(48.0, row.backGutter)
    assertEquals(32.0, ArtworkToolbar.tabBarTop(24.0))
    assertEquals(32.0, ArtworkToolbar.tabBarTop(32.0))
  }

  @Test
  fun `tablet back joins the tab bar row when the tab bar is on top`() {
    // a page pushed under library's bar reports only the status bar.
    val row = ArtworkToolbar(topInset = 32.0, fontScale = 1.0, gutter = 48.0, tablet = true, windowTopInset = 32.0, tabBarOnTop = true)
    assertEquals(54.0, row.paddingTop + 24)
    assertEquals(48.0, row.backGutter)
    val phone = ArtworkToolbar(topInset = 32.0, fontScale = 1.0, gutter = 16.0, tablet = false, windowTopInset = 32.0, tabBarOnTop = true)
    assertEquals(38.0, phone.paddingTop)
  }

  @Test
  fun `tablet back shares the floating tab bar row`() {
    // Status bar 24, tab bar 32 to 76, page safe area below it.
    val row = ArtworkToolbar(topInset = 96.0, fontScale = 1.0, gutter = 32.0, tablet = true, windowTopInset = 24.0)
    // The 48-point Back target is centered on the tab bar at 54.
    assertEquals(24.0 + 8 + 22, row.paddingTop + 24)
    assertEquals(32.0, row.backGutter)
    assertEquals(30.0 + 48 + 16, row.height)
    // No tab bar inset (the stream page hides the bar): unchanged.
    val hidden = ArtworkToolbar(topInset = 24.0, fontScale = 1.0, gutter = 32.0, tablet = true, windowTopInset = 24.0)
    assertEquals(ArtworkToolbar(topInset = 24.0, fontScale = 1.0, gutter = 32.0, tablet = true), hidden)
    // Phones never move.
    val phone = ArtworkToolbar(topInset = 62.0, fontScale = 1.0, gutter = 16.0, tablet = false, windowTopInset = 24.0)
    assertEquals(ArtworkToolbar(topInset = 62.0, fontScale = 1.0, gutter = 16.0, tablet = false), phone)
  }

  @Test
  fun `progress is reversible and bounded`() {
    val rest = ArtworkToolbar.progress(scrollY = 0.0, titleTop = 400.0, titleHeight = 100.0, toolbarHeight = 134.0)
    assertTrue(rest.surface == 0.0 && rest.title == 0.0)
    val contact = 400.0 - 134
    val mid = ArtworkToolbar.progress(scrollY = contact + 6, titleTop = 400.0, titleHeight = 100.0, toolbarHeight = 134.0)
    assertTrue(mid.surface > 0 && mid.surface < 1)
    assertTrue(mid.title > 0 && mid.title < 1)
    val done = ArtworkToolbar.progress(scrollY = 2000.0, titleTop = 400.0, titleHeight = 100.0, toolbarHeight = 134.0)
    assertTrue(done.surface == 1.0 && done.title == 1.0)
    val overscroll = ArtworkToolbar.progress(scrollY = -80.0, titleTop = 400.0, titleHeight = 100.0, toolbarHeight = 134.0)
    assertTrue(overscroll.surface == 0.0 && overscroll.title == 0.0)
  }
}

class CardLayoutTests {
  @Test
  fun `episode cards match mobile`() {
    val phone = EpisodeCardLayout(availableWidth = 402.0, fontScale = 1.0)
    assertEquals(257.0, phone.width)
    assertEquals(118.0, phone.artworkHeight)
    assertEquals(145.0, phone.imageHeight)
    assertEquals(15.0 + 20 + 54 + 18 + 26, phone.copyHeight)
    assertEquals(1, phone.titleLines)
    val pad = EpisodeCardLayout(availableWidth = 1032.0, fontScale = 1.0)
    assertEquals(216.0, pad.width)
    val wide = EpisodeCardLayout(availableWidth = 1376.0, fontScale = 1.0)
    assertEquals(272.0, wide.width)
    val large = EpisodeCardLayout(availableWidth = 402.0, fontScale = 1.4)
    assertEquals(2, large.titleLines)
  }

  @Test
  fun `cast cells reserve three lines`() {
    val compact = CastRailLayout(fontScale = 1.0, roomy = false)
    assertEquals(96.0, compact.avatarSize)
    assertEquals(112.0, compact.width)
    assertEquals(59.0, compact.copyHeight)
    assertEquals(96.0 + 8 + 59, compact.height)
    assertEquals(112.0, CastRailLayout(fontScale = 1.0, roomy = true).avatarSize)
    assertEquals(2, CastRailLayout.roleLineLimit(nameLines = 1))
    assertEquals(1, CastRailLayout.roleLineLimit(nameLines = 2))
    assertEquals(1, CastRailLayout.roleLineLimit(nameLines = 5))
  }
}

class EpisodeGlassTests {
  @Test
  fun countsTheCardsOnScreen() {
    // one card and part of the next on phones, five on a big tablet.
    assertEquals(2, EpisodeCardLayout(availableWidth = 402.0, fontScale = 1.0).visibleCards(availableWidth = 402.0))
    assertEquals(5, EpisodeCardLayout(availableWidth = 1032.0, fontScale = 1.0).visibleCards(availableWidth = 1032.0))
  }

  @Test
  fun `positions map onto the card`() {
    val end = 0.55
    assertEquals(0.0, EpisodeGlass.position(0.0, imageEnd = end))
    assertTrue(abs(EpisodeGlass.position(EpisodeGlass.referenceImageEnd, imageEnd = end) - end) < 1e-9)
    assertEquals(1.0, EpisodeGlass.position(1.0, imageEnd = end))
    assertEquals(0.578, EpisodeGlass.imageEnd(imageHeight = 145.0, cardHeight = 251.0))
    assertEquals(0.12, EpisodeGlass.imageEnd(imageHeight = 10.0, cardHeight = 1000.0))
  }

  @Test
  fun `veil deepens for bright stills`() {
    assertEquals(0.62, EpisodeGlass.veil(lowerPeak = 0.4).alpha)
    assertEquals(0.72, EpisodeGlass.veil(lowerPeak = null).alpha)
    val bright = EpisodeGlass.veil(lowerPeak = 1.0)
    assertTrue(bright.red == 36.0 && abs(bright.alpha - 0.72) < 1e-9)
    val stops = EpisodeGlass.veilStops(imageEnd = 0.58)
    assertEquals(0.0, stops.firstOrNull()?.alpha)
    assertEquals(1.0, stops.lastOrNull()?.alpha)
  }

  @Test
  fun `lower peak reads the lower rows`() {
    val rows = (0 until 16).map { if (it < 8) listOf(1.0, 1.0, 1.0) else listOf(0.1, 0.1, 0.1) }
    val peak = assertNotNull(EpisodeGlass.lowerPeak(rows = rows, contentStart = 0.9))
    assertTrue(peak < 0.2)
    assertNull(EpisodeGlass.lowerPeak(rows = emptyList(), contentStart = 0.5))
  }
}

class TitleFormatTests {
  @Test
  fun `runtimes read in hours and minutes`() {
    assertEquals(TitleFormat.DurationText("2h 32m", "2 hours 32 minutes"), TitleFormat.runtime("152 min"))
    assertEquals(TitleFormat.DurationText("2h", "2 hours"), TitleFormat.runtime("120 mins"))
    assertEquals(TitleFormat.DurationText("45m", "45 minutes"), TitleFormat.runtime(" 45 Min "))
    assertEquals("1h 38m", TitleFormat.runtime("98")?.text)
    assertEquals(TitleFormat.DurationText("2h 5min", "2h 5min"), TitleFormat.runtime("2h 5min"))
    assertNull(TitleFormat.runtime("0 min"))
    assertNull(TitleFormat.runtime("  "))
    assertNull(TitleFormat.runtime(null))
  }

  @Test
  fun `dates and years`() {
    val date = assertNotNull(TitleFormat.day("2008-01-21"))
    assertEquals("Jan 21, 2008", TitleFormat.releaseDate(date))
    assertEquals("2008", TitleFormat.titleRelease(date = date, year = null))
    val future = assertNotNull(TitleFormat.day("2999-03-04T00:00:00Z"))
    assertEquals("Mar 4, 2999", TitleFormat.titleRelease(date = future, year = 2999))
    assertEquals("2025", TitleFormat.titleRelease(date = null, year = 2025))
    assertNull(TitleFormat.day("soon"))
  }

  @Test
  fun `ratings codes and times`() {
    assertEquals("7.7", TitleFormat.rating(7.66))
    assertNull(TitleFormat.rating(0.0))
    assertNull(TitleFormat.rating(11.0))
    assertEquals("S01E02", TitleFormat.episodeCode(season = 1, episode = 2))
    assertEquals("S00E12", TitleFormat.episodeCode(season = 0, episode = 12))
    assertEquals("1:02:03", TitleFormat.playbackTime(seconds = 3723.0))
    assertEquals("2:03", TitleFormat.playbackTime(seconds = 123.9))
    assertEquals("2 Seasons", TitleFormat.seasonCount(listOf(0, 1, 2)))
    assertEquals("1 Season", TitleFormat.seasonCount(listOf(0, 1)))
    assertNull(TitleFormat.seasonCount(listOf(0)))
  }
}

class EpisodeShuffleTests {
  data class Row(val coordinates: EpisodeCoordinates, val date: Instant?)

  // Date.distantPast and Date.distantFuture.
  private val distantPast = Instant.parse("0001-01-01T00:00:00Z")
  private val distantFuture = Instant.parse("4001-01-01T00:00:00Z")

  @Test
  fun `skips the current and unreleased episodes`() {
    val one = assertNotNull(EpisodeCoordinates(season = 1, episode = 1))
    val two = assertNotNull(EpisodeCoordinates(season = 1, episode = 2))
    val three = assertNotNull(EpisodeCoordinates(season = 1, episode = 3))
    val rows = listOf(Row(coordinates = one, date = null), Row(coordinates = two, date = distantPast), Row(coordinates = three, date = distantFuture))
    val pick = EpisodeShuffle.choose(episodes = rows, current = one, coordinates = Row::coordinates, releaseDate = Row::date, random = { 0 })
    assertEquals(two, pick?.coordinates)
    val only = EpisodeShuffle.choose(episodes = listOf(rows[0]), current = one, coordinates = Row::coordinates, releaseDate = Row::date)
    assertEquals(one, only?.coordinates)
    assertNull(EpisodeShuffle.choose(episodes = listOf(rows[2]), current = null, coordinates = Row::coordinates, releaseDate = Row::date))
  }
}

class LocalLikesTests {
  @Test
  fun `likes stay on the device`() {
    val defaults = InMemorySettingsStore()
    assertEquals("navigator.liked.movie.a", LocalLikes.key(kind = MediaKind.movie, id = "a"))
    assertFalse(LocalLikes.isLiked(kind = MediaKind.series, id = "b", defaults = defaults))
    LocalLikes.set(true, kind = MediaKind.series, id = "b", defaults = defaults)
    assertTrue(LocalLikes.isLiked(kind = MediaKind.series, id = "b", defaults = defaults))
    LocalLikes.set(false, kind = MediaKind.series, id = "b", defaults = defaults)
    assertFalse(LocalLikes.isLiked(kind = MediaKind.series, id = "b", defaults = defaults))
  }
}

class SVGDrawingTests {
  @Test
  fun `every network mark draws`() {
    val names = listOf(
      "HBO", "Apple TV+", "Netflix", "AMC", "BBC One", "Hulu", "FX", "Prime Video", "Disney+", "Peacock", "Paramount+", "Showtime",
      "Starz", "NBC", "CBS", "ABC", "FOX", "PBS", "Channel 4", "Sky", "YouTube", "Crunchyroll", "MTV", "TNT", "The CW", "USA Network",
      "A&E", "Adult Swim", "Cartoon Network", "ITVX", "Roku", "Max",
    )
    var drawn = 0
    for (name in names) {
      val logo = NetworkLogo.matching(name) ?: continue
      val drawing = assertNotNull(logo.drawing, "$name did not parse")
      assertTrue(drawing.shapes.isNotEmpty(), "$name has no shapes")
      assertTrue(abs(drawing.aspect - logo.aspect) / logo.aspect < 0.05, "$name aspect")
      drawn += 1
    }
    assertTrue(drawn >= 20)
  }

  @Test
  fun `reads styles transforms and clips`() {
    val svg =
      """<svg viewBox="0 0 20 10" fill="__INK__"><defs><clipPath id="c"><rect x="0" y="0" width="5" height="10"/></clipPath></defs>""" +
        """<g transform="translate(10 0) scale(2)" fill-rule="evenodd"><rect x="0" y="0" width="2" height="2" fill="__SURFACE__"/></g>""" +
        """<polygon points="0,0 4,0 4,4" stroke="#fff" fill="none" clip-path="url(#c)"/></svg>"""
    val drawing = assertNotNull(SVGDrawing(svg = svg))
    assertEquals(Rect(x = 0.0, y = 0.0, width = 20.0, height = 10.0), drawing.viewBox)
    assertEquals(2, drawing.shapes.size)
    val rect = drawing.shapes[0]
    assertEquals(SVGDrawing.Paint.Surface, rect.fill)
    assertTrue(rect.evenOdd)
    assertEquals(Rect(x = 10.0, y = 0.0, width = 4.0, height = 4.0), rect.path.boundingBoxOfPath)
    val triangle = drawing.shapes[1]
    assertNull(triangle.fill)
    assertEquals(SVGDrawing.Paint.Color("#fff"), triangle.stroke)
    // swift intersects the clips into one path; the port keeps a list, and this shape has one clip.
    assertEquals(Rect(x = 0.0, y = 0.0, width = 5.0, height = 10.0), triangle.clips.singleOrNull()?.boundingBoxOfPath)
  }
}

class TitleLayoutGutterTests {
  @Test
  fun `gutter widens on big windows`() {
    assertEquals(16.0, TitleLayout.gutter(width = 402.0))
    assertEquals(16.0, TitleLayout.gutter(width = 719.0))
    assertEquals(32.0, TitleLayout.gutter(width = 720.0))
    assertEquals(32.0, TitleLayout.gutter(width = 999.0))
    assertEquals(40.0, TitleLayout.gutter(width = 1000.0))
    assertEquals(40.0, TitleLayout.gutter(width = 1279.0))
    assertEquals(48.0, TitleLayout.gutter(width = 1280.0))
  }
}

class StreamLayoutTests {
  @Test
  fun `single column matches mobile`() {
    val phone = StreamLayout.column(safeWidth = 402.0, height = 874.0, topInset = 62.0, hasArtwork = true, tablet = false)
    assertEquals(16.0, phone.gutter)
    assertEquals(370.0, phone.contentWidth)
    assertEquals(16.0, phone.sidePadding)
    assertEquals(max(134.0 + 120, minOf(320.0, 402 * 0.62, 874 * 0.45)), phone.artworkHeight)
    val wide = StreamLayout.column(safeWidth = 1200.0, height = 900.0, topInset = 24.0, hasArtwork = false, tablet = false)
    assertEquals(760.0, wide.contentWidth)
    assertEquals(220.0, wide.sidePadding)
  }

  @Test
  fun `tablet columns need a roomy tall window`() {
    assertNull(StreamLayout.tabletColumns(safeWidth = 874.0, availableHeight = 300.0, tablet = false))
    val pad = assertNotNull(StreamLayout.tabletColumns(safeWidth = 1032.0, availableHeight = 1200.0, tablet = true))
    assertEquals(56.0, pad.gap)
    assertEquals(365.0, pad.leftWidth)
    assertEquals(547.0, pad.rightWidth)
    assertEquals(32.0, pad.inset)
    val landscape = assertNotNull(StreamLayout.tabletColumns(safeWidth = 1376.0, availableHeight = 900.0, tablet = true))
    assertEquals(400.0, landscape.leftWidth)
    assertEquals(760.0, landscape.rightWidth)
    assertEquals(88.0, landscape.gap)
    assertEquals(64.0, landscape.inset)
    assertEquals(6, StreamLayout.tabletSynopsisLines(availableHeight = 900.0, titleHeight = 200.0, fontScale = 1.0, movie = true, showsFallbackLabel = false))
    assertEquals(3, StreamLayout.tabletSynopsisLines(availableHeight = 300.0, titleHeight = 200.0, fontScale = 1.0, movie = false, showsFallbackLabel = false))
  }

  @Test
  fun `wordmarks and actions`() {
    val mark = StreamLayout.movieWordmark(contentWidth = 370.0, roomy = false, windowHeight = 874.0, aspect = 4.0, bounds = null)
    assertTrue(abs(mark.width - 340.4) < 0.01 && abs(mark.height - 85.1) < 0.01)
    assertEquals(64.0, StreamLayout.movieWordmark(contentWidth = 370.0, roomy = false, windowHeight = 400.0, aspect = null, bounds = null).height)
    assertTrue(StreamLayout.filterActions(contentWidth = 370.0, fontScale = 1.0).inline)
    assertFalse(StreamLayout.filterActions(contentWidth = 300.0, fontScale = 1.0).inline)
  }

  @Test
  fun `format logos use mobile keys`() {
    assertEquals("dolby-vision", StreamFormat.logoKey("Dolby Vision"))
    assertEquals("hdr10plus", StreamFormat.logoKey("HDR10+"))
    assertEquals("atmos", StreamFormat.logoKey("Dolby Atmos"))
    assertEquals("dts-x", StreamFormat.logoKey("DTS:X"))
    assertEquals("bluray", StreamFormat.logoKey("Blu-ray"))
    assertEquals("dd+", StreamFormat.logoKey("DD+"))
    assertNull(StreamFormat.logoKey("Remux"))
    assertNull(StreamFormat.logoKey("ddp"))
    assertEquals(68.0, StreamFormat.logoSize("imax")?.width)
  }
}
