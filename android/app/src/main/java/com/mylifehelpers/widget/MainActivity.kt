package com.mylifehelpers.widget

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread

/**
 * The website's own screens, so the app always has everything the website has.
 * The page hands over its login, which widgets and reminders then use on their own.
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private var failed = false

    companion object {
        private const val EXTRA_PATH = "path"
        private const val ICON_PX = 168 // 56 dp on a sharp screen
        fun intent(context: Context, path: String): Intent =
            Intent(context, MainActivity::class.java).putExtra(EXTRA_PATH, path).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        web = findViewById(R.id.web)
        web.setBackgroundColor(getColor(R.color.bg))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webChromeClient = WebChromeClient() // shows the page's confirm dialogs
        web.webViewClient = Client()
        web.addJavascriptInterface(Bridge(), "LifeHelpers")
        findViewById<View>(R.id.retry).setOnClickListener { web.reload() }
        Updates.onChange = { web.evaluateJavascript("window.dispatchEvent(new Event('app-update'))", null) }
        Updates.checkDaily(this)
        open(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Opened from the launcher icon: stay on the current screen.
        if (intent.hasExtra(EXTRA_PATH)) open(intent)
    }

    /** Other apps can send a path too. Without the slash, "@evil.example" would turn our address into theirs. */
    private fun open(intent: Intent) = web.loadUrl(BuildConfig.WEB_URL + (intent.getStringExtra(EXTRA_PATH)?.takeIf { it.startsWith("/") } ?: "/home"))

    override fun onStop() {
        super.onStop()
        SyncJob.schedule(this)
    }

    override fun onDestroy() {
        Updates.onChange = null
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Still the simplest way to go back inside a WebView")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    private inner class Client : WebViewClient() {
        // Only our own site may load here, because the page can reach Bridge.
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (request.url.toString().startsWith("${BuildConfig.WEB_URL}/")) return false
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) { failed = false }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) failed = true
        }

        override fun onPageFinished(view: WebView, url: String) {
            findViewById<View>(R.id.failed).visibility = if (failed) View.VISIBLE else View.GONE
        }
    }

    /** Called from public/app.js as window.LifeHelpers, on a background thread. */
    private inner class Bridge {
        private val store = Store.get(this@MainActivity)

        @JavascriptInterface
        fun signedIn(uid: String, refreshToken: String) {
            if (uid != store.uid || !store.signedIn) store.saveSession(uid, refreshToken, null, 0)
            changed()
            runOnUiThread { askForNotifications() }
        }

        @JavascriptInterface
        fun signedOut() {
            store.signOut()
            Widgets.renderAll(this@MainActivity)
            Reminders.update(this@MainActivity)
        }

        /** Every change to the logs, passed on directly so widgets update at once. */
        @JavascriptInterface
        fun logs(uid: String, series: String, day: String, entries: String) {
            if (uid != store.uid) return
            store.saveLogs(JSONObject(series), day, JSONObject(entries))
            Widgets.renderAll(this@MainActivity)
        }

        /** The to-do list after every change, for the same reason. */
        @JavascriptInterface
        fun tasks(uid: String, tasks: String) {
            if (uid != store.uid) return
            store.saveTasks(JSONObject(tasks))
            Widgets.renderAll(this@MainActivity)
        }

        @JavascriptInterface
        fun changed() {
            thread {
                if (!Sync.run(this@MainActivity)) SyncJob.schedule(this@MainActivity)
                Widgets.renderAll(this@MainActivity)
                Reminders.update(this@MainActivity)
            }
        }

        /** One line about a newer version of this app. */
        @JavascriptInterface
        fun updateStatus(): String = Updates.status(this@MainActivity)

        /** Looks for a newer version, or installs the one that was found. */
        @JavascriptInterface
        fun tapUpdate() = Updates.tap(this@MainActivity)

        /** Apps with a launcher icon, by name: [{name, package}] */
        @JavascriptInterface
        fun installedApps(): String {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = packageManager.queryIntentActivities(launcher, 0)
                .filter { it.activityInfo.packageName != packageName }
                .distinctBy { it.activityInfo.packageName }
                .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
                .sortedBy { it.first.lowercase() }
            return JSONArray(apps.map { (name, pkg) -> JSONObject().put("name", name).put("package", pkg) }).toString()
        }

        /** The app's icon as a data URL, or "" if it is not installed. */
        @JavascriptInterface
        fun appIcon(pkg: String): String {
            val icon = runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull() ?: return ""
            val bitmap = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
            icon.setBounds(0, 0, ICON_PX, ICON_PX)
            icon.draw(Canvas(bitmap))
            val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return "data:image/png;base64," + Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP)
        }

        /** Same as tapping the app's icon. False if it is not installed. */
        @JavascriptInterface
        fun openApp(pkg: String): Boolean {
            val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return false
            return runCatching { startActivity(launch) }.isSuccess
        }

        @JavascriptInterface
        fun addWidget(kind: String) = runOnUiThread {
            val provider = when (kind) {
                "quick" -> QuickWidget::class.java
                "todo" -> TodoWidget::class.java
                else -> LogWidget::class.java
            }
            val manager = getSystemService(AppWidgetManager::class.java)
            val asked = manager.isRequestPinAppWidgetSupported &&
                manager.requestPinAppWidget(ComponentName(this@MainActivity, provider), null, null)
            if (!asked) Toast.makeText(this@MainActivity, "Long-press your home screen, choose Widgets, then My Life Helpers.", Toast.LENGTH_LONG).show()
        }
    }

    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }
}
