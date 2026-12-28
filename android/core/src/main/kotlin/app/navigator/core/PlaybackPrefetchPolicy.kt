package app.navigator.core

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Which playback lookup a prefetch made, and when Play may reuse it.
 *
 * Ported from the desktop's title warmup (`lib/media/title-playback-warmup.ts`):
 * a lookup made while a title's page is open is reused by Play for five
 * minutes, then dropped, because the resume point and the server's links
 * age.
 */
public data class PlaybackPrefetchKey(
  /** The server and user, so a lookup never crosses accounts. */
  val account: String,
  val itemID: String,
  /** Null asks for the server's default version, as Play does. */
  val sourceID: String?,
)

public object PlaybackPrefetchPolicy {
  /**
   * A stored lookup: when it finished and which version the server chose.
   * Stands in for Swift's `(created: Date, resolvedSourceID: String?)` tuple.
   */
  public data class StoredLookup(val created: Instant, val resolvedSourceID: String?)

  /** How long a finished lookup stays usable, in seconds. */
  // same as desktop's TITLE_WARMUP_TTL.
  public const val lifetime: Double = 5.0 * 60

  /** How long a title page must stay open before its lookup starts. */
  // desktop waits 1.2 s; a quick pass through a page costs nothing.
  public val titleDwell: Duration = 1200.milliseconds

  /** How long the stream list must stay up before its first streams warm. */
  public val streamDwell: Duration = 400.milliseconds

  /** How many streams at the top of the list warm on the stream page. */
  public const val streamCount: Int = 2

  /** The opening bytes warmed per stream. */
  // aetherengine's default budget; covers the header and cues of a large
  // matroska remux.
  public const val warmBytes: Long = 8L shl 20

  /**
   * How long Play waits for a warm still downloading before it opens
   * the file itself.
   */
  // the engine adopts only a finished warm. a cold open pays the debrid
  // link's 2 to 3 s first byte again, so a warm that already has its
  // connection usually finishes sooner. past this, it is likely stuck.
  public val warmJoinLimit: Duration = 3.seconds

  /**
   * How long a playback that is ready to start waits for the account's
   * track preferences before it uses the saved copy.
   */
  // they rarely change, so a stale copy costs less than a visible wait.
  public val trackPreferenceLimit: Duration = 300.milliseconds

  public fun isFresh(created: Instant, now: Instant): Boolean =
    java.time.Duration.between(created, now).toNanos() / 1_000_000_000.0 < lifetime

  /**
   * The stored lookup that serves `request`: its own key, or, for a
   * chosen version, a default lookup that resolved to that same version.
   * Expired entries never match.
   */
  public fun match(
    request: PlaybackPrefetchKey,
    stored: Map<PlaybackPrefetchKey, StoredLookup>,
    now: Instant,
  ): PlaybackPrefetchKey? {
    val own = stored[request]
    if (own != null && isFresh(own.created, now)) return request
    val source = request.sourceID ?: return null
    val fallback = PlaybackPrefetchKey(account = request.account, itemID = request.itemID, sourceID = null)
    val entry = stored[fallback]
    if (entry != null && isFresh(entry.created, now) && entry.resolvedSourceID == source) {
      return fallback
    }
    return null
  }
}

/**
 * What Play starts for a title, found before Play is pressed. A show needs
 * three requests to find its episode.
 */
public data class ResolvedPlayTarget(
  val itemID: String,
  val target: MediaItem,
  val session: StoredSession,
  /** `AppModel.watchProgressRevision`, because watching moves a show's next episode. */
  val watchRevision: Int,
  val created: Instant = Instant.now(),
) {
  /** Whether Play for this title may use the target now. */
  public fun serves(itemID: String, session: StoredSession, watchRevision: Int, now: Instant = Instant.now()): Boolean =
    this.itemID == itemID && this.session == session && this.watchRevision == watchRevision &&
      PlaybackPrefetchPolicy.isFresh(created, now)
}
