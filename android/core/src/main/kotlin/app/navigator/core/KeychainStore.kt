package app.navigator.core

import java.util.concurrent.ConcurrentHashMap

/**
 * The platform's secret storage, one text value per key. The app module
 * supplies an Android Keystore backed store; tests and previews use
 * [InMemorySecureStore].
 */
public interface SecureStore {
  /** The value saved under [key], or null when there is none. */
  public fun string(key: String): String?

  /** Saves [value] under [key]. A null value removes the key. */
  public fun setString(value: String?, key: String)

  public companion object {
    /**
     * The store `KeychainStore()` uses when no store is passed, like the
     * Keychain behind the Swift default init. The app module replaces it
     * with its Android Keystore store at startup.
     */
    // swift reaches the keychain globally; core has no android types, so the app sets this.
    @Volatile
    public var default: SecureStore = InMemorySecureStore()
  }
}

/** A [SecureStore] that keeps values in memory, for tests and previews. */
public class InMemorySecureStore(initial: Map<String, String> = emptyMap()) : SecureStore {
  private val values = ConcurrentHashMap(initial)

  override fun string(key: String): String? = values[key]

  override fun setString(value: String?, key: String) {
    if (value == null) values.remove(key) else values[key] = value
  }
}

/**
 * Stores the signed-in session as one secret item. The item is readable
 * after the first unlock so a background refresh can use it, and it stays
 * on this device.
 */
public class KeychainStore(
  internal val service: String = "app.navigator.apple.session",
  internal val account: String = "jellyfin",
  private val store: SecureStore = SecureStore.default,
) {
  public sealed class KeychainError(message: String) : Exception(message) {
    /** The platform store failed with this status code. */
    public class UnexpectedStatus(public val status: Int) : KeychainError("The secure store failed with status $status.") {
      override fun equals(other: Any?): Boolean = other is UnexpectedStatus && other.status == status

      override fun hashCode(): Int = status
    }
  }

  // the keychain item is identified by service and account; one store key carries both.
  private val key: String
    get() = "$service/$account"

  public fun load(): StoredSession? {
    val text = store.string(key) ?: return null
    return NavigatorJson.decodeFromString(StoredSession.serializer(), text)
  }

  public fun save(session: StoredSession) {
    store.setString(NavigatorJson.encodeToString(StoredSession.serializer(), session), key)
  }

  public fun delete() {
    store.setString(null, key)
  }
}
