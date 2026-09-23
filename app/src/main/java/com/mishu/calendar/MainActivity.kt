package com.mishu.calendar

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

private val Accent = Color(0xFFFF385C)
private val Ink = Color(0xFF222222)
private val Muted = Color(0xFF6A6A6A)
private val Soft = Color(0xFFF7F7F7)
private const val MAX_CHAT_ATTACHMENTS = 4
enum class CalendarMode(val label: String) { DAY("日"), WEEK("周"), MONTH("月"), YEAR("年") }

class CalendarViewModel(application: Application) : AndroidViewModel(application) {
    private val store = EventStore(application)
    var events by mutableStateOf(store.load()); private set
    var selectedDate by mutableStateOf(LocalDate.now())
    var mode by mutableStateOf(CalendarMode.DAY)
    var preview by mutableStateOf<List<CalendarEvent>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var chatLoading by mutableStateOf(false); private set
    var chatMessages by mutableStateOf(listOf(ChatMessage("assistant", "告诉我你想安排什么吧，比如“周五下午三点和小林喝咖啡”。"))); private set
    var pendingChatAttachments by mutableStateOf<List<ChatAttachment>>(emptyList()); private set
    var error by mutableStateOf<String?>(null); private set
    var settings by mutableStateOf(store.settings()); private set

    fun importScheduleFile(uri: Uri) = viewModelScope.launch {
        loading = true; error = null
        runCatching { AiScheduleClient(getApplication()).extract(uri, settings) }
            .onSuccess { preview = it; if (it.isEmpty()) error = "文件中没有识别到日程" }
            .onFailure {
                Log.e("MishuCalendar", "Schedule file import failed", it)
                error = "识别失败：${it.message?.trim().takeUnless(String?::isNullOrBlank) ?: it.javaClass.simpleName}"
            }
        loading = false
    }
    fun confirmPreview() {
        val existingKeys = events.mapTo(mutableSetOf()) { "${it.title}-${it.start}" }
        val newEvents = preview.filter { existingKeys.add("${it.title}-${it.start}") }
        events = (events + newEvents).sortedBy { it.start }
        store.save(events); newEvents.forEach { scheduleReminder(getApplication(), it) }
        CalendarWidgetProvider.updateAll(getApplication()); preview = emptyList()
    }
    fun dismissPreview() { preview = emptyList() }
    fun deleteEvent(event: CalendarEvent) {
        if (events.none { it.id == event.id }) return
        cancelReminder(getApplication(), event)
        events = events.filterNot { it.id == event.id }
        store.save(events)
        CalendarWidgetProvider.updateAll(getApplication())
    }
    fun deleteAllEvents() {
        events.forEach { cancelReminder(getApplication(), it) }
        events = emptyList()
        store.save(events)
        CalendarWidgetProvider.updateAll(getApplication())
    }
    fun addChatAttachments(uris: List<Uri>) {
        val existing = pendingChatAttachments.map { it.uri }.toSet()
        val newUris = uris.distinct().filterNot(existing::contains)
        val available = (MAX_CHAT_ATTACHMENTS - pendingChatAttachments.size).coerceAtLeast(0)
        if (newUris.size > available) error = "一次最多添加 $MAX_CHAT_ATTACHMENTS 个图片或 PDF 文件"
        val resolver = getApplication<Application>().contentResolver
        val added = newUris.take(available).map { uri ->
            runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: if (resolver.getType(uri) == "application/pdf") "PDF 文件" else "图片"
            ChatAttachment(uri, name)
        }
        pendingChatAttachments = pendingChatAttachments + added
    }
    fun removeChatAttachment(attachment: ChatAttachment) {
        pendingChatAttachments = pendingChatAttachments - attachment
    }
    fun sendChat(text: String) = viewModelScope.launch {
        if ((text.isBlank() && pendingChatAttachments.isEmpty()) || chatLoading) return@launch
        val message = ChatMessage(
            role = "user",
            text = text.trim().ifBlank { "请阅读并说明附件内容。" },
            attachments = pendingChatAttachments
        )
        pendingChatAttachments = emptyList()
        chatMessages = chatMessages + message
        chatLoading = true
        runCatching { AiScheduleClient(getApplication()).talk(chatMessages, settings, events) }
            .onSuccess { reply ->
                chatMessages = chatMessages + ChatMessage("assistant", reply.text)
                if (reply.events.isNotEmpty()) preview = reply.events.distinctBy { "${it.title}-${it.start}" }
            }
            .onFailure {
                Log.e("MishuCalendar", "Chat request failed", it)
                val reason = it.message?.trim().takeUnless(String?::isNullOrBlank) ?: it.javaClass.simpleName
                chatMessages = chatMessages + ChatMessage("assistant", "刚才没有处理好：$reason")
            }
        chatLoading = false
    }
    fun clearChat() {
        chatMessages = listOf(ChatMessage("assistant", "新的安排或文件，想从哪里开始？"))
        pendingChatAttachments = emptyList()
    }
    fun clearError() { error = null }
    fun updateSettings(value: ModelSettings) { settings = value; store.saveSettings(value) }
    fun today() { selectedDate = LocalDate.now() }
    fun move(delta: Long) { selectedDate = when (mode) {
        CalendarMode.DAY -> selectedDate.plusDays(delta); CalendarMode.WEEK -> selectedDate.plusWeeks(delta)
        CalendarMode.MONTH -> selectedDate.plusMonths(delta); CalendarMode.YEAR -> selectedDate.plusYears(delta)
    } }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 33 && ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
        setContent { MishuTheme { CalendarApp() } }
    }
}

@Composable private fun MishuTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = lightColorScheme(primary = Accent, background = Color.White, surface = Color.White,
        onPrimary = Color.White, onBackground = Ink, onSurface = Ink), content = content)
}

@Composable fun CalendarApp(vm: CalendarViewModel = viewModel()) {
    var showSettings by remember { mutableStateOf(false) }
    var showActions by remember { mutableStateOf(false) }
    var showChat by remember { mutableStateOf(false) }
    var showDeleteAll by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<CalendarEvent?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importScheduleFile) }
    val chatAttachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), vm::addChatAttachments)
    LaunchedEffect(vm.preview.isNotEmpty()) { if (vm.preview.isNotEmpty()) showChat = false }
    Scaffold(containerColor = Color.White,
        topBar = { CalendarTopBar(vm, onSettings = { showSettings = true }, onDeleteAll = { showDeleteAll = true }) },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { showActions = true }, containerColor = Accent,
                contentColor = Color.White, icon = { Icon(Icons.Default.AutoAwesome, null) }, text = { Text("AI 排程") })
        }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ModeTabs(vm.mode) { vm.mode = it }
            when (vm.mode) {
                CalendarMode.DAY -> DayView(vm.selectedDate, vm.events) { deleteTarget = it }
                CalendarMode.WEEK -> WeekView(vm.selectedDate, vm.events) { vm.selectedDate = it; vm.mode = CalendarMode.DAY }
                CalendarMode.MONTH -> MonthView(vm.selectedDate, vm.events) { vm.selectedDate = it; vm.mode = CalendarMode.DAY }
                CalendarMode.YEAR -> YearView(vm.selectedDate, vm.events) { vm.selectedDate = it; vm.mode = CalendarMode.MONTH }
            }
        }
    }
    if (vm.loading) LoadingDialog()
    if (vm.preview.isNotEmpty()) PreviewDialog(vm.preview, vm::confirmPreview, vm::dismissPreview)
    vm.error?.let { ErrorDialog(it, vm::clearError) }
    if (showSettings) SettingsDialog(vm.settings, { vm.updateSettings(it); showSettings = false }, { showSettings = false })
    if (showActions) ScheduleActionsDialog(
        file = { showActions = false; picker.launch(arrayOf("image/*", "application/pdf")) },
        chat = { showActions = false; showChat = true },
        dismiss = { showActions = false }
    )
    if (showChat) ChatScheduleDialog(
        messages = vm.chatMessages,
        attachments = vm.pendingChatAttachments,
        loading = vm.chatLoading,
        attach = { chatAttachmentPicker.launch(arrayOf("image/*", "application/pdf")) },
        removeAttachment = vm::removeChatAttachment,
        send = vm::sendChat,
        clear = vm::clearChat,
        dismiss = { showChat = false }
    )
    deleteTarget?.let { event ->
        DeleteEventDialog(
            event = event,
            confirm = { vm.deleteEvent(event); deleteTarget = null },
            dismiss = { deleteTarget = null }
        )
    }
    if (showDeleteAll) DeleteAllEventsDialog(
        count = vm.events.size,
        confirm = { vm.deleteAllEvents(); showDeleteAll = false },
        dismiss = { showDeleteAll = false }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun CalendarTopBar(vm: CalendarViewModel, onSettings: () -> Unit, onDeleteAll: () -> Unit) {
    TopAppBar(title = {
        Column { Text(titleFor(vm.selectedDate, vm.mode), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Text(if (vm.selectedDate == LocalDate.now()) "今天" else vm.selectedDate.format(DateTimeFormatter.ofPattern("EEEE", Locale.CHINA)), color = Muted, fontSize = 12.sp) }
    }, navigationIcon = { IconButton(vm::today) { Icon(Icons.Default.Today, "回到今天") } }, actions = {
        IconButton({ vm.move(-1) }) { Icon(Icons.Default.ChevronLeft, "上一个") }
        IconButton({ vm.move(1) }) { Icon(Icons.Default.ChevronRight, "下一个") }
        IconButton(onDeleteAll, enabled = vm.events.isNotEmpty()) { Icon(Icons.Default.DeleteSweep, "删除全部日程") }
        IconButton(onSettings) { Icon(Icons.Default.Settings, "模型设置") }
    }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White))
}

private fun titleFor(date: LocalDate, mode: CalendarMode) = when (mode) {
    CalendarMode.DAY -> date.format(DateTimeFormatter.ofPattern("M月d日")); CalendarMode.WEEK -> "${date.monthValue}月 · 第${date.get(java.time.temporal.WeekFields.ISO.weekOfWeekBasedYear())}周"
    CalendarMode.MONTH -> date.format(DateTimeFormatter.ofPattern("yyyy年 M月")); CalendarMode.YEAR -> "${date.year}年"
}

@Composable private fun ModeTabs(selected: CalendarMode, onSelect: (CalendarMode) -> Unit) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().background(Soft, RoundedCornerShape(999.dp)).padding(4.dp)) {
        CalendarMode.entries.forEach { mode ->
            Box(Modifier.weight(1f).background(if (selected == mode) Color.White else Color.Transparent, RoundedCornerShape(999.dp))
                .clickable { onSelect(mode) }.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                Text(mode.label, fontWeight = if (selected == mode) FontWeight.SemiBold else FontWeight.Normal, color = if (selected == mode) Ink else Muted)
            }
        }
    }
}

@Composable private fun DayView(date: LocalDate, events: List<CalendarEvent>, delete: (CalendarEvent) -> Unit) {
    val dayEvents = events.filter { it.start.toLocalDate() == date }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 100.dp)) {
        if (dayEvents.isEmpty()) item { EmptyState("今天还没有安排", "点“图片 / PDF 排程”，把截图、邀请函或 PDF 交给小秘") }
        items(dayEvents, key = { it.id }) { EventCard(it, delete) }
        items((0..23).filter { hour -> dayEvents.none { it.start.hour == hour } }) { hour ->
            Row(Modifier.fillMaxWidth().height(42.dp), verticalAlignment = Alignment.Top) {
                Text("%02d:00".format(hour), color = Muted, fontSize = 11.sp, modifier = Modifier.width(50.dp))
                HorizontalDivider(color = Color(0xFFEBEBEB))
            }
        }
    }
}

@Composable private fun EventCard(event: CalendarEvent, delete: (CalendarEvent) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(event.start.format(DateTimeFormatter.ofPattern("HH:mm")), color = Muted, fontSize = 12.sp, modifier = Modifier.width(50.dp).padding(top = 12.dp))
        Column(Modifier.weight(1f).background(Color(0xFFFFEEF1), RoundedCornerShape(14.dp)).padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(event.title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton(onClick = { delete(event) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.DeleteOutline, "删除 ${event.title}", tint = Muted, modifier = Modifier.size(18.dp))
                }
            }
            Text("${event.start.format(DateTimeFormatter.ofPattern("HH:mm"))} – ${event.end.format(DateTimeFormatter.ofPattern("HH:mm"))}", color = Muted, fontSize = 13.sp)
            if (event.location.isNotBlank()) Text("📍 ${event.location}", color = Muted, fontSize = 13.sp)
            if (event.notes.isNotBlank()) Text(event.notes, color = Muted, fontSize = 13.sp, maxLines = 2)
        }
    }
}

@Composable private fun WeekView(date: LocalDate, events: List<CalendarEvent>, open: (LocalDate) -> Unit) {
    val monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 100.dp)) {
        items((0L..6L).map(monday::plusDays)) { day ->
            val list = events.filter { it.start.toLocalDate() == day }
            Row(Modifier.fillMaxWidth().clickable { open(day) }.padding(vertical = 10.dp)) {
                Column(Modifier.width(58.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.CHINA), color = Muted, fontSize = 12.sp)
                    Box(Modifier.size(36.dp).background(if (day == LocalDate.now()) Accent else Color.Transparent, CircleShape), contentAlignment = Alignment.Center) {
                        Text("${day.dayOfMonth}", color = if (day == LocalDate.now()) Color.White else Ink, fontWeight = FontWeight.SemiBold)
                    }
                }
                Column(Modifier.weight(1f)) { if (list.isEmpty()) Text("空闲", color = Color(0xFFAAAAAA), modifier = Modifier.padding(10.dp))
                    list.forEach { Text("${it.start.format(DateTimeFormatter.ofPattern("HH:mm"))}  ${it.title}", Modifier.fillMaxWidth().padding(10.dp).background(Color(0xFFFFEEF1), RoundedCornerShape(8.dp)).padding(8.dp), fontSize = 13.sp) } }
            }
            HorizontalDivider(color = Color(0xFFEBEBEB))
        }
    }
}

@Composable private fun MonthView(date: LocalDate, events: List<CalendarEvent>, open: (LocalDate) -> Unit) {
    val first = date.withDayOfMonth(1); val start = first.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth()) { listOf("一","二","三","四","五","六","日").forEach { Text(it, Modifier.weight(1f).padding(8.dp), textAlign = TextAlign.Center, color = Muted, fontSize = 12.sp) } }
        repeat(6) { week -> Row(Modifier.fillMaxWidth()) {
            repeat(7) { dow -> val day = start.plusDays((week * 7 + dow).toLong()); val count = events.count { it.start.toLocalDate() == day }
                val cellColor = when {
                    count > 0 -> Color(0xFFFFEEF1)
                    day.month == date.month -> Color(0xFFF7F7F7)
                    else -> Color.Transparent
                }
                Column(Modifier.weight(1f).height(70.dp).padding(3.dp).background(cellColor, RoundedCornerShape(10.dp)).clickable { open(day) }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(30.dp).background(if (day == LocalDate.now()) Accent else Color.Transparent, CircleShape), contentAlignment = Alignment.Center) {
                        Text("${day.dayOfMonth}", color = when { day == LocalDate.now() -> Color.White; day.month != date.month -> Color(0xFFBBBBBB); else -> Ink }, fontSize = 13.sp) }
                    if (count > 0) { Box(Modifier.padding(top = 4.dp).size(6.dp).background(Accent, CircleShape)); Text("${count}项", fontSize = 9.sp, color = Muted) }
                }
            }
        } }
    }
}

@Composable private fun YearView(date: LocalDate, events: List<CalendarEvent>, open: (LocalDate) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 100.dp)) { items((1..12).chunked(3)) { row ->
        Row(Modifier.fillMaxWidth()) { row.forEach { month ->
            val count = events.count { it.start.year == date.year && it.start.monthValue == month }
            Column(Modifier.weight(1f).padding(6.dp).background(Soft, RoundedCornerShape(14.dp)).clickable { open(LocalDate.of(date.year, month, 1)) }.padding(14.dp)) {
                Text("${month}月", fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(14.dp)); Text(if (count == 0) "空闲" else "$count 个行程", color = if (count == 0) Muted else Accent, fontSize = 13.sp)
            }
        }; repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
    } }
}
}

@Composable private fun EmptyState(title: String, subtitle: String) { Column(Modifier.fillMaxWidth().padding(vertical = 58.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Icon(Icons.Default.EventAvailable, null, tint = Accent, modifier = Modifier.size(44.dp)); Spacer(Modifier.height(12.dp)); Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold); Text(subtitle, color = Muted, textAlign = TextAlign.Center, modifier = Modifier.padding(10.dp)) } }

@Composable private fun LoadingDialog() = AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text("小秘正在读取文件…") }, text = { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(28.dp), color = Accent); Spacer(Modifier.width(14.dp)); Text("PDF 会在手机本地读取；模型回应最长等待 $MODEL_RESPONSE_WAIT_MINUTES 分钟。") } })

@Composable private fun ScheduleActionsDialog(file: () -> Unit, chat: () -> Unit, dismiss: () -> Unit) = AlertDialog(
    onDismissRequest = dismiss,
    title = { Text("让小秘帮你排程") },
    text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ScheduleAction(Icons.Default.UploadFile, "图片 / PDF 排程", "上传截图、海报、邀请函或 PDF", file)
        ScheduleAction(Icons.Default.ChatBubble, "对话与文件", "聊天排程，也能上传图片或 PDF 说明", chat)
        Text("两种方式都会先让你确认，再保存并设置 10 分钟前提醒。", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp))
    } },
    confirmButton = {}, dismissButton = { TextButton(dismiss) { Text("取消") } }
)

@Composable private fun ScheduleAction(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(Soft, RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).background(Color(0xFFFFE8ED), CircleShape), contentAlignment = Alignment.Center) { Icon(icon, null, tint = Accent) }
        Spacer(Modifier.width(14.dp)); Column { Text(title, fontWeight = FontWeight.SemiBold); Text(subtitle, color = Muted, fontSize = 13.sp) }
        Spacer(Modifier.weight(1f)); Icon(Icons.Default.ChevronRight, null, tint = Muted)
    }
}

@Composable private fun ChatScheduleDialog(
    messages: List<ChatMessage>,
    attachments: List<ChatAttachment>,
    loading: Boolean,
    attach: () -> Unit,
    removeAttachment: (ChatAttachment) -> Unit,
    send: (String) -> Unit,
    clear: () -> Unit,
    dismiss: () -> Unit
) {
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val canSend = (input.isNotBlank() || attachments.isNotEmpty()) && !loading
    LaunchedEffect(messages.size, loading) { if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex) }
    AlertDialog(onDismissRequest = dismiss,
        title = { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("对话与文件"); Text("可上传图片 / PDF，继续说明或排程", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Normal) }
            IconButton(clear) { Icon(Icons.Default.Refresh, "重新对话") }
        } },
        text = { Column(Modifier.fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxWidth().height(330.dp), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
                items(messages) { message -> ChatBubble(message) }
                if (loading) item { Row(Modifier.background(Soft, RoundedCornerShape(14.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Accent); Spacer(Modifier.width(8.dp)); Text("小秘正在阅读和思考…模型回应最长等待 $MODEL_RESPONSE_WAIT_MINUTES 分钟", color = Muted, fontSize = 13.sp)
                } }
            }
            Spacer(Modifier.height(10.dp))
            attachments.forEach { attachment ->
                InputChip(
                    selected = false,
                    onClick = { removeAttachment(attachment) },
                    label = { Text(attachment.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(if (attachment.name.endsWith(".pdf", true)) Icons.Default.PictureAsPdf else Icons.Default.Image, null, Modifier.size(18.dp)) },
                    trailingIcon = { Icon(Icons.Default.Close, "移除 ${attachment.name}", Modifier.size(16.dp)) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            OutlinedTextField(value = input, onValueChange = { input = it }, modifier = Modifier.fillMaxWidth(), enabled = !loading,
                placeholder = { Text("例如：说明这份 PDF，或把时间排进日历") }, maxLines = 3, shape = RoundedCornerShape(14.dp),
                leadingIcon = { IconButton(onClick = attach, enabled = !loading && attachments.size < MAX_CHAT_ATTACHMENTS) {
                    Icon(Icons.Default.AttachFile, "添加图片或 PDF", tint = if (!loading) Accent else Muted)
                } },
                trailingIcon = { IconButton(onClick = { val text = input; input = ""; send(text) }, enabled = canSend) {
                    Icon(Icons.AutoMirrored.Filled.Send, "发送", tint = if (canSend) Accent else Muted)
                } })
        } },
        confirmButton = {}, dismissButton = { TextButton(dismiss) { Text("关闭") } }
    )
}

@Composable private fun ChatBubble(message: ChatMessage) {
    val user = message.role == "user"
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
        Column(Modifier.widthIn(max = 280.dp).background(if (user) Accent else Soft, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 11.dp)) {
            message.attachments.forEach { attachment ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (attachment.name.endsWith(".pdf", true)) Icons.Default.PictureAsPdf else Icons.Default.Image, null,
                        tint = if (user) Color.White else Accent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(attachment.name, color = if (user) Color.White else Ink, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(5.dp))
            }
            Text(message.text, color = if (user) Color.White else Ink, fontSize = 14.sp)
        }
    }
}

@Composable private fun PreviewDialog(events: List<CalendarEvent>, confirm: () -> Unit, dismiss: () -> Unit) = AlertDialog(onDismissRequest = dismiss,
    title = { Text("确认 AI 排程") }, text = { LazyColumn(Modifier.heightIn(max = 420.dp)) { items(events) { e -> Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) { Text(e.title, fontWeight = FontWeight.SemiBold); Text(e.start.format(DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm")), color = Muted); if(e.location.isNotBlank()) Text(e.location, color = Muted) }; HorizontalDivider() } } },
    confirmButton = { Button(confirm, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text("保存 ${events.size} 项") } }, dismissButton = { TextButton(dismiss) { Text("取消") } })

@Composable private fun DeleteEventDialog(event: CalendarEvent, confirm: () -> Unit, dismiss: () -> Unit) = AlertDialog(
    onDismissRequest = dismiss,
    title = { Text("删除这项日程？") },
    text = { Text("${event.start.format(DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm"))} · ${event.title}\n删除后也会取消对应提醒。") },
    confirmButton = { Button(confirm, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text("删除") } },
    dismissButton = { TextButton(dismiss) { Text("保留") } }
)

@Composable private fun DeleteAllEventsDialog(count: Int, confirm: () -> Unit, dismiss: () -> Unit) = AlertDialog(
    onDismissRequest = dismiss,
    title = { Text("删除全部日程？") },
    text = { Text("将永久删除当前保存的 $count 项日程，并取消它们的提醒。此操作无法撤销。") },
    confirmButton = { Button(confirm, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text("全部删除") } },
    dismissButton = { TextButton(dismiss) { Text("取消") } }
)

@Composable private fun ErrorDialog(message: String, dismiss: () -> Unit) = AlertDialog(onDismissRequest = dismiss, title = { Text("没有排好") }, text = { Text(message) }, confirmButton = { TextButton(dismiss) { Text("知道了") } })

@Composable private fun SettingsDialog(initial: ModelSettings, save: (ModelSettings) -> Unit, dismiss: () -> Unit) {
    var url by remember { mutableStateOf(initial.baseUrl) }; var model by remember { mutableStateOf(initial.model) }; var key by remember { mutableStateOf(initial.apiKey) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("AI 模型设置") }, text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(url, { url = it }, label = { Text("服务地址") }, singleLine = true)
        OutlinedTextField(model, { model = it }, label = { Text("视觉模型") }, singleLine = true)
        OutlinedTextField(key, { key = it }, label = { Text("API Key（Ollama 留空）") }, singleLine = true)
        Text("Ollama 会在每次识别后以 keep_alive: 0 自动释放模型。真机需填写电脑的局域网 IP。", color = Muted, fontSize = 12.sp)
    } }, confirmButton = { Button({ save(ModelSettings(url, model, key)) }, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text("保存") } }, dismissButton = { TextButton(dismiss) { Text("取消") } })
}
