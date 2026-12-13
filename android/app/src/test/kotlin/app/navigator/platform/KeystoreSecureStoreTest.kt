package app.navigator.platform

import app.navigator.core.KeychainStore
import app.navigator.core.StoredSession
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class KeystoreSecureStoreTest {
  /** The production cipher with a key made on the jvm, as the android keystore is not here. */
  private fun cipher(): AesGcmCipher {
    val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    return AesGcmCipher { key }
  }

  @Test
  fun `a saved value reads back and is not stored in plain text`() {
    val preferences = FakeSharedPreferences()
    val store = KeystoreSecureStore(preferences, cipher())

    store.setString("hunter2 token", "app.navigator.apple.session/jellyfin")

    assertEquals("hunter2 token", store.string("app.navigator.apple.session/jellyfin"))
    val stored = preferences.values["app.navigator.apple.session/jellyfin"] as String
    assertFalse(stored.contains("hunter2"))
  }

  @Test
  fun `each save uses a fresh iv`() {
    val preferences = FakeSharedPreferences()
    val store = KeystoreSecureStore(preferences, cipher())

    store.setString("same", "a")
    val first = preferences.values["a"]
    store.setString("same", "a")

    assertNotEquals(first, preferences.values["a"])
    assertEquals("same", store.string("a"))
  }

  @Test
  fun `a null value removes the key`() {
    val preferences = FakeSharedPreferences()
    val store = KeystoreSecureStore(preferences, cipher())

    store.setString("value", "k")
    store.setString(null, "k")

    assertNull(store.string("k"))
    assertFalse(preferences.contains("k"))
  }

  @Test
  fun `a value another key sealed reads as missing and is removed`() {
    val preferences = FakeSharedPreferences()
    KeystoreSecureStore(preferences, cipher()).setString("secret", "k")

    // a restored file or a cleared keystore: the current key cannot open the value.
    val store = KeystoreSecureStore(preferences, cipher())

    assertNull(store.string("k"))
    assertFalse(preferences.contains("k"))
  }

  @Test
  fun `damaged text reads as missing`() {
    val preferences = FakeSharedPreferences()
    preferences.values["k"] = "not base64 !!"
    val store = KeystoreSecureStore(preferences, cipher())

    assertNull(store.string("k"))
    assertFalse(preferences.contains("k"))
  }

  @Test
  fun `the keychain store round trips a session through it`() {
    val store = KeystoreSecureStore(FakeSharedPreferences(), cipher())
    val keychain = KeychainStore(store = store)
    val session = StoredSession(
      server = "https://demo.jellyfin.org/stable",
      serverName = "Demo",
      userID = "user",
      userName = "demo",
      accessToken = "token",
      deviceID = "DEVICE",
    )

    keychain.save(session)

    assertEquals(session, keychain.load())
    keychain.delete()
    assertNull(keychain.load())
  }
}
