package app.navigator.core

import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class TennisPortraitTests {
  private val header = "# navigator-portraits-v1\n"
  private val first = "a".repeat(64)
  private val second = "b".repeat(64)

  @Test fun countryAndIndividualArtworkUsesTheRightSport() {
    var roster = assertNotNull(TennisUpdates.bundled)
    fun tile(text: String): MatchupTile? {
      val game = LiveGame(assertNotNull(LiveMatchup(text, year = 2027)), channels = emptyList())
      return MatchupTile.from(game) { roster }
    }
    val cup = assertNotNull(tile("United Cup: France vs Great Britain"))
    assertEquals(listOf("FRA", "GBR"), listOf(cup.leading.code, cup.trailing.code))
    for (country in listOf("Czechia", "Czech Republic")) {
      val tie = assertNotNull(tile("United Cup: $country vs Greece"))
      assertEquals(listOf("CZE", "GRE"), listOf(tie.leading.code, tie.trailing.code))
    }
    assertNull(SportsTeams.shared.pair("Czechia", "Greece", sport = null))
    assertEquals("Q5162259", roster.pair("Conor McGregor", "Khabib Nurmagomedov", "MMA")?.first?.id)
    val sample = "# navigator-athletes-v1\nQ1\tMMA\tIRL\tEvan Norwood\nQ2\tMMA\tRUS\tCam Truro\nQ3\tBOXING\t---\tEvan Dale\nQ4\tBOXING\tGBR\tAlex Green\n"
    roster = roster.withPortraits(emptyMap(), assertNotNull(TennisRoster.parse(sample, individual = true)))
    val ufc = "UFC: Norwood vs Truro"
    val boxing = "Boxing: Evan Dale vs Alex Green"
    assertEquals("IRE", tile(ufc)?.leading?.code)
    assertNull(tile(boxing))
    val index = header + "Q1\t$first\t0\nQ2\t$second\t0\nQ3\t$first\t0\nQ4\t$second\t0\n"
    roster = roster.withPortraits(assertNotNull(TennisPortrait.index(index.encodeToByteArray())))
    assertNotNull(tile("VORN+ | UFC: Norwood vs Truro")?.leading?.portrait)
    assertNotNull(tile("Boxing: Evan Dale - Alex Green")?.trailing?.portrait)
    val bout = assertNotNull(tile(ufc))
    assertNotNull(bout.leading.portrait)
    assertNotNull(bout.trailing.portrait)
    val fight = assertNotNull(tile(boxing))
    assertNull(fight.leading.icon)
    assertNotNull(fight.leading.portrait)
    assertEquals("GBR", fight.trailing.code)
    assertNull(tile("Tennis: Evan Dale vs Alex Green"))
    assertNull(tile("Boxing: Norwood vs Truro"))
  }

  @Test fun fightCardUsesOnlyTheDisplayedBout() {
    val sample = "# navigator-athletes-v1\nQ1\tBOXING\tUSA\tEvan Dale\nQ2\tBOXING\tARG\tAlex Green\n"
    val index = header + "Q1\t$first\t0\nQ2\t$second\t0\n"
    val portraits = assertNotNull(TennisPortrait.index(index.encodeToByteArray()))
    val roster = assertNotNull(TennisUpdates.bundled).withPortraits(portraits, assertNotNull(TennisRoster.parse(sample, individual = true)))
    val card = "Evan Dale vs. Alex Green, Cam Truro vs. Marco Dell and Ben Hart vs. Carl Vale."
    val game = assertNotNull(LiveMatchup.about("Boxing", card, year = 2027))
    assertEquals("Evan Dale vs Alex Green", game.title)
    val tile = assertNotNull(MatchupTile.from(LiveGame(game, channels = emptyList())) { roster })
    assertEquals(portraits["Q1"], tile.leading.portrait)
    assertEquals(portraits["Q2"], tile.trailing.portrait)
    assertEquals("MMA", LiveMatchup("UFC: $card", year = 2027)?.athleteSport)
    for (text in listOf("Evan Dale vs Alex Green vs Cam Truro", "Evan Dale and Cam Truro vs Alex Green, Ben Hart vs Carl Vale",
      "Evan Dale vs Alex Green, UFC: Ben Hart vs Carl Vale", "Evan Dale vs Alex Green, tag team")) {
      assertNull(LiveMatchup("Boxing: $text", year = 2027)?.athleteSport)
    }
  }

  @Test fun sportAliasesAndSharedSurnamesStaySeparate() {
    val text = "# navigator-athletes-v1\nQ1\tMMA\t---\tCam Green\nQ2\tMMA\tUSA\tAlan Reed\nQ3\tMMA\tUSA\tAlex Reed\nQ1\tBOXING\t---\tCam Green\nQ4\tBOXING\tGBR\tAmy Reed\n"
    val extra = assertNotNull(TennisRoster.parse(text, individual = true))
    val roster = assertNotNull(TennisUpdates.bundled).withPortraits(emptyMap(), extra)
    assertNull(roster.pair("Green", "Reed", "MMA"))
    assertEquals("Q2", roster.pair("Green", "Alan Reed", "MMA")?.second?.id)
    assertEquals("Q4", roster.pair("Green", "Reed", "BOXING")?.second?.id)
    assertNull(TennisRoster.parse(text + "Q1\tMMA\t---\tSam Green\n", individual = true))
  }

  @Test fun athleteRefreshIsIndependentAndPersistsOffline() = runBlocking {
    val folder = Files.createTempDirectory("athlete-updates").toFile()
    try {
      val bytes = NavigatorResources.bytes("Athletes.tsv") + "Q999998765\tMMA\tCAN\tEvan Norwood\n".encodeToByteArray()
      for (day in 0..2) {
        var requests = 0
        val updates = TennisUpdates(folder, athleteSource = { suffix, _ ->
          requests++
          if (suffix == "sha256") ((if (day == 0) bytes.sha256Hex() else second) + "\n").encodeToByteArray() else bytes
        }, checksum = { throw IOException() })
        var matched: String? = null
        updates.prepare(online = day < 2, now = Instant.ofEpochSecond(day * 86400L)) {
          matched = it.pair("Evan Norwood", "Conor McGregor", "MMA")?.first?.country
        }
        assertEquals("CAN", matched)
        assertEquals(if (day == 2) 0 else 2, requests)
      }
    } finally {
      folder.deleteRecursively()
    }
  }

  @Test fun `only outward portraits mirror`() {
    for (angle in listOf(-1.57, -0.201, -0.2, 0.0, 0.2, 0.201, 1.57)) {
      val data = (header + "Q1\t$first\t$angle\n").encodeToByteArray()
      val portrait = assertNotNull(TennisPortrait.index(data)?.get("Q1"))
      assertEquals(angle < -0.2, portrait.mirrored(leading = true))
      assertEquals(angle > 0.2, portrait.mirrored(leading = false))
    }
  }

  @Test fun `malformed photos never supply URLs`() {
    val line = "Q1\t$first\t0\n"
    for (extra in listOf(line, "Q2\t../other\t0\n", "Q3\t$second\tNaN\n", "Q4\t$second\t1.6\n", "Q5\t$second\t0")) {
      assertNull(TennisPortrait.index((header + line + extra).encodeToByteArray()))
    }
  }

  @Test fun `flags stay in order and always fall back together`() {
    val roster = assertNotNull(TennisUpdates.bundled)
    val match = LiveGame(assertNotNull(LiveMatchup("ATP Tennis: Sinner vs Alcaraz", year = 2027)), channels = emptyList())
    val flags = assertNotNull(MatchupTile(match))
    val a = header + "Q54812588\t$first\t-0.4\n"
    fun tile(text: String) = MatchupTile.from(match) { roster.withPortraits(assertNotNull(TennisPortrait.index(text.encodeToByteArray()))) }
    assertEquals(flags, tile(a))
    assertEquals(flags, tile(a + "Q85518537\t$first\t0.3\n"))
    val both = assertNotNull(tile(a + "Q85518537\t$second\t0.3\n"))
    assertNotEquals(flags, both)
    assertEquals("$first.webp", both.leading.portrait?.url?.substringAfterLast('/'))
    assertEquals("$second.webp", both.trailing.portrait?.url?.substringAfterLast('/'))
    assertEquals(flags.leading, both.leading.copy(portrait = null))
    assertEquals(flags.trailing, both.trailing.copy(portrait = null))
  }

  @Test fun `photo index updates independently and survives offline`() = runBlocking {
    val folder = Files.createTempDirectory("tennis-photos").toFile()
    try {
      val data = (header + "Q54812588\t$first\t-0.4\n").encodeToByteArray()
      for (day in 0..2) {
        val check = ((if (day == 1) second else data.sha256Hex()) + "\n").encodeToByteArray()
        var requests = 0
        val updates = TennisUpdates(folder, portraitSource = { suffix, _ ->
          requests++
          if (suffix == "sha256") check else data
        }, checksum = { throw IOException() })
        var count = 0
        updates.prepare(online = day < 2, now = Instant.ofEpochSecond(day * 86400L)) { count = it.portraits.size }
        assertEquals(1, count)
        assertEquals(if (day == 2) 0 else 2, requests)
      }
    } finally {
      folder.deleteRecursively()
    }
  }
}
