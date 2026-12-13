package app.sharehop.smb

import com.hierynomus.security.Cipher
import com.hierynomus.security.bc.BCSecurityProvider
import javax.crypto.spec.GCMParameterSpec

/**
 * Exercises every algorithm SMBJ asks its security provider for (names taken from the SMBJ 0.13.0 source),
 * so an incompatible BouncyCastle on a device is reported clearly instead of failing mid-login.
 * Run it on a real Android device (see app instrumented test) and on the JVM (unit test).
 * Catches Throwable on purpose: a missing class is a LinkageError, which is exactly what this must report.
 */
object SmbCryptoProbe {
    data class Check(val name: String, val ok: Boolean, val error: String? = null)

    fun run(): List<Check> {
        val p = BCSecurityProvider()
        val key16 = ByteArray(16) { it.toByte() }
        val buf = ByteArray(64)
        fun check(name: String, f: () -> Unit): Check =
            try { f(); Check(name, true) } catch (t: Throwable) { Check(name, false, t.javaClass.simpleName + ": " + (t.message ?: "")) }
        return listOf(
            check("digest MD4 (NTLM)") { p.getDigest("MD4").apply { update(byteArrayOf(1, 2, 3)) }.digest() },
            check("digest MD5 (NTLM)") { p.getDigest("MD5").apply { update(byteArrayOf(1, 2, 3)) }.digest() },
            check("digest SHA-512 (SMB 3.1.1 pre-auth)") { p.getDigest("SHA-512").apply { update(byteArrayOf(1, 2, 3)) }.digest() },
            check("mac HMACT64 (NTLMv2)") { p.getMac("HMACT64").apply { init(key16); update(byteArrayOf(1)) }.doFinal() },
            check("mac HmacSHA256 (SMB 2.x/3.0 signing)") { p.getMac("HmacSHA256").apply { init(key16); update(byteArrayOf(1)) }.doFinal() },
            check("mac AESCMAC (SMB 3 signing)") { p.getMac("AESCMAC").apply { init(key16); update(byteArrayOf(1)) }.doFinal() },
            check("cipher RC4 (NTLM)") { p.getCipher("RC4").apply { init(Cipher.CryptMode.ENCRYPT, key16); update(buf, 0, 16, ByteArray(64), 0) } },
            check("cipher DES/ECB (NTLM)") { p.getCipher("DES/ECB/NoPadding").apply { init(Cipher.CryptMode.ENCRYPT, byteArrayOf(0x13, 0x34, 0x57, 0x79, 0x9B.toByte(), 0xBC.toByte(), 0xDF.toByte(), 0xF1.toByte())); update(buf, 0, 8, ByteArray(64), 0) } },
            check("kdf KDF/Counter/HMACSHA256 (SMB 3 keys)") { p.getDerivationFunction("KDF/Counter/HMACSHA256") },
            check("aead AES/GCM (SMB 3.1.1 encryption)") {
                p.getAEADBlockCipher("AES/GCM/NoPadding").apply { init(Cipher.CryptMode.ENCRYPT, key16, GCMParameterSpec(128, ByteArray(12))); doFinal(buf, 0, 16) }
            },
            check("aead AES/CCM (SMB 3.0 encryption)") {
                p.getAEADBlockCipher("AES/CCM/NoPadding").apply { init(Cipher.CryptMode.ENCRYPT, key16, GCMParameterSpec(128, ByteArray(11))); doFinal(buf, 0, 16) }
            },
        )
    }
}
