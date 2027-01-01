package app.navigator.core

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.Request

// parity: search.tennis-flags
/** The views observe this snapshot only when the match needs player lookup. */
public class TennisArtwork internal constructor(private val players: TennisRoster?) {
  public fun tile(game: LiveGame): MatchupTile? = MatchupTile.from(game) { players }

  public companion object {
    private val latest = MutableStateFlow(TennisArtwork(null))
    public val current: StateFlow<TennisArtwork> = latest.asStateFlow()

    public fun needsPlayers(game: LiveGame): Boolean =
      game.matchup?.tennisSingles == true && game.sides.all { it.team == null }

    internal fun show(players: TennisRoster) {
      latest.value = TennisArtwork(players)
    }
  }
}

/** One public roster per device. No server, account, guide or query enters the request. */
internal class TennisUpdates(
  private val folder: File,
  private val checksum: suspend () -> ByteArray = { download("sha256", 65) },
  private val fetch: suspend () -> ByteArray = { download("tsv", TennisRoster.maxBytes) },
) {
  private val file = File(folder, "players-v1.tsv")
  private val checked = File(folder, "checked-v1")
  private data class Snapshot(val players: TennisRoster, val digest: String)
  private var roster: Snapshot? = null
  private var lastCheck: Instant? = null
  private val lock = Mutex()

  /** Show the local data first. Incomplete downloads leave the last good file alone. */
  suspend fun prepare(online: Boolean, now: Instant = Instant.now(), show: (TennisRoster) -> Unit) {
    if (!lock.tryLock()) return
    try {
      withContext(Dispatchers.IO) {
        if (roster == null) {
          val saved = runCatching { file.takeIf { it.length() <= TennisRoster.maxBytes }?.readBytes() }.getOrNull()
          roster = saved?.let { read(it, bundled) } ?: initial
          roster?.let { show(it.players) }
          lastCheck = runCatching { Instant.ofEpochSecond(checked.readText().toLong()) }.getOrNull()
        }
        if (!online || lastCheck?.let { Duration.between(it, now).seconds in 0L..<86400L } == true) return@withContext
        lastCheck = now
        runCatchingCancellable {
          folder.mkdirs()
          checked.writeText(now.epochSecond.toString())
          val marker = checksum()
          if (marker.size != 65 || marker.last() != 10.toByte()) return@runCatchingCancellable
          val expected = marker.decodeToString(0, 64)
          if (!digestPattern.matches(expected) || expected == roster?.digest) return@runCatchingCancellable
          val data = fetch()
          ensureActive()
          val next = read(data, roster?.players, expected) ?: return@runCatchingCancellable
          val temp = File.createTempFile("players-", ".tmp", folder)
          try {
            temp.writeBytes(data)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
          } finally {
            temp.delete()
          }
          roster = next
          show(next.players)
        }
      }
    } finally {
      lock.unlock()
    }
  }

  companion object {
    private val digestPattern = Regex("[0-9a-f]{64}")
    private val initial by lazy { read(NavigatorResources.bytes("TennisPlayers.tsv"), null) }
    val bundled: TennisRoster? get() = initial?.players

    private fun read(data: ByteArray, previous: TennisRoster?, expected: String? = null): Snapshot? {
      if (data.size > TennisRoster.maxBytes || data.lastOrNull() != 10.toByte()) return null
      val digest = data.sha256Hex()
      if (expected != null && digest != expected) return null
      val text = data.decodeToString()
      if ('\uFFFD' in text) return null
      val next = TennisRoster.parse(text) ?: return null
      if (next.count * 10 < (previous?.count ?: 0) * 9) return null
      return Snapshot(next, digest)
    }

    private const val base = "https://raw.githubusercontent.com/AyaanZaveri/navigator/tennis-roster/TennisPlayers"

    private suspend fun download(extension: String, limit: Int): ByteArray {
      val url = "$base.$extension"
      val request = Request.Builder().url(url).build()
      return NavigatorHttp.default.send(request).use { response ->
        require(response.code == 200 && response.request.url.toString() == url)
        val source = response.body.source()
        require(!source.request(limit + 1L))
        source.readByteArray()
      }
    }
  }
}
