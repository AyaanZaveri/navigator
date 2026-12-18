package app.navigator.ui.navigation

import androidx.compose.ui.unit.dp
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.PlayerArtwork
import app.navigator.core.Route
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class AppRouterTest {
  private val movie = MediaItem(id = "m1", kind = MediaKind.movie, name = "Movie")
  private val show = MediaItem(id = "s1", kind = MediaKind.series, name = "Show")

  @Test
  fun startsOnHomeWithEmptyStacks() {
    val router = AppRouter()
    assertEquals(AppTab.home, router.tab.value)
    AppTab.entries.forEach { assertTrue(router.stack(it).isEmpty()) }
    assertFalse(router.canPop)
  }

  @Test
  fun openPushesOnTheSelectedTabWithUniqueIDs() {
    val router = AppRouter()
    val artwork = PlayerArtwork(backdrop = "b", logo = "l")
    router.open(Route.Movie(movie), zoomSourceID = "card", artwork = artwork)
    router.open(Route.Movie(movie))

    val stack = router.stack(AppTab.home)
    assertEquals(2, stack.size)
    assertEquals("card", stack[0].zoomSourceID)
    assertEquals(artwork, stack[0].artwork)
    assertNotEquals(stack[0].id, stack[1].id)
    assertTrue(router.canPop)
  }

  @Test
  fun stacksAreIndependentPerTab() {
    val router = AppRouter()
    router.open(Route.Movie(movie))
    router.select(AppTab.search)
    router.open(Route.Series(show))
    router.open(Route.Movie(movie))

    assertEquals(1, router.stack(AppTab.home).size)
    assertEquals(2, router.stack(AppTab.search).size)

    router.select(AppTab.home)
    assertEquals(1, router.stack(AppTab.home).size)
    assertEquals(2, router.stack(AppTab.search).size)
  }

  @Test
  fun playerRoutePresentsPlaybackInsteadOfPushing() {
    val router = AppRouter()
    router.open(Route.Player(movie, mediaSourceID = "v2"))

    assertTrue(router.stack(AppTab.home).isEmpty())
    val request = router.playback.request.value
    assertEquals(movie, request?.item)
    assertEquals("v2", request?.mediaSourceID)

    router.playback.dismiss()
    assertNull(router.playback.request.value)
  }

  @Test
  fun popRemovesTheTopPageAndStopsAtTheRoot() {
    val router = AppRouter()
    router.open(Route.Series(show))
    router.open(Route.Movie(movie))

    assertTrue(router.pop())
    assertEquals(Route.Series(show), router.stack(AppTab.home).single().route)
    assertTrue(router.pop())
    assertFalse(router.pop())
  }

  @Test
  fun backPopsThenReturnsHomeThenLeaves() {
    val router = AppRouter()
    router.select(AppTab.library)
    router.open(Route.Licenses)

    assertTrue(router.goBack())
    assertEquals(AppTab.library, router.tab.value)
    assertTrue(router.stack(AppTab.library).isEmpty())

    assertTrue(router.goBack())
    assertEquals(AppTab.home, router.tab.value)

    assertFalse(router.goBack())
  }

  @Test
  fun theTabsAreHomeLibraryDownloadsAndSearch() {
    assertEquals(listOf(AppTab.home, AppTab.library, AppTab.downloads, AppTab.search), AppTab.entries)
  }

  @Test
  fun settingsOpensOnTheCurrentTabAndBackReturnsToIt() {
    val router = AppRouter()
    router.select(AppTab.downloads)
    router.open(Route.Settings)

    assertEquals(listOf(Route.Settings), router.stack(AppTab.downloads).map { it.route })
    assertTrue(router.stack(AppTab.home).isEmpty())
    assertTrue(router.pop())
    assertEquals(AppTab.downloads, router.tab.value)
  }

  @Test
  fun popToRootClearsOnlyThatTab() {
    val router = AppRouter()
    router.open(Route.Movie(movie))
    router.select(AppTab.search)
    router.open(Route.Movie(movie))

    router.popToRoot(AppTab.home)
    assertTrue(router.stack(AppTab.home).isEmpty())
    assertEquals(1, router.stack(AppTab.search).size)

    router.popToRoot()
    assertTrue(router.stack(AppTab.search).isEmpty())
  }

  @Test
  fun reselectingATabWithPagesPopsToItsRoot() {
    val router = AppRouter()
    router.open(Route.Movie(movie))
    router.open(Route.Movie(movie))

    router.select(AppTab.home)
    assertTrue(router.stack(AppTab.home).isEmpty())
    assertEquals(AppTab.home, router.tab.value)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun reselectingATabAtItsRootEmitsAReselection() = runTest(UnconfinedTestDispatcher()) {
    val router = AppRouter()
    var reselected: AppTab? = null
    val job = launch { reselected = router.reselections.first() }

    router.select(AppTab.search)
    assertNull(reselected)
    router.select(AppTab.search)
    assertEquals(AppTab.search, reselected)
    job.cancel()
  }

  @Test
  fun resetClearsEveryStackAndSelectsHome() {
    val router = AppRouter()
    router.open(Route.Movie(movie))
    router.select(AppTab.downloads)
    router.open(Route.DownloadedTitle("d1"))

    router.reset()
    assertEquals(AppTab.home, router.tab.value)
    AppTab.entries.forEach { assertTrue(router.stack(it).isEmpty()) }
  }
}

class FloatingTabBarMetricsTest {
  @Test
  fun offsetKeepsAMinimumGapAboveTheEdge() {
    // gesture navigation insets are small, so the 16dp floor wins.
    assertEquals(16.dp, FloatingTabBarMetrics.offset(0.dp))
    assertEquals(32.dp, FloatingTabBarMetrics.offset(24.dp))
  }

  @Test
  fun clearanceCoversTheBarAndAGap() {
    assertEquals(16.dp + 64.dp + 16.dp, FloatingTabBarMetrics.clearance(0.dp))
    assertEquals(56.dp + 64.dp + 16.dp, FloatingTabBarMetrics.clearance(48.dp))
  }

  @Test
  fun itemsKeepTheirWidthWhenThereIsRoom() {
    assertEquals(88.dp, FloatingTabBarMetrics.itemWidth(count = 4, windowWidth = 600.dp))
  }

  @Test
  fun itemsShrinkOnNarrowPhones() {
    // 360 - 32 margins - 12 padding - 12 gaps leaves 304dp for four items.
    assertEquals(76.dp, FloatingTabBarMetrics.itemWidth(count = 4, windowWidth = 360.dp))
  }

  @Test
  fun askNavigatorButtonFitsBesideFourTabsOnNarrowPhones() {
    // the 64dp circle and its 8dp gap leave 232dp for four items on a 360dp phone.
    assertEquals(58.dp, FloatingTabBarMetrics.itemWidth(count = 4, windowWidth = 360.dp, launcher = true))
    val group = 58.dp * 4 + FloatingTabBarMetrics.gap * 3 + FloatingTabBarMetrics.padding * 2 + FloatingTabBarMetrics.launcherGap + FloatingTabBarMetrics.height
    assertEquals(360.dp - FloatingTabBarMetrics.minOffset * 2, group)
  }

  @Test
  fun askNavigatorButtonKeepsFullItemsWhenThereIsRoom() {
    assertEquals(88.dp, FloatingTabBarMetrics.itemWidth(count = 4, windowWidth = 600.dp, launcher = true))
  }
}
