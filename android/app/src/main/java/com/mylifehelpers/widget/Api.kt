package com.mylifehelpers.widget

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class HttpError(val code: Int, val body: String) : IOException("HTTP $code")

/** Firebase Auth and Realtime Database over their REST APIs. Blocking: call off the main thread. */
object Api {
    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    private fun request(method: String, url: String, body: String? = null, type: String = "application/json", override: String? = null): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        // No disconnect() at the end: the connection is reused, which saves a new secure
        // handshake for every request of a sync.
        connection.requestMethod = method
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        if (override != null) connection.setRequestProperty("X-HTTP-Method-Override", override)
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", type)
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = connection.responseCode
        val stream = if (code < 400) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code >= 400) throw HttpError(code, text)
        return text
    }

    fun refresh(store: Store, refreshToken: String): String {
        val r = JSONObject(
            request(
                "POST", "${BuildConfig.TOKEN_URL}/v1/token?key=${BuildConfig.API_KEY}",
                "grant_type=refresh_token&refresh_token=${enc(refreshToken)}", "application/x-www-form-urlencoded"
            )
        )
        store.saveSession(r.getString("user_id"), r.getString("refresh_token"), r.getString("id_token"), r.getLong("expires_in"))
        return r.getString("id_token")
    }

    private fun dbUrl(uid: String, path: String, token: String) =
        "${BuildConfig.DB_URL}/users/$uid$path.json?auth=${enc(token)}${BuildConfig.DB_PARAMS}"

    /** Changes several places under the user in one step. Keys are paths, null deletes. */
    fun update(uid: String, changes: JSONObject, token: String) {
        request("POST", dbUrl(uid, "", token), changes.toString(), override = "PATCH")
    }

    /** Calls [onEvent] with the name of every event at one place, until the connection ends. */
    fun listen(uid: String, path: String, query: String, token: String, opened: (HttpURLConnection, Boolean) -> Unit, onEvent: (String) -> Unit) {
        val connection = URL(dbUrl(uid, path, token) + query).openConnection() as HttpURLConnection
        connection.setRequestProperty("Accept", "text/event-stream")
        connection.connectTimeout = 10_000
        connection.readTimeout = 90_000 // the server sends a sign of life every 30 seconds
        opened(connection, true)
        try {
            if (connection.responseCode >= 400) throw HttpError(connection.responseCode, "")
            connection.inputStream.bufferedReader().use { reader ->
                while (true) {
                    val line = reader.readLine() ?: return
                    if (line.startsWith("event: ")) onEvent(line.substring(7))
                }
            }
        } finally {
            opened(connection, false)
            connection.disconnect()
        }
    }

    fun read(uid: String, path: String, token: String): JSONObject {
        val text = request("GET", dbUrl(uid, "/$path", token))
        return if (text.trim() == "null") JSONObject() else JSONObject(text)
    }

    /** Safe to repeat: every write sets or deletes one fixed path. */
    fun write(uid: String, path: String, value: JSONObject?, token: String) {
        if (value == null) request("DELETE", dbUrl(uid, "/$path", token))
        else request("PUT", dbUrl(uid, "/$path", token), value.toString())
    }
}
