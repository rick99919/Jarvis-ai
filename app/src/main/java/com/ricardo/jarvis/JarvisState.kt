package com.ricardo.jarvis

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Atividade(val texto: String, val horario: String)

data class JarvisState(
    val life: Int, val balance: Double, val evolution: Double,
    val learning: Double, val state: String, val goal: Double,
    val executando: Boolean = false,
    val fazendoAgora: String = "",
    val ultimaAtividade: String = "",
    val ultimaAtividadeEm: String = "",
    val atividadesRecentes: List<Atividade> = emptyList(),
    val leads: Int = -1,
    val propostasEnviadas: Int = -1,
    val propostasLiberadas: Int = -1
)

object JarvisRepository {
    /** Busca o estado real no backend. Retorna null se offline/sem URL (nunca inventa). */
    fun fetch(): JarvisState? {
        if (Config.STATE_URL.isBlank()) return null
        return try {
            val conn = URL(Config.STATE_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000; conn.readTimeout = 8000
            if (conn.responseCode != 200) { conn.disconnect(); return null }
            val raw = conn.inputStream.use { it.readBytes() }
            conn.disconnect()
            if (raw.size > 262144) return null
            val json = JSONObject(String(raw, Charsets.UTF_8))
            val atividades = mutableListOf<Atividade>()
            val arr = json.optJSONArray("atividades_recentes")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    atividades.add(Atividade(item.optString("texto", ""), item.optString("horario", "")))
                }
            }
            JarvisState(
                life = json.optInt("life", 0),
                balance = json.optDouble("balance", 0.0),
                evolution = json.optDouble("evolution", 0.0),
                learning = json.optDouble("learning", 0.0),
                state = json.optString("state", "Ativo"),
                goal = json.optDouble("goal", 0.0),
                executando = json.optBoolean("executando", false),
                fazendoAgora = json.optString("fazendo_agora", ""),
                ultimaAtividade = json.optString("ultima_atividade", ""),
                ultimaAtividadeEm = json.optString("ultima_atividade_em", ""),
                atividadesRecentes = atividades,
                leads = json.optInt("leads", -1),
                propostasEnviadas = json.optInt("propostas_enviadas", -1),
                propostasLiberadas = json.optInt("propostas_liberadas", -1)
            )
        } catch (t: Throwable) { null }
    }
}
