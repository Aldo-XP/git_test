package com.aldo.hearth

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class Chore(
    val key: String,
    val choreId: String,
    val name: String,
    val minutes: Int,
    val done: Boolean,
    /** "Tue" when it's a weekly chore carried over from earlier in the week. */
    val from: String?,
)

data class Person(val id: String, val name: String)

/** One person's list for one house day, as the house sent it, plus check-offs not sent yet. */
data class Day(
    val date: String,
    val person: String,
    val people: List<Person>,
    val chores: List<Chore>,
    val fetchedAt: Long,
) {
    val doneCount get() = chores.count { it.done }
    val allDone get() = chores.isNotEmpty() && chores.all { it.done }
    val minutes get() = chores.sumOf { it.minutes }
}

/** A check-off made on the phone that the house hasn't heard about yet. */
data class Pending(val key: String, val choreId: String, val date: String, val person: String, val done: Boolean) {
    fun toJson(): JSONObject = JSONObject()
        .put("key", key).put("choreId", choreId).put("date", date).put("person", person).put("done", done)

    companion object {
        fun from(o: JSONObject) = Pending(
            o.getString("key"), o.getString("choreId"), o.getString("date"), o.getString("person"), o.getBoolean("done"),
        )
    }
}

fun parsePeople(json: String): List<Person> {
    val arr = runCatching { JSONObject(json).optJSONArray("people") }.getOrNull() ?: return emptyList()
    return (0 until arr.length()).map { i -> arr.getJSONObject(i).let { Person(it.optString("id"), it.optString("name")) } }
}

class Store(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("hearth", Context.MODE_PRIVATE)

    var baseUrl: String
        get() = sp.getString("baseUrl", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.DEFAULT_BASE_URL
        set(v) { sp.edit().putString("baseUrl", v.trim().trimEnd('/')).apply() }

    /** The invite key; it travels as the same cookie the web app uses. */
    var key: String
        get() = sp.getString("key", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.DEFAULT_KEY
        set(v) { sp.edit().putString("key", v.trim()).apply() }

    /** "p1" or "p2": whose phone this is. Null until set up. */
    var person: String?
        get() = sp.getString("person", null)
        set(v) { sp.edit().putString("person", v).remove("day").apply() }

    var lastError: String?
        get() = sp.getString("lastError", null)
        set(v) { sp.edit().putString("lastError", v).apply() }

    val ready get() = person != null && key.isNotBlank()

    fun saveDay(json: String) {
        sp.edit().putString("day", json).putLong("fetchedAt", System.currentTimeMillis()).apply()
    }

    /** The stored list, with check-offs that haven't reached the house yet applied on top. */
    fun day(): Day? {
        val raw = sp.getString("day", null) ?: return null
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val date = o.optString("date")
        if (date.isBlank() || o.optString("person") != person) return null
        val waiting = pending().filter { it.date == date }.associateBy { it.key }
        val arr = o.optJSONArray("items") ?: JSONArray()
        val chores = (0 until arr.length()).map { i ->
            val c = arr.getJSONObject(i)
            val key = c.getString("key")
            Chore(
                key = key,
                choreId = c.getString("choreId"),
                name = c.optString("name"),
                minutes = c.optInt("minutes"),
                done = waiting[key]?.done ?: c.optBoolean("done"),
                from = if (c.isNull("from")) null else c.optString("from").ifBlank { null },
            )
        }
        return Day(date, o.optString("person"), parsePeople(raw), chores, sp.getLong("fetchedAt", 0))
    }

    // ---- check-offs waiting to be sent ----

    fun pending(): List<Pending> = synchronized(lock) {
        val arr = runCatching { JSONArray(sp.getString("pending", "[]")) }.getOrDefault(JSONArray())
        (0 until arr.length()).mapNotNull { runCatching { Pending.from(arr.getJSONObject(it)) }.getOrNull() }
    }

    private fun writePending(list: List<Pending>) {
        sp.edit().putString("pending", JSONArray(list.map { it.toJson() }).toString()).commit()
    }

    /** Mark a chore done (or not) on the phone right away and queue it for the house. */
    fun check(key: String, done: Boolean): Boolean = synchronized(lock) {
        val day = day() ?: return false
        val chore = day.chores.firstOrNull { it.key == key } ?: return false
        val others = pending().filterNot { it.key == key && it.date == day.date }
        writePending(others + Pending(key, chore.choreId, day.date, day.person, done))
        true
    }

    fun sent(p: Pending) = synchronized(lock) { writePending(pending().filterNot { it == p }) }

    companion object {
        private val lock = Any()
    }
}
