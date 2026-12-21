package app.navigator.player

import app.navigator.ask.AskEngine
import app.navigator.core.MediaItem
import app.navigator.core.MediaKind
import app.navigator.core.NavigatorJson
import app.navigator.core.PlaybackChapter
import app.navigator.core.PlaybackSession
import app.navigator.core.SettingsStore
import app.navigator.core.SkipSegment
import app.navigator.core.player.AutoChapters
import app.navigator.core.player.AutoChapters.Mark
import app.navigator.core.player.PlayerTextCue
import app.navigator.core.runCatchingCancellable
import app.navigator.core.sha256Hex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString

// parity: player.auto-chapters
internal class PlayerAutoChapters(
  private val currentEngine: suspend () -> AskEngine?,
  private val store: SettingsStore,
  private val loadCues: suspend (String) -> List<PlayerTextCue>,
) {
  suspend fun load(
    session: PlaybackSession,
    account: String,
    item: MediaItem,
    original: List<PlaybackChapter>,
    segments: List<SkipSegment>,
    duration: Double,
  ): List<Mark> {
    val existing = original.map { Mark(it.startSeconds, it.name.orEmpty()) }
    val markers = AutoChapters.markers(existing, duration)
    if (!duration.isFinite() || duration <= 0 || duration > 86400 ||
      markers == null && original.none { AutoChapters.generic(it.name.orEmpty()) }) return emptyList()
    // the file's own marks match this cut, so they win over looked-up timings.
    val skips = markers.orEmpty() + segments.filter { it.kind in setOf(SkipSegment.Kind.intro, SkipSegment.Kind.recap, SkipSegment.Kind.credits) }
      .map { PlayerTextCue(it.start, it.end, it.kind.rawValue.replaceFirstChar(Char::uppercase)) }
      .filter { skip -> markers.orEmpty().none { it.text == skip.text } }
    val times = original.joinToString(",") { "${it.startSeconds}:${AutoChapters.generic(it.name.orEmpty())}" }
    val edges = skips.joinToString(",") { "${it.text} ${it.start}-${it.end}" }
    val identity = listOf(account, session.itemID, session.mediaSourceID, duration, times, edges).joinToString("|")
    val key = "navigator.chapters.v1." + identity.sha256Hex()
    store.getString(key)?.let { data ->
      runCatching { NavigatorJson.decodeFromString<List<Mark>>(data) }.getOrNull()?.let { return it }
    }
    val engine = currentEngine() ?: return emptyList()
    val tracks = session.streams.filter { it.kind == app.navigator.core.PlaybackStream.Kind.subtitle &&
      !it.isForced && AutoChapters.english(it.language) && it.index in session.textSubtitleURLs }.sortedBy { it.isHearingImpaired }
    for (track in tracks.take(3)) {
      val url = session.textSubtitleURLs[track.index] ?: continue
      val cues = runCatchingCancellable { loadCues(url) }.getOrNull() ?: continue
      if (cues.size < 8) continue
      val plan = withContext(Dispatchers.Default) {
        AutoChapters(if (markers == null) existing else emptyList(), cues, skips, duration, item.kind == MediaKind.episode)
      }
      val title = listOfNotNull(item.seriesName, item.episodeCode, item.name, item.year).joinToString(" · ").take(200)
      val marks = ChapterNamer.name(engine, plan, "$title · ${duration.toInt()}s · $edges")
      currentCoroutineContext().ensureActive()
      if (marks.isNotEmpty()) store.setString(key, NavigatorJson.encodeToString(marks))
      return marks
    }
    return emptyList()
  }
}
