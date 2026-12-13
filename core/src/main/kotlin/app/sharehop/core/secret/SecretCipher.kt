package app.sharehop.core.secret

/** Encrypts small secrets (passwords) for storage. The Android implementation is backed by the Keystore. */
interface SecretCipher {
    fun encrypt(plain: String): String
    fun decrypt(blob: String): String
}
