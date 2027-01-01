package app.navigator.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

// parity: search.live-games
/**
 * A game, a match or a fight, with every channel that has it. It goes with
 * its first channel ([LiveChannel.game]), so a viewer opens a game and not a
 * station, and changes the channel in the player.
 */
public data class LiveGame(
  /** "Pistons at Lakers". */
  val title: String,
  val sides: List<Side>,
  /** The one to open first is first. */
  val channels: List<LiveChannel>,
  /** When a feed for this one game says that it starts, as the provider wrote it: "10pm". */
  // the time zone is the provider's, so it cannot be turned into a time of the viewer.
  val clock: String? = null,
  /** The day of the feed, when it is not today. */
  val day: LocalDate? = null,
  /** The same as a time of the viewer, when the feed says of which country its clock is: "7:00PM ET". */
  val start: Instant? = null,
  /** A guide says that it is no replay: "Los Angeles Lakers @ Memphis Grizzlies ᴸᶦᵛᵉ". */
  internal val isLive: Boolean = false,
  /** The middle of its program. */
  internal val middle: Instant? = null,
  internal val matchup: LiveMatchup? = null,
) {
  /** One side, as its art shows it. */
  public data class Side(
    val name: String,
    /** Null for a side that the app has no colors for. */
    val team: SportsTeam?,
  )

  internal constructor(
    matchup: LiveMatchup, channels: List<LiveChannel>, program: LiveProgram? = null, clock: String? = null, day: LocalDate? = null, start: Instant? = null,
    isLive: Boolean = false,
  ) : this(
    title = matchup.title,
    sides = listOf(matchup.first, matchup.second).map { Side(it.name, it.team) },
    channels = channels, clock = clock, day = day, start = start, isLive = isLive,
    middle = program?.let { it.start.plus(Duration.between(it.start, it.end).dividedBy(2)) },
    matchup = matchup,
  )

  /** One of its sides is a team that the viewer typed, by any of its names. */
  internal fun hasTeam(query: LiveQuery): Boolean =
    sides.any { side -> query.fit(side.name) != null || side.team?.let { query.fit(it.name) != null || it in query.teams } == true }

  /** Whether a program on one of its channels is this game, and not the show before or after it. */
  // channels start and end a game at different times, but most have it on in the middle. one that gives it less time,
  // or cuts it into parts, still has the teams in its words.
  public fun isShown(by: LiveProgram): Boolean {
    if (middle == null || by.isAiring(middle)) return true
    if (matchup == null || LiveEventName.notice(by.name) != null) return false
    val year = by.start.atZone(ZoneId.systemDefault()).year
    return LiveMatchup.read(by, year) { text, isFeed -> LiveMatchup(text, isFeed, year) }?.isSame(matchup) == true
  }

  /** The viewer can choose where to watch it. */
  public val isOnSeveral: Boolean get() = channels.size > 1
}

/** What it is called in a list: the game that it stands for, or its own name. */
public val LiveChannel.rowName: String get() = game?.title ?: name

/** The channel itself, without a game. */
public val LiveChannel.station: LiveChannel get() = game?.channels?.firstOrNull() ?: this

/** Its name beside a game's title. A feed for the game has the game in its name again: "NHL 11: 10pm Red Wings @ Kings". */
public val LiveChannel.feedName: String
  get() {
    // "MAPLE+ 10 :" is waiting for the name of its next event.
    val whole = name.trim(*feedMarks).ifEmpty { name }
    val game = feedGame.find(name)?.range ?: return whole
    val marks = feedMark.findAll(name).toList()
    val mark = marks.lastOrNull { it.range.last < game.first } ?: return whole
    var feed = name.substring(0, mark.range.first).trim(*feedMarks)
    // "CA (MAPLE+ 036) | NCAA Men`s Basketball: Utah State vs Vanderbilt". the number says which feed it is, and the crests say the sport.
    while ('|' in feed && feed.substringAfterLast('|').none(Char::isDigit) && feed.substringBeforeLast('|').any(Char::isDigit)) {
      feed = feed.substringBeforeLast('|').trim(*feedMarks)
    }
    // "Next | Bucks vs. Bulls | 30-12-2026 | ES: SOCCER PPV 3" has its own name at the end.
    if (feed.isNotEmpty() && feed.lowercase(Locale.ROOT) !in feedStates) return feed
    val last = marks.lastOrNull { '|' in it.value }?.range?.takeIf { it.first > game.last } ?: return whole
    return name.substring(last.last + 1).trim(*feedMarks).ifEmpty { whole }
  }

private val feedMarks = charArrayOf(' ', '|', ':', '-')
private val feedStates = setOf("next", "live", "end")
private val feedGame = Regex(" (?:vs?\\.?|@|at) ", RegexOption.IGNORE_CASE)
private val feedMark = Regex("\\s*\\||:\\s+")

/** The version of each channel of a game to open. The viewer's own choice for a channel holds here too. */
public fun LiveChannel.gameVersions(chosen: (LiveChannel) -> String?): List<LiveChannel> = game?.channels.orEmpty().map { channel ->
  val choice = chosen(channel)
  channel.versions.firstOrNull { it.id == choice } ?: channel.bestFirst[0]
}

/** The same with one row for each game, in the place of its first channel. */
// the parts stay apart: a channel that starts the game in an hour does not show it now.
internal fun LiveSearchResults.grouped(now: Instant = Instant.now(), home: Locale = Locale.getDefault(), zone: ZoneId = ZoneId.systemDefault()): LiveSearchResults {
  val query = LiveQuery(term)
  val dates = LiveEventName(now)
  val onNow = ArrayList<GameEntry>()
  val next = ArrayList<GameEntry>()
  val named = ArrayList<GameEntry>()
  fun add(hit: LiveSearchHit, matchup: LiveMatchup?, to: MutableList<GameEntry>) {
    val program = hit.program
    val entry = if (matchup == null || program == null) null else to.firstOrNull { it.has(matchup, program) }
    if (entry == null) to.add(GameEntry(hit, matchup)) else entry.add(hit, matchup!!)
  }

  val (notes, shows) = airing.partition { it.notice != null }
  for (hit in shows) add(hit, hit.matchup, onNow)
  for (hit in later) add(hit, hit.matchup, next)
  // a note such as "Next Game: Pistons @ Warriors" is not on now. its channel is one for that game.
  for (hit in channels + notes.map { it.asFeed }) {
    // "NordNet - Lakers" with the game that the viewer looks for.
    val program = hit.channel.current
    if (hit.airs != null && program != null) {
      val entry = onNow.firstOrNull { it.has(hit.airs, program) }
      if (entry != null) {
        entry.add(hit, hit.airs)
        // the channel that the viewer named keeps its own row too.
        if (!hit.isNamesake) continue
      } else if (!hit.isNamesake && query?.fit(hit.airs.title) != null) {
        add(LiveSearchHit(hit.channel, program = program, matchup = hit.airs), hit.airs, onNow)
        continue
      }
    }
    val game = hit.matchup
    if (hit.airs != null || game == null) {
      named.add(GameEntry(hit, null))
      continue
    }
    // a provider's feed for one game: "NHL 11: 10pm Red Wings @ Kings".
    val name = hit.notice ?: hit.channel.serverName
    // the channel that the viewer named keeps its own row here too.
    if (hit.isNamesake && hit.notice != null) named.add(GameEntry(LiveSearchHit(hit.channel, isNamesake = true), null))
    val day = dates.date(name)
    val start = dates.start(name)
    val entry = onNow.firstOrNull { it.has(game, name, dates) } ?: next.firstOrNull { it.has(game, name, dates) }
      ?: named.firstOrNull { it.has(game, day ?: dates.today, start, dates.today) }
    if (entry == null) named.add(GameEntry(hit, game, day, start)) else entry.add(hit, game)
  }
  val today = now.atZone(zone).toLocalDate()
  fun rows(entries: List<GameEntry>): List<LiveSearchHit> {
    val (mentions, names) = entries.map { it.row(query, dates, today, home) }.partition { it.isMention }
    // a game that only a description names has the word in its title now, so it is no longer among the last.
    return names + mentions
  }
  // one feed of a game can say when it started. four hours later the others are silent too.
  named.removeAll { entry ->
    entry.matchup != null && entry.matchup?.sport != LiveSport.cricket && entry.hits.any { hit ->
      hit.airs == null && dates.start(hit.channel.serverName)?.let { it < now.minusSeconds(4 * 3600) } == true
    }
  }
  val airing = rows(onNow)
  val later = rows(next)
  val isTeam = query != null && query.hasWords && query.isTeam()
  return copy(home = home, airing = airing, later = later, channels = rows(named), hasTeamGame = isTeam && (airing + later).any { it.hasWholeTeam(query!!) })
    .let { it.copy(ranking = it.ranked(now)) }
}

internal val LiveProgram.isMarkedLive: Boolean
  get() = liveMark.containsMatchIn(name) || episodeTitle?.let(liveMark::containsMatchIn) == true

private val liveMark = Regex("ᴸᶦᵛᵉ|\\blive\\b", RegexOption.IGNORE_CASE)

/** The hits that are one row. */
private class GameEntry(
  hit: LiveSearchHit,
  var matchup: LiveMatchup?,
  /** The day of a feed, in days since 1970. Null for one that does not say. */
  val day: Int? = null,
  /** When its first feed starts. */
  val start: Instant? = null,
) {
  val hits = arrayListOf(hit)

  /** One more channel, and its name for the game when that one tells who the teams are. */
  fun add(hit: LiveSearchHit, game: LiveMatchup) {
    hits.add(hit)
    // and "Spurs at Bucks" says more than "Bucks vs Spurs".
    if (matchup?.let { !it.hasTeams || (game.isAt && !it.isAt) } == true && game.hasTeams) matchup = game
  }

  fun has(other: LiveMatchup): Boolean = matchup?.isSame(other) == true

  /** The same game at the same time. A replay at night is another row. */
  fun has(other: LiveMatchup, program: LiveProgram): Boolean {
    val own = hits[0].program ?: return false
    // a guide can have the two minutes before a game as a program of their own.
    val gap = if (minOf(Duration.between(own.start, own.end), Duration.between(program.start, program.end)) < Duration.ofMinutes(30)) 900L else 0L
    return own.start < program.end.plusSeconds(gap) && program.start < own.end.plusSeconds(gap) && has(other)
  }

  /** The same game in two feeds. */
  // half past four in los angeles is the next day in london, so the date alone would make two rows of it.
  fun has(other: LiveMatchup, day: Int, start: Instant?, today: Int): Boolean {
    if (!has(other)) return false
    if (this.start != null && start != null) return Duration.between(this.start, start).abs() <= Duration.ofHours(4)
    return (this.day ?: today) == day
  }

  /** The game of a feed for one event. */
  fun has(other: LiveMatchup, name: String, dates: LiveEventName): Boolean {
    val own = hits[0].program ?: return false
    return has(other) && dates.isNear(name, own.start)
  }

  fun row(query: LiveQuery?, dates: LiveEventName, today: LocalDate, home: Locale): LiveSearchHit {
    val matchup = matchup ?: return hits[0]
    // a station first. a feed for the game can be silent until it starts. and a guide can have one game on forty
    // empty feeds, "MAPLE+ 10" to "MAPLE+ 50", so those are the last ones to try.
    fun kind(hit: LiveSearchHit) = if (hit.program == null && hit.airs == null) 1 else if (hit.channel.identity.startsWith("id:")) 2 else 0
    // the viewer's own channels lead, and of one kind the ones from home with the best picture.
    val sorted = hits.distinctBy { it.channel.identity }
      .sortedWith(
        compareBy<LiveSearchHit> { !it.channel.hasFavorite }.thenBy(::kind).thenBy { it.channel.country(home) != null }
          .thenByDescending { it.channel.bestFirst.first().quality.rank },
      )
    // most of those feeds stay empty, and "62 channels" would be 18 and 44 of one kind. a few are enough when there is nothing else.
    val slots = sorted.filter { !it.channel.hasFavorite && kind(it) == 2 }.groupBy { hit -> hit.channel.serverName.filterNot(Char::isDigit) }
      .values.filter { it.size > 3 }.flatten().toSet()
    val channels = (sorted - slots).ifEmpty { sorted.take(3) }
      .map { if (it.notice == null) it.channel else it.channel.copy(current = null) }
    // the game itself says when it starts, and not the minutes before it.
    val first = hits.takeIf { it[0].isLater }?.firstOrNull { hit -> hit.program?.let { Duration.between(it.start, it.end) >= Duration.ofMinutes(30) } == true } ?: hits[0]
    val program = first.program?.let { program ->
      val start = (if (first.isLater) start(program, dates) else null) ?: return@let program
      program.copy(start = start, end = program.end.plus(Duration.between(program.start, start)))
    }
    val game = LiveGame(
      matchup, channels, program,
      clock = if (program == null) matchup.clock else null,
      day = day?.let { LocalDate.ofEpochDay(it.toLong()) }?.takeIf { it > today },
      start = if (program == null) start(null, dates) else null,
      isLive = hits.any { hit -> hit.program?.isMarkedLive == true },
    )
    // "florida gators" is only in the description of "Florida vs Arkansas", and still that game is what the viewer wants.
    val isNamed = query != null && (query.fit(game.title) != null || game.hasTeam(query))
    return first.copy(program = program).showing(game, isMention = hits.all { it.isMention } && !isNamed)
  }

  /** When the game starts, as most of its channels say. Null when that is what the program says too. */
  // a guide can have the wrong time zone, and then the viewer comes an hour late. a show before the game is a smaller difference.
  private fun start(program: LiveProgram?, dates: LiveEventName): Instant? {
    val feeds = HashSet<String>()
    val votes = HashMap<Instant, Int>()
    for (hit in hits) {
      val name = hit.notice ?: hit.channel.serverName
      val start = hit.program?.start ?: (if (feeds.add(name)) dates.start(name) else null) ?: continue
      votes[start] = (votes[start] ?: 0) + 1
    }
    if (program != null) {
      val own = votes[program.start] ?: 0
      votes.entries.removeAll { (start, count) -> count <= own || Duration.between(start, program.start).abs() < Duration.ofMinutes(30) }
    }
    // one against one: who comes early misses nothing.
    return votes.entries.sortedBy { it.key }.maxByOrNull { it.value }?.key
  }
}

/** The day in a feed's name, in days since 1970. */
internal fun LiveEventName.date(name: String): Int? = away(name)?.let { today + it }

private val hourOfDay = Regex("20[0-9]{2}-[0-9]{2}-[0-9]{2} ([0-9]{2}):")

/** Whether a feed's name has the time of a program that starts then. A name without a day counts. */
// the name has the clock of America or of Europe and does not say which, and a program can start before its game.
internal fun LiveEventName.isNear(name: String, start: Instant): Boolean {
  start(name)?.let { return kotlin.math.abs(it.epochSecond - start.epochSecond) <= 4 * 3600 }
  val first = (date(name) ?: return true) * 86_400L
  val hour = hourOfDay.find(name)?.groupValues?.get(1)?.toLong()
  val from = if (hour == null) first else first + hour * 3600
  val to = if (hour == null) first + 86_400 else from
  return from <= start.epochSecond + 4 * 3600 && to >= start.epochSecond - 10 * 3600
}

private val zoneFirst = Regex("// ?(UK|ET) [a-z]{3} ([0-9]{1,2} [a-z]{3})[a-z]* ([0-9]{1,2})(?::([0-9]{2}))? ?([ap])m", RegexOption.IGNORE_CASE)
private val zoneLast = Regex(
  "\\b([0-9]{1,2})(?::([0-9]{2}))?(?::[0-9]{2})? ?([ap])m \\(?(ET|EST|EDT|CT|CST|CDT|MT|MST|PT|PST|PDT|UK|GMT|BST|UTC|CET|CEST)\\b", RegexOption.IGNORE_CASE,
)

// the feeds of one country have its clock. canada's sports channels go by toronto's.
private val zoneCountry = Regex("^\\W*(USA?|CA|UK)\\b.*20[0-9]{2}-[0-9]{2}-[0-9]{2} ([0-9]{2}):([0-9]{2}):[0-9]{2}")

// "Hawks vs. Spurs | 30-12-2026 | 01:00 (GMT)" says gmt and has the clock of paris: the game is at seven in new york.
private val zoneWrong = Regex("\\b[0-9]{2}-[0-9]{2}-20[0-9]{2} \\| ([0-9]{2}):([0-9]{2}) \\(GMT\\)")

/**
 * When a feed starts, if its name says of which country its clock is: "Dec 28 6:30PM ET", "// UK Thu 14 Jan 7:45pm // ET Thu 14 Jan 2:45pm",
 * "US (VORN+ 288) | Vanderbilt vs. Tulane (2026-12-31 19:30:00)".
 */
// on a phone in Los Angeles, "7:00pm" for a game at four is worse than no time at all.
internal fun LiveEventName.start(name: String): Instant? {
  val first = zoneFirst.find(name)?.groupValues
  val last = if (first == null) zoneLast.find(name)?.groupValues else null
  if (first == null && last == null) {
    val (country, hour, minute) = zoneCountry.find(name)?.destructured?.toList()
      ?: zoneWrong.find(name)?.destructured?.toList()?.let { listOf("") + it }
      ?: return null
    val day = date(name)?.takeIf { hour.toInt() < 24 } ?: return null
    val time = LocalDate.ofEpochDay(day.toLong()).atTime(hour.toInt(), minute.toInt().coerceAtMost(59))
    return time.atZone(ZoneId.of(if (country.isEmpty()) "Europe/Paris" else if (country == "UK") "Europe/London" else "America/New_York")).toInstant()
  }
  val day = (if (first != null) date(first[2]) else date(name) ?: today) ?: return null
  val (hour, minute, half) = first?.drop(3) ?: last!!.drop(1)
  val zone = when (val zone = (first?.get(1) ?: last!![4]).uppercase(Locale.ROOT)) {
    "UK", "BST" -> "Europe/London"
    "GMT", "UTC" -> "GMT"
    "CET", "CEST" -> "Europe/Paris"
    else -> when (zone[0]) {
      'E' -> "America/New_York"
      'C' -> "America/Chicago"
      'M' -> "America/Denver"
      else -> "America/Los_Angeles"
    }
  }
  if (hour.toInt() !in 1..12) return null
  val hours = hour.toInt() % 12 + if (half.lowercase(Locale.ROOT) == "p") 12 else 0
  val time = LocalDate.ofEpochDay(day.toLong()).atStartOfDay().plusHours(hours.toLong()).plusMinutes(minute.toLongOrNull() ?: 0)
  return time.atZone(ZoneId.of(zone)).toInstant()
}
