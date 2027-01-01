package app.navigator.core

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

// parity: search.order
/**
 * How good an answer a row of live TV is, in points. How well the name fits
 * counts most, then when it is on, and then what kind of row it is.
 */
internal class LiveSearchScore(results: LiveSearchResults, private val query: LiveQuery?, private val now: Instant) {
  private val home = results.home

  /** The viewer typed the whole name of a team that plays, so "Heatherton" is no answer to "heat". */
  val isTeam: Boolean = query?.isTeam() == true && (results.airing + results.later).any { it.hasWholeTeam(query) }

  /** A guide marks a game of this team as live. */
  private val hasLive = (results.airing + results.later).any { it.isGame(query) && it.channel.game?.isLive == true }

  fun points(hit: LiveSearchHit): Double {
    var points = fit(hit) + time(hit)
    if (hit.channel.hasFavorite) points += 10
    if (hit.isNamesake && isSure(hit)) points += 30
    if (hit.isRecap) points -= 35
    val game = hit.channel.game
    if (game == null) {
      // who types a team wants its games more than a channel with its name.
      if (hit.program == null && isTeam) points -= 10
      // ten countries have a Discovery.
      if (hit.channel.isAbroad(home)) points -= 20
      return points
    }
    if (isSure(hit) && hit.isGame(query)) points += 28
    // no guide says "replay". but when one marks another game as live and this one is on a channel or two, it can be one.
    // a game that many channels have is real without the mark.
    if (hasLive && !game.isLive && game.channels.size < 3) points -= 15
    return points
  }

  // "hawks" is also in "Seahawks", and "blue jackets" in the Blue Devils and the Yellow Jackets.
  private fun isSure(hit: LiveSearchHit): Boolean = if (isTeam) hit.isWhole(query!!) else hit.isCalled(query)

  private fun fit(hit: LiveSearchHit): Double {
    if (!isSure(hit)) return 30.0
    if (query == null || hit.isGame(query)) return 100.0
    val names = hit.title?.let { listOf(it, hit.program?.name ?: it) } ?: listOf(hit.channel.name, hit.channel.plainName, hit.channel.serverName)
    return when (names.mapNotNull { query.fit(it) }.minOrNull()) {
      LiveQuery.Fit.exact -> 100.0
      LiveQuery.Fit.start -> 90.0
      LiveQuery.Fit.word -> 80.0
      else -> 70.0
    }
  }

  /** 60 for what is on, and 24 to 0 for a later start in the next two days, so an earlier game is before a later one. */
  private fun time(hit: LiveSearchHit): Double {
    // the channel has nothing now, so it comes after everything.
    if (hit.isIdle) return -90.0
    val program = hit.program
    // what ends in a moment is as good as over.
    if (program != null && !hit.isLater) return if (Duration.between(now, program.end) < Duration.ofMinutes(5)) 50.0 else 60.0
    val game = hit.channel.game
    if (program == null && game == null) {
      val current = hit.channel.current ?: return 12.0
      // "NFL Football" on NFL Network. "VORN Vandaag" on the VORN of the Netherlands is no better than the one at home.
      return if (query?.fit(current.name) != null && !hit.channel.isAbroad(home)) 40.0 else 24.0
    }
    // a feed for one game keeps its name after the game, with "No event today" on it.
    if (program == null && hit.channel.current?.let { LiveEventName.isFree(it.name) } == true) return -30.0
    val start = program?.start ?: game?.start ?: game?.day?.atStartOfDay(ZoneId.systemDefault())?.toInstant() ?: return 12.0
    return 24 * (1 - Duration.between(now, start).seconds / (48 * 3600.0)).coerceIn(0.0, 1.0)
  }

  companion object {
    /** What a show or a game loses when a better row has it already. */
    const val AGAIN = 60.0
  }
}

private val recapWord = Regex("\\b(hls?|highlights?|replay|encore|classics?|rewind|compacto)\\b", RegexOption.IGNORE_CASE)
private val recapStart = Regex("^(extended )?highlights\\b", RegexOption.IGNORE_CASE)

/** A short or an old version of a game: "Football: Spurs v Sunderland Hls". */
internal val LiveSearchHit.isRecap: Boolean
  get() = program?.let { program ->
    recapWord.containsMatchIn(program.name) || program.episodeTitle?.let(recapWord::containsMatchIn) == true || program.overview?.let(recapStart::containsMatchIn) == true
  } == true
