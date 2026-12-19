package app.navigator.core

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Typed key-value storage that stands in for `UserDefaults`. The app module
 * backs it with DataStore or SharedPreferences; tests use
 * `InMemorySettingsStore`.
 *
 * Each getter returns null when the key is missing or holds another kind of
 * value, like `UserDefaults.object(forKey:) as? T`. Setters replace any value
 * of another kind under the same key.
 */
public interface SettingsStore {
  public fun contains(key: String): Boolean

  public fun getBoolean(key: String): Boolean?

  public fun getInt(key: String): Int?

  public fun getLong(key: String): Long?

  public fun getDouble(key: String): Double?

  public fun getString(key: String): String?

  public fun getStringList(key: String): List<String>?

  /** Raw bytes, for `UserDefaults.data(forKey:)`. */
  public fun getBytes(key: String): ByteArray?

  public fun setBoolean(key: String, value: Boolean)

  public fun setInt(key: String, value: Int)

  public fun setLong(key: String, value: Long)

  public fun setDouble(key: String, value: Double)

  public fun setString(key: String, value: String)

  public fun setStringList(key: String, value: List<String>)

  public fun setBytes(key: String, value: ByteArray)

  public fun remove(key: String)
}

/** A `SettingsStore` that keeps values in memory, for tests and previews. */
public class InMemorySettingsStore : SettingsStore {
  private val values = ConcurrentHashMap<String, Any>()

  override fun contains(key: String): Boolean = values.containsKey(key)

  override fun getBoolean(key: String): Boolean? = values[key] as? Boolean

  override fun getInt(key: String): Int? = values[key] as? Int

  override fun getLong(key: String): Long? = values[key] as? Long

  override fun getDouble(key: String): Double? = values[key] as? Double

  override fun getString(key: String): String? = values[key] as? String

  override fun getStringList(key: String): List<String>? =
    (values[key] as? List<*>)?.map { it as? String ?: return null }

  override fun getBytes(key: String): ByteArray? = (values[key] as? ByteArray)?.copyOf()

  override fun setBoolean(key: String, value: Boolean) {
    values[key] = value
  }

  override fun setInt(key: String, value: Int) {
    values[key] = value
  }

  override fun setLong(key: String, value: Long) {
    values[key] = value
  }

  override fun setDouble(key: String, value: Double) {
    values[key] = value
  }

  override fun setString(key: String, value: String) {
    values[key] = value
  }

  override fun setStringList(key: String, value: List<String>) {
    values[key] = value.toList()
  }

  override fun setBytes(key: String, value: ByteArray) {
    values[key] = value.copyOf()
  }

  override fun remove(key: String) {
    values.remove(key)
  }
}

/**
 * How the app chooses light or dark. Matches the mobile app's
 * `navigator.appearance` preference.
 */
public enum class AppearancePreference(public val rawValue: String) {
  system("system"),
  light("light"),
  dark("dark"),
  ;

  public val title: String
    get() = when (this) {
      system -> "System"
      light -> "Light"
      dark -> "Dark"
    }

  public companion object {
    public fun fromRawValue(raw: String): AppearancePreference? = entries.firstOrNull { it.rawValue == raw }
  }
}

/**
 * Person-facing preferences, saved in a `SettingsStore`. The app reads one
 * shared instance and applies it app-wide.
 */
public class AppSettings(private val defaults: SettingsStore) {
  public object Key {
    public const val appearance: String = "navigator.appearance"
    public const val hapticsEnabled: String = "navigator.haptics.enabled"
    public const val liquidGlassEnabled: String = "navigator.liquidGlass.enabled"
    public const val askNavigatorEnabled: String = "navigator.askNavigator.enabled"
    public const val subtitleSize: String = "navigator.subtitles.size"
    public const val subtitleColor: String = "navigator.subtitles.color"
    public const val subtitleOutline: String = "navigator.subtitles.outline"
  }

  private val _appearance = MutableStateFlow(
    defaults.getString(Key.appearance)?.let { AppearancePreference.fromRawValue(it) } ?: AppearancePreference.system,
  )

  /** System, light or dark. The default follows the system. */
  public val appearance: StateFlow<AppearancePreference> = _appearance.asStateFlow()

  public fun setAppearance(value: AppearancePreference) {
    _appearance.value = value
    defaults.setString(Key.appearance, value.rawValue)
  }

  private val _hapticsEnabled = MutableStateFlow(defaults.getBoolean(Key.hapticsEnabled) ?: true)

  /** When off, the app triggers no haptics at all. On by default. */
  public val hapticsEnabled: StateFlow<Boolean> = _hapticsEnabled.asStateFlow()

  public fun setHapticsEnabled(value: Boolean) {
    _hapticsEnabled.value = value
    defaults.setBoolean(Key.hapticsEnabled, value)
  }

  private val _liquidGlassEnabled = MutableStateFlow(defaults.getBoolean(Key.liquidGlassEnabled) ?: true)

  /**
   * When off, glass surfaces use their solid fallback even where the
   * system offers Liquid Glass. On by default. Reduce Transparency still
   * wins when this is on; see `LiquidGlassPolicy`.
   */
  public val liquidGlassEnabled: StateFlow<Boolean> = _liquidGlassEnabled.asStateFlow()

  public fun setLiquidGlassEnabled(value: Boolean) {
    _liquidGlassEnabled.value = value
    defaults.setBoolean(Key.liquidGlassEnabled, value)
  }

  private val _askNavigatorEnabled = MutableStateFlow(defaults.getBoolean(Key.askNavigatorEnabled) ?: true)

  /** Shows Ask Navigator in the tab bar. On by default. */
  public val askNavigatorEnabled: StateFlow<Boolean> = _askNavigatorEnabled.asStateFlow()

  public fun setAskNavigatorEnabled(value: Boolean) {
    _askNavigatorEnabled.value = value
    defaults.setBoolean(Key.askNavigatorEnabled, value)
  }

  private val _subtitleSize = MutableStateFlow(
    defaults.getString(Key.subtitleSize)?.let { SubtitleSize.fromRawValue(it) } ?: SubtitleSize.standard,
  )

  /** Text subtitle size. Standard by default. */
  public val subtitleSize: StateFlow<SubtitleSize> = _subtitleSize.asStateFlow()

  public fun setSubtitleSize(value: SubtitleSize) {
    _subtitleSize.value = value
    defaults.setString(Key.subtitleSize, value.rawValue)
  }

  private val _subtitleColor = MutableStateFlow(
    defaults.getString(Key.subtitleColor)?.let { SubtitleColor.fromRawValue(it) } ?: SubtitleColor.white,
  )

  /** Text subtitle color. White by default. */
  public val subtitleColor: StateFlow<SubtitleColor> = _subtitleColor.asStateFlow()

  public fun setSubtitleColor(value: SubtitleColor) {
    _subtitleColor.value = value
    defaults.setString(Key.subtitleColor, value.rawValue)
  }

  private val _subtitleOutline = MutableStateFlow(
    defaults.getString(Key.subtitleOutline)?.let { SubtitleOutline.fromRawValue(it) } ?: SubtitleOutline.thin,
  )

  /** The black outline around text subtitles. Thin by default. */
  public val subtitleOutline: StateFlow<SubtitleOutline> = _subtitleOutline.asStateFlow()

  public fun setSubtitleOutline(value: SubtitleOutline) {
    _subtitleOutline.value = value
    defaults.setString(Key.subtitleOutline, value.rawValue)
  }

  /**
   * Whether the subtitle appearance differs from the defaults, for the
   * Reset button.
   */
  public val subtitleAppearanceIsDefault: Boolean
    get() = _subtitleSize.value == SubtitleSize.standard &&
      _subtitleColor.value == SubtitleColor.white &&
      _subtitleOutline.value == SubtitleOutline.thin

  public fun resetSubtitleAppearance() {
    setSubtitleSize(SubtitleSize.standard)
    setSubtitleColor(SubtitleColor.white)
    setSubtitleOutline(SubtitleOutline.thin)
  }
}

/**
 * Decides between native Liquid Glass and the solid fallback, as the mobile
 * app's `liquid-glass-preference.ts` does.
 */
public object LiquidGlassPolicy {
  /**
   * Native glass needs a system that draws it, Reduce Transparency off,
   * and the app setting on.
   */
  public fun usesNativeGlass(systemSupportsGlass: Boolean, reduceTransparency: Boolean, enabledInSettings: Boolean): Boolean =
    systemSupportsGlass && !reduceTransparency && enabledInSettings
}
