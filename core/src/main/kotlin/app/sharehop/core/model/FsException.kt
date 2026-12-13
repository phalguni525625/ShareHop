package app.sharehop.core.model

import java.io.IOException

/**
 * Typed errors shared by all file systems. Messages must never contain credentials.
 * The UI maps subclasses to localized, human-readable explanations.
 */
sealed class FsException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Whether retrying the same operation later may succeed. */
    open val retryable: Boolean get() = false

    class NotFound(what: String, cause: Throwable? = null) : FsException("Not found: $what", cause)
    class AccessDenied(what: String, cause: Throwable? = null) : FsException("Access denied: $what", cause)
    class AlreadyExists(what: String, cause: Throwable? = null) : FsException("Already exists: $what", cause)
    class NoSpace(what: String = "", cause: Throwable? = null) : FsException("Not enough free space $what".trim(), cause)
    class ReadOnly(what: String = "", cause: Throwable? = null) : FsException("Read-only location $what".trim(), cause)
    class AuthFailed(detail: String = "", cause: Throwable? = null) : FsException("Authentication failed $detail".trim(), cause)
    class HostUnreachable(host: String, cause: Throwable? = null) : FsException("Cannot reach host $host", cause)
    class BadShare(share: String, cause: Throwable? = null) : FsException("Share not found: $share", cause)
    class InvalidName(name: String) : FsException("Invalid name: $name")
    class Unsupported(what: String) : FsException("Unsupported: $what")
    class Incomplete(expected: Long, actual: Long) : FsException("Incomplete transfer: expected $expected bytes, got $actual") {
        override val retryable get() = true
    }
    class Verification(detail: String) : FsException("Verification failed: $detail") {
        override val retryable get() = true
    }
    /** A replace failed midway and could not be rolled back. Both files are preserved; nothing was deleted. */
    class ReplaceIncomplete(backupName: String, tempName: String) :
        FsException("Replacing the file failed midway. Your original is kept as “$backupName” and the new data as “$tempName” in the same folder.")
    class Disconnected(cause: Throwable? = null) : FsException("Connection lost", cause) {
        override val retryable get() = true
    }
    class Io(detail: String, cause: Throwable? = null) : FsException("I/O error: $detail", cause) {
        override val retryable get() = true
    }
}

/** Maps any throwable to an [FsException]. Cancellation must be handled by the caller first. */
fun Throwable.toFsException(): FsException = when (this) {
    is FsException -> this
    is java.io.FileNotFoundException -> FsException.NotFound(message ?: "file", this)
    is java.net.UnknownHostException -> FsException.HostUnreachable(message ?: "host", this)
    is java.nio.file.InvalidPathException -> FsException.InvalidName(input ?: "path")
    is java.nio.file.NoSuchFileException -> FsException.NotFound(file ?: "file", this)
    is java.nio.file.FileAlreadyExistsException -> FsException.AlreadyExists(file ?: "file", this)
    is java.nio.file.AccessDeniedException -> FsException.AccessDenied(file ?: "file", this)
    is IOException ->
        if (message?.contains("No space left", ignoreCase = true) == true) FsException.NoSpace(cause = this)
        else FsException.Io(javaClass.simpleName, this)
    is SecurityException -> FsException.AccessDenied(message ?: "permission", this)
    else -> FsException.Io(javaClass.simpleName, this)
}
