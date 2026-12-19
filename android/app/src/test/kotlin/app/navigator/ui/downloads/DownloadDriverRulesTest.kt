package app.navigator.ui.downloads

import app.navigator.core.DownloadAccount
import app.navigator.core.DownloadState
import app.navigator.core.DownloadTransportConfiguration
import app.navigator.platform.downloads.DownloadAutoResume
import app.navigator.platform.downloads.DownloadNetworkPolicy
import app.navigator.platform.downloads.DownloadNotificationContent
import app.navigator.platform.downloads.DownloadWork
import app.navigator.platform.downloads.NetworkSnapshot
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** The driver's pure rules: the network gate, live work, auto resume and the notification. */
class DownloadDriverRulesTest {
  private val background = DownloadTransportConfiguration.background("downloads")
  private val movie = DownloadSamples.movie("dune", "Dune: Part Two", 2024, "Science Fiction")
  private fun other(id: String) = DownloadSamples.movie(id, id, 2020, "Drama")

  // MARK: network

  @Test
  fun downloadsUseOnlyUnmeteredNetworks() {
    assertTrue(DownloadNetworkPolicy.allows(NetworkSnapshot.wifi, background))
    assertFalse(DownloadNetworkPolicy.allows(NetworkSnapshot.offline, background))
    assertFalse(DownloadNetworkPolicy.allows(NetworkSnapshot(connected = true, cellular = true, metered = true), background))
    // a metered hotspot is as expensive as mobile data.
    assertFalse(DownloadNetworkPolicy.allows(NetworkSnapshot(connected = true, metered = true), background))
    assertFalse(DownloadNetworkPolicy.allows(NetworkSnapshot(connected = true, constrained = true), background))
  }

  @Test
  fun aSessionWithoutRulesUsesAnyConnection() {
    val open = DownloadTransportConfiguration.ephemeral
    assertTrue(DownloadNetworkPolicy.allows(NetworkSnapshot(connected = true, cellular = true, metered = true, constrained = true), open))
    assertFalse(DownloadNetworkPolicy.allows(NetworkSnapshot.offline, open))
  }

  // MARK: live work

  @Test
  fun liveWorkIsTransfersQueuedFilesAndWaitsWithATask() {
    assertTrue(DownloadWork.isLive(DownloadSamples.record(movie, state = DownloadState.transferring)) { false })
    assertTrue(DownloadWork.isLive(DownloadSamples.record(movie, state = DownloadState.queued)) { false })
    assertTrue(DownloadWork.isLive(DownloadSamples.record(movie, state = DownloadState.waiting)) { false })
    // a wait left by a closed app has no task; the service does not stay up for it.
    assertFalse(DownloadWork.isLive(DownloadSamples.record(movie, state = DownloadState.waiting)) { true })
    assertFalse(DownloadWork.isLive(DownloadSamples.record(movie, state = DownloadState.paused)) { false })
    assertFalse(DownloadWork.isLive(DownloadSamples.record(movie)) { false })
  }

  // MARK: auto resume

  @Test
  fun autoResumePicksInterruptedAndSystemPausedFilesOldestFirst() {
    val waiting = DownloadSamples.record(other("a"), state = DownloadState.waiting, createdAt = Instant.parse("2026-12-02T00:00:00Z"))
    val systemPaused = DownloadSamples.record(other("b"), state = DownloadState.paused, createdAt = Instant.parse("2026-12-01T00:00:00Z"))
    val userPaused = DownloadSamples.record(other("c"), state = DownloadState.paused)
    val failed = DownloadSamples.record(other("d"), state = DownloadState.failed)
    val picked = DownloadAutoResume.candidates(
      records = listOf(waiting, systemPaused, userPaused, failed),
      account = DownloadSamples.account,
      canResume = { true },
      attempted = emptySet(),
      systemPaused = setOf(systemPaused.id),
    )
    assertEquals(listOf(systemPaused.id, waiting.id), picked.map { it.id })
  }

  @Test
  fun autoResumeSkipsAttemptsOtherAccountsAndLiveTasks() {
    val waiting = DownloadSamples.record(other("a"), state = DownloadState.waiting)
    val theirs = DownloadSamples.record(other("b"), state = DownloadState.waiting, account = DownloadAccount("https://other.invalid", "x"))
    val records = listOf(waiting, theirs)
    assertEquals(listOf(waiting.id), DownloadAutoResume.candidates(records, DownloadSamples.account, { true }, emptySet(), emptySet()).map { it.id })
    assertEquals(emptyList(), DownloadAutoResume.candidates(records, DownloadSamples.account, { true }, setOf(waiting.id), emptySet()))
    // a file with a live task is already waiting for the network on its own.
    assertEquals(emptyList(), DownloadAutoResume.candidates(records, DownloadSamples.account, { false }, emptySet(), emptySet()))
    assertEquals(emptyList(), DownloadAutoResume.candidates(records, null, { true }, emptySet(), emptySet()))
  }

  // MARK: notification

  @Test
  fun notificationEndsWhenNothingIsLive() {
    assertNull(DownloadNotificationContent.of(listOf(DownloadSamples.record(movie)), { false }))
  }

  @Test
  fun notificationSumsTheLiveFilesAndHoldsAt99() {
    val content = DownloadNotificationContent.of(
      listOf(
        DownloadSamples.record(other("a"), state = DownloadState.transferring, expectedBytes = 100, receivedBytes = 100),
        DownloadSamples.record(other("b"), state = DownloadState.queued, expectedBytes = 100, receivedBytes = 0),
        DownloadSamples.record(other("c")),
      ),
      { false },
    )!!
    assertEquals(2, content.count)
    assertNull(content.single)
    assertEquals(DownloadNotificationContent.Status.transferring, content.status)
    assertEquals(50, content.percent)
    assertEquals(100L, content.receivedBytes)
    assertEquals(200L, content.expectedBytes)

    val done = DownloadNotificationContent.of(
      listOf(DownloadSamples.record(movie, state = DownloadState.transferring, expectedBytes = 100, receivedBytes = 100)),
      { false },
    )!!
    assertEquals(99, done.percent)
    assertEquals(movie.id, done.single?.item?.id)
  }

  @Test
  fun notificationSaysWaitingWhenNoFileMoves() {
    val content = DownloadNotificationContent.of(
      listOf(DownloadSamples.record(movie, state = DownloadState.waiting, expectedBytes = null)),
      { false },
    )!!
    assertEquals(DownloadNotificationContent.Status.waitingForNetwork, content.status)
    assertNull(content.percent)
  }
}
