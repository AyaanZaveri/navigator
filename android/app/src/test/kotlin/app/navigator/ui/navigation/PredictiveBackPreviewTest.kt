package app.navigator.ui.navigation

import androidx.compose.animation.EnterExitState
import androidx.navigationevent.NavigationEvent
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class PredictiveBackPreviewTest {
  @Test
  fun scaleFollowsProgressDownToNinetyPercent() {
    assertEquals(1f, PredictiveBackMotion.scale(0f))
    assertEquals(0.95f, PredictiveBackMotion.scale(0.5f), 0.0001f)
    assertEquals(0.9f, PredictiveBackMotion.scale(1f), 0.0001f)
    assertEquals(0.9f, PredictiveBackMotion.scale(2f), 0.0001f)
  }

  @Test
  fun travelMovesWithTheFingerAwayFromTheSwipeEdge() {
    // expo: 5% of the width less 8dp, toward the finger.
    assertEquals(42f, PredictiveBackMotion.travel(1080f, 12f, NavigationEvent.EDGE_LEFT), 0.0001f)
    assertEquals(-42f, PredictiveBackMotion.travel(1080f, 12f, NavigationEvent.EDGE_RIGHT), 0.0001f)
    assertEquals(0f, PredictiveBackMotion.travel(1080f, 12f, NavigationEvent.EDGE_NONE), 0.0001f)
    assertEquals(0f, PredictiveBackMotion.travel(100f, 12f, NavigationEvent.EDGE_LEFT), 0.0001f)
  }

  @Test
  fun commitAndCancelKeepExpoTimingWithoutAHold() {
    assertEquals(120, PredictiveBackMotion.commitMillis(0.9f, holdMillis = null))
    assertEquals(180, PredictiveBackMotion.cancelMillis(0.1f, holdMillis = null))
  }

  @Test
  fun commitAndCancelEndBeforeNavigationRemovesAPage() {
    val hold = PredictiveBackMotion.pageHoldMillis
    // ordinary releases get the full expo timing.
    assertEquals(120, PredictiveBackMotion.commitMillis(0.4f, hold))
    assertEquals(180, PredictiveBackMotion.cancelMillis(0.5f, hold))
    // late commits and early cancels shorten to fit what navigation 3 still shows.
    assertEquals(84, PredictiveBackMotion.commitMillis(0.8f, hold))
    assertEquals(34, PredictiveBackMotion.cancelMillis(0.1f, hold))
    assertEquals(0, PredictiveBackMotion.commitMillis(1f, hold))
    assertEquals(0, PredictiveBackMotion.cancelMillis(0f, hold))
  }

  @Test
  fun onlyAPreviewedPageCommits() {
    val preview = PredictiveBackPreview()
    // a plain back press has no preview to carry on.
    preview.commit()
    assertFalse(preview.isDismissing)

    preview.track(NavigationEvent(progress = 0.3f, swipeEdge = NavigationEvent.EDGE_LEFT))
    assertEquals(PredictiveBackPreview.Phase.preview, preview.phase)
    assertEquals(NavigationEvent.EDGE_LEFT, preview.edge)
    preview.commit()
    assertTrue(preview.isDismissing)

    // a late cancel or a new gesture never brings a leaving page back.
    preview.cancel()
    preview.track(NavigationEvent(progress = 0.1f, swipeEdge = NavigationEvent.EDGE_RIGHT))
    assertEquals(PredictiveBackPreview.Phase.commit, preview.phase)
    assertEquals(NavigationEvent.EDGE_LEFT, preview.edge)
  }

  @Test
  fun aCancelledPreviewSettles() {
    val preview = PredictiveBackPreview()
    preview.track(NavigationEvent(progress = 0.5f, swipeEdge = NavigationEvent.EDGE_RIGHT))
    assertTrue(preview.isActive)
    preview.cancel()
    assertEquals(PredictiveBackPreview.Phase.cancel, preview.phase)
    assertTrue(preview.isActive)
    preview.commit()
    assertFalse(preview.isDismissing)
    preview.reset()
    assertFalse(preview.isActive)
    assertFalse(preview.recorded)
  }

  @Test
  fun pageSettledAllowsBackAfterCancelledPredictivePop() {
    // entering via push or pop-in must finish before predictive back starts.
    assertFalse(isPageSettled(EnterExitState.PreEnter, EnterExitState.Visible))
    // settled normally on screen.
    assertTrue(isPageSettled(EnterExitState.Visible, EnterExitState.Visible))
    // leaving via pop or active predictive back.
    assertFalse(isPageSettled(EnterExitState.Visible, EnterExitState.PostExit))
    assertFalse(isPageSettled(EnterExitState.PostExit, EnterExitState.PostExit))
    // Navigation 3's cancel snapTo leaves the child transition at PostExit -> Visible.
    assertTrue(isPageSettled(EnterExitState.PostExit, EnterExitState.Visible))
  }
}
