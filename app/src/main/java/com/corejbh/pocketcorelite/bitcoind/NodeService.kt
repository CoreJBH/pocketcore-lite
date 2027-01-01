package com.corejbh.pocketcorelite.bitcoind

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.corejbh.pocketcorelite.MainActivity
import com.corejbh.pocketcorelite.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the node alive while the app is off screen and
 * surfaces its state in an ongoing notification.
 */
class NodeService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var receiverRegistered = false
    private var connectivityManager: ConnectivityManager? = null

    /** True once [startForeground] has put this service in the foreground. */
    private var foregroundStarted = false

    private val powerReceiver = object : BroadcastReceiver() {
        private var plugged: Boolean? = null

        // The report itself and not Android's "power disconnected": that one comes
        // first, while the last report still says that the phone is at a charger.
        override fun onReceive(context: Context?, intent: Intent?) {
            val now = intent?.let(SystemState::plugged) ?: return
            if (now == plugged) return
            plugged = now
            NodeController.onEnvironmentChanged()
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            NodeController.onEnvironmentChanged()
        }

        override fun onLost(network: Network) {
            NodeController.onEnvironmentChanged()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            // The signature is only the connectivity facts the policy and the
            // label read; a change to signal strength or bandwidth keeps it the
            // same and the controller coalesces the callback (versionCode 19).
            NodeController.onEnvironmentChanged(
                NetworkSignature.of(
                    wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                    cellular = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                    ethernet = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                    vpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                    validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                )
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        NodeController.init(applicationContext)
        createChannel()
        val state = NodeController.state.value
        startForeground(NOTIFICATION_ID, buildNotification(state))
        foregroundStarted = true
        syncWakeLock(state.status)
        registerReceivers()
        observeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        NodeController.init(applicationContext)
        if (intent?.action == ACTION_STOP) {
            // The controller stops the daemon and then stops this service.
            scope.launch { NodeController.stop() }
            return START_NOT_STICKY
        }
        // Every start command re-posts the card through `startForeground`
        // ([updateNotification]), so a service that is already running and a
        // notification that is no longer in the shade are both repaired by the
        // command that asks for the node (versionCode 25).
        updateNotification(NodeController.state.value)
        syncWakeLock(NodeController.state.value.status)
        // Resuming a node that was running stays with the controller: it waits
        // for the stored settings before deciding anything. The check that used
        // to sit here read `shouldRun` from the defaults - a service recreated
        // before the load finished saw false and never started the node - and
        // duplicated what [NodeController.startup] already does (versionCode 20).
        NodeController.resumeAfterRecreate()
        return START_STICKY
    }

    private fun observeState() {
        scope.launch {
            NodeController.state.collect { state ->
                updateNotification(state)
                syncWakeLock(state.status)
            }
        }
    }

    /**
     * The partial wake lock exists to keep the daemon working (syncing, RPC) while
     * the screen is off. A node that is only waiting for Wi-Fi or a charger has
     * nothing to run, so the lock is dropped in every state but STARTING and
     * RUNNING and taken again when the daemon comes back.
     */
    private fun syncWakeLock(status: NodeStatus) {
        when (status) {
            NodeStatus.STARTING, NodeStatus.RUNNING -> acquireWakeLock()
            else -> releaseWakeLock()
        }
    }

    /**
     * Posts the card for [state], whether or not it says something new.
     *
     * versionCode 24 posted only when the card it built differed from the last
     * one, which saved a system call a second while the NODE tab was open. It also
     * meant a card the user removed from the shade could stay gone: One UI lets an
     * ongoing notification be dismissed while the service keeps running, and no
     * later state drew a different card - so nothing was ever posted again, and a
     * running node looked like it had no notification at all (versionCode 25).
     *
     * The first post of this service is `startForeground`, which is what puts the
     * process in the foreground; the ones after it are `notify` (versionCode 29).
     * Every state change re-posting through `startForeground` was a second binding
     * of the notification's foreground record every second, for a card that had
     * only changed a number. `notify` posts the new card - and posts it again when
     * it is missing, which is what brings a dismissed card back. If the card is
     * not in the shade the foreground post is repeated instead, so the guarantee
     * versionCode 25 added is kept.
     */
    private fun updateNotification(state: NodeUiState) {
        val card = buildNotification(state)
        runCatching {
            if (!foregroundStarted || !cardInShade()) {
                startForeground(NOTIFICATION_ID, card)
                foregroundStarted = true
            } else {
                getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, card)
            }
        }.onFailure { error ->
            Log.w(TAG, "The node card could not be posted: ${error.message}")
        }
    }

    /** True when this service's card is currently in the notification shade. */
    private fun cardInShade(): Boolean = runCatching {
        getSystemService(NotificationManager::class.java)
            ?.activeNotifications
            ?.any { it.id == NOTIFICATION_ID } == true
    }.getOrDefault(false)

    private fun buildNotification(state: NodeUiState): Notification {
        val content = NotificationCard.of(state, NodeController.archive.value)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            // One icon only: the small icon on the left. A large icon would be
            // drawn a second time on the right of the card (One UI), which the
            // node apps this follows do not show.
            .setSmallIcon(R.drawable.ic_stat_node)
            .setSubText(content.subText)
            .setContentTitle(content.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.expanded))
            // A colorized card keeps the app's blue identity in the shade: the
            // system paints the whole card with this color instead of a generic
            // white surface, and switches to light text on top of it.
            .setColorized(true)
            .setColor(content.color)
            .setOngoing(true)
            // The card is re-posted on every state change; the timestamp in the
            // header is the refresh it reports, and the line below keeps those
            // re-posts silent instead of alerting every second.
            .setOnlyAlertOnce(true)
            .setShowWhen(true)
            .setWhen(state.lastUpdated.takeIf { it > 0L } ?: System.currentTimeMillis())
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            // The card names the node state while the phone is unlocked; on a
            // locked screen it is collapsed to "Contents hidden" instead of
            // showing it to anyone holding the phone.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(mainIntent())

        val progress = content.progress
        if (progress != null) {
            builder.setProgress(NotificationCard.PROGRESS_SCALE, progress, false)
        } else {
            // Hide the bar again as soon as the node is caught up (or paused).
            builder.setProgress(0, 0, false)
        }

        if (state.status == NodeStatus.RUNNING || state.status == NodeStatus.STARTING || state.status == NodeStatus.WAITING) {
            val stopIntent = Intent(this, NodeService::class.java).setAction(ACTION_STOP)
            val stopPending = PendingIntent.getService(
                this,
                2,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Stop node", stopPending)
        }

        return builder.build()
    }

    private fun mainIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            this,
            1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.channel_node_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_node_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    @android.annotation.SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        val current = wakeLock
        if (current != null && current.isHeld) return
        val power = getSystemService(PowerManager::class.java) ?: return
        val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pocketcorearchive:node")
        lock.setReferenceCounted(false)
        lock.acquire()
        wakeLock = lock
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun registerReceivers() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            powerReceiver,
            filter,
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistered = true
        val manager = getSystemService(ConnectivityManager::class.java)
        connectivityManager = manager
        runCatching {
            manager?.registerDefaultNetworkCallback(networkCallback)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        if (receiverRegistered) {
            runCatching { unregisterReceiver(powerReceiver) }
            receiverRegistered = false
        }
        runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "PocketCoreArchive"
        private const val CHANNEL_ID = "node"
        private const val NOTIFICATION_ID = 41

        const val ACTION_STOP = "com.corejbh.pocketcorelite.action.STOP"

        fun stopService(context: Context) {
            context.stopService(Intent(context, NodeService::class.java))
        }
    }
}
