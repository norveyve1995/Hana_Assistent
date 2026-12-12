package com.hana.asistente

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class GeminiException(val code: Int, val body: String) : Exception("Gemini HTTP $code")

/** Llamada REST mínima a la API de Gemini (sin librerías extra). */
object GeminiClient {

    fun generate(
        apiKey: String,
        model: String,
        systemPrompt: String,
        contents: JSONArray,
        functionDeclarations: JSONArray
    ): JSONObject {
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("contents", contents)
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", functionDeclarations)))
        return post(apiKey, model, body)
    }

    fun post(apiKey: String, model: String, body: JSONObject): JSONObject {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("x-goog-api-key", apiKey)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw GeminiException(code, text)
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}
