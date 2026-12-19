package app.navigator.ui.downloads

import app.navigator.R
import app.navigator.core.DownloadAccount
import app.navigator.core.DownloadState
import app.navigator.ui.theme.ControlMetrics
import app.navigator.ui.theme.Spacing
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class DownloadPresentationTest {
  private val movie = DownloadSamples.movie("dune", "Dune: Part Two", 2024, "Science Fiction")

  private fun episode(season: Int, number: Int) = DownloadSamples.episode("severance", "Severance", season, number, "Episode $number")

  // MARK: phase

  @Test
  fun phaseFollowsTheRecordState() {
    assertEquals(DownloadPhase.None, DownloadPhase.of(null))
    assertEquals(DownloadPhase.Preparing, DownloadPhase.of(null, preparing = true))
    assertEquals(DownloadPhase.Queued, DownloadPhase.of(DownloadSamples.record(movie, state = DownloadState.queued)))
    assertEquals(DownloadPhase.Waiting, DownloadPhase.of(DownloadSamples.record(movie, state = DownloadState.waiting)))
    assertEquals(DownloadPhase.Failed, DownloadPhase.of(DownloadSamples.record(movie, state = DownloadState.failed)))
    assertEquals(DownloadPhase.Ready, DownloadPhase.of(DownloadSamples.record(movie)))
    val moving = DownloadPhase.of(DownloadSamples.record(movie, state = DownloadState.transferring, expectedBytes = 200, receivedBytes = 50))
    assertEquals(DownloadPhase.Transferring(0.25), moving)
    val paused = DownloadPhase.of(DownloadSamples.record(movie, state = DownloadState.paused, expectedBytes = null, receivedBytes = 50))
    assertEquals(DownloadPhase.Paused(null), paused)
  }

  @Test
  fun percentRoundsDownAndHoldsAt99() {
    assertEquals(45, DownloadPhase.Transferring(0.459).percent)
    assertEquals(99, DownloadPhase.Transferring(1.0).percent)
    assertEquals(99, DownloadPhase.Paused(0.999).percent)
    assertNull(DownloadPhase.Transferring(null).percent)
    assertNull(DownloadPhase.Ready.percent)
  }

  @Test
  fun unknownWaitsSpinAndKnownProgressFills() {
    assertTrue(DownloadPhase.Preparing.shimmers)
    assertTrue(DownloadPhase.Waiting.shimmers)
    assertTrue(DownloadPhase.Transferring(null).shimmers)
    assertFalse(DownloadPhase.Transferring(0.2).shimmers)
    assertNull(DownloadPhase.Queued.fraction)
    assertEquals(0.0, DownloadPhase.Paused(null).fraction)
    assertEquals(1.0, DownloadPhase.Ready.fraction)
  }

  // MARK: ring action

  @Test
  fun ringActionPausesMovingFilesAndResumesStoppedOnes() {
    assertEquals(DownloadRingAction.play, DownloadRingAction.of(DownloadSamples.record(movie), canResume = false))
    assertEquals(DownloadRingAction.pause, DownloadRingAction.of(DownloadSamples.record(movie, state = DownloadState.transferring), canResume = false))
    assertEquals(DownloadRingAction.pause, DownloadRingAction.of(DownloadSamples.record(movie, state = DownloadState.queued), canResume = false))
    // a file waiting with a live task pauses; one left by a closed app needs a fresh request.
    assertEquals(DownloadRingAction.pause, DownloadRingAction.of(DownloadSamples.record(movie, state = DownloadState.waiting), canResume = false))
    assertEquals(DownloadRingAction.resume, DownloadRingAction.of(DownloadSamples.record(movie, state = DownloadState.waiting), canResume = true))
    assertEquals(DownloadRingAction.resume, DownloadRingAction.of(DownloadSamples.record(movie, state = DownloadState.failed), canResume = false))
  }

  @Test
  fun ringActionTitlesNameRetryAndResumeOffline() {
    val failed = DownloadSamples.record(movie, state = DownloadState.failed)
    assertEquals(R.string.downloads_retry_download, DownloadRingAction.resume.title(failed))
    assertEquals(R.string.downloads_resume_download, DownloadRingAction.resume.title(DownloadSamples.record(movie, state = DownloadState.paused)))
    assertEquals(R.string.downloads_play_offline, DownloadRingAction.play.title(DownloadSamples.record(movie)))
    assertEquals(R.string.downloads_resume_offline, DownloadRingAction.play.title(DownloadSamples.record(movie, positionSeconds = 300.0)))
  }

  // MARK: records

  @Test
  fun visibleRecordsBelongToTheAccount() {
    val other = DownloadAccount(server = "https://other.invalid", userID = "someone")
    val mine = DownloadSamples.record(movie)
    val theirs = DownloadSamples.record(movie, account = other, mediaSourceID = "other")
    assertEquals(listOf(mine), DownloadRecords.visible(listOf(mine, theirs), DownloadSamples.account, previewing = false))
    assertEquals(emptyList(), DownloadRecords.visible(listOf(mine, theirs), null, previewing = false))
    assertEquals(2, DownloadRecords.visible(listOf(mine, theirs), null, previewing = true).size)
  }

  @Test
  fun theRecordThatNeedsAttentionWinsForAnItem() {
    val ready = DownloadSamples.record(movie, mediaSourceID = "a")
    val moving = DownloadSamples.record(movie, state = DownloadState.transferring, mediaSourceID = "b")
    assertEquals(moving, DownloadRecords.forItem(listOf(ready, moving), movie.id))
    assertNull(DownloadRecords.forItem(listOf(ready), "missing"))
  }

  // MARK: titles

  @Test
  fun titlesGroupEpisodesByShowAndPutTheNewestFirst() {
    val titles = DownloadTitle.titles(
      listOf(
        DownloadSamples.record(movie, createdAt = Instant.parse("2026-12-01T00:00:00Z")),
        DownloadSamples.record(episode(1, 2), createdAt = Instant.parse("2026-12-02T00:00:00Z")),
        DownloadSamples.record(episode(1, 1), createdAt = Instant.parse("2026-12-03T00:00:00Z")),
      ),
    )
    assertEquals(listOf("severance", "dune"), titles.map { it.id })
    val show = titles.first()
    assertTrue(show.isSeries)
    assertEquals("Severance", show.name)
    assertEquals(listOf(1, 2), show.records.map { it.item.episodeNumber })
  }

  @Test
  fun titlePhaseCombinesTransfersByBytes() {
    val title = DownloadTitle.title(
      "severance",
      listOf(
        DownloadSamples.record(episode(1, 1), state = DownloadState.transferring, expectedBytes = 100, receivedBytes = 50),
        DownloadSamples.record(episode(1, 2), state = DownloadState.queued, expectedBytes = 300, receivedBytes = 0),
        DownloadSamples.record(episode(1, 3)),
      ),
    )!!
    assertEquals(DownloadPhase.Transferring(0.125), title.phase)
  }

  @Test
  fun titlePhaseShowsFailuresBeforePausesAndReadyWhenEverythingIs() {
    val failed = DownloadTitle.title(
      "severance",
      listOf(
        DownloadSamples.record(episode(1, 1), state = DownloadState.paused),
        DownloadSamples.record(episode(1, 2), state = DownloadState.failed),
      ),
    )!!
    assertEquals(DownloadPhase.Failed, failed.phase)
    val ready = DownloadTitle.title("severance", listOf(DownloadSamples.record(episode(1, 1))))!!
    assertEquals(DownloadPhase.Ready, ready.phase)
  }

  @Test
  fun nextPlaysTheFirstUnwatchedEpisode() {
    val title = DownloadTitle.title(
      "severance",
      listOf(
        DownloadSamples.record(episode(1, 1), isPlayed = true),
        DownloadSamples.record(episode(1, 2)),
        DownloadSamples.record(episode(1, 3), state = DownloadState.transferring),
      ),
    )!!
    assertEquals(2, title.next?.item?.episodeNumber)
    val moving = DownloadTitle.title(movie.id, listOf(DownloadSamples.record(movie, state = DownloadState.transferring)))!!
    assertNull(moving.next)
  }

  @Test
  fun transferActionPausesWhileAnyFileMoves() {
    val title = DownloadTitle.title(
      "severance",
      listOf(
        DownloadSamples.record(episode(1, 1), state = DownloadState.paused),
        DownloadSamples.record(episode(1, 2), state = DownloadState.transferring),
      ),
    )!!
    assertEquals(DownloadRingAction.pause, title.transferAction { false })
    val stopped = DownloadTitle.title("severance", listOf(DownloadSamples.record(episode(1, 1), state = DownloadState.paused)))!!
    assertEquals(DownloadRingAction.resume, stopped.transferAction { false })
    val ready = DownloadTitle.title("severance", listOf(DownloadSamples.record(episode(1, 1))))!!
    assertNull(ready.transferAction { false })
  }

  // MARK: removal

  @Test
  fun removalCancelsWhenNothingIsSavedYet() {
    val moving = DownloadTitle.title(movie.id, listOf(DownloadSamples.record(movie, state = DownloadState.transferring)))!!
    assertTrue(DownloadRemoval.cancels(moving))
    assertEquals(DownloadText.Res(R.string.downloads_cancel_download), DownloadRemoval.action(moving))
    assertEquals(DownloadText.Res(R.string.downloads_keep_downloading), DownloadRemoval.keep(moving))
    assertEquals(DownloadText.Res(R.string.downloads_cancel_message_one, listOf(movie.name)), DownloadRemoval.message(moving))
  }

  @Test
  fun removalOfAShowCountsItsEpisodes() {
    val show = DownloadTitle.title(
      "severance",
      listOf(DownloadSamples.record(episode(1, 1)), DownloadSamples.record(episode(1, 2), state = DownloadState.paused)),
    )!!
    assertFalse(DownloadRemoval.cancels(show))
    assertEquals(DownloadText.Res(R.string.downloads_remove_title, listOf("Severance")), DownloadRemoval.title(show))
    val action = assertIs<DownloadText.Res>(DownloadRemoval.action(show))
    assertEquals(R.string.downloads_remove_count, action.id)
    assertEquals(listOf<Any>(DownloadText.Plural(R.plurals.downloads_episodes, 2)), action.args)
    assertEquals(DownloadText.Res(R.string.downloads_keep_downloads), DownloadRemoval.keep(show))
  }

  @Test
  fun singleRemovalWordsFollowTheFileState() {
    val ready = DownloadRemoval.single(DownloadSamples.record(movie))
    assertFalse(ready.cancels)
    assertEquals(DownloadText.Res(R.string.downloads_remove_one_title), ready.title)
    val moving = DownloadRemoval.single(DownloadSamples.record(movie, state = DownloadState.queued))
    assertTrue(moving.cancels)
    assertEquals(DownloadText.Res(R.string.downloads_cancel_message_one, listOf(movie.name)), moving.message)
  }

  // MARK: display

  @Test
  fun speedShowsOnlyWhileBytesArrive() {
    assertEquals(1_000L, DownloadDisplay.speedBytes(DownloadSamples.record(movie, state = DownloadState.transferring, bytesPerSecond = 1_000.0)))
    assertNull(DownloadDisplay.speedBytes(DownloadSamples.record(movie, state = DownloadState.paused, bytesPerSecond = 1_000.0)))
    assertNull(DownloadDisplay.speedBytes(DownloadSamples.record(movie, state = DownloadState.transferring, bytesPerSecond = 0.0)))
  }

  @Test
  fun receivedBytesNeverOverflow() {
    val huge = DownloadSamples.record(movie, expectedBytes = Long.MAX_VALUE, receivedBytes = Long.MAX_VALUE - 1)
    val more = DownloadSamples.record(movie, mediaSourceID = "b", receivedBytes = 10)
    assertEquals(Long.MAX_VALUE, DownloadDisplay.receivedBytes(listOf(huge, more)))
  }

  // MARK: downloaded title page

  @Test
  fun seasonsListOnlySavedSeasonsAndFallBackToPlay() {
    val title = DownloadTitle.title(
      "severance",
      listOf(
        DownloadSamples.record(episode(2, 1), isPlayed = true),
        DownloadSamples.record(episode(1, 4), isPlayed = true),
        DownloadSamples.record(episode(2, 3)),
      ),
    )!!
    assertEquals(listOf(1, 2) to 2, DownloadedTitle.seasons(title, chosen = null))
    assertEquals(listOf(1, 2) to 1, DownloadedTitle.seasons(title, chosen = 1))
    // a season whose files are gone falls back to Play's episode.
    assertEquals(listOf(1, 2) to 2, DownloadedTitle.seasons(title, chosen = 5))
  }

  @Test
  fun summaryOfAShowIsTheShowNotTheEpisode() {
    val title = DownloadTitle.title("severance", listOf(DownloadSamples.record(episode(1, 1))))!!
    val summary = DownloadedTitle.summary(title)
    assertEquals("severance", summary.id)
    assertEquals("Severance", summary.name)
    assertEquals(listOf("Drama"), summary.genres)
  }

  @Test
  fun runtimeRoundsToTheMinute() {
    assertEquals(2 to 46, DownloadedTitle.runtime(9_960.0))
    assertEquals(0 to 48, DownloadedTitle.runtime(2_870.0))
  }

  @Test
  fun playKeepsRoomForTheTitlePageButtons() {
    assertEquals(ControlMetrics.minHeight * 3, DownloadedTitle.playWidth(isSeries = true, bodyWidth = ControlMetrics.minHeight * 2))
    val body = ControlMetrics.minHeight * 8
    assertEquals(body - (ControlMetrics.minHeight + Spacing.s) * 2, DownloadedTitle.playWidth(isSeries = false, bodyWidth = body))
  }
}
