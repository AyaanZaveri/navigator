package app.navigator.core

import java.time.Instant
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** Friday 15 January 2027, 08:00 UTC. */
private val now = Instant.ofEpochSecond(1_800_000_000)

private fun matchup(text: String, isFeed: Boolean = false): LiveMatchup? = LiveMatchup(text, isFeed = isFeed, year = 2027)

class LiveMatchupTests {
  private fun title(text: String, isFeed: Boolean = false): String? = matchup(text, isFeed)?.title

  private fun titleAbout(name: String, overview: String): String? = LiveMatchup.about(name, overview, year = 2027)?.title

  @Test
  fun `a guide's title has the two sides`() {
    assertEquals("Rockets at Lakers", title("NBA Basketball: Houston Rockets at Los Angeles Lakers"))
    assertEquals("Oilers at Bruins", title("NHL Hockey : Edmonton Oilers at Boston Bruins ᴸᶦᵛᵉ"))
    assertEquals("Barcelona vs Real Madrid", title("LaLiga 26/27 : FC Barcelona - Real Madrid"))
    assertEquals("Crystal Palace vs Bournemouth", title("PL: C Palace v B'mouth"))
    assertEquals("Patriots at Jets", title("NFL : Week 16: Patriots @ Jets"))
    assertEquals("Real Madrid vs Sevilla", title("Nogomet - Španjolska liga: Real Madrid - Sevilla"))
    assertEquals("PSG vs Arsenal", title("Futebol - Liga dos Campeões: Final - PSG x Arsenal"))
    assertEquals("Miami vs Utah", title("CFP Quarterfinal at the VRBO Fiesta Bowl : Miami vs. Utah"))
    // the sides that no list has keep their names.
    assertEquals("Boca Juniors vs Lanús", title("Fútbol Argentino Primera División : Boca Juniors vs. Lanús"))
    assertEquals("Y. Hanfmann vs V. Gaubas", title("ATP Tour: Y. Hanfmann v V. Gaubas"))
    assertEquals("Tyson Fury vs Oleksandr Usyk", title("Pay Per View 1 Boxing Tyson Fury Vs Oleksandr Usyk UnderCard"))
  }

  @Test
  fun `a guide in french has the city last`() {
    assertEquals("Wizards vs Raptors", title("Basketball NBA : Wizards de Washington c. Raptors de Toronto"))
    assertEquals("Oilers vs Devils", title("Hockey LNH : Oilers d'Edmonton c. Devils du New Jersey"))
  }

  @Test
  fun `a feed has one game in its name`() {
    assertEquals("Maple Leafs at Kings", title("NHL 05: 10pm Maple Leafs @ Kings", isFeed = true))
    assertEquals("Dayton vs George Mason", title("US (ESPN+ 009) | Dayton vs. George Mason (2027-01-15 12:00:10)", isFeed = true))
    assertEquals("Bath vs Bristol", title("Rugby 1: Bath  vs Bristol  7:45pm", isFeed = true))
    assertEquals("Miami vs Utah", title("NCAAF03: 7:30PM  7 Miami vs. 2 Utah", isFeed = true))
    assertEquals("Colorado State at Wisconsin", title("FOX ONE 08: College Basketball - Colorado State at Wisconsin (Big Ten Network) @ 30 Dec 08:00 PM ET", isFeed = true))
    assertEquals("Frolunda HC vs Ilves Tampere", title("CA (TSN+ 001) | 2027 Spengler Cup: Semifinal _ Frolunda HC vs. Ilves Tampere (2027-01-15 09:00:00)", isFeed = true))
    assertEquals("Houston Christian vs Texas A&M-Corpus Christi", title("US (ESPN+ 215) | Hou Christian vs. Texas A&M_CC Dec 30 7:00PM ET", isFeed = true))
    assertEquals("10pm", matchup("NHL 05: 10pm Maple Leafs @ Kings", isFeed = true)?.clock)
    assertEquals("7:45pm", matchup("Rugby 1: Bath vs Bristol 7:45 pm", isFeed = true)?.clock)
    assertNull(matchup("Dayton vs. George Mason (2027-01-15 12:00:10)", isFeed = true)?.clock)
    assertNull(title("End | 76ers vs. Kings | 15-01-2027", isFeed = true))
    // two feeds that are no game, and a slot without one.
    assertNull(title("MAX USA 01: Women: Superprestige | Diegem @ 30 Dec 12:27 PM ET", isFeed = true))
    assertNull(title("Tennis 06: TBD vs TBD - Dic 13 - 12:30 pm", isFeed = true))
  }

  @Test
  fun `a title that only looks like a game is none`() {
    for (text in listOf(
      "News at Ten", "Harvey Birdman Attorney At Law", "Night at the Museum", "Kramer vs. Kramer", "Batman v Superman: Dawn of Justice",
      "Sky Sports - Premier League", "Grey's Anatomy - Pilot", "NL| V ACTION", "NBA Tonight", "The World At War",
      "Law & Order: Special Victims Unit",
    )) assertNull(title(text), text)
  }

  @Test
  fun `a game that is over is none`() {
    assertNull(title("Premier League : PL: Fulham v Arsenal Hls"))
    assertNull(title("NBA Classics: Celtics v Lakers"))
    assertNull(title("LaLiga 21/22: Levante v Barcelona"))
    assertNull(title("UEFA Champions League: Final 2008: Manchester United v Chelsea"))
    assertNull(title("Next Game: Boston Celtics @ Chicago Bulls on 2027-01-15 at 08:00PM EST"))
    // a name with its year in it, and a time that looks like one.
    assertEquals("Como vs Roma", title("Serie A: Como 1907 - AS Roma"))
    assertEquals("Fulham vs Arsenal", title("Premier League: Fulham vs. Arsenal 20:12"))
  }

  @Test
  fun `a description names the teams`() {
    assertEquals("Bruins vs Oilers", titleAbout("Live NHL Ice Hockey", "Boston Bruins v Edmonton Oilers (Face-off 12.30am). Coverage from TD Garden."))
    assertEquals("Suns vs 76ers", titleAbout("NBA", "Verslag van de wedstrijd Phoenix Suns - Philadelphia 76ers, gespeeld in de NBA."))
    assertEquals("Fulham vs Arsenal", titleAbout("Premier League", "Fulham play host to Arsenal at Craven Cottage. Chelsea are next."))
    // a show about them, an old final, and two teams that share a last name with others.
    assertNull(titleAbout("Inside the NBA", "The Lakers and the Celtics, by the numbers."))
    assertNull(titleAbout("UEFA Champions League", "De finale van 17 mei 2006 tussen FC Barcelona en Arsenal."))
    assertNull(titleAbout("Elite Ice Hockey League", "Dundee Stars host Fife Flyers."))
    assertNull(titleAbout("Bundesliga", "Aus der VELTINS-Arena, Gelsenkirchen, Deutschland."))
  }

  @Test
  fun `a team is the one of its sport`() {
    fun teams(text: String): List<String?> = matchup(text, isFeed = true).let { listOf(it?.first?.team?.id, it?.second?.team?.id) }
    assertEquals(listOf("NBA NYK", "NBA SAS"), teams("NBA liga: New York - San Antonio"))
    assertEquals(listOf("NHL LAK", "NHL WPG"), teams("NHL: Los Angeles at Winnipeg"))
    assertEquals(listOf("EPL TOT", "EPL BHA"), teams("Premier League: Spurs v Brighton"))
    assertEquals(listOf("NHL LAK", "NHL MIN"), teams("NHL: LA vs. MIN"))
    assertEquals(listOf("INT RSA", "INT IND"), teams("Int CRI (W) '26: RSA v IND 3rd T20"))
    // "SOCCER PPV 9" is a provider's channel, and it can have any sport.
    assertEquals(listOf("NBA GSW", "NBA HOU"), teams("Next | Warriors vs. Rockets | all | 15-01-2027 | 03:57 (GMT) | 8K EXCLUSIVE | ES: SOCCER PPV 9"))
    assertEquals(listOf("EPL FUL", "EPL ARS"), teams("Next | Fulham vs. Arsenal | all | 15-01-2027 | 20:12 (GMT) | 8K EXCLUSIVE | ES: SOCCER PPV 9"))
    assertEquals(listOf<String?>(null, null), teams("NRL 04: Sharks vs. Panthers"))
    // a cricket team and a club of rugby with the name of a known team.
    assertEquals(listOf<String?>(null, null), teams("BBL : Hurricanes v Stars"))
    assertEquals(listOf<String?>(null, null), teams("NRL : R6 Broncos v Cowboys"))
    assertEquals(listOf<String?>(null, null), teams("Euroleague: Efes - Barcelona"))
  }

  @Test
  fun `a college is not the team of its city`() {
    fun teams(text: String, isFeed: Boolean = false): List<String?> = matchup(text, isFeed).let { listOf(it?.first?.team?.id, it?.second?.team?.id) }
    val none = listOf<String?>(null, null)
    assertEquals(listOf("NCAA ECU", "NCAA MEM"), teams("NCAA Men's Basketball: East Carolina vs. Memphis"))
    assertEquals(listOf("NCAA HOU", "NCAA UTAH"), teams("US (ESPN+ 044) | Houston vs. Utah Dec 30 4:00PM ET", isFeed = true))
    assertEquals(listOf("NBA HOU", "NBA UTA"), teams("NBA: Houston at Utah"))
    assertEquals(listOf("NFL MIA", "NFL BUF"), teams("NFL Football: Miami at Buffalo"))
    // three guides and a feed with one game, and none of them names the sport in the same way.
    for (text in listOf(
      "Miami vs. Utah", "Miami Hurricanes v Utah Utes (2027-01-15 19:30:00)", "CFP Quarterfinal at the VRBO Fiesta Bowl : Miami vs. Utah",
      "College Football Playoff Bowl : Miami vs. Utah (Quarterfinal #1) ᴸᶦᵛᵉ",
    )) assertEquals(listOf("NCAA MIA", "NCAA UTAH"), teams(text), text)
    assertEquals(listOf("NCAA LOU", "NCAA AUB"), teams("DAZN UK | Event 1: Gator bowl louisville vs. Auburn // UK Wed 30 Dec 4:28pm", isFeed = true))
    assertEquals(listOf("NCAA M-OH", "NCAA OSU"), teams("NCAA Men`s Basketball: Miami (OH) vs. Ohio St."))
    assertEquals(listOf("NCAA OU", "NCAA SMU"), teams("ESPN+ 195: NCAA Men`s Basketball: OU vs. SMU  CHST vs. MIZ (OU vs. SMU )", isFeed = true))
    // the codes are only for a text that says college, and the names are no fighters.
    assertEquals(none, teams("OU vs. SMU"))
    assertEquals(none, teams("UFC: Butler vs. Marshall"))
    assertEquals(none, teams("Georgia - Florida"))
    assertEquals("SMU vs Wake Forest", titleAbout("College Football", "The SMU Mustangs host the Wake Forest Demon Deacons in Dallas, Texas."))
    assertNull(titleAbout("College Football Live", "The Florida Gators and the Nebraska Cornhuskers, by the numbers."))
    assertNull(title("Miami vs. Utah College Football Playoff In-Game Live Gameday"))
  }

  @Test
  fun `two texts about one game are the same`() {
    fun game(text: String): LiveMatchup = assertNotNull(matchup(text, isFeed = true), text)
    val guide = game("NBA Basketball: Houston Rockets at Los Angeles Lakers")
    assertTrue(guide.isSame(game("NBA 26/27: Lakers v Rockets")))
    assertTrue(guide.isSame(game("Košarka - NBA liga: LA Lakers - Houston")))
    assertFalse(guide.isSame(game("NBA: Suns at Lakers")))
    // no list has these, so their words tell.
    assertTrue(game("Fútbol: Boca Juniors vs. Gimnasia La Plata").isSame(game("Liga: Gimnasia - Boca")))
    // the women of a club, and two sports of a city.
    val men = game("Premier League: Chelsea v Arsenal")
    val women = game("Women's Super League Football: Chelsea v Arsenal")
    assertFalse(men.isSame(women))
    assertEquals("Chelsea vs Arsenal" to "Chelsea vs Arsenal (W)", men.title to women.title)
    assertFalse(game("College Basketball: Duke at Virginia").isSame(game("College Football: Duke at Virginia")))
  }

  @Test
  fun `the team list is whole`() {
    val rows = teamRows()
    assertTrue(rows.size > 300)
    assertTrue(rows.all { row -> row.size == 7 && row[4].split(' ').let { colors -> colors.size == 2 && colors.all { it.length == 6 && it.toIntOrNull(16) != null } } })
    assertEquals(rows.size, rows.map { it[0] to it[1] }.toSet().size)
    assertTrue(rows.all { it[1].length in 2..4 })
  }
}

private fun teamRows(): List<List<String>> =
  NavigatorResources.text("SportsTeams.tsv").lines().filter { it.isNotEmpty() && !it.startsWith("#") }.map { it.split('\t') }

class LiveGameTests {
  private fun hours(from: Double): Instant = now.plusMillis((from * 3_600_000).toLong())

  private fun program(name: String, from: Double, to: Double, on: String) =
    LiveProgram(id = "$on $name $from", channelID = on, name = name, start = hours(from), end = hours(to))

  private fun show(id: String, channel: String, name: String, from: Double = -1.0, to: Double = 2.0, isMention: Boolean = false, about: String? = null): LiveSearchHit {
    val program = program(name, from, to, on = id)
    return LiveSearchHit(
      LiveChannel(id = id, name = channel, current = program.takeIf { from <= 0 }), program = program, isLater = from > 0, isMention = isMention,
      matchup = matchup(name) ?: about?.let { LiveMatchup.about(name, it, year = 2027) },
    )
  }

  private fun channel(id: String, name: String, on: String? = null, isNamesake: Boolean = false) = LiveSearchHit(
    LiveChannel(id = id, name = name, current = on?.let { program(it, -1.0, 2.0, on = id) }),
    isNamesake = isNamesake,
    matchup = matchup(name, isFeed = true) ?: on?.let(LiveEventName::notice)?.let { matchup(it, isFeed = true) },
    airs = on?.let { matchup(it) },
  )

  private fun note(id: String, channel: String, name: String) =
    show(id, channel, name).copy(matchup = LiveEventName.notice(name)?.let { matchup(it, isFeed = true) })

  private fun grouped(
    term: String,
    channels: List<LiveSearchHit> = emptyList(),
    airing: List<LiveSearchHit> = emptyList(),
    later: List<LiveSearchHit> = emptyList(),
  ): LiveSearchResults = LiveSearchResults(term = term, channels = channels, airing = airing, later = later).grouped(now, home = Locale.US)

  private fun ids(hits: List<LiveSearchHit>): List<List<String>> = hits.map { hit -> hit.channels.map { it.id } }

  @Test
  fun `a game is one row with its channels`() {
    val tnt = show("1", "US: TNT", "NBA: Rockets at Lakers")
    val found = grouped(
      "lakers",
      airing = listOf(
        tnt, show("2", "US: ESPN", "NBA: Suns at Clippers"), show("3", "UK: Sky Sports FHD", "NBA 26/27: Lakers v Rockets", -0.5, 2.5),
        show("4", "US: ESPN2 FHD", "NBA Basketball: Houston Rockets at Los Angeles Lakers"), show("5", "US: TBS", "Lakers Tonight"),
      ),
    )
    assertEquals(listOf<String?>("Rockets at Lakers", "Suns at Clippers", "Lakers Tonight"), found.airing.map { it.title })
    assertEquals(3, found.count)
    // the one from home with the best picture first.
    assertEquals(listOf("4", "1", "3"), ids(found.airing)[0])
    assertEquals("4", found.airing[0].channel.id)
    assertEquals(listOf("HOU", "LAL"), found.airing[0].channel.game?.sides?.map { it.team?.code })
    assertNull(found.airing[2].channel.game)
    assertEquals(grouped("lakers", airing = listOf(tnt)).airing[0].id, found.airing[0].id)
  }

  @Test
  fun `a favorite leads`() {
    val own = show("3", "UK: Sky Sports", "NBA: Rockets at Lakers").let { it.copy(channel = it.channel.copy(isFavorite = true)) }
    assertEquals(listOf(listOf("3", "1")), ids(grouped("lakers", airing = listOf(show("1", "US: TNT FHD", "NBA: Rockets at Lakers"), own)).airing))
  }

  @Test
  fun `a station comes before a feed and an empty feed`() {
    val slots = listOf(show("1", "TSN+ 10 :", "NBA: Rockets at Lakers"), show("2", "TSN+ 11 :", "NBA: Rockets at Lakers"))
    assertTrue(slots.all { it.channel.identity.startsWith("id:") })
    val found = grouped("lakers", channels = listOf(channel("4", "NBA 05: 10pm Rockets @ Lakers")), airing = slots + show("3", "US: ESPN", "NBA: Rockets at Lakers"))
    assertEquals(listOf(listOf("3", "4", "1", "2")), ids(found.airing))
  }

  /** "62 channels" would be 18 and 44 empty ones. */
  @Test
  fun `a game on every slot of a feed is not on them`() {
    val slots = (1..20).map { show("$it", "Sportsnet+ $it :", "NBA: Rockets at Lakers") }
    val others = listOf(show("30", "US: ESPN", "NBA: Rockets at Lakers"), show("31", "TSN+ 10 :", "NBA: Rockets at Lakers"))
    assertEquals(listOf(listOf("30", "31")), ids(grouped("lakers", airing = slots + others).airing))
    // with nothing else, some of them are better than none.
    assertEquals(listOf(listOf("1", "2", "3")), ids(grouped("lakers", airing = slots).airing))
  }

  /** 08:00 UTC is three at night in New York. */
  @Test
  fun `a feed's clock is turned into the viewer's time`() {
    val names = LiveEventName(now)
    fun away(name: String): Double? = names.start(name)?.let { (it.epochSecond - now.epochSecond) / 3600.0 }
    assertEquals(16.0, away("US (ESPN+ 096) | Texas Tech vs. Baylor Jan 15 7:00PM ET (2027-01-15 19:01:15)"))
    assertEquals(12.25, away("DAZN CA | Event 14: Aston Villa vs. Liverpool // UK Fri 15 Jan 8:15pm // ET Fri 15 Jan 3:15pm"))
    assertEquals(24.5, away("USA | NBA 03: Boston Celtics at Chicago Bulls | Sat 16th Jan 12:30AM PT"))
    assertEquals(16.5, away("US (ESPN+ 306) | Football: Baylor vs. Missouri (2027-01-15 19:30:00)"))
    assertEquals(16.5, away("(UK) (Dazn 035) | NCAA Football | Texas Bowl: Baylor vs. Missouri (2027-01-16 00:30:00)"))
    // it does not say of which country its clock is.
    assertNull(away("NCAAB01: 12:00 pm Toledo vs Michigan"))
    assertNull(away("(NBA 16) | Jazz vs Knicks (Knicks In_Arena) (2027-01-15 21:00:15)"))
    val row = grouped("baylor", channels = listOf(channel("1", "US (ESPN+ 096) | Texas Tech vs. Baylor Jan 15 7:00PM ET"))).channels[0]
    assertEquals(hours(16.0), row.channel.game?.start)
    // ten hours after it began, nobody plays any more.
    assertTrue(grouped("baylor", channels = listOf(channel("1", "US (ESPN+ 096) | Texas Tech vs. Baylor Jan 14 5:00PM ET"))).isEmpty)
    assertNull(names.days("End | Nets vs. Trail Blazers | all | 15-01-2027"))
  }

  /** One guide has the wrong time zone. */
  @Test
  fun `a game starts when most of its channels say`() {
    val guide = show("1", "NL: ESPN", "Texas Bowl : Baylor vs. Missouri", 17.5, 19.5)
    val feeds = listOf(channel("2", "US (ESPN+ 306) | Football: Baylor vs. Missouri (2027-01-15 19:30:00)"), channel("3", "(UK) (Dazn 035) | Baylor vs. Missouri (2027-01-16 00:30:00)"))
    fun program(later: LiveSearchHit, channels: List<LiveSearchHit>) = grouped("baylor", channels = channels, later = listOf(later)).later[0].program
    assertEquals(hours(16.5), program(guide, feeds)?.start)
    assertEquals(hours(18.5), program(guide, feeds)?.end)
    // one against one: the guide knows better than a feed's name.
    assertEquals(hours(17.5), program(guide, listOf(feeds[0], channel("4", "US (ESPN+ 306) | Football: Baylor vs. Missouri (2027-01-15 19:30:00)")))?.start)
    // the talk before the game is a part of it.
    assertEquals(hours(16.25), program(show("1", "US: ESPN", "Texas Bowl : Baylor vs. Missouri", 16.25, 20.0), feeds)?.start)
    // with no program they are still one row, although it is the next day in london.
    assertEquals(listOf(listOf("2", "3")), ids(grouped("baylor", channels = feeds).channels))
    // two feeds that do not agree: who comes early misses nothing.
    val match = listOf(channel("1", "US (Paramount 015) | Torino vs. Venezia (2027-01-15 09:50:05)"), channel("2", "(CA) (Dazn 038) | Serie A | Torino vs. Venezia (2027-01-15 09:00:00)"))
    assertEquals(listOf(hours(6.0)), grouped("torino", channels = match).channels.map { it.channel.game?.start })
  }

  @Test
  fun `a team's next game has a place under what is on`() {
    val shows = listOf("Magical Land of Oz", "Practical Magic", "Magic Mike").mapIndexed { at, name -> show("$at", "US: CH $at", name) }
    val game = show("9", "US: TNT", "NBA: Magic at Pacers", 20.0, 23.0)
    fun titles(term: String): List<String?> = grouped(term, airing = shows, later = listOf(game)).best(3).map { it.title }
    assertEquals(listOf<String?>("Practical Magic", "Magic Mike", "Magic at Pacers"), titles("magic"))
    assertEquals(listOf<String?>("Magical Land of Oz", "Practical Magic", "Magic Mike"), titles("oz"))
  }

  /** A replay at night starts before tomorrow's game. */
  @Test
  fun `the live game comes before a replay`() {
    val replay = show("1", "UK: Sky Sports", "NBA: Rockets v Lakers", 6.0, 8.0)
    val game = show("2", "US: ESPN", "NBA: Lakers at Pelicans ᴸᶦᵛᵉ", 21.0, 24.0)
    val again = show("3", "US: TNT", "NBA: Suns at Lakers", 3.0, 5.0)
    assertEquals(listOf<String?>("Lakers at Pelicans"), grouped("lakers", later = listOf(replay, game)).best(1).map { it.title })
    val found = grouped("lakers", airing = listOf(show("4", "US: ABC", "NBA: Suns at Lakers")), later = listOf(again, replay, game))
    assertEquals(listOf<String?>("Suns at Lakers", "Lakers at Pelicans", "Suns at Lakers"), found.best(3).map { it.title })
    // the list keeps the order of the clock.
    assertEquals(listOf<String?>("Rockets vs Lakers", "Lakers at Pelicans"), grouped("lakers", later = listOf(replay, game)).timetable.map { it.title })
    // a college plays two sports in a day.
    val day = listOf(show("1", "ACCN", "College Basketball: SMU at Wake Forest ᴸᶦᵛᵉ", 10.0, 12.0), show("2", "CBS", "College Football: SMU vs. UCLA ᴸᶦᵛᵉ", 11.0, 15.0))
    assertEquals(listOf("1", "2", "3"), grouped("smu", channels = listOf(channel("3", "SMU Network")), later = day).best(3).map { it.channel.id })
  }

  @Test
  fun `a team's whole name leaves out longer words`() {
    val game = show("9", "US: TNT", "NBA: Heat at Thunder ᴸᶦᵛᵉ", 21.0, 24.0)
    val others = listOf(channel("1", "24/7 HEATHCLIFF", isNamesake = true), channel("2", "In the Heat of the Night"))
    assertEquals(listOf("9", "2", "1"), grouped("heat", channels = others, later = listOf(game)).best(3).map { it.channel.id })
    // the viewer is not done: "heath" is no team.
    assertEquals(listOf("1", "2"), grouped("heath", channels = others).best(3).map { it.channel.id })
    // three radio channels are called that too.
    val radio = (1..3).map { channel("$it", "JAZZ DE VILLE $it", isNamesake = true) }
    assertEquals(listOf("1", "2", "4"), grouped("jazz", channels = radio, airing = listOf(show("4", "US: ESPN", "NBA: Knicks at Jazz"))).best(3).map { it.channel.id })
  }

  @Test
  fun `a search is a team`() {
    fun isTeam(term: String): Boolean = LiveQuery(term)!!.isTeam()
    for (term in listOf("heat", "Red Wings", "miami utah", "golden state", "man utd", "SMU", "76ers", "wake forest duke")) assertTrue(isTeam(term), term)
    for (term in listOf("new", "state", "red", "thunderc", "news", "real", "lakers tonight")) assertFalse(isTeam(term), term)
  }

  @Test
  fun `a name in the middle of a word waits`() {
    val found = grouped("hawks", channels = listOf(channel("1", "NFL 03: Seahawks at Panthers")), later = listOf(show("2", "US: TNT", "NBA: Bucks at Hawks", 20.0, 23.0)))
    assertEquals(listOf<String?>("Bucks at Hawks", "Seahawks at Panthers"), found.best(3).map { it.title })
    val jackets = grouped(
      "blue jackets",
      airing = listOf(show("1", "US: ESPN", "Georgia Tech Yellow Jackets v Duke Blue Devils (2027-01-15 19:30:00)")),
      later = listOf(show("2", "US: TNT", "NHL: Capitals at Blue Jackets", 20.0, 23.0)),
    )
    assertEquals(listOf<String?>("Capitals at Blue Jackets", "Georgia Tech vs Duke"), jackets.best(3).map { it.title })
  }

  @Test
  fun `a feed is called what is not the game`() {
    fun name(name: String): String = LiveChannel(id = "1", name = name).feedName
    assertEquals("NHL 05", name("NHL 05: 10pm Maple Leafs @ Kings"))
    assertEquals("USA | NBA 02", name("USA | NBA 02: Washington Wizards at Toronto Raptors | Wed 30th Dec 7:30PM ET"))
    assertEquals("ES: SOCCER PPV 8", name("Next | Raptors vs. Wizards | all | 31-12-2026 | 00:27 (GMT) | 8K EXCLUSIVE | ES: SOCCER PPV 8"))
    assertEquals("(NBA 05)", name("(NBA 05) | Raptors vs Wizards (Raptors In_Arena) (2026-12-30 19:30:00)"))
    assertEquals("CA (TSN+ 029)", name("CA (TSN+ 029) | NCAA Men`s Basketball: Kansas State vs Baylor (2027-01-02 12:00:00)"))
    assertEquals("(UK) (Dazn 035)", name("(UK) (Dazn 035) | NCAA Football | Texas Bowl: Baylor vs. Missouri (2027-01-01 00:30:00)"))
    assertEquals("US | ESPN+ 05", name("US | ESPN+ 05 | Lakers vs Rockets"))
    assertEquals("TSN+ 10", name("TSN+ 10 :"))
    assertEquals("US: ESPN", name("US: ESPN"))
    assertEquals("Raptors vs Wizards", name("Raptors vs Wizards"))
  }

  @Test
  fun `a feed for a game goes with it`() {
    val found = grouped(
      "lakers",
      channels = listOf(
        channel("1", "NBA 05: 10pm Rockets @ Lakers"), channel("2", "US (ESPN+ 009) | Rockets vs. Lakers (2027-01-15 01:00:00)"),
        channel("3", "US (ESPN+ 010) | Rockets vs. Lakers (2027-01-18 22:00:00)"), channel("4", "NBA 07: 7pm Suns @ Lakers"),
        channel("5", "NBA 08: 7pm Lakers vs Suns"), channel("6", "Sportsnet - Lakers", on = "NBA: Rockets at Lakers"),
        channel("7", "NBA: LOS ANGELES LAKERS", on = "No Game Today"),
      ),
      airing = listOf(show("8", "US: TNT", "NBA: Rockets at Lakers")),
    )
    // a feed that has no program is after the ones that have.
    assertEquals(listOf(listOf("8", "6", "1", "2")), ids(found.airing))
    assertEquals(listOf("Rockets vs Lakers", "Suns at Lakers", null), found.channels.map { it.title })
    assertNotNull(found.channels[0].channel.game?.day)
    assertNull(found.channels[0].channel.game?.clock)
    assertEquals(listOf("4", "5"), ids(found.channels)[1])
    assertEquals("7pm", found.channels[1].channel.game?.clock)
    // every row can be in one list.
    assertEquals(4, (found.channels + found.airing).map { it.id }.toSet().size)
  }

  @Test
  fun `a note about a later game is not on now`() {
    assertEquals("Rockets @ Lakers on 2027-01-15 at 10:00PM EST", LiveEventName.notice("Next Game: Rockets @ Lakers on 2027-01-15 at 10:00PM EST"))
    assertTrue(LiveEventName.notice("Next EVENT: Serie A - Cagliari vs. Genoa")!!.startsWith("Serie A"))
    assertNotNull(LiveEventName.notice("Upcoming - MLB Network Strike Zone"))
    assertTrue(listOf("Next of Kin", "Upcoming Superstars", "NBA: Rockets at Lakers", "Up").all { LiveEventName.notice(it) == null })

    val found = grouped(
      "lakers",
      airing = listOf(
        note("2", "NBA 01", "Next Game: Houston Rockets @ Los Angeles Lakers on 2027-01-15 at 10:00PM EST"),
        note("3", "NBA 02", "Upcoming (Los Angeles Lakers v Houston Rockets (2027-01-15 22:00:00) | 2027-01-15 10:00:00 PM)"),
        note("4", "NBA 03", "Next Game: Los Angeles Lakers @ Phoenix Suns on 2027-01-18 at 08:00PM EST"),
        note("5", "NHL 01", "Next Game: NHL Hockey on 2027-01-15 at 08:00PM EST"),
      ),
      later = listOf(show("1", "US: TNT", "NBA: Rockets at Lakers", 18.0, 21.0)),
    )
    assertTrue(found.airing.isEmpty())
    assertEquals(listOf(listOf("1", "2", "3")), ids(found.later))
    // the note is not the program of the game.
    assertTrue(found.later[0].channels.all { it.current == null })
    assertEquals(listOf("Lakers at Suns", null), found.channels.map { it.title })
    assertEquals(listOf(false, true), found.channels.map { it.isIdle })
    assertNotNull(found.channels[0].channel.game?.day)

    // the channel that the viewer named says when it has something.
    val named = grouped("lakers tv", channels = listOf(channel("1", "Lakers TV", on = "Next Game: Rockets @ Lakers on 2027-01-15 at 10:00PM EST", isNamesake = true)))
    assertEquals(listOf(null, "Rockets at Lakers"), named.channels.map { it.title })
    assertTrue(named.channels[0].isIdle)
  }

  @Test
  fun `the text that knows the teams names the game`() {
    val found = grouped("lakers", channels = listOf(channel("1", "PPV 3: Houston vs Lakers (2027-01-15 22:00:00)"), channel("2", "NBA 05: Rockets @ Lakers (2027-01-15 22:00:00)")))
    assertEquals(1, found.channels.size)
    assertEquals(listOf("HOU", "LAL"), found.channels[0].channel.game?.sides?.map { it.team?.code })
  }

  @Test
  fun `a feed's clock is of any country`() {
    val dates = LiveEventName(now)
    // the game starts at 02:00 utc on the 16th, which is the evening of the 15th in america.
    val start = hours(18.0)
    assertTrue(dates.isNear("ESPN+ 009 | Rockets vs. Lakers (2027-01-15 21:00:00)", start))
    assertTrue(dates.isNear("ESPN+ 009 | Rockets vs. Lakers (2027-01-16 03:00:00)", start))
    assertTrue(dates.isNear("Rockets v Lakers | Fri 15th Jan 9:00PM", start) && dates.isNear("NBA 05: 10pm Rockets @ Lakers", start))
    assertFalse(dates.isNear("ESPN+ 009 | Rockets vs. Lakers (2027-01-16 21:00:00)", start))
    assertFalse(dates.isNear("ESPN+ 009 | Rockets vs. Lakers (2027-01-14 21:00:00)", start))
  }

  @Test
  fun `a channel that fits shows its game`() {
    // the viewer looks for the team, so the game is the answer.
    val team = grouped("lakers", channels = listOf(channel("1", "Sportsnet - Lakers", on = "NBA: Rockets at Lakers")))
    assertEquals(listOf<String?>("Rockets at Lakers"), team.airing.map { it.title })
    assertTrue(team.channels.isEmpty())
    // and here for the channel.
    val named = grouped("tnt", channels = listOf(channel("1", "US: TNT", on = "NBA: Rockets at Lakers", isNamesake = true)))
    assertEquals(listOf<String?>(null), named.channels.map { it.title })
    assertTrue(named.airing.isEmpty())
    // the channel is about another game now.
    assertEquals(listOf("1"), grouped("lakers", channels = listOf(channel("1", "Sportsnet - Lakers", on = "NBA: Suns at Clippers"))).channels.map { it.channel.id })
  }

  @Test
  fun `each time is a row of its own`() {
    val found = grouped(
      "lakers",
      airing = listOf(show("1", "TNT", "NBA: Rockets at Lakers")),
      later = listOf(
        show("2", "ESPN", "NBA: Rockets at Lakers", 1.0, 3.0), show("3", "TBS", "NBA: Rockets at Lakers", 1.0, 3.0),
        show("4", "TBS", "NBA: Rockets at Lakers", 9.0, 11.0),
      ),
    )
    assertEquals(listOf(listOf("1")), ids(found.airing))
    assertEquals(listOf(listOf("2", "3"), listOf("4")), ids(found.later))
    assertEquals(3, (found.airing + found.later).map { it.id }.toSet().size)
  }

  @Test
  fun `a game from a description is no mention`() {
    val found = grouped(
      "lakers",
      airing = listOf(
        show("1", "TNT", "A Film", isMention = true),
        show("2", "ESPN", "NBA Basketball", isMention = true, about = "Houston Rockets at Los Angeles Lakers. From Crypto.com Arena."),
      ),
    )
    assertEquals(listOf<String?>("Rockets vs Lakers", "A Film"), found.airing.map { it.title })
    assertEquals(listOf(false, true), found.airing.map { it.isMention })
    assertTrue(found.isOnNow)
  }

  @Test
  fun `a game is what is on in its middle`() {
    val game = assertNotNull(grouped("lakers", airing = listOf(show("1", "TNT", "NBA: Rockets at Lakers", -1.0, 2.0))).airing[0].channel.game)
    assertTrue(game.isShown(program("NBA Basketball", -0.5, 1.5, on = "2")))
    assertFalse(game.isShown(program("Postgame", 2.0, 3.0, on = "1")) || game.isShown(program("Pregame", -2.0, -0.5, on = "2")))
    // a channel that gives the game less time, and one that cuts it into parts.
    assertTrue(game.isShown(program("NBA Basketball: Lakers vs Rockets", -1.0, 0.4, on = "2")) && game.isShown(program("NBA: Rockets at Lakers", 1.0, 2.0, on = "3")))
    assertFalse(game.isShown(program("Next Game: Rockets @ Lakers", -2.0, 0.0, on = "2")) || game.isShown(program("NBA: Suns at Clippers", 1.0, 2.0, on = "2")))
    // a feed is for its game only.
    val feed = assertNotNull(grouped("lakers", channels = listOf(channel("1", "NBA 05: 10pm Rockets @ Lakers"))).channels[0].channel.game)
    assertTrue(feed.isShown(program("NBA", 0.0, 1.0, on = "1")))
  }
}

class MatchupTileTests {
  private fun rgb(color: Int): LogoTile.RGB = MatchupTile.rgb(color)

  private fun tile(one: String, other: String, sport: LiveSport): MatchupTile =
    assertNotNull(MatchupTile(assertNotNull(SportsTeams.shared.team(one, sport)), assertNotNull(SportsTeams.shared.team(other, sport))))

  @Test
  fun `each side has its team's color`() {
    val game = tile("Rockets", "Lakers", LiveSport.basketball)
    assertEquals("HOU" to "LAL", game.leading.code to game.trailing.code)
    assertEquals(rgb(0xCE1141) to rgb(0x552583), game.leading.ground to game.trailing.ground)
    // the second color is the edge. a gray one is darker than a white crest.
    assertTrue(LogoColor.of(game.leading.trim.packed).lightness < 0.75 && LogoColor.of(game.trailing.trim.packed).lightness > 0.8)
    // yellow keeps its color and has black letters.
    val yellow = tile("Borussia Dortmund", "Real Madrid", LiveSport.soccer)
    assertEquals(LogoTile.black to LogoTile.white, yellow.leading.ink to yellow.trailing.ink)
  }

  @Test
  fun `the colors flow around each other`() {
    val game = tile("Rockets", "Lakers", LiveSport.basketball)
    val (dark, light) = listOf(true, false).map { MatchupGround(game, MatchupGround.Shape.Tile, isDark = it) }
    for (ground in listOf(dark, light)) {
      assertEquals(Triple(160, 90, 160 * 90), Triple(ground.width, ground.height, ground.pixels.size))
      assertTrue(ground.pixels.all { it ushr 24 == 255 })
      // each side keeps its team's hue where its crest is, and has the second color at its rim.
      for ((half, crest, rim) in listOf(Triple(game.leading, 0.255, 0.1 to 0.97), Triple(game.trailing, 0.745, 0.9 to 0.03))) {
        assertTrue(LogoColor.turn(LogoColor.of(ground.color(crest, 0.5).packed).hue, LogoColor.of(half.ground.packed).hue) < 6)
        assertTrue(ground.color(rim.first, rim.second).distance(half.trim) < 0.08)
      }
    }
    // on a white page nothing is dark.
    assertTrue(LogoColor.of(dark.color(0.95, 0.95).packed).lightness < 0.4 && LogoColor.of(light.color(0.95, 0.95).packed).lightness > 0.5)
  }

  @Test
  fun `the colors end in the sheet`() {
    val ground = MatchupGround(tile("Rockets", "Lakers", LiveSport.basketball), MatchupGround.Shape.Sheet, isDark = false)
    fun alpha(down: Double) = ground.pixels[(down * ground.height).toInt() * ground.width] ushr 24
    assertTrue(alpha(0.0) < 80 && alpha(0.4) == 255 && alpha(0.6) == 255 && alpha(0.95) == 0)
    // both apps have the same grain.
    assertEquals(-0.334386, MatchupGround.grain(3, 7), 0.00001)
    assertEquals(0.403143, MatchupGround.grain(400, 250), 0.00001)
  }

  @Test
  fun `two teams in red do not look like one`() {
    val game = tile("Rockets", "Bulls", LiveSport.basketball)
    assertNotEquals(rgb(0xCE1141), game.leading.ground)
    assertEquals(rgb(0xCE1141), game.trailing.ground)
  }

  @Test
  fun `a side that no list has leaves the logo`() {
    val known = assertNotNull(matchup("Premier League: Spurs v Brighton"))
    val half = assertNotNull(matchup("Copa del Rey: Real Ávila v Real Madrid"))
    assertNotNull(MatchupTile(LiveGame(known, channels = emptyList())))
    assertNull(MatchupTile(LiveGame(half, channels = emptyList())))
  }

  @Test
  fun `a crest in the color of its ground gets a line`() {
    // a square in the middle of a clear picture, with a rim of its own when that has a color.
    fun crest(fill: Int, rim: Int = fill): MatchupCrest {
      val pixels = IntArray(100 * 100)
      for (y in 30 until 70) {
        for (x in 20 until 80) pixels[y * 100 + x] = (if (x < 26 || x >= 74 || y < 36 || y >= 64) rim else fill) or (0xFF shl 24)
      }
      return assertNotNull(MatchupCrest.read(pixels, 100, 100))
    }
    val red = rgb(0xCE1141)
    val plain = crest(0xC8102E)
    assertEquals(listOf(0.2, 0.3, 0.6, 0.4), listOf(plain.left, plain.top, plain.width, plain.height))
    // a blue that is as dark hides it too. a yellow does not.
    assertTrue(plain.needsLine(red) && plain.needsLine(rgb(0x1D428A)) && !plain.needsLine(rgb(0xFDE100)))
    assertTrue(MatchupCrest.isLight(rgb(0xFDE100)) && !MatchupCrest.isLight(red))
    assertFalse(crest(0xC8102E, rim = 0xFFFFFF).needsLine(red))
    assertNull(MatchupCrest.read(IntArray(100), 10, 10))
  }

  /** Every two teams of a league have letters that read, sides that differ, and a crest to look for. */
  @Test
  fun `every tile reads`() {
    assertTrue(teamRows().all { it.size == 7 && it[6].startsWith("https://") })
    for (league in teamRows().groupBy { it[0] }.values) {
      val teams = league.map { row ->
        SportsTeam(row[0] + row[1], row[0], row[1], row[2], row[3], row[4].split(' ').map { it.toInt(16) }, sport = null)
      }
      for ((at, one) in teams.withIndex()) {
        for ((next, other) in teams.drop(at + 1).withIndex()) {
          val game = assertNotNull(MatchupTile(one, other))
          if (next == 0) {
            // white letters on the lighter colors of a white page.
            val ground = MatchupGround(game, MatchupGround.Shape.Tile, isDark = false)
            for ((half, place) in listOf(game.leading to 0.255, game.trailing to 0.745)) {
              val white = LogoColor.whiteContrast(ground.color(place, 0.5).packed)
              assertTrue(if (half.ink == LogoTile.white) white > 2.5 else 18 / white > 4.5, "${one.id} ${other.id} ${half.code} $white")
            }
          }
          assertTrue(game.leading.ground.distance(game.trailing.ground) > 0.09, "${one.id} ${other.id}")
          for (half in listOf(game.leading, game.trailing)) {
            val white = LogoColor.whiteContrast(half.ground.packed)
            assertTrue(if (half.ink == LogoTile.white) white > 2.95 else 18 / white > 4.5, half.code)
          }
        }
      }
    }
  }
}
