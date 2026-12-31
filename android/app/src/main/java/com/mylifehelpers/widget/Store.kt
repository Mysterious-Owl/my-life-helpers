package com.mylifehelpers.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

data class Series(
    val id: String,
    val name: String,
    val emoji: String,
    val unit: String,
    val amounts: List<Double>,
    val goal: Double,
    val color: Int,
    val askAmount: Boolean,
    val askTime: Boolean,
) {
    val title get() = "$emoji $name".trim()
    fun format(amount: Double) = if (unit.isEmpty()) "${number(amount)}×" else "${number(amount)} $unit"
}

fun number(n: Double): String =
    NumberFormat.getInstance(Locale.forLanguageTag("en-IN")).apply { maximumFractionDigits = 2 }.format(n)

// Same names and fallback as colorOf() in public/logs.js.
private val COLORS = linkedMapOf(
    "blue" to 0xFF2F8CFF, "coral" to 0xFFFF6A4D, "green" to 0xFF1FAE6B,
    "yellow" to 0xFFF2B20C, "violet" to 0xFF8A63F5, "pink" to 0xFFEC4F97,
)

private fun colorOf(id: String, chosen: String): Int {
    val name = when {
        chosen in COLORS -> chosen
        id == "water" -> "blue"
        else -> COLORS.keys.elementAt(id.sumOf { it.code } % COLORS.size)
    }
    return COLORS.getValue(name).toInt()
}

/**
 * On-device state, the same idea as public/log-store.js: the last data seen from the
 * server, plus a queue of writes it has not confirmed. What a widget shows is both combined.
 */
// commit() rather than apply(): a tap must be on disk before the process can be killed.
@SuppressLint("ApplySharedPref")
class Store private constructor(private val prefs: SharedPreferences) {

    companion object {
        private val AT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
        private val SERVER_KEYS = listOf("series", "entries", "undo", "config", "bills", "tasks", "taskLists")
        private var instance: Store? = null

        @Synchronized
        fun get(context: Context): Store = instance ?: Store(
            context.applicationContext.getSharedPreferences("store", Context.MODE_PRIVATE)
        ).also { instance = it }

        fun today(): String = LocalDate.now().toString()
    }

    private fun json(key: String) = JSONObject(prefs.getString(key, null) ?: "{}")
    private val queueKey get() = "queue:$uid"

    // --- Session ---
    val uid: String? get() = prefs.getString("uid", null)
    val refreshToken: String? get() = prefs.getString("refreshToken", null)
    val signedIn get() = refreshToken != null

    /** The cached ID token, unless it is about to expire. */
    val idToken: String?
        get() = prefs.getString("idToken", null)
            ?.takeIf { prefs.getLong("idTokenExpiry", 0) > System.currentTimeMillis() + 60_000 }

    @Synchronized
    fun saveSession(uid: String, refreshToken: String, idToken: String?, expiresInSeconds: Long) {
        val edit = prefs.edit()
        if (uid != this.uid) SERVER_KEYS.forEach(edit::remove)
        edit.putString("uid", uid)
            .putString("refreshToken", refreshToken)
            .putString("idToken", idToken)
            .putLong("idTokenExpiry", System.currentTimeMillis() + expiresInSeconds * 1000)
            .commit()
    }

    @Synchronized
    fun dropIdToken() { prefs.edit().remove("idToken").commit() }

    /** Unsynced logs stay in the queue and are sent when the same person logs in again. */
    @Synchronized
    fun signOut() {
        val edit = prefs.edit().remove("refreshToken").remove("idToken")
        SERVER_KEYS.forEach(edit::remove)
        edit.commit()
    }

    // --- Server copy ---
    /** Goes up with every change to it. */
    @Volatile var version = 0
        private set

    @Synchronized
    fun saveServerData(uid: String, series: JSONObject, day: String, entries: JSONObject, config: JSONObject, bills: JSONObject, tasks: JSONObject, taskLists: JSONObject) {
        if (!signedIn || uid != this.uid) return
        saveShown("series" to series.toString(), "entriesDay" to day, "entries" to entries.toString(),
            "config" to config.toString(), "bills" to bills.toString(),
            "tasks" to tasks.toString(), "taskLists" to taskLists.toString())
    }

    /**
     * What the app's own screens show right now, so widgets need not wait for a sync. The page
     * hands the same data over often. True if it was new, and the widgets have to be drawn again.
     */
    @Synchronized
    private fun saveShown(vararg values: Pair<String, String>): Boolean {
        val new = values.filter { (key, value) -> prefs.getString(key, null) != value }
        if (!signedIn || new.isEmpty()) return false
        val edit = prefs.edit()
        for ((key, value) in new) edit.putString(key, value)
        version++
        return edit.commit()
    }

    fun saveLogs(series: JSONObject, day: String, entries: JSONObject) =
        saveShown("series" to series.toString(), "entriesDay" to day, "entries" to entries.toString())
    fun saveTaskLists(lists: JSONObject) = saveShown("taskLists" to lists.toString())
    fun saveTasks(tasks: JSONObject) = saveShown("tasks" to tasks.toString())

    val taskLists get() = json("taskLists")

    /** False until the first sync, when no bills are known yet. */
    val hasBillData get() = prefs.contains("bills")
    val config get() = json("config").also { Actions.apply(it, JSONObject(), JSONObject(), actions()) }
    val bills get() = json("bills").also { Actions.apply(JSONObject(), it, JSONObject(), actions()) }
    val tasks: JSONObject
        get() = json("tasks").also {
            for ((path, value) in queue()) if (path.startsWith("tasks/")) it.put(path.substringAfter('/'), value)
            Actions.apply(JSONObject(), JSONObject(), it, actions())
        }

    // --- What was tapped in a notification or on a widget, waiting to be sent (see Actions) ---
    private fun actionsKey(uid: String?) = "billActions:$uid"

    @Synchronized
    fun actions(): Map<String, JSONObject> {
        val actions = json(actionsKey(uid))
        return actions.keys().asSequence().toList().associateWith { actions.getJSONObject(it) }
    }

    @Synchronized
    fun addAction(key: String, action: JSONObject) {
        prefs.edit().putString(actionsKey(uid), json(actionsKey(uid)).put(key, action).toString()).commit()
    }

    @Synchronized
    fun setPaid(billId: String, day: String, paid: Boolean) =
        addAction("bill:$billId", JSONObject().put("paid", paid).put("day", day).put("at", AT.format(Instant.now()))
            // Undone and paid again before it was sent: still a new bill.
            .put("bill", actions()["bill:$billId"]?.optJSONObject("bill")))

    /** Pays a bill that was never added, as the website does. The id is made here, so sending it twice adds it once. */
    fun payMissing(bill: MissingBill) = addAction("bill:${UUID.randomUUID()}", JSONObject()
        .put("paid", true).put("day", today()).put("at", AT.format(Instant.now()))
        .put("bill", JSONObject().put("cardId", bill.cardId).put("billDate", bill.billDate.toString()).put("dueDate", bill.due.toString())))

    fun setTaskDone(taskId: String, done: Boolean) =
        addAction("task:$taskId", JSONObject().put("done", done).put("at", AT.format(Instant.now())))

    @Synchronized
    fun addTask(title: String, date: String?, list: String?) {
        val task = JSONObject().put("title", title).put("date", date).put("list", list).put("at", AT.format(Instant.now()))
        prefs.edit().putString(queueKey, json(queueKey).put("tasks/${UUID.randomUUID()}", task).toString()).commit()
    }

    fun setSkippedBill(cardId: String, billDate: String?) =
        addAction("card:$cardId", JSONObject().put("skippedBill", billDate ?: JSONObject.NULL))

    /** Drops an action that was sent, unless a newer one replaced it, and keeps its effect until the next sync. */
    @Synchronized
    fun confirmAction(uid: String, key: String, sent: JSONObject) {
        val actions = json(actionsKey(uid))
        if (actions.optJSONObject(key)?.toString() != sent.toString()) return
        actions.remove(key)
        val edit = prefs.edit().putString(actionsKey(uid), actions.toString())
        if (uid == this.uid && hasBillData) {
            val config = json("config")
            val bills = json("bills")
            val tasks = json("tasks")
            Actions.apply(config, bills, tasks, mapOf(key to sent))
            edit.putString("config", config.toString()).putString("bills", bills.toString()).putString("tasks", tasks.toString())
        }
        edit.commit()
    }

    /** Series on the 8-button widget, null for an empty button. */
    fun quickButtons(): List<Series?> {
        val series = series()
        val chosen = config.optJSONArray("quickButtons") ?: return series.take(8)
        return (0 until minOf(8, chosen.length())).map { i -> series.find { it.id == chosen.optString(i) } }
    }

    @Synchronized
    fun series(): List<Series> {
        val all = json("series")
        return all.keys().asSequence().toList().sorted().mapNotNull { id ->
            val s = all.optJSONObject(id) ?: return@mapNotNull null
            if (s.optBoolean("archived")) return@mapNotNull null
            val amounts = s.optJSONArray("amounts") ?: JSONArray()
            Series(
                id, s.optString("name", id), s.optString("emoji"), s.optString("unit"),
                (0 until amounts.length()).map { amounts.optDouble(it) }.filter { it > 0 }.ifEmpty { listOf(1.0) },
                s.optDouble("goal", 0.0), colorOf(id, s.optString("color")),
                s.optBoolean("askAmount"), s.optBoolean("askTime"),
            )
        }
    }

    @Synchronized
    fun totalToday(seriesId: String): Double {
        val day = today()
        val entries = if (prefs.getString("entriesDay", null) == day) json("entries") else JSONObject()
        for ((path, value) in queue()) {
            val parts = path.split('/')
            if (parts[1] == day) entries.put(parts[2], value ?: JSONObject.NULL)
        }
        return entries.keys().asSequence().mapNotNull { entries.optJSONObject(it) }
            .filter { it.optString("seriesId") == seriesId }.sumOf { it.optDouble("amount", 0.0) }
    }

    // --- Queue: "entries/{day}/{id}" to the entry, or null to delete it, and "tasks/{id}" to a new to-do ---
    @Synchronized
    fun queue(): Map<String, JSONObject?> {
        val queue = json(queueKey)
        return queue.keys().asSequence().associateWith { queue.optJSONObject(it) }
    }

    /** Only drops the write that was confirmed, not a newer one to the same path. */
    @Synchronized
    fun confirm(uid: String, path: String, sent: JSONObject?) {
        val queue = json("queue:$uid")
        if (queue.has(path) && queue.optJSONObject(path)?.toString() == sent?.toString()) {
            queue.remove(path)
            val edit = prefs.edit().putString("queue:$uid", queue.toString())
            // Keeps a new task on the widget until the next sync brings it back.
            if (uid == this.uid && path.startsWith("tasks/")) edit.putString("tasks", json("tasks").put(path.substringAfter('/'), sent).toString())
            edit.commit()
        }
    }

    @Synchronized
    fun log(seriesId: String, amount: Double, time: LocalTime? = null) {
        val path = "entries/${today()}/${UUID.randomUUID()}"
        val at = if (time == null) Instant.now() else LocalDate.now().atTime(time).atZone(ZoneId.systemDefault()).toInstant()
        val entry = JSONObject().put("seriesId", seriesId).put("amount", amount).put("at", AT.format(at))
        val undo = undoList().put(JSONObject().put("path", path).put("seriesId", seriesId))
        prefs.edit().putString(queueKey, json(queueKey).put(path, entry).toString())
            .putString("undo", undo.toString()).commit()
    }

    // --- Undo: only what was logged from this phone's widgets today ---
    private fun undoList(): JSONArray {
        val all = JSONArray(prefs.getString("undo", null) ?: "[]")
        val prefix = "entries/${today()}/"
        return JSONArray((0 until all.length()).map { all.getJSONObject(it) }.filter { it.getString("path").startsWith(prefix) })
    }

    private fun JSONArray.lastFor(seriesId: String) =
        (length() - 1 downTo 0).firstOrNull { getJSONObject(it).getString("seriesId") == seriesId }

    @Synchronized
    fun canUndo(seriesId: String) = undoList().lastFor(seriesId) != null

    @Synchronized
    fun undo(seriesId: String) {
        val undo = undoList()
        val index = undo.lastFor(seriesId) ?: return
        val path = undo.getJSONObject(index).getString("path")
        undo.remove(index)
        prefs.edit().putString(queueKey, json(queueKey).put(path, JSONObject.NULL).toString())
            .putString("undo", undo.toString()).commit()
    }

    // --- Reminders already given, so none is repeated or missed ---
    var lastDailyCheck: String?
        get() = prefs.getString("lastDailyCheck", null)
        set(day) { prefs.edit().putString("lastDailyCheck", day).commit() }
    /** Bills already reminded about before their due date, so that is heard once. */
    var earlyReminders: Set<String>
        get() = prefs.getStringSet("earlyReminders", null).orEmpty().toSet()
        set(keys) { prefs.edit().putStringSet("earlyReminders", keys).commit() }
    var lastAlarm: String?
        get() = prefs.getString("lastAlarm", null)
        set(day) { prefs.edit().putString("lastAlarm", day).commit() }

    /** Whether a widget lists what was done today. Folded again the next day. */
    fun showDone(widget: String) = prefs.getString("showDone:$widget", null) == today()
    fun setShowDone(widget: String, show: Boolean) { prefs.edit().putString("showDone:$widget", if (show) today() else null).commit() }

    // --- Which series each widget shows ---
    fun widgetSeries(widgetId: Int): String? = prefs.getString("widget:$widgetId", null)
    fun setWidgetSeries(widgetId: Int, seriesId: String) { prefs.edit().putString("widget:$widgetId", seriesId).commit() }
    /** The to-do list a widget shows, null for all. */
    fun widgetList(widgetId: Int): String? = prefs.getString("list:$widgetId", null)
    fun setWidgetList(widgetId: Int, listId: String?) { prefs.edit().putString("list:$widgetId", listId).commit() }
    fun removeWidget(widgetId: Int) { prefs.edit().remove("widget:$widgetId").remove("list:$widgetId").commit() }
}
