package com.lifetrace

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import org.json.JSONObject

/**
 * Foreground service that samples + uploads telemetry every SAMPLE_MS.
 * Uses a background HandlerThread; no coroutine deps.
 */
class SamplerService : Service() {

    private val channelId = "lifetrace_sampler"
    private val alertChannelId = "lifetrace_alerts"
    private val sampleMs = 15 * 60 * 1000L  // 15 minutes
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private val btReceiver = BtReceiver()
    @Volatile private var lastStatus = "starting..."
    private var alertIdCounter = 100

    private val sampleTask = object : Runnable {
        override fun run() {
            try {
                lastStatus = Net.collectAndUpload(applicationContext)
            } catch (e: Exception) {
                lastStatus = "upload error: ${e.message}"
            }
            checkPushNotifications()
            updateNotification()
            handler.postDelayed(this, sampleMs)
        }
    }

    private fun checkPushNotifications() {
        if (!Config.isConfigured()) return
        try {
            val items = Net.fetchPushNotifications()
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val id = item.getInt("id")
                val title = item.optString("title", "Pi")
                val body = item.optString("body", "")
                val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    Notification.Builder(this, alertChannelId) else Notification.Builder(this)
                val n = b.setContentTitle(title)
                    .setContentText(body)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setAutoCancel(true)
                    .build()
                nm.notify(alertIdCounter++, n)
                Net.ackPushNotification(id)
            }
        } catch (e: Exception) { /* no network, skip */ }
    }

    override fun onCreate() {
        super.onCreate()
        Config.init(applicationContext)
        createChannel()
        startForeground(1, buildNotification(lastStatus))
        thread = HandlerThread("sampler")
        thread.start()
        handler = Handler(thread.looper)
        handler.post(sampleTask)  // first sample immediately
        // live bluetooth connect/disconnect events (car = driving, etc.)
        val f = android.content.IntentFilter().apply {
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        registerReceiver(btReceiver, f)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        try { unregisterReceiver(btReceiver) } catch (e: Exception) {}
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val bg = NotificationChannel(channelId, "LifeTrace", NotificationManager.IMPORTANCE_LOW)
            bg.description = "Background life-tracking"
            nm.createNotificationChannel(bg)
            val alerts = NotificationChannel(alertChannelId, "Pi Alerts", NotificationManager.IMPORTANCE_DEFAULT)
            alerts.description = "Nudges and alerts from Pi"
            nm.createNotificationChannel(alerts)
        }
    }

    private fun buildNotification(text: String): Notification {
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            Notification.Builder(this, channelId) else Notification.Builder(this)
        return b.setContentTitle("LifeTrace running")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(1, buildNotification(lastStatus))
    }

    companion object {
        fun start(ctx: Context) {
            val i = Intent(ctx, SamplerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
            else ctx.startService(i)
        }
    }
}
