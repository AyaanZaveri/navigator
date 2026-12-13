package app.navigator.ui.settings

import app.navigator.core.MetadataPreferences
import app.navigator.core.MetadataProvider
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class MetadataCredentialTest {
  @Test
  fun `a new token moves cinemeta to tmdb`() {
    val updated = MetadataCredential.tmdb.set("token", MetadataPreferences(provider = MetadataProvider.cinemeta))
    assertEquals(MetadataProvider.tmdb, updated.provider)
    assertEquals("token", updated.tmdbToken)
  }

  @Test
  fun `a new token keeps jellyfin as the source`() {
    val updated = MetadataCredential.tmdb.set("token", MetadataPreferences(provider = MetadataProvider.jellyfin))
    assertEquals(MetadataProvider.jellyfin, updated.provider)
  }

  @Test
  fun `removing the token moves tmdb back to jellyfin`() {
    val current = MetadataPreferences(provider = MetadataProvider.tmdb, tmdbToken = "token", mdbListKey = "key")
    val updated = MetadataCredential.tmdb.set(null, current)
    assertEquals(MetadataProvider.jellyfin, updated.provider)
    assertNull(updated.tmdbToken)
    assertEquals("key", updated.mdbListKey)
  }

  @Test
  fun `the mdblist key leaves the source alone`() {
    val current = MetadataPreferences(provider = MetadataProvider.tmdb, tmdbToken = "token")
    val updated = MetadataCredential.mdblist.set("key", current)
    assertEquals(MetadataProvider.tmdb, updated.provider)
    assertEquals("key", MetadataCredential.mdblist.value(updated))
    assertNull(MetadataCredential.mdblist.set(null, updated).mdbListKey)
  }

  @Test
  fun `route ids map back to credentials`() {
    assertEquals(MetadataCredential.tmdb, MetadataCredential.fromRawValue("tmdb"))
    assertEquals(MetadataCredential.mdblist, MetadataCredential.fromRawValue("mdblist"))
    assertNull(MetadataCredential.fromRawValue("trakt"))
  }
}
