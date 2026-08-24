package com.mishu.calendar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class ModelSettings(val baseUrl: String, val model: String, val apiKey: String = "")
data class ChatMessage(val role: String, val text: String)
data class ChatReply(val text: String, val events: List<CalendarEvent>)
private data class EncodedImage(val base64: String, val mimeType: String)
private data class ScheduleDocument(val images: List<EncodedImage>, val isPdf: Boolean)

class AiScheduleClient(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS).readTimeout(3, TimeUnit.MINUTES).build()

    suspend fun extract(uri: Uri, settings: ModelSettings): List<CalendarEvent> = withContext(Dispatchers.IO) {
        val document = loadDocument(uri)
        document.images.flatMapIndexed { index, image ->
            extractBatch(listOf(image), settings, document.isPdf, index + 1, document.images.size)
        }.distinctBy { "${it.title}-${it.start}-${it.end}-${it.location}" }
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
        val prompt = """你是私人秘书。$source。读取其中的全部日程，结合今天 ${java.time.LocalDate.now()}，输出严格 JSON 数组，不要 markdown。每项字段：title,start,end,location,notes。start/end 必须是 yyyy-MM-dd'T'HH:mm:ss；没有结束时间则结束为开始后1小时；跨页重复的日程只输出一次；不要凭空创造内容。"""
        val isOllama = settings.apiKey.isBlank() && !settings.baseUrl.contains("/v1")
        val body = if (isOllama) ollamaBody(settings.model, prompt, images) else openAiBody(settings.model, prompt, images)
        val path = if (isOllama) "/api/chat" else "/v1/chat/completions"
        val request = Request.Builder().url(settings.baseUrl.trimEnd('/') + path)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .apply { if (settings.apiKey.isNotBlank()) header("Authorization", "Bearer ${settings.apiKey}") }.build()
        val (successful, code, raw) = client.newCall(request).execute().use {
            Triple(it.isSuccessful, it.code, it.body?.string().orEmpty())
        }
        if (!successful) error("模型请求失败 $code: ${raw.take(180)}")
        val content = if (isOllama) JSONObject(raw).getJSONObject("message").getString("content")
            else JSONObject(raw).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        return parseEvents(content)
    }

    suspend fun talk(history: List<ChatMessage>, settings: ModelSettings): ChatReply = withContext(Dispatchers.IO) {
        val system = """你是中文私人秘书，通过自然对话帮助用户排日程。今天是 ${java.time.LocalDate.now()}，当前时间 ${java.time.LocalTime.now().withNano(0)}。如果日期、开始时间或事项不明确，在 reply 中用一句自然中文追问，events 返回空数组。信息足够时自然地简短确认，并在 events 返回全部已确定的新日程。不要重复已经确认过的日程。title 必须概括用户的具体事项，例如“和小林喝咖啡”；reply 必须是针对用户的真实回复。禁止把“事项”“回复”等字段说明直接当成结果。严格输出 JSON 对象，不要 markdown，结构为：{"reply":"自然语言确认或追问","events":[{"title":"具体日程名称","start":"yyyy-MM-dd'T'HH:mm:ss","end":"yyyy-MM-dd'T'HH:mm:ss","location":"具体地点或空字符串","notes":"补充信息或空字符串"}]}。没有结束时间则按一小时。"""
        val isOllama = settings.apiKey.isBlank() && !settings.baseUrl.contains("/v1")
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        history.forEach { messages.put(JSONObject().put("role", it.role).put("content", it.text)) }
        val body = JSONObject().apply {
            put("model", settings.model); put("stream", false); put("messages", messages)
            if (isOllama) { put("keep_alive", 0); put("format", "json") } else put("temperature", 0)
        }
        val path = if (isOllama) "/api/chat" else "/v1/chat/completions"
        val request = Request.Builder().url(settings.baseUrl.trimEnd('/') + path)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .apply { if (settings.apiKey.isNotBlank()) header("Authorization", "Bearer ${settings.apiKey}") }.build()
        val response = client.newCall(request).execute()
        val raw = response.body?.string().orEmpty()
        if (!response.isSuccessful) error("模型请求失败 ${response.code}: ${raw.take(180)}")
        val content = if (isOllama) JSONObject(raw).getJSONObject("message").getString("content")
            else JSONObject(raw).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        val clean = content.substringAfter("```json", content).substringAfter("```").substringBeforeLast("```").trim()
        val obj = JSONObject(clean)
        ChatReply(obj.optString("reply", "我已经记下了。"), parseArray(obj.optJSONArray("events") ?: JSONArray()))
    }

    private fun loadDocument(uri: Uri): ScheduleDocument {
        val mimeType = context.contentResolver.getType(uri)?.lowercase(Locale.ROOT)
        return if (isPdf(uri, mimeType)) {
            ScheduleDocument(renderPdf(uri), isPdf = true)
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
        val clean = text.substringAfter("```json", text).substringAfter("```").substringBeforeLast("```").trim()
        val array = if (clean.startsWith("[")) JSONArray(clean) else {
            val obj = JSONObject(clean); obj.optJSONArray("events") ?: error("模型没有返回 events")
        }
        return parseArray(array)
    }

    private fun parseArray(array: JSONArray): List<CalendarEvent> = (0 until array.length()).map { i ->
            val e = array.getJSONObject(i)
            val start = LocalDateTime.parse(e.getString("start"))
            CalendarEvent(title = e.getString("title"), start = start,
                end = runCatching { LocalDateTime.parse(e.getString("end")) }.getOrDefault(start.plusHours(1)),
                location = e.optString("location"), notes = e.optString("notes"))
        }

    private companion object {
        const val MAX_PDF_PAGES = 20
        const val MAX_PDF_SIDE = 2200
        const val PDF_JPEG_QUALITY = 90
        const val PDF_RENDER_SCALE = 2f
    }
}
