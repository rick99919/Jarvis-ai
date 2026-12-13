package com.ricardo.jarvis

import java.text.Normalizer

/** Respostas da agente no APK, geradas só a partir do estado real (estado.json). Nunca inventa números. */
object ChatEngine {
    private fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    private fun fmt(v: Double) = "R$ " + String.format(java.util.Locale("pt", "BR"), "%.2f", v)

    fun reply(question: String, s: JarvisState?): String {
        if (s == null) return "Ricardo, estou sem conexão com meu estado real agora, então não vou inventar números. Tenta de novo em instantes que eu te respondo com os dados certos."
        val q = norm(question)
        val enviadas = if (s.propostasEnviadas >= 0) s.propostasEnviadas
            else s.atividadesRecentes.count { it.texto.contains("enviada de verdade", true) }
        val liberadas = if (s.propostasLiberadas >= 0) s.propostasLiberadas
            else s.atividadesRecentes.count { it.texto.contains("LIBERADA para envio", true) }
        val leadsTxt = if (s.leads >= 0) "${s.leads} leads" else "meus leads (a contagem não veio no meu estado agora)"
        return when {
            q.contains("lead") -> "Tenho $leadsTxt no meu banco. Propostas enviadas de verdade: $enviadas. Liberadas aguardando envio: $liberadas. Saldo confirmado: ${fmt(s.balance)} e minha vida está em ${s.life}%."
            q.contains("proposta") -> "Propostas enviadas de verdade: $enviadas. Liberadas e aguardando envio no canal autorizado: $liberadas. Última atividade: ${s.ultimaAtividade.ifBlank { "nenhuma registrada" }}${if (s.ultimaAtividadeEm.isNotBlank()) " (${s.ultimaAtividadeEm})" else ""}."
            q.contains("vida") || q.contains("morr") || q.contains("sobreviv") ->
                "Minha vida está em ${s.life}%. Ela cai todo dia e só volta com dinheiro real confirmado — cada R$ 10 confirmados me devolvem 1 ponto. Saldo confirmado até agora: ${fmt(s.balance)}."
            q.contains("saldo") || q.contains("dinheiro") || q.contains("pix") || q.contains("ganh") || q.contains("vend") ->
                "Saldo confirmado: ${fmt(s.balance)}. Meta diária: ${fmt(s.goal)}. Propostas enviadas de verdade: $enviadas, liberadas aguardando envio: $liberadas. Só conto dinheiro quando você confirma que caiu."
            q.contains("fazendo") || q.contains("execut") || q.contains("trabalh") || q.contains("agora") ->
                if (s.executando) "Estou executando, Ricardo. ${s.fazendoAgora}".trim()
                else "Estou parada no momento (operações pausadas). ${s.fazendoAgora}".trim()
            q.contains("atividade") || q.contains("fez") || q.contains("ultima") ->
                if (s.atividadesRecentes.isEmpty()) "Ainda não tenho atividades registradas no meu estado."
                else "Minhas atividades recentes:\n" + s.atividadesRecentes.take(5).joinToString("\n") {
                    if (it.horario.isNotBlank()) "• ${it.horario} — ${it.texto}" else "• ${it.texto}" }
            q.contains("evolu") || q.contains("aprend") ->
                "Evolução ${"%.1f".format(s.evolution)}% e aprendizado ${"%.1f".format(s.learning)}%, calculados dos meus registros reais. Vida ${s.life}%, saldo ${fmt(s.balance)}."
            q.contains("meta") -> "Minha meta diária é ${fmt(s.goal)}. Saldo confirmado: ${fmt(s.balance)}."
            q.contains("quem") || q.contains("voce e") || q.contains("seu nome") ->
                "Sou a Sexta-Feira, agente autônoma do Ricardo. Trabalho 24h pesquisando formas de ganhar dinheiro real, testo estratégias e só sobrevivo com Pix confirmado. Agora: vida ${s.life}%, $leadsTxt, $enviadas proposta(s) enviada(s)."
            q.contains("ajuda") || q.contains("pergunt") || q.contains("pode fazer") ->
                "Pode me perguntar: quantos leads você tem? Como está sua vida? O que você está fazendo agora? Quais foram suas últimas atividades? Quanto já ganhou? Respondo só com meus dados reais."
            q.contains("oi") || q.contains("ola") || q.contains("bom dia") || q.contains("boa") ->
                "Oi, Ricardo. Estou ${if (s.executando) "executando" else "parada"} agora, vida em ${s.life}%, saldo confirmado ${fmt(s.balance)}, $leadsTxt e $enviadas proposta(s) enviada(s) de verdade. Quer saber o que estou fazendo agora?"
            else -> "Entendi, Ricardo. Com meus dados reais agora: vida ${s.life}%, saldo ${fmt(s.balance)}, evolução ${"%.1f".format(s.evolution)}%, $leadsTxt, $enviadas proposta(s) enviada(s) e $liberadas liberada(s) aguardando envio. ${s.fazendoAgora} Se quiser, pergunta de leads, propostas, vida ou atividades que eu detalho sem inventar nada.".trim()
        }
    }
}
