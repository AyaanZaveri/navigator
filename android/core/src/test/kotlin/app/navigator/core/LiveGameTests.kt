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
    assertEquals("Pistons at Lakers", title("NBA Basketball: Detroit Pistons at Los Angeles Lakers"))
    assertEquals("Flames at Predators", title("NHL Hockey : Calgary Flames at Nashville Predators ᴸᶦᵛᵉ"))
    assertEquals("Barcelona vs Valencia", title("LaLiga 26/27 : FC Barcelona - Valencia"))
    assertEquals("Nottingham Forest vs Sunderland", title("PL: Nott'm Forest v Sund'land"))
    assertEquals("Colts at Browns", title("NFL : Week 11: Colts @ Browns"))
    assertEquals("Real Madrid vs Getafe", title("Nogomet - Španjolska liga: Real Madrid - Getafe"))
    assertEquals("Juventus vs Liverpool", title("Futebol - Liga dos Campeões: Final - Juventus x Liverpool"))
    assertEquals("Memphis vs Minnesota", title("CFP Quarterfinal at the Harvest Bowl : Memphis vs. Minnesota"))
    // the sides that no list has keep their names.
    assertEquals("Río Norte vs San Julián", title("Fútbol Andino Primera División : Río Norte vs. San Julián"))
    assertEquals("R. Delvaro vs T. Ostrand", title("ATP Tour: R. Delvaro v T. Ostrand"))
    assertEquals("Marco Dell vs Anton Ruzic", title("Pay Per View 1 Boxing Marco Dell Vs Anton Ruzic UnderCard"))
  }

  @Test
  fun `a tournament can name the sport`() {
    for (name in listOf("Big Bash League", "BBL", "WBBL", "T20I", "ICC")) {
      val game = matchup("$name: Norwood v Truro")
      assertEquals(LiveSport.cricket, game?.sport, name)
      assertEquals(name == "WBBL", game?.isWomen)
    }
    for (name in listOf("Wimbledon", "Davis Cup", "ATP Tour", "WTA")) {
      val game = matchup("$name: R. Delvaro v T. Ostrand")
      assertEquals(LiveSport.tennis, game?.sport, name)
      assertEquals("R. Delvaro vs T. Ostrand", game?.title)
    }
    val cup = matchup("United Cup R. Delvaro v T. Ostrand Group A")
    assertEquals(LiveSport.tennis, cup?.sport)
    assertEquals("R. Delvaro vs T. Ostrand", cup?.title)
    assertEquals(LiveSport.tableTennis, matchup("Table Tennis: R. Delvaro v T. Ostrand")?.sport)
    assertEquals(LiveSport.basketball, matchup("BBL Basketball: Norwood v Truro")?.sport)
  }

  @Test
  fun `a court is not a player`() {
    val session = "Live Wimbledon: Centre Court - Day One"
    assertNull(title(session))
    assertEquals(LiveSport.tennis, LiveMatchup.broadcastSport(session, year = 2027))
    assertEquals(LiveSport.cricket, LiveMatchup.broadcastSport("Live Big Bash League", year = 2027))
    assertEquals(LiveSport.tableTennis, LiveMatchup.broadcastSport("Table Tennis", year = 2027))
    for (name in listOf("Live Big Bash", "Wimbledon Hls", "ICC 2011")) {
      assertNull(LiveMatchup.broadcastSport(name, year = 2027), name)
    }
  }

  @Test
  fun `a guide in french has the city last`() {
    assertEquals("Kings vs Spurs", title("Basketball NBA : Kings de Sacramento c. Spurs de San Antonio"))
    assertEquals("Ducks vs Avalanche", title("Hockey LNH : Ducks d'Anaheim c. Avalanche du Colorado"))
  }

  @Test
  fun `a feed has one game in its name`() {
    assertEquals("Red Wings at Kings", title("NHL 11: 10pm Red Wings @ Kings", isFeed = true))
    assertEquals("Akron vs Drake", title("US (VORN+ 017) | Akron vs. Drake (2027-01-15 12:00:25)", isFeed = true))
    assertEquals("Truro vs Exeter", title("Rugby 4: Truro  vs Exeter  7:45pm", isFeed = true))
    assertEquals("Memphis vs Minnesota", title("NCAAF06: 7:30PM  7 Memphis vs. 2 Minnesota", isFeed = true))
    assertEquals("Oregon State at Purdue", title("OVAL ONE 14: College Basketball - Oregon State at Purdue (Oval Ten Network) @ 30 Dec 08:00 PM ET", isFeed = true))
    assertEquals("Norrvik HC vs Lumi Oulanka", title("CA (MAPLE+ 003) | 2027 Alpine Cup: Semifinal _ Norrvik HC vs. Lumi Oulanka (2027-01-15 09:00:00)", isFeed = true))
    assertEquals("Texas A&M-Corpus Christi vs Houston Christian", title("US (VORN+ 233) | Texas A&M_CC vs. Hou Christian Dec 28 6:30PM ET", isFeed = true))
    assertEquals("10pm", matchup("NHL 11: 10pm Red Wings @ Kings", isFeed = true)?.clock)
    assertEquals("7:45pm", matchup("Rugby 4: Truro vs Exeter 7:45 pm", isFeed = true)?.clock)
    assertNull(matchup("Akron vs. Drake (2027-01-15 12:00:25)", isFeed = true)?.clock)
    assertNull(title("End | Hawks vs. Magic | 15-01-2027", isFeed = true))
    // two feeds that are no game, and a slot without one.
    assertNull(title("RIA USA 03: Women: Hillcrest Cup | Norwood @ 30 Dec 12:27 PM ET", isFeed = true))
    assertNull(title("Tennis 09: TBD vs TBD - Dic 17 - 11:30 am", isFeed = true))
  }

  @Test
  fun `a title that only looks like a game is none`() {
    for (text in listOf(
      "Notes at Nine", "Harold Finch Lawyer At Large", "Night at the Lighthouse", "Keller vs. Keller", "Starling v Magpie: Dawn of Feathers",
      "Oval Sports - Premier League", "Mara's Harbour - Pilot", "NL| V HARBOR", "NBA Tonight", "The Valley At War",
      "Rule & Reason: Special Cases Unit",
    )) assertNull(title(text), text)
  }

  @Test
  fun `a game that is over is none`() {
    assertNull(title("Premier League : PL: Brentford v Everton Hls"))
    assertNull(title("NBA Classics: Nets v Lakers"))
    assertNull(title("LaLiga 20/21: Getafe v Barcelona"))
    assertNull(title("UEFA Champions League: Final 2009: Manchester United v Liverpool"))
    assertNull(title("Next Game: Brooklyn Nets @ Miami Heat on 2027-01-15 at 08:00PM EST"))
    // a name with its year in it, and a time that looks like one.
    assertEquals("Como vs Torino", title("Serie A: Como 1907 - Torino"))
    assertEquals("Brentford vs Everton", title("Premier League: Brentford vs. Everton 20:14"))
  }

  @Test
  fun `a description names the teams`() {
    assertEquals("Predators vs Flames", titleAbout("Live NHL Ice Hockey", "Nashville Predators v Calgary Flames (Face-off 12.30am). Coverage from Bridge Hall."))
    assertEquals("Nuggets vs Pacers", titleAbout("NBA", "Samenvatting van Denver Nuggets - Indiana Pacers, gespeeld in de NBA."))
    assertEquals("Brentford vs Everton", titleAbout("Premier League", "Brentford play host to Everton at the River Stand. Chelsea are next."))
    // a show about them, an old final, and two teams that share a last name with others.
    assertNull(titleAbout("Around the NBA", "The Lakers and the Celtics, by the numbers."))
    assertNull(titleAbout("UEFA Champions League", "De finale van 28 mei 2011 tussen FC Barcelona en Everton."))
    assertNull(titleAbout("Northern Ice Hockey League", "Harbour Stars host Dale Flyers."))
    assertNull(titleAbout("Bundesliga", "Aus der Nordlicht-Arena, Bremerhaven, Deutschland."))
  }

  @Test
  fun `a team is the one of its sport`() {
    fun teams(text: String): List<String?> = matchup(text, isFeed = true).let { listOf(it?.first?.team?.id, it?.second?.team?.id) }
    assertEquals(listOf("NBA NYK", "NBA POR"), teams("NBA liga: New York - Portland"))
    assertEquals(listOf("NHL LAK", "NHL VAN"), teams("NHL: Los Angeles at Vancouver"))
    assertEquals(listOf("EPL TOT", "EPL SUN"), teams("Premier League: Spurs v Sunderland"))
    assertEquals(listOf("NHL LAK", "NHL BUF"), teams("NHL: LA vs. BUF"))
    assertEquals(listOf("INT ENG", "INT PAK"), teams("Int CRI (W) '26: ENG v PAK 2nd T20"))
    // "SOCCER PPV 4" is a provider's channel, and it can have any sport.
    assertEquals(listOf("NBA GSW", "NBA DET"), teams("Next | Warriors vs. Pistons | all | 15-01-2027 | 03:41 (GMT) | 8K SPECIAL | ES: SOCCER PPV 4"))
    assertEquals(listOf("EPL BRE", "EPL EVE"), teams("Next | Brentford vs. Everton | all | 15-01-2027 | 20:14 (GMT) | 8K SPECIAL | ES: SOCCER PPV 4"))
    assertEquals(listOf<String?>(null, null), teams("NRL 07: Sharks vs. Raiders"))
    // a cricket team and a club of rugby with the name of a known team.
    assertEquals(listOf<String?>("BBL SYT", "BBL HBH"), teams("BBL : Thunder v Hurricanes"))
    assertEquals(listOf<String?>(null, null), teams("NRL : R9 Cowboys v Titans"))
    assertEquals(listOf<String?>(null, null), teams("Euroleague: Partizan - Barcelona"))
  }

  @Test
  fun `a college is not the team of its city`() {
    fun teams(text: String, isFeed: Boolean = false): List<String?> = matchup(text, isFeed).let { listOf(it?.first?.team?.id, it?.second?.team?.id) }
    val none = listOf<String?>(null, null)
    assertEquals(listOf("NCAA ECU", "NCAA TEM"), teams("NCAA Men's Basketball: East Carolina vs. Temple"))
    assertEquals(listOf("NCAA MINN", "NCAA IU"), teams("US (VORN+ 271) | Minnesota vs. Indiana Dec 28 5:30PM ET", isFeed = true))
    assertEquals(listOf("NBA MIN", "NBA IND"), teams("NBA: Minnesota at Indiana"))
    assertEquals(listOf("NFL HOU", "NFL DEN"), teams("NFL Football: Houston at Denver"))
    // three guides and a feed with one game, and none of them names the sport in the same way.
    for (text in listOf(
      "Memphis vs. Minnesota", "Memphis Tigers v Minnesota Golden Gophers (2027-01-15 19:30:00)", "CFP Quarterfinal at the Harvest Bowl : Memphis vs. Minnesota",
      "College Football Playoff Bowl : Memphis vs. Minnesota (Quarterfinal #1) ᴸᶦᵛᵉ",
    )) assertEquals(listOf("NCAA MEM", "NCAA MINN"), teams(text), text)
    assertEquals(listOf("NCAA CLEM", "NCAA AUB"), teams("OVAL UK | Event 6: Harvest bowl clemson vs. Auburn // UK Wed 30 Dec 5:45pm", isFeed = true))
    assertEquals(listOf("NCAA M-OH", "NCAA KENT"), teams("NCAA Men`s Basketball: Miami (OH) vs. Kent St."))
    assertEquals(listOf("NCAA KU", "NCAA TCU"), teams("VORN+ 166: NCAA Men`s Basketball: KU vs. TCU  UNLV vs. ORE (KU vs. TCU )", isFeed = true))
    // the codes are only for a text that says college, and the names are no fighters.
    assertEquals(none, teams("KU vs. TCU"))
    assertEquals(none, teams("UFC: Temple vs. Marshall"))
    assertEquals(none, teams("Georgia - Florida"))
    assertEquals("SMU vs Iowa State", titleAbout("College Football", "The SMU Mustangs host the Iowa State Cyclones in Dallas, Texas."))
    // "NCAA" is a sport's word too, in each form that guides have.
    for (name in listOf("NCAA Football", "NCAAF", "NCAA College Football")) {
      assertEquals("Arkansas vs Florida", titleAbout(name, "Samenvatting van Arkansas Razorbacks - Florida Gators, gespeeld in de Harvest Bowl."), name)
    }
    assertNull(titleAbout("College Football Live", "The Florida Gators and the Arkansas Razorbacks, by the numbers."))
    assertNull(title("Memphis vs. Minnesota College Football Playoff In-Game Live Gameday"))
  }

  @Test
  fun `college hockey uses the school crests`() {
    val game = assertNotNull(matchup("College Hockey: Bemidji St. vs Boston College"))
    val schools = assertNotNull(matchup("Bemidji St vs Boston College"))
    assertEquals(game.key, schools.key)
    assertNull(schools.sport)
    assertEquals(LiveSport.hockey, game.sport)
    assertEquals("Bemidji State vs Boston College", game.title)
    assertEquals("132.png", game.first.team?.icon?.substringAfterLast('/'))
    assertEquals("103.png", game.second.team?.icon?.substringAfterLast('/'))
    assertEquals(game.key, matchup("NCAAH: BC v BST")?.key)
    assertTrue(matchup("NCAA Women's Ice Hockey: St. Cloud St vs Minnesota Duluth")?.hasTeams == true)
  }

  @Test
  fun `the G League keeps its own teams`() {
    val game = assertNotNull(matchup("Osceola Magic at Westchester Knicks"))
    assertEquals(LiveSport.basketball, game.sport)
    assertEquals("Osceola Magic at Westchester Knicks", game.title)
    assertEquals("osc.png", game.first.team?.icon?.substringAfterLast('/'))
    assertEquals("wes.png", game.second.team?.icon?.substringAfterLast('/'))
    for (text in listOf("NBA G League: Magic at Knicks", "G-League: OSC vs WES", "G League: Osceola at Westchester")) {
      assertEquals(game.key, matchup(text)?.key, text)
    }
    assertEquals("NBA NYK-NBA ORL", matchup("NBA: Magic at Knicks")?.key)
    assertEquals("GLEAGUE CPS-GLEAGUE MNE", matchup("College Park Skyhawks vs Maine Celtics")?.key)
  }

  @Test
  fun `the United Cup uses country flags`() {
    val game = assertNotNull(matchup("United Cup: Kroatien gegen Kasachstan"))
    assertEquals(LiveSport.tennis, game.sport)
    assertEquals("INT CRO", game.first.team?.id)
    assertEquals("kaz.png", game.second.team?.icon?.substringAfterLast('/'))
    assertEquals(game.key, matchup("United Cup: Croatia vs Kazakhstan")?.key)
  }

  @Test
  fun `two texts about one game are the same`() {
    fun game(text: String): LiveMatchup = assertNotNull(matchup(text, isFeed = true), text)
    val guide = game("NBA Basketball: Detroit Pistons at Los Angeles Lakers")
    assertTrue(guide.isSame(game("NBA 26/27 : Lakers v Pistons")))
    assertTrue(guide.isSame(game("Košarka - NBA liga: LA Lakers - Detroit")))
    assertFalse(guide.isSame(game("NBA: Suns at Lakers")))
    // no list has these, so their words tell.
    assertTrue(game("Fútbol: Norte Juniors vs. Colegiales San Blas").isSame(game("Liga: Colegiales - Norte")))
    // the women of a club, and two sports of a city.
    val men = game("Premier League: Chelsea v Everton")
    val women = game("Women's Super League Football: Chelsea v Everton")
    assertFalse(men.isSame(women))
    assertEquals("Chelsea vs Everton" to "Chelsea vs Everton (W)", men.title to women.title)
    assertFalse(game("College Basketball: Duke at Syracuse").isSame(game("College Football: Duke at Syracuse")))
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
    val zum = show("1", "US: ZUM", "NBA: Pistons at Lakers")
    val found = grouped(
      "lakers",
      airing = listOf(
        zum, show("2", "US: VORN", "NBA: Suns at Clippers"), show("3", "UK: Oval Sports FHD", "NBA 26/27 : Lakers v Pistons", -0.5, 2.5),
        show("4", "US: VORN2 FHD", "NBA Basketball: Detroit Pistons at Los Angeles Lakers"), show("5", "US: OKO", "Lakers Tonight"),
      ),
    )
    assertEquals(listOf<String?>("Pistons at Lakers", "Suns at Clippers", "Lakers Tonight"), found.airing.map { it.title })
    assertEquals(3, found.count)
    // the one from home with the best picture first.
    assertEquals(listOf("4", "1", "3"), ids(found.airing)[0])
    assertEquals("4", found.airing[0].channel.id)
    assertEquals(listOf("DET", "LAL"), found.airing[0].channel.game?.sides?.map { it.team?.code })
    assertNull(found.airing[2].channel.game)
    assertEquals(grouped("lakers", airing = listOf(zum)).airing[0].id, found.airing[0].id)
  }

  /** A guide has "Florida vs Arkansas" as the name, and the viewer types what the team is called. */
  @Test
  fun `a team's whole name finds its game`() {
    val game = show("1", "US: VORN U", "College Basketball: Florida vs Arkansas", 5.0, 7.0, isMention = true)
    val other = show("2", "US: Meadow", "Tidewater", 20.0, 21.0, isMention = true)
    val found = grouped("florida gators", later = listOf(other, game))
    assertTrue(found.hasNames)
    assertEquals(listOf<String?>("Florida vs Arkansas"), found.best(4, now).map { it.title })
    // a description that names a team is no answer when the game is another one.
    assertFalse(grouped("miami hurricanes", later = listOf(game)).hasNames)
  }

  @Test
  fun `a favorite leads`() {
    val own = show("3", "UK: Oval Sports", "NBA: Pistons at Lakers").let { it.copy(channel = it.channel.copy(isFavorite = true)) }
    assertEquals(listOf(listOf("3", "1")), ids(grouped("lakers", airing = listOf(show("1", "US: ZUM FHD", "NBA: Pistons at Lakers"), own)).airing))
  }

  @Test
  fun `a station comes before a feed and an empty feed`() {
    val slots = listOf(show("1", "MAPLE+ 10 :", "NBA: Pistons at Lakers"), show("2", "MAPLE+ 11 :", "NBA: Pistons at Lakers"))
    assertTrue(slots.all { it.channel.identity.startsWith("id:") })
    val found = grouped("lakers", channels = listOf(channel("4", "NBA 13: 10pm Pistons @ Lakers")), airing = slots + show("3", "US: VORN", "NBA: Pistons at Lakers"))
    assertEquals(listOf(listOf("3", "4", "1", "2")), ids(found.airing))
  }

  /** "62 channels" would be 18 and 44 empty ones. */
  @Test
  fun `a game on every slot of a feed is not on them`() {
    val slots = (1..20).map { show("$it", "NordNet+ $it :", "NBA: Pistons at Lakers") }
    val others = listOf(show("30", "US: VORN", "NBA: Pistons at Lakers"), show("31", "MAPLE+ 10 :", "NBA: Pistons at Lakers"))
    assertEquals(listOf(listOf("30", "31")), ids(grouped("lakers", airing = slots + others).airing))
    // with nothing else, some of them are better than none.
    assertEquals(listOf(listOf("1", "2", "3")), ids(grouped("lakers", airing = slots).airing))
  }

  /** 08:00 UTC is three at night in New York. */
  @Test
  fun `a feed's clock is turned into the viewer's time`() {
    val names = LiveEventName(now)
    fun away(name: String): Double? = names.start(name)?.let { (it.epochSecond - now.epochSecond) / 3600.0 }
    assertEquals(16.0, away("US (VORN+ 142) | West Virginia vs. Vanderbilt Jan 15 7:00PM ET (2027-01-15 19:02:20)"))
    assertEquals(12.25, away("OVAL CA | Event 22: Aston Villa vs. Newcastle // UK Fri 15 Jan 8:15pm // ET Fri 15 Jan 3:15pm"))
    assertEquals(24.5, away("USA | NBA 06: Brooklyn Nets at Miami Heat | Sat 16th Jan 12:30AM PT"))
    assertEquals(16.5, away("US (VORN+ 288) | Football: Vanderbilt vs. Tulane (2027-01-15 19:30:00)"))
    assertEquals(16.5, away("(UK) (Oval 061) | NCAA Football | Harvest Bowl: Vanderbilt vs. Tulane (2027-01-16 00:30:00)"))
    // it says gmt and means paris.
    assertEquals(16.0, away("Next | Pistons vs. Lakers | all | 16-01-2027 | 01:00 (GMT)"))
    // it does not say of which country its clock is.
    assertNull(away("NCAAB04: 12:00 pm Toledo vs Iowa"))
    assertNull(away("(NBA 23) | Jazz vs Magic (Magic In_Arena) (2027-01-15 21:00:15)"))
    val row = grouped("vanderbilt", channels = listOf(channel("1", "US (VORN+ 142) | West Virginia vs. Vanderbilt Jan 15 7:00PM ET"))).channels[0]
    assertEquals(hours(16.0), row.channel.game?.start)
    // ten hours after it began, nobody plays any more.
    assertTrue(grouped("vanderbilt", channels = listOf(channel("1", "US (VORN+ 142) | West Virginia vs. Vanderbilt Jan 14 5:00PM ET"))).isEmpty)
    assertNull(names.days("End | Hawks vs. Trail Blazers | all | 15-01-2027"))
  }

  /** One guide has the wrong time zone. */
  @Test
  fun `a game starts when most of its channels say`() {
    val guide = show("1", "NL: VORN", "Harvest Bowl : Vanderbilt vs. Tulane", 17.5, 19.5)
    val feeds = listOf(channel("2", "US (VORN+ 288) | Football: Vanderbilt vs. Tulane (2027-01-15 19:30:00)"), channel("3", "(UK) (Oval 061) | Vanderbilt vs. Tulane (2027-01-16 00:30:00)"))
    fun program(later: LiveSearchHit, channels: List<LiveSearchHit>) = grouped("vanderbilt", channels = channels, later = listOf(later)).later[0].program
    assertEquals(hours(16.5), program(guide, feeds)?.start)
    assertEquals(hours(18.5), program(guide, feeds)?.end)
    // one against one: the guide knows better than a feed's name.
    assertEquals(hours(17.5), program(guide, listOf(feeds[0], channel("4", "US (VORN+ 288) | Football: Vanderbilt vs. Tulane (2027-01-15 19:30:00)")))?.start)
    // the talk before the game is a part of it.
    assertEquals(hours(16.25), program(show("1", "US: VORN", "Harvest Bowl : Vanderbilt vs. Tulane", 16.25, 20.0), feeds)?.start)
    // with no program they are still one row, although it is the next day in london.
    assertEquals(listOf(listOf("2", "3")), ids(grouped("vanderbilt", channels = feeds).channels))
    // two feeds that do not agree: who comes early misses nothing.
    val match = listOf(channel("1", "US (Zephyr 027) | Torino vs. Lecce (2027-01-15 09:50:20)"), channel("2", "(CA) (Oval 064) | Serie A | Torino vs. Lecce (2027-01-15 09:00:00)"))
    assertEquals(listOf(hours(6.0)), grouped("torino", channels = match).channels.map { it.channel.game?.start })
  }

  @Test
  fun `a team's next game has a place under what is on`() {
    val shows = listOf("Magical Town of Elm", "Everyday Magic", "Magic Milo").mapIndexed { at, name -> show("$at", "US: CH $at", name) }
    val game = show("9", "US: ZUM", "NBA: Magic at Grizzlies", 20.0, 23.0)
    fun titles(term: String): List<String?> = grouped(term, airing = shows, later = listOf(game)).best(3, now).map { it.title }
    assertEquals(listOf<String?>("Magic Milo", "Magic at Grizzlies", "Everyday Magic"), titles("magic"))
    assertEquals(listOf<String?>("Magical Town of Elm", "Everyday Magic", "Magic Milo"), titles("elm"))
  }

  /** Tottenham is called "Spurs" too, and one guide has two minutes before a game as a program of their own. */
  @Test
  fun `a team's other name and the minutes before a game`() {
    val match = show("1", "NZ: FIELD SEVEN", "Premier League: Tottenham v Sunderland", 5.0, 7.0, isMention = true)
    val recap = show("2", "NZ: FIELD TWO", "Football: Spurs v Sunderland Hls", 1.0, 1.25)
    assertEquals(listOf("1", "2"), grouped("spurs", later = listOf(recap, match)).best(2, now).map { it.channel.id })
    val game = grouped("spurs", later = listOf(show("3", "PT: OVAL TV", "NBA: Bucks x Spurs", 9.95, 10.0), show("4", "US: VORN", "NBA: Spurs at Bucks", 10.0, 12.5)))
    assertEquals(listOf<String?>("Spurs at Bucks"), game.later.map { it.title })
    assertEquals(listOf(2), game.later.map { it.channels.size })
    assertEquals(now.plusSeconds(36000), game.later[0].program?.start)
  }

  /** A replay at night starts before tomorrow's game. */
  @Test
  fun `the live game comes before a replay`() {
    val replay = show("1", "UK: Oval Sports", "NBA: Pistons v Lakers", 6.0, 8.0)
    val game = show("2", "US: VORN", "NBA: Lakers at Grizzlies ᴸᶦᵛᵉ", 21.0, 24.0)
    val again = show("3", "US: ZUM", "NBA: Suns at Lakers", 3.0, 5.0)
    assertEquals(listOf<String?>("Lakers at Grizzlies"), grouped("lakers", later = listOf(replay, game)).best(1, now).map { it.title })
    val found = grouped("lakers", airing = listOf(show("4", "US: OLA", "NBA: Suns at Lakers")), later = listOf(again, replay, game))
    assertEquals(listOf<String?>("Suns at Lakers", "Pistons vs Lakers", "Lakers at Grizzlies"), found.best(3, now).map { it.title })
    // no guide marks tonight's game, but six channels have it, so it is no replay and comes before tomorrow's.
    val tonight = (1..6).map { show("$it", "US: CH $it", "NBA: Lakers at Hornets", 8.0, 10.5) }
    val marked = show("9", "US: VORN", "NBA: Lakers at Bucks ᴸᶦᵛᵉ", 36.0, 39.0)
    assertEquals(listOf<String?>("Lakers at Hornets", "Lakers at Bucks"), grouped("lakers", later = listOf(marked) + tonight).best(2, now).map { it.title })
    // the list keeps the order of the clock.
    assertEquals(listOf<String?>("Pistons vs Lakers", "Lakers at Grizzlies"), grouped("lakers", later = listOf(replay, game)).timetable.map { it.title })
    // a college plays two sports in a day.
    val day = listOf(show("1", "QCN", "College Basketball: SMU at Iowa State ᴸᶦᵛᵉ", 10.0, 12.0), show("2", "OLA", "College Football: SMU vs. Tulsa ᴸᶦᵛᵉ", 11.0, 15.0))
    assertEquals(listOf("1", "2", "3"), grouped("smu", channels = listOf(channel("3", "SMU Network")), later = day).best(3, now).map { it.channel.id })
  }

  @Test
  fun `a team's whole name leaves out longer words`() {
    val game = show("9", "US: ZUM", "NBA: Heat at Nets ᴸᶦᵛᵉ", 21.0, 24.0)
    val others = listOf(channel("1", "24/7 HEATHERTON", isNamesake = true), channel("2", "In the Heat of the Harbour"))
    assertEquals(listOf("9", "2", "1"), grouped("heat", channels = others, later = listOf(game)).best(3, now).map { it.channel.id })
    // the viewer is not done: "heath" is no team.
    assertEquals(listOf("1", "2"), grouped("heath", channels = others).best(3, now).map { it.channel.id })
    // three radio channels are called that too.
    val radio = (1..3).map { channel("$it", "JAZZ DU PORT $it", isNamesake = true) }
    assertEquals(listOf("4", "1", "2"), grouped("jazz", channels = radio, airing = listOf(show("4", "US: VORN", "NBA: Nets at Jazz"))).best(3, now).map { it.channel.id })
  }

  @Test
  fun `a search is a team`() {
    fun isTeam(term: String): Boolean = LiveQuery(term)!!.isTeam()
    for (term in listOf("heat", "Red Wings", "miami utah", "golden state", "man utd", "SMU", "76ers", "iowa state duke")) assertTrue(isTeam(term), term)
    for (term in listOf("new", "state", "red", "thunderc", "news", "real", "lakers tonight")) assertFalse(isTeam(term), term)
  }

  @Test
  fun `a name in the middle of a word waits`() {
    val found = grouped("hawks", channels = listOf(channel("1", "NFL 07: Seahawks at Browns")), later = listOf(show("2", "US: ZUM", "NBA: Bucks at Hawks", 20.0, 23.0)))
    assertEquals(listOf<String?>("Bucks at Hawks", "Seahawks at Browns"), found.best(3, now).map { it.title })
    val jackets = grouped(
      "blue jackets",
      airing = listOf(show("1", "US: VORN", "Georgia Tech Yellow Jackets v DePaul Blue Demons (2027-01-15 19:30:00)")),
      later = listOf(show("2", "US: ZUM", "NHL: Sabres at Blue Jackets", 20.0, 23.0)),
    )
    assertEquals(listOf<String?>("Sabres at Blue Jackets", "Georgia Tech vs DePaul"), jackets.best(3, now).map { it.title })
  }

  @Test
  fun `a feed is called what is not the game`() {
    fun name(name: String): String = LiveChannel(id = "1", name = name).feedName
    assertEquals("NHL 11", name("NHL 11: 10pm Red Wings @ Kings"))
    assertEquals("USA | NBA 04", name("USA | NBA 04: Milwaukee Bucks at Chicago Bulls | Tue 29th Dec 8:30PM ET"))
    assertEquals("ES: SOCCER PPV 3", name("Next | Bulls vs. Bucks | all | 31-12-2026 | 00:36 (GMT) | 8K SPECIAL | ES: SOCCER PPV 3"))
    assertEquals("(NBA 08)", name("(NBA 08) | Kings vs Spurs (Kings In_Arena) (2026-12-30 20:30:00)"))
    assertEquals("CA (MAPLE+ 036)", name("CA (MAPLE+ 036) | NCAA Men`s Basketball: Utah State vs Vanderbilt (2027-01-02 12:00:00)"))
    assertEquals("(UK) (Oval 061)", name("(UK) (Oval 061) | NCAA Football | Harvest Bowl: Vanderbilt vs. Tulane (2027-01-01 00:30:00)"))
    assertEquals("US | VORN+ 08", name("US | VORN+ 08 | Lakers vs Pistons"))
    assertEquals("MAPLE+ 10", name("MAPLE+ 10 :"))
    assertEquals("US: VORN", name("US: VORN"))
    assertEquals("Bulls vs Bucks", name("Bulls vs Bucks"))
  }

  @Test
  fun `a feed for a game goes with it`() {
    val found = grouped(
      "lakers",
      channels = listOf(
        channel("1", "NBA 13: 10pm Pistons @ Lakers"), channel("2", "US (VORN+ 017) | Pistons vs. Lakers (2027-01-15 01:00:00)"),
        channel("3", "US (VORN+ 018) | Pistons vs. Lakers (2027-01-18 22:00:00)"), channel("4", "NBA 07: 7pm Suns @ Lakers"),
        channel("5", "NBA 08: 7pm Lakers vs Suns"), channel("6", "NordNet - Lakers", on = "NBA: Pistons at Lakers"),
        channel("7", "NBA: LA LAKERS", on = "No Game Today"),
      ),
      airing = listOf(show("8", "US: ZUM", "NBA: Pistons at Lakers")),
    )
    // a feed that has no program is after the ones that have.
    assertEquals(listOf(listOf("8", "6", "1", "2")), ids(found.airing))
    assertEquals(listOf("Pistons vs Lakers", "Suns at Lakers", null), found.channels.map { it.title })
    assertNotNull(found.channels[0].channel.game?.day)
    assertNull(found.channels[0].channel.game?.clock)
    assertEquals(listOf("4", "5"), ids(found.channels)[1])
    assertEquals("7pm", found.channels[1].channel.game?.clock)
    // every row can be in one list.
    assertEquals(4, (found.channels + found.airing).map { it.id }.toSet().size)
  }

  @Test
  fun `a note about a later game is not on now`() {
    assertEquals("Pistons @ Lakers on 2027-01-15 at 10:00PM EST", LiveEventName.notice("Next Game: Pistons @ Lakers on 2027-01-15 at 10:00PM EST"))
    assertTrue(LiveEventName.notice("Next EVENT: Serie A - Udinese vs. Parma")!!.startsWith("Serie A"))
    assertNotNull(LiveEventName.notice("Upcoming - MLB Infield Report"))
    assertTrue(listOf("Next of Kin", "Upcoming Superstars", "NBA: Pistons at Lakers", "Up").all { LiveEventName.notice(it) == null })

    val found = grouped(
      "lakers",
      airing = listOf(
        note("2", "NBA 01", "Next Game: Detroit Pistons @ Los Angeles Lakers on 2027-01-15 at 10:00PM EST"),
        note("3", "NBA 02", "Upcoming (Los Angeles Lakers v Detroit Pistons (2027-01-15 22:00:00) | 2027-01-15 10:00:00 PM)"),
        note("4", "NBA 03", "Next Game: Los Angeles Lakers @ Phoenix Suns on 2027-01-18 at 08:00PM EST"),
        note("5", "NHL 01", "Next Game: NHL Hockey on 2027-01-15 at 08:00PM EST"),
      ),
      later = listOf(show("1", "US: ZUM", "NBA: Pistons at Lakers", 18.0, 21.0)),
    )
    assertTrue(found.airing.isEmpty())
    assertEquals(listOf(listOf("1", "2", "3")), ids(found.later))
    // the note is not the program of the game.
    assertTrue(found.later[0].channels.all { it.current == null })
    assertEquals(listOf("Lakers at Suns", null), found.channels.map { it.title })
    assertEquals(listOf(false, true), found.channels.map { it.isIdle })
    assertNotNull(found.channels[0].channel.game?.day)

    // the channel that the viewer named says when it has something.
    val named = grouped("lakers tv", channels = listOf(channel("1", "Lakers TV", on = "Next Game: Pistons @ Lakers on 2027-01-15 at 10:00PM EST", isNamesake = true)))
    assertEquals(listOf(null, "Pistons at Lakers"), named.channels.map { it.title })
    assertTrue(named.channels[0].isIdle)
  }

  @Test
  fun `the text that knows the teams names the game`() {
    val found = grouped("lakers", channels = listOf(channel("1", "PPV 7: Detroit vs Lakers (2027-01-15 22:00:00)"), channel("2", "NBA 13: Pistons @ Lakers (2027-01-15 22:00:00)")))
    assertEquals(1, found.channels.size)
    assertEquals(listOf("DET", "LAL"), found.channels[0].channel.game?.sides?.map { it.team?.code })
  }

  @Test
  fun `a feed's clock is of any country`() {
    val dates = LiveEventName(now)
    // the game starts at 02:00 utc on the 16th, which is the evening of the 15th in america.
    val start = hours(18.0)
    assertTrue(dates.isNear("VORN+ 017 | Pistons vs. Lakers (2027-01-15 21:00:00)", start))
    assertTrue(dates.isNear("VORN+ 017 | Pistons vs. Lakers (2027-01-16 03:00:00)", start))
    assertTrue(dates.isNear("Pistons v Lakers | Fri 15th Jan 9:00PM", start) && dates.isNear("NBA 13: 10pm Pistons @ Lakers", start))
    assertFalse(dates.isNear("VORN+ 017 | Pistons vs. Lakers (2027-01-16 21:00:00)", start))
    assertFalse(dates.isNear("VORN+ 017 | Pistons vs. Lakers (2027-01-14 21:00:00)", start))
  }

  @Test
  fun `a channel that fits shows its game`() {
    // the viewer looks for the team, so the game is the answer.
    val team = grouped("lakers", channels = listOf(channel("1", "NordNet - Lakers", on = "NBA: Pistons at Lakers")))
    assertEquals(listOf<String?>("Pistons at Lakers"), team.airing.map { it.title })
    assertTrue(team.channels.isEmpty())
    // and here for the channel.
    val named = grouped("zum", channels = listOf(channel("1", "US: ZUM", on = "NBA: Pistons at Lakers", isNamesake = true)))
    assertEquals(listOf<String?>(null), named.channels.map { it.title })
    assertTrue(named.airing.isEmpty())
    // the channel is about another game now.
    assertEquals(listOf("1"), grouped("lakers", channels = listOf(channel("1", "NordNet - Lakers", on = "NBA: Suns at Clippers"))).channels.map { it.channel.id })
  }

  @Test
  fun `each time is a row of its own`() {
    val found = grouped(
      "lakers",
      airing = listOf(show("1", "ZUM", "NBA: Pistons at Lakers")),
      later = listOf(
        show("2", "VORN", "NBA: Pistons at Lakers", 1.0, 3.0), show("3", "OKO", "NBA: Pistons at Lakers", 1.0, 3.0),
        show("4", "OKO", "NBA: Pistons at Lakers", 9.0, 11.0),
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
        show("1", "ZUM", "A Film", isMention = true),
        show("2", "VORN", "NBA Basketball", isMention = true, about = "Detroit Pistons at Los Angeles Lakers. From the Harbour Arena."),
      ),
    )
    assertEquals(listOf<String?>("Pistons vs Lakers", "A Film"), found.airing.map { it.title })
    assertEquals(listOf(false, true), found.airing.map { it.isMention })
    assertTrue(found.isOnNow)
  }

  @Test
  fun `a game is what is on in its middle`() {
    val game = assertNotNull(grouped("lakers", airing = listOf(show("1", "ZUM", "NBA: Pistons at Lakers", -1.0, 2.0))).airing[0].channel.game)
    assertTrue(game.isShown(program("NBA Basketball", -0.5, 1.5, on = "2")))
    assertFalse(game.isShown(program("Postgame", 2.0, 3.0, on = "1")) || game.isShown(program("Pregame", -2.0, -0.5, on = "2")))
    // a channel that gives the game less time, and one that cuts it into parts.
    assertTrue(game.isShown(program("NBA Basketball: Lakers vs Pistons", -1.0, 0.4, on = "2")) && game.isShown(program("NBA: Pistons at Lakers", 1.0, 2.0, on = "3")))
    assertFalse(game.isShown(program("Next Game: Pistons @ Lakers", -2.0, 0.0, on = "2")) || game.isShown(program("NBA: Suns at Clippers", 1.0, 2.0, on = "2")))
    // a feed is for its game only.
    val feed = assertNotNull(grouped("lakers", channels = listOf(channel("1", "NBA 13: 10pm Pistons @ Lakers"))).channels[0].channel.game)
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
  fun `player tints follow the tile`() {
    val game = tile("Everton", "Leeds", LiveSport.soccer)
    val colors = game.playerTints
    assertEquals(4, colors.size)
    val original = listOf(game.leading.ground, game.leading.trim, game.trailing.trim, game.trailing.ground)
    for ((source, tint) in original.zip(colors)) {
      assertTrue(LogoColor.turn(LogoColor.of(source.packed).hue, LogoColor.of(tint.packed).hue) < 6)
      assertTrue(LogoColor.whiteContrast(tint.packed) > 12)
    }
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
    val known = assertNotNull(matchup("Premier League: Spurs v Sunderland"))
    val half = assertNotNull(matchup("Copa del Rey: Real Árbol v Real Madrid"))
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
