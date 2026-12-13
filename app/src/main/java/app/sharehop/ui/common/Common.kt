package app.sharehop.ui.common

import android.text.format.DateUtils
import android.text.format.Formatter
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.sharehop.core.model.FsEntry
import app.sharehop.core.model.FsException

fun formatSize(ctx: Context, bytes: Long): String = if (bytes < 0) "—" else Formatter.formatShortFileSize(ctx, bytes)
fun formatDate(ms: Long): String = if (ms <= 0) "" else DateUtils.formatDateTime(null, ms, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME).toString()

fun iconFor(e: FsEntry): ImageVector = when {
    e.isDirectory -> Icons.Default.Folder
    else -> when (e.name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg", "png", "gif", "webp", "heic", "bmp" -> Icons.Default.Image
        "mp4", "mkv", "avi", "mov", "webm", "3gp" -> Icons.Default.Movie
        "mp3", "flac", "wav", "ogg", "m4a", "aac" -> Icons.Default.MusicNote
        "pdf" -> Icons.Default.PictureAsPdf
        "zip", "rar", "7z", "tar", "gz" -> Icons.Default.FolderZip
        "apk" -> Icons.Default.Android
        "txt", "md", "log", "csv", "json", "xml" -> Icons.Default.Description
        else -> Icons.Default.InsertDriveFile
    }
}

/** Human-readable, actionable explanation for an error. Never includes credentials. */
fun explain(t: Throwable): String = when (t) {
    is FsException.AuthFailed -> "Sign-in was rejected. Check the user name, password and domain. (Only NTLM and guest are supported.)"
    is FsException.HostUnreachable -> "The server could not be found. Check the address and that you are on the same network."
    is FsException.BadShare -> "The server does not have a share with that name."
    is FsException.Disconnected -> "The connection was lost or timed out. Make sure the server is on, Wi-Fi is connected and SMB (port 445) is not blocked."
    is FsException.AccessDenied -> "You do not have permission for this location."
    is FsException.ReadOnly -> "This location is read-only."
    is FsException.NoSpace -> "There is not enough free space at the destination."
    is FsException.NotFound -> "The item no longer exists."
    is FsException.AlreadyExists -> "An item with that name already exists."
    is FsException.InvalidName -> "That name is not allowed."
    is FsException.Unsupported -> t.message ?: "Not supported here."
    is FsException -> t.message ?: "Something went wrong."
    else -> "Something went wrong (${t.javaClass.simpleName})."
}

@Composable
fun EmptyState(icon: ImageVector, title: String, hint: String? = null, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (hint != null) Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null) { Spacer(Modifier.height(16.dp)); action() }
    }
}

@Composable
fun SectionTitle(text: String) = Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
