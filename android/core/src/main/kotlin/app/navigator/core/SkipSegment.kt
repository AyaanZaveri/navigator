package app.navigator.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Shared contract for skip segments, between the Jellyfin loader, the online
// timing providers, the merge rules in `SkipSegmentPlan` and the player.
// Plan: apple/docs/skip-and-next-episode.md.

/** A part of a video the viewer may want to skip, in seconds of the file. */
public data class SkipSegment(
  val kind: Kind,
  /** Start in seconds, inclusive. */
  val start: Double,
  /** End in seconds, exclusive. */
  val end: Double,
  val source: Source,
  val trust: Trust = Trust.exact,
  /** The provider's confidence in 0...1, when it gives one. */
  val confidence: Double? = null,
) {
  @Serializable
  public enum class Kind(public val rawValue: String) {
    @SerialName("intro")
    intro("intro"),

    @SerialName("recap")
    recap("recap"),

    @SerialName("credits")
    credits("credits"),

    @SerialName("preview")
    preview("preview"),

    @SerialName("commercial")
    commercial("commercial"),
    ;

    public companion object {
      public fun fromRawValue(raw: String): Kind? = entries.firstOrNull { it.rawValue == raw }
    }
  }

  /** Where the timing came from. Jellyfin always outranks the others. */
  @Serializable
  public enum class Source(public val rawValue: String) {
    @SerialName("jellyfin")
    jellyfin("jellyfin"),

    @SerialName("theIntroDB")
    theIntroDB("theIntroDB"),

    @SerialName("skipDB")
    skipDB("skipDB"),

    @SerialName("introDB")
    introDB("introDB"),
    ;

    public companion object {
      public fun fromRawValue(raw: String): Source? = entries.firstOrNull { it.rawValue == raw }
    }
  }

  /**
   * How well an online timing matches this file. Jellyfin segments are
   * `exact`: the server made them from this file.
   */
  @Serializable
  public enum class Trust(public val rawValue: String) {
    /** Made from this file, or an online match within 2 seconds. */
    @SerialName("exact")
    exact("exact"),

    /** An online match the provider vouches for, within 15 seconds. */
    @SerialName("verified")
    verified("verified"),

    /**
     * A timing that may come from another release. Ask only, and only
     * for short intros.
     */
    @SerialName("unverified")
    unverified("unverified"),
    ;

    public companion object {
      public fun fromRawValue(raw: String): Trust? = entries.firstOrNull { it.rawValue == raw }
    }
  }

  val duration: Double get() = end - start

  public fun contains(time: Double): Boolean = time >= start && time < end
}

/** What the player does when playback reaches a segment of one kind. */
@Serializable
public enum class SkipSegmentAction(public val rawValue: String) {
  /** Show a Skip button. */
  @SerialName("ask")
  ask("ask"),

  /** Skip at once and offer Undo. */
  @SerialName("skip")
  skip("skip"),

  /** Do nothing. */
  @SerialName("off")
  off("off"),
  ;

  public companion object {
    public fun fromRawValue(raw: String): SkipSegmentAction? = entries.firstOrNull { it.rawValue == raw }
  }
}

/** What an online provider needs to find a title's timings. */
public data class SkipTimingQuery(
  val kind: Kind,
  /** The movie's IDs, or the show's for an episode. */
  val imdbID: String? = null,
  val tmdbID: Int? = null,
  val tvdbID: Int? = null,
  /** The episode's own TVDB ID, when the server has it. */
  val tvdbEpisodeID: Int? = null,
  val season: Int? = null,
  val episode: Int? = null,
  /** The file's runtime in seconds, used to match the release. */
  val durationSeconds: Double,
) {
  public enum class Kind(public val rawValue: String) {
    movie("movie"),
    episode("episode"),
    ;

    public companion object {
      public fun fromRawValue(raw: String): Kind? = entries.firstOrNull { it.rawValue == raw }
    }
  }
}

/**
 * An online source of skip timings, such as TheIntroDB. Returns segments
 * already checked against the query's runtime, with `trust` set. An empty
 * list means the provider has no timings. Throws only for failures, which
 * the caller treats as no answer.
 */
public interface SkipTimingLookup {
  public val source: SkipSegment.Source

  public suspend fun segments(query: SkipTimingQuery): List<SkipSegment>
}
