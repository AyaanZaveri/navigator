package app.navigator.core

import java.util.Locale

// parity: search.live-games
/** A sport that a guide can name, so that two games of the same cities stay apart. */
public enum class LiveSport { basketball, gridiron, soccer, hockey, baseball, cricket, rugby, volleyball, handball, tennis, fight, fencing, badminton, tableTennis, squash, darts, snooker, pool, chess, golf, surfing }

/** A team of one of the big leagues or a country, with what its art is made of. */
public class SportsTeam internal constructor(
  /** Its league and code, such as "NBA LAL". Only one team has it. */
  public val id: String,
  public val league: String,
  /** Three or four letters, as a scoreboard has them. */
  public val code: String,
  public val name: String,
  /** What a scoreboard and its fans call it: "Lakers". */
  public val short: String,
  /** The main color, and the second one, as 0xRRGGBB. */
  public val colors: List<Int>,
  /** Null for a country, which plays them all. */
  internal val sport: LiveSport?,
  /** Where a picture of its crest is, or of its flag, on a clear ground. */
  public val icon: String? = null,
) {
  internal val isWomen: Boolean get() = league == "WNBA" || league == "NZW" || league == "PWHL" || league == "VBL"
  internal val isCollege: Boolean get() = league == "NCAA"

  override fun equals(other: Any?): Boolean = other is SportsTeam && other.id == id

  override fun hashCode(): Int = id.hashCode()

  override fun toString(): String = id
}

/** How some names start, to pass over most texts without reading them. */
internal class WordStarts {
  /** One for each three letters or digits that a word can start with. */
  private val known = BooleanArray(37 * 37 * 37)

  fun add(name: String) {
    // "D.C. United" is also "DC United".
    for (text in listOf(name, SportsTeams.key(name))) {
      val bytes = text.encodeToByteArray()
      each(bytes, 0, bytes.size) { start ->
        if (start >= 0) known[start] = true
        true
      }
    }
  }

  /** A title may name a sport whose game is in the description. */
  fun fitOne(text: ByteArray, from: Int, to: Int): Boolean {
    each(text, from, to) { start ->
      if (start < 0 || known[start]) return true
      true
    }
    return false
  }

  /** Two words of a text can be from these names. A word with other letters than a to z always can. */
  fun fitTwo(text: ByteArray, from: Int, to: Int): Boolean {
    var count = 0
    each(text, from, to) { start ->
      if (start < 0 || known[start]) count += 1
      count < 2
    }
    return count > 1
  }

  /** Calls `body` with the start of each word, or -1, until it says no. */
  private inline fun each(text: ByteArray, from: Int, to: Int, body: (Int) -> Boolean) {
    var at = from
    while (at < to) {
      if (letter(text[at]) == 0) {
        at += 1
        continue
      }
      var start = 0
      var length = 0
      while (at < to) {
        val value = letter(text[at])
        if (value <= 0) break
        if (length < 3) start = start * 37 + value
        length += 1
        at += 1
      }
      // a letter with an accent, somewhere in the word.
      if (at < to && letter(text[at]) < 0) {
        while (at < to && letter(text[at]) != 0) at += 1
        if (length < 3) start = -1
      }
      if (start >= 0) while (length < 3) {
        start *= 37
        length += 1
      }
      if (!body(start)) return
    }
  }

  /** 0 for what is between two words, and -1 for a part of a letter that is not from a to z. */
  private fun letter(byte: Byte): Int = when (val value = byte.toInt()) {
    in 97..122 -> value - 96
    in 65..90 -> value - 64
    in 48..57 -> value - 21
    else -> if (value < 0) -1 else 0
  }
}

/** The teams that the app knows by every name that guides use for them. */
// a small list on the device: no sports service is asked, and none may be shipped in an app like this for free.
internal class SportsTeams(rows: String = NavigatorResources.text("SportsTeams.tsv")) {
  /** The teams by their names in plain letters without spaces: "lalakers". */
  private val owners = HashMap<String, MutableList<SportsTeam>>()

  /** The same by their short codes and by their cities, which count only when the sport is known: "TOR" is six teams. */
  // two colleges are called like cities too, and most of the games in a provider's list are theirs.
  private val codes = HashMap<String, MutableList<SportsTeam>>()
  private val cities = HashMap<String, MutableList<SportsTeam>>()

  /** The colleges, apart from the others: "Miami" is a college, and the city of four teams. */
  private val colleges = HashMap<String, MutableList<SportsTeam>>()
  private val collegeCodes = HashMap<String, SportsTeam>()

  /** Flag artwork by country code, separate from club and college abbreviations. */
  private val countries = HashMap<String, SportsTeam>()
  private val tennisCountries = HashMap<String, SportsTeam>()

  /** A nickname like "Magic" belongs to the affiliate only when the guide says G League. */
  private val gLeague = HashMap<String, SportsTeam>()

  /** How the words in the names of each league's teams start. */
  val starts = HashMap<String, WordStarts>()

  /** Whose names a text can have in it. */
  enum class Kind { pros, colleges, gLeague, any }

  init {
    val lines = rows.lineSequence().filter { it.isNotEmpty() && !it.startsWith("#") }.map { it.split('\t') }.filter { it.size == 7 }.toList()
    // "Detroit Pistons" without "Pistons".
    val places = lines.filter { it[0] in american && it[2].endsWith(" " + it[3]) }.map { key(it[2].dropLast(it[3].length)) }.toSet()
    fun HashMap<String, MutableList<SportsTeam>>.put(key: String, team: SportsTeam, once: Boolean = true) {
      val teams = getOrPut(key) { ArrayList(1) }
      if (!once || team !in teams) teams.add(team)
    }
    for (fields in lines) {
      val (league, code, name, short, colors) = fields
      val team = SportsTeam(
        id = "$league $code", league = league, code = code, name = name, short = short,
        colors = colors.split(' ').mapNotNull { it.toIntOrNull(16) }, sport = if (league == "INT" || league == "NCAA") null else sports[league] ?: LiveSport.soccer,
        icon = fields[6],
      )
      if (league == "INT") {
        countries[code] = team
        // Include United Cup countries without adding names or codes to general guide matching.
        tennisCountries.putIfAbsent(key(name), team)
        // Artwork-only rows must not change guide matching (PHI also means Philadelphia).
        if (fields[5] == "-") continue
      }
      val names = listOf(code, name, short) + fields[5].split('|')
      for (known in names) starts.getOrPut(league) { WordStarts() }.add(known)
      if (league == "GLEAGUE") {
        for (known in names) if (known.isNotEmpty()) gLeague[key(known)] = team
        owners.put(key(name), team)
        continue
      }
      if (team.isCollege) {
        for (known in names.drop(1).map(::key).toSet()) if (known.isNotEmpty()) colleges.put(known, team)
        collegeCodes[key(code)] = team
        continue
      }
      for (known in names.drop(1)) {
        val key = key(known)
        if (key.isEmpty()) continue
        // a name in capitals is one more code.
        if (known.length < 5 && known == known.uppercase(Locale.ROOT) && ' ' !in known && known != short) {
          codes.put(key, team, once = false)
        } else if (league in american && key in places) {
          cities.put(key, team)
        } else {
          owners.put(key, team)
        }
      }
      codes.put(key(code), team, once = false)
    }
  }

  /** IOC codes that differ from the guide's abbreviations. */
  fun country(code: String): SportsTeam? = when (code) {
    "IRL" -> countries["IRE"]
    "NGR" -> countries["NGA"]
    "SRI" -> countries["SL"]
    else -> countries[code]
  }

  /** The two teams that play each other. "New York" is a team in four leagues, so both have to be in one sport, and null means that more than one pair is. */
  fun pair(one: String, other: String, sport: LiveSport?, isWomen: Boolean = false, kind: Kind = Kind.any): Pair<SportsTeam, SportsTeam>? {
    if (kind == Kind.gLeague) {
      val first = gLeague[key(one)] ?: return null
      val second = gLeague[key(other)] ?: return null
      return if (first == second) null else first to second
    }
    val pros = if (kind == Kind.colleges) null else pros(one, other, sport, isWomen)
    if (kind == Kind.pros) return pros
    val first = college(one, hasCodes = kind == Kind.colleges) ?: return pros
    val second = college(other, hasCodes = kind == Kind.colleges)
    if (second == null || second == first) return pros
    // "Memphis at Minnesota" is what a guide writes for two colleges. it calls the others the Grizzlies and the Timberwolves. only soccer clubs go by their city.
    return if (sport == LiveSport.soccer) pros ?: (first to second) else first to second
  }

  private fun college(name: String, hasCodes: Boolean): SportsTeam? {
    val key = key(name)
    val found = colleges[key].orEmpty()
    return found.singleOrNull() ?: if (found.isEmpty() && hasCodes) collegeCodes[key] else null
  }

  private fun pros(one: String, other: String, sport: LiveSport?, isWomen: Boolean): Pair<SportsTeam, SportsTeam>? {
    var first = teams(one, sport, isWomen)
    if (first.isEmpty()) return null
    var second = teams(other, sport, isWomen)
    // "Newcastle" alone means United. Against another Australian club it means the Jets.
    if (first.any { it.league == "AUS" } && key(other) == "newcastle") second = owners["newcastlejets"].orEmpty()
    if (second.any { it.league == "AUS" } && key(one) == "newcastle") first = owners["newcastlejets"].orEmpty()
    val pairs = first.flatMap { a -> second.filter { it != a && it.sport == a.sport }.map { a to it } }
    // clubs of two leagues meet in a cup, but in the same league is the better guess.
    return pairs.filter { it.first.league == it.second.league }.ifEmpty { pairs }.singleOrNull()
  }

  /** The teams that are called that, in plain letters without spaces. A city alone is no team's name. */
  fun named(key: String): List<SportsTeam> = owners[key].orEmpty() + colleges[key].orEmpty()

  /** Some team is called that, in plain letters without spaces. */
  fun hasName(key: String): Boolean = key in owners || key in cities || key in colleges

  /** The team of that name, when only one has it. */
  fun team(name: String, sport: LiveSport?, isWomen: Boolean = false, hasCodes: Boolean = true, kind: Kind = Kind.pros): SportsTeam? =
    when (kind) {
      Kind.gLeague -> gLeague[key(name)]
      Kind.colleges -> college(name, hasCodes)
      else -> teams(name, sport, isWomen, hasCodes).singleOrNull()
    }

  private fun teams(name: String, sport: LiveSport?, isWomen: Boolean, hasCodes: Boolean = true): List<SportsTeam> {
    val key = key(name)
    if (sport == LiveSport.tennis) {
      tennisCountries[key]?.let { return listOf(it) }
      if (key == "grandebretagne" || key == "gbr") countries["GBR"]?.let { return listOf(it) }
      if (key == "czechrepublic") countries["CZE"]?.let { return listOf(it) }
    }
    fun fits(team: SportsTeam): Boolean {
      if (team.league == "BBL" && sport == null && key != key(team.name)) return false
      return (sport == null || team.sport == null || team.sport == sport) && !(isWomen && team.league in mens)
    }
    var found = owners[key].orEmpty().filter(::fits)
    if (found.isEmpty()) found = turned(name)?.let { owners[key(it)] }.orEmpty().filter(::fits)
    if (found.isNotEmpty() || sport == null || !hasCodes) return found
    // the city alone is the men's team, unless the text says women.
    return (cities[key].orEmpty() + codes[key].orEmpty()).filter { fits(it) && (isWomen || !it.isWomen) }
  }

  companion object {
    val shared: SportsTeams by lazy { SportsTeams() }

    private val american = setOf("NBA", "WNBA", "NFL", "NHL", "MLB", "MLS")

    /** The leagues that only men play in. */
    private val mens = setOf("NBA", "GLEAGUE", "NFL", "NHL", "MLB", "IPL", "NZC")

    private val sports = mapOf(
      "NBA" to LiveSport.basketball, "GLEAGUE" to LiveSport.basketball, "WNBA" to LiveSport.basketball, "NFL" to LiveSport.gridiron, "NHL" to LiveSport.hockey,
      "MLB" to LiveSport.baseball, "IPL" to LiveSport.cricket, "BBL" to LiveSport.cricket,
      "NZC" to LiveSport.cricket, "NZW" to LiveSport.cricket, "PREMR" to LiveSport.rugby, "VBL" to LiveSport.volleyball,
      "PWHL" to LiveSport.hockey, "AHL" to LiveSport.hockey, "SLB" to LiveSport.basketball, "TBL" to LiveSport.basketball,
    )
    private val french = Regex("(.+?) (?:de la |de l['’]|de |du |d['’])(.+)")

    fun key(name: String): String = buildString { for (word in LiveQuery.words(name)) for (letter in word) append(letter.toChar()) }

    /** "Bulls de Chicago" the other way round, as the French guides of Canada have it. */
    private fun turned(name: String): String? = french.matchEntire(name)?.destructured?.let { (team, city) -> "$city $team" }
  }
}
