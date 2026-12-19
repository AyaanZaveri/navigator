package app.navigator.platform

import app.navigator.core.AppSettings
import app.navigator.core.AppearancePreference
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class SharedPreferencesSettingsStoreTest {
  private val preferences = FakeSharedPreferences()
  private val store = SharedPreferencesSettingsStore(preferences)

  @Test
  fun `every value type round trips`() {
    store.setBoolean("bool", true)
    store.setInt("int", 42)
    store.setLong("long", 1L shl 40)
    store.setDouble("double", 0.1 + 0.2)
    store.setString("string", "hello")
    store.setStringList("list", listOf("b", "a", "b"))
    store.setBytes("bytes", byteArrayOf(0, 1, -1, 127))

    assertEquals(true, store.getBoolean("bool"))
    assertEquals(42, store.getInt("int"))
    assertEquals(1L shl 40, store.getLong("long"))
    assertEquals(0.1 + 0.2, store.getDouble("double"))
    assertEquals("hello", store.getString("string"))
    assertEquals(listOf("b", "a", "b"), store.getStringList("list"))
    assertContentEquals(byteArrayOf(0, 1, -1, 127), store.getBytes("bytes"))
  }

  @Test
  fun `missing keys read as null`() {
    assertNull(store.getBoolean("missing"))
    assertNull(store.getInt("missing"))
    assertNull(store.getDouble("missing"))
    assertNull(store.getStringList("missing"))
    assertFalse(store.contains("missing"))
  }

  @Test
  fun `a value of another type reads as null, like the in-memory store`() {
    store.setString("key", "text")

    assertNull(store.getBoolean("key"))
    assertNull(store.getInt("key"))
    assertNull(store.getDouble("key"))
    assertNull(store.getStringList("key"))
  }

  @Test
  fun `a setter replaces the value of any other type`() {
    store.setDouble("key", 1.5)
    store.setStringList("key", listOf("a"))
    store.setInt("key", 3)

    assertEquals(3, store.getInt("key"))
    assertNull(store.getDouble("key"))
    assertNull(store.getStringList("key"))
    assertEquals(1, preferences.values.size)
  }

  @Test
  fun `contains and remove cover encoded types`() {
    store.setDouble("double", 2.0)
    store.setBytes("bytes", byteArrayOf(1))

    assertTrue(store.contains("double"))
    assertTrue(store.contains("bytes"))

    store.remove("double")
    store.remove("bytes")

    assertFalse(store.contains("double"))
    assertFalse(store.contains("bytes"))
    assertTrue(preferences.values.isEmpty())
  }

  @Test
  fun `app settings persist through it`() {
    AppSettings(store).apply {
      setAppearance(AppearancePreference.dark)
      setHapticsEnabled(false)
    }

    val reloaded = AppSettings(SharedPreferencesSettingsStore(preferences))

    assertEquals(AppearancePreference.dark, reloaded.appearance.value)
    assertEquals(false, reloaded.hapticsEnabled.value)
  }
}
