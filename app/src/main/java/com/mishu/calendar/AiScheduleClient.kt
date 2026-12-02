package com.mishu.calendar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class ModelSettings(val baseUrl: String, val model: String, val apiKey: String = "")
internal const val MODEL_RESPONSE_WAIT_MINUTES = 10L
data class ChatAttachment(val uri: Uri, val name: String)
data class ChatMessage(val role: String, val text: String, val attachments: List<ChatAttachment> = emptyList())
data class ChatReply(val text: String, val events: List<CalendarEvent>)
private data class EncodedImage(val base64: String, val mimeType: String)
private data class ScheduleDocument(val images: List<EncodedImage>, val isPdf: Boolean, val text: String = "")
private data class PreparedChatMessage(val role: String, val text: String, val images: List<EncodedImage>)
private data class PeriodTime(val start: LocalTime, val end: LocalTime)
private data class TimetableBlock(
    val weekday: DayOfWeek,
    val startPeriod: String,
    val endPeriod: String,
    val image: EncodedImage
)
private data class TimetableLayout(val periodsImage: EncodedImage, val blocks: List<TimetableBlock>)

class AiScheduleClient(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(1, TimeUnit.MINUTES)
        .readTimeout(MODEL_RESPONSE_WAIT_MINUTES, TimeUnit.MINUTES)
        .callTimeout(MODEL_RESPONSE_WAIT_MINUTES + 2, TimeUnit.MINUTES)
        .build()

    private val callLock = Any()
    private var activeCall: Call? = null
    private var cancelled = false

    fun cancel() {
        synchronized(callLock) {
            cancelled = true
            activeCall?.cancel()
        }
    }

    private fun execute(request: Request): Triple<Boolean, Int, String> {
        val call = client.newCall(request)
        synchronized(callLock) {
            if (cancelled) throw IOException("cancelled")
            activeCall = call
        }
        try {
            return call.execute().use {
                Triple(it.isSuccessful, it.code, if (it.isSuccessful) it.body?.string().orEmpty() else "")
            }
        } finally {
            synchronized(callLock) { if (activeCall === call) activeCall = null }
        }
    }

    suspend fun extract(uri: Uri, settings: ModelSettings): List<CalendarEvent> = withContext(Dispatchers.IO) {
        val document = loadDocument(uri)
        if (document.isPdf) {
            val calendarEvents = AcademicCalendarParser.parseCalendarEvents(listOf(document.text))
            if (calendarEvents.isNotEmpty()) return@withContext calendarEvents
        }
        document.images.flatMapIndexed { index, image ->
            extractBatch(listOf(image), settings, document.isPdf, index + 1, document.images.size)
        }.distinctBy { "${it.title}-${it.start}-${it.end}-${it.location}" }.sortedBy { it.start }
    }

    private fun extractBatch(
        images: List<EncodedImage>,
        settings: ModelSettings,
        isPdf: Boolean,
        firstPage: Int,
        totalPages: Int
    ): List<CalendarEvent> {
        val source = if (isPdf) {
            val lastPage = firstPage + images.lastIndex
            "这些图片依次来自同一份 PDF 的第 $firstPage 至 $lastPage 页（共 $totalPages 页）"
        } else "这是一张用户选择的图片"
        val prompt = """你是私人秘书。$source。读取其中的全部日程，结合今天 ${java.time.LocalDate.now()}，输出严格 JSON 数组，不要 markdown。每项字段：title,start,end,location,notes。start/end 必须是 yyyy-MM-dd'T'HH:mm:ss；没有结束时间则结束为开始后1小时；跨页重复的日程只输出一次；不要凭空创造内容。文件若使用民国年或学年度，必须以民国年加 1911 换算：例如 115 学年度第 1 学期是 2026 年 8 月至 2027 年 1 月，第 2 学期是 2027 年 2 月至 7 月，不能套用当前年份。"""
        val isOllama = usesOllama(settings)
        val body = if (isOllama) ollamaBody(settings.model, prompt, images) else openAiBody(settings.model, prompt, images)
        val request = Request.Builder().url(modelEndpoint(settings))
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .apply { if (settings.apiKey.isNotBlank()) header("Authorization", "Bearer ${settings.apiKey}") }.build()
        val (successful, code, raw) = execute(request)
        if (!successful) error("模型请求失败（HTTP $code）。请检查模型设置。")
        val content = if (isOllama) JSONObject(raw).getJSONObject("message").getString("content")
            else JSONObject(raw).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        return parseEvents(content)
    }

    suspend fun talk(
        history: List<ChatMessage>,
        settings: ModelSettings,
        scheduledEvents: List<CalendarEvent>
    ): ChatReply = withContext(Dispatchers.IO) {
        createSemesterSchedule(history, settings, scheduledEvents)?.let { return@withContext it }
        createAcademicCalendarSchedule(history, scheduledEvents)?.let { return@withContext it }
        val calendarContext = if (scheduledEvents.isEmpty()) "当前日历没有已保存的记录。" else {
            scheduledEvents.sortedBy { it.start }.take(MAX_SCHEDULE_CONTEXT).joinToString(
                prefix = "当前日历已保存以下记录；这就是已经完成的查询结果，直接依据它回答并避免创建重复项：\n",
                separator = "\n"
            ) { event ->
                "${event.start}|${event.end}|${event.title}|${event.location}|${event.notes}"
            }
        }
        val calendarReplyExample = if (scheduledEvents.isEmpty()) {
            "目前没有已保存的日程。"
        } else {
            scheduledEvents.sortedBy { it.start }.take(3).joinToString("；") { event ->
                "${event.start.format(CALENDAR_REPLY_TIME)} ${event.title}"
            }
        }
        val system = """你是中文私人秘书，通过自然对话帮助用户，也能阅读随消息附加的图片和 PDF 页面。今天是 ${LocalDate.now()}，当前时间 ${java.time.LocalTime.now().withNano(0)}。
$calendarContext
按用户的文字要求解释、总结、比较或提取附件内容。用户消息中可能包含手机本地抽取的 PDF 文字，images 字段则是当前需要视觉读取的附件页面，必须直接使用，不能要求用户再次提供附件。当用户要求说明、解释、总结或查看附件时，直接给出具体内容和重点，不能只复述请求，也不能反问是否需要详细信息，此时 events 必须是空数组。
用户询问已有日程时，当前记录已经完整写在上方，必须在本次 reply 直接列出或归纳实际记录，events 返回空数组。正确输出示例：{"reply":"你已保存：$calendarReplyExample","events":[]}。禁止回答“正在查询”“请稍等”，也不能声称要调用其他工具。
文件若使用民国年或学年度，必须以民国年加 1911 换算；例如 115 学年度第 1 学期是 2026 年 8 月至 2027 年 1 月，第 2 学期是 2027 年 2 月至 7 月，不能套用当前年份。
只有用户明确要求创建、安排或加入日历，并且日期、开始时间和事项都明确时，才在 events 返回日程；信息不完整时在 reply 自然追问，events 返回空数组。对于课表或其他每周重复事项，不要只建立第一天，也不要手写列出每周的每一项：每个不同的上课时段输出一个事件，设置 repeatWeekly=true、repeatUntil=学期最后上课日期，并把停课日期放进 excludeDates。若附件和对话都无法确定 repeatUntil，先在 reply 追问学期结束日期，events 返回空数组。不要重复已确认或已保存的日程。
严格输出 JSON 对象，不要 markdown，结构为：{"reply":"针对用户的自然语言回答","events":[{"title":"具体日程名称","start":"第一次发生时间 yyyy-MM-dd'T'HH:mm:ss","end":"第一次结束时间 yyyy-MM-dd'T'HH:mm:ss","location":"具体地点或空字符串","notes":"补充信息或空字符串","repeatWeekly":false,"repeatUntil":"每周重复事项的最后日期 yyyy-MM-dd 或空字符串","excludeDates":["不上课日期 yyyy-MM-dd"]}]}。没有结束时间则按一小时。"""
        val isOllama = usesOllama(settings)
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        val lastUserIndex = history.indexOfLast { it.role == "user" }
        var imageCount = 0
        val prepared = history.mapIndexed { index, message ->
            val documents = message.attachments.map { attachment -> attachment to loadDocument(attachment.uri) }
            val images = documents.flatMap { (_, document) ->
                val useVisualPages = !isOllama || index == lastUserIndex
                if (useVisualPages && !(isOllama && document.text.length >= TEXT_ONLY_PDF_THRESHOLD)) {
                    document.images
                } else emptyList()
            }
            imageCount += images.size
            if (imageCount > MAX_CHAT_IMAGES) error("当前对话的附件合计超过 $MAX_CHAT_IMAGES 张图片或 PDF 页面，请重新对话后再上传")
            val attachmentContext = if (documents.isEmpty()) "" else {
                documents.joinToString(separator = "", prefix = "\n") { (attachment, document) ->
                    val extracted = document.text.trim().take(MAX_DOCUMENT_TEXT_CHARS)
                    if (extracted.isNotEmpty()) {
                        "附件《${attachment.name}》已在手机本地抽取文字如下：\n$extracted\n"
                    } else if (images.isNotEmpty()) {
                        "附件《${attachment.name}》页面已在本条消息的 images 字段中，请直接读取。\n"
                    } else {
                        "此前附件《${attachment.name}》的视觉内容已在当时读取，请结合后续对话中的摘要。\n"
                    }
                }
            }
            PreparedChatMessage(message.role, message.text + attachmentContext, images)
        }
        val ollamaImages = prepared.getOrNull(lastUserIndex)?.images.orEmpty()
        prepared.forEachIndexed { index, message ->
            val messageImages = if (isOllama) {
                if (index == lastUserIndex) ollamaImages else emptyList()
            } else message.images
            val messageText = if (isOllama && index == lastUserIndex && messageImages.isNotEmpty()) {
                message.text + "\n会话中所有已上传文件的页面都在本条消息的 images 字段中。"
            } else message.text
            messages.put(JSONObject().apply {
                put("role", message.role)
                if (isOllama || messageImages.isEmpty()) {
                    put("content", messageText)
                    if (messageImages.isNotEmpty()) put("images", JSONArray().apply { messageImages.forEach { put(it.base64) } })
                } else {
                    put("content", JSONArray().apply {
                        put(JSONObject().put("type", "text").put("text", messageText))
                        messageImages.forEach { image ->
                            put(JSONObject().put("type", "image_url").put("image_url", JSONObject()
                                .put("url", "data:${image.mimeType};base64,${image.base64}")))
                        }
                    })
                }
            })
        }
        val body = JSONObject().apply {
            put("model", settings.model); put("stream", false); put("messages", messages)
            if (isOllama) {
                put("keep_alive", 0)
                put("format", "json")
                put("options", JSONObject().put("num_ctx", ollamaContextSize(
                    imageCount = ollamaImages.size,
                    textLength = prepared.sumOf { it.text.length }
                )))
            } else put("temperature", 0)
        }
        val request = Request.Builder().url(modelEndpoint(settings))
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .apply { if (settings.apiKey.isNotBlank()) header("Authorization", "Bearer ${settings.apiKey}") }.build()
        val (successful, code, raw) = execute(request)
        if (!successful) error("模型请求失败（HTTP $code）。请检查模型设置。")
        val content = if (isOllama) JSONObject(raw).getJSONObject("message").getString("content")
            else JSONObject(raw).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        val obj = JSONObject(cleanJson(content))
        val parsedEvents = parseArray(obj.optJSONArray("events") ?: JSONArray())
        val existingKeys = scheduledEvents.mapTo(mutableSetOf()) { "${it.title}-${it.start}" }
        val newEvents = parsedEvents.filter { existingKeys.add("${it.title}-${it.start}") }
        val reply = if (parsedEvents.isNotEmpty() && newEvents.isEmpty()) {
            "这些日程已经保存在日历里，不需要重复添加。"
        } else obj.optString("reply", "我已经记下了。")
        ChatReply(reply, newEvents)
    }

    private fun createSemesterSchedule(
        history: List<ChatMessage>,
        settings: ModelSettings,
        scheduledEvents: List<CalendarEvent>
    ): ChatReply? {
        val lastUser = history.lastOrNull { it.role == "user" } ?: return null
        if (!hasSchedulingIntent(lastUser.text)) return null

        val documents = history.flatMap { message ->
            message.attachments.map { attachment -> attachment to loadDocument(attachment.uri) }
        }
        if (documents.isEmpty()) return null
        val timetable = documents.asReversed().firstOrNull { (_, document) ->
            AcademicCalendarParser.looksLikeTimetable(document.text)
        }
        Log.d(
            TAG,
            "Semester routing: documents=${documents.size}, timetable=${timetable?.first?.name ?: "none"}, " +
                "textLengths=${documents.joinToString { "${it.first.name}:${it.second.text.length}" }}"
        )
        timetable ?: return null
        val identity = AcademicCalendarParser.detectTimetableIdentity(timetable.second.text)
            ?: AcademicCalendarParser.detectTimetableIdentity(lastUser.text)
            ?: documents.asReversed().firstNotNullOfOrNull { (_, document) ->
                AcademicCalendarParser.detectTimetableIdentity(document.text)
            }
            ?: return ChatReply("我已读到课表，但还无法确定它属于哪一个学年度与学期，请补充学年度和第几学期。", emptyList())
        val attachmentTerm = AcademicCalendarParser.parse(documents.map { it.second.text }, identity)
        val savedTerm = AcademicCalendarParser.parseScheduledEvents(scheduledEvents, identity)
        val term = attachmentTerm
            ?: savedTerm
            ?: return ChatReply(
                "我已读到课表，但附件和已保存日程里都无法确定正式上课日与期末考日期。请再附上校历，或先把校历排程保存。",
                emptyList()
            )
        Log.d(
            TAG,
            "Semester term: identity=$identity, source=${if (attachmentTerm != null) "attachment" else "saved"}, " +
                "range=${term.firstClassDate}..${term.lastClassDate}, exclusions=${term.excludedDates.size}"
        )
        val timetableImage = timetable.second.images.firstOrNull()
            ?: return ChatReply("这份课表没有可读取的页面。", emptyList())
        val layout = buildTimetableLayout(timetableImage)
            ?: return ChatReply("我读到了课表文件，但没有可靠定位到星期栏和节次栏，请换一份较清晰、包含完整表格的课表。", emptyList())
        Log.d(TAG, "Semester timetable layout: blocks=${layout.blocks.size}")
        val periodTimes = readPeriodTimes(layout.periodsImage, settings)
        if (periodTimes.isEmpty()) {
            return ChatReply("我看到了课表，但没有可靠读出节次对应的时间，请提供包含节次时间的完整课表。", emptyList())
        }
        val slots = layout.blocks.mapNotNull { block ->
            readTimetableBlock(block, periodTimes, settings)
        }.mergeAdjacentSlots()
        val expandedEvents = slots.flatMap { expandWeeklyCourse(it, term, MAX_RECURRENCES_PER_EVENT) }
            .distinctBy { "${it.title}-${it.start}" }
            .sortedBy { it.start }
        if (expandedEvents.isEmpty()) {
            return ChatReply("我已读到校历范围，但课表中没有可靠识别到课程时段，请换一份更清晰的课表。", emptyList())
        }
        val existingKeys = scheduledEvents.mapTo(mutableSetOf()) { "${it.title}-${it.start}" }
        val newEvents = expandedEvents.filter { existingKeys.add("${it.title}-${it.start}") }
        if (newEvents.isEmpty()) {
            return ChatReply("这份课表的 ${expandedEvents.size} 个实际上课日都已经在日历里，不需要重复保存。", emptyList())
        }
        return ChatReply(
            "已结合校历附件和已保存记录，把 ${slots.size} 个每周课程时段展开为 ${expandedEvents.size} 个实际上课日；其中 ${newEvents.size} 项尚未保存，并已排除 ${term.excludedDates.size} 个停课或补假日期。请先检查预览再保存。",
            newEvents
        )
    }

    private fun createAcademicCalendarSchedule(
        history: List<ChatMessage>,
        scheduledEvents: List<CalendarEvent>
    ): ChatReply? {
        val lastUser = history.lastOrNull { it.role == "user" } ?: return null
        if (!hasSchedulingIntent(lastUser.text)) return null
        val texts = history.flatMap { message ->
            message.attachments.map { attachment -> loadDocument(attachment.uri).text }
        }
        val parsedEvents = AcademicCalendarParser.parseCalendarEvents(texts)
        if (parsedEvents.isEmpty()) return null
        val existingKeys = scheduledEvents.mapTo(mutableSetOf()) { "${it.title}-${it.start}" }
        val newEvents = parsedEvents.filter { existingKeys.add("${it.title}-${it.start}") }
        if (newEvents.isEmpty()) {
            return ChatReply("这份行事历的 ${parsedEvents.size} 项都已经保存在日历里，不需要重复添加。", emptyList())
        }
        return ChatReply(
            "已从行事历文字层确定读出 ${parsedEvents.size} 项，日期从 ${parsedEvents.first().start.toLocalDate()} 到 ${parsedEvents.last().start.toLocalDate()}；其中 ${newEvents.size} 项尚未保存。民国年与两个学期已经换算为正确公历年份，请先检查预览。",
            newEvents
        )
    }

    private fun hasSchedulingIntent(text: String): Boolean {
        val normalized = text.replace(Regex("""\s+"""), "").lowercase(Locale.ROOT)
        return listOf(
            "加入日历", "加入行事历", "加入行事曆", "排程", "排好", "安排", "addtocalendar", "schedule"
        ).any(normalized::contains)
    }

    private fun readPeriodTimes(image: EncodedImage, settings: ModelSettings): Map<String, PeriodTime> {
        val prompt = """这张图片是课表左侧的节次与时间两列。逐行原样抄录每个节次的开始和结束时间，包括 N 节。严格输出 JSON 对象，不要 markdown：{"periods":[{"period":"1","startTime":"HH:mm","endTime":"HH:mm"}]}。"""
        val content = requestModel(prompt, listOf(image), settings)
        val array = runCatching { JSONObject(cleanJson(content)).getJSONArray("periods") }.getOrNull() ?: return emptyMap()
        return (0 until array.length()).mapNotNull { index ->
            runCatching {
                val item = array.getJSONObject(index)
                item.getString("period").trim().uppercase(Locale.ROOT) to PeriodTime(
                    start = LocalTime.parse(item.getString("startTime").trim()),
                    end = LocalTime.parse(item.getString("endTime").trim())
                )
            }.getOrNull()
        }.toMap()
    }

    private fun readTimetableBlock(
        block: TimetableBlock,
        periodTimes: Map<String, PeriodTime>,
        settings: ModelSettings
    ): WeeklyCourseSlot? {
        val weekdayName = listOf("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")[block.weekday.value - 1]
        val prompt = """这张裁切图只包含$weekdayName 第${block.startPeriod}至第${block.endPeriod}节的一个课程色块。只抄录色块中的真实课程名、地点和备注；不要输出星期或时间，不可把地点当课程名，也不要根据常识推测。没有地点或备注就用空字符串。严格输出 JSON：{"title":"真实课程名","location":"真实地点或空字符串","notes":""}。"""
        val item = runCatching { JSONObject(cleanJson(requestModel(prompt, listOf(block.image), settings))) }.getOrNull()
            ?: return null
        val title = normalizeModelValue(item.optString("title"))
        if (title.isEmpty() || title.contains("真实课程") || title.contains("課程名") || title.contains("课程名")) return null
        val start = periodTimes[block.startPeriod] ?: return null
        val end = periodTimes[block.endPeriod] ?: return null
        return WeeklyCourseSlot(
            title = title,
            weekday = block.weekday,
            startTime = start.start,
            endTime = end.end,
            location = normalizeModelValue(item.optString("location")),
            notes = normalizeModelValue(item.optString("notes")).takeUnless { it == title }.orEmpty()
        )
    }

    private fun requestModel(prompt: String, images: List<EncodedImage>, settings: ModelSettings): String {
        val isOllama = usesOllama(settings)
        val body = if (isOllama) ollamaBody(settings.model, prompt, images)
            else openAiBody(settings.model, prompt, images)
        val request = Request.Builder().url(modelEndpoint(settings))
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .apply { if (settings.apiKey.isNotBlank()) header("Authorization", "Bearer ${settings.apiKey}") }
            .build()
        val (successful, code, raw) = execute(request)
        if (!successful) error("模型请求失败（HTTP $code）。请检查模型设置。")
        return if (isOllama) JSONObject(raw).getJSONObject("message").getString("content")
            else JSONObject(raw).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
    }

    private fun buildTimetableLayout(image: EncodedImage): TimetableLayout? {
        val bytes = Base64.decode(image.base64, Base64.DEFAULT)
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val bounds = findContentBounds(decoded) ?: run { decoded.recycle(); return null }
        val content = Bitmap.createBitmap(decoded, bounds[0], bounds[1], bounds[2] - bounds[0] + 1, bounds[3] - bounds[1] + 1)
        decoded.recycle()
        try {
            if (content.width < 600 || content.width.toFloat() / content.height < 1.7f) return null
            val sectionWidth = content.width / 6
            if (sectionWidth < 40) return null
            val dataTop = content.height * TIMETABLE_DATA_TOP
            val dataBottom = content.height * TIMETABLE_DATA_BOTTOM
            val rowHeight = (dataBottom - dataTop) / TIMETABLE_ROW_COUNT
            val periodsBitmap = cropColumns(content, sectionWidth, 0, dataTop, dataBottom)
            val periodsImage = encodeBitmapForModel(periodsBitmap).also { periodsBitmap.recycle() }
            val blocks = mutableListOf<TimetableBlock>()
            repeat(5) { dayIndex ->
                val columnLeft = sectionWidth * (dayIndex + 1)
                val rows = mutableListOf<Pair<Int, IntArray>>()
                repeat(TIMETABLE_ROW_COUNT) { rowIndex ->
                    val y = (dataTop + rowHeight * (rowIndex + 0.5f)).roundToInt().coerceIn(0, content.height - 1)
                    val colors = TIMETABLE_SAMPLE_POINTS.map { fraction ->
                        content.getPixel(
                            (columnLeft + sectionWidth * fraction).roundToInt().coerceIn(0, content.width - 1),
                            y
                        )
                    }.filter(::isCourseColor)
                    if (colors.size >= 2) {
                        rows += rowIndex to intArrayOf(
                            colors.sumOf { Color.red(it) } / colors.size,
                            colors.sumOf { Color.green(it) } / colors.size,
                            colors.sumOf { Color.blue(it) } / colors.size
                        )
                    }
                }
                val groups = mutableListOf<MutableList<Int>>()
                var previousColor: IntArray? = null
                rows.forEach { (row, color) ->
                    val previousGroup = groups.lastOrNull()
                    val consecutive = previousGroup?.lastOrNull()?.plus(1) == row
                    if (consecutive && previousColor != null && colorDistance(color, previousColor!!) <= TIMETABLE_COLOR_TOLERANCE) {
                        previousGroup!!.add(row)
                    } else groups += mutableListOf(row)
                    previousColor = color
                }
                groups.flatMap(::splitLongBlock).forEach { group ->
                    val top = (dataTop + rowHeight * group.first() - TIMETABLE_BLOCK_PADDING).roundToInt().coerceAtLeast(0)
                    val bottom = (dataTop + rowHeight * (group.last() + 1) + TIMETABLE_BLOCK_PADDING).roundToInt().coerceAtMost(content.height)
                    val blockBitmap = cropColumns(content, sectionWidth, dayIndex + 1, top.toFloat(), bottom.toFloat())
                    val blockImage = encodeBitmapForModel(blockBitmap).also { blockBitmap.recycle() }
                    blocks += TimetableBlock(
                        weekday = DayOfWeek.of(dayIndex + 1),
                        startPeriod = TIMETABLE_PERIODS[group.first()],
                        endPeriod = TIMETABLE_PERIODS[group.last()],
                        image = blockImage
                    )
                }
            }
            return TimetableLayout(periodsImage, blocks)
        } finally {
            content.recycle()
        }
    }

    private fun cropColumns(
        source: Bitmap,
        sectionWidth: Int,
        daySection: Int,
        top: Float,
        bottom: Float
    ): Bitmap {
        val topPx = top.roundToInt().coerceIn(0, source.height - 1)
        val bottomPx = bottom.roundToInt().coerceIn(topPx + 1, source.height)
        val resultWidth = if (daySection == 0) sectionWidth else sectionWidth * 2
        val result = Bitmap.createBitmap(resultWidth, bottomPx - topPx, Bitmap.Config.ARGB_8888)
        result.eraseColor(Color.WHITE)
        val canvas = Canvas(result)
        canvas.drawBitmap(
            source,
            Rect(0, topPx, sectionWidth, bottomPx),
            Rect(0, 0, sectionWidth, bottomPx - topPx),
            null
        )
        if (daySection > 0) {
            canvas.drawBitmap(
                source,
                Rect(sectionWidth * daySection, topPx, sectionWidth * (daySection + 1), bottomPx),
                Rect(sectionWidth, 0, sectionWidth * 2, bottomPx - topPx),
                null
            )
        }
        return result
    }

    private fun findContentBounds(bitmap: Bitmap): IntArray? {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var left = bitmap.width
        var top = bitmap.height
        var right = -1
        var bottom = -1
        pixels.forEachIndexed { index, color ->
            if (Color.red(color) < WHITE_THRESHOLD || Color.green(color) < WHITE_THRESHOLD || Color.blue(color) < WHITE_THRESHOLD) {
                val x = index % bitmap.width
                val y = index / bitmap.width
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        return if (right >= left && bottom >= top) intArrayOf(left, top, right, bottom) else null
    }

    private fun encodeBitmapForModel(bitmap: Bitmap): EncodedImage {
        val scale = minOf(2f, MAX_PDF_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height))
        val outputBitmap = if (scale > 1.01f) Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).roundToInt(),
            (bitmap.height * scale).roundToInt(),
            true
        ) else bitmap
        return try {
            val output = ByteArrayOutputStream()
            if (!outputBitmap.compress(Bitmap.CompressFormat.JPEG, TIMETABLE_JPEG_QUALITY, output)) {
                error("课表裁切图片转换失败")
            }
            EncodedImage(Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP), "image/jpeg")
        } finally {
            if (outputBitmap !== bitmap) outputBitmap.recycle()
        }
    }

    private fun isCourseColor(color: Int): Boolean =
        minOf(Color.red(color), Color.green(color), Color.blue(color)) < COURSE_COLOR_THRESHOLD

    private fun colorDistance(first: IntArray, second: IntArray): Int =
        (0..2).maxOf { index -> kotlin.math.abs(first[index] - second[index]) }

    private fun splitLongBlock(group: List<Int>): List<List<Int>> = when {
        group.size <= 3 -> listOf(group)
        group.size == 4 -> listOf(group.take(2), group.takeLast(2))
        else -> group.chunked(2)
    }

    private fun List<WeeklyCourseSlot>.mergeAdjacentSlots(): List<WeeklyCourseSlot> {
        val merged = mutableListOf<WeeklyCourseSlot>()
        sortedWith(compareBy<WeeklyCourseSlot> { it.weekday.value }.thenBy { it.startTime }).forEach { slot ->
            val previous = merged.lastOrNull()
            val adjacent = previous != null && previous.weekday == slot.weekday &&
                previous.title == slot.title && previous.location == slot.location &&
                java.time.Duration.between(previous.endTime, slot.startTime).toMinutes() in 0..20
            if (adjacent) merged[merged.lastIndex] = previous!!.copy(endTime = slot.endTime)
            else merged += slot
        }
        return merged
    }

    private fun normalizeModelValue(value: String): String {
        val clean = value.trim()
        return clean.takeUnless {
            it.equals("空字符串", true) || it.contains("真实地点") || it.contains("真實地點") ||
                it.contains("真实备注") || it.contains("真實備註")
        }.orEmpty()
    }

    private fun loadDocument(uri: Uri): ScheduleDocument {
        val mimeType = context.contentResolver.getType(uri)?.lowercase(Locale.ROOT)
        return if (isPdf(uri, mimeType)) {
            ScheduleDocument(renderPdf(uri), isPdf = true, text = extractPdfText(uri))
        } else {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("无法读取图片")
            if (bytes.isEmpty()) error("图片内容为空")
            val imageType = mimeType?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
            ScheduleDocument(listOf(EncodedImage(Base64.encodeToString(bytes, Base64.NO_WRAP), imageType)), isPdf = false)
        }
    }

    private fun isPdf(uri: Uri, mimeType: String?): Boolean {
        if (mimeType == "application/pdf" || uri.lastPathSegment?.endsWith(".pdf", ignoreCase = true) == true) return true
        val header = context.contentResolver.openInputStream(uri)?.use { input ->
            ByteArray(5).also { input.read(it) }
        } ?: return false
        return header.contentEquals(byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D))
    }

    private fun extractPdfText(uri: Uri): String = runCatching {
        PDFBoxResourceLoader.init(context)
        context.contentResolver.openInputStream(uri)?.use { input ->
            PDDocument.load(input).use { document ->
                PDFTextStripper().apply { sortByPosition = true }.getText(document)
                    .trim()
                    .take(MAX_EXTRACTED_PDF_TEXT_CHARS)
            }
        }.orEmpty()
    }.getOrDefault("")

    private fun renderPdf(uri: Uri): List<EncodedImage> {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: error("无法打开 PDF")
        descriptor.use { file ->
            PdfRenderer(file).use { renderer ->
                if (renderer.pageCount == 0) error("PDF 没有可读取的页面")
                if (renderer.pageCount > MAX_PDF_PAGES) error("PDF 共 ${renderer.pageCount} 页，目前最多支持 $MAX_PDF_PAGES 页")
                return (0 until renderer.pageCount).map { index ->
                    renderer.openPage(index).use { page ->
                        val scale = minOf(PDF_RENDER_SCALE, MAX_PDF_SIDE.toFloat() / maxOf(page.width, page.height))
                        val width = (page.width * scale).roundToInt().coerceAtLeast(1)
                        val height = (page.height * scale).roundToInt().coerceAtLeast(1)
                        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            val matrix = Matrix().apply { setScale(scale, scale) }
                            page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val output = ByteArrayOutputStream()
                            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, PDF_JPEG_QUALITY, output)) {
                                error("PDF 第 ${index + 1} 页转换失败")
                            }
                            EncodedImage(Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP), "image/jpeg")
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        }
    }

    private fun ollamaBody(model: String, prompt: String, images: List<EncodedImage>) = JSONObject().apply {
        put("model", model); put("stream", false); put("keep_alive", 0)
        put("format", "json")
        put("options", JSONObject().put("num_ctx", ollamaContextSize(images.size, prompt.length)))
        put("messages", JSONArray().put(JSONObject().apply {
            put("role", "user"); put("content", prompt)
            put("images", JSONArray().apply { images.forEach { put(it.base64) } })
        }))
    }

    private fun openAiBody(model: String, prompt: String, images: List<EncodedImage>) = JSONObject().apply {
        put("model", model); put("temperature", 0)
        put("messages", JSONArray().put(JSONObject().apply {
            put("role", "user"); put("content", JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", prompt))
                images.forEach { image ->
                    put(JSONObject().put("type", "image_url").put("image_url", JSONObject()
                        .put("url", "data:${image.mimeType};base64,${image.base64}")))
                }
            })
        }))
    }

    private fun parseEvents(text: String): List<CalendarEvent> {
        val clean = cleanJson(text)
        val array = runCatching {
            if (clean.startsWith("[")) JSONArray(clean) else {
                val obj = JSONObject(clean); obj.optJSONArray("events") ?: error("模型没有返回 events")
            }
        }.getOrElse { cause ->
            val recovered = JSONArray()
            Regex("""[{][^{}]*[}]""").findAll(text).forEach { match ->
                runCatching { JSONObject(match.value) }.getOrNull()
                    ?.takeIf { it.has("title") && it.has("start") }
                    ?.let(recovered::put)
            }
            if (recovered.length() == 0) error("模型返回的日程格式无法解析：${cause.message?.take(80) ?: "不是有效 JSON"}")
            recovered
        }
        return parseArray(array)
    }

    private fun cleanJson(text: String): String {
        val trimmed = text.trim()
            .replace(Regex("""^```(?:json)?\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*```$"""), "")
            .trim()
        val objectStart = trimmed.indexOf('{').takeIf { it >= 0 }
        val arrayStart = trimmed.indexOf('[').takeIf { it >= 0 }
        val start = listOfNotNull(objectStart, arrayStart).minOrNull()
            ?: error("模型没有返回 JSON 内容")
        val opening = trimmed[start]
        val end = if (opening == '[') trimmed.lastIndexOf(']') else trimmed.lastIndexOf('}')
        if (end < start) return trimmed.substring(start)
        return trimmed.substring(start, end + 1)
    }

    private fun parseArray(array: JSONArray): List<CalendarEvent> = (0 until array.length()).flatMap { i ->
        runCatching {
            val e = array.getJSONObject(i)
            val title = e.optString("title").trim().ifEmpty { return@runCatching emptyList() }
            val start = parseDateTime(e.getString("start"))
            val parsedEnd = runCatching { parseDateTime(e.getString("end")) }.getOrDefault(start.plusHours(1))
            val sameDayEnd = if (parsedEnd.toLocalDate() == start.toLocalDate()) parsedEnd
                else start.toLocalDate().atTime(parsedEnd.toLocalTime())
            val end = sameDayEnd.takeIf {
                it.isAfter(start) && java.time.Duration.between(start, it).toHours() <= MAX_EVENT_DURATION_HOURS
            } ?: start.plusHours(1)
            val repeatUntil = e.optString("repeatUntil").trim().takeIf { e.optBoolean("repeatWeekly") && it.isNotEmpty() }
                ?.let(LocalDate::parse)
            val excludedDates = e.optJSONArray("excludeDates")?.let { dates ->
                (0 until dates.length()).mapNotNull { index ->
                    runCatching { LocalDate.parse(dates.getString(index)) }.getOrNull()
                }.toSet()
            }.orEmpty()
            val starts = if (repeatUntil == null) listOf(start) else {
                generateSequence(start) { it.plusWeeks(1) }
                    .takeWhile { !it.toLocalDate().isAfter(repeatUntil) }
                    .filterNot { it.toLocalDate() in excludedDates }
                    .take(MAX_RECURRENCES_PER_EVENT)
                    .toList()
            }
            starts.map { occurrenceStart ->
                CalendarEvent(
                    title = title,
                    start = occurrenceStart,
                    end = occurrenceStart.plusMinutes(java.time.Duration.between(start, end).toMinutes().coerceAtLeast(1)),
                    location = e.optString("location"),
                    notes = e.optString("notes")
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun parseDateTime(value: String): LocalDateTime =
        LocalDateTime.parse(value.trim().replace(' ', 'T'))

    private fun ollamaContextSize(imageCount: Int, textLength: Int): Int =
        (OLLAMA_BASE_CONTEXT + imageCount * OLLAMA_CONTEXT_PER_IMAGE + textLength)
            .coerceAtMost(OLLAMA_MAX_CONTEXT)

    private companion object {
        const val TAG = "MishuCalendar"
        const val MAX_PDF_PAGES = 20
        const val MAX_CHAT_IMAGES = 20
        const val MAX_SCHEDULE_CONTEXT = 500
        const val MAX_RECURRENCES_PER_EVENT = 104
        const val MAX_EVENT_DURATION_HOURS = 12
        const val MAX_DOCUMENT_TEXT_CHARS = 16_000
        const val MAX_EXTRACTED_PDF_TEXT_CHARS = 50_000
        const val TEXT_ONLY_PDF_THRESHOLD = 1_200
        const val OLLAMA_BASE_CONTEXT = 4096
        const val OLLAMA_CONTEXT_PER_IMAGE = 2048
        const val OLLAMA_MAX_CONTEXT = 32768
        const val MAX_PDF_SIDE = 2200
        const val PDF_JPEG_QUALITY = 90
        const val PDF_RENDER_SCALE = 2f
        const val TIMETABLE_JPEG_QUALITY = 92
        const val TIMETABLE_ROW_COUNT = 10
        const val TIMETABLE_DATA_TOP = 0.169f
        const val TIMETABLE_DATA_BOTTOM = 0.842f
        const val TIMETABLE_BLOCK_PADDING = 6f
        const val TIMETABLE_COLOR_TOLERANCE = 8
        const val WHITE_THRESHOLD = 250
        const val COURSE_COLOR_THRESHOLD = 247
        val TIMETABLE_SAMPLE_POINTS = floatArrayOf(0.04f, 0.12f, 0.88f, 0.96f)
        val TIMETABLE_PERIODS = listOf("1", "2", "3", "4", "N", "5", "6", "7", "8", "9")
        val CALENDAR_REPLY_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日 HH:mm")
    }
}
