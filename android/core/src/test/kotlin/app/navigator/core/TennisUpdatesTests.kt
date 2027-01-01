package app.navigator.core

import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class TennisUpdatesTests {
  private fun game(title: String): LiveGame =
    LiveGame(assertNotNull(LiveMatchup(title, year = 2027), title), channels = emptyList())

  @Test fun `singles keep player names and use sport countries`() {
    for ((text, first, second) in listOf(
      Triple("ATP Tennis: J. Sinner vs C. Alcaraz", "ITA", "ESP"),
      Triple("WTA Tennis: Bencic vs Gauff", "SUI", "USA"),
      Triple("Tennis: Maja Chwalińska vs Iga Świątek", "POL", "POL"),
      Triple("ATP Tennis: Sinner vs Musetti", "ITA", "ITA"),
      Triple("United Cup: Croatia vs Italy", "CRO", "ITA"),
    )) {
      val match = game(text)
      val tile = assertNotNull(MatchupTile(match), text + " → " + match.title)
      assertTrue(tile.leading.isFlag && tile.trailing.isFlag)
      assertEquals(first, tile.leading.code)
      assertEquals(second, tile.trailing.code)
      if (!text.startsWith("United Cup")) {
        assertTrue(match.sides.all { it.team == null })
        assertEquals(text.substringAfter(": "), match.title)
      }
    }
  }

  @Test fun `no flags for ambiguous unknown doubles or other sports`() {
    for (text in listOf("United Cup: Bencic vs Gauff", "Tennis: Norwood vs Sinner")) {
      val match = game(text)
      val channel = LiveChannel(id = "1", name = "VORN").copy(game = match)
      assertNull(MatchupTile(match))
      assertEquals(Lucide.tennisRacket, LiveSearchHit(channel).sportIcon)
    }
    for (text in listOf(
      "ATP doubles: Sinner vs Alcaraz",
      "Boxing: Sinner vs Alcaraz", "Tennis: Musetti / Sinner vs Alcaraz / Djokovic",
    )) {
      LiveMatchup(text, year = 2027)?.let { assertNull(MatchupTile(LiveGame(it, channels = emptyList())), text) }
    }
  }

  @Test fun `every bundled country has art`() {
    val rows = NavigatorResources.text("TennisPlayers.tsv").trimEnd().lines().drop(1)
    assertEquals(rows.size, TennisUpdates.bundled?.count)
    for (code in rows.map { it.split('\t')[2] }.toSet()) {
      val country = assertNotNull(SportsTeams.shared.country(code), code)
      assertTrue(country.icon != null && country.colors.size >= 2)
    }
  }

  private fun marker(data: ByteArray) = (data.sha256Hex() + "\n").encodeToByteArray()

  @Test fun `daily check skips unchanged bundled roster and rejects bad markers`() = runBlocking {
    val folder = Files.createTempDirectory("tennis").toFile()
    try {
      val now = Instant.ofEpochSecond(1_800_000_000)
      val same = marker(NavigatorResources.bytes("TennisPlayers.tsv"))
      var checks = 0
      var downloads = 0
      for ((day, response) in listOf(same, same + 10.toByte(), same.copyOf(64), ("X".repeat(64) + "\n").encodeToByteArray()).withIndex()) {
        val store = TennisUpdates(folder, checksum = { checks++; response }) {
          downloads++
          throw IOException()
        }
        val at = now.plusSeconds(day * 86400L)
        store.prepare(online = true, now = at) {}
        store.prepare(online = true, now = at.plusSeconds(86399)) {}
        assertEquals(day + 1, checks)
        assertEquals(0, downloads)
      }
    } finally {
      folder.deleteRecursively()
    }
  }

  @Test fun `refresh keeps last good roster and updates the same game`() = runBlocking {
    val folder = Files.createTempDirectory("tennis").toFile()
    try {
      val match = game("ATP Tennis: Norwood vs Sinner")
      val text = NavigatorResources.text("TennisPlayers.tsv") + "Q999998765\tATP\tCAN\tEvan Norwood\n"
      val changed = text.encodeToByteArray()
      val short = "# navigator-tennis-v1\nQ1\tATP\tITA\tJannik Sinner\n".encodeToByteArray()
      val now = Instant.ofEpochSecond(1_800_000_000)
      var checks = 0
      var downloads = 0
      fun store() = TennisUpdates(folder, checksum = {
        when (++checks) {
          1, 2 -> marker(changed)
          3 -> marker(short)
          4 -> marker(text.replace("CAN\tEvan", "ESP\tEvan").encodeToByteArray())
          else -> throw IOException()
        }
      }) {
        when (++downloads) {
          1 -> changed
          2 -> short
          // A valid but different roster than the marker advertised.
          else -> text.replace("CAN\tEvan", "ITA\tEvan").encodeToByteArray()
        }
      }
      val updates = store()
      var latest: TennisRoster? = null
      updates.prepare(online = false, now = now) { latest = it }
      assertEquals("ITA", latest?.country("Sinner"))
      assertNull(MatchupTile.from(match) { latest })
      assertEquals(0, checks)
      updates.prepare(online = true, now = now) { latest = it }
      assertEquals("CAN", MatchupTile.from(match) { latest }?.leading?.code)
      assertEquals(1, downloads)
      for (hours in listOf(1, 24, 48, 72, 96, 120)) {
        latest = null
        store().prepare(online = hours != 120, now = now.plusSeconds(hours * 3600L)) { latest = it }
        assertEquals("CAN", MatchupTile.from(match) { latest }?.leading?.code)
        assertEquals(minOf(hours / 24 + 1, 5), checks)
        assertEquals((hours / 24).coerceIn(1, 3), downloads)
      }
    } finally {
      folder.deleteRecursively()
    }
  }
}
