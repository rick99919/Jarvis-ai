package com.ricardo.jarvis

object Config {
    /** Estado real público da agente (somente leitura, sem dados pessoais). */
    const val STATE_URL: String = "https://raw.githubusercontent.com/rick99919/Jarvis-ai/main/estado.json"

    /**
     * Backend do cérebro (Jarvis 2.0). Vazio = cérebro por API desligado e o
     * app usa memória + personalidade locais, sem inventar.
     * Quando o backend estiver hospedado, coloque aqui a URL HTTPS dele.
     * NUNCA coloque chave de provedor de IA neste arquivo/APK.
     */
    const val BACKEND_URL: String = ""

    /**
     * Token do aparelho (autentica este celular no backend; revogável).
     * Não é chave de IA. Preencher só com o token emitido pelo backend.
     */
    const val DEVICE_TOKEN: String = ""
}
