package app.navigator.core

import java.text.Normalizer

// parity: search.tennis-flags
/** Offline singles artwork. Each name belongs to a player, even when several players share a flag. */
internal class TennisRoster private constructor(
  private val countriesByPlayer: List<String>,
  private val names: Map<String, Map<String, Int>>,
) {
  val count: Int get() = countriesByPlayer.size

  fun country(player: String, tour: String? = null): String? =
    match(player, tour)?.let { countriesByPlayer[it.second] }

  /** Both sides must be distinct singles players on the same tour. */
  fun countries(first: String, second: String, tour: String? = null): Pair<String, String>? {
    val one = match(first, tour) ?: return null
    val other = match(second, tour) ?: return null
    if (one.first != other.first || one.second == other.second) return null
    return countriesByPlayer[one.second] to countriesByPlayer[other.second]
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
    private val countryCode = Regex("[A-Z]{3}")
    private val nameWord = Regex("""\p{L}[\p{L}\p{M}'’ʻʼ‐‑-]*\.?""")

    /** Reject the entire update if any row is invalid. The previous roster stays usable. */
    fun parse(text: String): TennisRoster? {
      if (text.length > maxBytes || text.encodeToByteArray().size > maxBytes) return null
      val lines = text.removeSuffix("\n").split('\n', limit = maxPlayers + 2)
      if (lines.first() != "# navigator-tennis-v1" || lines.size - 1 !in 1..maxPlayers) return null
      val ids = HashSet<String>()
      val countries = ArrayList<String>()
      val names = HashMap<String, MutableMap<String, Int>>()
      for (line in lines.drop(1)) {
        val fields = line.split('\t', limit = 6)
        if (fields.size !in 4..5 || !playerID.matches(fields[0]) || !ids.add(fields[0])) return null
        val tour = fields[1]
        val country = fields[2]
        if ((tour != "ATP" && tour != "WTA") || !countryCode.matches(country)) return null
        val player = countries.size
        countries.add(country)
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
      return TennisRoster(countries, names)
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
