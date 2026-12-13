package com.ricardo.jarvis

object Config {
    /** Estado real público da agente (somente leitura, sem dados pessoais). */
    const val STATE_URL: String = "https://raw.githubusercontent.com/rick99919/Jarvis-ai/main/estado.json"

    /**
     * Backend do cérebro da Sexta-Feira (Cloudflare Worker, HTTPS).
     * A chave do Gemini fica só no servidor (secret da Cloudflare).
     * NUNCA coloque chave de provedor de IA neste arquivo/APK.
     */
    const val BACKEND_URL: String = "https://sexta-feira-cerebro.rc685211.workers.dev"

    /**
     * Token do aparelho: fica VAZIO no APK de propósito. O Ricardo cola
     * uma vez no campo dentro do app e ele fica salvo só neste celular
     * (SharedPreferences), nunca no código nem no repositório.
     */
    const val DEVICE_TOKEN: String = ""
}
