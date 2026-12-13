package app.sharehop.core.fs

import java.security.SecureRandom

/**
 * Naming of temporary files created while writing. The suffix is deliberately distinctive so that a
 * user's own file (e.g. "report.pdf.part") is never mistaken for, truncated or deleted as one of ours.
 */
object PartFiles {
    const val SUFFIX = ".sharehop-part"

    /** Deterministic temporary name; used where resuming needs to find the partial file again. */
    fun tempName(name: String) = name + SUFFIX

    /** Unique temporary name for providers that rename documents (no resume). */
    fun uniqueTempName(name: String, nonce: String = nonce()) = "$name$SUFFIX-$nonce"

    fun backupName(name: String, nonce: String = nonce()) = "$name.sharehop-old-$nonce"

    /** True for any temporary name this app may have created for [name]. */
    fun isTempFor(name: String, candidate: String) = candidate.startsWith(name + SUFFIX)

    fun nonce(): String {
        val b = ByteArray(4).also { SecureRandom().nextBytes(it) }
        return b.joinToString("") { "%02x".format(it) }
    }
}
