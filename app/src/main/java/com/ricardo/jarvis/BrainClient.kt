package com.ricardo.jarvis

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cliente do cérebro por API via BACKEND seguro.
 * Nenhuma chave de provedor no APK: o app pede um token efêmero ao backend
 * (autenticado pelo token do aparelho) e conversa com /v1/chat.
 * Sem backend configurado, retorna null e o app usa a camada local honesta.
 */
object BrainClient {
    fun configured(): Boolean = Config.BACKEND_URL.isNotBlank()

    private fun post(path: String, body: JSONObject, bearer: String?): JSONObject? {
        val conn = URL(Config.BACKEND_URL.trimEnd('/') + path).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"; conn.connectTimeout = 8000; conn.readTimeout = 30000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        if (!bearer.isNullOrBlank()) conn.setRequestProperty("Authorization", "Bearer $bearer")
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
        if (text.isBlank()) return null
        return try { JSONObject(text) } catch (t: Throwable) { null }
    }

    /** Pergunta ao cérebro; null = backend indisponível/não configurado (fallback local). */
    fun ask(question: String, memories: List<String>, stateSummary: String): String? {
        if (!configured()) return null
        return try {
            // 1) token efêmero (curta duração), emitido pelo backend
            val tokenResp = post("/v1/session", JSONObject().put("device", "jarvis-android"), Config.DEVICE_TOKEN)
            val ephemeral = tokenResp?.optString("token").orEmpty()
            if (ephemeral.isBlank()) return null
            // 2) conversa com personalidade + memórias relevantes + estado real
            val resp = post("/v1/chat", JSONObject()
                .put("message", question)
                .put("personality", Personality.SYSTEM_PROMPT)
                .put("personalityVersion", Personality.VERSION)
                .put("memories", JSONArray(memories))
                .put("state", stateSummary), ephemeral)
            resp?.optString("reply")?.takeIf { it.isNotBlank() }
        } catch (t: Throwable) { null }
    }
}
