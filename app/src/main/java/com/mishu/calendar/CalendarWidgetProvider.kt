package com.mishu.calendar

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

class CalendarWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { updateWidget(context, manager, it) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_TOGGLE) {
            val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            if (id in AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, CalendarWidgetProvider::class.java))) {
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                prefs.edit().putBoolean("month_$id", !prefs.getBoolean("month_$id", false)).apply()
                updateWidget(context, AppWidgetManager.getInstance(context), id)
            }
        }
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        ids.forEach { editor.remove("month_$it") }
        editor.apply()
    }

    companion object {
        private const val ACTION_TOGGLE = "com.mishu.calendar.action.TOGGLE_WIDGET"
        private const val PREFS = "calendar_widget"
        private val eventIds = intArrayOf(R.id.widget_event_1, R.id.widget_event_2, R.id.widget_event_3)

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, CalendarWidgetProvider::class.java))
            ids.forEach { updateWidget(context, manager, it) }
        }

        private fun updateWidget(context: Context, manager: AppWidgetManager, id: Int) {
            val views = RemoteViews(context.packageName, R.layout.calendar_widget)
            val today = LocalDate.now()
            val now = LocalDateTime.now()
            val monthMode = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("month_$id", false)
            val events = EventStore(context).load()
            val todayEvents = events.filter { it.start.toLocalDate() == today && it.end.isAfter(now) }.sortedBy { it.start }

            views.setTextViewText(R.id.widget_title, if (monthMode) "${today.year}年 ${today.monthValue}月" else "今日行程")
            views.setTextViewText(R.id.widget_subtitle, today.format(DateTimeFormatter.ofPattern("M月d日 · EEEE", Locale.CHINA)))
            views.setTextViewText(R.id.widget_toggle, if (monthMode) "行程" else "月历")
            views.setTextViewCompoundDrawables(R.id.widget_toggle, if (monthMode) R.drawable.ic_widget_agenda else R.drawable.ic_widget_calendar, 0, 0, 0)
            views.setContentDescription(R.id.widget_toggle, if (monthMode) "切换到今日行程" else "切换到月历")
            views.setViewVisibility(R.id.widget_subtitle, if (monthMode) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_agenda, if (monthMode) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_month, if (monthMode) View.VISIBLE else View.GONE)

            if (monthMode) {
                val options = manager.getAppWidgetOptions(id)
                val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 300).coerceAtLeast(220)
                val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 160).coerceAtLeast(120)
                views.setImageViewBitmap(R.id.widget_month, renderMonth(today, events, width * 3, height * 3))
            } else {
                views.setViewVisibility(R.id.widget_empty, if (todayEvents.isEmpty()) View.VISIBLE else View.GONE)
                views.setTextViewText(R.id.widget_empty, "暂无未结束的日程")
                eventIds.forEachIndexed { index, viewId ->
                    val event = todayEvents.getOrNull(index)
                    views.setViewVisibility(viewId, if (event == null) View.GONE else View.VISIBLE)
                    if (event != null) {
                        val time = event.start.format(DateTimeFormatter.ofPattern("HH:mm"))
                        val place = if (event.location.isBlank()) "" else "  ·  ${event.location}"
                        views.setTextViewText(viewId, "$time  ${event.title}$place")
                    }
                }
            }

            val openIntent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val open = PendingIntent.getActivity(context, id, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val toggleIntent = Intent(context, CalendarWidgetProvider::class.java).apply {
                action = ACTION_TOGGLE; putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            }
            val toggle = PendingIntent.getBroadcast(context, id, toggleIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.widget_root, open)
            views.setOnClickPendingIntent(R.id.widget_toggle, toggle)
            manager.updateAppWidget(id, views)
        }

        private fun renderMonth(month: LocalDate, events: List<CalendarEvent>, width: Int, height: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = android.graphics.Typeface.create("sans", android.graphics.Typeface.NORMAL) }
            val columns = 7
            val first = month.withDayOfMonth(1)
            val gridRows = (first.dayOfWeek.value - 1 + first.lengthOfMonth() + 6) / 7
            val rows = 1 + gridRows
            val cellW = width / columns.toFloat()
            val cellH = height / rows.toFloat()
            val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")

            paint.textAlign = Paint.Align.CENTER
            paint.textSize = (cellH * .34f).coerceAtMost(42f)
            paint.color = Color.rgb(88, 100, 123)
            weekdays.forEachIndexed { index, label -> drawCentered(canvas, label, cellW * (index + .5f), cellH * .5f, paint) }

            val gridStart = first.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val eventDays = events.asSequence().filter { it.start.year == month.year && it.start.monthValue == month.monthValue }
                .map { it.start.dayOfMonth }.toSet()
            repeat(gridRows * 7) { index ->
                val day = gridStart.plusDays(index.toLong())
                val column = index % 7
                val row = index / 7 + 1
                val x = cellW * (column + .5f)
                val y = cellH * (row + .47f)
                val isToday = day == LocalDate.now()
                if (day.month == month.month) {
                    paint.color = if (day.dayOfMonth in eventDays) Color.rgb(232, 237, 255) else Color.rgb(250, 248, 243)
                    val insetX = cellW * .08f
                    val insetY = cellH * .08f
                    val radius = minOf(cellW, cellH) * .15f
                    canvas.drawRoundRect(
                        column * cellW + insetX, row * cellH + insetY,
                        (column + 1) * cellW - insetX, (row + 1) * cellH - insetY,
                        radius, radius, paint
                    )
                }
                if (isToday) {
                    paint.color = Color.rgb(52, 83, 200)
                    canvas.drawCircle(x, y, minOf(cellW, cellH) * .28f, paint)
                }
                paint.textSize = (cellH * .34f).coerceAtMost(42f)
                paint.color = when { isToday -> Color.WHITE; day.month != month.month -> Color.rgb(136, 145, 165); else -> Color.rgb(24, 35, 58) }
                drawCentered(canvas, day.dayOfMonth.toString(), x, y, paint)
                if (day.month == month.month && day.dayOfMonth in eventDays) {
                    paint.color = if (isToday) Color.WHITE else Color.rgb(52, 83, 200)
                    canvas.drawCircle(x, y + cellH * .31f, minOf(cellW, cellH) * .045f, paint)
                }
            }
            return bitmap
        }

        private fun drawCentered(canvas: Canvas, text: String, x: Float, y: Float, paint: Paint) {
            val metrics = paint.fontMetrics
            canvas.drawText(text, x, y - (metrics.ascent + metrics.descent) / 2f, paint)
        }
    }
}
