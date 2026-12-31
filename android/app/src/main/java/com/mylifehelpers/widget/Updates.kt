package com.mylifehelpers.widget

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Finds a newer version among the releases on GitHub and installs it when asked to. Android itself
 * refuses an update that is not signed with the same key as this app.
 */
object Updates {
    private const val LATEST = "https://api.github.com/repos/Mysterious-Owl/my-life-helpers/releases/latest"
    private const val FILE = "MyLifeHelpers-" // how the name of the APK starts; installed versions look for it, so it keeps the old app name
    private const val DAY = 24 * 3_600_000L
    private const val MAX_BYTES = 100L shl 20

    enum class State { IDLE, CHECKING, DOWNLOADING, FAILED }

    @Volatile private var state = State.IDLE
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Called on the main thread after every change. */
    var onChange: (() -> Unit)? = null

    private fun prefs(context: Context) = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    fun current(context: Context): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""

    /** The newer version that was found, if any. */
    fun available(context: Context): String? =
        prefs(context).getString("version", null)?.takeIf { newer(it, current(context)) }

    /** One line for the settings. */
    fun status(context: Context): String {
        val found = available(context)
        return when {
            state == State.CHECKING -> "Checking…"
            state == State.DOWNLOADING -> "Downloading $found…"
            state == State.FAILED -> if (found == null) "Couldn't check. Tap to try again." else "Couldn't download. Tap to try again."
            found != null -> "Version $found is ready. Tap to install."
            else -> "You have ${current(context)}" + if (prefs(context).getLong("checked", 0) > 0) ", the newest version" else ""
        }
    }

    /** Looks at most once a day. */
    fun checkDaily(context: Context) {
        val age = System.currentTimeMillis() - prefs(context).getLong("checked", 0)
        if (age !in 0 until DAY && state == State.IDLE) check(context)
    }

    /** What a tap does: install what was found, otherwise look again. */
    fun tap(context: Context) {
        if (state == State.CHECKING || state == State.DOWNLOADING) return
        if (available(context) == null) check(context) else install(context)
    }

    private fun check(context: Context) = work(context, State.CHECKING) { app ->
        val release = try {
            JSONObject(open(LATEST).use { it.inputStream.bufferedReader().readText() })
        } catch (_: FileNotFoundException) {
            JSONObject() // nothing was released yet
        }
        val assets = release.optJSONArray("assets")
        val apk = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }
            .firstOrNull { it.getString("name").run { startsWith(FILE) && endsWith(".apk") } }
        prefs(app).edit().putLong("checked", System.currentTimeMillis())
            .putString("version", if (apk == null) null else release.getString("tag_name").removePrefix("v"))
            .putString("url", apk?.getString("browser_download_url"))
            .putString("sha256", apk?.optString("digest")?.removePrefix("sha256:"))
            .apply()
    }

    private fun install(context: Context) = work(context, State.DOWNLOADING) { app ->
        val url = prefs(app).getString("url", null) ?: throw IOException("No file")
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(app.packageName)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                val hash = MessageDigest.getInstance("SHA-256")
                session.openWrite("update", 0, -1).use { out ->
                    open(url).use { connection ->
                        val buffer = ByteArray(1 shl 16)
                        var total = 0L
                        while (true) {
                            val n = connection.inputStream.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > MAX_BYTES) throw IOException("Too large")
                            hash.update(buffer, 0, n)
                            out.write(buffer, 0, n)
                        }
                    }
                    session.fsync(out)
                }
                val expected = prefs(app).getString("sha256", null)
                if (expected?.length == 64 && expected != hash.digest().joinToString("") { "%02x".format(it) }) throw IOException("Damaged download")
                val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0 // Android adds the result to it
                session.commit(PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or mutable).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    private fun work(context: Context, during: State, job: (Context) -> Unit) {
        val app = context.applicationContext
        set(during)
        Thread {
            val done = runCatching { job(app) }
            set(if (done.isSuccess) State.IDLE else State.FAILED)
        }.start()
    }

    private fun set(new: State) {
        state = new
        main.post { onChange?.invoke() }
    }

    private class Connection(private val http: HttpURLConnection) : AutoCloseable {
        val inputStream get() = http.inputStream
        override fun close() = http.disconnect()
    }

    private fun open(url: String): Connection {
        val http = URL(url).openConnection() as HttpURLConnection
        http.connectTimeout = 15_000
        http.readTimeout = 30_000
        if (http.responseCode == 404) throw FileNotFoundException(url)
        if (http.responseCode != 200) throw IOException("HTTP ${http.responseCode}")
        return Connection(http)
    }

    /** Compares versions such as "1.10" and "1.9.2" number by number. */
    fun newer(a: String, b: String): Boolean {
        fun parts(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }
}

/** Shows Android's own question before the update goes in. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val question = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                runCatching { context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> Toast.makeText(context, "The update couldn't be installed", Toast.LENGTH_LONG).show()
        }
    }
}
