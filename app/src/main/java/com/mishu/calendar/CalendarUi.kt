package com.mishu.calendar

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.viewmodel.compose.viewModel
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

private val Paper = Color(0xFFFAF8F3)
private val Ink = Color(0xFF18233A)
private val Muted = Color(0xFF58647B)
private val Accent = Color(0xFF3453C8)
private val Wash = Color(0xFFE8EDFF)
private val Line = Color(0xFFE2E4EE)
private val White = Color.White
private val Danger = Color(0xFFB12B4A)
private val DangerWash = Color(0xFFF9E5EB)
private val Shape = RoundedCornerShape(14.dp)
private val DialogShape = RoundedCornerShape(22.dp)
private val Clock = DateTimeFormatter.ofPattern("HH:mm")
private val FullDate = DateTimeFormatter.ofPattern("yyyy年M月d日")
private val DateAndTime = DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm")
private val Weekday = DateTimeFormatter.ofPattern("EEEE", Locale.SIMPLIFIED_CHINESE)
private val WeekLabels = listOf("一", "二", "三", "四", "五", "六", "日")

@Composable internal fun MishuTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Accent, onPrimary = White, primaryContainer = Wash, onPrimaryContainer = Ink,
            background = Paper, onBackground = Ink, surface = White, onSurface = Ink,
            onSurfaceVariant = Muted, outline = Color(0xFF8A96AD), outlineVariant = Line,
            error = Danger, errorContainer = DangerWash, onErrorContainer = Danger
        ), content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun CalendarApp(vm: CalendarViewModel = viewModel()) {
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showActions by rememberSaveable { mutableStateOf(false) }
    var showChat by rememberSaveable { mutableStateOf(false) }
    var showDeleteAll by rememberSaveable { mutableStateOf(false) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var calendarMenu by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importScheduleFile) }
    val chatPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), vm::addChatAttachments)
    val types = arrayOf("image/*", "application/pdf")

    LaunchedEffect(vm.notice) {
        vm.notice?.let { message ->
            snackbar.showSnackbar(message)
            vm.clearNotice(message)
        }
    }
    BackHandler(showChat) { showChat = false }

    if (showChat) {
        ChatScreen(
            messages = vm.chatMessages, attachments = vm.pendingChatAttachments, loading = vm.chatLoading,
            attach = { chatPicker.launch(types) }, remove = vm::removeChatAttachment, send = vm::sendChat,
            clear = vm::clearChat, back = { showChat = false }, snackbar = snackbar
        )
    } else {
        Scaffold(
            containerColor = Paper,
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                TopAppBar(
                    title = { Row(verticalAlignment = Alignment.CenterVertically) {
                        Mark(Icons.Default.CalendarMonth, modifier = Modifier.size(34.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("小秘日历", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    } },
                    actions = {
                        IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, "模型设置") }
                        Box {
                            IconButton(onClick = { calendarMenu = true }) { Icon(Icons.Default.MoreVert, "日历选项") }
                            DropdownMenu(expanded = calendarMenu, onDismissRequest = { calendarMenu = false }) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Default.DeleteSweep, null) },
                                    text = { Text("删除全部日程") },
                                    enabled = vm.events.isNotEmpty(),
                                    onClick = { calendarMenu = false; showDeleteAll = true }
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Paper, titleContentColor = Ink)
                )
            },
            bottomBar = {
                Surface(color = Paper) {
                    Button(
                        onClick = { showActions = true },
                        shape = Shape,
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp).heightIn(min = 54.dp)
                    ) {
                        Icon(Icons.Default.AutoAwesome, null)
                        Spacer(Modifier.width(9.dp))
                        Text("AI 排程", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                DateDeck(vm.selectedDate, vm.mode, vm::today, { vm.move(-1) }, { vm.move(1) })
                ModeTabs(vm.mode) { vm.mode = it }
                when (vm.mode) {
                    CalendarMode.DAY -> DayView(vm.selectedDate, vm.events) { deleteId = it.id }
                    CalendarMode.WEEK -> WeekView(vm.selectedDate, vm.events) { vm.selectedDate = it; vm.mode = CalendarMode.DAY }
                    CalendarMode.MONTH -> MonthView(vm.selectedDate, vm.events) { vm.selectedDate = it; vm.mode = CalendarMode.DAY }
                    CalendarMode.YEAR -> YearView(vm.selectedDate, vm.events) { vm.selectedDate = it; vm.mode = CalendarMode.MONTH }
                }
            }
        }
    }

    if (showActions) ModalBottomSheet(
        onDismissRequest = { showActions = false }, containerColor = White
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Mark(Icons.Default.AutoAwesome)
                Spacer(Modifier.width(10.dp))
                Text("AI 排程", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = { showActions = false }) { Icon(Icons.Default.Close, "关闭排程选项") }
            }
            Hint(Icons.Default.Info, "结果会先预览，再由你决定是否保存。已保存的日程可在开始前 10 分钟提醒。")
            ActionRow(Icons.Default.UploadFile, "图片 / PDF 排程", "从截图、邀请函或 PDF 提取时间") { showActions = false; picker.launch(types) }
            ActionRow(Icons.Default.ChatBubbleOutline, "对话与文件", "用文字说明需求，也可添加图片或 PDF") { showActions = false; showChat = true }
        }
    }
    if (vm.loading) LoadingDialog(vm::cancelImport)
    if (vm.preview.isNotEmpty()) PreviewDialog(vm.preview, vm::confirmPreview, vm::dismissPreview)
    vm.error?.let { ErrorDialog(it, vm::clearError) }
    if (showSettings) SettingsDialog(vm.settings, { vm.updateSettings(it); showSettings = false }, { showSettings = false })
    deleteId?.let { requestedId ->
        vm.events.firstOrNull { it.id == requestedId }?.let { event ->
            DeleteDialog(false, "「${event.title}」\n${event.start.format(DateAndTime)}\n删除后也会取消对应提醒。", {
                vm.deleteEvent(event); deleteId = null
            }) { deleteId = null }
        }
    }
    if (showDeleteAll) DeleteDialog(true, "将删除当前保存的 ${vm.events.size} 项日程，并取消相关提醒。此操作无法撤销。",
        { vm.deleteAllEvents(); showDeleteAll = false }, { showDeleteAll = false })
}

@Composable private fun DateDeck(date: LocalDate, mode: CalendarMode, today: () -> Unit, previous: () -> Unit, next: () -> Unit) {
    val monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val title = when (mode) {
        CalendarMode.DAY -> "日程 · ${date.format(FullDate)}"
        CalendarMode.WEEK -> "周视图 · ${monday.monthValue}月${monday.dayOfMonth}日 – ${monday.plusDays(6).monthValue}月${monday.plusDays(6).dayOfMonth}日"
        CalendarMode.MONTH -> "月视图 · ${date.year}年${date.monthValue}月"
        CalendarMode.YEAR -> "年视图 · ${date.year}年"
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalDivider(color = Line)
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 13.dp, bottom = 2.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = previous) { Icon(Icons.Default.ChevronLeft, "上一个${mode.label}") }
            OutlinedButton(onClick = today, shape = Shape, modifier = Modifier.padding(horizontal = 10.dp)) { Text("今天") }
            IconButton(onClick = next) { Icon(Icons.Default.ChevronRight, "下一个${mode.label}") }
        }
    }
}

@Composable private fun ModeTabs(selected: CalendarMode, onSelect: (CalendarMode) -> Unit) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()
        .clip(Shape).background(Color(0xFFEEEFF4)).padding(3.dp)) {
        CalendarMode.entries.forEach { mode ->
            val active = selected == mode
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(11.dp))
                .background(if (active) Wash else Color.Transparent)
                .selectable(selected = active, role = Role.Tab, onClick = { onSelect(mode) }),
                contentAlignment = Alignment.Center) {
                Text(mode.label, color = if (active) Accent else Ink,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

@Composable private fun DayView(date: LocalDate, events: List<CalendarEvent>, delete: (CalendarEvent) -> Unit) {
    val itemsForDay = remember(date, events) { events.filter { it.start.toLocalDate() == date }.sortedBy { it.start } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 15.dp, 16.dp, 12.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)) {
        if (itemsForDay.isEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().padding(top = 52.dp, bottom = 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Mark(Icons.Default.EventAvailable, Modifier.size(96.dp), 44, CircleShape)
                    Spacer(Modifier.height(20.dp))
                    Text("这一天没有日程", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("你可以用 AI 排程添加日程，或切换视图查看其他日期。", color = Muted,
                        textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 270.dp))
                }
            }
        } else {
            item {
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("${date.year}年${date.monthValue}月", fontSize = 12.sp, color = Muted)
                        Text(date.format(Weekday), fontSize = 12.sp, color = Muted)
                    }
                    Spacer(Modifier.width(10.dp))
                    Text("${date.dayOfMonth}日", fontSize = 33.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    Text("${itemsForDay.size} 个日程", fontSize = 13.sp, color = Muted)
                }
            }
            items(itemsForDay, key = { it.id }) { event -> EventRow(event) { delete(event) } }
        }
    }
}

@Composable private fun EventRow(event: CalendarEvent, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(event.start.format(Clock), modifier = Modifier.width(56.dp).padding(top = 15.dp),
            fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.weight(1f).height(IntrinsicSize.Min).clip(Shape).background(Wash)) {
            Box(Modifier.width(5.dp).fillMaxHeight().background(Accent))
            Column(Modifier.weight(1f).padding(start = 11.dp, top = 11.dp, bottom = 11.dp)) {
                Text(event.title, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("${event.start.format(Clock)} – ${event.end.format(Clock)}", color = Muted, fontSize = 12.sp)
                if (event.location.isNotBlank()) Labelled(Icons.Default.LocationOn, event.location)
                if (event.notes.isNotBlank()) Text(event.notes, color = Muted, fontSize = 13.sp)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "日程选项：${event.title}") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = Danger) },
                        text = { Text("删除这项日程") }, onClick = { menu = false; delete() })
                }
            }
        }
    }
}

@Composable private fun WeekView(date: LocalDate, events: List<CalendarEvent>, open: (LocalDate) -> Unit) {
    val monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val grouped = remember(events) { events.groupBy { it.start.toLocalDate() } }
    LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 12.dp)) {
        items((0L..6L).map(monday::plusDays)) { day ->
            val today = day == LocalDate.now()
            val daily = grouped[day].orEmpty()
            Row(Modifier.fillMaxWidth().clip(Shape).clickable(role = Role.Button) { open(day) }
                .heightIn(min = 54.dp).padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(95.dp).clip(Shape).background(if (today) Accent else Color.Transparent)
                    .padding(horizontal = 9.dp, vertical = 6.dp)) {
                    Text("${day.monthValue}月${day.dayOfMonth}日", fontWeight = FontWeight.SemiBold, color = if (today) White else Ink)
                    Text(day.format(Weekday), fontSize = 12.sp, color = if (today) White else Muted)
                }
                Spacer(Modifier.width(7.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (daily.isEmpty()) Text("空闲", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 10.dp))
                    daily.forEach { event ->
                        Text("${event.start.format(Clock)}  ${event.title}", Modifier.fillMaxWidth().clip(Shape)
                            .background(Wash).padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 13.sp)
                    }
                }
            }
            HorizontalDivider(color = Line)
        }
    }
}

@Composable private fun MonthView(date: LocalDate, events: List<CalendarEvent>, open: (LocalDate) -> Unit) {
    val month = YearMonth.from(date)
    val first = month.atDay(1)
    val start = first.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val rows = ((first.dayOfWeek.value - 1 + month.lengthOfMonth() + 6) / 7)
    val counts = remember(events) { events.groupingBy { it.start.toLocalDate() }.eachCount() }
    val thisMonth = counts.filterKeys { YearMonth.from(it) == month }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        PeriodSummary("${date.year}年${date.monthValue}月", "共 ${thisMonth.values.sum()} 个日程")
        Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp)) {
            WeekLabels.forEach { Text(it, Modifier.weight(1f), textAlign = TextAlign.Center, color = Muted, fontSize = 13.sp) }
        }
        Column(Modifier.fillMaxWidth().clip(Shape).background(White).border(1.dp, Line, Shape)) {
            repeat(rows) { week ->
                Row(Modifier.fillMaxWidth()) {
                    repeat(7) { col ->
                        val day = start.plusDays((week * 7 + col).toLong())
                        val today = day == LocalDate.now()
                        val count = counts[day] ?: 0
                        Column(Modifier.weight(1f).heightIn(min = 52.dp).clip(Shape)
                            .semantics { contentDescription = "${day.format(FullDate)}，$count 个日程" }
                            .clickable(role = Role.Button) { open(day) }.padding(top = 5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(31.dp).clip(CircleShape).background(if (today) Accent else Color.Transparent),
                                contentAlignment = Alignment.Center) {
                                Text("${day.dayOfMonth}", fontSize = 14.sp,
                                    color = if (today) White else if (YearMonth.from(day) == month) Ink else Muted)
                            }
                            if (count > 0) Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                repeat(count.coerceAtMost(3)) { Box(Modifier.size(4.dp).background(Accent, CircleShape)) }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Hint(Icons.Default.CalendarToday, "有日程的日期共 ${thisMonth.size} 天。点击日期查看当天安排。")
    }
}

@Composable private fun YearView(date: LocalDate, events: List<CalendarEvent>, open: (LocalDate) -> Unit) {
    val counts = remember(date.year, events) { events.filter { it.start.year == date.year }.groupingBy { it.start.monthValue }.eachCount() }
    LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { PeriodSummary("${date.year}年", "全年共 ${counts.values.sum()} 个日程") }
        items((1..12).chunked(3)) { months ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                months.forEach { month ->
                    val selected = date.monthValue == month
                    Column(Modifier.weight(1f).heightIn(min = 73.dp).clip(Shape)
                        .background(if (selected) Wash else White).border(1.dp, if (selected) Accent else Line, Shape)
                        .clickable(role = Role.Button) { open(LocalDate.of(date.year, month, 1)) }.padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("${month}月", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Spacer(Modifier.height(4.dp))
                        Text("${counts[month] ?: 0} 个日程", color = Muted, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable private fun PeriodSummary(title: String, count: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Text(count, fontSize = 13.sp, color = Muted)
    }
}

@Composable private fun Mark(icon: ImageVector, modifier: Modifier = Modifier.size(42.dp), size: Int = 22,
                            shape: androidx.compose.ui.graphics.Shape = Shape, tint: Color = Accent, bg: Color = Wash) {
    Box(modifier.clip(shape).background(bg), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(size.dp))
    }
}

@Composable private fun Hint(icon: ImageVector, text: String, danger: Boolean = false) {
    Row(Modifier.fillMaxWidth().clip(Shape).background(if (danger) DangerWash else Wash).padding(11.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (danger) Danger else Accent, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, color = if (danger) Danger else Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
    }
}

@Composable private fun ActionRow(icon: ImageVector, title: String, subtitle: String, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(Shape).border(1.dp, Line, Shape).clickable(role = Role.Button, onClick = click).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Mark(icon)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(subtitle, fontSize = 13.sp, color = Muted)
        }
        Icon(Icons.Default.ChevronRight, null, tint = Muted)
    }
}

@Composable private fun Labelled(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(top = 3.dp)) {
        Icon(icon, null, tint = Muted, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(5.dp))
        Text(text, color = Muted, fontSize = 13.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ChatScreen(messages: List<ChatMessage>, attachments: List<ChatAttachment>, loading: Boolean,
                                   attach: () -> Unit, remove: (ChatAttachment) -> Unit, send: (String) -> Unit,
                                   clear: () -> Unit, back: () -> Unit, snackbar: SnackbarHostState) {
    var input by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    val canSend = !loading && (input.isNotBlank() || attachments.isNotEmpty())
    LaunchedEffect(messages.size, loading) {
        if (messages.isNotEmpty() || loading) list.scrollToItem((messages.lastIndex + if (loading) 1 else 0).coerceAtLeast(0))
    }
    Scaffold(
        containerColor = Paper, snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(title = { Text("对话与文件", fontSize = 20.sp, fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回日历") } },
                actions = {
                    TextButton(onClick = { clear(); input = "" }, enabled = !loading) {
                        Icon(Icons.Default.Refresh, "重新对话"); Spacer(Modifier.width(4.dp)); Text("重置")
                    }
                }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Paper))
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            HorizontalDivider(color = Line)
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(messages) { message ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.role == "user") Arrangement.End else Arrangement.Start) {
                        val user = message.role == "user"
                        if (!user) { Mark(Icons.Default.SmartToy, Modifier.size(35.dp), 19, CircleShape); Spacer(Modifier.width(8.dp)) }
                        Column(Modifier.widthIn(max = 280.dp).clip(Shape).background(if (user) Accent else White)
                            .border(1.dp, if (user) Accent else Line, Shape).padding(12.dp)) {
                            Text(message.text, color = if (user) White else Ink, lineHeight = 21.sp)
                            message.attachments.forEach { file ->
                                Spacer(Modifier.height(6.dp))
                                Attachment(file, null)
                            }
                        }
                    }
                }
                if (loading) item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Mark(Icons.Default.SmartToy, Modifier.size(35.dp), 19, CircleShape)
                        Spacer(Modifier.width(8.dp))
                        Row(Modifier.clip(Shape).background(White).border(1.dp, Line, Shape).padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("正在阅读和思考…", fontSize = 14.sp)
                        }
                    }
                }
            }
            if (attachments.isNotEmpty()) {
                Column(Modifier.heightIn(max = 124.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    attachments.forEach { file -> Attachment(file) { remove(file) } }
                }
            }
            OutlinedTextField(input, { input = it }, modifier = Modifier.fillMaxWidth().padding(12.dp),
                enabled = !loading, maxLines = 4, shape = Shape,
                placeholder = { Text("输入你的需求，或上传文件…", fontSize = 13.sp) },
                leadingIcon = { IconButton(onClick = attach, enabled = !loading && attachments.size < 4) { Icon(Icons.Default.AttachFile, "添加图片或 PDF") } },
                trailingIcon = { IconButton(onClick = { send(input); input = "" }, enabled = canSend) {
                    Icon(Icons.AutoMirrored.Filled.Send, "发送", tint = if (canSend) Accent else Muted)
                } }
            )
        }
    }
}

@Composable private fun Attachment(file: ChatAttachment, remove: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().clip(Shape).background(Wash).padding(start = 9.dp, end = 6.dp).heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(if (file.name.endsWith(".pdf", true)) Icons.Default.PictureAsPdf else Icons.Default.Image,
            null, tint = Accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(7.dp))
        Text(file.name, color = Ink, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (remove != null) IconButton(onClick = remove) { Icon(Icons.Default.Close, "移除 ${file.name}") }
    }
}

@Composable private fun DialogTitle(icon: ImageVector, title: String, extra: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Mark(icon, Modifier.size(36.dp), 19)
        Spacer(Modifier.width(8.dp))
        Text(title, fontWeight = FontWeight.Bold, fontSize = 19.sp, modifier = Modifier.weight(1f))
        if (extra != null) Text(extra, modifier = Modifier.clip(Shape).background(Wash).padding(horizontal = 8.dp, vertical = 5.dp),
            fontSize = 12.sp, color = Accent)
    }
}

@Composable private fun LoadingDialog(cancel: () -> Unit) = AlertDialog(
    onDismissRequest = cancel, shape = DialogShape, containerColor = White,
    title = { Text("正在读取文件", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontWeight = FontWeight.Bold) },
    text = { Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(Modifier.size(40.dp))
        Spacer(Modifier.height(14.dp))
        Text("PDF 会先在手机解析。需要视觉识别时，相关页面会交给所选模型，单次等待最多 $MODEL_RESPONSE_WAIT_MINUTES 分钟。",
            color = Muted, textAlign = TextAlign.Center)
    } },
    confirmButton = { TextButton(onClick = cancel) { Text("取消") } }
)

@Composable private fun PreviewDialog(events: List<CalendarEvent>, confirm: () -> Unit, dismiss: () -> Unit) = AlertDialog(
    onDismissRequest = dismiss, shape = DialogShape, containerColor = White,
    title = { DialogTitle(Icons.Default.EventAvailable, "确认 AI 排程", "共 ${events.size} 项") },
    text = { LazyColumn(Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("确认时间与地点无误后再保存。", fontSize = 13.sp, color = Muted) }
        items(events, key = { it.id }) { event ->
            Column(Modifier.fillMaxWidth().clip(Shape).background(Wash).padding(11.dp)) {
                Text(event.title, fontWeight = FontWeight.SemiBold)
                Labelled(Icons.Default.Schedule, "${event.start.format(DateAndTime)} – ${event.end.format(Clock)}")
                if (event.location.isNotBlank()) Labelled(Icons.Default.LocationOn, event.location)
                if (event.notes.isNotBlank()) Text(event.notes, color = Muted, fontSize = 13.sp)
            }
        }
    } },
    confirmButton = { Button(confirm, shape = Shape) { Text("保存 ${events.size} 项") } },
    dismissButton = { TextButton(dismiss) { Text("返回") } }
)

@Composable private fun DeleteDialog(all: Boolean, message: String, confirm: () -> Unit, dismiss: () -> Unit) = AlertDialog(
    onDismissRequest = dismiss, shape = DialogShape, containerColor = White,
    icon = { Mark(if (all) Icons.Default.DeleteSweep else Icons.Default.DeleteOutline, tint = Danger, bg = DangerWash) },
    title = { Text(if (all) "删除全部日程？" else "删除这项日程？", fontWeight = FontWeight.Bold) },
    text = { if (all) Hint(Icons.Default.Warning, message, true) else Text(message, color = Muted) },
    confirmButton = { Button(confirm, shape = Shape, colors = ButtonDefaults.buttonColors(containerColor = Danger)) {
        Text(if (all) "全部删除" else "删除")
    } },
    dismissButton = { TextButton(dismiss) { Text(if (all) "取消" else "保留") } }
)

@Composable private fun ErrorDialog(message: String, dismiss: () -> Unit) = AlertDialog(
    onDismissRequest = dismiss, shape = DialogShape, containerColor = White,
    icon = { Mark(Icons.Default.WarningAmber, tint = Danger, bg = DangerWash) },
    title = { Text("没有排好", fontWeight = FontWeight.Bold) },
    text = { Text(message, color = Muted, modifier = Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) },
    confirmButton = { Button(dismiss, shape = Shape) { Text("知道了") } }
)

@Composable private fun SettingsDialog(initial: ModelSettings, save: (ModelSettings) -> Unit, dismiss: () -> Unit) {
    var url by remember { mutableStateOf(initial.baseUrl) }
    var model by remember { mutableStateOf(initial.model) }
    var key by remember { mutableStateOf(initial.apiKey) }
    var showKey by remember { mutableStateOf(false) }
    val canonical = url.trim().trimEnd('/')
    val parsed = canonical.toHttpUrlOrNull()
    val valid = parsed != null && parsed.username.isEmpty() && parsed.password.isEmpty() &&
        parsed.query == null && parsed.fragment == null
    AlertDialog(onDismissRequest = dismiss, shape = DialogShape, containerColor = White,
        title = { DialogTitle(Icons.Default.Tune, "AI 模型设置") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(url, { url = it }, label = { Text("服务地址") }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                isError = url.isNotBlank() && !valid,
                supportingText = { if (!valid) Text("请输入有效的 HTTP 或 HTTPS 服务地址。") })
            OutlinedTextField(model, { model = it }, label = { Text("视觉模型") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(key, { key = it }, label = { Text("API Key（可选）") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, if (showKey) "隐藏 API Key" else "显示 API Key")
                    }
                })
            Hint(Icons.Default.Info, "配置你选用的模型服务。提交给 AI 的日程或附件可能发送至该服务。")
        } },
        confirmButton = {
            Button(onClick = { save(ModelSettings(canonical, model.trim(), key.trim())) }, enabled = valid && model.isNotBlank(), shape = Shape) { Text("保存") }
        },
        dismissButton = { TextButton(dismiss) { Text("取消") } }
    )
}
