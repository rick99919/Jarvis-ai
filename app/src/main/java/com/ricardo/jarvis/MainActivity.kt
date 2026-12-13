package com.ricardo.jarvis

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private var currentState: JarvisState? = null
    private lateinit var brain: BrainView
    private lateinit var brainState: TextView
    private lateinit var chatHistory: LinearLayout
    private lateinit var chatInput: EditText
    private lateinit var rootScroll: ScrollView
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val status = findViewById<TextView>(R.id.status)
        val metrics = findViewById<TextView>(R.id.metrics)
        val reportStatus = findViewById<TextView>(R.id.report_status)
        val reportNow = findViewById<TextView>(R.id.report_now)
        val reportList = findViewById<TextView>(R.id.report_list)
        brain = findViewById(R.id.brain)
        brainState = findViewById(R.id.brain_state)
        chatHistory = findViewById(R.id.chat_history)
        chatInput = findViewById(R.id.chat_input)
        rootScroll = findViewById(R.id.root_scroll)

        loadHistory()
        brain.setOnClickListener {
            setBrainMode(BrainView.Mode.LISTENING, "● Ouvindo você... escreva sua pergunta abaixo")
            chatInput.requestFocus()
        }
        findViewById<Button>(R.id.chat_send).setOnClickListener { sendChat() }
        findViewById<Button>(R.id.chip_leads).setOnClickListener { ask("Quantos leads você tem?") }
        findViewById<Button>(R.id.chip_vida).setOnClickListener { ask("Como está sua vida?") }
        findViewById<Button>(R.id.chip_agora).setOnClickListener { ask("O que você está fazendo agora?") }

        thread {
            val s = JarvisRepository.fetch()
            runOnUiThread {
                currentState = s
                if (s == null) {
                    status.text = "Sem conexão com o servidor do Jarvis"
                    metrics.text = "Verifique sua internet e reabra o app"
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

    private fun setBrainMode(mode: BrainView.Mode, label: String) {
        brain.mode = mode
        brainState.text = label
    }

    private fun sendChat() {
        val text = chatInput.text.toString().trim()
        if (text.isEmpty()) return
        chatInput.text.clear()
        ask(text)
    }

    private fun ask(question: String) {
        addBubble(question, true)
        saveMessage(question, true)
        setBrainMode(BrainView.Mode.THINKING, "● Pensando...")
        thread {
            val fresh = JarvisRepository.fetch()
            if (fresh != null) currentState = fresh
            val answer = ChatEngine.reply(question, currentState)
            runOnUiThread {
                handler.postDelayed({
                    setBrainMode(BrainView.Mode.SPEAKING, "● Falando...")
                    addBubble(answer, false)
                    saveMessage(answer, false)
                    handler.postDelayed({
                        setBrainMode(BrainView.Mode.LISTENING, "● Ouvindo você... escreva sua pergunta abaixo")
                    }, 1800)
                }, 700)
            }
        }
    }

    private fun addBubble(text: String, fromUser: Boolean) {
        val bubble = TextView(this).apply {
            this.text = if (fromUser) "Você: $text" else "Ela: $text"
            textSize = 15f
            setTextColor(if (fromUser) Color.WHITE else Color.rgb(255, 213, 79))
            setBackgroundColor(if (fromUser) Color.rgb(18, 36, 26) else Color.rgb(36, 28, 8))
            setPadding(24, 16, 24, 16)
            gravity = if (fromUser) Gravity.END else Gravity.START
        }
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        params.topMargin = 10
        bubble.layoutParams = params
        chatHistory.addView(bubble)
        rootScroll.post { rootScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun prefs() = getSharedPreferences("jarvis_chat", MODE_PRIVATE)

    private fun saveMessage(text: String, fromUser: Boolean) {
        try {
            val arr = JSONArray(prefs().getString("history", "[]"))
            arr.put(JSONObject().put("text", text).put("user", fromUser))
            val trimmed = JSONArray()
            val start = maxOf(0, arr.length() - 100)
            for (i in start until arr.length()) trimmed.put(arr.get(i))
            prefs().edit().putString("history", trimmed.toString()).apply()
        } catch (e: Exception) { /* histórico local é best-effort */ }
    }

    private fun loadHistory() {
        try {
            val arr = JSONArray(prefs().getString("history", "[]"))
            if (arr.length() == 0) {
                addBubble("Oi, Ricardo. Toque no meu cérebro ou escreva abaixo para conversar comigo. Respondo com meus dados reais: vida, leads, propostas e o que estou fazendo.", false)
                return
            }
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                addBubble(item.optString("text", ""), item.optBoolean("user", false))
            }
        } catch (e: Exception) { /* sem histórico */ }
    }
}
