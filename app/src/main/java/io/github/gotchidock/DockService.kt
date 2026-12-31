package io.github.gotchidock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import io.github.gotchidock.link.Transport
import io.github.gotchidock.widget.WidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Keeps [Dock] alive while the user wants the link. Started from the app, stopped from the notification. */
class DockService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var types = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            dock.store.settings { it.copy(enabled = false) }
            stopSelf()
            return START_NOT_STICKY
        }
        val first = types == 0
        if (!foreground(getString(R.string.link_waiting))) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (first) {
            dock.start()
            scope.launch {
                combine(dock.live, dock.store.saved) { live, saved -> headline(live, saved) }
                    .distinctUntilChanged()
                    .collect { getSystemService(NotificationManager::class.java).notify(ID, notification(it)) }
            }
            scope.launch { WidgetUpdater(applicationContext, dock).run() }
        }
        return START_NOT_STICKY
    }

    /** Called again when the location permission arrives: the type must match what the service does. */
    private fun foreground(text: String): Boolean {
        var wanted = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (dock.gps.allowed) wanted = wanted or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (types == wanted) return true
        return try {
            startForeground(ID, notification(text), wanted)
            types = wanted
            true
        } catch (_: IllegalStateException) {
            types != 0
        } catch (_: SecurityException) {
            types != 0
        }
    }

    private fun headline(live: Live, saved: Saved): String {
        val pi = live.pis[saved.device?.id] ?: return getString(
            if (live.boot?.active == true) R.string.link_starting else R.string.link_waiting,
        )
        return getString(
            when (pi.transport) {
                Transport.USB -> R.string.link_usb
                Transport.BLUETOOTH -> R.string.link_bluetooth
                Transport.NETWORK -> R.string.link_network
            },
        )
    }

    private fun notification(text: String): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, DockService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_face)
            .setContentTitle(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        dock.stop()
        WidgetUpdater.stopped(applicationContext, dock)
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "link"
        private const val STOP = "stop"

        fun start(context: Context) {
            context.dock.store.settings { it.copy(enabled = true) }
            try {
                context.startForegroundService(Intent(context, DockService::class.java))
            } catch (_: IllegalStateException) {
                // Not in the foreground any more. The app starts it again when it is opened.
            }
        }

        fun stop(context: Context) {
            context.dock.store.settings { it.copy(enabled = false) }
            context.stopService(Intent(context, DockService::class.java))
        }
    }
}
