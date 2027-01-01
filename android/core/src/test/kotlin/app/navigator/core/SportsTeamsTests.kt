package app.navigator.core

import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class SportsTeamsTests {
  @Test
  fun bigBashNamesAndCodesUseTheSameClubArt() {
    val teams = SportsTeams.shared
    val clubs = listOf(
      "ADS" to "Adelaide Strikers", "BRH" to "Brisbane Heat", "HBH" to "Hobart Hurricanes",
      "MLR" to "Melbourne Renegades", "MLS" to "Melbourne Stars", "PRS" to "Perth Scorchers",
      "SYS" to "Sydney Sixers", "SYT" to "Sydney Thunder",
    )
    val crests = mutableSetOf<String>()
    for ((code, name) in clubs) {
      val club = assertNotNull(teams.team(name, LiveSport.cricket))
      assertEquals("BBL $code", club.id)
      assertEquals(club, teams.team(code, LiveSport.cricket))
      assertEquals(club, teams.team(club.short, LiveSport.cricket, isWomen = true))
      assertEquals(2, club.colors.size)
      val crest = assertNotNull(club.icon)
      assertTrue(crest.startsWith("https://"))
      crests.add(crest)
    }
    assertEquals(clubs.size, crests.size)
  }

  @Test
  fun guideNamesChooseBothClubsInTheRightCompetition() {
    for ((text, first, second) in listOf(
      Triple("PWHL: Boston Fleet vs Ottawa Charge", "PWHL BOSF", "PWHL OTTC"),
      Triple("Vancouver Goldeneyes vs New York Sirens", "PWHL VANG", "PWHL NYS"),
      Triple("AHL: Chicago Wolves vs Iowa Wild", "AHL CHW", "AHL IAW"),
      Triple("Leicester Riders vs Liverpool", "SLB LEI", "SLB LIV"),
      Triple("Sheffield Sharks vs London Lions", "SLB SHE", "SLB LON"),
      Triple("Korfez vs Bandirma", "TBL KRF", "TBL BND"),
      Triple("BBL: Heat vs Hurricanes", "BBL BRH", "BBL HBH"),
      Triple("Cricket: Brisbane Heat vs Hobart Hurricanes", "BBL BRH", "BBL HBH"),
      Triple("WBBL: BRH vs HBH", "BBL BRH", "BBL HBH"),
      Triple("Heat vs Thunder", "NBA MIA", "NBA OKC"),
      Triple("Hurricanes vs Stars", "NHL CAR", "NHL DAL"),
      Triple("Newcastle vs Wellington", "AUS NEW", "AUS WEL"),
      Triple("Wellington Phoenix vs Newcastle Jets", "AUS WEL", "AUS NEW"),
      Triple("Newcastle vs Arsenal", "EPL NEW", "EPL ARS"),
      Triple("Wanderers vs Macarthur FC", "AUS WSW", "AUS MAC"),
      Triple("Mighty Blackpool FC vs Diamond Stars FC", "SLE MBP", "SLE DIA"),
      Triple("Wellington Blaze vs Otago Sparks", "NZW WBL", "NZW OTS"),
      Triple("Wellington Firebirds vs Otago Volts", "NZC WEL", "NZC OTA"),
      Triple("Canterbury Kings vs Auckland Aces", "NZC CAN", "NZC AUC"),
      Triple("Central Hinds vs Canterbury Magicians", "NZW CDH", "NZW CMG"),
      Triple("Gloucester vs Bristol Bears", "PREMR GLO", "PREMR BRI"),
      Triple("Saracens vs Bath", "PREMR SAR", "PREMR BAT"),
      Triple("Leicester Tigers vs Exeter Chiefs", "PREMR LEI", "PREMR EXE"),
      Triple("SSC Palmberg Schwerin vs VfB Suhl LOTTO Thüringen", "VBL SSC", "VBL SUH"),
      Triple("Schweriner SC vs VfB Suhl Lotto Thueringen", "VBL SSC", "VBL SUH"),
      Triple("ASC Gendrim vs ASC SNIM", "MTN GEN", "MTN SNIM"),
      Triple("Nouakchott Académie vs AS Douanes", "MTN NAF", "MTN DOU"),
      Triple("Nouakchott Academy vs AS Douanes Nouakchott", "MTN NAF", "MTN DOU"),
    )) {
      val game = assertNotNull(LiveMatchup(text, isFeed = true, year = 2027), text)
      val left = assertNotNull(game.first.team, text)
      val right = assertNotNull(game.second.team, text)
      assertEquals(listOf(first, second), listOf(left.id, right.id), text)
      val tile = assertNotNull(MatchupTile(left, right))
      assertNotNull(tile.leading.icon)
      assertNotNull(tile.trailing.icon)
      assertNotEquals(tile.leading.icon, tile.trailing.icon)
    }
  }
}
