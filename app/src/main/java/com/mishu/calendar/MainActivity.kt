package com.mishu.calendar

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.LocalDate

private const val MAX_CHAT_ATTACHMENTS = 4
enum class CalendarMode(val label: String) { DAY("日"), WEEK("周"), MONTH("月"), YEAR("年") }

class CalendarViewModel(application: Application) : AndroidViewModel(application) {
    private val store = EventStore(application)
    private var importJob: Job? = null
    private var importClient: AiScheduleClient? = null
    var events by mutableStateOf(store.load()); private set
    var selectedDate by mutableStateOf(LocalDate.now())
    var mode by mutableStateOf(CalendarMode.DAY)
    var preview by mutableStateOf<List<CalendarEvent>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var chatLoading by mutableStateOf(false); private set
    var chatMessages by mutableStateOf(listOf(ChatMessage("assistant", "你好！我是小秘。告诉我想安排什么，也可以附上图片或 PDF。"))); private set
    var pendingChatAttachments by mutableStateOf<List<ChatAttachment>>(emptyList()); private set
    var error by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set
    var settings by mutableStateOf(store.settings()); private set

    fun importScheduleFile(uri: Uri) {
        cancelImport()
        error = null
        loading = true
        val client = AiScheduleClient(getApplication())
        importClient = client
        importJob = viewModelScope.launch {
            try {
                val result = client.extract(uri, settings)
                if (importClient === client) {
                    offerPreview(result)
                    if (result.isEmpty()) error = "文件中没有识别到日程。可以换一张更清晰的截图，或用对话补充日期和时间。"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (importClient === client) {
                    Log.w("MishuCalendar", "Schedule file import failed: ${failure.javaClass.simpleName}")
                    error = "读取失败：${safeReason(failure)}"
                }
            } finally {
                if (importClient === client) {
                    loading = false
                    importClient = null
                    importJob = null
                }
            }
        }
    }

    fun cancelImport() {
        val client = importClient
        val job = importJob
        importClient = null
        importJob = null
        loading = false
        job?.cancel()
        client?.cancel()
    }

    private fun offerPreview(candidates: List<CalendarEvent>) {
        val keys = events.mapTo(mutableSetOf()) { it.title.trim() to it.start }
        preview = candidates.sortedBy { it.start }.filter { keys.add(it.title.trim() to it.start) }
        if (candidates.isNotEmpty() && preview.isEmpty()) notice = "这些日程已保存，没有重复添加。"
    }

    fun confirmPreview() {
        if (preview.isEmpty()) return
        val keys = events.mapTo(mutableSetOf()) { it.title.trim() to it.start }
        val newEvents = preview.filter { keys.add(it.title.trim() to it.start) }
        events = (events + newEvents).sortedBy { it.start }
        store.save(events)
        newEvents.forEach { scheduleReminder(getApplication(), it) }
        CalendarWidgetProvider.updateAll(getApplication())
        preview = emptyList()
        if (newEvents.isNotEmpty()) {
            selectedDate = newEvents.first().start.toLocalDate()
            mode = CalendarMode.DAY
            notice = "已保存 ${newEvents.size} 项日程。"
        } else notice = "这些日程已保存，没有重复添加。"
    }

    fun dismissPreview() { preview = emptyList() }

    fun deleteEvent(event: CalendarEvent) {
        if (events.none { it.id == event.id }) return
        cancelReminder(getApplication(), event)
        events = events.filterNot { it.id == event.id }
        store.save(events)
        CalendarWidgetProvider.updateAll(getApplication())
        notice = "已删除日程。"
    }

    fun deleteAllEvents() {
        if (events.isEmpty()) return
        events.forEach { cancelReminder(getApplication(), it) }
        events = emptyList()
        store.save(events)
        CalendarWidgetProvider.updateAll(getApplication())
        notice = "已删除全部日程。"
    }

    fun addChatAttachments(uris: List<Uri>) {
        if (chatLoading) return
        val existing = pendingChatAttachments.mapTo(hashSetOf()) { it.uri }
        val newUris = uris.distinct().filterNot(existing::contains)
        val available = (MAX_CHAT_ATTACHMENTS - pendingChatAttachments.size).coerceAtLeast(0)
        if (newUris.size > available) error = "一次最多添加 $MAX_CHAT_ATTACHMENTS 个图片或 PDF 文件。"
        val resolver = getApplication<Application>().contentResolver
        val added = newUris.take(available).map { uri ->
            // The attachment is used only in this live conversation; no persistent URI grant is needed.
            val display = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull()
            val mime = runCatching { resolver.getType(uri) }.getOrNull()
            val name = display?.takeIf { it.isNotBlank() } ?: if (mime == "application/pdf") "附件.pdf" else "图片"
            ChatAttachment(uri, name)
        }
        pendingChatAttachments = pendingChatAttachments + added
    }

    fun removeChatAttachment(attachment: ChatAttachment) {
        pendingChatAttachments = pendingChatAttachments - attachment
    }

    fun sendChat(text: String) = viewModelScope.launch {
        if ((text.isBlank() && pendingChatAttachments.isEmpty()) || chatLoading) return@launch
        val message = ChatMessage("user", text.trim().ifBlank { "请阅读并说明附件内容。" }, pendingChatAttachments)
        pendingChatAttachments = emptyList()
        chatMessages = chatMessages + message
        chatLoading = true
        try {
            val reply = AiScheduleClient(getApplication()).talk(chatMessages, settings, events)
            chatMessages = chatMessages + ChatMessage("assistant", reply.text)
            if (reply.events.isNotEmpty()) offerPreview(reply.events)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("MishuCalendar", "Schedule chat failed: ${failure.javaClass.simpleName}")
            chatMessages = chatMessages + ChatMessage("assistant", "这次没有处理成功：${safeReason(failure)}")
        } finally {
            chatLoading = false
        }
    }

    private fun safeReason(failure: Exception): String {
        val reason = failure.message?.trim().orEmpty()
        return when {
            failure is java.net.SocketTimeoutException -> "模型请求超时。请检查服务后重试。"
            failure is java.net.ConnectException || failure is java.net.UnknownHostException -> "无法连接模型服务。请检查地址、网络和服务状态。"
            reason.startsWith("模型请求失败") -> reason.take(100)
            failure is java.io.IOException -> "无法读取选定文件或连接模型服务。"
            else -> "请检查文件和模型设置，然后重试。"
        }
    }

    fun clearChat() {
        if (chatLoading) return
        chatMessages = listOf(ChatMessage("assistant", "新的安排或文件，想从哪里开始？"))
        pendingChatAttachments = emptyList()
    }

    fun clearError() { error = null }
    fun clearNotice(message: String) { if (notice == message) notice = null }
    fun updateSettings(value: ModelSettings) { settings = value; store.saveSettings(value) }
    fun today() { selectedDate = LocalDate.now() }

    fun move(delta: Long) {
        selectedDate = when (mode) {
            CalendarMode.DAY -> selectedDate.plusDays(delta)
            CalendarMode.WEEK -> selectedDate.plusWeeks(delta)
            CalendarMode.MONTH -> selectedDate.plusMonths(delta)
            CalendarMode.YEAR -> selectedDate.plusYears(delta)
        }
    }

    override fun onCleared() {
        importClient?.cancel()
        super.onCleared()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
        setContent { MishuTheme { CalendarApp() } }
    }
}
