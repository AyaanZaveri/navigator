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
      (game.matchup?.tennisSingles == true || game.matchup?.athleteSport != null) && game.sides.all { it.team == null }

    internal fun show(players: TennisRoster) {
      latest.value = TennisArtwork(players)
    }
  }
}

/** One public roster per device. No server, account, guide or query enters the request. */
internal class TennisUpdates(
  private val folder: File,
  private val athleteSource: (suspend (String, Int) -> ByteArray)? = null,
  private val portraitSource: (suspend (String, Int) -> ByteArray)? = null,
  private val checksum: suspend () -> ByteArray = { download("sha256", 65) },
  private val fetch: suspend () -> ByteArray = { download("tsv", TennisRoster.maxBytes) },
) {
  private val file = File(folder, "players-v1.tsv")
  private val athleteFile = File(folder, "athletes-v1.tsv")
  private var athletes: Snapshot? = null
  private val index = File(folder, "portraits-v1.tsv")
  private var portraits = emptyMap<String, TennisPortrait>()
  private var portraitDigest: String? = null
  private val checked = File(folder, "artwork-checked-v1")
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
          val savedAthletes = runCatching { athleteFile.takeIf { it.length() <= TennisRoster.maxBytes }?.readBytes() }.getOrNull()
          athletes = savedAthletes?.let { read(it, individual?.players, individual = true) } ?: individual
          val saved = runCatching { file.takeIf { it.length() <= TennisRoster.maxBytes }?.readBytes() }.getOrNull()
          roster = saved?.let { read(it, initial?.players) } ?: initial
          runCatching { index.takeIf { it.length() <= TennisPortrait.maxBytes }?.readBytes() }.getOrNull()?.let { data ->
            TennisPortrait.index(data)?.let {
              portraits = it
              portraitDigest = data.sha256Hex()
            }
          }
          roster?.let { show(it.players.withPortraits(portraits, athletes?.players)) }
          lastCheck = runCatching { Instant.ofEpochSecond(checked.readText().toLong()) }.getOrNull()
        }
        if (!online || lastCheck?.let { Duration.between(it, now).seconds in 0L..<86400L } == true) return@withContext
        lastCheck = now
        runCatchingCancellable {
          folder.mkdirs()
          checked.writeText(now.epochSecond.toString())
          val expected = digest(checksum()) ?: return@runCatchingCancellable
          if (expected == roster?.digest) return@runCatchingCancellable
          val data = fetch()
          ensureActive()
          val next = read(data, roster?.players, expected) ?: return@runCatchingCancellable
          replace(file, data)
          roster = next
          show(next.players.withPortraits(portraits, athletes?.players))
        }
        // The roster and the optional photo index can change or fail independently.
        athleteSource?.let { source ->
          runCatchingCancellable {
            val expected = digest(source("sha256", 65)) ?: return@runCatchingCancellable
            if (expected == athletes?.digest) return@runCatchingCancellable
            val data = source("tsv", TennisRoster.maxBytes)
            ensureActive()
            val next = read(data, athletes?.players, expected, individual = true) ?: return@runCatchingCancellable
            replace(athleteFile, data)
            athletes = next
            roster?.let { show(it.players.withPortraits(portraits, next.players)) }
          }
        }
        val source = portraitSource ?: return@withContext
        runCatchingCancellable {
          val expected = digest(source("sha256", 65)) ?: return@runCatchingCancellable
          if (expected == portraitDigest) return@runCatchingCancellable
          val data = source("tsv", TennisPortrait.maxBytes)
          ensureActive()
          if (data.sha256Hex() != expected) return@runCatchingCancellable
          val valid = TennisPortrait.index(data) ?: return@runCatchingCancellable
          replace(index, data)
          portraits = valid
          portraitDigest = expected
          roster?.let { show(it.players.withPortraits(valid, athletes?.players)) }
        }
      }
    } finally {
      lock.unlock()
    }
  }

  private fun replace(target: File, data: ByteArray) {
    val temp = File.createTempFile("tennis-", ".tmp", folder)
    try {
      temp.writeBytes(data)
      Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
      temp.delete()
    }
  }

  companion object {
    fun live(folder: File) = TennisUpdates(folder, athleteSource = { extension, limit ->
      download(extension, limit, TennisPortrait.base + "/Athletes")
    }, portraitSource = { extension, limit ->
      download(extension, limit, TennisPortrait.base + "/index")
    })

    private fun digest(marker: ByteArray): String? {
      if (marker.size != 65 || marker.last() != 10.toByte()) return null
      return marker.decodeToString(0, 64).takeIf(digestPattern::matches)
    }

    private val digestPattern = Regex("[0-9a-f]{64}")
    private val initial by lazy { read(NavigatorResources.bytes("TennisPlayers.tsv"), null) }
    private val individual by lazy { read(NavigatorResources.bytes("Athletes.tsv"), null, individual = true) }
    val bundled by lazy { initial?.players?.withPortraits(emptyMap(), individual?.players) }

    private fun read(data: ByteArray, previous: TennisRoster?, expected: String? = null, individual: Boolean = false): Snapshot? {
      if (data.size > TennisRoster.maxBytes || data.lastOrNull() != 10.toByte()) return null
      val digest = data.sha256Hex()
      if (expected != null && digest != expected) return null
      val text = data.decodeToString()
      if ('\uFFFD' in text) return null
      val next = TennisRoster.parse(text, individual) ?: return null
      if (next.count * 10 < (previous?.count ?: 0) * 9) return null
      return Snapshot(next, digest)
    }

    private const val base = "https://raw.githubusercontent.com/AyaanZaveri/navigator/tennis-roster/TennisPlayers"

    private suspend fun download(extension: String, limit: Int, path: String = base): ByteArray {
      val url = "$path.$extension"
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
