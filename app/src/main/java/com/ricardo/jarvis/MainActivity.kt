package com.ricardo.jarvis

import android.graphics.Color
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val status = findViewById<TextView>(R.id.status)
        val metrics = findViewById<TextView>(R.id.metrics)
        val reportStatus = findViewById<TextView>(R.id.report_status)
        val reportNow = findViewById<TextView>(R.id.report_now)
        val reportList = findViewById<TextView>(R.id.report_list)
        val brain = findViewById<BrainView>(R.id.brain)
        thread {
            val s = JarvisRepository.fetch()
            runOnUiThread {
                if (s == null) {
                    status.text = "Sem conexão com o servidor do Jarvis"
                    metrics.text = "Configure a URL em Config.kt"
                    reportStatus.text = "● Sem conexão"
                    reportStatus.setTextColor(Color.rgb(255, 82, 82))
                    reportNow.text = "Não consegui ler o relatório dela agora."
                    reportList.text = ""
                    brain.intensity = 0.3f
                } else {
                    status.text = "${s.state} • Vida ${s.life}%"
                    metrics.text = "Saldo R$ %.2f\nEvolução %.1f%% • Aprendizado %.1f%%"
                        .format(s.balance, s.evolution, s.learning)
                    if (s.executando) {
                        reportStatus.text = "● EXECUTANDO — ela está trabalhando"
                        reportStatus.setTextColor(Color.rgb(0, 230, 118))
                    } else {
                        reportStatus.text = "● PARADA — operações pausadas"
                        reportStatus.setTextColor(Color.rgb(255, 82, 82))
                    }
                    val agora = StringBuilder()
                    if (s.fazendoAgora.isNotBlank()) agora.append(s.fazendoAgora)
                    if (s.ultimaAtividade.isNotBlank()) {
                        if (agora.isNotEmpty()) agora.append("\n\n")
                        agora.append("Última atividade")
                        if (s.ultimaAtividadeEm.isNotBlank()) agora.append(" (${s.ultimaAtividadeEm})")
                        agora.append(": ${s.ultimaAtividade}")
                    }
                    reportNow.text = agora.toString()
                    reportList.text = if (s.atividadesRecentes.isEmpty()) {
                        "Nenhuma atividade registrada ainda."
                    } else {
                        s.atividadesRecentes.joinToString("\n\n") { a ->
                            if (a.horario.isNotBlank()) "${a.horario} — ${a.texto}" else a.texto
                        }
                    }
                    brain.intensity = when {
                        s.fazendoAgora.contains("Pesquis", true) -> 1f
                        s.executando -> 0.7f
                        else -> 0.3f
                    }
                }
            }
        }
        WidgetUpdateWorker.schedule(this)
    }
}
