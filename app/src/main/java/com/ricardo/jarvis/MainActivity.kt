package com.ricardo.jarvis

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.content.pm.PackageManager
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
import java.util.Locale
import kotlin.concurrent.thread

/**
 * v1.2.2 — blindagem total: nenhuma falha de desenho, rede, widget,
 * histórico ou formatação derruba a tela. Se algo inesperado acontecer no
 * onCreate, mostra uma tela de erro amigável em vez de fechar.
 *
 * Causa do "abre e fecha" da v1.2/1.2.1: a linha de métricas usava
 * String.format com um "%" não escapado ("vida 42%  ·  saldo R$ %.2f..."),
 * que lança UnknownFormatConversionException assim que os dados chegavam
 * da rede — o app abria e fechava segundos depois.
 */
class MainActivity : AppCompatActivity() {
    private var currentState: JarvisState? = null
    private var brain: BrainView? = null
    private var brainState: TextView? = null
    private var chatHistory: LinearLayout? = null
    private var chatInput: EditText? = null
    private var rootScroll: ScrollView? = null
    private val handler = Handler(Looper.getMainLooper())
    private var voice: VoiceManager? = null
    // Conversa por voz contínua: tocou na esfera uma vez, ela ouve, responde
    // falando e volta a ouvir sozinha. Tocar de novo encerra a conversa.
    private var voiceConversation = false
    private var listenRetries = 0
    private var micButton: Button? = null
    private var errorBubbleShown = false
    private var voiceDiag: TextView? = null
    // Fallback: se a escuta direta falhar rápido 3x seguidas (serviço do
    // aparelho quebrado), usa a janela de voz do sistema (RecognizerIntent),
    // que é o mesmo caminho do ditado do teclado e funciona onde o direto não vai.
    private var useSystemVoice = false
    private var fastFails = 0
    private var systemCancels = 0
    private var systemVoiceOpen = false
    private var lastSystemResultAt = 0L
    private var busyThinkingOrSpeaking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_main)
            setup()
        } catch (t: Throwable) {
            showFriendlyError()
        }
    }

    /** Tela de erro amigável: nunca fecha sem explicar. */
    private fun showFriendlyError() {
        try {
            val tv = TextView(this).apply {
                text = "J A R V I S\n\nOps, Ricardo — algo falhou ao abrir esta tela.\n" +
                    "Fecha o app e abre de novo. Se continuar, me avisa que eu corrijo."
                setTextColor(Color.rgb(245, 214, 123))
                textSize = 17f
                gravity = Gravity.CENTER
                setPadding(64, 64, 64, 64)
                setBackgroundColor(Color.BLACK)
            }
            setContentView(tv)
        } catch (ignored: Throwable) { }
    }

    private fun setup() {
        val status = findViewById<TextView?>(R.id.status)
        val metrics = findViewById<TextView?>(R.id.metrics)
        val reportStatus = findViewById<TextView?>(R.id.report_status)
        val reportNow = findViewById<TextView?>(R.id.report_now)
        val reportList = findViewById<TextView?>(R.id.report_list)
        brain = findViewById(R.id.brain)
        brainState = findViewById(R.id.brain_state)
        chatHistory = findViewById(R.id.chat_history)
        chatInput = findViewById(R.id.chat_input)
        rootScroll = findViewById(R.id.root_scroll)
        micButton = findViewById(R.id.chat_mic)
        voiceDiag = findViewById(R.id.voice_diag)

        try {
            voice = VoiceManager(this,
                onSpeechStart = { setBrainMode(BrainView.Mode.SPEAKING, "falando...") },
                onSpeechDone = {
                    busyThinkingOrSpeaking = false
                    // Terminou de falar: se a conversa por voz está ligada,
                    // volta a ouvir sozinha (mãos livres, estilo ChatGPT).
                    if (voiceConversation && !isFinishing && !isDestroyed) {
                        setBrainMode(BrainView.Mode.LISTENING, "ouvindo você... pode falar (toque na esfera para parar)")
                        handler.postDelayed({
                            try { if (voiceConversation) startListening() } catch (t: Throwable) { }
                        }, 600)
                    } else {
                        setBrainMode(BrainView.Mode.LISTENING, "toque na esfera para falar comigo")
                    }
                },
                onHeard = { heard ->
                    listenRetries = 0
                    try { ask(heard) } catch (t: Throwable) { }
                },
                onListenError = { msg ->
                    try {
                        when {
                            !voiceConversation || isFinishing || isDestroyed -> { }
                            msg == "INDISPONIVEL" -> switchToSystemVoice()
                            msg.startsWith("ERRO|") -> {
                                val parts = msg.split("|")
                                val code = parts.getOrNull(1)?.toIntOrNull() ?: 5
                                val dur = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                                when {
                                    code == 9 -> {
                                        voiceConversation = false
                                        updateVoiceUi()
                                        setDiag("sem permissão do microfone")
                                        addBubble("Ricardo, libera o microfone pra eu te ouvir: Configurações → Apps → Jarvis → Permissões → Microfone → Permitir. Depois toca na esfera.", false)
                                    }
                                    code == 6 || code == 7 -> {
                                        // Silêncio/não entendi: o reconhecedor ESTÁ
                                        // funcionando. Reinicia sem desligar, sempre.
                                        fastFails = 0
                                        listenRetries++
                                        setBrainMode(BrainView.Mode.LISTENING,
                                            "● ouvindo você... pode falar (toque na esfera para parar)")
                                        handler.postDelayed({
                                            try { if (voiceConversation && !busyThinkingOrSpeaking) startListening() } catch (t: Throwable) { }
                                        }, 700)
                                    }
                                    else -> {
                                        // Erro de verdade. Se morre rápido 3x seguidas,
                                        // o serviço direto deste aparelho não vai:
                                        // troca pra janela de voz do sistema.
                                        if (dur < 1800) fastFails++ else fastFails = 0
                                        if (fastFails >= 3 && !useSystemVoice) {
                                            switchToSystemVoice()
                                        } else {
                                            listenRetries++
                                            val wait = if (code == 10) 5000L
                                                else minOf(600L + listenRetries * 400L, 2500L)
                                            setBrainMode(BrainView.Mode.LISTENING,
                                                "● ouvindo... (tentando de novo)")
                                            handler.postDelayed({
                                                try { if (voiceConversation && !busyThinkingOrSpeaking) startListening() } catch (t: Throwable) { }
                                            }, wait)
                                        }
                                    }
                                }
                            }
                            else -> {
                                handler.postDelayed({
                                    try { if (voiceConversation && !busyThinkingOrSpeaking) startListening() } catch (t: Throwable) { }
                                }, 800)
                            }
                        }
                    } catch (t: Throwable) { }
                },
                onDiagnostic = { text -> setDiag(text) },
                onListening = { partial ->
                    try {
                        if (voiceConversation) {
                            listenRetries = 0
                            setBrainMode(BrainView.Mode.LISTENING,
                                if (partial.isBlank() || partial == "...")
                                    "● ouvindo você... pode falar (toque na esfera para parar)"
                                else "● ouvindo: \"$partial\"")
                            updateVoiceUi()
                        }
                    } catch (t: Throwable) { }
                            })
        } catch (t: Throwable) { voice = null }
        try { loadHistory() } catch (t: Throwable) { }
        try {
            brain?.setOnClickListener { toggleVoiceConversation() }
            findViewById<Button?>(R.id.chat_mic)?.setOnClickListener { toggleVoiceConversation() }
            findViewById<Button?>(R.id.chat_send)?.setOnClickListener { safeSend() }
            findViewById<Button?>(R.id.chip_leads)?.setOnClickListener { safeAsk("Quantos leads você tem?") }
            findViewById<Button?>(R.id.chip_vida)?.setOnClickListener { safeAsk("Como está sua vida?") }
            findViewById<Button?>(R.id.chip_agora)?.setOnClickListener { safeAsk("O que você está fazendo agora?") }
        } catch (t: Throwable) { }

        thread {
            val s = try { JarvisRepository.fetch() } catch (t: Throwable) { null }
            runOnUiThread {
                try {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    currentState = s
                    if (s == null) {
                        status?.text = "sem conexão"
                        metrics?.text = "verifique sua internet e reabra o app"
                        reportStatus?.text = "● sem conexão"
                        reportStatus?.setTextColor(Color.rgb(255, 82, 82))
                        reportNow?.text = "Não consegui ler o relatório dela agora."
                        reportList?.text = ""
                        brain?.intensity = 0.3f
                    } else {
                        status?.text = s.state.lowercase(Locale("pt", "BR"))
                        // Sem String.format com % solto: monta na mão, impossível quebrar.
                        metrics?.text = "vida " + s.life + "%  ·  saldo R$ " + fmt2(s.balance) +
                            "  ·  evolução " + fmt1(s.evolution) + "%"
                        if (s.executando) {
                            reportStatus?.text = "● executando"
                            reportStatus?.setTextColor(Color.rgb(126, 148, 136))
                        } else {
                            reportStatus?.text = "● parada"
                            reportStatus?.setTextColor(Color.rgb(255, 82, 82))
                        }
                        val agora = StringBuilder()
                        if (s.fazendoAgora.isNotBlank()) agora.append(s.fazendoAgora)
                        if (s.ultimaAtividade.isNotBlank()) {
                            if (agora.isNotEmpty()) agora.append("\n\n")
                            agora.append("Última atividade")
                            if (s.ultimaAtividadeEm.isNotBlank()) agora.append(" (${s.ultimaAtividadeEm})")
                            agora.append(": ${s.ultimaAtividade}")
                        }
                        reportNow?.text = agora.toString()
                        reportList?.text = if (s.atividadesRecentes.isEmpty()) {
                            "Nenhuma atividade registrada ainda."
                        } else {
                            s.atividadesRecentes.joinToString("\n\n") { a ->
                                if (a.horario.isNotBlank()) "${a.horario} — ${a.texto}" else a.texto
                            }
                        }
                        brain?.intensity = when {
                            s.fazendoAgora.contains("Pesquis", true) -> 1f
                            s.executando -> 0.7f
                            else -> 0.3f
                        }
                    }
                } catch (t: Throwable) { /* UI nunca derruba o app */ }
            }
        }
        try { WidgetUpdateWorker.schedule(this) } catch (t: Throwable) { /* widget é opcional */ }
    }

    private fun fmt2(v: Double): String =
        try { String.format(Locale("pt", "BR"), "%.2f", v) } catch (t: Throwable) { v.toString() }

    private fun fmt1(v: Double): String =
        try { String.format(Locale("pt", "BR"), "%.1f", v) } catch (t: Throwable) { v.toString() }

    private fun setBrainMode(mode: BrainView.Mode, label: String) {
        try {
            brain?.mode = mode
            brainState?.text = label
        } catch (t: Throwable) { }
    }

    private fun safeSend() {
        try {
            val text = chatInput?.text?.toString()?.trim().orEmpty()
            if (text.isEmpty()) return
            chatInput?.text?.clear()
            ask(text)
        } catch (t: Throwable) { }
    }

    private fun safeAsk(question: String) {
        try { ask(question) } catch (t: Throwable) { }
    }

    private fun ask(question: String) {
        busyThinkingOrSpeaking = true
        addBubble(question, true)
        saveMessage(question, true)
        setBrainMode(BrainView.Mode.THINKING, "pensando...")
        thread {
            val answer = try {
                val fresh = try { JarvisRepository.fetch() } catch (t: Throwable) { null }
                if (fresh != null) currentState = fresh
                ChatEngine.reply(question, currentState)
            } catch (t: Throwable) {
                "Ricardo, tive uma falha aqui e não vou inventar resposta. Tenta de novo em instantes."
            }
            runOnUiThread {
                try {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    handler.postDelayed({
                        try {
                            setBrainMode(BrainView.Mode.SPEAKING, "falando...")
                            addBubble(answer, false)
                            saveMessage(answer, false)
                            try { voice?.speak(answer) } catch (t: Throwable) { }
                            // Quem volta pra escuta é o onSpeechDone (fim real
                            // da fala), não um timer chutado.
                        } catch (t: Throwable) { }
                    }, 700)
                } catch (t: Throwable) { }
            }
        }
    }

    private fun toggleVoiceConversation() {
        try {
            if (voiceConversation) {
                voiceConversation = false
                listenRetries = 0
                busyThinkingOrSpeaking = false
                setDiag("")
                try { voice?.stopListening() } catch (t: Throwable) { }
                try { voice?.stopSpeaking() } catch (t: Throwable) { }
                setBrainMode(BrainView.Mode.LISTENING, "toque na esfera para falar comigo")
                updateVoiceUi()
            } else {
                voiceConversation = true
                listenRetries = 0
                fastFails = 0
                systemCancels = 0
                busyThinkingOrSpeaking = false
                errorBubbleShown = false
                setBrainMode(BrainView.Mode.LISTENING, "● ouvindo você... pode falar (toque na esfera para parar)")
                updateVoiceUi()
                startListening()
            }
        } catch (t: Throwable) { }
    }

    private fun setDiag(text: String) {
        try {
            voiceDiag?.text = if (text.isBlank()) "" else "voz: " + text
        } catch (t: Throwable) { }
    }

    private fun startListening() {
        try {
            if (useSystemVoice) { launchSystemVoice(); return }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                try { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 77) } catch (t: Throwable) { }
                addBubble("Ricardo, libera o microfone pra eu te ouvir. Toque em Permitir que eu já começo a ouvir.", false)
                return
            }
            voice?.listen()
        } catch (t: Throwable) { }
    }

    /** Troca pra janela de voz do sistema e já abre. */
    private fun switchToSystemVoice() {
        try {
            if (!useSystemVoice) {
                useSystemVoice = true
                setDiag("escuta direta falhou neste aparelho — usando a janela de voz do sistema")
                if (!errorBubbleShown) {
                    errorBubbleShown = true
                    addBubble("Ricardo, a escuta direta falhou aqui, então vou te ouvir pela janela de voz do sistema. É só falar quando ela abrir.", false)
                }
            }
            try { voice?.stopListening() } catch (t: Throwable) { }
            handler.postDelayed({
                try { if (voiceConversation && !busyThinkingOrSpeaking) launchSystemVoice() } catch (t: Throwable) { }
            }, 500)
        } catch (t: Throwable) { }
    }

    private fun launchSystemVoice() {
        try {
            if (systemVoiceOpen || isFinishing || isDestroyed) return
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Pode falar, Ricardo")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            if (intent.resolveActivity(packageManager) == null) {
                setDiag("nenhuma janela de voz do sistema neste aparelho")
                voiceConversation = false
                updateVoiceUi()
                addBubble("Ricardo, este aparelho não tem janela de voz do sistema. Escreve pra mim que respondo falando.", false)
                return
            }
            systemVoiceOpen = true
            setDiag("ouvindo pela janela de voz do sistema")
            setBrainMode(BrainView.Mode.LISTENING, "● ouvindo você... pode falar")
            @Suppress("DEPRECATION")
            startActivityForResult(intent, 78)
        } catch (t: Throwable) {
            systemVoiceOpen = false
            setDiag("falha ao abrir a janela de voz: " + (t.message ?: t.javaClass.simpleName))
        }
    }

    @Deprecated("deprecated")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        try {
            super.onActivityResult(requestCode, resultCode, data)
            if (requestCode != 78) return
            systemVoiceOpen = false
            lastSystemResultAt = System.currentTimeMillis()
            if (!voiceConversation || isFinishing || isDestroyed) return
            val heard = if (resultCode == Activity.RESULT_OK) {
                data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                    ?.firstOrNull()?.trim().orEmpty()
            } else ""
            if (heard.isNotEmpty()) {
                systemCancels = 0
                setDiag("ouvi: \"" + heard + "\" (janela do sistema)")
                ask(heard)
            } else {
                // Fechou sem falar / não entendeu: reabre sem desligar a
                // conversa, até 3x seguidas (aí pausa e avisa, sem loop).
                systemCancels++
                if (systemCancels >= 3) {
                    voiceConversation = false
                    updateVoiceUi()
                    setDiag("janela de voz fechou sem fala 3x — conversa pausada")
                    setBrainMode(BrainView.Mode.LISTENING, "toque na esfera para falar comigo")
                    addBubble("Pausei a escuta, Ricardo. Toca na esfera quando quiser falar de novo.", false)
                } else {
                    setDiag("janela fechou sem fala (" + systemCancels + "/3) — reabrindo")
                    handler.postDelayed({
                        try { if (voiceConversation && !busyThinkingOrSpeaking) launchSystemVoice() } catch (t: Throwable) { }
                    }, 900)
                }
            }
        } catch (t: Throwable) { }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        try {
            super.onRequestPermissionsResult(requestCode, permissions, grantResults)
            if (requestCode == 77) {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    setBrainMode(BrainView.Mode.LISTENING, "ouvindo você... pode falar")
                    if (voiceConversation) startListening()
                } else {
                    voiceConversation = false
                    updateVoiceUi()
                    setDiag("permissão do microfone negada")
                    addBubble("Sem o microfone eu não consigo te ouvir, Ricardo. Libera em Configurações → Apps → Jarvis → Permissões → Microfone, e toca na esfera.", false)
                }
            }
        } catch (t: Throwable) { }
    }

    /** Indicação visual clara: botão vira ⏹ vermelho enquanto ela ouve. */
    private fun updateVoiceUi() {
        try {
            if (voiceConversation) {
                micButton?.text = "⏹"
                micButton?.setTextColor(Color.rgb(255, 82, 82))
                brainState?.setTextColor(Color.rgb(245, 214, 123))
                brainState?.textSize = 16f
            } else {
                micButton?.text = "🎙"
                micButton?.setTextColor(Color.rgb(245, 214, 123))
                brainState?.setTextColor(Color.rgb(201, 164, 76))
                brainState?.textSize = 14f
            }
        } catch (t: Throwable) { }
    }

    override fun onPause() {
        // NÃO encerra a conversa aqui: o diálogo de permissão do microfone
        // (e qualquer overlay) dispara onPause — era isso que fazia ela
        // "parar" logo depois de apertar. Só para se o app estiver fechando.
        if (isFinishing) {
            voiceConversation = false
            try { voice?.stopListening() } catch (t: Throwable) { }
            try { voice?.stopSpeaking() } catch (t: Throwable) { }
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        try {
            // Não religa se: janela do sistema aberta, acabou de voltar dela
            // (o resultado já cuida do próximo passo) ou ela está falando.
            if (voiceConversation && !isFinishing && !isDestroyed && !systemVoiceOpen &&
                !busyThinkingOrSpeaking &&
                System.currentTimeMillis() - lastSystemResultAt > 1500) {
                setBrainMode(BrainView.Mode.LISTENING, "● ouvindo você... pode falar (toque na esfera para parar)")
                updateVoiceUi()
                handler.postDelayed({
                    try { if (voiceConversation && !busyThinkingOrSpeaking && !systemVoiceOpen) startListening() } catch (t: Throwable) { }
                }, 500)
            }
        } catch (t: Throwable) { }
    }

    override fun onDestroy() {
        try { voice?.release() } catch (t: Throwable) { }
        voice = null
        super.onDestroy()
    }

    private fun addBubble(text: String, fromUser: Boolean) {
        try {
            val history = chatHistory ?: return
            val density = resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()
            val bubble = TextView(this).apply {
                this.text = text
                textSize = 15f
                try {
                    typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
                } catch (t: Throwable) { }
                setLineSpacing(0f, 1.35f)
                setTextColor(if (fromUser) Color.rgb(234, 242, 237) else Color.rgb(245, 230, 196))
                try {
                    setBackgroundResource(if (fromUser) R.drawable.bubble_user else R.drawable.bubble_her)
                } catch (t: Throwable) {
                    setBackgroundColor(if (fromUser) Color.rgb(18, 53, 39) else Color.rgb(23, 19, 10))
                }
                setPadding(dp(18), dp(13), dp(18), dp(13))
                maxWidth = (resources.displayMetrics.widthPixels * 0.78).toInt()
            }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            params.topMargin = dp(10)
            params.gravity = if (fromUser) Gravity.END else Gravity.START
            if (fromUser) params.marginStart = dp(48) else params.marginEnd = dp(48)
            bubble.layoutParams = params
            history.addView(bubble)
            rootScroll?.post {
                try { rootScroll?.fullScroll(ScrollView.FOCUS_DOWN) } catch (t: Throwable) { }
            }
        } catch (t: Throwable) { /* bolha nunca derruba o app */ }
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
        } catch (t: Throwable) { /* histórico local é best-effort */ }
    }

    private fun loadHistory() {
        try {
            val arr = JSONArray(prefs().getString("history", "[]"))
            if (arr.length() == 0) {
                addBubble("Oi, Ricardo. Toque na esfera ou escreva abaixo para conversar comigo. Respondo com meus dados reais: vida, leads, propostas e o que estou fazendo.", false)
                return
            }
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                addBubble(item.optString("text", ""), item.optBoolean("user", false))
            }
        } catch (t: Throwable) { /* sem histórico */ }
    }
}
