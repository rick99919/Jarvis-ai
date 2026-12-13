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
    private val onListenError: (String) -> Unit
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
            destroyRecognizer()
            recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
            recognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) { }
                override fun onBeginningOfSpeech() { }
                override fun onRmsChanged(v: Float) { }
                override fun onBufferReceived(b: ByteArray?) { }
                override fun onEndOfSpeech() { }
                override fun onError(code: Int) {
                    handler.post {
                        try {
                            onListenError(when (code) {
                                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                                    "Não consegui te ouvir, Ricardo. Toca na esfera e fala de novo, pertinho do celular."
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                                    "Preciso da permissão do microfone pra te ouvir. Libera nas configurações do app."
                                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                    "Sem internet pro reconhecimento de voz agora. Escreve que eu respondo falando."
                                else -> "A escuta falhou agora. Toca na esfera pra tentar de novo ou escreve pra mim."
                            })
                        } catch (t: Throwable) { }
                    }
                }
                override fun onResults(results: Bundle?) {
                    try {
                        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val heard = list?.firstOrNull()?.trim().orEmpty()
                        handler.post {
                            try {
                                if (heard.isNotEmpty()) onHeard(heard)
                                else onListenError("Não entendi, Ricardo. Fala de novo tocando na esfera.")
                            } catch (t: Throwable) { }
                        }
                    } catch (t: Throwable) { }
                }
                override fun onPartialResults(p: Bundle?) { }
                override fun onEvent(type: Int, p: Bundle?) { }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            recognizer?.startListening(intent)
        } catch (t: Throwable) {
            try { onListenError("Não consegui ligar a escuta agora. Escreve pra mim que respondo falando.") } catch (ignored: Throwable) { }
        }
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
