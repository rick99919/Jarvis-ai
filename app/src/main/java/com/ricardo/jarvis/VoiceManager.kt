package com.ricardo.jarvis

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Voz dela: TTS nativo pt-BR + reconhecimento de fala. Tudo blindado.
 *
 * v1.3.5 — escuta que NÃO morre sozinha (Ricardo: "microfone liga e com
 * três segundos desliga, ela nem me ouve"):
 *  - listen() é idempotente: se já está ligando/ouvindo, ignora o pedido
 *    duplicado em vez de cancelar a sessão boa (cancelar gerava erro
 *    atrasado que a supressão antiga podia confundir com o fim real da
 *    sessão nova — aí nada reiniciava e a escuta morria em silêncio).
 *  - Sem contador de supressão: callback terminal só é aceito se há sessão
 *    ativa; atrasado com escuta desligada é registrado e ignorado.
 *  - Watchdogs: sem "pronto" em 4s ou sessão pendurada por 20s vira erro
 *    reportado (quem chama reinicia), nunca silêncio eterno.
 *  - Serviço preferencial: Google (quicksearchbox), depois Google TTS,
 *    depois o padrão do sistema — nunca um serviço qualquer da lista.
 *  - Todo evento vai pro diagnóstico (tela grande + log persistente).
 */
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

    // ---- Máquina de estados da escuta ----
    // 0 = desligada, 1 = ligando (aguardando "pronto"), 2 = ouvindo.
    @Volatile private var listenState = 0
    @Volatile private var sessionToken = 0
    @Volatile private var startedAt = 0L
    @Volatile private var readyAt = 0L
    @Volatile private var lastCancelAt = 0L
    @Volatile private var heardSpeech = false
    @Volatile private var serviceLabel = "padrão do sistema"

    fun isActive(): Boolean = listenState != 0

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
                    if ("neural" in name || "wavenet" in name || "natural" in name) sc += 60
                    if ("high" in name || "hq" in name || "premium" in name) sc += 30
                    if ("network" in name) sc += 15
                    if ("local" in name) sc += 5
                    sc += try { v.quality } catch (t: Throwable) { 0 } / 10
                    sc -= try { v.latency } catch (t: Throwable) { 0 } / 100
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

    /**
     * Cria o recognizer preferindo o serviço do Google. Se nenhum serviço
     * conhecido existir, usa o padrão do sistema (escolhido pelo usuário nas
     * configurações) — nunca o primeiro qualquer da lista, que pode ser um
     * assistente de fabricante que liga e morre em segundos.
     */
    private fun ensureRecognizer(): Boolean {
        if (recognizer != null) return true
        var component: ComponentName? = null
        try {
            val services = appContext.packageManager.queryIntentServices(
                Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0)
            val names = services.mapNotNull { it.serviceInfo?.packageName }
            diag("serviços de voz no aparelho: " +
                if (names.isEmpty()) "nenhum listado" else names.joinToString(", "))
            val preferred = listOf(
                "com.google.android.googlequicksearchbox",
                "com.google.android.tts"
            )
            var chosen: android.content.pm.ResolveInfo? = null
            for (pkg in preferred) {
                chosen = services.firstOrNull { it.serviceInfo?.packageName == pkg }
                if (chosen != null) break
            }
            if (chosen?.serviceInfo != null) {
                component = ComponentName(chosen.serviceInfo.packageName, chosen.serviceInfo.name)
                serviceLabel = chosen.serviceInfo.packageName
            } else {
                serviceLabel = "padrão do sistema"
            }
        } catch (t: Throwable) { }
        recognizer = try {
            if (component != null) SpeechRecognizer.createSpeechRecognizer(appContext, component)
            else SpeechRecognizer.createSpeechRecognizer(appContext)
        } catch (t: Throwable) {
            try { SpeechRecognizer.createSpeechRecognizer(appContext) } catch (t2: Throwable) { null }
        }
        val rec = recognizer ?: return false
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {
                if (listenState == 0) return
                listenState = 2
                readyAt = System.currentTimeMillis()
                diag("microfone PRONTO, pode falar • serviço: " + serviceLabel)
                handler.post { try { onListening("") } catch (t: Throwable) { } }
            }
            override fun onBeginningOfSpeech() {
                if (listenState == 0) return
                heardSpeech = true
                diag("detectei sua voz, continua falando...")
                handler.post { try { onListening("...") } catch (t: Throwable) { } }
            }
            override fun onRmsChanged(v: Float) { }
            override fun onBufferReceived(b: ByteArray?) { }
            override fun onEndOfSpeech() {
                if (listenState != 0) diag("fim da fala detectado, processando...")
            }
            override fun onError(code: Int) {
                handler.post {
                    try {
                        if (listenState == 0) {
                            diag("erro atrasado ignorado (código " + code + ", escuta já desligada)")
                            return@post
                        }
                        // Erro colado num cancelamento nosso, antes do "pronto"
                        // da sessão nova: é resíduo do cancel, não mata a nova.
                        // Se a nova estiver morta de verdade, o watchdog de
                        // "pronto" (4s) reporta e quem chama reinicia.
                        if (listenState == 1 &&
                            System.currentTimeMillis() - lastCancelAt < 600) {
                            diag("erro do cancelamento anterior ignorado (código " + code + ")")
                            return@post
                        }
                        finishWithError(code)
                    } catch (t: Throwable) { }
                }
            }
            override fun onResults(results: Bundle?) {
                handler.post {
                    try {
                        if (listenState == 0) {
                            diag("resultado atrasado ignorado (escuta já desligada)")
                            return@post
                        }
                        listenState = 0
                        sessionToken++
                        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val heard = list?.firstOrNull()?.trim().orEmpty()
                        if (heard.isNotEmpty()) {
                            diag("OUVI: \"" + heard + "\" • serviço: " + serviceLabel)
                            onHeard(heard)
                        } else {
                            val dur = System.currentTimeMillis() - startedAt
                            diag("resultado vazio depois de " + (dur / 1000.0) + "s")
                            onListenError("ERRO|7|" + dur + "|" + (if (heardSpeech) "1" else "0") +
                                "|não entendi o que foi falado")
                        }
                    } catch (t: Throwable) { }
                }
            }
            override fun onPartialResults(p: Bundle?) {
                if (listenState == 0) return
                try {
                    val partial = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (partial.isNotEmpty()) {
                        heardSpeech = true
                        handler.post { try { onListening(partial) } catch (t: Throwable) { } }
                    }
                } catch (t: Throwable) { }
            }
            override fun onEvent(type: Int, p: Bundle?) { }
        })
        return true
    }

    /** Encerra a sessão atual com erro reportado. Quem chama decide reiniciar. */
    private fun finishWithError(code: Int) {
        val dur = System.currentTimeMillis() - startedAt
        val heard = if (heardSpeech) "1" else "0"
        listenState = 0
        sessionToken++
        diag("ERRO código " + code + " — " + errorSimple(code) +
            " (depois de " + (dur / 1000.0) + "s, " +
            (if (heardSpeech) "com voz detectada" else "sem detectar voz") +
            ") • serviço: " + serviceLabel)
        // Reconhecedor travado/ocupado/áudio: destrói pra próxima nascer limpa.
        if (code == 3 || code == 5 || code == 8 || code == 11) destroyRecognizer()
        onListenError("ERRO|" + code + "|" + dur + "|" + heard + "|" + errorSimple(code))
    }

    fun listen() {
        try {
            stopSpeaking()
            if (listenState != 0) {
                // Idempotente: pedido duplicado (onResume, toque repetido,
                // reinício agendado duas vezes) NÃO cancela a sessão boa.
                diag("escuta já ativa, pedido duplicado ignorado")
                return
            }
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                diag("reconhecimento direto indisponível neste aparelho")
                onListenError("INDISPONIVEL")
                return
            }
            try {
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (am != null && am.isMicrophoneMute) {
                    diag("ATENÇÃO: microfone do aparelho está silenciado (mute)")
                }
            } catch (t: Throwable) { }
            if (!ensureRecognizer()) {
                diag("não consegui criar o reconhecedor")
                onListenError("INDISPONIVEL")
                return
            }
            listenState = 1
            heardSpeech = false
            readyAt = 0L
            val token = ++sessionToken
            handler.postDelayed({
                try {
                    if (token != sessionToken || released || listenState == 0) return@postDelayed
                    if (!ensureRecognizer()) {
                        listenState = 0
                        onListenError("INDISPONIVEL")
                        return@postDelayed
                    }
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
                        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                        // Extras de silêncio: o serviço do Google ignora e usa
                        // o tempo dele (~3-5s sem fala). Quem garante escuta
                        // contínua é o reinício automático de quem chama.
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 10000L)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 8000L)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
                    }
                    startedAt = System.currentTimeMillis()
                    diag("ligando microfone (direto) • serviço: " + serviceLabel)
                    recognizer?.startListening(intent)
                    armWatchdogs(token)
                } catch (t: Throwable) {
                    diag("falha ao ligar a escuta: " + (t.message ?: t.javaClass.simpleName))
                    if (listenState != 0) finishWithError(5)
                }
            }, 250)
        } catch (t: Throwable) {
            try { onListenError("ERRO|5|0|0|erro interno do reconhecedor") } catch (ignored: Throwable) { }
        }
    }

    /**
     * Watchdogs da sessão: se o serviço nunca fica pronto (4s) ou a sessão
     * pendura sem terminar (20s), vira erro reportado e quem chama reinicia.
     * Escuta nunca fica morta em silêncio.
     */
    private fun armWatchdogs(token: Int) {
        handler.postDelayed({
            try {
                if (token == sessionToken && listenState == 1) {
                    diag("WATCHDOG: microfone não ficou pronto em 4s, destruindo reconhecedor")
                    destroyRecognizer()
                    finishWithError(5)
                }
            } catch (t: Throwable) { }
        }, 4000)
        handler.postDelayed({
            try {
                if (token == sessionToken && listenState != 0) {
                    diag("WATCHDOG: sessão pendurada por 20s, encerrando pra reiniciar")
                    lastCancelAt = System.currentTimeMillis()
                    try { recognizer?.cancel() } catch (t: Throwable) { }
                    finishWithError(6)
                }
            } catch (t: Throwable) { }
        }, 20000)
    }

    /** Força reinício limpo (watchdog de quem chama): destrói e ouve de novo. */
    fun forceRestart() {
        try {
            diag("reinício forçado da escuta")
            sessionToken++
            listenState = 0
            lastCancelAt = System.currentTimeMillis()
            destroyRecognizer()
            listen()
        } catch (t: Throwable) { }
    }

    /** Encerra a escuta de verdade (só quando ele toca de novo pra parar). */
    fun stopListening() {
        sessionToken++
        listenState = 0
        lastCancelAt = System.currentTimeMillis()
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
        listenState = 0
        destroyRecognizer()
        try { tts?.stop() } catch (t: Throwable) { }
        try { tts?.shutdown() } catch (t: Throwable) { }
        tts = null; ttsReady = false
    }
}
