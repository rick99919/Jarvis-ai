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
            setBrainMode(BrainView.Mode.LISTENING, "ouvindo você...")
            chatInput.requestFocus()
        }
        findViewById<Button>(R.id.chat_send).setOnClickListener { sendChat() }
        findViewById<Button>(R.id.chip_leads).setOnClickListener { ask("Quantos leads você tem?") }
        findViewById<Button>(R.id.chip_vida).setOnClickListener { ask("Como está sua vida?") }
        findViewById<Button>(R.id.chip_agora).setOnClickListener { ask("O que você está fazendo agora?") }

        thread {
            val s = JarvisRepository.fetch()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                currentState = s
                if (s == null) {
                    status.text = "sem conexão"
                    metrics.text = "verifique sua internet e reabra o app"
                    reportStatus.text = "● sem conexão"
                    reportStatus.setTextColor(Color.rgb(255, 82, 82))
                    reportNow.text = "Não consegui ler o relatório dela agora."
                    reportList.text = ""
                    brain.intensity = 0.3f
                } else {
                    status.text = s.state.lowercase()
                    metrics.text = "vida ${s.life}%  ·  saldo R$ %.2f  ·  evolução %.1f%%"
                        .format(s.balance, s.evolution)
                    if (s.executando) {
                        reportStatus.text = "● executando"
                        reportStatus.setTextColor(Color.rgb(126, 148, 136))
                    } else {
                        reportStatus.text = "● parada"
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
        try { WidgetUpdateWorker.schedule(this) } catch (e: Exception) { /* widget é opcional */ }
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
        setBrainMode(BrainView.Mode.THINKING, "pensando...")
        thread {
            val fresh = JarvisRepository.fetch()
            if (fresh != null) currentState = fresh
            val answer = ChatEngine.reply(question, currentState)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                handler.postDelayed({
                    setBrainMode(BrainView.Mode.SPEAKING, "falando...")
                    addBubble(answer, false)
                    saveMessage(answer, false)
                    handler.postDelayed({
                        setBrainMode(BrainView.Mode.LISTENING, "ouvindo você...")
                    }, 1800)
                }, 700)
            }
        }
    }

    private fun addBubble(text: String, fromUser: Boolean) {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val bubble = TextView(this).apply {
            this.text = text
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
            setLineSpacing(0f, 1.35f)
            setTextColor(if (fromUser) Color.rgb(234, 242, 237) else Color.rgb(245, 230, 196))
            setBackgroundResource(if (fromUser) R.drawable.bubble_user else R.drawable.bubble_her)
            setPadding(dp(18), dp(13), dp(18), dp(13))
            maxWidth = (resources.displayMetrics.widthPixels * 0.78).toInt()
        }
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        params.topMargin = dp(10)
        params.gravity = if (fromUser) Gravity.END else Gravity.START
        if (fromUser) params.marginStart = dp(48) else params.marginEnd = dp(48)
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
