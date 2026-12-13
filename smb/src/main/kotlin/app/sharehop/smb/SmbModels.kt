package app.sharehop.smb

/** Connection settings for one SMB share. Passwords are kept out of toString() so they never reach logs. */
data class SmbServerConfig(
    val host: String,
    val share: String,
    val port: Int = 445,
    val domain: String? = null,
    val username: String = "",
    val requireEncryption: Boolean = false,
    val connectTimeoutSeconds: Long = 30,
) {
    val isGuest: Boolean get() = username.isBlank()
}

class SmbCredentials(val password: CharArray = CharArray(0)) {
    override fun toString() = "SmbCredentials(***)"
}

/** Used by the UI to explain what this release cannot do instead of failing silently. */
object SmbLimitations {
    const val AUTH = "Supported: NTLM (username/password, optional domain) and guest. Kerberos and SMB1 are not supported."
    const val SHARE_LISTING = "Listing the shares of a server needs the DCE/RPC add-on, which is not integrated yet. Enter the share name."
}
