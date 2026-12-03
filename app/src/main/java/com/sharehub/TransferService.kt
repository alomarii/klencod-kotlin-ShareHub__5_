package com.sharehub

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/** Foreground service: keeps the group alive in the background and shows live progress with a cancel action. */
class TransferService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            getSystemService(NotificationManager::class.java).notify(1, build())
            h.postDelayed(this, 800)
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    private fun build(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val cancel = PendingIntent.getService(this, 1, Intent(this, TransferService::class.java).setAction("cancel"), PendingIntent.FLAG_IMMUTABLE)
        val active = Hub.transfers.values.filter { !it.finished && !it.failed }
        val b = Notification.Builder(this, "hub")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("ShareHub").setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
        if (active.isEmpty() && Hub.queued == 0) {
            b.setContentText(
                if (Hub.quick) "اتصال سريع نشط"
                else if (Hub.groupName.isEmpty()) "جارٍ البحث عن مجموعات…" else "المجموعة «${Hub.groupName}» نشطة"
            )
        } else {
            val total = active.sumOf { it.total }; val done = active.sumOf { it.done }
            val pct = if (total > 0) (done * 100 / total).toInt() else 0
            b.setContentText("${active.size} جارٍ • $pct% • ${fmt(active.sumOf { it.speed })}/ث" + if (Hub.queued > 0) " • ${Hub.queued} في الانتظار" else "")
                .setProgress(100, pct, false)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "إلغاء الكل", cancel)
        }
        return b.build()
    }

    override fun onStartCommand(i: Intent?, f: Int, s: Int): Int {
        if (i?.action == "cancel") { Hub.cancelAll(); return START_NOT_STICKY }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("hub", "ShareHub", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        h.removeCallbacks(tick); h.postDelayed(tick, 800)
        return START_NOT_STICKY
    }

    override fun onDestroy() { h.removeCallbacks(tick); super.onDestroy() }
}
