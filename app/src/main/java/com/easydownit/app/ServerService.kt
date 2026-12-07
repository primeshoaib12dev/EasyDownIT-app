package com.easydownit.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import fi.iki.elonen.NanoHTTPD
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Foreground service: app khulte hi engine + local server start karta hai
 * aur app background mein jaane par bhi downloads chalte rehte hain.
 */
class ServerService : Service() {

    companion object {
        const val ACTION_STOP = "com.easydownit.app.STOP"
        private const val CHANNEL = "easydownit_engine"
        private const val NOTIF_ID = 7

        /** idle | starting | ready | error */
        @Volatile var state: String = "idle"
        @Volatile var error: String? = null
        @Volatile var port: Int = 0
        @Volatile private var server: LocalServer? = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEverything()
            return START_NOT_STICKY
        }
        goForeground()
        if (state == "idle" || state == "error") boot()
        return START_STICKY
    }

    private fun boot() {
        state = "starting"
        error = null
        thread(name = "engine-boot") {
            try {
                Engine.init(applicationContext)
                startHttp()
                state = "ready"
                autoUpdate()
            } catch (t: Throwable) {
                t.printStackTrace()
                error = Engine.cleanErr(t)
                state = "error"
            }
        }
    }

    private fun startHttp() {
        server?.stop()
        var lastErr: IOException? = null
        for (p in 38765..38780) {
            try {
                val s = LocalServer(p, assets)
                s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                server = s
                port = p
                return
            } catch (e: IOException) {
                lastErr = e
            }
        }
        throw lastErr ?: IOException("Local server start nahi hua.")
    }

    /** Roz ek baar yt-dlp ko latest karta hai (site badalne par purana version toot jata hai). */
    private fun autoUpdate() {
        val prefs = getSharedPreferences("easydownit", Context.MODE_PRIVATE)
        val last = prefs.getLong("last_update", 0L)
        if (System.currentTimeMillis() - last < 24 * 60 * 60 * 1000L) return
        thread(name = "ytdlp-update") {
            val r = Engine.updateYtdlp()
            if (r.contains("✔")) prefs.edit().putLong("last_update", System.currentTimeMillis()).apply()
        }
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "EasyDownIt engine", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ServerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_dl)
            .setContentTitle("EasyDownIt chal raha hai")
            .setContentText("Downloads background mein chalte rahenge")
            .setContentIntent(open)
            .addAction(0, "STOP", stop)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun stopEverything() {
        server?.stop()
        server = null
        state = "idle"
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}
