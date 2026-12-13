package com.ricardo.jarvis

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
        val brain = findViewById<BrainView>(R.id.brain)
        thread {
            val s = JarvisRepository.fetch()
            runOnUiThread {
                if (s == null) {
                    status.text = "Sem conexão com o servidor do Jarvis"
                    metrics.text = "Configure a URL em Config.kt"
                    brain.intensity = 0.3f
                } else {
                    status.text = "${s.state} • Vida ${s.life}%"
                    metrics.text = "Saldo R$ %.2f\nEvolução %.1f%% • Aprendizado %.1f%%"
                        .format(s.balance, s.evolution, s.learning)
                    brain.intensity = if (s.state.contains("Pesquis", true)) 1f else 0.6f
                }
            }
        }
        WidgetUpdateWorker.schedule(this)
    }
}
