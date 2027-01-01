package app.navigator.core

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/** Friday 15 January 2027, 08:00 UTC, which is three at night in New York. */
private val now = Instant.ofEpochSecond(1_800_000_000)

private fun program(name: String, from: Double, to: Double, on: String, episode: String? = null) = LiveProgram(
  id = "$on $name $from", channelID = on, name = name, episodeTitle = episode,
  start = now.plusSeconds((from * 3600).toLong()), end = now.plusSeconds((to * 3600).toLong()),
)

private class LeagueServer(names: List<String>, private val programs: List<LiveProgram>, hidden: Set<String> = emptySet()) : LiveTVSource {
  private val channels = names.mapIndexed { place, name ->
    val id = (place + 1).toString()
    LiveChannel(id = id, name = name, group = "Hidden".takeIf { id in hidden }).copy(airs = true)
  }

  override suspend fun hasLiveTV() = true
  override suspend fun liveGroups(): List<LiveChannelGroup> = emptyList()
  override suspend fun liveChannels(group: LiveChannelGroup, startIndex: Int, limit: Int) = LiveChannelPage(channels.drop(startIndex).take(limit), total = channels.size)
  override suspend fun livePrograms(channelIDs: List<String>, from: Instant, to: Instant): List<LiveProgram> =
    programs.filter { it.channelID in channelIDs && it.end > from && it.start < to }
  override suspend fun setLiveFavorite(favorite: Boolean, channelID: String) {}
  override suspend fun searchLiveChannels(term: String): List<LiveChannel> = emptyList()
  override suspend fun searchLivePrograms(term: String): List<LiveProgram> = emptyList()
}

private val stations = listOf("US: VORN", "US: ZUM", "CA: OKO", "UK: PAVO", "US: QUILL")

private suspend fun index(names: List<String>, programs: List<LiveProgram>): Pair<LeagueServer, LiveSearchIndex> {
  val server = LeagueServer(names, programs)
  val index = LiveSearchIndex(server, null, { LiveSearchIndex.Network.free }, "1", LiveSearchIndex.Ages(), rests = emptyList())
  index.prepare(forSearch = true, now = now)
  index.waitForFill()
  return server to index
}

class SportsLeagueTests {
  @Test
  fun `only a league's name is a league`() {
    assertEquals("NBA", SportsLeague.named("nba")?.id)
    assertEquals("NBA", SportsLeague.named(" NBA games tonight ")?.id)
    assertEquals("EPL", SportsLeague.named("Premier League")?.id)
    assertEquals("LALIGA", SportsLeague.named("la liga")?.id)
    assertEquals("LALIGA", SportsLeague.named("LaLiga")?.id)
    assertEquals("Champions League", SportsLeague.named("champions league")?.name)
    assertEquals("NCAAF", SportsLeague.named("college football")?.id)
    // a channel, a film, the start of a word and a word that is no name.
    for (term in listOf("nba tv", "nba 2k", "nb", "games", "live", "", "lakers")) assertNull(SportsLeague.named(term), term)
  }

  @Test
  fun `league teams and logos are consistent`() {
    assertEquals(55, SportsLeague.all.count { !it.first.wholeSport })
    val local = mapOf(
      "ASHES" to Lucide.amphora, "BOXING" to Lucide.boxingGlove, "MMA" to Lucide.handFist, "KICKBOXING" to Lucide.boxingGlove,
      "WRESTLING" to Lucide.handFist, "JUDO" to Lucide.handFist, "KARATE" to Lucide.handFist, "TAEKWONDO" to Lucide.handFist,
    )
    for ((league, _) in SportsLeague.all) {
      if (league.teams != null) assertNotNull(SportsTeams.shared.starts[league.teams], league.id)
      val sport = SportsLeague.all.first { it.first.wholeSport && it.first.sport == league.sport }.first
      assertEquals(local[league.id] ?: sport.sportIcon, league.fallbackIcon, league.id)
      if (!league.wholeSport) assertEquals(local[league.id], league.sportIcon, league.id)
      assertEquals(league.sportIcon == null, league.icon != null, league.id)
      assertEquals(league.sportIcon == null, league.darkIcon != null, league.id)
      for (logo in listOfNotNull(league.icon, league.darkIcon)) {
        assertTrue(logo.url.startsWith("https://"))
        val size = logo.size(tallest = 24.0)
        assertTrue(size.width > 0 && size.height > 0 && size.side.isFinite())
      }
    }
  }

  @Test
  fun `a sport has an outline icon`() {
    val sports = mapOf(
      "cricket" to Lucide.cricketWicket, "tennis" to Lucide.tennisRacket, "rugby" to Lucide.rugbyBall, "volleyball" to Lucide.volleyball,
      "handball" to Lucide.goalNet, "soccer" to Lucide.football, "basketball" to Lucide.basketball, "baseball" to Lucide.baseball,
      "hockey" to Lucide.hockeyStick, "american football" to Lucide.footballHelmet, "combat sports" to Lucide.boxingGlove,
    )
    for ((term, symbol) in sports) {
      val section = assertNotNull(SportsLeague.named("Live $term matches today"))
      assertEquals(symbol, section.sportIcon, term)
      assertTrue(section.wholeSport && section.icon == null && section.darkIcon == null, term)
    }
    for (term in listOf("tennis channel", "cricket news", "tennis court", "football")) assertNull(SportsLeague.named(term))
  }

  @Test
  fun `logos of any shape look equally large`() {
    fun size(term: String) = SportsLeague.named(term)!!.icon!!.size(tallest = 24.0)
    val narrow = size("nba")
    val round = size("bundesliga")
    val wide = size("mlb")
    // the box is as narrow as the logo, so the name is right beside it.
    assertTrue(narrow.height == 24.0 && abs(narrow.width - 10.7) < 0.1 && abs(narrow.side - 26.1) < 0.1)
    assertTrue(round.width == 21.0 && round.height == 21.0)
    assertTrue(wide.width > 28 && wide.height < 16)
  }

  @Test
  fun `a quick look passes over what is no game of the league`() {
    val nba = assertNotNull(SportsLeague.named("nba"))
    fun can(text: String) = nba.canBe(text.encodeToByteArray())
    for (text in listOf("Pistons at Lakers", "NBA: Detroit Pistons v LA Lakers", "76ers @ Bucks", "Kings de Sacramento c. Spurs de San Antonio", "Denver Nuggets - Indiana Pacers", "Pístons x Lákers")) {
      assertTrue(can(text), text)
    }
    for (text in listOf("Pistons and Lakers", "Mara's Harbour - Pilot", "Quizzard! at Nine", "Flyers at Penguins")) assertFalse(can(text), text)
  }

  @Test
  fun `both teams are in the league`() {
    fun has(league: String, text: String) = LiveMatchup(text, year = 2027)?.let(assertNotNull(SportsLeague.named(league))::has) == true
    assertTrue(has("nba", "Pistons at Lakers"))
    assertTrue(!has("nba", "NHL: Flyers at Penguins") && has("nhl", "NHL: Flyers at Penguins"))
    // a college plays more than one sport, and only the text says which.
    assertTrue(has("college football", "College Football: Arkansas vs. Florida") && !has("college basketball", "College Football: Arkansas vs. Florida"))
  }

  @Test
  fun `a cup is no game of the league`() {
    val league = assertNotNull(SportsLeague.named("premier league"))
    val cup = assertNotNull(SportsLeague.named("champions league"))
    val texts = listOf("Football: Everton v Brentford", "FA Cup: Everton v Brentford", "Premier League: Leeds v Chelsea", "UEFA Champions League: Arsenal v Barcelona", "Arsenal v Barcelona")
      .map { it to assertNotNull(LiveMatchup(it, year = 2027)) }
    assertEquals(setOf(texts[2].second.key), league.games(texts))
    assertEquals(setOf(texts[3].second.key), cup.games(texts))
  }
}

class LiveLeagueGamesTests {
  private fun games(term: String, programs: List<LiveProgram>, names: List<String> = stations): LiveLeagueGames? = runBlocking {
    val league = assertNotNull(SportsLeague.named(term))
    LiveLeagueGames(league, index(names, programs).second.games(league, emptySet(), emptySet(), now).grouped(now), now)
  }

  private fun titles(games: LiveLeagueGames?): List<String?>? = games?.hits?.map { it.title }

  private suspend fun sports(rows: List<LiveProgram>, hidden: Set<String> = emptySet()): LiveSports {
    val index = LiveSearchIndex(LeagueServer(stations, rows, hidden))
    index.prepare(forSearch = true, now = now)
    index.waitForFill()
    return LiveSports(index.games(null, setOf("Hidden"), emptySet(), now), now)
  }

  @Test
  fun `individual matchups keep their names and use only their own roster`() {
    val labels = mapOf(
      "UFC" to "MMA", "PFL" to "MMA", "Bellator MMA" to "MMA", "Mixed Martial Arts" to "MMA",
      "Professional Fighters League" to "MMA", "Ultimate Fighting Championship" to "MMA",
      "Boxing" to "BOXING", "BKFC" to "BOXING", "Kickboxing" to "KICKBOXING", "Wrestling" to "WRESTLING",
      "Judo" to "JUDO", "Taekwondo" to "TAEKWONDO", "Karate" to "KARATE", "Fencing" to "FENCING",
      "Badminton" to "BADMINTON", "Table Tennis" to "TABLETENNIS", "Squash" to "SQUASH", "Darts" to "DARTS",
      "Snooker" to "SNOOKER", "Pool" to "POOL", "Chess" to "CHESS", "Golf" to "GOLF", "Surfing" to "SURFING",
    )
    for ((label, roster) in labels) {
      val game = assertNotNull(LiveMatchup("Live $label: Marco Dell vs Anton Ruzic", year = 2027))
      assertEquals(roster, game.athleteSport, label)
      assertFalse(game.tennisSingles, label)
      assertEquals("Marco Dell vs Anton Ruzic", game.title)
      assertTrue(SportsLeague.named(label)?.has(game) == true, label)
    }
    for (label in listOf("ATP Tennis", "Mixed Doubles Badminton", "UFC Boxing", "Golf Chess", "UFC Tennis", "WWE Tag Team", "Rugby Pool A")) {
      val game = assertNotNull(LiveMatchup("Live $label: Marco Dell vs Anton Ruzic", year = 2027))
      assertNull(game.athleteSport, label)
    }
    assertNull(LiveMatchup("Live Badminton: Vale / Dell vs Hart / Ruzic", year = 2027)?.athleteSport)
    assertNull(LiveMatchup("Live Wrestling: Vale vs Hart vs Ruzic", year = 2027)?.athleteSport)
    assertNull(LiveMatchup("Live Golf: Open at Norwood", year = 2027))
    assertNull(LiveMatchup("Live Table Tennis: Court One - Day Two", year = 2027))
    assertEquals("TABLETENNIS", LiveMatchup.about("Table Tennis", "Marco Dell vs Anton Ruzic", year = 2027)?.athleteSport)
    for (event in listOf("UFC 321", "UFC Fight Night")) {
      val game = assertNotNull(LiveMatchup("$event Marco Dell vs Anton Ruzic", year = 2027))
      assertEquals("Marco Dell vs Anton Ruzic", game.title)
      assertEquals("MMA", game.athleteSport)
    }
  }

  @Test
  fun `individual sports appear in browse and search`() = runBlocking {
    val rows = listOf(
      program("Live Table Tennis: Dell v Ruzic", 1.0, 3.0, "1"),
      program("Live Tennis: Delvaro v Ostrand", 1.0, 3.0, "2"),
      program("Live Premier League Darts: Hart v Vale", 1.0, 3.0, "3"),
      program("Live UFC: Norwood v Truro", 1.0, 3.0, "4"),
      program("Live Judo: Dale v Bell", 1.0, 3.0, "5"),
    )
    val found = sports(rows)
    assertEquals(setOf("TENNIS", "TABLETENNIS", "DARTS", "UFC", "JUDO"), found.sections(now = now).map { it.id }.toSet())
    assertEquals(listOf("TABLETENNIS"), found.sections("ping pong", now = now).map { it.id })
    assertEquals(listOf("1"), games("table tennis", rows)?.hits?.map { it.channel.id })
    assertEquals(listOf("2"), games("tennis", rows)?.hits?.map { it.channel.id })
  }

  @Test
  fun `sports browse groups games and skips replays`() = runBlocking {
    val found = sports(listOf(
      program("Live Wimbledon", 1.0, 3.0, "1", episode = "Centre Court"),
      program("Live NBA: Pistons at Lakers", -1.0, 1.0, "2"),
      program("Pistons at Lakers", -1.0, 1.0, "3"),
      program("Live Basketball: Norwood v Truro", 2.0, 4.0, "3"),
      program("Pistons at Lakers (Replay)", 10.0, 12.0, "4"),
      program("NBA Tonight", -1.0, 1.0, "4"),
      program("Live NHL: Flyers at Penguins", 1.0, 3.0, "5"),
    ), hidden = setOf("5"))
    assertEquals(listOf("TENNIS", "BASKETBALL"), found.sports.map { it.id })
    val sections = found.sections(now = now)
    assertEquals(listOf("NBA", "WIMBLEDON", "BASKETBALL"), sections.map { it.id })
    assertEquals(listOf("Pistons at Lakers", "Live Wimbledon: Centre Court", "Norwood vs Truro"), sections.flatMap { it.hits }.map { it.title })
    assertEquals(2, sections.first().hits.first().channels.size)
    assertEquals(listOf<Lucide?>(Lucide.basketball, Lucide.tennisRacket, Lucide.basketball), sections.flatMap { it.hits }.map { it.sportIcon })

    val generic = program("NBA Basketball", 16.0, 18.5, "1").copy(overview = "Detroit Pistons at Los Angeles Lakers. From the Harbour Arena.")
    val games = sports(listOf(generic))
    assertEquals(listOf("NBA"), games.sections("Detroit", now = now).map { it.id })
  }

  @Test
  fun `sports filters teams and leagues within a sport`() = runBlocking {
    val found = sports(listOf(
      program("Live Premier League: Tottenham v Liverpool", 1.0, 3.0, "1"),
      program("Live Pistons at Lakers", 2.0, 4.0, "2"),
      program("Live Kings at Spurs", 2.0, 4.0, "3"),
      program("Live UFC: Norwood v Truro", 2.0, 4.0, "4"),
    ))
    fun matches(term: String, sport: String = "") =
      found.sections(term, sport = SportsLeague.named(sport), now = now).flatMap { it.hits }.map { it.channel.id }
    for (term in listOf("epl", "Premier", "futbol", "totten", "Liverpool Tottenham")) assertEquals(listOf("1"), matches(term), term)
    for (term in listOf("NBA pistons", "LA Lakers", "LAL", "Detroit")) assertEquals(listOf("2"), matches(term), term)
    assertEquals(listOf("1"), matches("spurs", "Soccer"))
    assertEquals(listOf("3"), matches("spurs", "Basketball"))
    assertEquals(listOf("4"), matches("mma"))
    assertTrue(matches("NBA", "Soccer").isEmpty() && matches("+++").isEmpty())
  }

  @Test
  fun `sports uses local days and drops finished games`() = runBlocking {
    val zone = ZoneId.systemDefault()
    val midnight = now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()
    val tomorrow = (midnight.epochSecond - now.epochSecond) / 3600.0
    val until = (LiveSearchIndex.end(now).epochSecond - now.epochSecond) / 3600.0
    val found = sports(listOf(
      program("Live Pistons at Lakers", -2.0, 1.0, "1"),
      program("Live Kings at Spurs", tomorrow / 2, tomorrow + 1, "2"),
      program("Live Hawks at Magic", tomorrow, tomorrow + 2, "3"),
      program("Live Bucks at Bulls", until, until + 2, "4"),
      program("Live Flyers at Penguins", -2.0, 0.0, "5"),
    ))
    fun matches(day: LiveSports.Day, time: Instant = now) =
      found.sections(day = day, now = time).flatMap { it.hits }.map { it.channel.id }
    assertEquals(listOf("1"), matches(LiveSports.Day.live))
    assertEquals(listOf("1", "2"), matches(LiveSports.Day.today))
    assertEquals(listOf("3"), matches(LiveSports.Day.tomorrow))
    assertEquals(listOf("1", "2", "3"), matches(LiveSports.Day.all))
    assertEquals(listOf("2", "3"), matches(LiveSports.Day.live, midnight))
  }

  @Test
  fun `every competition is under its sport and searchable directly`() {
    val examples = mapOf(
      "NBA" to "Pistons at Lakers", "WNBA" to "Indiana Fever at New York Liberty", "NCAAB" to "College Basketball: Arkansas vs Florida",
      "GLEAGUE" to "Osceola Magic at Westchester Knicks", "NCAAH" to "College Hockey: Bemidji St vs Boston College",
      "NFL" to "Bills at Jets", "NCAAF" to "College Football: Arkansas vs Florida", "NHL" to "Flyers at Penguins",
      "MLB" to "Yankees at Red Sox", "MLS" to "Inter Miami vs LA Galaxy", "EPL" to "Everton v Brentford",
      "LALIGA" to "Barcelona v Real Madrid", "SERIEA" to "Juventus v Napoli", "BUNDESLIGA" to "Bayern Munich v Borussia Dortmund",
      "LIGUE1" to "Lyon v Marseille", "UCL" to "UEFA Champions League: Arsenal v Barcelona",
      "UEL" to "UEFA Europa League: Arsenal v Roma", "IPL" to "Mumbai Indians v Chennai Super Kings",
      "USOPEN" to "US Open Tennis: Norwood v Truro",
    )
    val all = SportsLeague.all.map { it.first }
    for (sport in all.filter { it.wholeSport }) {
      val competitions = all.filter { !it.wholeSport && it.sport == sport.sport }
      for (league in competitions.ifEmpty { listOf(sport) }) {
        val text = if (league.wholeSport) "${sport.name}: Marco Dell v Anton Ruzic" else examples[league.id] ?: "${league.name}: Norwood v Truro"
        val rows = listOf(program("Live $text", 1.0, 3.0, "1"))
        val schedule = runBlocking { sports(rows) }
        for (term in setOf(sport.name, league.name)) {
          assertEquals(listOf(league.id), schedule.sections(term, now = now).map { it.id }, "$term / $text")
          val result = games(term, rows)
          assertEquals(listOf(league.id), result?.sections?.map { it.id }, "$term / $text")
          if (league.wholeSport) assertEquals(sport.id, result?.hits?.firstOrNull()?.channel?.game?.matchup?.athleteSport, text)
        }
      }
    }
  }

  @Test
  fun `combat sports keep promotions in their discipline`() {
    val rows = listOf(
      program("Live UFC: Norwood v Truro", 1.0, 3.0, "1"),
      program("Live MMA: Hart v Vale", 2.0, 4.0, "2"),
      program("Live BKFC: Ash v Moore", 3.0, 5.0, "3"),
      program("Live Boxing: Dale v Bell", 4.0, 6.0, "4"),
    )
    assertEquals(listOf("UFC", "MMA"), games("mma", rows)?.sections?.map { it.id })
    val boxing = assertNotNull(games("boxing", rows))
    assertEquals(listOf("BKFC", "BOXING"), boxing.sections.map { it.id })
    assertEquals(listOf<Lucide?>(Lucide.boxingGlove, Lucide.boxingGlove), boxing.hits.map { it.sportIcon })
    assertEquals(listOf("1"), games("ufc", rows)?.hits?.map { it.channel.id })
  }

  @Test
  fun `tournaments keep their own sessions and fallbacks`() {
    val rows = listOf(
      program("Live Wimbledon", -1.0, 2.0, "1", episode = "Court Two"),
      program("Live United Cup", 2.0, 6.0, "2"),
      program("Live Tennis", 7.0, 10.0, "3"),
      program("Live US Open Golf", 7.0, 10.0, "4"),
    )
    val result = games("tennis", rows)
    assertEquals(listOf("WIMBLEDON", "UNITED", "TENNIS"), result?.sections?.map { it.id })
    assertEquals(listOf("1"), games("wimbledon", rows)?.hits?.map { it.channel.id })
    assertNull(games("us open", rows))
    val bash = listOf(program("Live Women's Big Bash League", 1.0, 4.0, "1"), program("Live BBL", 1.0, 4.0, "2"))
    assertEquals(listOf("WBBL", "BBL"), games("cricket", bash)?.sections?.map { it.id })
    assertEquals(listOf("2"), games("bbl", bash)?.hits?.map { it.channel.id })
  }

  @Test
  fun `cricket includes international and domestic games`() {
    val rows = listOf(
      program("T20I: Ireland v Canada", -1.0, 2.0, "1", episode = "Live"),
      program("WBBL: Norwood v Truro ᴸᶦᵛᵉ", 1.0, 4.0, "2"),
      program("T20I: Ireland v Canada (Replay)", 5.0, 8.0, "1"),
      program("Live Big Bash", 1.0, 3.0, "3"),
      program("Live Rugby: Ireland v Canada", 3.0, 5.0, "4"),
    )
    assertEquals(listOf<String?>("Ireland vs Canada", "Norwood vs Truro (W)"), titles(games("cricket", rows)))
    assertNull(games("ipl", rows))
    assertEquals(1, games("rugby", rows)?.hits?.size)
  }

  @Test
  fun `big bash codes and names share one game`() {
    val result = games("cricket", listOf(
      program("Live BBL: MLS vs ADS", 1.0, 4.0, "1"),
      program("Live Big Bash League: Strikers v Stars", 1.5, 4.0, "2"),
      program("Live Big Bash League", 2.0, 4.0, "3"),
      program("Live WBBL: MLS vs ADS", 6.0, 9.0, "1"),
    ))
    assertEquals(listOf<String?>("Stars vs Strikers", "Stars vs Strikers (W)"), titles(result))
    assertEquals(2, result?.hits?.first()?.channels?.size)
  }

  @Test
  fun `tennis keeps courts apart and prefers named matches`() {
    val rows = listOf(
      program("Live Wimbledon", -1.0, 2.0, "1", episode = "Centre Court"),
      program("Live Wimbledon", -1.0, 2.0, "2", episode = "Centre Court"),
      program("Live Wimbledon", -1.0, 2.0, "3", episode = "Court Two"),
      program("Live United Cup", 3.0, 6.0, "1"),
      program("United Cup: R. Delvaro v T. Ostrand ᴸᶦᵛᵉ", 3.0, 6.0, "2"),
      program("Live United Cup", 6.0, 9.0, "1"),
      program("Live Table Tennis: Norwood v Truro", 1.0, 3.0, "4"),
      program("Tennis Live", 1.0, 1.5, "5"),
      program("Live Tennis Highlights", 2.0, 4.0, "5"),
    )
    assertEquals(listOf<String?>("Live Wimbledon: Centre Court", "Live Wimbledon: Court Two", "R. Delvaro vs T. Ostrand", "Live United Cup"), titles(games("tennis", rows)))
  }

  @Test
  fun `only the requested sport appears`() {
    val sports = listOf("Baseball", "Volleyball", "Handball", "Hockey", "Soccer", "American football")
    val rows = sports.mapIndexed { i, sport -> program("Live $sport: Norwood v Truro", 1.0, 3.0, (i + 1).toString()) }
    sports.forEachIndexed { i, sport ->
      val games = games(sport, rows, stations + "US: PINE")
      assertEquals(listOf((i + 1).toString()), games?.hits?.map { it.channel.id }, sport)
    }
  }

  @Test
  fun `basketball includes games without the sport in the title`() {
    val rows = listOf(program("Pistons at Lakers", 16.0, 18.5, "1"), program("Pistons at Lakers", 33.0, 35.5, "2"))
    assertEquals(listOf<String?>("Pistons at Lakers"), titles(games("basketball", rows)))
  }

  @Test
  fun `basketball groups each game once by competition`() {
    val rows = listOf(
      program("Live Basketball: Norwood v Truro", 2.0, 4.0, "1"),
      program("Live WNBA: Indiana Fever at New York Liberty", 3.0, 5.0, "2"),
      program("Live College Basketball: Arkansas vs. Florida", 1.0, 3.0, "3"),
      program("Pistons at Lakers", 16.0, 18.5, "4", episode = "Live"),
      program("Live NBA: Detroit Pistons at Los Angeles Lakers", 16.0, 18.5, "5"),
    )
    val result = assertNotNull(games("basketball", rows))
    assertEquals(listOf("NBA", "WNBA", "NCAAB", "BASKETBALL"), result.sections.map { it.id })
    assertEquals(listOf(1, 1, 1, 1), result.sections.map { it.hits.size })
    assertEquals(2, result.sections.first().hits.first().channels.size)
    assertEquals("Norwood vs Truro", result.sections.last().hits.first().title)
    assertEquals(listOf("WNBA"), games("wnba", rows)?.sections?.map { it.id })
    assertEquals(listOf("NBA"), games("nba", rows)?.sections?.map { it.id })
  }

  @Test
  fun `a live competition leads upcoming leagues`() {
    val result = games("basketball", listOf(
      program("Pistons at Lakers", 16.0, 18.5, "1"),
      program("Live WNBA: Indiana Fever at New York Liberty", -1.0, 1.0, "2"),
      program("Kings at Spurs", 14.0, 16.5, "3"),
    ))
    assertEquals(listOf("WNBA", "NBA"), result?.sections?.map { it.id })
    assertEquals(listOf<String?>("Kings at Spurs", "Pistons at Lakers"), result?.sections?.last()?.hits?.map { it.title })
  }

  @Test
  fun `soccer keeps cup games out of domestic leagues`() {
    val result = games("soccer", listOf(
      program("Live FA Cup: Everton v Brentford", 1.0, 3.0, "1"),
      program("Live UEFA Champions League: Arsenal v Chelsea", 2.0, 4.0, "2"),
      program("Live Premier League: Leeds v Liverpool", 3.0, 5.0, "3"),
    ))
    assertEquals(listOf("EPL", "UCL", "SOCCER"), result?.sections?.map { it.id })
    assertEquals(listOf(1, 1, 1), result?.sections?.map { it.hits.size })
  }

  @Test
  fun `a game needs no league in its name`() {
    val found = games("nba", listOf(
      program("Pistons at Lakers", 16.0, 18.5, "1"), program("NBA Basketball", 16.0, 18.5, "2", episode = "Detroit Pistons at Los Angeles Lakers"),
      program("Kings at Spurs", 14.0, 16.5, "3"), program("Flyers at Penguins", 14.0, 16.5, "1"), program("NBA Tonight", 13.0, 14.0, "2"),
    ))
    // by the clock, and one row for the two channels.
    assertEquals(listOf<String?>("Kings at Spurs", "Pistons at Lakers"), titles(found))
    assertEquals(2, found?.hits?.last()?.channels?.size)
    assertNull(games("nfl", listOf(program("Pistons at Lakers", 16.0, 18.5, "1"))))
  }

  @Test
  fun `what is on comes first`() {
    val found = games("nba", listOf(program("Pistons at Lakers ᴸᶦᵛᵉ", -1.0, 1.5, "1"), program("Kings at Spurs", 14.0, 16.5, "2"), program("Hawks at Magic", 13.0, 15.5, "3")))
    assertEquals(listOf<String?>("Pistons at Lakers", "Hawks at Magic", "Kings at Spurs"), titles(found))
    assertEquals(listOf(false, true, true), found?.hits?.map { it.isLater })
  }

  @Test
  fun `a replay is no game`() {
    // the game of tonight again at noon the next day.
    assertEquals(1, games("nba", listOf(program("Pistons at Lakers", 16.0, 18.5, "1"), program("Pistons at Lakers", 33.0, 35.5, "2")))?.hits?.size)
    // at night, in half an hour, only far from home, and with the word for it.
    for (replay in listOf(
      program("Pistons at Lakers", 1.0, 3.5, "1"), program("Pistons at Lakers", 16.0, 16.5, "1"), program("Pistons at Lakers", 16.0, 18.5, "4"),
      program("Pistons at Lakers (Replay)", 16.0, 18.5, "1"),
    )) assertNull(games("nba", listOf(replay)), replay.id)
    // a station shows old games of colleges all day, and three channels at one time do not.
    assertNull(games("college football", listOf(program("College Football: Arkansas vs. Florida", 16.0, 19.0, "1"))))
    assertEquals(1, games("college football", listOf("1", "2", "3").map { program("College Football: Arkansas vs. Florida", 16.0, 19.0, it) })?.hits?.size)
  }

  @Test
  fun `a feed that ended makes the next showing a replay`() {
    val game = program("Pistons at Lakers", 14.0, 16.5, "1")
    assertEquals(1, games("nba", listOf(game))?.hits?.size)
    assertNull(games("nba", listOf(game), names = stations + "End | Pistons vs. Lakers | all | 15-01-2027 | 01:00 (GMT)"))
  }

  @Test
  fun `a league has its games apart`(): Unit = runBlocking {
    val (_, index) = index(listOf("US: NBA Extra") + stations, listOf(
      program("NBA: Pistons at Lakers ᴸᶦᵛᵉ", -1.0, 1.5, "2"), program("NBA: Hawks at Magic", 1.0, 1.5, "3"), program("NBA Tonight", -1.0, 1.0, "4"),
    ))
    val league = assertNotNull(SportsLeague.named("nba"))
    val all = index.search("nba", emptySet(), emptySet(), now).grouped(now)
    val games = assertNotNull(LiveLeagueGames(league, index.games(league, emptySet(), emptySet(), now).grouped(now), now))
    val rest = all.without(games)
    assertEquals(listOf<String?>("NBA Tonight"), rest.airing.map { it.title })
    // the short one of tonight is a replay. it stays in the full list, and not in the few rows.
    assertEquals(listOf<String?>("Hawks at Magic"), rest.later.map { it.title })
    assertFalse("Hawks at Magic" in rest.best(3, now, besides = league).map { it.title })
    assertTrue("Hawks at Magic" in rest.best(3, now).map { it.title })
  }
}

class LiveLeagueStoreTests {
  @Test
  fun `sports store updates as the guide loads`() = runBlocking {
    for (hasGames in listOf(true, false)) {
      val server = LeagueServer(stations, if (hasGames) listOf(program("Live Pistons at Lakers", -1.0, 1.0, "1")) else emptyList())
      val store = LiveSearchStore(server, LiveSearchIndex(server), settle = 1.milliseconds)
      val schedule = withTimeout(2_000) { store.searchSports(emptySet(), emptySet()) { now }.first() }
      assertEquals(if (hasGames) listOf("BASKETBALL") else emptyList(), schedule.sports.map { it.id })
      assertTrue(store.results.value.isEmpty && store.games.value == null)
    }
  }

  private suspend fun until(condition: () -> Boolean) {
    repeat(400) { if (!condition()) delay(5) }
  }

  @Test
  fun `the games come with the rows and go with the search`(): Unit = runBlocking {
    val (server, index) = index(listOf("US: NBA Extra") + stations, listOf(program("Pistons at Lakers ᴸᶦᵛᵉ", -1.0, 1.5, "2")))
    val store = LiveSearchStore(server, index, settle = 20.milliseconds)
    for ((term, leagues, count) in listOf(Triple("nba", true, 1), Triple("nba", false, null), Triple("nba tv", true, null))) {
      val task = launch { store.search(term, emptySet(), emptySet(), leagues = leagues) { now } }
      until { store.results.value.term == term && store.games.value?.hits?.size == count }
      assertEquals(count, store.games.value?.hits?.size, "$term $leagues")
      assertFalse(store.isWaiting.value)
      task.cancelAndJoin()
    }
    val task = launch { store.search("nba", emptySet(), emptySet(), leagues = true) { now } }
    until { store.games.value != null && store.results.value.term == "nba" }
    assertEquals(listOf("1"), store.results.value.channels.map { it.channel.id })
    task.cancelAndJoin()
    store.search("", emptySet(), emptySet(), leagues = true)
    assertTrue(store.games.value == null && store.results.value.isEmpty)
  }
}
