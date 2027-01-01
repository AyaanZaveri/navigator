package app.navigator.core

import java.text.Normalizer

// parity: search.tennis-flags
/** Offline singles artwork. Each name belongs to a player, even when several players share a flag. */
internal class TennisRoster private constructor(
  private val players: List<Player>,
  private val names: Map<String, Map<String, Int>>,
  val portraits: Map<String, TennisPortrait> = emptyMap(),
  private val athletes: TennisRoster? = null,
) {
  data class Player(val id: String, val country: String)
  val count: Int get() = players.size

  fun withPortraits(index: Map<String, TennisPortrait>, individual: TennisRoster? = athletes) =
    TennisRoster(players, names, index, individual)

  fun country(player: String, tour: String? = null): String? =
    match(player, tour)?.let { players[it.second].country }

  /** Both sides must be distinct singles players on the same tour. */
  fun countries(first: String, second: String, tour: String? = null): Pair<String, String>? {
    return pair(first, second, tour)?.let { it.first.country to it.second.country }
  }

  fun pair(first: String, second: String, tour: String?): Pair<Player, Player>? {
    // parity: search.athlete-portraits
    val scope = if (tour == null || tour == "ATP" || tour == "WTA") this else athletes ?: return null
    val one = scope.match(first, tour) ?: return null
    val other = scope.match(second, tour) ?: return null
    if (one.first != other.first || one.second == other.second) return null
    return scope.players[one.second] to scope.players[other.second]
  }

  private fun match(player: String, tour: String?): Pair<String, Int>? {
    if (player.length > 120) return null
    // A guide can join the initial to the surname or write it after a comma.
    val words = player.split(' ', '.', ',').filter { it.isNotEmpty() }
    val key = parts(words.joinToString(" "))?.joinToString(" ") ?: return null
    var result: Pair<String, Int>? = null
    for ((scope, index) in names) {
      if (tour != null && tour != scope) continue
      val id = index[key] ?: continue
      if (id < 0 || result != null) return null
      result = scope to id
    }
    return result
  }

  companion object {
    const val maxBytes = 4 * 1024 * 1024
    private const val maxPlayers = 30_000
    private val playerID = Regex("Q[1-9][0-9]{0,11}")
    private val sportCode = Regex("[A-Z]{2,20}")
    private val countryCode = Regex("[A-Z]{3}")
    private val nameWord = Regex("""\p{L}[\p{L}\p{M}'’ʻʼ‐‑-]*\.?""")

    /** Reject the entire update if any row is invalid. The previous roster stays usable. */
    fun parse(text: String, individual: Boolean = false): TennisRoster? {
      if (text.length > maxBytes || text.encodeToByteArray().size > maxBytes) return null
      val lines = text.removeSuffix("\n").split('\n', limit = maxPlayers + 2)
      val header = if (individual) "# navigator-athletes-v1" else "# navigator-tennis-v1"
      if (lines.first() != header || lines.size - 1 !in 1..maxPlayers) return null
      val ids = HashSet<String>()
      val players = ArrayList<Player>()
      val names = HashMap<String, MutableMap<String, Int>>()
      for (line in lines.drop(1)) {
        val fields = line.split('\t', limit = 6)
        if (fields.size !in 4..5 || !playerID.matches(fields[0]) || !ids.add(if (individual) fields[0] + ":" + fields[1] else fields[0])) return null
        val tour = fields[1]
        val country = fields[2]
        val tennis = tour == "ATP" || tour == "WTA"
        if (tennis == individual || !sportCode.matches(tour)) return null
        if (!countryCode.matches(country) && !(individual && country == "---")) return null
        val player = players.size
        players.add(Player(fields[0], country))
        val table = names.getOrPut(tour) { HashMap() }
        fun record(key: String) {
          // A collision stays ambiguous even if a later alias repeats one of the names.
          val previous = table[key]
          table[key] = if (previous == null || previous == player) player else -1
        }
        val aliases = fields.getOrNull(4)?.split('|', limit = 9).orEmpty()
        if (aliases.size > 8) return null
        for ((index, name) in (listOf(fields[3]) + aliases).withIndex()) {
          val parts = parts(name) ?: return null
          if (parts.size < 2) return null
          val given = parts[0]
          val family = parts.drop(1).joinToString(" ")
          record("$given $family")
          record("$family $given")
          // Aliases can be nicknames. Some tours list family names first without marking the order.
          if (index != 0 || country in listOf("CHN", "KOR", "TPE", "HKG") || family.length < 2) continue
          record(family)
          val initial = given.first()
          record("$initial $family")
          record("$family $initial")
        }
      }
      return TennisRoster(players, names)
    }

    /** Keep word boundaries, reject doubles separators and use the same folding as team search. */
    private fun parts(name: String): List<String>? {
      if (name.length > 120) return null
      return Normalizer.normalize(name, Normalizer.Form.NFC).split(' ').map { word ->
        if (!nameWord.matches(word)) return null
        SportsTeams.key(word).ifEmpty { return null }
      }
    }
  }
}
