package ai.andmore.control

import ai.andmore.MainActivity
import ai.andmore.R
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow

internal object ControlNotifications {
    private const val channel = "phone_control"
    private const val notificationId = 4024
    const val runId = "ai.andmore.control.RUN_ID"
    val stop = MutableStateFlow<String?>(null)

    private fun builder(context: Context, title: String, message: String): NotificationCompat.Builder {
        val activity = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_andmore)
            .setContentTitle(title).setContentText(message).setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(context, notificationId, activity,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    fun show(context: Context, id: String, app: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, "手机控制", NotificationManager.IMPORTANCE_LOW))
        if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE)
            throw ControlFailure("notification_access", "请允许 Andmore AI 的手机控制通知，这样可以随时停止操作")
        val intent = Intent(context, PhoneStopReceiver::class.java).putExtra(runId, id)
        val stopIntent = PendingIntent.getBroadcast(context, notificationId, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(notificationId, builder(context, "Andmore AI 正在控制手机", "目标应用：$app")
            .setOngoing(true).addAction(0, "停止操作", stopIntent).build())
    }

    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(notificationId)
    }

    fun complete(context: Context, problem: ControlIssue?) {
        val title = if (problem == null) "手机控制已完成" else "手机控制遇到问题"
        val message = problem?.let { "Error ID ${it.id}" } ?: "点此查看结果"
        context.getSystemService(NotificationManager::class.java).notify(notificationId,
            builder(context, title, message).setAutoCancel(true).build())
    }
}

class PhoneStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(ControlNotifications.runId) ?: return
        ControlNotifications.stop.value = id
    }
}
