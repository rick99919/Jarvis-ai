package com.ricardo.jarvis

object Config {
    /**
     * URL do backend do Jarvis.
     * TROQUE pela URL pública real quando existir (ex.: "https://seu-servidor.com/jarvis/state").
     * O endpoint deve devolver JSON assim:
     * {"life":42,"balance":0.0,"evolution":16.3,"learning":16.5,"state":"Trabalhando","goal":100}
     * Enquanto estiver vazio, o app mostra "sem conexão" e NÃO inventa números.
     */
    const val STATE_URL: String = "https://raw.githubusercontent.com/rick99919/Jarvis-ai/main/estado.json"
}
