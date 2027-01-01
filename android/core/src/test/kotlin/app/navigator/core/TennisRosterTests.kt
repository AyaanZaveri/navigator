package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class TennisRosterTests {
  private val header = "# navigator-tennis-v1\n"

  @Test fun `names fold accents and match initials in either order`() {
    val roster = assertNotNull(TennisRoster.parse(header + listOf(
      "Q1\tATP\tITA\tJannik Sinner",
      "Q2\tATP\tESP\tCarlos Alcaraz\tCarlos Alcaraz Garfia",
      "Q3\tWTA\tPOL\tIga Świątek\tIga Swiatek",
      "Q4\tATP\tCAN\tFélix Auger-Aliassime",
      "Q5\tWTA\tCHN\tZheng Qinwen",
      "Q6\tATP\tAUS\tChris O’Connell",
    ).joinToString("\n")))
    assertEquals(6, roster.count)
    for (player in listOf("Sinner", "J.Sinner", "J Sinner", "Sinner J.", "SINNER, Jannik")) {
      assertEquals("ITA", roster.country(player))
    }
    assertEquals("ESP", roster.country("Carlos Alcaraz Garfia"))
    assertEquals("POL", roster.country("I. Swiatek"))
    assertEquals("POL", roster.country("S\u0301wia\u0328tek"))
    assertEquals("CAN", roster.country("Auger-Aliassime F."))
    assertEquals("AUS", roster.country("C. O'Connell"))
    assertEquals("CHN", roster.country("Qinwen Zheng"))
    assertNull(roster.country("Qinwen"))
    assertNull(roster.country("A. Sinner"))
    assertNull(roster.country("Alacaraz"))
  }

  @Test fun `ambiguous surnames need an explicit tour or more letters`() {
    val roster = assertNotNull(TennisRoster.parse(header + listOf(
      "Q1\tWTA\tSUI\tBelinda Bencic",
      "Q2\tATP\tSUI\tBrian Bencic",
      "Q3\tWTA\tPOL\tMaja Chwalińska",
      "Q4\tATP\tITA\tAlex Reed",
      "Q5\tATP\tESP\tAdam Reed\tA. Reed",
      "Q6\tATP\tITA\tBoris Reed",
    ).joinToString("\n")))
    assertNull(roster.country("Bencic"))
    assertNull(roster.country("B. Bencic"))
    assertNull(roster.countries("Chwalinska", "Bencic"))
    assertEquals("POL" to "SUI", roster.countries("Chwalinska", "Bencic", tour = "WTA"))
    assertNull(roster.country("Reed", tour = "ATP"))
    assertNull(roster.country("A. Reed", tour = "ATP"))
    assertEquals("ITA", roster.country("B. Reed"))
    assertNull(roster.country("B. Reed", tour = "WTA"))
    assertNull(roster.country("B. Reed", tour = "unknown"))
  }

  @Test fun `singles need two distinct players on one tour`() {
    val roster = assertNotNull(TennisRoster.parse(header + "Q1\tATP\tITA\tJannik Sinner\nQ2\tATP\tITA\tLorenzo Musetti\nQ3\tWTA\tPOL\tIga Świątek\n"))
    assertEquals("ITA" to "ITA", roster.countries("Sinner", "Musetti"))
    for (second in listOf("J. Sinner", "Swiatek", "Unknown", "L/Musetti", "L & Musetti", "L + Musetti")) {
      assertNull(roster.countries("Sinner", second))
    }
  }

  @Test fun `malformed rows reject the whole roster`() {
    val valid = "Q1\tATP\tITA\tJannik Sinner"
    assertNull(TennisRoster.parse("# navigator-tennis-v2\n" + valid))
    assertNull(TennisRoster.parse(header))
    for (bad in listOf(
      valid, "Q0\tATP\tITA\tJane Doe", "Q02\tATP\tITA\tJane Doe", "Q2\tITF\tITA\tJane Doe", "Q2\tWTA\tIT\tJane Doe",
      "Q2\tWTA\tITA\tJane", "Q2\tWTA\tITA\tJane Doe\t", "Q2\tWTA\tITA\tJane Doe\tSecond Name|",
      "Q2\tWTA\tITA\thttps://invalid.example Jane", "Q2\tWTA\tITA\tJane Doe\tJane Doe\textra",
      "Q2\tWTA\tITA\tJane Doe\t" + "Other Name|".repeat(8) + "Another Name",
      "Q2\tWTA\tITA\tJane " + "A".repeat(120),
    )) {
      assertNull(TennisRoster.parse(header + valid + "\n" + bad))
    }
  }
}
