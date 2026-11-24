package com.moneymanager.app.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.moneymanager.app.MainActivity
import com.moneymanager.app.R
import com.moneymanager.app.domain.rules.TriggeredRuleAlert
import java.util.concurrent.atomic.AtomicInteger

object RuleNotificationManager {

    const val CHANNEL_ID = "rule_alerts_channel"
    private const val NOTIFICATION_ID_BASE = 2000
    private val nextNotificationOffset = AtomicInteger(0)

    fun ensureChannelCreated(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Rule Alerts",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifications when account or transaction rules are triggered"
            }
            manager.createNotificationChannel(channel)
        }
    }

    fun showRuleAlert(context: Context, alert: TriggeredRuleAlert) {
        val appContext = context.applicationContext
        ensureChannelCreated(appContext)

        if (!QuickAddNotificationManager.hasNotificationPermission(appContext)) {
            return
        }

        val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val notificationId = NOTIFICATION_ID_BASE + (nextNotificationOffset.getAndIncrement() and 0x3FF)
        val contentPendingIntent = PendingIntent.getActivity(
            appContext,
            notificationId,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_wallet)
            .setContentTitle(alert.title)
            .setContentText(alert.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.message))
            .setContentIntent(contentPendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        try {
            NotificationManagerCompat.from(appContext).notify(notificationId, notification)
        } catch (_: SecurityException) {
            // Ignored if notification permission was revoked at runtime
        }
    }
}
