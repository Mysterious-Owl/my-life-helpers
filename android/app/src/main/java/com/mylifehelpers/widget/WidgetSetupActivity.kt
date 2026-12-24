package com.mylifehelpers.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.concurrent.thread

/** Picks which series a single series widget logs. */
class WidgetSetupActivity : Activity() {
    private lateinit var store: Store
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store.get(this)
        widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        // If setup is abandoned, the launcher discards the new widget.
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        setContentView(R.layout.activity_widget_setup)
        findViewById<View>(R.id.open_app).setOnClickListener { startActivity(MainActivity.intent(this, "/config")) }
    }

    override fun onResume() {
        super.onResume()
        show()
        if (store.signedIn) thread {
            Sync.run(this)
            runOnUiThread { if (!isDestroyed) show() }
        }
    }

    private fun show() {
        val series = store.series()
        findViewById<TextView>(R.id.title).text = when {
            !store.signedIn -> "Open the app and log in first"
            series.isEmpty() -> "Add something to log in the app first"
            else -> "What should this widget log?"
        }
        findViewById<View>(R.id.open_app).visibility = if (series.isEmpty()) View.VISIBLE else View.GONE
        val list = findViewById<LinearLayout>(R.id.series)
        list.removeAllViews()
        series.forEach { list.addView(row(it)) }
    }

    private fun row(s: Series): View {
        val dp = resources.displayMetrics.density
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        return TextView(this).apply {
            text = s.title
            textSize = 20f
            setTextColor(getColor(R.color.ink))
            setBackgroundResource(R.drawable.series_row)
            backgroundTintList = ColorStateList.valueOf(Widgets.mix(s.color, if (night) Widgets.DARK else Color.WHITE, 0.3f))
            val padding = (20 * dp).toInt()
            setPadding(padding, padding, padding, padding)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = (10 * dp).toInt() }
            setOnClickListener {
                store.setWidgetSeries(widgetId, s.id)
                Widgets.renderAll(this@WidgetSetupActivity)
                setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
                finish()
            }
        }
    }
}
