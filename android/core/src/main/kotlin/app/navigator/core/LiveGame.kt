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
  /** "Rockets at Lakers". */
  val title: String,
  val sides: List<Side>,
  /** The one to open first is first. */
  val channels: List<LiveChannel>,
  /** When a feed for this one game says that it starts, as the provider wrote it: "10pm". */
  // the time zone is the provider's, so it cannot be turned into a time of the viewer.
  val clock: String? = null,
  /** The day of the feed, when it is not today. */
  val day: LocalDate? = null,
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

  internal constructor(matchup: LiveMatchup, channels: List<LiveChannel>, program: LiveProgram? = null, clock: String? = null, day: LocalDate? = null) : this(
    title = matchup.title,
    sides = listOf(matchup.first, matchup.second).map { Side(it.name, it.team) },
    channels = channels, clock = clock, day = day,
    middle = program?.let { it.start.plus(Duration.between(it.start, it.end).dividedBy(2)) },
    matchup = matchup,
  )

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

/** Its name beside a game's title. A feed for the game has the game in its name again: "NHL 05: 10pm Maple Leafs @ Kings". */
public val LiveChannel.feedName: String
  get() {
    // "TSN+ 10 :" is waiting for the name of its next event.
    val whole = name.trim(*feedMarks).ifEmpty { name }
    val game = feedGame.find(name)?.range ?: return whole
    val marks = feedMark.findAll(name).toList()
    val mark = marks.lastOrNull { it.range.last < game.first } ?: return whole
    val feed = name.substring(0, mark.range.first).trim(*feedMarks)
    // "Next | Wizards vs. Raptors | 30-12-2026 | ES: SOCCER PPV 8" has its own name at the end.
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
  // a note such as "Next Game: Rockets @ Warriors" is not on now. its channel is one for that game.
  for (hit in channels + notes.map { it.asFeed }) {
    // "Sportsnet - Lakers" with the game that the viewer looks for.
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
    // a provider's feed for one game: "NHL 05: 10pm Maple Leafs @ Kings".
    val name = hit.notice ?: hit.channel.serverName
    // the channel that the viewer named keeps its own row here too.
    if (hit.isNamesake && hit.notice != null) named.add(GameEntry(LiveSearchHit(hit.channel, isNamesake = true), null))
    val day = dates.date(name)
    val entry = onNow.firstOrNull { it.has(game, name, dates) } ?: next.firstOrNull { it.has(game, name, dates) }
      ?: named.firstOrNull { it.has(game) && it.day == day }
    if (entry == null) named.add(GameEntry(hit, game, day)) else entry.add(hit, game)
  }
  val today = now.atZone(zone).toLocalDate()
  fun rows(entries: List<GameEntry>): List<LiveSearchHit> {
    val (mentions, names) = entries.map { it.row(query, today, home) }.partition { it.isMention }
    // a game that only a description names has the word in its title now, so it is no longer among the last.
    return names + mentions
  }
  return copy(airing = rows(onNow), later = rows(next), channels = rows(named))
}

/** The hits that are one row. */
private class GameEntry(
  hit: LiveSearchHit,
  var matchup: LiveMatchup?,
  /** The day of a feed, in days since 1970. Null for one that does not say. */
  val day: Int? = null,
) {
  val hits = arrayListOf(hit)

  /** One more channel, and its name for the game when that one tells who the teams are. */
  fun add(hit: LiveSearchHit, game: LiveMatchup) {
    hits.add(hit)
    if (matchup?.hasTeams == false && game.hasTeams) matchup = game
  }

  fun has(other: LiveMatchup): Boolean = matchup?.isSame(other) == true

  /** The same game at the same time. A replay at night is another row. */
  fun has(other: LiveMatchup, program: LiveProgram): Boolean {
    val own = hits[0].program ?: return false
    return own.start < program.end && program.start < own.end && has(other)
  }

  /** The game of a feed for one event. */
  fun has(other: LiveMatchup, name: String, dates: LiveEventName): Boolean {
    val own = hits[0].program ?: return false
    return has(other) && dates.isNear(name, own.start)
  }

  fun row(query: LiveQuery?, today: LocalDate, home: Locale): LiveSearchHit {
    val matchup = matchup ?: return hits[0]
    // a station first. a feed for the game can be silent until it starts. and a guide can have one game on forty
    // empty feeds, "TSN+ 10" to "TSN+ 50", so those are the last ones to try.
    fun kind(hit: LiveSearchHit) = if (hit.program == null && hit.airs == null) 1 else if (hit.channel.identity.startsWith("id:")) 2 else 0
    // the viewer's own channels lead, and of one kind the ones from home with the best picture.
    val channels = hits.distinctBy { it.channel.identity }
      .sortedWith(
        compareBy<LiveSearchHit> { !it.channel.hasFavorite }.thenBy(::kind).thenBy { it.channel.country(home) != null }
          .thenByDescending { it.channel.bestFirst.first().quality.rank },
      )
      .map { if (it.notice == null) it.channel else it.channel.copy(current = null) }
    val program = hits[0].program
    val game = LiveGame(
      matchup, channels, program,
      clock = if (program == null) matchup.clock else null,
      day = day?.let { LocalDate.ofEpochDay(it.toLong()) }?.takeIf { it > today },
    )
    return hits[0].showing(game, isMention = hits.all { it.isMention } && query?.fit(game.title) == null)
  }
}

/** The day in a feed's name, in days since 1970. */
internal fun LiveEventName.date(name: String): Int? = away(name)?.let { today + it }

private val hourOfDay = Regex("20[0-9]{2}-[0-9]{2}-[0-9]{2} ([0-9]{2}):")

/** Whether a feed's name has the time of a program that starts then. A name without a day counts. */
// the name has the clock of America or of Europe and does not say which, and a program can start before its game.
internal fun LiveEventName.isNear(name: String, start: Instant): Boolean {
  val first = (date(name) ?: return true) * 86_400L
  val hour = hourOfDay.find(name)?.groupValues?.get(1)?.toLong()
  val from = if (hour == null) first else first + hour * 3600
  val to = if (hour == null) first + 86_400 else from
  return from <= start.epochSecond + 4 * 3600 && to >= start.epochSecond - 10 * 3600
}
