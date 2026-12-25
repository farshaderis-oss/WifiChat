package com.wifichat.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.wifichat.MainActivity
import com.wifichat.R
import com.wifichat.WIFIChatApp
import com.wifichat.network.LocalChatServer
import com.wifichat.network.PortMappingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground Service keeping the embedded Ktor server alive in the background
 * with a WakeLock, WifiLock, persistent notification, and automatic UPnP/NAT-PMP lease renewal.
 */
class ChatServerService : Service() {

    companion object {
        const val ACTION_START = "com.wifichat.action.START_SERVER"
        const val ACTION_STOP = "com.wifichat.action.STOP_SERVER"
        const val ACTION_RESTART = "com.wifichat.action.RESTART_SERVER"
        private const val CHANNEL_ID = "wifichat_server_channel"
        private const val NOTIFICATION_ID = 1001
        private const val LEASE_RENEWAL_INTERVAL_MS = 45L * 60L * 1000L // 45 minutes

        fun start(context: Context) {
            val intent = Intent(context, ChatServerService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, ChatServerService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
        }

        fun restart(context: Context) {
            val intent = Intent(context, ChatServerService::class.java).apply { action = ACTION_RESTART }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var server: LocalChatServer
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var leaseRenewalJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as WIFIChatApp
        server = LocalChatServer(applicationContext, app.repository)
        createNotificationChannel()
        acquireLocks()

        serviceScope.launch {
            app.repository.serverState.collectLatest { state ->
                val text = if (state.isRunning) {
                    val wanHint = if (state.portMappingActive) " • ${state.portMappingProtocol}" else ""
                    "${state.serverUrl}$wanHint • ${state.connectedClients} connected"
                } else {
                    "Server stopped"
                }
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(text))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as WIFIChatApp
        when (intent?.action) {
            ACTION_STOP -> {
                leaseRenewalJob?.cancel()
                serviceScope.launch {
                    PortMappingManager.removePortMapping()
                    server.stop()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                startForeground(NOTIFICATION_ID, buildNotification("Restarting WIFIChat server..."))
                leaseRenewalJob?.cancel()
                serviceScope.launch {
                    PortMappingManager.removePortMapping()
                    server.stop()
                    val port = app.repository.prefs.getPort()
                    server.start(port)
                    app.repository.discoverAndConfigureInternet()
                    startLeaseRenewal(app)
                }
            }
            else -> {
                startForeground(NOTIFICATION_ID, buildNotification("Starting WIFIChat server..."))
                serviceScope.launch {
                    val port = app.repository.prefs.getPort()
                    server.start(port)
                    app.repository.discoverAndConfigureInternet()
                    startLeaseRenewal(app)
                }
            }
        }
        return START_STICKY
    }

    private fun startLeaseRenewal(app: WIFIChatApp) {
        leaseRenewalJob?.cancel()
        leaseRenewalJob = serviceScope.launch {
            while (isActive) {
                delay(LEASE_RENEWAL_INTERVAL_MS)
                if (app.repository.prefs.isUpnpEnabled() && app.repository.serverState.value.isRunning) {
                    app.repository.discoverAndConfigureInternet()
                }
            }
        }
    }

    override fun onDestroy() {
        leaseRenewalJob?.cancel()
        runCatching {
            kotlinx.coroutines.runBlocking {
                PortMappingManager.removePortMapping()
            }
        }
        server.stop()
        releaseLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WIFIChat::ServerWakeLock").apply {
                setReferenceCounted(false)
                acquire(12 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }

        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "WIFIChat::WifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        try {
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, ChatServerService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("WIFIChat v3 Host Active")
            .setContentText(contentText)
            .setContentIntent(openPending)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }
}
