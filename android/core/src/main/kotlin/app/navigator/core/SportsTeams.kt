package app.navigator.core

import java.util.Locale

// parity: search.live-games
/** A sport that a guide can name, so that two games of the same cities stay apart. */
public enum class LiveSport { basketball, gridiron, soccer, hockey, baseball, cricket, rugby, volleyball, handball, tennis, fight }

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
  internal val isWomen: Boolean get() = league == "WNBA"

  override fun equals(other: Any?): Boolean = other is SportsTeam && other.id == id

  override fun hashCode(): Int = id.hashCode()

  override fun toString(): String = id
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

  init {
    val lines = rows.lineSequence().filter { it.isNotEmpty() && !it.startsWith("#") }.map { it.split('\t') }.filter { it.size == 7 }.toList()
    // "Houston Rockets" without "Rockets".
    val places = lines.filter { it[0] in american && it[2].endsWith(" " + it[3]) }.map { key(it[2].dropLast(it[3].length)) }.toSet()
    fun HashMap<String, MutableList<SportsTeam>>.put(key: String, team: SportsTeam, once: Boolean = true) {
      val teams = getOrPut(key) { ArrayList(1) }
      if (!once || team !in teams) teams.add(team)
    }
    for (fields in lines) {
      val (league, code, name, short, colors) = fields
      val team = SportsTeam(
        id = "$league $code", league = league, code = code, name = name, short = short,
        colors = colors.split(' ').mapNotNull { it.toIntOrNull(16) }, sport = if (league == "INT") null else sports[league] ?: LiveSport.soccer,
        icon = fields[6],
      )
      for (known in listOf(name, short) + fields[5].split('|')) {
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

  /** The two teams that play each other. "New York" is a team in four leagues, so both have to be in one sport, and null means that more than one pair is. */
  fun pair(one: String, other: String, sport: LiveSport?, isWomen: Boolean = false): Pair<SportsTeam, SportsTeam>? {
    val first = teams(one, sport, isWomen)
    if (first.isEmpty()) return null
    val second = teams(other, sport, isWomen)
    val pairs = first.flatMap { a -> second.filter { it != a && it.sport == a.sport }.map { a to it } }
    // clubs of two leagues meet in a cup, but in the same league is the better guess.
    return pairs.filter { it.first.league == it.second.league }.ifEmpty { pairs }.singleOrNull()
  }

  /** The team of that name, when only one has it. */
  fun team(name: String, sport: LiveSport?, isWomen: Boolean = false, hasCodes: Boolean = true): SportsTeam? =
    teams(name, sport, isWomen, hasCodes).singleOrNull()

  private fun teams(name: String, sport: LiveSport?, isWomen: Boolean, hasCodes: Boolean = true): List<SportsTeam> {
    val key = key(name)
    fun fits(team: SportsTeam) = (sport == null || team.sport == null || team.sport == sport) && !(isWomen && team.league in mens)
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
    private val mens = setOf("NBA", "NFL", "NHL", "MLB", "IPL")

    private val sports = mapOf(
      "NBA" to LiveSport.basketball, "WNBA" to LiveSport.basketball, "NFL" to LiveSport.gridiron, "NHL" to LiveSport.hockey,
      "MLB" to LiveSport.baseball, "IPL" to LiveSport.cricket,
    )
    private val french = Regex("(.+?) (?:de la |de l['’]|de |du |d['’])(.+)")

    fun key(name: String): String = buildString { for (word in LiveQuery.words(name)) for (letter in word) append(letter.toChar()) }

    /** "Raptors de Toronto" the other way round, as the French guides of Canada have it. */
    private fun turned(name: String): String? = french.matchEntire(name)?.destructured?.let { (team, city) -> "$city $team" }
  }
}
