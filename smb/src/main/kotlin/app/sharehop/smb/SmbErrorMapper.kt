package app.sharehop.smb

import app.sharehop.core.model.FsException
import com.hierynomus.mssmb.SMB1NotSupportedException
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.paths.PathResolveException
import com.hierynomus.smbj.session.SMB2GuestSigningRequiredException
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Maps SMB/NT status codes and transport errors to [FsException]. Status codes are compared numerically on purpose. */
object SmbErrorMapper {
    const val STATUS_SHARING_VIOLATION = 0xC0000043L
    const val STATUS_ACCESS_DENIED = 0xC0000022L
    const val STATUS_OBJECT_NAME_NOT_FOUND = 0xC0000034L
    const val STATUS_OBJECT_NAME_COLLISION = 0xC0000035L
    const val STATUS_OBJECT_PATH_NOT_FOUND = 0xC000003AL
    const val STATUS_NO_SUCH_FILE = 0xC000000FL
    const val STATUS_LOGON_FAILURE = 0xC000006DL
    const val STATUS_ACCOUNT_RESTRICTION = 0xC000006EL
    const val STATUS_PASSWORD_EXPIRED = 0xC0000071L
    const val STATUS_ACCOUNT_DISABLED = 0xC0000072L
    const val STATUS_DISK_FULL = 0xC000007FL
    const val STATUS_MEDIA_WRITE_PROTECTED = 0xC00000A2L
    const val STATUS_BAD_NETWORK_NAME = 0xC00000CCL
    const val STATUS_ACCOUNT_LOCKED_OUT = 0xC0000234L
    const val STATUS_NETWORK_NAME_DELETED = 0xC00000C9L
    const val STATUS_CONNECTION_DISCONNECTED = 0xC000020CL
    const val STATUS_USER_SESSION_DELETED = 0xC0000203L
    const val STATUS_NOT_A_DIRECTORY = 0xC0000103L
    const val STATUS_DIRECTORY_NOT_EMPTY = 0xC0000101L

    fun mapStatus(code: Long, what: String): FsException = when (code and 0xFFFFFFFFL) {
        STATUS_OBJECT_NAME_NOT_FOUND, STATUS_OBJECT_PATH_NOT_FOUND, STATUS_NO_SUCH_FILE -> FsException.NotFound(what)
        STATUS_OBJECT_NAME_COLLISION -> FsException.AlreadyExists(what)
        STATUS_ACCESS_DENIED -> FsException.AccessDenied(what)
        STATUS_SHARING_VIOLATION -> FsException.Io("file is in use by another process")
        STATUS_LOGON_FAILURE, STATUS_ACCOUNT_RESTRICTION, STATUS_PASSWORD_EXPIRED, STATUS_ACCOUNT_DISABLED, STATUS_ACCOUNT_LOCKED_OUT -> FsException.AuthFailed()
        STATUS_DISK_FULL -> FsException.NoSpace()
        STATUS_MEDIA_WRITE_PROTECTED -> FsException.ReadOnly()
        STATUS_BAD_NETWORK_NAME -> FsException.BadShare(what)
        STATUS_NETWORK_NAME_DELETED, STATUS_CONNECTION_DISCONNECTED, STATUS_USER_SESSION_DELETED -> FsException.Disconnected()
        else -> FsException.Io("server returned status 0x" + java.lang.Long.toHexString(code and 0xFFFFFFFFL))
    }

    private fun causes(t: Throwable): Sequence<Throwable> = generateSequence(t) { it.cause?.takeIf { c -> c !== it } }.take(8)

    /** Transport-level mapping (no SMB types besides what is checked via the cause chain). */
    fun mapTransport(t: Throwable, host: String): FsException {
        if (t is CancellationException) throw t
        if (t is FsException) return t
        causes(t).filterIsInstance<UnknownHostException>().firstOrNull()?.let { return FsException.HostUnreachable(host, it) }
        return when {
            causes(t).any { it is NoRouteToHostException || it is ConnectException || it is SocketTimeoutException || it is java.util.concurrent.TimeoutException } -> FsException.Disconnected(t)
            t is IOException -> FsException.Disconnected(t)       // includes SMBJ's TransportException
            else -> FsException.Io(t.javaClass.simpleName, t)
        }
    }

    /**
     * Full mapping used by SmbFileSystem. Never swallows coroutine cancellation: a [CancellationException]
     * is rethrown so callers' cancellation semantics are preserved.
     */
    fun map(t: Throwable, host: String, what: String): FsException {
        if (t is CancellationException) throw t
        return when (t) {
            is FsException -> t
            is SMBApiException -> mapStatus(t.statusCode, what)
            is SMB2GuestSigningRequiredException -> FsException.AuthFailed("(this server does not allow guest access; enter a user name)", t)
            is SMB1NotSupportedException -> FsException.Unsupported("this server only offers SMB1, which is not supported; enable SMB2/3 on the server")
            is PathResolveException -> FsException.Unsupported("DFS referrals are not supported")
            is SMBRuntimeException ->
                if (t.message?.contains("Authentication failed", ignoreCase = true) == true) FsException.AuthFailed(cause = t)
                else causes(t).drop(1).firstOrNull()?.let { mapTransport(it, host) } ?: FsException.Io(t.javaClass.simpleName, t)
            else -> mapTransport(t, host)
        }
    }

    fun isConnectionProblem(e: FsException) = e is FsException.Disconnected
}
