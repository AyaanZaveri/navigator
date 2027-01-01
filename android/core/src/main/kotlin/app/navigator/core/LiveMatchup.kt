package app.navigator.core

import java.util.Locale

// parity: search.live-games
/**
 * Two sides that play each other, read from what a guide or a provider
 * writes: "NBA Basketball: Detroit Pistons at Los Angeles Lakers",
 * "PL: Nott'm Forest v Sund'land", "NHL 11: 10pm Red Wings @ Kings".
 *
 * A missed game stays a row of its own, and a wrong one puts a news show
 * under a game, so a text that is not surely a game is none.
 */
public data class LiveMatchup(
  val first: Side,
  val second: Side,
  /** The first one is the guest. */
  val isAt: Boolean,
  val sport: LiveSport?,
  val isWomen: Boolean,
  /** The time in the text, as it is written: "10pm". */
  val clock: String?,
  // Keep singles evidence separate from team IDs and the names used to group games.
  internal val tennisTour: String? = null,
  internal val tennisSingles: Boolean = false,
  // parity: search.athlete-portraits
  internal val athleteSport: String? = null,
) {
  public data class Side(
    /** As the text has it, or what the team is known as. */
    val name: String,
    val team: SportsTeam?,
    /** The words that tell it apart, in plain letters. */
    val words: Set<String>,
  ) {
    internal constructor(team: SportsTeam) : this(team.short, team, LiveQuery.words(team.name).map { word -> String(CharArray(word.size) { word[it].toChar() }) }.toSet())

    /** "LA Lakers" and "Los Angeles Lakers" are one team by the list, and "Pistons" and "Detroit Pistons" by their words. */
    internal fun isSame(other: Side): Boolean {
      if (team != null && other.team != null) return team == other.team
      return other.words.containsAll(words) || words.containsAll(other.words)
    }
  }

  /** "Pistons at Lakers", "Barcelona vs Valencia", "Chelsea vs Everton (W)". */
  // the club has one name for both of its teams, so the title has to tell which one plays.
  internal val title: String
    get() = "${first.name} ${if (isAt) "at" else "vs"} ${second.name}${if (isWomen && first.team?.isWomen != true) " (W)" else ""}"

  /** The same for each text about one game, as long as the sides have the same names. */
  internal val key: String
    get() = listOf(first, second).map { it.team?.id ?: it.words.sorted().joinToString("") }.sorted().joinToString("-", postfix = if (isWomen) "-w" else "")

  /** One of its sides is this team. */
  internal fun has(team: SportsTeam): Boolean = first.team == team || second.team == team

  /** Both sides are teams that the app knows. */
  internal val hasTeams: Boolean get() = first.team != null && second.team != null

  internal fun isSame(other: LiveMatchup): Boolean {
    if (isWomen != other.isWomen || (sport != null && other.sport != null && sport != other.sport)) return false
    return (first.isSame(other.first) && second.isSame(other.second)) || (first.isSame(other.second) && second.isSame(other.first))
  }

  public companion object {
    /** The game in a program's title, its episode's, or its description. [reader] gets a text, and whether it is only about the game. */
    internal inline fun read(program: LiveProgram, year: Int, reader: (String, Boolean) -> LiveMatchup?): LiveMatchup? {
      LiveEventName.notice(program.name)?.let { return reader(it, true) }
      // "SMU at Iowa State", and only the description says "Women's college basketball coverage."
      val name = if (program.overview?.startsWith("women", ignoreCase = true) == true) "${program.name} (W)" else program.name
      return reader(name, false)
        ?: program.episodeTitle?.let { reader("${program.name}: $it", false) }
        ?: program.overview?.let { about(program.name, it, year) }
    }

    /** Whether something in a title can stand between two sides. Quick, and wrong for many titles that are no game. */
    internal fun canBeGame(text: ByteArray, from: Int = 0, to: Int = text.size): Boolean {
      fun small(at: Int): Int = if (at < to) text[at].toInt() or 0x20 else 0
      var before = ' '.code
      for (at in from until to) {
        val letter = text[at].toInt()
        val isStart = before == ' '.code
        before = letter
        if (letter == '@'.code || (letter == '-'.code && isStart)) return true
        // "–" and "—" are three bytes.
        if (letter == 0xE2.toByte().toInt() && at + 1 < to && text[at + 1] == 0x80.toByte()) return true
        if (!isStart || at + 1 >= to) continue
        val next = text[at + 1].toInt()
        // " v ", " vs ", " v. ", " x ", " c. ", " at ", " contre ", " gegen ".
        when (letter or 0x20) {
          'v'.code -> if (next == ' '.code || next == '.'.code || small(at + 1) == 's'.code || small(at + 1) == 'e'.code) return true
          'x'.code -> if (next == ' '.code) return true
          'c'.code -> if (next == '.'.code || small(at + 1) == 'o'.code) return true
          'g'.code -> if (small(at + 1) == 'e'.code) return true
          'a'.code -> if (small(at + 1) == 't'.code && at + 2 < to && text[at + 2].toInt() == ' '.code) return true
        }
      }
      return false
    }

    /** A generic title such as "NBA Basketball" can name the teams only in its description. */
    internal fun canBeSport(text: ByteArray, from: Int, to: Int): Boolean = MatchupReader.sportStarts.fitOne(text, from, to)

    /** A live session can name the tournament or the sport without naming either side. */
    internal fun broadcastSport(text: String, year: Int): LiveSport? {
      val reader = MatchupReader(text)
      return reader.sport?.takeUnless { reader.isGuess || reader.isAbout(before = year) }
    }

    /** `isFeed` is for a channel that carries one event, so any two sides in its name play each other. */
    internal operator fun invoke(text: String, isFeed: Boolean = false, year: Int, teams: SportsTeams = SportsTeams.shared): LiveMatchup? {
      // most of a guide has none of these, and this runs for each result at each key.
      if (text.none { it == 'v' || it == 'V' || it == '@' || it == '-' || it.code >= 0x80 } && " at " !in text && " x " !in text && " c. " !in text && " gegen " !in text) return null
      return read(MatchupReader(text), MatchupReader.Mark.entries, isFeed, year, teams)
    }

    private fun read(reader: MatchupReader, marks: List<MatchupReader.Mark>, isFeed: Boolean, year: Int, teams: SportsTeams): LiveMatchup? {
      if (reader.isAbout(before = year)) return null
      // the surest mark first: "Quarterfinal at the Harvest Bowl: Memphis vs. Minnesota" has both.
      for (mark in marks) {
        for ((index, segment) in reader.segments.withIndex()) {
          val found = reader.sides(segment, mark, isFeed, teams) ?: continue
          return LiveMatchup(
            found.first, found.second, isAt = found.isAt, sport = found.sport,
            isWomen = reader.isWomen || found.first.team?.isWomen == true, clock = reader.clock,
            tennisTour = reader.tennisTour, tennisSingles = reader.tennisSingles,
            athleteSport = reader.athleteSport(index)?.takeUnless { found.isAt || found.first.team != null || found.second.team != null ||
              (mark == MatchupReader.Mark.dash && (found.first.words.size < 2 || found.second.words.size < 2)) },
          )
        }
      }
      return null
    }

    private val possessive = Regex("['’]s?$")
    private val episode = Regex("^S\\.[0-9]+ - \\S*?Ep\\.")
    private val space = Regex("\\s+")

    /** The game that a description names, for a guide that calls each one "NBA Basketball": "Brentford play host to Everton." */
    // only with a title that has nothing but the sport in it. "Around the NBA" names two teams as well.
    internal fun about(title: String, overview: String, year: Int, teams: SportsTeams = SportsTeams.shared): LiveMatchup? {
      val reader = MatchupReader(title)
      // "College Football Live" is a talk show.
      if (!reader.isGeneric || (reader.isCollege && title.endsWith("live", ignoreCase = true))) return null
      val sentence = firstSentence(overview)
      val whole = MatchupReader("$title: $sentence")
      read(whole, listOf(MatchupReader.Mark.versus), isFeed = false, year = year, teams = teams)?.let { return it }
      if (whole.isAbout(before = year)) return null
      val words = sentence.split(space).filter { it.isNotEmpty() }
      val found = ArrayList<SportsTeam>()
      var at = 0
      while (at < words.size) {
        // the longest name first: "Manchester United" and not a team called Manchester.
        val hit = (4 downTo 1).firstNotNullOfOrNull { length ->
          // a word that starts small is a word, and not the Heat or the Wild. and "Dale Flyers" are not the Flyers.
          if (at + length > words.size || words[at][0].isLowerCase() || (length == 1 && at > 0 && words[at - 1][0].isUpperCase())) return@firstNotNullOfOrNull null
          val name = words.subList(at, at + length).joinToString(" ").replace(possessive, "")
          teams.team(name, reader.sport, reader.isWomen, hasCodes = false, kind = reader.kind ?: SportsTeams.Kind.pros)
            // "in Little Rock, Arkansas" is a place, and the Arkansas Razorbacks are the team.
            ?.takeIf { !it.isCollege || SportsTeams.key(name) == SportsTeams.key(it.name) }?.let { it to length }
        }
        if (hit != null && hit.first !in found) found.add(hit.first)
        at += hit?.second ?: 1
      }
      if (found.size != 2 || found[0].sport != found[1].sport) return null
      return LiveMatchup(
        Side(found[0]), Side(found[1]), isAt = false, sport = reader.sport ?: found[0].sport,
        isWomen = reader.isWomen || found[0].isWomen, clock = null,
      )
    }

    /** Up to a dot that is not the one of "vs." or "St." */
    private fun firstSentence(text: String): String {
      val words = ArrayList<String>()
      // some guides put the episode in front of it: "S.0 - 2026-2027-Ep.Newcastle vs. Leeds".
      for (word in text.replace(episode, "").splitToSequence(space)) {
        if (word.isEmpty()) continue
        words.add(word)
        if (words.size == 60 || (word.length > 4 && word.last() in ".!?")) break
      }
      return words.joinToString(" ")
    }
  }
}

/** A word of a name, and the same in plain letters. */
private class Token(val text: String) {
  val plain: String = SportsTeams.key(text)

  val isDash: Boolean get() = text == "-"
  val isNumber: Boolean get() = plain.isNotEmpty() && plain.all(Char::isDigit)

  /** "10pm", "4:05pm", "18:00". */
  val isTime: Boolean
    get() {
      val starts = plain.firstOrNull()?.isDigit() == true
      if (':' in text) return starts
      return starts && plain.length <= 6 && (plain.endsWith("am") || plain.endsWith("pm")) && plain.dropLast(2).all(Char::isDigit)
    }

  /** "26/27", "2026-27". */
  val isSeason: Boolean get() = seasonEnd != null

  /** The year that a season ends in: 27. */
  val seasonEnd: Int?
    get() {
      val parts = text.split('/', '-', '–').filter { it.isNotEmpty() }
      if (parts.size != 2 || parts.any { it.length != 2 && it.length != 4 }) return null
      val from = parts[0].toIntOrNull() ?: return null
      val to = parts[1].toIntOrNull() ?: return null
      return if ((from + 1) % 100 == to % 100) to % 100 else null
    }

  /** "R6", "SF2", "D3". */
  val isRound: Boolean
    get() {
      val digit = plain.indexOfFirst(Char::isDigit)
      return digit >= 0 && plain.substring(digit).all(Char::isDigit) && plain.substring(0, digit) in rounds
    }

  /** "2026-12-31". */
  val isDate: Boolean get() = text.length == 10 && text.split('-', '/', '.').count { it.isNotEmpty() } == 3 && plain.all(Char::isDigit)

  val isWhen: Boolean get() = isNumber || isMonth || isDay || isTime || isDate

  /** The 7 of "7 Memphis vs. 2 Minnesota" is a rank. "1. FC Köln" has a dot. */
  val isRank: Boolean get() = text.length in 1..2 && text.all(Char::isDigit)

  /** "57th" match. */
  val isOrdinal: Boolean get() = plain.length > 2 && plain.takeLast(2) in ordinals && plain.dropLast(2).all(Char::isDigit)

  val isMonth: Boolean get() = plain.take(3) in months && plain[0].isLetter()
  val isDay: Boolean get() = plain in days

  private companion object {
    val rounds = setOf("r", "rd", "gw", "md", "sf", "qf", "d", "g", "wk", "match")
    val ordinals = setOf("st", "nd", "rd", "th")
    val months = setOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    val days = setOf(
      "mon", "tue", "tues", "wed", "thu", "thur", "thurs", "fri", "sat", "sun", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
    )
  }
}

private class MatchupReader(text: String) {
  var tennisTour: String? = null
    private set
  private var roster: String? = null

  // Only a separate, unambiguous opening bout can supply portraits for a fight card.
  fun athleteSport(index: Int): String? {
    val discipline = roster ?: return null
    fun versus(token: Token) = token.plain == "vs" || token.plain == "versus" || token.plain == "v"
    val all = segments.flatten() + notes
    if (all.count(::versus) <= 1) return discipline.takeUnless { all.any { it.plain == "and" } }
    if (sport != LiveSport.fight || segments[index].count(::versus) != 1 ||
      segments.take(index).any { it.any(::versus) } ||
      segments.take(index + 1).any { part -> part.any { it.plain == "and" } } ||
      segments.drop(index + 1).none { it.any(::versus) }) return null
    return discipline
  }

  var tennisSingles = false
    private set
  /** The parts between "|", ":", "," and ";". */
  val segments: List<List<Token>>
  var isWomen = false
    private set
  var sport: LiveSport? = null
    private set

  /** A word of the text is about a sport, a league or a cup. */
  private var hasSport = false

  /** A league that has teams with the names of others: the Hurricanes of cricket. */
  private var isOther = false

  /** Two colleges play. */
  var isCollege = false
    private set

  /** The text names a league of the pros. */
  private var hasLeague = false
  private val isGLeague: Boolean

  /** The sport is only in the name of a provider's channel for any event: "Pistons vs. Warriors | ES: SOCCER PPV 4". */
  val isGuess: Boolean

  /** What brackets have in them, which is a note and not a name. */
  private val notes = ArrayList<Token>()

  init {
    val parts = arrayListOf(ArrayList<Token>())
    val word = StringBuilder()
    var note: StringBuilder? = null
    fun end() {
      if (word.isNotEmpty()) parts.last().add(Token(word.toString()))
      word.clear()
    }
    for ((at, character) in text.withIndex()) {
      val isLast = at + 1 == text.length
      val next = if (isLast) ' ' else text[at + 1]
      if (note != null) {
        if ((character == ')' || character == ']') && note.toString() in states) {
          // "Miami (OH)" is not Miami.
          parts.last().add(Token(note.toString()))
          note = null
        } else if (character == ')' || character == ']') {
          note.split(' ', '\t').filter { it.isNotEmpty() }.mapTo(notes, ::Token)
          note = null
        } else {
          note.append(character)
        }
      } else if (character == '(' || character == '[') {
        end()
        note = StringBuilder()
      } else if (character == '/' && next == '/') {
        break
      } else if (character.isWhitespace()) {
        end()
        // two spaces are where a provider had a dot between two games, and in "Truro  vs Exeter" they are nothing.
        val last = parts.last()
        if (next.isWhitespace() && !isLast && last.isNotEmpty() && !Mark.versus.fits(last.last()) && last.any(Mark.versus::fits)) parts.add(ArrayList())
      } else if (character == '_' && word.isNotEmpty() && !next.isWhitespace()) {
        end()
      } else if (character in "|;,•" || (character == ':' && (next.isWhitespace() || word.isEmpty()))) {
        end()
        parts.add(ArrayList())
      } else if (character in "–—/_" && word.isEmpty() && next.isWhitespace()) {
        parts.last().add(Token("-"))
      } else if (character.code !in 0x2B0..0x2FF && character.code !in 0x1D2C..0x1DBF) {
        // the small raised letters are a provider's mark: "ᴸᶦᵛᵉ".
        word.append(character)
      }
    }
    end()
    segments = parts
    val tokens = segments.flatten() + notes
    for (token in tokens) {
      val isLeague = token.plain.startsWith("ncaa")
      if (token.plain in women) isWomen = true
      if (isLeague || token.plain in sports) {
        hasSport = true
        sport = sport ?: sports[token.plain]
      }
      if (token.plain in others) isOther = true
      if (isLeague || token.plain in colleges) isCollege = true
      if (token.plain in leagues) hasLeague = true
    }
    fun names(part: List<Token>) = part.any { sports[it.plain] != null }
    isGuess = sport != null && !names(notes) && segments.none { part -> names(part) && part.none { it.plain == "ppv" } }
    if (notes.any { it.plain == "w" || it.plain == "f" || it.plain == "z" }) isWomen = true
    // football is the other game in america, and guides there say so in more than one language.
    val pairs = tokens.zipWithNext { one, other -> "${one.plain} ${other.plain}" }
    if (pairs.any { it in gridiron }) {
      hasSport = true
      sport = LiveSport.gridiron
    }
    // The College Park Skyhawks play in the G League.
    isGLeague = "g league" in pairs || tokens.any { it.plain == "gleague" } || ("college park" in pairs && "park skyhawks" in pairs)
    if (isGLeague) {
      hasSport = true
      sport = LiveSport.basketball
      isCollege = false
    }
    // A tournament can be the only clue. Wimbledon can also be a soccer club.
    if ("indian premier" in pairs && "premier league" in pairs) sport = LiveSport.cricket
    val isBigBash = tokens.any { it.plain == "bbl" || it.plain == "wbbl" } || ("big bash" in pairs && "bash league" in pairs)
    // MLS can also be the cricket code for the Melbourne Stars.
    if (isBigBash && sport == LiveSport.soccer && tokens.any { it.plain == "mls" }) sport = LiveSport.cricket
    val mixedMartialArts = "mixed martial" in pairs && "martial arts" in pairs
    val mma = mixedMartialArts || "ultimate fighting" in pairs || "fighters league" in pairs
    if (sport == null) {
      if ("six nations" in pairs) {
        hasSport = true
        sport = LiveSport.rugby
      } else if (mma) {
        hasSport = true
        sport = LiveSport.fight
      } else if ("united football" in pairs && "football league" in pairs) {
        hasSport = true
        sport = LiveSport.gridiron
      } else if (isBigBash || "the ashes" in pairs || "pakistan super" in pairs && "super league" in pairs) {
        hasSport = true
        sport = LiveSport.cricket
      } else if (pairs.any { it in tennisCups } || segments.any { part ->
          part.firstOrNull { it.plain != "live" }?.plain == "wimbledon" && part.takeWhile { !it.isDash }.none(Mark.versus::fits)
        }) {
        hasSport = true
        sport = LiveSport.tennis
      }
    }
    if (isBigBash && sport != LiveSport.cricket) isOther = true
    if (isBigBash && sport == LiveSport.cricket) {
      for (part in parts) part.replaceAll { bigBash[it.plain]?.let(::Token) ?: it }
    }
    // A table tennis match must never be resolved against the ATP or WTA roster.
    val tableTennis = "table tennis" in pairs || "ping pong" in pairs
    if (tableTennis && (sport == null || sport == LiveSport.tennis)) {
      hasSport = true
      sport = LiveSport.tableTennis
    }
    // A pool can be a group in a team tournament. Require a separate sport label.
    if (sport == null && tokens.any { it.plain == "pool" } && segments.any { part -> part.filter { it.plain != "live" }.singleOrNull()?.plain == "pool" }) {
      hasSport = true
      sport = LiveSport.pool
    }
    if (sport == LiveSport.soccer && "premier league" in pairs && tokens.any { it.plain == "darts" }) sport = LiveSport.darts
    // Player names can overlap between sports. Only one explicit discipline can select a roster.
    // A station name before a pipe can include a plus sign.
    val partner = (sport == LiveSport.tennis || sport in individual) && text.split('|').any { part ->
      part.any { it in "/&+" } && part.split(' ', '\t').any { it == "-" || Mark.versus.fits(Token(it)) }
    }
    val discipline = sport
    if (discipline != null && discipline in individual && !isGuess) {
      isOther = true
      val conflicts = tokens.any { token ->
        val other = sports[token.plain]
        other != null && other != discipline &&
          !(discipline == LiveSport.tableTennis && token.plain == "tennis" && tableTennis || discipline == LiveSport.darts && token.plain == "premier")
      }
      if (!conflicts && !isCollege && (mixedMartialArts || tokens.none { it.plain == "mixed" }) &&
        tokens.none { it.plain in excludesSingles } && !partner
      ) {
        if (discipline == LiveSport.fight) {
          val tags = tokens.mapNotNullTo(mutableSetOf()) { combatLabels[it.plain] }
          if (mma) tags.add("MMA")
          if ("kick boxing" in pairs) {
            tags.remove("BOXING")
            tags.add("KICKBOXING")
          }
          if ("boxing day" !in pairs) roster = tags.singleOrNull()
        } else {
          roster = discipline.name.uppercase(Locale.ROOT)
        }
      }
    }
    if (sport == LiveSport.tennis) {
      val atp = tokens.any { it.plain == "atp" }
      val wta = tokens.any { it.plain == "wta" }
      if (atp != wta) tennisTour = if (atp) "ATP" else "WTA"
      // A spaced slash can leave just the two inner names of a doubles match.
      tennisSingles = !(atp && wta) && tokens.none { it.plain in doubles || sports[it.plain] in individual } && !partner
    }
    // the "Harvest Bowl", and not the Super Bowl.
    if (tokens.any { it.plain == "bowl" } && pairs.none { it == "super bowl" || it == "pro bowl" }) {
      hasSport = true
      isCollege = true
      sport = sport ?: LiveSport.gridiron
    }
  }

  /** Whose teams the text can have. Null when the names in it are not of the ones that the app knows. */
  val kind: SportsTeams.Kind?
    get() = when {
      isOther -> null
      isGLeague -> SportsTeams.Kind.gLeague
      isCollege -> SportsTeams.Kind.colleges
      hasLeague || sport in prosOnly -> SportsTeams.Kind.pros
      else -> SportsTeams.Kind.any
    }

  /** The text is about games that are over: highlights, a classic, or a game of another year. */
  // every guide has more shows about games than games.
  fun isAbout(before: Int): Boolean {
    val tokens = segments.flatten() + notes
    val words = tokens.map { it.plain }
    if (words.any { it in past || it.startsWith("bestof") }) return true
    // "End | Hawks vs. Magic" is what a provider calls a feed after the game.
    if (segments[0].singleOrNull()?.plain == "end") return true
    if (words.zipWithNext { one, other -> "$one $other" }.any { it in pastPairs }) return true
    // "20:14" is a time, so the text counts and not the plain letters.
    return tokens.any { token ->
      // "Como 1907" is a name: no guide shows a game from before television.
      (token.text.length == 4 && token.text.toIntOrNull()?.let { it in 1950 until before - 1 } == true) || token.seasonEnd?.let { it < before % 100 } == true
    }
  }

  /** The text has only the sport and its league in it: "Live NHL Ice Hockey", "UEFA Nations League 2027". */
  val isGeneric: Boolean
    get() = hasSport && segments.all { part ->
      part.all {
        it.plain in sports || it.plain.startsWith("ncaa") || it.plain in leading || it.plain in women || it.plain in generic || (isGLeague && it.plain == "g") ||
          (sport == LiveSport.tableTennis && it.plain in tableWords) || (sport == LiveSport.pool && it.plain == "pool") ||
          it.isNumber || it.isSeason || it.isDash || it.plain.isEmpty()
      }
    }

  /** "10pm", and "7:30 pm" of two words. A clock without them could be a part of a date for a machine. */
  val clock: String?
    get() {
      val tokens = segments.flatten()
      for ((at, token) in tokens.withIndex()) {
        if (!token.isTime) continue
        val word = token.text.lowercase(Locale.ROOT)
        if (word.endsWith("am") || word.endsWith("pm")) return word
        val next = tokens.getOrNull(at + 1)?.plain
        if (next == "am" || next == "pm") return word + next
      }
      return null
    }

  class Found(val first: LiveMatchup.Side, val second: LiveMatchup.Side, val isAt: Boolean, val sport: LiveSport?)

  /** What stands between two sides. */
  enum class Mark(private val words: Set<String>) {
    versus(setOf("v", "v.", "vs", "vs.", "versus", "@", "c.")),
    word(setOf("at", "x", "contra", "contre", "gegen")),
    dash(setOf("-")),
    ;

    fun fits(token: Token): Boolean = token.text.lowercase(Locale.ROOT) in words
  }

  fun sides(segment: List<Token>, mark: Mark, isFeed: Boolean, teams: SportsTeams): Found? {
    if (mark != Mark.dash) {
      // the "@" of "Purdue @ 30 Dec 08:00 PM" is for the time.
      val place = segment.indices.firstOrNull { at ->
        at > 0 && mark.fits(segment[at]) && !(segment[at].text == "@" && segment.getOrNull(at + 1)?.isWhen == true)
      } ?: return null
      val start = segment.subList(0, place).indexOfLast { it.isDash } + 1
      val one = front(segment.subList(start, place), isFirst = true)
      val other = back(segment.subList(place + 1, segment.size))
      if (!isName(one, 5) || !isName(other, 5)) return null
      // An individual sport at a venue is a session, not a head-to-head match.
      val at = segment[place].text.lowercase(Locale.ROOT) in setOf("at", "@")
      if (at && sport in individual && !isGuess) return null
      // "Notes at Nine" has the same words as a game, so the teams or the sport have to be known.
      return found(one, other, isAt = at, isSure = hasSport || (isFeed && mark == Mark.versus), kind = kind, teams = teams)
    }
    // "Bayern München - Borussia Dortmund" looks like any title with a part after it.
    val dash = segment.indexOfFirst { it.isDash }
    if (dash <= 0 || segment.count { it.isDash } != 1) return null
    // and "Oval Sports - Premier League" is a channel.
    if (segment.any { it.plain in sports || it.plain == "network" }) return null
    val one = front(segment.subList(0, dash), isFirst = true)
    val other = back(segment.subList(dash + 1, segment.size))
    if (!isName(one, 4) || !isName(other, 4)) return null
    // A tournament lists days and courts with a dash, just like two players.
    if ((sport == LiveSport.tennis || sport in individual) && (one + other).any { it.plain in tournamentSchedule }) return null
    // "Georgia - Florida" can be a trip.
    return found(one, other, isAt = false, isSure = hasSport, kind = if (hasSport || kind != SportsTeams.Kind.any) kind else SportsTeams.Kind.pros, teams = teams)
  }

  private fun found(one: List<Token>, other: List<Token>, isAt: Boolean, isSure: Boolean, kind: SportsTeams.Kind?, teams: SportsTeams): Found? {
    fun name(tokens: List<Token>) = tokens.joinToString(" ") { it.text }
    if (kind != null) {
      teams.pair(name(one), name(other), sport, isWomen, kind)?.let { (first, second) ->
        return Found(LiveMatchup.Side(first), LiveMatchup.Side(second), isAt, if (isGuess && first.isCollege) null else sport ?: first.sport)
      }
      if (isGuess) {
        teams.pair(name(one), name(other), sport = null, isWomen = isWomen)?.let { (first, second) ->
          return Found(LiveMatchup.Side(first), LiveMatchup.Side(second), isAt, first.sport)
        }
      }
    }
    if (!isSure) return null
    // one team of a cup game is in the list and the other is not.
    val isLoud = (one + other).all { it.text == it.text.uppercase(Locale.ROOT) }
    val (first, second) = listOf(one, other).map { tokens ->
      if (sport == LiveSport.tennis && tokens.singleOrNull()?.plain == "grandebretagne") {
        return@map side(listOf(Token("Great"), Token("Britain")), false)
      }
      val isCollege = kind == SportsTeams.Kind.colleges
      val team = if (kind == null || (sport == null && !isCollege)) {
        null
      } else {
        teams.team(name(tokens), sport, isWomen, hasCodes = false, kind = kind)
      }
      team?.let { LiveMatchup.Side(it) } ?: side(tokens, isLoud)
    }
    return Found(first, second, isAt, if (isGuess) null else sport)
  }

  private fun side(tokens: List<Token>, isLoud: Boolean): LiveMatchup.Side {
    val words = tokens.map { same[it.plain] ?: it.plain }.filter { it.isNotEmpty() }.toSet()
    // a provider that writes in capitals does not have to be loud here too. "ARS" and "RMA" are short names.
    fun calm(word: String): String {
      if (!isLoud || word.length <= 4) return word
      return buildString {
        for (letter in word) append(if (isEmpty() || (!last().isLetter() && last() !in "'’")) letter else letter.lowercaseChar())
      }
    }
    return LiveMatchup.Side(tokens.joinToString(" ") { calm(it.text) }, null, (words - common).ifEmpty { words })
  }

  /** The first side without what stands before it: "Women's Basketball", "No 7", "10pm", "Kelp Prem 26/27". */
  private fun front(all: List<Token>, isFirst: Boolean = false): List<Token> {
    var tokens = all.drop(all.indexOfLast { it.isTime || it.isSeason } + 1)
    // "Prime Angle 2026 Week 11", "No 7".
    tokens = tokens.drop(tokens.indices.indexOfLast { it > 0 && tokens[it].isNumber && tokens[it - 1].plain in counted } + 1)
    // "Pay Per View 1 Boxing Marco Dell".
    if (isFirst) {
      val last = tokens.dropLast(1).indexOfLast { it.plain in sports && it.plain != "sport" }
      val fight = last >= 0 && tokens[last].plain in combatLabels
      tokens = tokens.drop(last + 1)
      // Some guides place the event number or Fight Night directly before the first fighter.
      if (fight && tokens.firstOrNull()?.plain == "fight" && tokens.getOrNull(1)?.plain == "night") tokens = tokens.drop(2)
      if (fight && tokens.firstOrNull()?.isNumber == true) tokens = tokens.drop(1)
    }
    // "Harvest bowl clemson".
    if (isFirst) tokens = tokens.drop(tokens.dropLast(1).indexOfLast { it.plain == "bowl" } + 1)
    while (tokens.isNotEmpty()) {
      val token = tokens[0]
      val isMark = (token.isRank && tokens.size > 1) || token.isRound || token.text.startsWith("#") || (token.isNumber && token.plain.length == 4) ||
        token.plain in sports || token.plain in women || (token.plain in leading && '&' !in token.text)
      if (!isMark) break
      tokens = tokens.drop(1)
    }
    return tokens.filter { it.plain.isNotEmpty() }
  }

  /** The second side without what comes after it: "Mon @ Dec 28 06:30PM ET", "En Español". */
  private fun back(all: List<Token>): List<Token> {
    val tokens = front(all.takeWhile { !it.isDash && !it.isTime })
    val end = tokens.indices.firstOrNull { at ->
      // "T. Ostrand" is a name.
      if (at == 0) return@firstOrNull false
      val token = tokens[at]
      val next = tokens.getOrNull(at + 1)
      token.isDay || token.isRound || token.isDate || token.isSeason || token.isOrdinal || token.text.lowercase(Locale.ROOT).startsWith("start:") ||
        (token.plain == "on" && next != null && (next.isDate || next.isDay || next.isNumber)) ||
        // "Texas A&M" is no time of the day.
        (token.plain in trailing && '&' !in token.text) || (token.plain == "college" && next != null && next.plain in sports) ||
        Mark.versus.fits(token) || Mark.word.fits(token) ||
        (token.isMonth && (next?.isNumber == true || tokens[at - 1].isNumber)) || (token.isNumber && next?.isMonth == true)
    }
    return tokens.take(end ?: tokens.size)
  }

  private fun isName(tokens: List<Token>, limit: Int): Boolean =
    tokens.size in 1..limit && tokens.none { it.plain in notTeams } && tokens.sumOf { token -> token.plain.count(Char::isLetter) } > 1 && !tokens.all { it.plain in sports }

  // MARK: Words

  companion object {
    val sportStarts by lazy { WordStarts().apply { sports.keys.forEach(::add); add("ncaa"); add("pool") } }

    fun words(text: String): Set<String> = text.split(' ').toSet()

    val same = mapOf("utd" to "united", "st" to "state")
    val common = words("fc cf afc sc ac sv cd ud club the de")
    val bigBash = mapOf(
      "ads" to "Strikers", "brh" to "Heat", "hbh" to "Hurricanes", "mlr" to "Renegades",
      "mls" to "Stars", "prs" to "Scorchers", "sys" to "Sixers", "syt" to "Thunder",
    )
    val doubles = words("doubles mixed double doppel")
    val individual = setOf(
      LiveSport.fight, LiveSport.fencing, LiveSport.badminton, LiveSport.tableTennis, LiveSport.squash, LiveSport.darts,
      LiveSport.snooker, LiveSport.pool, LiveSport.chess, LiveSport.golf, LiveSport.surfing,
    )
    val combatLabels = mapOf(
      "ufc" to "MMA", "mma" to "MMA", "pfl" to "MMA", "bellator" to "MMA",
      "boxing" to "BOXING", "boxen" to "BOXING", "bkfc" to "BOXING", "kickboxing" to "KICKBOXING",
      "wrestling" to "WRESTLING", "wwe" to "WRESTLING", "aew" to "WRESTLING", "judo" to "JUDO",
      "taekwondo" to "TAEKWONDO", "karate" to "KARATE",
    )
    val excludesSingles = words("atp wta doubles double doppel pairs team teams tag relay football softball lacrosse futsal")
    val tennisCups = setOf("davis cup", "united cup", "roland garros", "australian open", "french open")
    val tableWords = words("table ping pong")
    val tournamentSchedule = words("day court courts wimbledon singles doubles round session tour qualifying")
    val counted = words("no event game match round week day matchday matchweek part")
    val notTeams = words("quarterfinal quarterfinals semifinal semifinals final finals finale halftime episode news tbd tba tbc winner loser")
    val women = words("women womens ladies frauen dames femenina femenino feminina feminino feminine wnba nwsl wsl pwhl wbbl nrlw aflw")
    val leading = words("live mens men ice field big am pm et uk gmt cet jnr junior international en espanol")
    val trailing = words("live hd fhd uhd 4k en et uk gmt am pm undercard backup group")
    val gridiron = setOf("college football", "futbol americano", "american football", "football playoff")

    /** The other leagues with the names of known teams. */
    val others = words("afl aflw nbl milb futsal junior u18 u19 u20 u21 u23 minor")
    val colleges = words("college cfp cfb fbs fcs")
    val leagues = words("nba wnba nfl nhl mlb mls nwsl ahl pwhl ufl xfl")
    val prosOnly = setOf(LiveSport.fight, LiveSport.tennis, LiveSport.cricket, LiveSport.rugby, LiveSport.handball)

    /** What two colleges with one name have behind it. */
    val states = words("OH MD MN CHI")
    val generic = words(
      "college bowl champions championship championships world copa mundial conference europa nations test super regular season match game " +
        "of the de la day new on sur glace ball action friendly friendlies tour women one major national",
    )

    /** A word here is not in the name of a team. */
    val past = words(
      "hl hls highlights highlight classics recap preview review rewind replay postgame pregame countdown features feature " +
        "show magazine resumo zusammenfassung resumen compacto destaques upcoming draft condensed mini bitesize wrapped reairs classicos clasicos " +
        "ingame gameday",
    )
    val pastPairs = setOf(
      "post game", "pre game", "press conference", "in 30", "in 60", "best games", "best of", "the year", "game break", "next event", "next game",
      "road to", "greatest games", "grandes jogos",
    )

    /** The words that say that a text is about a game, with the sport if they tell it. */
    val sports: Map<String, LiveSport?> = buildMap {
      fun add(sport: LiveSport?, names: String) = names.split(' ').forEach { put(it, sport) }
      add(LiveSport.basketball, "basketball basket basquet baloncesto kosarka nba wnba gleague fiba euroleague euroliga")
      add(LiveSport.gridiron, "nfl cfb cfp ufl xfl gridiron")
      add(
        LiveSport.soccer,
        "soccer futbol futebol fusball nogomet voetbal calcio mls laliga bundesliga ligue ligue1 uefa fifa ucl uel conmebol concacaf afcon nwsl wsl efl epl pl " +
          "fodbold fotboll premier",
      )
      add(LiveSport.hockey, "hockey ncaah nhl iihf ahl pwhl khl eishockey hokej")
      add(LiveSport.baseball, "baseball mlb beisbol npb kbo")
      add(LiveSport.cricket, "cricket ipl wbbl t20 t20i odi psl icc")
      add(LiveSport.rugby, "rugby nrl nrlw npc")
      add(LiveSport.volleyball, "volleyball odbojka voleibol volley vnl cev")
      add(LiveSport.handball, "handball rukomet balonmano ehf")
      add(LiveSport.tennis, "tennis atp wta tenis")
      add(LiveSport.fencing, "fencing")
      add(LiveSport.badminton, "badminton bwf")
      add(LiveSport.tableTennis, "tabletennis pingpong ittf wtt")
      add(LiveSport.squash, "squash")
      add(LiveSport.darts, "darts pdc")
      add(LiveSport.snooker, "snooker")
      add(LiveSport.pool, "billiards")
      add(LiveSport.chess, "chess fide")
      add(LiveSport.golf, "golf pga lpga")
      add(LiveSport.surfing, "surfing")
      combatLabels.keys.forEach { put(it, LiveSport.fight) }
      // football is two sports, and a cup or a league can be of any.
      add(null, "football league liga lig serie premiership prem cup copa coupe pokal playoffs milb afl bbl nbl softball lacrosse sport sports")
    }
  }
}
