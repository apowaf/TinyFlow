// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class HistoryEntry(val text: String, val time: Long, val id: String = UUID.randomUUID().toString())

internal enum class Retention(val label: String, val hours: Int) {
    HOUR("1 hour", 1), DAY("24 hours", 24), WEEK("7 days", 168);
    val millis get() = hours * 3_600_000L
}

internal data class History(
    val enabled: Boolean = false,
    val retention: Retention = Retention.DAY,
    val entries: List<HistoryEntry> = emptyList()
) {
    fun prune(now: Long): History = copy(entries = if (!enabled) emptyList() else
        entries.filter { it.text.isNotBlank() && now - it.time in 0 until retention.millis }.take(10))

    fun add(entry: HistoryEntry): History =
        copy(entries = listOf(entry) + entries).prune(entry.time)

    fun encode(): String {
        val array = JSONArray()
        entries.forEach { array.put(JSONObject().put("text", it.text).put("time", it.time).put("id", it.id)) }
        return array.toString()
    }

    companion object {
        fun decode(json: String): List<HistoryEntry> {
            val array = JSONArray(json)
            return List(array.length()) { i ->
                val entry = array.getJSONObject(i)
                HistoryEntry(entry.getString("text"), entry.getLong("time"), entry.getString("id"))
            }
        }
    }
}

internal fun allowsHistory(options: Int) =
    options and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0

class TinyFlowApp : Application() {
    internal val library by lazy { DictationLibrary(this) }
}

/** One main-thread owner for the activity, input method, tile and accessibility service. */
internal class DictationLibrary(private val app: Application) {
    private val prefs = app.getSharedPreferences("dictation-library", Context.MODE_PRIVATE)
    val enabled = MutableStateFlow(prefs.getBoolean("dictionaryEnabled", true))
    val rules = MutableStateFlow(runCatching {
        prefs.getString("dictionary", null)?.let(PersonalDictionary::decode).orEmpty()
    }.getOrDefault(emptyList()))
    val history = MutableStateFlow(History(prefs.getBoolean("historyEnabled", false),
        Retention.entries.firstOrNull { it.name == prefs.getString("retention", null) } ?: Retention.DAY,
        runCatching { History.decode(prefs.getString("history", "[]")!!) }.getOrDefault(emptyList())))
    val recent = MutableStateFlow<HistoryEntry?>(null)
    private val handler = Handler(Looper.getMainLooper())
    private val expire = Runnable { refresh() }
    private val forget = Runnable { clearRecent() }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = clearRecent()
    }

    init { refresh() }

    fun setDictionaryEnabled(on: Boolean) {
        prefs.edit { putBoolean("dictionaryEnabled", on) }
        enabled.value = on
    }

    fun updateRules(items: List<Replacement>) {
        prefs.edit { putString("dictionary", PersonalDictionary.encode(items)) }
        rules.value = items
    }

    fun matcher() = PhraseMatcher(if (enabled.value) rules.value else emptyList())

    fun clearRecent() {
        if (recent.value == null) return
        handler.removeCallbacks(forget)
        app.unregisterReceiver(screenOff)
        recent.value = null
    }

    fun rememberText(text: String, confirmed: Boolean = true) {
        if (text.isBlank()) return
        clearRecent()
        val item = HistoryEntry(text, System.currentTimeMillis())
        app.registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
        recent.value = item
        handler.postDelayed(forget, 120_000)
        if (confirmed && history.value.enabled) updateHistory(history.value.add(item))
    }

    fun refresh() {
        val now = System.currentTimeMillis()
        if (recent.value?.let { now - it.time !in 0 until 120_000L } == true) clearRecent()
        updateHistory(history.value, now)
    }

    fun updateHistory(value: History, now: Long = System.currentTimeMillis()) {
        val clean = value.prune(now)
        handler.removeCallbacks(expire)
        clean.entries.lastOrNull()?.let {
            handler.postDelayed(expire, it.time + clean.retention.millis - now)
        }
        if (clean == history.value) return
        val last = recent.value
        if (last != null && last in history.value.entries && last !in clean.entries) clearRecent()
        prefs.edit {
            putBoolean("historyEnabled", clean.enabled)
            putString("retention", clean.retention.name)
            if (clean.entries.isEmpty()) remove("history") else putString("history", clean.encode())
        }
        history.value = clean
    }

    companion object {
        fun get(context: Context) = (context.applicationContext as TinyFlowApp).library
    }
}
