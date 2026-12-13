package app.sharehop.data.servers

import app.sharehop.core.secret.SecretCipher
import app.sharehop.data.db.ServerDao
import app.sharehop.data.db.ServerEntity
import app.sharehop.smb.SmbCredentials
import app.sharehop.smb.SmbServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class SavedServer(
    val id: Long, val nickname: String, val host: String, val port: Int, val share: String,
    val domain: String?, val username: String, val requireEncryption: Boolean, val hasPassword: Boolean,
) {
    fun toConfig() = SmbServerConfig(host, share, port, domain, username, requireEncryption)
}

/** Form values; [password] is null to keep the stored one when editing. */
data class ServerInput(
    val id: Long = 0, val nickname: String, val host: String, val port: Int = 445, val share: String,
    val domain: String? = null, val username: String = "", val password: String? = null, val requireEncryption: Boolean = false,
)

object ServerValidation {
    /** Returns an error message or null. Host may be a name or IPv4/IPv6 literal; no scheme, no path. */
    fun validate(i: ServerInput): String? = when {
        i.host.isBlank() -> "Enter a host name or IP address"
        i.host.contains("://") || i.host.contains('/') || i.host.contains('\\') -> "Enter only the host name or IP address (no smb:// or path)"
        i.host.any { it.isWhitespace() } -> "The host must not contain spaces"
        i.port !in 1..65535 -> "Port must be between 1 and 65535"
        i.share.isBlank() -> "Enter the share name (e.g. Public)"
        i.share.contains('/') || i.share.contains('\\') -> "Enter only the share name; browse folders after connecting"
        else -> null
    }
}

@Singleton
class ServerRepository @Inject constructor(private val dao: ServerDao, private val cipher: SecretCipher) {
    fun observe(): Flow<List<SavedServer>> = kotlinx.coroutines.flow.flow {
        dao.observeAll().collect { l -> emit(l.map { it.toSaved() }) }
    }

    suspend fun get(id: Long): SavedServer? = dao.get(id)?.toSaved()

    suspend fun save(i: ServerInput): Long {
        val existing = if (i.id != 0L) dao.get(i.id) else null
        val blob = when {
            i.password == null -> existing?.passwordBlob
            i.password.isEmpty() -> null
            else -> withContext(Dispatchers.IO) { cipher.encrypt(i.password) }   // Keystore calls can block; keep them off the main thread
        }
        return dao.upsert(
            ServerEntity(
                id = i.id, nickname = i.nickname.ifBlank { i.host }, host = i.host.trim(), port = i.port, share = i.share.trim().trim('/'),
                domain = i.domain?.ifBlank { null }, username = i.username.trim(), passwordBlob = blob,
                requireEncryption = i.requireEncryption, createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            ),
        )
    }

    suspend fun delete(id: Long) = dao.delete(id)

    /** Decrypts on demand; the password is never kept in memory longer than the connection object needs it. */
    suspend fun credentials(id: Long): SmbCredentials = withContext(Dispatchers.IO) {
        SmbCredentials(dao.get(id)?.passwordBlob?.let { cipher.decrypt(it) }?.toCharArray() ?: CharArray(0))
    }

    private fun ServerEntity.toSaved() = SavedServer(id, nickname, host, port, share, domain, username, requireEncryption, passwordBlob != null)
}
