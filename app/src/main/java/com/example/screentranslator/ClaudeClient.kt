package com.example.screentranslator

import android.graphics.RectF
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** 번역된 말풍선 하나. box는 Claude에 보낸 이미지의 픽셀 좌표. */
data class Bubble(val box: RectF, val text: String)

class ClaudeClient(private val apiKey: String, private val model: String) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    private fun systemPrompt(lang: String) = """
        You are an expert localizer of manga, webtoons, comics, light novels and web novels.
        Translate into natural, fluent $lang that reads like an official localization, not a literal translation.
        Keep each character's voice and tone (casual/polite speech, slang, exclamations), keep names consistent,
        and adapt jokes and sound effects naturally. Never add explanations or notes.
    """.trimIndent()

    private fun contextNote(previous: String?): String =
        if (previous.isNullOrBlank()) ""
        else "\n\nFor consistency of names and tone, here is the translation of the previous page (do not translate it again):\n<previous>\n${previous.take(1200)}\n</previous>"

    /** 만화 모드: 말풍선 위치 + 번역문 목록 */
    fun translateManga(jpeg: ByteArray, w: Int, h: Int, lang: String, previous: String?): List<Bubble> {
        val prompt = """
            This is a ${w}x$h pixel screenshot of a manga/comic/webtoon page.
            Find every speech bubble, narration box, and meaningful sound effect that contains text NOT already in $lang.
            Ignore phone UI (status bar, app buttons, page numbers, ads).
            Read in the correct order (right-to-left, top-to-bottom for Japanese manga) so the dialogue flows naturally.
            For each, give the tight bounding box of the original text area in pixel coordinates of this image, and its $lang translation.
            Respond with ONLY JSON in this exact form, nothing else:
            {"items":[{"box":[x1,y1,x2,y2],"text":"translation"}]}
            If there is nothing to translate, respond {"items":[]}.
        """.trimIndent() + contextNote(previous)

        val reply = call(jpeg, prompt, lang)
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        if (start < 0 || end <= start) throw RuntimeException("응답을 해석하지 못했어요")
        val items = JSONObject(reply.substring(start, end + 1)).optJSONArray("items") ?: JSONArray()
        val out = ArrayList<Bubble>()
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            val b = o.optJSONArray("box") ?: continue
            val text = o.optString("text").trim()
            if (b.length() < 4 || text.isEmpty()) continue
            val x1 = b.optDouble(0).toFloat(); val y1 = b.optDouble(1).toFloat()
            val x2 = b.optDouble(2).toFloat(); val y2 = b.optDouble(3).toFloat()
            out += Bubble(RectF(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2)), text)
        }
        return out
    }

    /** 소설 모드: 본문 전체 번역 텍스트 */
    fun translateNovel(jpeg: ByteArray, lang: String, previous: String?): String {
        val prompt = """
            This is a screenshot of a novel or web novel page.
            Translate all of the main body text into $lang. Ignore phone and app UI (status bar, menus, buttons, ads, comments).
            Keep paragraph breaks. Use a smooth literary style suited to fiction.
            If a sentence is cut off at the top or bottom edge, translate what is visible.
            Output only the translation.
        """.trimIndent() + contextNote(previous)
        return call(jpeg, prompt, lang).trim()
    }

    private fun call(jpeg: ByteArray, prompt: String, lang: String): String {
        val image = JSONObject()
            .put("type", "image")
            .put("source", JSONObject()
                .put("type", "base64")
                .put("media_type", "image/jpeg")
                .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP)))
        val text = JSONObject().put("type", "text").put("text", prompt)
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 4096)
            .put("system", systemPrompt(lang))
            .put("messages", JSONArray().put(JSONObject()
                .put("role", "user")
                .put("content", JSONArray().put(image).put(text))))

        val req = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        http.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val msg = runCatching { JSONObject(raw).getJSONObject("error").getString("message") }
                    .getOrDefault(raw.take(200))
                throw RuntimeException("API 오류 ${res.code}: $msg")
            }
            val content = JSONObject(raw).getJSONArray("content")
            val sb = StringBuilder()
            for (i in 0 until content.length()) {
                val c = content.getJSONObject(i)
                if (c.optString("type") == "text") sb.append(c.optString("text"))
            }
            return sb.toString()
        }
    }
}
