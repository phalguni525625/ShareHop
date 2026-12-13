package app.sharehop.data.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import app.sharehop.R

object Notifications {
    const val CHANNEL = "transfers"
    const val ID = 4201

    fun createChannels(ctx: Context) {
        val ch = NotificationChannel(CHANNEL, ctx.getString(R.string.channel_transfers), NotificationManager.IMPORTANCE_LOW)
            .apply { description = ctx.getString(R.string.channel_transfers_desc); setShowBadge(false) }
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    /** [percent] < 0 shows an indeterminate bar. Text never includes file names from private shares beyond the job title. */
    fun build(ctx: Context, title: String, text: String, percent: Int): Notification =
        NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title).setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setProgress(100, percent.coerceAtLeast(0), percent < 0)
            .build()
}
