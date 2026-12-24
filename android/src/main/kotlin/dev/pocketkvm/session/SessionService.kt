package dev.pocketkvm.session

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.pocketkvm.MainActivity
import dev.pocketkvm.PocketApp
import dev.pocketkvm.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Keeps a call or a transfer alive while another app is in front, and shows that it is running. */
class SessionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watch: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as PocketApp
        if (intent?.action == ACTION_END) {
            app.closeSession()
            stopSelf()
            return START_NOT_STICKY
        }
        val s = app.session.value
        // Whatever became of the reason meanwhile: Android ends an app whose service was started and then didn't show itself
        if (s == null) show(getString(R.string.app_name), "Not connected", types(mic = false, camera = false, transfer = false))
        else show(s.device.title, "Connected", types(mic = s.media.value.micLive, camera = s.settings.value.camera, transfer = s.transfer.value != null))
        running = true
        if (s == null || !wanted) {
            running = false
            stopSelf()
            return START_NOT_STICKY
        }
        watch?.cancel()
        watch = scope.launch {
            combine(s.media, s.settings, s.transfer) { m, st, t ->
                val camera = st.camera && m.features?.camera?.enabled == true
                val text = when {
                    t != null -> "${t.title}: ${t.name}" + if (t.total > 0) " (${t.done * 100 / t.total}%)" else ""
                    m.micLive && camera -> "Microphone and camera are on"
                    m.micLive -> "Microphone is on"
                    camera -> "Camera is on"
                    else -> "Connected"
                }
                text to types(m.micLive, camera, t != null)
            }.distinctUntilChanged().collect { (text, types) -> show(s.device.title, text, types) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun types(mic: Boolean, camera: Boolean, transfer: Boolean): Int {
        fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
        var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        if (Build.VERSION.SDK_INT >= 30) {
            if (mic && has(Manifest.permission.RECORD_AUDIO)) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (camera && has(Manifest.permission.CAMERA)) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        if (transfer) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        return t
    }

    private fun show(title: String, text: String, types: Int) {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Running session", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val end = PendingIntent.getService(this, 1, Intent(this, SessionService::class.java).setAction(ACTION_END), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text)
            .setContentIntent(open).setOngoing(true).setSilent(true)
            .addAction(0, "Disconnect", end)
            .build()
        try {
            ServiceCompat.startForeground(this, 1, n, types)
        } catch (e: Exception) {
            // Android refuses new microphone or camera use from the background; keep what is allowed
            Log.w("SessionService", "Foreground type refused", e)
            runCatching { ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) }
        }
    }

    companion object {
        private const val CHANNEL = "session"
        private const val ACTION_END = "end"

        private var wanted = false
        /** It has shown itself, so it may be stopped. */
        private var running = false

        fun start(context: Context) {
            wanted = true
            runCatching { ContextCompat.startForegroundService(context, Intent(context, SessionService::class.java)) }
                .onFailure { Log.w("SessionService", "Could not start", it) }
        }

        fun stop(context: Context) {
            wanted = false
            // One that is still starting sees by itself that it isn't wanted any more
            if (running) context.stopService(Intent(context, SessionService::class.java))
            running = false
        }
    }
}
