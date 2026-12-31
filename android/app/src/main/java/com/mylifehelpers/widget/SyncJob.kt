package com.mylifehelpers.widget

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlin.concurrent.thread

object Sync {
    /** One at a time, so several that need a new token share it. */
    @Synchronized
    fun token(store: Store): String = store.idToken ?: Api.refresh(store, store.refreshToken ?: throw IOException("Signed out"))

    /** Sends waiting logs, then fetches today's data. Returns false if it should be retried. */
    @Synchronized // one at a time, so an older read can never replace a newer one
    fun run(context: Context): Boolean {
        val store = Store.get(context)
        if (!store.signedIn) return true
        val uid = store.uid ?: return true
        return try {
            val token = token(store)
            for ((path, value) in store.queue()) {
                Api.write(uid, if (path.startsWith("tasks/")) path else "logs/$path", value, token)
                store.confirm(uid, path, value)
            }
            for ((key, action) in store.actions()) {
                sendAction(uid, key, action, token)
                store.confirmAction(uid, key, action)
            }
            val day = Store.today()
            val read = readAll(
                uid, token, "logs/series", "logs/entries/$day", "config", "transactions/creditCards", "tasks", "taskLists")
            store.saveServerData(uid, read[0], day, read[1], read[2], read[3], read[4], read[5])
            true
        } catch (e: HttpError) {
            Log.w("Sync", "Server refused: ${e.code}")
            when {
                // The login was revoked, or the password changed: ask to log in again.
                e.code == 400 && listOf("TOKEN_EXPIRED", "INVALID_REFRESH_TOKEN", "USER_DISABLED", "USER_NOT_FOUND").any { it in e.body } -> {
                    store.signOut()
                    true
                }
                else -> {
                    if (e.code == 401) store.dropIdToken()
                    false
                }
            }
        } catch (e: IOException) {
            Log.i("Sync", "No connection, will retry")
            false
        }
    }

    /** The same changes as markPaid, markUnpaid and skipBill in public/app.js, and setDone in public/todo.js. */
    private fun sendAction(uid: String, key: String, action: JSONObject, token: String) {
        val id = key.substringAfter(':')
        if (key.startsWith("card:")) {
            // Not if the card was removed meanwhile: that would leave half a card behind.
            if (!Api.read(uid, "config/creditCards/$id", token).has("name")) return
            return Api.update(uid, JSONObject().put("config/creditCards/$id/skippedBill", action.get("skippedBill")), token)
        }
        if (key.startsWith("task:")) {
            // Not if it was deleted meanwhile, for the same reason.
            if (!Api.read(uid, "tasks/$id", token).has("title")) return
            val done = action.getBoolean("done")
            return Api.update(uid, JSONObject().put("tasks/$id/done", done)
                .put("tasks/$id/doneAt", if (done) action.getString("at") else JSONObject.NULL), token)
        }
        val paid = action.getBoolean("paid")
        val path = "transactions/creditCards/$id"
        val calendar = "logs/entries/${action.getString("day")}/paid-$id"
        var bill = Api.read(uid, path, token)
        val new = action.optJSONObject("bill")
        if (new != null && paid && !bill.has("cardId")) {
            // Another device may have added this bill meanwhile: then pay that one.
            val same = Actions.sameStatement(Api.read(uid, "transactions/creditCards", token), new)
            if (same != null) return sendAction(uid, "bill:$same", JSONObject(action.toString()).apply { remove("bill") }, token)
            bill = Actions.newBill(new, action.getString("at"))
            return Api.update(uid, JSONObject().put(path, bill).put(calendar, paidEntry(uid, id, bill, action, token)), token)
        }
        // Deleted, or already changed on another device
        if (!bill.has("cardId") || bill.optBoolean("isPaid") == paid) return
        // Without an amount there was no bill before it was paid, so remove it again.
        if (!paid && Actions.isEmpty(bill))
            return Api.update(uid, JSONObject().put(path, JSONObject.NULL).put(calendar, JSONObject.NULL), token)
        Api.update(uid, JSONObject()
            .put("$path/isPaid", paid)
            .put("$path/datePaid", if (paid) action.getString("at") else JSONObject.NULL)
            .put(calendar, if (paid) paidEntry(uid, id, bill, action, token) else JSONObject.NULL), token)
    }

    /** What the calendar shows on the day a bill was paid. */
    private fun paidEntry(uid: String, id: String, bill: JSONObject, action: JSONObject, token: String): JSONObject {
        val card = Api.read(uid, "config/creditCards/${bill.getString("cardId")}", token)
        return JSONObject().put("payment", "creditCards/$id").put("title", "${cardLabel(card)} bill paid")
            .put("amount", bill.opt("amount") ?: 0).put("at", action.getString("at"))
    }

    /** Reads at the same time rather than one after the other. */
    private fun readAll(uid: String, token: String, vararg paths: String): List<JSONObject> {
        val pool = Executors.newFixedThreadPool(paths.size)
        try {
            return paths.map { pool.submit(Callable { Api.read(uid, it, token) }) }.map { it.get() }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            pool.shutdown()
        }
    }
}

class SyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        // Nobody sees the widgets now, and LiveService catches up after the unlock. What was tapped is still sent.
        if (params.jobId == REGULAR && !LiveService.inUse(this)) {
            Log.i("Sync", "Not in use, skipped")
            return false
        }
        thread {
            val done = Sync.run(this)
            Widgets.renderAll(this)
            Reminders.update(this)
            jobFinished(params, !done)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val NOW = 1
        private const val REGULAR = 2

        /**
         * Keeps the widgets up to date with what is logged elsewhere, while there are any. Unlike a widget's own
         * update period this never wakes the phone, and it does nothing while the phone is locked.
         */
        fun keepUp(context: Context) {
            LiveService.keepUp(context)
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!Widgets.any(context)) return scheduler.cancel(REGULAR)
            if (scheduler.getPendingJob(REGULAR) != null) return // setting it again would start its time over
            scheduler.schedule(JobInfo.Builder(REGULAR, ComponentName(context, SyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setPeriodic(30 * 60_000L)
                .build())
        }

        /** Runs as soon as there is a connection, even if the app is closed or the phone restarts. */
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            fun job(expedited: Boolean) = JobInfo.Builder(NOW, ComponentName(context, SyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setExpedited(expedited)
                .build()
            // Android limits how many expedited jobs an app gets; a normal one is a little slower.
            if (scheduler.schedule(job(true)) != JobScheduler.RESULT_SUCCESS) scheduler.schedule(job(false))
        }
    }
}
