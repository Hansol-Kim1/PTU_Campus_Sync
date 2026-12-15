package com.example.ptucampussync.schedule

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.util.Locale

/** LLM(Gemini)에게 문장 분석을 맡긴다. 실패하면 예외를 던진다. */
object GeminiParser {

    suspend fun parse(
        text: String, now: LocalDateTime, apiKey: String, model: String
    ): ParsedSchedule? = withContext(Dispatchers.IO) {
        val weekday = now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.KOREAN)
        val instruction = """
            너는 대학생의 일정 비서다. 현재 시각은 ${now.withNano(0)} ($weekday), 한국 시간이다.
            사용자 문장에서 일정을 뽑아 JSON 객체 하나만 출력해라.
            {"title": string, "datetime": "yyyy-MM-ddTHH:mm" 또는 null, "reminderMinutes": integer, "place": string 또는 null, "kind": "class" | "exam" | "assignment" | "other"}
            - title: 날짜, 시각, 알림 표현을 뺀 일정 제목
            - datetime: 날짜나 시각을 확실히 알 수 없으면 null (추측 금지). "10분 뒤", "1시간 후"처럼 지금부터의 상대 시간은 현재 시각에 더해서 계산하고, "오늘"은 현재 날짜다
            - reminderMinutes: 알림을 따로 말하지 않으면 $DEFAULT_REMINDER_MINUTES
            - place: 건물과 호실이 나오면 "IT관 302호"처럼 적고, 없으면 null (추측 금지). title에는 넣지 않는다
            - kind: 수업/강의/실습이면 class, 시험/퀴즈면 exam, 과제 제출/마감이면 assignment, 그 외 other
        """.trimIndent()

        val body = mapOf(
            "systemInstruction" to mapOf("parts" to listOf(mapOf("text" to instruction))),
            "contents" to listOf(
                mapOf("role" to "user", "parts" to listOf(mapOf("text" to text)))
            ),
            "generationConfig" to mapOf("responseMimeType" to "application/json")
        )

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("x-goog-api-key", apiKey)
            connection.outputStream.use { it.write(Gson().toJson(body).toByteArray(Charsets.UTF_8)) }

            val code = connection.responseCode
            check(code == 200) { "Gemini 응답 오류 $code" }
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            readSchedule(response, now)
        } finally {
            connection.disconnect()
        }
    }

    private fun readSchedule(response: String, now: LocalDateTime): ParsedSchedule? {
        val parts = JsonParser.parseString(response).asJsonObject
            .getAsJsonArray("candidates")[0].asJsonObject
            .getAsJsonObject("content").getAsJsonArray("parts")
        val answer = parts.mapNotNull { it.asJsonObject.get("text")?.asString }.joinToString("")
        val json: JsonObject = JsonParser.parseString(
            answer.substring(answer.indexOf('{'), answer.lastIndexOf('}') + 1)
        ).asJsonObject

        val datetime = json.get("datetime")?.takeUnless { it.isJsonNull }?.asString ?: return null
        val start = LocalDateTime.parse(datetime)
        if (start.isBefore(now)) return null
        val title = json.get("title")?.takeUnless { it.isJsonNull }?.asString?.trim().orEmpty()
        val reminder = json.get("reminderMinutes")?.takeUnless { it.isJsonNull }?.asInt
            ?: DEFAULT_REMINDER_MINUTES
        val place = json.get("place")?.takeUnless { it.isJsonNull }?.asString?.trim()?.ifEmpty { null }
        val kindRaw = json.get("kind")?.takeUnless { it.isJsonNull }?.asString?.trim().orEmpty()
        val kind = if (kindRaw in setOf(KIND_CLASS, KIND_EXAM, KIND_ASSIGNMENT, KIND_OTHER)) kindRaw
        else RuleParser.detectKind(title, place != null)
        return ParsedSchedule(
            title.ifEmpty { "일정" }, start, reminder.coerceIn(0, 7 * 24 * 60), place, kind
        )
    }
}
