package com.mylifehelpers.widget

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import java.io.IOException
import kotlin.concurrent.thread

object Sync {
    /** Sends waiting logs, then fetches today's data. Returns false if it should be retried. */
    @Synchronized // one at a time, so an older read can never replace a newer one
    fun run(context: Context): Boolean {
        val store = Store.get(context)
        val refreshToken = store.refreshToken ?: return true
        val uid = store.uid ?: return true
        return try {
            val token = store.idToken ?: Api.refresh(store, refreshToken)
            for ((path, value) in store.queue()) {
                Api.write(uid, "logs/$path", value, token)
                store.confirm(uid, path, value)
            }
            val day = Store.today()
            store.saveServerData(
                uid, Api.read(uid, "logs/series", token), day, Api.read(uid, "logs/entries/$day", token),
                Api.read(uid, "config", token), Api.read(uid, "transactions/creditCards", token),
            )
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
}

class SyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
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
        /** Runs as soon as there is a connection, even if the app is closed or the phone restarts. */
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            fun job(expedited: Boolean) = JobInfo.Builder(1, ComponentName(context, SyncJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setExpedited(expedited)
                .build()
            // Android limits how many expedited jobs an app gets; a normal one is a little slower.
            if (scheduler.schedule(job(true)) != JobScheduler.RESULT_SUCCESS) scheduler.schedule(job(false))
        }
    }
}
