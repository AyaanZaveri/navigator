package app.navigator.ui.downloads

import android.content.Context
import app.navigator.R
import app.navigator.core.DownloadAccount
import app.navigator.core.DownloadError
import app.navigator.core.DownloadManager
import app.navigator.core.EpisodeDownloadScope
import app.navigator.core.HapticFeedback
import app.navigator.core.JellyfinMediaSource
import app.navigator.core.JellyfinService
import app.navigator.core.MediaItem
import app.navigator.core.MetadataClient
import app.navigator.core.ReleaseFingerprint
import app.navigator.core.ReleaseMatcher
import app.navigator.core.SeriesEpisode
import app.navigator.core.StreamSelection
import app.navigator.core.TitleFormat
import app.navigator.core.loadEpisodes
import app.navigator.core.loadMediaSources
import app.navigator.core.releaseFingerprint
import app.navigator.core.runCatchingCancellable
import app.navigator.platform.HapticsService
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// parity: downloads.episode-batch
/**
 * Saves several episodes of a show as one release, ported from
 * `EpisodeBatchDownload.swift`.
 *
 * The viewer chooses a version of the first episode, or Navigator takes it
 * when it is the only one. `ReleaseMatcher` then picks the same release for
 * each other episode, matching to the chosen version and never to the
 * previous episode. An episode with no close match asks for its version
 * too. Episodes already in Downloads are skipped. The download manager owns
 * every transfer once it is queued.
 *
 * Swift asks on the Streams page; Android asks in the version sheet until
 * the stream picker is ported.
 */
class EpisodeBatchDownload internal constructor(
  private val scope: CoroutineScope,
  private val state: TitleDownloadState,
  private val context: Context,
) {
  /** The episode whose version the open sheet chooses. */
  var awaiting: String? = null
    private set

  private var reference: ReleaseFingerprint? = null
  private val unmatched = ArrayDeque<Pair<SeriesEpisode, StreamSelection>>()
  private var pendingRest: List<SeriesEpisode> = emptyList()
  private var failures = 0
  private var stopMessage: String? = null
  private var task: Job? = null
  private var service: JellyfinService? = null
  private var manager: DownloadManager? = null
  private var metadata: MetadataClient? = null
  private var haptics: HapticsService? = null

  val isRunning: Boolean get() = task?.isActive == true || awaiting != null

  /** Loads the episodes in [scope] and starts the first choice. [anchor] is the item on the Download pill, which shows the lookup. */
  fun start(
    episodeScope: EpisodeDownloadScope,
    seriesID: String,
    account: DownloadAccount,
    anchor: String?,
    service: JellyfinService,
    manager: DownloadManager,
    haptics: HapticsService,
    metadata: MetadataClient? = null,
  ) {
    if (isRunning) return
    reset()
    this.service = service
    this.manager = manager
    this.metadata = metadata
    this.haptics = haptics
    anchor?.let(state::beginPreparing)
    haptics.play(HapticFeedback.impact)
    task = scope.launch {
      try {
        val episodes = service.loadEpisodes(seriesID = seriesID, season = episodeScope.seasonNumber)
        val existing = manager.records(account).map { it.item.id }.toSet()
        val pending = episodeScope.select(episodes, existing)
        if (pending.isEmpty()) {
          state.report(
            context.getString(
              when {
                episodeScope.select(episodes).isNotEmpty() -> R.string.downloads_batch_already
                episodeScope == EpisodeDownloadScope.Unwatched -> R.string.downloads_batch_no_unwatched
                else -> R.string.downloads_batch_none
              },
            ),
          )
          return@launch
        }
        for ((index, episode) in pending.withIndex()) {
          val selection = service.loadMediaSources(episode.item)
          ensureActive()
          if (selection.sources.isEmpty()) {
            failures += 1
            continue
          }
          val rest = pending.drop(index + 1)
          val only = selection.sources.singleOrNull()
          if (only != null) {
            reference = only.releaseFingerprint
            save(episode.item, only.id)
            match(rest)
          } else {
            val count = DownloadDisplay.episodes(pending.size).resolve(context.resources)
            present(
              episode,
              selection,
              heading = context.getString(R.string.downloads_batch_heading, count),
              note = context.getString(if (pending.size == 1) R.string.downloads_batch_note_one else R.string.downloads_batch_note_many),
            )
            pendingRest = rest
          }
          return@launch
        }
        finish()
      } catch (cancel: CancellationException) {
        throw cancel
      } catch (_: Exception) {
        state.report(context.getString(R.string.downloads_batch_load_failed))
      } finally {
        anchor?.let(state::endPreparing)
      }
    }
  }

  /** The viewer chose [source] for the episode in the sheet. */
  fun choose(source: JellyfinMediaSource, item: MediaItem) {
    if (awaiting != item.id) return
    awaiting = null
    task = scope.launch {
      if (reference == null) {
        reference = source.releaseFingerprint
        save(item, source.id)
        val rest = pendingRest
        pendingRest = emptyList()
        match(rest)
      } else {
        save(item, source.id)
        nextChoice()
      }
    }
  }

  /** The sheet closed without a choice: stop, keeping what is already queued. */
  fun cancelChoice() {
    if (awaiting == null) return
    awaiting = null
    pendingRest = emptyList()
    unmatched.clear()
    finish(cancelled = true)
  }

  /** Loads versions a few episodes at a time, matches each to the chosen release, and saves the matches in episode order. */
  private suspend fun match(episodes: List<SeriesEpisode>) {
    val reference = reference
    val service = service
    if (reference == null || service == null) return finish()
    val limit = Semaphore(parallelLookups)
    val found = coroutineScope {
      episodes.map { episode ->
        async { limit.withPermit { episode.id to runCatchingCancellable { service.loadMediaSources(episode.item) }.getOrNull() } }
      }.awaitAll().toMap()
    }
    for (episode in episodes) {
      if (stopMessage != null) break
      val selection = found[episode.id]
      if (selection == null || selection.sources.isEmpty()) {
        failures += 1
        continue
      }
      val sourceID = ReleaseMatcher.match(reference, selection.sources.map { it.releaseFingerprint }).sourceID
      if (sourceID != null) save(episode.item, sourceID) else unmatched.addLast(episode to selection)
    }
    nextChoice()
  }

  /** Asks for the next episode without a close match, or finishes. */
  private fun nextChoice() {
    if (stopMessage != null || unmatched.isEmpty()) return finish()
    val (episode, selection) = unmatched.removeFirst()
    val code = TitleFormat.episodeCode(episode.coordinates.season, episode.coordinates.episode)
    present(
      episode,
      selection,
      heading = context.getString(R.string.downloads_batch_choose_for, code),
      note = context.getString(R.string.downloads_batch_no_match),
    )
  }

  private fun present(episode: SeriesEpisode, selection: StreamSelection, heading: String, note: String) {
    awaiting = episode.item.id
    state.offerVersions(DownloadVersionChoice(item = episode.item, selection = selection, heading = heading, note = note, forBatch = true))
  }

  private suspend fun save(item: MediaItem, sourceID: String) {
    val service = service ?: return
    val manager = manager ?: return
    if (stopMessage != null) return
    try {
      manager.start(context, item, sourceID, service, metadata = metadata)
    } catch (cancel: CancellationException) {
      throw cancel
    } catch (_: DownloadError.AlreadyDownloaded) {
    } catch (error: DownloadError) {
      // the rest of the batch cannot succeed either.
      if (error == DownloadError.InsufficientSpace || error == DownloadError.UnavailableStorage || error == DownloadError.AccountMismatch) {
        stopMessage = error.message
      } else {
        failures += 1
      }
    } catch (_: Exception) {
      failures += 1
    }
  }

  private fun finish(cancelled: Boolean = false) {
    val stop = stopMessage
    when {
      stop != null -> state.report(stop)
      failures > 0 -> state.report(context.resources.getQuantityString(R.plurals.downloads_batch_failures, failures, failures))
      !cancelled -> haptics?.play(HapticFeedback.success)
    }
    reset()
  }

  private fun reset() {
    reference = null
    unmatched.clear()
    pendingRest = emptyList()
    failures = 0
    stopMessage = null
  }

  private companion object {
    const val parallelLookups = 3
  }
}
