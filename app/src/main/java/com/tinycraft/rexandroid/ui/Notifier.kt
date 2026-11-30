package com.tinycraft.rexandroid.ui

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.tinycraft.rexandroid.MainActivity
import com.tinycraft.rexandroid.R
import com.tinycraft.rexandroid.model.HostNotice
import com.tinycraft.rexandroid.model.RexHost

/** Shows notifications that programs in terminals ask for (OSC 9 / OSC 777). */
object Notifier {
    private const val CHANNEL = "terminal"
    private var nextId = 1

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Terminal notifications", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    fun show(ctx: Context, host: RexHost, n: HostNotice.Notification) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            android.os.Build.VERSION.SDK_INT >= 33
        ) return
        ensureChannel(ctx)
        val intent = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val title = n.title.ifEmpty { host.meta.value[n.blockId]?.displayTitle(true)?.ifEmpty { null } ?: host.config.label }
        val notification = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_terminal)
            .setContentTitle(title)
            .setContentText(n.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(n.body))
            .setContentIntent(intent)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(nextId++, notification)
        } catch (_: SecurityException) {
        }
    }
}
