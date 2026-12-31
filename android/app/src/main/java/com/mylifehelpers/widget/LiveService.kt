package com.mylifehelpers.widget

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Shows changes from the website and other devices on the widgets at once. It listens to the database
 * only while the phone is unlocked, so a look at the time or a notification costs nothing. SyncJob stays as the fallback.
 */
class LiveService : Service() {
    private val network by lazy { getSystemService(ConnectivityManager::class.java) }
    private var watching = false
    private var listener: Listener? = null

    // The first call comes right after registering, the next ones when wifi and mobile data change.
    private val connection = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { if (watching) listen() }
        override fun onLost(network: Network) = silence()
    }

    private val events = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = when (intent.action) {
            Intent.ACTION_USER_PRESENT -> watch()
            Intent.ACTION_SCREEN_ON -> watchIfUnlocked()
            Intent.ACTION_SCREEN_OFF -> unwatch()
            else -> if (watching) listen() else Unit // another day: listen to the entries of that one
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        running = true
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID, notification())
        registerReceiver(events, IntentFilter(Intent.ACTION_USER_PRESENT).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        watchIfUnlocked()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        running = false
        unregisterReceiver(events)
        unwatch()
        super.onDestroy()
    }

    /** Android tells about an unlock only if the phone was locked. It is not right after the screen went off, or without a lock screen. */
    private fun watchIfUnlocked() {
        if (inUse(this)) watch()
    }

    private fun watch() {
        if (watching) return
        watching = true
        network.registerDefaultNetworkCallback(connection, Handler(Looper.getMainLooper()))
    }

    private fun unwatch() {
        if (!watching) return
        watching = false
        network.unregisterNetworkCallback(connection)
        silence()
    }

    private fun listen() {
        silence()
        listener = Listener(applicationContext)
    }

    private fun silence() {
        listener?.close()
        listener = null
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Live widgets", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        val settings = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_app_mono)
            .setContentTitle("Widgets are up to date").setContentText("Tap to hide this. Widgets keep working.")
            .setContentIntent(PendingIntent.getActivity(this, 0, settings, Widgets.IMMUTABLE))
            .build()
    }

    companion object {
        private const val ID = 3
        private const val CHANNEL = "live"
        @Volatile private var running = false

        /** The screen is on and not locked. */
        fun inUse(context: Context) = context.getSystemService(PowerManager::class.java).isInteractive &&
            !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

        /** Runs while there are widgets and someone is logged in. */
        fun keepUp(context: Context) {
            val intent = Intent(context, LiveService::class.java)
            if (!Widgets.any(context) || !Store.get(context).signedIn) {
                context.stopService(intent)
                return
            }
            if (running) return
            try {
                context.startForegroundService(intent)
            } catch (e: IllegalStateException) {
                // Android does not allow it from the background. The next time the app opens or a reminder runs does.
                Log.i("Live", "Not now")
            }
        }
    }
}

/** Listens until it is closed, and syncs soon after something changed. Also once at the start, for what was missed. */
private class Listener(private val context: Context) {
    private val store = Store.get(context)
    private val connections = mutableSetOf<HttpURLConnection>()
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val waiting = AtomicBoolean(false)
    @Volatile private var closed = false

    init {
        // Not everything at once: "logs" has every day since the start.
        listen { "/config" to "" }
        listen { "/logs/series" to "" }
        listen { "/logs/entries/${Store.today()}" to "" }
        listen { "" to "&orderBy=%22%24key%22&startAt=%22taskLists%22" } // taskLists, tasks and transactions
    }

    private fun listen(place: () -> Pair<String, String>) = thread(name = "live") {
        var pause = FIRST_PAUSE
        while (!closed) {
            val uid = store.uid
            if (uid == null || !store.signedIn) break
            try {
                val (path, query) = place()
                Api.listen(uid, path, query, Sync.token(store), ::opened) { event ->
                    pause = FIRST_PAUSE
                    if (event == "put" || event == "patch") changed()
                    if (event == "auth_revoked") store.dropIdToken()
                }
            } catch (e: HttpError) {
                if (e.code == 401) store.dropIdToken()
                else changed() // the sync knows what to do if the login was refused
            } catch (e: IOException) {
                // No connection, or closed
            }
            if (closed) break
            runCatching { Thread.sleep(pause) }
            pause = minOf(pause * 2, LONGEST_PAUSE)
        }
    }

    private fun opened(connection: HttpURLConnection, open: Boolean) = synchronized(connections) {
        if (open) connections.add(connection) else connections.remove(connection)
        if (open && closed) throw IOException("Closed")
    }

    /** Changes that come together, such as a bill and its calendar entry, need one sync. */
    private fun changed() {
        if (closed || !waiting.compareAndSet(false, true)) return
        runCatching { // refused if it was closed right now
            worker.schedule({
                waiting.set(false)
                val before = store.version
                if (!Sync.run(context)) SyncJob.schedule(context)
                if (store.version != before || !store.signedIn) {
                    Widgets.renderAll(context)
                    Reminders.update(context)
                }
            }, 300, TimeUnit.MILLISECONDS)
        }
    }

    fun close() {
        closed = true
        worker.shutdown()
        // Closing a secure connection sends something, which is not allowed on the main thread.
        thread { synchronized(connections) { connections.toList() }.forEach { runCatching { it.disconnect() } } }
    }

    private companion object {
        const val FIRST_PAUSE = 2_000L
        const val LONGEST_PAUSE = 60_000L
    }
}
