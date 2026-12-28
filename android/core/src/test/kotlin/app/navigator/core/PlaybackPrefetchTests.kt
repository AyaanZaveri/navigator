package app.navigator.core

import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class PlaybackPrefetchTests {
  // Date(timeIntervalSinceReferenceDate:) counts from 2001-01-01.
  private val now: Instant = Instant.parse("2001-01-01T00:00:00Z").plusSeconds(1_000_000)

  private fun key(source: String?, item: String = "movie", account: String = "server|user"): PlaybackPrefetchKey =
    PlaybackPrefetchKey(account = account, itemID = item, sourceID = source)

  private fun lookup(created: Instant, resolvedSourceID: String?) =
    PlaybackPrefetchPolicy.StoredLookup(created = created, resolvedSourceID = resolvedSourceID)

  @Test
  fun `play takes the title page lookup`() {
    val stored = mapOf(key(null) to lookup(now, "first"))
    assertEquals(key(null), PlaybackPrefetchPolicy.match(key(null), stored, now.plusSeconds(30)))
  }

  @Test
  fun `a chosen stream takes its own lookup or a default that resolved to it`() {
    val stored = mapOf(
      key(null) to lookup(now, "first"),
      key("second") to lookup(now, "second"),
    )
    assertEquals(key("second"), PlaybackPrefetchPolicy.match(key("second"), stored, now))
    // the default lookup already holds the first stream's session.
    assertEquals(key(null), PlaybackPrefetchPolicy.match(key("first"), stored, now))
    // a stream nobody looked up gets nothing.
    assertNull(PlaybackPrefetchPolicy.match(key("third"), stored, now))
  }

  @Test
  fun `a default lookup still in flight serves only play`() {
    // not resolved yet, so its version is unknown.
    val stored = mapOf(key(null) to lookup(now, null))
    assertEquals(key(null), PlaybackPrefetchPolicy.match(key(null), stored, now))
    assertNull(PlaybackPrefetchPolicy.match(key("first"), stored, now))
  }

  @Test
  fun `lookups expire after five minutes`() {
    val stored = mapOf(key(null) to lookup(now, "first"))
    assertNotNull(PlaybackPrefetchPolicy.match(key(null), stored, now.plusSeconds(299)))
    assertNull(PlaybackPrefetchPolicy.match(key(null), stored, now.plusSeconds(300)))
    assertNull(PlaybackPrefetchPolicy.match(key("first"), stored, now.plusSeconds(301)))
  }

  @Test
  fun `lookups never cross accounts or items`() {
    val stored = mapOf(key(null) to lookup(now, "first"))
    assertNull(PlaybackPrefetchPolicy.match(key(null, account = "other|user"), stored, now))
    assertNull(PlaybackPrefetchPolicy.match(key(null, item = "episode"), stored, now))
  }

  @Test
  fun `a resolved target serves only its title, account and watch state`() {
    val session = StoredSession("https://jf.example", null, "user", "User", "token", "device")
    val ready = ResolvedPlayTarget("show", MediaItem(id = "episode", kind = MediaKind.episode, name = "Pilot"), session, watchRevision = 1, created = now)
    assertTrue(ready.serves("show", session, watchRevision = 1, now = now))
    assertFalse(ready.serves("movie", session, watchRevision = 1, now = now))
    assertFalse(ready.serves("show", session.copy(userID = "other"), watchRevision = 1, now = now))
    // an episode ended, so the show's next one moved.
    assertFalse(ready.serves("show", session, watchRevision = 2, now = now))
    assertFalse(ready.serves("show", session, watchRevision = 1, now = now.plusSeconds(300)))
  }

  @Test
  fun `prefetch is on by default and saves`() {
    // a fresh in-memory store stands in for a uuid-named UserDefaults suite.
    val store = InMemorySettingsStore()
    val preferences = PlaybackPreferences(defaults = store)
    assertTrue(preferences.prefetchPlayback.value)
    preferences.setPrefetchPlayback(false)
    assertFalse(PlaybackPreferences(defaults = store).prefetchPlayback.value)
  }
}
