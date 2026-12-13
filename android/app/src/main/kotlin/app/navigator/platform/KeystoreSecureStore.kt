package app.navigator.platform

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.navigator.core.SecureStore
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and decrypts one value. [AesGcmCipher] is the only production
 * implementation; the seam exists so the JVM tests can run the same store
 * code with a key the test makes.
 */
interface SecretCipher {
  fun encrypt(plain: ByteArray): ByteArray

  /** Throws [GeneralSecurityException] when the blob was not made by this key. */
  fun decrypt(blob: ByteArray): ByteArray
}

/**
 * AES-256-GCM with a random 12-byte IV per value. The output is the IV
 * followed by the ciphertext and its 16-byte tag.
 */
class AesGcmCipher(private val key: () -> SecretKey) : SecretCipher {
  override fun encrypt(plain: ByteArray): ByteArray {
    val cipher = Cipher.getInstance(TRANSFORMATION)
    // the keystore refuses caller-chosen ivs by default, so let the cipher pick one.
    cipher.init(Cipher.ENCRYPT_MODE, key())
    val iv = cipher.iv
    check(iv.size == IV_BYTES) { "unexpected gcm iv size ${iv.size}" }
    return iv + cipher.doFinal(plain)
  }

  override fun decrypt(blob: ByteArray): ByteArray {
    if (blob.size <= IV_BYTES) throw GeneralSecurityException("secret blob is too short")
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, blob, 0, IV_BYTES))
    return cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
  }

  companion object {
    const val TRANSFORMATION: String = "AES/GCM/NoPadding"
    const val IV_BYTES: Int = 12
    const val TAG_BITS: Int = 128
  }
}

/**
 * The Android stand-in for the Keychain behind `SecureStore.default`. Each
 * value is encrypted with an AES key that lives in the Android Keystore and
 * never leaves it; the ciphertext sits in a private SharedPreferences file.
 *
 * Like the Swift Keychain item, values stay on this device: the file is
 * excluded from backup and device transfer (see `res/xml`), because the key
 * cannot move with it. A value the key can no longer open (a restored file,
 * a cleared keystore) reads as missing and is removed, so the app signs in
 * again instead of crashing.
 */
class KeystoreSecureStore(
  private val preferences: SharedPreferences,
  private val cipher: SecretCipher,
) : SecureStore {
  override fun string(key: String): String? {
    val stored = preferences.getString(key, null) ?: return null
    return try {
      String(cipher.decrypt(Base64.getDecoder().decode(stored)), Charsets.UTF_8)
    } catch (_: GeneralSecurityException) {
      preferences.edit().remove(key).apply()
      null
    } catch (_: IllegalArgumentException) {
      // not base64: a damaged file.
      preferences.edit().remove(key).apply()
      null
    }
  }

  override fun setString(value: String?, key: String) {
    if (value == null) {
      preferences.edit().remove(key).apply()
      return
    }
    val sealed = Base64.getEncoder().encodeToString(cipher.encrypt(value.toByteArray(Charsets.UTF_8)))
    // commit, not apply: a session must be on disk before the app reports sign in.
    preferences.edit().putString(key, sealed).commit()
  }

  companion object {
    /** The private preferences file that holds the ciphertext. Excluded from backup. */
    const val FILE_NAME: String = "navigator_secure"

    /** The Android Keystore alias of the AES key. */
    const val KEY_ALIAS: String = "app.navigator.secure-store"

    /** The store the app installs as `SecureStore.default`. */
    fun create(context: Context): KeystoreSecureStore =
      KeystoreSecureStore(
        preferences = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE),
        cipher = AesGcmCipher(::keystoreKey),
      )

    private val lock = Any()

    /** Loads the keystore key, creating it on first use. */
    private fun keystoreKey(): SecretKey = synchronized(lock) {
      val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
      val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
      generator.init(
        KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
          .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
          .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
          .setKeySize(256)
          // readable after first unlock, like the swift item, so background work can use it.
          .setUserAuthenticationRequired(false)
          .build(),
      )
      generator.generateKey()
    }

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
  }
}
