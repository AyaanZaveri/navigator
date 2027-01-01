package app.navigator.core

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.math.sqrt

// parity: search.leagues
/** A sport, league or cup that people search for by name. */
public class SportsLeague internal constructor(
  /** Such as "NBA". */
  public val id: String,
  /** "Premier League". */
  public val name: String,
  /** Its logo, for light and for dark mode. Null when it has none. */
  public val icon: Logo?,
  public val darkIcon: Logo?,
  /** A local outline icon for a sport or competition without a logo. */
  public val sportIcon: Lucide?,
  internal val sport: LiveSport,
  /** A whole sport includes all competitions, including women's events. */
  internal val wholeSport: Boolean,
  /** The team list for a specific league, if it has one. */
  internal val teams: String?,
  /** Every name of it, as a guide can write it. */
  internal val names: List<LiveQuery>,
) {
  /** Also used when a competition's logo is unavailable in the current theme. */
  public val fallbackIcon: Lucide get() = sportIcon ?: icons[sport] ?: Lucide.trophy

  override fun equals(other: Any?): Boolean = other is SportsLeague && other.id == id

  override fun hashCode(): Int = id.hashCode()

  override fun toString(): String = id

  /** A square picture on the web, with a logo of any shape in its middle. [width] and [height] are the part of the picture that the logo fills. */
  public data class Logo internal constructor(val url: String, internal val width: Double, internal val height: Double, val monochrome: Boolean) {
    /** The size of the logo itself beside a name, and the side of its whole picture. */
    public data class Size(val width: Double, val height: Double, val side: Double)

    // a narrow logo is as high as it may be, and a wide one is lower, so that all look equally large.
    public fun size(tallest: Double): Size {
      val shape = width / height
      val tall = minOf(tallest, tallest * 0.875 / sqrt(shape))
      return Size(tall * shape, tall, tall / height)
    }

    internal companion object {
      fun of(address: String, fills: String): Logo? {
        val parts = fills.removeSuffix(" mono").split('x').mapNotNull { it.toDoubleOrNull() }
        return if (address.isEmpty() || parts.size != 2) null else Logo(address, parts[0] / 100, parts[1] / 100, fills.endsWith(" mono"))
      }
    }
  }

  // MARK: Games

  // parity: search.leagues
  internal val hasSessions: Boolean get() = sport == LiveSport.tennis || sport == LiveSport.cricket

  /** A long broadcast marked live can cover several matches without naming the players. */
  internal fun isSession(program: LiveProgram, year: Int): Boolean {
    if (!hasSessions || !program.isMarkedLive) return false
    val text = listOfNotNull(program.name, program.episodeTitle).joinToString(": ")
    return LiveMatchup.broadcastSport(text, year) == sport && (wholeSport || isNamed(text))
  }

  /** The text says that its game is one of this league. */
  internal fun isNamed(text: String): Boolean {
    if (names.none { it.isWhole(text) }) return false
    // "Women's Big Bash League" contains the entire name of the men's competition.
    return when (id) {
      "BBL" -> !womensBigBash.containsMatchIn(text)
      "NRL" -> !womensNRL.containsMatchIn(text)
      else -> true
    }
  }

  /** Check the sport and any known team list. A competition without a list also needs its name in the guide. */
  internal fun has(game: LiveMatchup): Boolean {
    if (wholeSport) return game.sport == sport
    if (game.sport != null && game.sport != sport) return false
    if (teams == null) return if (id == "UCL" || id == "UEL") !game.isWomen else game.sport == sport
    val one = game.first.team ?: return false
    if (one.league != teams || game.second.team?.league != teams) return false
    // a college has a team in each sport, so the text has to say which one plays.
    return if (one.isCollege) game.sport == sport else game.isWomen == one.isWomen
  }

  /** A discipline can also have its own promotions within a broader sport. */
  internal val competitions: List<SportsLeague>
    get() {
      val ids = when (id) {
        "MMA" -> setOf("UFC", "PFL", "BELLATOR")
        "BOXING" -> setOf("BKFC")
        else -> return if (wholeSport) all.map { it.first }.filter { !it.wholeSport && it.sport == sport } else emptyList()
      }
      return all.map { it.first }.filter { it.id in ids }
    }

  // Both Big Bash competitions share franchise marks. A grouped broadcast
  // can be represented by a channel that omitted the name of the league.
  private fun bigBash(game: LiveMatchup): Boolean =
    id == (if (game.isWomen) "WBBL" else "BBL") && game.first.team?.league == "BBL" && game.second.team?.league == "BBL"

  /** A named tournament takes precedence over the teams' usual league. */
  internal fun competition(hit: LiveSearchHit, leagues: List<SportsLeague>): SportsLeague {
    val game = hit.channel.game?.matchup
    val text = hit.program?.let { listOfNotNull(it.name, it.episodeTitle).joinToString(": ") } ?: hit.channel.serverName
    leagues.firstOrNull { league -> (game?.let(league::has) ?: league.hasSessions) && league.isNamed(text) }?.let { return it }
    if (game == null || sport == LiveSport.soccer && isCup(text)) return this
    return leagues.firstOrNull { it.bigBash(game) || (it.teams != null && it.has(game)) } ?: this
  }

  /** A quick look at a text that can stand between two sides, before the slow reading of both. */
  // reading the sides of every program takes four times as long.
  internal fun canBe(text: ByteArray, from: Int = 0, to: Int = text.size): Boolean =
    LiveMatchup.canBeGame(text, from, to) && (teams == null || SportsTeams.shared.starts[teams]?.fitTwo(text, from, to) != false)

  /**
   * The games of this league, from texts that each have a game. One text can
   * say what the others leave out: that the clubs meet in the Champions
   * League, or that this is no game of the league.
   */
  internal fun games(among: List<Pair<String, LiveMatchup>>): Set<String> {
    if (wholeSport) return among.mapNotNullTo(HashSet()) { (_, game) -> game.takeIf(::has)?.key }
    val included = competitions
    val named = HashSet<String>()
    val others = HashSet<String>()
    val all = HashSet<String>()
    for ((text, game) in among) {
      if (!has(game)) continue
      all.add(game.key)
      if (bigBash(game) || isNamed(text) || included.any { it.isNamed(text) }) named.add(game.key) else if (sport == LiveSport.soccer && isCup(text)) others.add(game.key)
    }
    return if (teams == null) named else all - (others - named)
  }

  // MARK: Proof

  /** The clock where its games are played, the hours in which they start, and the countries whose channels have them live. */
  // a channel far away can show last night's game as if it were on.
  private class Home(val zone: ZoneId, val hours: OpenEndRange<Double>, val countries: Set<String>?)

  private val home: Home by lazy {
    when (id) {
      "NBA", "WNBA", "NFL", "NHL", "MLB", "MLS", "NCAAF", "NCAAB", "NCAAH", "GLEAGUE" -> Home(ZoneId.of("America/New_York"), 9.0..<23.0, setOf("us", "ca"))
      "IPL" -> Home(ZoneId.of("Asia/Kolkata"), 13.0..<22.0, null)
      else -> Home(ZoneId.of("Europe/Paris"), 11.5..<22.5, null)
    }
  }

  /**
   * A live mark is the best sign. Without one, it is the first showing, it is
   * long, it starts when games start, and it is on many channels or on a feed
   * made for it. One station of its own country counts too, since a local
   * station often has a game alone.
   */
  internal fun proof(showing: LiveLeagueGames.Showing, isFirst: Boolean): LiveLeagueGames.Proof {
    if (showing.hit.isRecap) return LiveLeagueGames.Proof.none
    if (showing.game.isLive) return LiveLeagueGames.Proof.live
    if (!isFirst) return LiveLeagueGames.Proof.none
    val channels = showing.game.channels
    // A sport spans time zones. Use a known league's local rules when both teams belong to it.
    if (wholeSport || (teams == null && id != "UCL" && id != "UEL")) {
      val game = showing.game.matchup ?: return LiveLeagueGames.Proof.none
      val league = all.firstOrNull { (league, _) -> league.teams != null && league.has(game) }?.first
      if (league != null) return league.proof(showing, isFirst = true)
      if (showing.hit.program == null) return if (showing.start != null || channels.size > 1) LiveLeagueGames.Proof.many else LiveLeagueGames.Proof.none
      if (showing.minutes < 90) return LiveLeagueGames.Proof.none
      return if (channels.size > 2 || channels.any { it.identity.startsWith("id:") }) LiveLeagueGames.Proof.many else LiveLeagueGames.Proof.none
    }
    val isCollege = teams == "NCAA"
    // a college game often has one feed and no station. a league of pros has more, and one alone is an old game.
    val program = showing.hit.program ?: return if (isCollege || channels.size > 1) LiveLeagueGames.Proof.many else LiveLeagueGames.Proof.none
    if (showing.minutes < 90) return LiveLeagueGames.Proof.none
    if (program.start.atZone(home.zone).toLocalTime().toSecondOfDay() / 3600.0 !in home.hours) return LiveLeagueGames.Proof.none
    if (channels.any { it.identity.startsWith("id:") }) return LiveLeagueGames.Proof.many
    val countries = home.countries
    if (countries != null && channels.none { ChannelIdentity.names(it.identity)?.country in countries }) return LiveLeagueGames.Proof.none
    if (channels.size > 2) return LiveLeagueGames.Proof.many
    // the stations of colleges fill the day with old games.
    return if (countries != null && !isCollege) LiveLeagueGames.Proof.station else LiveLeagueGames.Proof.none
  }

  public companion object {
    internal val icons: Map<LiveSport, Lucide> by lazy {
      all.filter { it.first.wholeSport }.mapNotNull { (league, _) -> league.sportIcon?.let { league.sport to it } }.toMap()
    }

    private val womensBigBash = Regex("""(?i)\bwbbl\b|\bwomen['’]?s?\s+big bash\b""")
    private val womensNRL = Regex("""(?i)\bnrl\s+women['’]?s?\b""")

    internal val all: List<Pair<SportsLeague, Set<String>>> by lazy {
      NavigatorResources.text("SportsLeagues.tsv").lineSequence().filter { !it.startsWith("#") }.map { it.split('\t') }.filter {
        it.size == 6 || (it.size == 9 && it[3] != "*")
      }.map { fields ->
        val names = fields[4].split('|')
        val wholeSport = fields[3] == "*"
        SportsLeague(
          id = fields[0], name = fields[1], sport = LiveSport.valueOf(fields[2]), wholeSport = wholeSport,
          icon = if (fields.size == 9) Logo.of(fields[5], fills = fields[7]) else null,
          darkIcon = if (fields.size == 9) Logo.of(fields[6], fills = fields[8]) else null,
          sportIcon = if (fields.size == 6) Lucide.fromRawValue(fields[5]) else null,
          teams = fields[3].takeUnless { it == "-" || it == "*" }, names = names.mapNotNull { LiveQuery(it) },
        ) to names.map(SportsTeams::key).toSet()
      }.toList()
    }

    /** The words that say no more than that the viewer wants its games: "nba games tonight". */
    private val extra = setOf("game", "games", "match", "matches", "live", "today", "tonight", "tomorrow", "schedule", "scores")

    /** The words of the cups that two clubs of one league can also meet in: "FA Cup: Everton v Brentford". */
    private val cups = setOf(
      "cup", "copa", "coupe", "coppa", "pokal", "taca", "supercup", "supercopa", "supercoppa", "trophy", "champions", "europa", "conference", "friendly", "friendlies",
    )

    private fun words(text: String): List<String> = LiveQuery.words(text).map { word -> String(CharArray(word.size) { word[it].toChar() }) }

    /** The league that the viewer typed. "nba tv" is a channel, and "nba 2k" is none. */
    public fun named(term: String): SportsLeague? {
      var words = words(term)
      while (words.size > 1 && words.last() in extra) words = words.dropLast(1)
      if (words.firstOrNull() == "live") words = words.drop(1)
      val key = words.joinToString("")
      return if (key.isEmpty()) null else all.firstOrNull { key in it.second }?.first
    }

    internal fun isCup(text: String): Boolean = words(text).any { it in cups }
  }
}

// parity: search.live-games
/** For individual matches and sessions, where there are no team crests. */
public val LiveSearchHit.sportIcon: Lucide?
  get() {
    val game = channel.game
    if (game != null) return game.matchup?.sport?.let { SportsLeague.icons[it] } ?: Lucide.trophy
    val session = program?.takeIf { it.isMarkedLive } ?: return null
    return session.sessionSport(session.start.atZone(ZoneId.systemDefault()).year)?.let { SportsLeague.icons[it] }
  }

/** The games of a sport or league, with live games first. */
public data class LiveLeagueGames(
  val league: SportsLeague,
  /** One for each game. */
  val hits: List<LiveSearchHit>,
  val sections: List<Section> = listOf(Section(league, hits)),
) {
  // parity: search.leagues
  /** Each game appears under its competition, or under the sport when the competition is unknown. */
  public data class Section(val league: SportsLeague, val hits: List<LiveSearchHit>) {
    val id: String get() = league.id
  }

  /** How sure it is that a showing is the game itself. */
  internal enum class Proof { none, station, many, live }

  /** One time that a game is on. */
  internal class Showing(
    val hit: LiveSearchHit,
    val game: LiveGame,
    /** Null for a feed that does not say. */
    val start: Instant?,
    now: Instant,
  ) {
    // a feed without a clock is for a game of today.
    val time: Instant = start ?: now

    /** Zero for a feed, which is there all day. */
    val minutes: Long get() = hit.program?.let { Duration.between(it.start, it.end).toMinutes() } ?: 0
  }

  /** The same game at the same time. */
  internal fun has(hit: LiveSearchHit): Boolean {
    val game = hit.channel.game ?: return league.hasSessions && hit.program?.isMarkedLive == true &&
      hits.any { hit.program.sameSession(it.program) }
    return hits.any { own ->
      if (own.channel.game?.matchup?.key != game.matchup?.key) return@any false
      val start = hit.program?.start ?: game.start
      val known = own.program?.start ?: own.channel.game?.start
      start == null || known == null || Duration.between(known, start).abs() < Duration.ofHours(4)
    }
  }

  internal companion object {
    /** Null when no game is on or comes before the end of tomorrow. */
    operator fun invoke(league: SportsLeague, results: LiveSearchResults, now: Instant): LiveLeagueGames? {
      val zone = ZoneId.systemDefault()
      val showings = (results.airing + results.later + results.channels).mapNotNull { hit ->
        hit.channel.game?.let { game -> Showing(hit, game, hit.program?.start ?: game.start ?: game.day?.atStartOfDay(zone)?.toInstant(), now) }
      }.groupBy { it.game.matchup?.key }
      val found = ArrayList<Pair<Showing, Proof>>()
      // two teams rarely meet twice in two days, and the other showings are replays, which most guides do not mark.
      for ((key, all) in showings) {
        // the minutes before a game can be a program of their own, so only a long one makes the next ones replays.
        val first = all.filter { it.minutes >= 60 }.mapNotNull { it.start }.minOrNull()
        val isOver = key in results.overGames
        val known = all.map { it to league.proof(it, isFirst = !isOver && (first == null || Duration.between(first, it.time) < Duration.ofHours(4))) }
          .filter { it.second > Proof.none }
          .sortedWith(compareByDescending<Pair<Showing, Proof>> { it.second }.thenBy { it.first.time }.thenBy { it.first.hit.id })
        val best = known.firstOrNull() ?: continue
        val times = arrayListOf(best.first.time)
        found.add(best)
        // in baseball they do.
        for (next in known.drop(1)) {
          if (next.second != Proof.live || times.any { Duration.between(it, next.first.time).abs() < Duration.ofHours(15) }) continue
          times.add(next.first.time)
          found.add(next)
        }
      }
      data class Row(val hit: LiveSearchHit, val time: Instant, val proof: Proof)
      val rows = found.mapTo(ArrayList()) { (showing, proof) -> Row(showing.hit, showing.time, proof) }
      if (league.hasSessions) {
        // Prefer the named match to a generic listing for the same session.
        for (hit in results.airing + results.later) {
          val program = hit.program ?: continue
          if (hit.channel.game != null || hit.isRecap || rows.any { program.sameSession(it.hit.program) }) continue
          rows.add(Row(hit, program.start, Proof.live))
        }
      }
      if (rows.isEmpty()) return null
      // The title breaks ties so that rows keep their places as the guide loads.
      val order = compareBy<Row> { if (it.time > now) 2 else if (it.proof > Proof.station) 0 else 1 }
        .thenBy { it.time }.thenBy { it.hit.title }
      rows.sortWith(order)
      val hits = rows.map { it.hit }
      val leagues = league.competitions
      if (leagues.isEmpty()) return LiveLeagueGames(league, hits)
      // Keep the guide order within each section. Sections with games on now lead, then use the registry order.
      val groups = rows.groupBy { league.competition(it.hit, leagues) }
      val live = ArrayList<Section>()
      val upcoming = ArrayList<Section>()
      for (heading in leagues + league) {
        val group = groups[heading] ?: continue
        val section = Section(heading, group.map { it.hit })
        if (group.first().time <= now) live.add(section) else upcoming.add(section)
      }
      return LiveLeagueGames(league, hits, live + upcoming)
    }
  }
}

// parity: search.sports
/** A single guide snapshot for Sports. Typing and picking chips only filter these games. */
public class LiveSports internal constructor(results: LiveSearchResults, now: Instant) {
  public enum class Day { all, live, today, tomorrow }

  private class Group(val sport: SportsLeague, val league: SportsLeague, val rows: List<Pair<LiveSearchHit, String>>)

  private val groups: List<Group>

  /** The sports with games available to browse. */
  public val sports: List<SportsLeague>

  init {
    val year = now.atZone(ZoneId.systemDefault()).year
    fun sport(hit: LiveSearchHit) = hit.matchup?.sport ?: hit.program?.sessionSport(year)
    val airing = results.airing.groupBy(::sport)
    val later = results.later.groupBy(::sport)
    val feeds = results.channels.groupBy(::sport)
    // A pair of countries can play in different sports. Group channels within a sport only.
    val games = SportsLeague.all.mapNotNull { (league, _) ->
      if (!league.wholeSport) return@mapNotNull null
      val sport = league.sport
      val matches = LiveSearchResults(
        channels = feeds[sport].orEmpty(), airing = airing[sport].orEmpty(), later = later[sport].orEmpty(), overGames = results.overGames,
      )
      if (matches.isEmpty) null else LiveLeagueGames(league, matches.grouped(now), now)
    }
    sports = games.map { it.league }
    groups = games.flatMap { game ->
      game.sections.map { section ->
        val rows = section.hits.map { hit ->
          val teams = hit.channel.game?.sides.orEmpty().flatMap { listOfNotNull(it.team?.name, it.team?.code) }
          val fields = listOfNotNull(game.league.name, section.league.name, section.id, hit.title, hit.program?.name, hit.program?.episodeTitle)
          hit to (fields + teams).joinToString(" ")
        }
        Group(game.league, section.league, rows)
      }
    }
  }

  public fun sections(
    matching: String = "",
    sport: SportsLeague? = null,
    day: Day = Day.all,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
  ): List<LiveLeagueGames.Section> {
    val query = LiveQuery(matching)
    if (query == null && matching.isNotBlank()) return emptyList()
    val named = query?.let { SportsLeague.named(matching) }
    val included = named?.competitions.orEmpty()
    val tomorrow = now.atZone(zone).toLocalDate().plusDays(1)
    fun LiveSearchHit.live(): Boolean = program?.isAiring(now) ?: (channel.game?.start?.let { it <= now } == true)
    fun LiveSearchHit.fits(): Boolean {
      if (program?.isOver(now) == true) return false
      val start = program?.start ?: channel.game?.start
      val date = start?.atZone(zone)?.toLocalDate() ?: channel.game?.day
      if (date != null && date > tomorrow) return false
      return when (day) {
        Day.all -> true
        Day.live -> live()
        Day.today -> date == null || date < tomorrow
        Day.tomorrow -> date == tomorrow
      }
    }
    val live = ArrayList<LiveLeagueGames.Section>()
    val upcoming = ArrayList<LiveLeagueGames.Section>()
    val scratch = LiveQuery.Scratch()
    for (group in groups) {
      if (sport != null && sport != group.sport) continue
      if (named != null && named != group.sport && named != group.league && group.league !in included) continue
      val hits = group.rows.mapNotNull { (hit, text) ->
        if (query != null && named == null && query.fit(text, scratch = scratch) == null && !hit.isGame(query)) return@mapNotNull null
        hit.takeIf { it.fits() }
      }
      if (hits.isEmpty()) continue
      val section = LiveLeagueGames.Section(group.league, hits)
      if (hits.any { it.live() }) live.add(section) else upcoming.add(section)
    }
    return live + upcoming
  }
}

/** A long tournament broadcast may name the court or round instead of the players. */
internal fun LiveProgram.sessionSport(year: Int): LiveSport? {
  if (!isMarkedLive) return null
  val text = listOfNotNull(name, episodeTitle).joinToString(": ")
  return LiveMatchup.broadcastSport(text, year)?.takeIf { it == LiveSport.tennis || it == LiveSport.cricket }
}

/** A station can join the same broadcast late. Keep separate courts and later sessions. */
private fun LiveProgram.sameSession(other: LiveProgram?): Boolean {
  if (other == null || start >= other.end || other.start >= end) return false
  val gap = Duration.between(start, other.start).abs()
  fun key(program: LiveProgram): String {
    val name = SportsTeams.key(program.name + " " + program.episodeTitle.orEmpty())
    return when {
      "unitedcup" in name && "court" !in name -> "unitedcup"
      "bigbashleague" in name || "bbl" in name -> if ("wbbl" in name || "women" in name) "wbigbash" else "bigbash"
      else -> name
    }
  }
  val event = key(this)
  return gap <= Duration.ofMinutes(if (event.endsWith("bigbash")) 90 else 45) && event == key(other)
}

/** The rest, without the rows that the league's own part has. */
internal fun LiveSearchResults.without(games: LiveLeagueGames): LiveSearchResults = copy(
  airing = airing.filterNot(games::has),
  later = later.filterNot(games::has),
  channels = channels.filterNot(games::has),
  ranking = ranking?.let { it.copy(hits = it.hits.filterNot(games::has)) },
)
