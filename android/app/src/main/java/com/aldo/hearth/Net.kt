package com.aldo.hearth

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** The house answered, but not with a yes. */
class HttpError(val code: Int, message: String) : IOException(message)

/** Talks to Hearth on the Mac mini (through Tailscale Funnel, so no VPN needed on the phone). */
object Net {
    private fun open(store: Store, path: String): HttpURLConnection =
        (URL(store.baseUrl + path).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            useCaches = false
            setRequestProperty("Cookie", "hearthkey=" + store.key)
            setRequestProperty("Accept", "application/json")
        }

    private fun read(c: HttpURLConnection): String {
        try {
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
                throw HttpError(code, msg.ifBlank { "HTTP $code" })
            }
            return body
        } finally {
            c.disconnect()
        }
    }

    /** One person's chores for the current house day. */
    fun today(store: Store, person: String): String =
        read(open(store, "/api/today?person=" + URLEncoder.encode(person, "UTF-8")))

    /** Tell the house a chore is done (or not). */
    fun log(store: Store, p: Pending): String {
        val c = open(store, "/api/log")
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        val body = JSONObject()
            .put("choreId", p.choreId)
            .put("date", p.date)
            .put("done", p.done)
            .put("personId", p.person)
            .put("view", "today")
            .put("person", p.person)
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        return read(c)
    }
}
