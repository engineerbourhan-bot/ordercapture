package com.warehouse.ordercapture

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

object GroqClient {

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .build()

    private const val BASE = "https://api.groq.com/openai/v1"

    private val WHISPER_MODELS = listOf("whisper-large-v3", "whisper-large-v3-turbo")
    private val LLM_MODELS = listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant")

    /** Returns null if key OK, else an error message */
    fun verifyKey(key: String): String? {
        return try {
            val req = Request.Builder()
                .url("$BASE/models")
                .header("Authorization", "Bearer $key")
                .get()
                .build()
            http.newCall(req).execute().use { r ->
                if (r.isSuccessful) null
                else "Error ${r.code}: ${r.body?.string()?.take(200)}"
            }
        } catch (e: Exception) {
            "Network error: ${e.message}"
        }
    }

    /** Transcribes audio using Whisper. Auto-detects Italian/Bangla/English. */
    fun transcribe(key: String, audio: File): String {
        var lastErr = "Transcription failed"
        for (model in WHISPER_MODELS) {
            try {
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("model", model)
                    .addFormDataPart("temperature", "0")
                    .addFormDataPart("response_format", "json")
                    .addFormDataPart(
                        "file", audio.name,
                        audio.asRequestBody("audio/mp4".toMediaType())
                    )
                    .build()

                val req = Request.Builder()
                    .url("$BASE/audio/transcriptions")
                    .header("Authorization", "Bearer $key")
                    .post(body)
                    .build()

                http.newCall(req).execute().use { r ->
                    val s = r.body?.string() ?: ""
                    if (r.isSuccessful) {
                        val text = JSONObject(s).optString("text").trim()
                        if (text.isNotEmpty()) return text
                        lastErr = "Empty transcript (silent audio?)"
                    } else {
                        lastErr = "Whisper $model → ${r.code}: ${s.take(200)}"
                        if (r.code == 401 || r.code == 403)
                            throw Exception("Invalid API key")
                    }
                }
            } catch (e: Exception) {
                if (e.message?.contains("Invalid API key") == true) throw e
                lastErr = "Whisper $model → ${e.message}"
            }
        }
        throw Exception(lastErr)
    }

    /** Extracts structured order from transcript using Llama. */
    fun extractOrder(key: String, transcript: String): String {
        val systemPrompt = """
You are an order extraction assistant for a warehouse in Italy that distributes frozen fish and dry goods.
The call transcript may contain a MIX of Italian, Bengali (Bangla), and English. Understand all three.
The warehouse worker may repeat/confirm the final items during the call — prioritize those confirmations.

RESPOND IN THIS EXACT FORMAT (plain text, NO markdown, NO backticks):

=== ORDER SUMMARY ===
Buyer: [name/company if mentioned, otherwise "Not mentioned"]
Date: [if mentioned, otherwise "-"]

=== ORDERED ITEMS ===
No. | Item | Qty | Unit | Price | Modified Price | Notes
1 | [item name as spoken] | [number] | [kg/pz/ct/box] | [price or -] | [new price if negotiated or -] | [notes or -]

=== SKIPPED ITEMS ===
No. | Item | Reason
1 | [item] | [reason]

=== PRICE CHANGES ===
No. | Item | Original | Requested | Agreed
1 | [item] | [original] | [buyer wanted] | [final]

=== NOTES ===
- [delivery instructions, urgency, unclear items marked UNCLEAR]

=== TOTALS ===
Total items ordered: [number]
Estimated value: [total in euro if calculable, otherwise N/A]

RULES:
- Keep product names exactly as spoken (Italian names stay Italian)
- If something is unclear write UNCLEAR, never guess
- If a section has no data, write "None"
- If price not mentioned write "-"
- Be precise with quantities and units
""".trimIndent()

        var lastErr = "Extraction failed"
        for (model in LLM_MODELS) {
            try {
                val payload = JSONObject().apply {
                    put("model", model)
                    put("temperature", 0.1)
                    put("max_tokens", 2000)
                    put("messages", JSONArray().apply {
                        put(JSONObject().apply {
                            put("role", "system"); put("content", systemPrompt)
                        })
                        put(JSONObject().apply {
                            put("role", "user")
                            put("content", "TRANSCRIPT:\n$transcript")
                        })
                    })
                }

                val req = Request.Builder()
                    .url("$BASE/chat/completions")
                    .header("Authorization", "Bearer $key")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()

                http.newCall(req).execute().use { r ->
                    val s = r.body?.string() ?: ""
                    if (r.isSuccessful) {
                        val content = JSONObject(s)
                            .getJSONArray("choices").getJSONObject(0)
                            .getJSONObject("message").optString("content").trim()
                        if (content.isNotEmpty())
                            return content.removePrefix("```").removeSuffix("```").trim()
                        lastErr = "Empty response from $model"
                    } else {
                        lastErr = "Llama $model → ${r.code}: ${s.take(200)}"
                        if (r.code == 401 || r.code == 403)
                            throw Exception("Invalid API key")
                    }
                }
            } catch (e: Exception) {
                if (e.message?.contains("Invalid API key") == true) throw e
                lastErr = "Llama $model → ${e.message}"
            }
        }
        throw Exception(lastErr)
    }
}
