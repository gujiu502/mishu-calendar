package com.mishu.calendar

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

data class CalendarEvent(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val start: LocalDateTime,
    val end: LocalDateTime,
    val location: String = "",
    val notes: String = ""
)

class EventStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("calendar", Context.MODE_PRIVATE)

    fun load(): List<CalendarEvent> = runCatching {
        val array = JSONArray(prefs.getString("events", "[]"))
        (0 until array.length()).map { i ->
            val item = array.getJSONObject(i)
            CalendarEvent(
                id = item.getString("id"), title = item.getString("title"),
                start = LocalDateTime.parse(item.getString("start")),
                end = LocalDateTime.parse(item.getString("end")),
                location = item.optString("location"), notes = item.optString("notes")
            )
        }.sortedBy { it.start }
    }.getOrDefault(emptyList())

    fun save(events: List<CalendarEvent>) {
        val array = JSONArray()
        events.forEach { event -> array.put(JSONObject().apply {
            put("id", event.id); put("title", event.title); put("start", event.start.toString())
            put("end", event.end.toString()); put("location", event.location); put("notes", event.notes)
        }) }
        prefs.edit().putString("events", array.toString()).apply()
    }

    fun settings(): ModelSettings = ModelSettings(
        baseUrl = prefs.getString("baseUrl", "http://127.0.0.1:11434")!!,
        model = prefs.getString("model", "qwen2.5vl:3b")!!,
        apiKey = prefs.getString("apiKey", "")!!
    )

    fun saveSettings(settings: ModelSettings) = prefs.edit()
        .putString("baseUrl", settings.baseUrl.trimEnd('/'))
        .putString("model", settings.model)
        .putString("apiKey", settings.apiKey).apply()
}

fun scheduleReminder(context: Context, event: CalendarEvent) {
    val at = event.start.atZone(ZoneId.systemDefault()).toInstant().minusSeconds(600).toEpochMilli()
    if (at <= System.currentTimeMillis()) return
    val intent = Intent(context, ReminderReceiver::class.java).apply {
        putExtra("title", event.title); putExtra("time", event.start.toString())
    }
    val pending = PendingIntent.getBroadcast(
        context, event.id.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val alarm = context.getSystemService(AlarmManager::class.java)
    if (android.os.Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()) {
        alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
    } else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
}

fun cancelReminder(context: Context, event: CalendarEvent) {
    val intent = Intent(context, ReminderReceiver::class.java)
    val pending = PendingIntent.getBroadcast(
        context,
        event.id.hashCode(),
        intent,
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
    ) ?: return
    context.getSystemService(AlarmManager::class.java).cancel(pending)
    pending.cancel()
}
