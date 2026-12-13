package app.navigator.core.player

/** What the chrome and the loading screen say about the title. */
public data class PlayerMetadata(
  /** The show or movie name. */
  val title: String,
  /** `S1 E2 · Episode title` for an episode. */
  val subtitle: String? = null,
  val releaseYear: Int? = null,
  val artwork: String? = null,
  val fallbackArtwork: String? = null,
  val logo: String? = null,
) {
  /** The 14-point line above the title: the episode line, or the year. */
  val metadataLine: String?
    get() {
      subtitle?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
      val year = releaseYear
      if (year != null && year > 0) return year.toString()
      return null
    }

  public companion object {
    /**
     * The mobile `buildPlayerMetadata` (the second Swift initializer): an
     * episode names its show as the title and puts the code and episode
     * name on the line above.
     */
    // a named factory, not an invoke overload: PlayerMetadata(title = "x") would be ambiguous.
    public fun build(
      title: String?,
      episodeTitle: String? = null,
      episodeCode: String? = null,
      releaseYear: Int? = null,
      artwork: String? = null,
      fallbackArtwork: String? = null,
      logo: String? = null,
    ): PlayerMetadata {
      val show = title?.trim()?.takeIf { it.isNotEmpty() } ?: "Playback"
      val episode = episodeTitle?.trim()?.takeIf { it.isNotEmpty() }
      val code = episodeCode?.trim()?.takeIf { it.isNotEmpty() }
      if (code != null) {
        val name = episode?.takeIf { it != show }
        return PlayerMetadata(
          title = show,
          subtitle = listOfNotNull(code, name).joinToString(" · "),
          artwork = artwork,
          fallbackArtwork = fallbackArtwork,
          logo = logo,
        )
      }
      return PlayerMetadata(
        title = show,
        releaseYear = releaseYear,
        artwork = artwork,
        fallbackArtwork = fallbackArtwork,
        logo = logo,
      )
    }
  }
}
