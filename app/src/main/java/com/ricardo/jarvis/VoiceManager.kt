package com.ricardo.jarvis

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
    private val onListening: (String) -> Unit = {}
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
    // Geração da escuta: callbacks de uma sessão antiga (cancelada/reiniciada)
    // são ignorados, senão um onError atrasado derruba a escuta nova.
    @Volatile private var listenGen = 0
    @Volatile private var listening = false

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

    fun listen() {
        try {
            stopSpeaking()
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                onListenError("Reconhecimento de voz não disponível neste aparelho. Escreve pra mim que respondo falando.")
                return
            }
            val gen = ++listenGen
            // Reutiliza o MESMO recognizer: destruir e recriar a cada escuta
            // gera ERROR_RECOGNIZER_BUSY/ERROR_CLIENT e a escuta "para" sozinha.
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
                recognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(p: Bundle?) {
                        if (gen == listenGen) handler.post { try { onListening("") } catch (t: Throwable) { } }
                    }
                    override fun onBeginningOfSpeech() {
                        if (gen == listenGen) handler.post { try { onListening("...") } catch (t: Throwable) { } }
                    }
                    override fun onRmsChanged(v: Float) { }
                    override fun onBufferReceived(b: ByteArray?) { }
                    override fun onEndOfSpeech() { }
                    override fun onError(code: Int) {
                        if (gen != listenGen) return
                        listening = false
                        handler.post {
                            try {
                                onListenError(when (code) {
                                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                                        "PERMISSAO: preciso da permissão do microfone pra te ouvir."
                                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                        "REDE: sem internet pro reconhecimento agora, tentando de novo..."
                                    // Silêncio, sem match, ocupado, cliente: NÃO é fim
                                    // da conversa — quem chama reinicia a escuta.
                                    else -> "RETRY"
                                })
                            } catch (t: Throwable) { }
                        }
                    }
                    override fun onResults(results: Bundle?) {
                        if (gen != listenGen) return
                        listening = false
                        try {
                            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val heard = list?.firstOrNull()?.trim().orEmpty()
                            handler.post {
                                try {
                                    if (heard.isNotEmpty()) onHeard(heard) else onListenError("RETRY")
                                } catch (t: Throwable) { }
                            }
                        } catch (t: Throwable) { }
                    }
                    override fun onPartialResults(p: Bundle?) {
                        if (gen != listenGen) return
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
            }
            // Cancela a sessão anterior e espera um instante antes de começar:
            // startListening colado no cancel é a causa clássica de parar na hora.
            try { recognizer?.cancel() } catch (t: Throwable) { }
            handler.postDelayed({
                try {
                    if (gen != listenGen || released) return@postDelayed
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                        // Silêncio longo: ela espera ele pensar/falar sem desistir.
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 20000L)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 12000L)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 8000L)
                    }
                    listening = true
                    recognizer?.startListening(intent)
                } catch (t: Throwable) {
                    listening = false
                    try { onListenError("RETRY") } catch (ignored: Throwable) { }
                }
            }, 350)
        } catch (t: Throwable) {
            try { onListenError("RETRY") } catch (ignored: Throwable) { }
        }
    }

    /** Encerra a escuta de verdade (só quando ele toca de novo pra parar). */
    fun stopListening() {
        listenGen++
        listening = false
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
