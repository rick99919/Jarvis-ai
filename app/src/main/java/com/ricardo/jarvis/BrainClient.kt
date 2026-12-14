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

    /**
     * Normaliza o token digitado/colado: remove TODO espaço em branco
     * (começo, meio, fim, quebra de linha) e caracteres invisíveis que o
     * copiar/colar do celular às vezes traz. O Worker faz a mesma limpeza
     * no secret, então espaço acidental de um lado não trava o outro.
     * Por isso o token NÃO deve depender de espaços: use letras/números.
     */
    fun normalizeToken(raw: String?): String = raw.orEmpty()
        .filter { !it.isWhitespace() && it !in "\u200B\u200C\u200D\uFEFF" }

    enum class VerifyResult { OK, REJECTED, NETWORK }

    private fun post(path: String, body: JSONObject, bearer: String?): Pair<Int, JSONObject?> {
        val conn = URL(Config.BACKEND_URL.trimEnd('/') + path).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"; conn.connectTimeout = 8000; conn.readTimeout = 30000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        val cleanBearer = normalizeToken(bearer)
        if (cleanBearer.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $cleanBearer")
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            // Leitura limitada: resposta gigante/quebrada não estoura a memória.
            val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.use { it.readBytes() } ?: ByteArray(0)
            val text = String(raw.copyOf(minOf(raw.size, 262144)), Charsets.UTF_8)
            val json = if (text.isBlank()) null else try { JSONObject(text) } catch (t: Throwable) { null }
            return code to json
        } finally { try { conn.disconnect() } catch (t: Throwable) { } }
    }

    /**
     * Confere se o token do aparelho (colado pelo Ricardo e salvo só neste
     * celular) é aceito pelo backend, distinguindo senha recusada (401)
     * de falha de rede — antes os dois viravam a mesma mensagem.
     */
    fun verifyDeviceToken(deviceToken: String): VerifyResult {
        val clean = normalizeToken(deviceToken)
        if (!configured() || clean.isBlank()) return VerifyResult.REJECTED
        return try {
            val (code, resp) = post("/v1/session", JSONObject().put("device", "jarvis-android"), clean)
            when {
                code in 200..299 && resp?.optString("token").orEmpty().isNotBlank() -> VerifyResult.OK
                code == 401 || code == 403 -> VerifyResult.REJECTED
                else -> VerifyResult.NETWORK
            }
        } catch (t: Throwable) { VerifyResult.NETWORK }
    }

    /**
     * Pareamento por código curto (6 dígitos, validade curta, uso único):
     * troca o código pelo token do aparelho no servidor. Retorna o token
     * recebido ou null (código errado/expirado/sem rede). O token nunca
     * vem embutido no APK — só chega por esta troca, uma vez.
     */
    fun pairWithCode(code: String): String? {
        val clean = code.filter { it.isDigit() }
        if (!configured() || clean.length != 6) return null
        return try {
            val (httpCode, resp) = post("/v1/pair", JSONObject().put("code", clean), null)
            if (httpCode in 200..299) normalizeToken(resp?.optString("deviceToken")).takeIf { it.isNotBlank() }
            else null
        } catch (t: Throwable) { null }
    }

    /** Pergunta ao cérebro; null = backend indisponível/sem token (fallback local). */
    fun ask(question: String, memories: List<String>, stateSummary: String, deviceToken: String): String? {
        if (!configured() || deviceToken.isBlank()) return null
        return try {
            // 1) token efêmero (curta duração), emitido pelo backend
            val (sessionCode, tokenResp) = post("/v1/session", JSONObject().put("device", "jarvis-android"), deviceToken)
            if (sessionCode !in 200..299) return null
            val ephemeral = tokenResp?.optString("token").orEmpty()
            if (ephemeral.isBlank()) return null
            // 2) conversa com personalidade + memórias relevantes + estado real
            val resp = post("/v1/chat", JSONObject()
                .put("message", question)
                .put("personality", Personality.SYSTEM_PROMPT)
                .put("personalityVersion", Personality.VERSION)
                .put("memories", JSONArray(memories))
                .put("state", stateSummary), ephemeral).second
            resp?.optString("reply")?.takeIf { it.isNotBlank() }
        } catch (t: Throwable) { null }
    }
}
