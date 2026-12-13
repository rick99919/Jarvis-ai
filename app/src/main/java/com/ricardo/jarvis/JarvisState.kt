package com.ricardo.jarvis

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class JarvisState(
    val life: Int, val balance: Double, val evolution: Double,
    val learning: Double, val state: String, val goal: Double
)

object JarvisRepository {
    /** Busca o estado real no backend. Retorna null se offline/sem URL (nunca inventa). */
    fun fetch(): JarvisState? {
        if (Config.STATE_URL.isBlank()) return null
        return try {
            val conn = URL(Config.STATE_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000; conn.readTimeout = 8000
            if (conn.responseCode != 200) return null
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            JarvisState(
                life = json.optInt("life", 0),
                balance = json.optDouble("balance", 0.0),
                evolution = json.optDouble("evolution", 0.0),
                learning = json.optDouble("learning", 0.0),
                state = json.optString("state", "Ativo"),
                goal = json.optDouble("goal", 0.0)
            )
        } catch (e: Exception) { null }
    }
}
