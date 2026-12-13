package app.navigator.platform

import android.content.SharedPreferences

/**
 * An in-memory [SharedPreferences] for JVM tests. Typed getters throw
 * [ClassCastException] on a type mismatch, as the platform class does.
 */
class FakeSharedPreferences : SharedPreferences {
  val values = LinkedHashMap<String, Any?>()

  override fun getAll(): MutableMap<String, *> = LinkedHashMap(values)

  override fun getString(key: String, defValue: String?): String? = if (key in values) values[key] as String? else defValue

  @Suppress("UNCHECKED_CAST")
  override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
    if (key in values) values[key] as MutableSet<String>? else defValues

  override fun getInt(key: String, defValue: Int): Int = if (key in values) values[key] as Int else defValue

  override fun getLong(key: String, defValue: Long): Long = if (key in values) values[key] as Long else defValue

  override fun getFloat(key: String, defValue: Float): Float = if (key in values) values[key] as Float else defValue

  override fun getBoolean(key: String, defValue: Boolean): Boolean = if (key in values) values[key] as Boolean else defValue

  override fun contains(key: String): Boolean = key in values

  override fun edit(): SharedPreferences.Editor = Editor()

  override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

  override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

  private inner class Editor : SharedPreferences.Editor {
    private val puts = LinkedHashMap<String, Any?>()
    private val removals = LinkedHashSet<String>()
    private var clearAll = false

    override fun putString(key: String, value: String?) = apply { puts[key] = value }

    override fun putStringSet(key: String, values: MutableSet<String>?) = apply { puts[key] = values }

    override fun putInt(key: String, value: Int) = apply { puts[key] = value }

    override fun putLong(key: String, value: Long) = apply { puts[key] = value }

    override fun putFloat(key: String, value: Float) = apply { puts[key] = value }

    override fun putBoolean(key: String, value: Boolean) = apply { puts[key] = value }

    override fun remove(key: String) = apply { removals += key }

    override fun clear() = apply { clearAll = true }

    // like the platform editor: clear first, then removals, then puts.
    override fun commit(): Boolean {
      if (clearAll) values.clear()
      for (key in removals) values.remove(key)
      for ((key, value) in puts) if (value == null) values.remove(key) else values[key] = value
      return true
    }

    override fun apply() {
      commit()
    }
  }
}
