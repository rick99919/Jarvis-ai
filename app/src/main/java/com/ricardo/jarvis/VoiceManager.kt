package com.ricardo.jarvis

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Voz dela: TTS nativo pt-BR + reconhecimento de fala. Tudo blindado. */
class VoiceManager(
    context: Context,
    private val onSpeechStart: () -> Unit,
    private val onSpeechDone: () -> Unit,
    private val onHeard: (String) -> Unit,
    private val onListenError: (String) -> Unit,
    private val onListening: (String) -> Unit = {},
    private val onDiagnostic: (String) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pending = ArrayDeque<String>()
    private var recognizer: SpeechRecognizer? = null
    // Conta frases na fila do TTS: onSpeechDone só dispara quando ela termina TODAS.
    @Volatile private var utterancesLeft = 0
    // Quando nós mesmos paramos a fala (ex.: pra ouvir), os callbacks de fim
    // não podem disparar onSpeechDone — senão a escuta liga duas vezes.
    @Volatile private var suppressDoneUntil = 0L
    @Volatile private var speakToken = 0
    @Volatile private var released = false
    // Estado da sessão de escuta. ATENÇÃO (bug da v1.3.3): o listener NÃO pode
    // capturar uma "geração" fixa na criação — o recognizer é reutilizado e
    // todos os callbacks seguintes eram ignorados (ligava e desligava sozinho).
    // Quem manda é este estado, atualizado a cada sessão.
    @Volatile private var sessionActive = false
    @Volatile private var terminalHandled = true
    @Volatile private var suppressTerminal = 0
    @Volatile private var startToken = 0
    @Volatile private var startedAt = 0L
    @Volatile private var serviceLabel = "padrão do aparelho"

    private fun diag(text: String) {
        handler.post { try { onDiagnostic(text) } catch (t: Throwable) { } }
    }

    /** Nome simples de cada erro do reconhecedor, pra mostrar na tela. */
    private fun errorSimple(code: Int): String = when (code) {
        1 -> "a internet demorou demais"
        2 -> "sem internet pro reconhecimento"
        3 -> "erro de áudio (microfone ocupado?)"
        4 -> "o servidor de voz falhou"
        5 -> "erro interno do reconhecedor"
        6 -> "silêncio (ninguém falou)"
        7 -> "não entendi o que foi falado"
        8 -> "reconhecedor ocupado"
        9 -> "sem permissão do microfone"
        10 -> "muitas tentativas seguidas"
        11 -> "servidor de voz desconectou"
        12 -> "idioma não suportado"
        13 -> "idioma indisponível no aparelho"
        else -> "erro desconhecido"
    }

    init {
        try {
            tts = TextToSpeech(appContext) { status ->
                try {
                    if (status == TextToSpeech.SUCCESS) {
                        val loc = Locale("pt", "BR")
                        val r = try { tts?.setLanguage(loc) } catch (t: Throwable) { TextToSpeech.LANG_NOT_SUPPORTED }
                        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                            try { tts?.language = Locale.getDefault() } catch (t: Throwable) { }
                        }
                        // Voz humanizada: escolhe a melhor voz pt-BR instalada
                        // (neural/alta qualidade primeiro), ritmo e tom naturais.
                        try { selectBestVoice(loc) } catch (t: Throwable) { }
                        try { tts?.setSpeechRate(0.96f) } catch (t: Throwable) { }
                        try { tts?.setPitch(1.0f) } catch (t: Throwable) { }
                        try {
                            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(id: String?) { handler.post { try { onSpeechStart() } catch (t: Throwable) { } } }
                                override fun onDone(id: String?) { utteranceFinished() }
                                @Deprecated("deprecated") override fun onError(id: String?) { utteranceFinished() }
                                override fun onError(id: String?, code: Int) { utteranceFinished() }
                            })
                        } catch (t: Throwable) { }
                        ttsReady = true
                        handler.post { flushPending() }
                    }
                } catch (t: Throwable) { }
            }
        } catch (t: Throwable) { tts = null }
    }

    private fun selectBestVoice(loc: Locale) {
        try {
            val voices = tts?.voices ?: return
            val pt = voices.filter { v ->
                try { v.locale?.language == "pt" } catch (t: Throwable) { false }
            }
            if (pt.isEmpty()) return
            fun score(v: android.speech.tts.Voice): Int {
                var sc = 0
                try {
                    val name = (v.name ?: "").lowercase(Locale.ROOT)
                    if (v.locale?.country == "BR") sc += 40
                    // Vozes neurais/de alta qualidade costumam trazer estes marcadores
                    if ("neural" in name || "wavenet" in name || "natural" in name) sc += 60
                    if ("high" in name || "hq" in name || "premium" in name) sc += 30
                    if ("network" in name) sc += 15
                    if ("local" in name) sc += 5
                    sc += try { v.quality } catch (t: Throwable) { 0 } / 10
                    sc -= try { v.latency } catch (t: Throwable) { 0 } / 100
                    // Evita vozes marcadas como robóticas/compactas quando há alternativa
                    if ("compact" in name || "robot" in name || "synth" in name) sc -= 25
                } catch (t: Throwable) { }
                return sc
            }
            val best = pt.maxByOrNull { score(it) } ?: return
            try { tts?.voice = best } catch (t: Throwable) { }
            try { tts?.language = best.locale ?: loc } catch (t: Throwable) { }
        } catch (t: Throwable) { }
    }

    private fun utteranceFinished() {
        handler.post {
            try {
                if (System.currentTimeMillis() < suppressDoneUntil) return@post
                utterancesLeft = maxOf(0, utterancesLeft - 1)
                if (utterancesLeft == 0) onSpeechDone()
            } catch (t: Throwable) { }
        }
    }

    private fun flushPending() {
        try {
            while (pending.isNotEmpty()) speakNow(pending.removeFirst(), false)
        } catch (t: Throwable) { }
    }

    fun speak(text: String) {
        try {
            val clean = text.replace(Regex("[●•*_#>]"), " ").trim()
            if (clean.isEmpty() || released) return
            if (!ttsReady || tts == null) { pending.addLast(clean); return }
            speakNow(clean, true)
        } catch (t: Throwable) { }
    }

    private fun speakNow(text: String, flush: Boolean) {
        try {
            val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            // Frases curtas: fila natural, sem cortar no meio.
            val parts = text.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
            if (parts.isEmpty()) return
            val token = ++speakToken
            utterancesLeft = if (flush) parts.size else utterancesLeft + parts.size
            val estMs = 4000L + text.length * 90L
            handler.postDelayed({
                try {
                    if (token == speakToken && utterancesLeft > 0 &&
                        System.currentTimeMillis() >= suppressDoneUntil) {
                        utterancesLeft = 0
                        onSpeechDone()
                    }
                } catch (t: Throwable) { }
            }, estMs)
            parts.forEachIndexed { i, part ->
                try {
                    tts?.speak(part, if (i == 0) mode else TextToSpeech.QUEUE_ADD, null, "jarvis-" + System.nanoTime() + "-" + i)
                } catch (t: Throwable) { }
            }
        } catch (t: Throwable) { }
    }

    fun stopSpeaking() {
        utterancesLeft = 0
        suppressDoneUntil = System.currentTimeMillis() + 1500
        try { tts?.stop() } catch (t: Throwable) { }
    }

    /** Cria o recognizer preferindo o serviço do Google (o padrão de alguns
     *  aparelhos, ex. assistente do fabricante, falha na hora). */
    private fun ensureRecognizer(): Boolean {
        if (recognizer != null) return true
        var component: ComponentName? = null
        try {
            val services = appContext.packageManager.queryIntentServices(
                Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0)
            val chosen = services.firstOrNull {
                it.serviceInfo?.packageName == "com.google.android.googlequicksearchbox"
            } ?: services.firstOrNull()
            if (chosen?.serviceInfo != null) {
                component = ComponentName(chosen.serviceInfo.packageName, chosen.serviceInfo.name)
                serviceLabel = chosen.serviceInfo.packageName
            }
        } catch (t: Throwable) { }
        recognizer = try {
            if (component != null) SpeechRecognizer.createSpeechRecognizer(appContext, component)
            else SpeechRecognizer.createSpeechRecognizer(appContext)
        } catch (t: Throwable) {
            try { SpeechRecognizer.createSpeechRecognizer(appContext) } catch (t2: Throwable) { null }
        }
        val rec = recognizer ?: return false
        // Listener SEM capturar geração: lê o estado atual da sessão.
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {
                if (sessionActive) handler.post { try { onListening("") } catch (t: Throwable) { } }
            }
            override fun onBeginningOfSpeech() {
                if (sessionActive) handler.post { try { onListening("...") } catch (t: Throwable) { } }
            }
            override fun onRmsChanged(v: Float) { }
            override fun onBufferReceived(b: ByteArray?) { }
            override fun onEndOfSpeech() { }
            override fun onError(code: Int) {
                handler.post {
                    try {
                        if (suppressTerminal > 0) { suppressTerminal--; return@post }
                        if (terminalHandled) return@post
                        terminalHandled = true
                        sessionActive = false
                        val dur = System.currentTimeMillis() - startedAt
                        diag("último erro: código " + code + " — " + errorSimple(code) +
                            " (depois de " + (dur / 1000.0) + "s) • serviço: " + serviceLabel)
                        // Reconhecedor travado (interno/ocupado): destrói pra
                        // próxima tentativa nascer limpa.
                        if (code == 5 || code == 8) destroyRecognizer()
                        onListenError("ERRO|" + code + "|" + dur + "|" + errorSimple(code))
                    } catch (t: Throwable) { }
                }
            }
            override fun onResults(results: Bundle?) {
                handler.post {
                    try {
                        if (suppressTerminal > 0) { suppressTerminal--; return@post }
                        if (terminalHandled) return@post
                        terminalHandled = true
                        sessionActive = false
                        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val heard = list?.firstOrNull()?.trim().orEmpty()
                        if (heard.isNotEmpty()) {
                            diag("ouvi: \"" + heard + "\" • serviço: " + serviceLabel)
                            onHeard(heard)
                        } else {
                            val dur = System.currentTimeMillis() - startedAt
                            diag("último erro: código 7 — não entendi • serviço: " + serviceLabel)
                            onListenError("ERRO|7|" + dur + "|não entendi o que foi falado")
                        }
                    } catch (t: Throwable) { }
                }
            }
            override fun onPartialResults(p: Bundle?) {
                if (!sessionActive) return
                try {
                    val partial = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (partial.isNotEmpty()) handler.post {
                        try { onListening(partial) } catch (t: Throwable) { }
                    }
                } catch (t: Throwable) { }
            }
            override fun onEvent(type: Int, p: Bundle?) { }
        })
        return true
    }

    fun listen() {
        try {
            stopSpeaking()
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                diag("reconhecimento direto indisponível neste aparelho — usando a janela de voz do sistema")
                onListenError("INDISPONIVEL")
                return
            }
            if (!ensureRecognizer()) {
                diag("não consegui criar o reconhecedor — usando a janela de voz do sistema")
                onListenError("INDISPONIVEL")
                return
            }
            val token = ++startToken
            // Só cancela se havia sessão ativa (cancelar à toa gera erro
            // atrasado que derruba a sessão nova). O erro desse cancel é
            // suprimido uma vez.
            if (sessionActive) {
                suppressTerminal++
                sessionActive = false
                try { recognizer?.cancel() } catch (t: Throwable) { }
            }
            handler.postDelayed({
                try {
                    if (token != startToken || released) return@postDelayed
                    if (!ensureRecognizer()) { onListenError("INDISPONIVEL"); return@postDelayed }
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 20000L)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 12000L)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 8000L)
                    }
                    terminalHandled = false
                    sessionActive = true
                    startedAt = System.currentTimeMillis()
                    diag("ouvindo (direto) • serviço: " + serviceLabel)
                    recognizer?.startListening(intent)
                } catch (t: Throwable) {
                    sessionActive = false
                    terminalHandled = true
                    diag("falha ao ligar a escuta: " + (t.message ?: t.javaClass.simpleName))
                    try { onListenError("ERRO|5|0|erro interno do reconhecedor") } catch (ignored: Throwable) { }
                }
            }, 350)
        } catch (t: Throwable) {
            try { onListenError("ERRO|5|0|erro interno do reconhecedor") } catch (ignored: Throwable) { }
        }
    }

    /** Encerra a escuta de verdade (só quando ele toca de novo pra parar). */
    fun stopListening() {
        startToken++
        if (sessionActive) suppressTerminal++
        sessionActive = false
        terminalHandled = true
        try { recognizer?.cancel() } catch (t: Throwable) { }
    }

    private fun destroyRecognizer() {
        try { recognizer?.cancel() } catch (t: Throwable) { }
        try { recognizer?.destroy() } catch (t: Throwable) { }
        recognizer = null
    }

    fun release() {
        released = true
        try { pending.clear() } catch (t: Throwable) { }
        destroyRecognizer()
        try { tts?.stop() } catch (t: Throwable) { }
        try { tts?.shutdown() } catch (t: Throwable) { }
        tts = null; ttsReady = false
    }
}
