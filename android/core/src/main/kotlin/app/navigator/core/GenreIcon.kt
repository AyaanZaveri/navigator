package app.navigator.core

/**
 * The Lucide icon for a genre chip on the title page.
 *
 * Names cover TMDB's movie and TV genres and the common extra genres
 * Jellyfin gets from other providers. Matching ignores case, spaces,
 * hyphens and "&" ("Sci-Fi & Fantasy", "Science Fiction"). A genre with no
 * match gets the clapperboard, so every chip has an icon.
 */
object GenreIcon {
  fun icon(genre: String): Lucide = icons[key(genre)] ?: Lucide.clapperboard

  internal fun key(genre: String): String {
    val builder = StringBuilder()
    genre.lowercase().codePoints().forEach { if (Character.isLetter(it)) builder.appendCodePoint(it) }
    return builder.toString()
  }

  private val icons: Map<String, Lucide> by lazy {
    val groups: List<Pair<Lucide, List<String>>> =
      listOf(
        Lucide.flame to listOf("Action", "Action & Adventure"),
        Lucide.compass to listOf("Adventure"),
        Lucide.palette to listOf("Animation"),
        Lucide.sparkles to listOf("Anime"),
        Lucide.bookUser to listOf("Biography"),
        Lucide.toyBrick to listOf("Children", "Kids"),
        Lucide.laugh to listOf("Comedy"),
        Lucide.fingerprintPattern to listOf("Crime"),
        Lucide.camera to listOf("Documentary"),
        Lucide.drama to listOf("Drama"),
        Lucide.usersRound to listOf("Family"),
        Lucide.wandSparkles to listOf("Fantasy"),
        Lucide.venetianMask to listOf("Film Noir"),
        Lucide.dices to listOf("Game Show"),
        Lucide.scrollText to listOf("History"),
        Lucide.ghost to listOf("Horror"),
        Lucide.tv to listOf("Mini-Series", "TV Movie"),
        Lucide.music to listOf("Music", "Musical"),
        Lucide.search to listOf("Mystery"),
        Lucide.newspaper to listOf("News"),
        Lucide.cctv to listOf("Reality", "Reality TV"),
        Lucide.rose to listOf("Romance"),
        Lucide.rocket to listOf("Science Fiction", "Sci-Fi", "Sci-Fi & Fantasy"),
        Lucide.heartCrack to listOf("Soap"),
        Lucide.trophy to listOf("Sport", "Sports"),
        Lucide.zap to listOf("Suspense", "Thriller"),
        Lucide.micVocal to listOf("Talk", "Talk Show"),
        Lucide.swords to listOf("War"),
        Lucide.landmark to listOf("War & Politics"),
        Lucide.cactus to listOf("Western"),
      )
    val icons = mutableMapOf<String, Lucide>()
    for ((icon, names) in groups) {
      for (name in names) icons[key(name)] = icon
    }
    icons
  }
}
