package app.navigator.platform

import android.content.Context
import android.content.SharedPreferences
import app.navigator.core.SettingsStore
import java.util.Base64
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * `UserDefaults.standard` for `AppSettings`, `PlaybackPreferences`,
 * `TrackPreferenceStore` and `LocalLikes`, backed by one private
 * SharedPreferences file.
 *
 * SharedPreferences stores booleans, ints, longs and strings natively.
 * Doubles, ordered string lists and bytes have no native type, so they are
 * kept as text under a reserved key prefix. Each getter then returns null
 * for a value of another type, as [app.navigator.core.InMemorySettingsStore]
 * does, and a setter replaces whatever type the key held before.
 */
class SharedPreferencesSettingsStore(private val preferences: SharedPreferences) : SettingsStore {
  override fun contains(key: String): Boolean =
    preferences.contains(key) || encodedKinds.any { preferences.contains(it.prefix + key) }

  override fun getBoolean(key: String): Boolean? = typed(key) { getBoolean(key, false) }

  override fun getInt(key: String): Int? = typed(key) { getInt(key, 0) }

  override fun getLong(key: String): Long? = typed(key) { getLong(key, 0L) }

  override fun getDouble(key: String): Double? = encoded(Encoded.double, key)?.toDoubleOrNull()

  override fun getString(key: String): String? = typed(key) { getString(key, null) }

  override fun getStringList(key: String): List<String>? {
    val text = encoded(Encoded.stringList, key) ?: return null
    return runCatching { Json.decodeFromString(listSerializer, text) }.getOrNull()
  }

  override fun getBytes(key: String): ByteArray? {
    val text = encoded(Encoded.bytes, key) ?: return null
    return runCatching { Base64.getDecoder().decode(text) }.getOrNull()
  }

  /** The native value of [key], or null when it is missing or of another type. */
  private inline fun <T> typed(key: String, read: SharedPreferences.() -> T): T? {
    if (!preferences.contains(key)) return null
    // sharedpreferences throws on a type mismatch; the swift accessors return nil.
    return try {
      preferences.read()
    } catch (_: ClassCastException) {
      null
    }
  }

  private fun encoded(kind: Encoded, key: String): String? = typed(kind.prefix + key) { getString(kind.prefix + key, null) }

  override fun setBoolean(key: String, value: Boolean) = write(key) { putBoolean(key, value) }

  override fun setInt(key: String, value: Int) = write(key) { putInt(key, value) }

  override fun setLong(key: String, value: Long) = write(key) { putLong(key, value) }

  // the text form round-trips every double exactly.
  override fun setDouble(key: String, value: Double) =
    write(key) { putString(Encoded.double.prefix + key, value.toString()) }

  override fun setString(key: String, value: String) = write(key) { putString(key, value) }

  override fun setStringList(key: String, value: List<String>) =
    write(key) { putString(Encoded.stringList.prefix + key, Json.encodeToString(listSerializer, value)) }

  override fun setBytes(key: String, value: ByteArray) =
    write(key) { putString(Encoded.bytes.prefix + key, Base64.getEncoder().encodeToString(value)) }

  override fun remove(key: String) {
    preferences.edit().apply { clear(key) }.apply()
  }

  private inline fun write(key: String, block: SharedPreferences.Editor.() -> Unit) {
    preferences.edit().apply {
      clear(key)
      block()
    }.apply()
  }

  /** Removes every typed slot of [key]; the following put wins in the same edit. */
  private fun SharedPreferences.Editor.clear(key: String) {
    remove(key)
    for (kind in encodedKinds) remove(kind.prefix + key)
  }

  private enum class Encoded(val prefix: String) {
    // a control character keeps these apart from every real key.
    double("\u0001double/"),
    stringList("\u0001list/"),
    bytes("\u0001bytes/"),
  }

  companion object {
    /** The private preferences file that holds the settings. */
    const val FILE_NAME: String = "navigator_settings"

    private val encodedKinds = Encoded.entries
    private val listSerializer = ListSerializer(String.serializer())

    fun create(context: Context): SharedPreferencesSettingsStore =
      SharedPreferencesSettingsStore(context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE))
  }
}
