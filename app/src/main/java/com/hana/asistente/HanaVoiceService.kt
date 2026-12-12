package com.hana.asistente

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import org.vosk.android.SpeechService
import org.vosk.android.StorageService
import java.io.IOException
import java.util.Locale

/**
 * Corazón de Hana: escucha su nombre sin internet (Vosk), verifica que sea tu voz,
 * reconoce la pregunta, responde con Gemini y habla moviendo el avatar.
 */
class HanaVoiceService : Service() {

    companion object {
        const val ACTION_START = "com.hana.asistente.START"
        const val ACTION_LISTEN = "com.hana.asistente.LISTEN"
        const val ACTION_STOP = "com.hana.asistente.STOP"
        const val ACTION_ENROLL = "com.hana.asistente.ENROLL"
        const val ACTION_SAY = "com.hana.asistente.SAY"
        const val EXTRA_TEXT = "text"
        private const val NOTIF_ID = 4242
        private const val CHANNEL = "hana_escucha"
        private const val TAG = "HanaVoz"
        private const val ENROLL_SAMPLES = 5

        @Volatile
        var running = false
            private set

        fun start(ctx: Context, action: String, text: String? = null) {
            val i = Intent(ctx, HanaVoiceService::class.java).setAction(action)
            if (text != null) i.putExtra(EXTRA_TEXT, text)
            ContextCompat.startForegroundService(ctx, i)
        }
    }

    private enum class State { IDLE, WAKE, ASKING, THINKING, SPEAKING, ENROLL }

    private var state = State.IDLE
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var model: Model? = null
    private var spkModel: SpeakerModel? = null
    private var loadingModel = false
    private var wakeService: SpeechService? = null
    private var recognizer: SpeechRecognizer? = null
    private var pack: CharacterPack? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private lateinit var audio: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var headsetMicOn = false
    private var isForeground = false
    private var followUp = false
    private var speaking = false
    private var afterSpeech: (() -> Unit)? = null
    private var pendingListen = false
    private val enrollSamples = mutableListOf<FloatArray>()

    private val speechAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        audio = getSystemService(AudioManager::class.java)
        createChannel()
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.let { t ->
                    for (tag in listOf("es-CO", "es-419", "es-US", "es-MX", "es-ES", "es")) {
                        if (t.setLanguage(Locale.forLanguageTag(tag)) >= TextToSpeech.LANG_AVAILABLE) break
                    }
                    t.setSpeechRate(1.05f)
                    t.setAudioAttributes(speechAttrs)
                    t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            HanaLive.post { talking = true }
                        }
                        override fun onDone(utteranceId: String?) {
                            main.post { onSpeechDone() }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            main.post { onSpeechDone() }
                        }
                    })
                    ttsReady = true
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification("Hana está contigo 🌸"), type)
            isForeground = true
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo iniciar en primer plano", e)
            if (!isForeground) {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        running = true
        pack = Characters.active(this)

        when (intent?.action) {
            ACTION_STOP -> {
                Store.wakeWord = false
                shutdownAll()
                HanaLive.post { mode = Mode.OFF }
                stopSelf()
            }
            ACTION_LISTEN -> if (model == null && Store.wakeWord) { pendingListen = true; ensureModels() } else askNow()
            ACTION_ENROLL -> startEnroll()
            ACTION_SAY -> intent.getStringExtra(EXTRA_TEXT)?.let { speakThen(it) }
            else -> if (state == State.IDLE || state == State.WAKE) restartWake()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        shutdownAll()
        tts?.shutdown()
        try { model?.close() } catch (e: Exception) { }
        scope.cancel()
        running = false
        HanaLive.post { mode = Mode.OFF; talking = false }
        super.onDestroy()
    }

    // ---------------- Modelos offline ----------------
    private fun ensureModels() {
        if (model != null || loadingModel) return
        loadingModel = true
        HanaLive.post { mode = Mode.LOADING }
        updateNotification("Preparando el oído de Hana…")
        scope.launch {
            spkModel = withContext(Dispatchers.IO) { VoiceId.load(applicationContext) }
            StorageService.unpack(this@HanaVoiceService, "model-es", "model",
                { m: Model ->
                    loadingModel = false
                    model = m
                    when {
                        state == State.ENROLL -> startVosk()
                        pendingListen -> { pendingListen = false; askNow() }
                        else -> restartWake()
                    }
                },
                { e: IOException ->
                    loadingModel = false
                    Log.e(TAG, "No se pudo cargar el modelo de voz", e)
                    updateNotification("No encontré el modelo de voz")
                    HanaLive.post { mode = Mode.OFF; info = "No pude cargar el modelo de voz" }
                })
        }
    }

    // ---------------- Palabra de activación ----------------
    private fun restartWake() {
        stopWake()
        if (!Store.wakeWord) {
            state = State.IDLE
            disableHeadsetMic()
            shutdownAll()
            HanaLive.post { mode = Mode.OFF }
            stopSelf()
            return
        }
        if (model == null) {
            ensureModels()
            return
        }
        state = State.WAKE
        if (Store.helmetMicForWake) enableHeadsetMic() else disableHeadsetMic()
        if (startVosk()) {
            val p = pack ?: Characters.active(this)
            HanaLive.post { mode = Mode.WAITING; info = "" }
            updateNotification("Di \"${p.wakeDisplay.firstOrNull() ?: "Oye ${p.name}"}\" para hablarme 🌸")
        }
    }

    /** Arranca el detector offline con las frases del personaje y (si existe) el modelo de hablante. */
    private fun startVosk(): Boolean {
        stopWake()
        val m = model ?: return false
        val phrases = (pack ?: Characters.active(this)).wakePhrases
        return try {
            val grammar = JSONArray().apply { phrases.forEach { put(it) }; put("[unk]") }.toString()
            val rec = Recognizer(m, 16000.0f, grammar)
            spkModel?.let { rec.setSpeakerModel(it) }
            wakeService = SpeechService(rec, 16000.0f).also { it.startListening(wakeListener) }
            true
        } catch (e: Exception) {
            Log.e(TAG, "No pude abrir el micrófono", e)
            updateNotification("No pude abrir el micrófono")
            main.postDelayed({ if (state == State.IDLE || state == State.WAKE) restartWake() }, 5000)
            false
        }
    }

    private val wakeListener = object : org.vosk.android.RecognitionListener {
        override fun onPartialResult(hypothesis: String?) {}
        override fun onResult(hypothesis: String?) = checkWake(hypothesis)
        override fun onFinalResult(hypothesis: String?) = checkWake(hypothesis)
        override fun onError(exception: Exception?) {
            Log.e(TAG, "Error en palabra de activación", exception)
            main.postDelayed({ if (state == State.WAKE) restartWake() }, 3000)
        }
        override fun onTimeout() {}
    }

    private fun checkWake(json: String?) {
        if (state != State.WAKE && state != State.ENROLL) return
        val result = try { JSONObject(json ?: "{}") } catch (e: Exception) { return }
        val text = result.optString("text").replace("[unk]", " ").trim().replace(Regex("\\s+"), " ")
        if (text.isEmpty()) return
        val phrases = (pack ?: Characters.active(this)).wakePhrases
        if (phrases.none { text == it || text.endsWith(" $it") }) return
        val vector = VoiceId.vectorFrom(result)
        Log.i(TAG, "Palabra de activación: \"$text\" (huella: ${vector != null})")

        if (state == State.ENROLL) {
            onEnrollSample(vector)
            return
        }

        if (Store.verifyVoice) {
            val print = VoiceId.saved()
            if (print != null) {
                if (vector == null) {
                    Log.i(TAG, "Sin huella de voz en esta frase: se ignora")
                    return
                }
                val score = VoiceId.cosine(vector, print)
                Store.lastVoiceScore = score
                HanaLive.post { voiceVersion++ }
                if (score < Store.voiceThreshold) {
                    Log.i(TAG, "No es tu voz: %.2f < %.2f".format(score, Store.voiceThreshold))
                    HanaLive.post { info = "Esa voz no era la tuya (%.2f)".format(score) }
                    return
                }
            }
        }
        askNow()
    }

    private fun stopWake() {
        wakeService?.let {
            try { it.stop() } catch (e: Exception) { }
            try { it.shutdown() } catch (e: Exception) { }
        }
        wakeService = null
    }

    // ---------------- Registro de voz ----------------
    private fun startEnroll() {
        stopWake()
        recognizer?.destroy()
        recognizer = null
        tts?.stop()
        enrollSamples.clear()
        followUp = false
        state = State.ENROLL
        val p = pack ?: Characters.active(this)
        val phrase = p.wakeDisplay.firstOrNull() ?: "Oye ${p.name}"
        HanaLive.post { mode = Mode.ENROLL; info = "Registro de voz 0 de $ENROLL_SAMPLES"; expression = Expr.BASE }
        updateNotification("Registrando tu voz…")
        speakThen("[feliz] Vamos a registrar tu voz. Di \"$phrase\" cinco veces, haciendo una pausa después de cada una.") {
            if (state != State.ENROLL) return@speakThen
            if (model == null) ensureModels() else startVosk()
            main.postDelayed({
                if (state == State.ENROLL) {
                    stopWake()
                    state = State.IDLE
                    speakThen("[normal] Se acabó el tiempo. Si quieres, intentamos el registro otra vez.")
                }
            }, 90_000)
        }
    }

    private fun onEnrollSample(vector: FloatArray?) {
        if (vector == null) {
            HanaLive.post { info = "No te oí bien, repítelo" }
            return
        }
        enrollSamples.add(vector)
        beep()
        val n = enrollSamples.size
        HanaLive.post { info = "Registro de voz $n de $ENROLL_SAMPLES" }
        if (n >= ENROLL_SAMPLES) {
            stopWake()
            VoiceId.save(enrollSamples)
            Store.verifyVoice = true
            enrollSamples.clear()
            state = State.IDLE
            HanaLive.post { voiceVersion++; info = "" }
            speakThen("[sonrojada] ¡Listo! Ya reconozco tu voz. Desde ahora solo te respondo a ti.")
        }
    }

    // ---------------- Escuchar la pregunta ----------------
    private fun askNow() {
        if (state == State.ASKING || state == State.THINKING || state == State.ENROLL) return
        stopWake()
        tts?.stop()
        speaking = false
        afterSpeech = null
        recognizer?.destroy()
        recognizer = null
        state = State.ASKING
        HanaLive.post { mode = Mode.LISTENING; talking = false; info = "" }
        updateNotification("Te escucho…")
        beep()
        val usedHeadset = enableHeadsetMic()
        main.postDelayed({ if (state == State.ASKING) startRecognizer() }, if (usedHeadset) 900L else 350L)
    }

    private fun createRecognizer(): SpeechRecognizer? {
        val googlePkg = "com.google.android.googlequicksearchbox"
        val hasGoogle = try { packageManager.getPackageInfo(googlePkg, 0); true } catch (e: Exception) { false }
        if (hasGoogle) {
            try {
                return SpeechRecognizer.createSpeechRecognizer(
                    this, ComponentName(googlePkg, "com.google.android.voicesearch.serviceapi.GoogleRecognitionService")
                )
            } catch (e: Exception) {
                Log.w(TAG, "No pude usar el reconocedor de Google directamente", e)
            }
        }
        return if (SpeechRecognizer.isRecognitionAvailable(this)) SpeechRecognizer.createSpeechRecognizer(this) else null
    }

    private fun startRecognizer() {
        val r = createRecognizer()
        if (r == null) {
            followUp = false
            speakThen("[triste] No encontré el reconocimiento de voz de Google en este celular.")
            return
        }
        recognizer = r
        r.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                Log.w(TAG, "Reconocedor error $error")
                disableHeadsetMic()
                recognizer?.destroy()
                recognizer = null
                val noSpeech = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (noSpeech) {
                    // Silencio: vuelve a esperar su nombre sin decir nada (no gasta cuota).
                    followUp = false
                    backToWake()
                } else {
                    followUp = false
                    speakThen("[triste] Tuve un problemita con el micrófono.")
                }
            }

            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank()) onError(SpeechRecognizer.ERROR_NO_MATCH) else handleQuestion(text)
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-CO")
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try {
            r.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "startListening", e)
            followUp = false
            speakThen("[triste] No pude abrir el reconocimiento de voz.")
        }
    }

    private fun handleQuestion(text: String) {
        disableHeadsetMic()
        recognizer?.destroy()
        recognizer = null
        state = State.THINKING
        HanaLive.post { mode = Mode.THINKING; expression = Expr.THINK; caption = "" }
        updateNotification("Pensando…")
        val history = Store.chat() + ChatMessage("user", text)
        Store.saveChat(history)
        scope.launch {
            val reply = withContext(Dispatchers.IO) {
                try {
                    HanaBrain.reply(applicationContext, history, handsFree = true)
                } catch (e: Exception) {
                    "[triste] " + HanaBrain.friendlyError(e)
                }
            }
            val (_, clean) = HanaBrain.parseEmotion(reply)
            Store.saveChat(Store.chat() + ChatMessage("hana", clean))
            followUp = Store.continuous
            speakThen(reply)
        }
    }

    // ---------------- Hablar ----------------
    /** Habla un texto (puede traer etiqueta de emoción) y luego ejecuta [then] o vuelve a escuchar. */
    private fun speakThen(raw: String, then: (() -> Unit)? = null) {
        val (emo, text) = HanaBrain.parseEmotion(raw)
        val clean = text.replace(Regex("\\[[\\p{L}_]+]"), "").trim()
        val p = pack ?: Characters.active(this)
        val expr = when {
            emo == null || emo == "normal" -> Expr.BASE
            p.images.containsKey(emo) -> emo
            else -> Expr.BASE
        }
        if (state != State.ENROLL) state = State.SPEAKING
        speaking = true
        afterSpeech = then
        HanaLive.post { mode = Mode.SPEAKING; expression = expr; caption = clean }
        updateNotification("Hablando…")
        val t = tts
        if (t == null || !ttsReady || clean.isEmpty()) {
            main.postDelayed({ onSpeechDone() }, 400)
            return
        }
        requestFocus()
        t.setPitch(p.pitch)
        t.speak(HanaBrain.cleanForSpeech(clean), TextToSpeech.QUEUE_FLUSH, null, "svc")
    }

    private fun onSpeechDone() {
        if (!speaking) return
        speaking = false
        abandonFocus()
        HanaLive.post { talking = false }
        val cb = afterSpeech
        afterSpeech = null
        when {
            cb != null -> cb()
            state == State.ENROLL -> {}
            followUp -> { state = State.IDLE; askNow() }
            else -> backToWake()
        }
    }

    private fun backToWake() {
        state = State.IDLE
        main.postDelayed({
            if (!speaking && state != State.THINKING) HanaLive.post { expression = Expr.BASE }
        }, 2500)
        restartWake()
    }

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 180)
            main.postDelayed({ tg.release() }, 400)
        } catch (e: Exception) { }
    }

    private fun requestFocus() {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(speechAttrs)
            .build()
        focusRequest = req
        audio.requestAudioFocus(req)
    }

    private fun abandonFocus() {
        focusRequest?.let { audio.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    // ---------------- Micrófono del casco (Bluetooth) ----------------
    @Suppress("DEPRECATION")
    private fun enableHeadsetMic(): Boolean {
        if (headsetMicOn) return true
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                val dev = audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                    ?: return false
                headsetMicOn = audio.setCommunicationDevice(dev)
            } else {
                if (!audio.isBluetoothScoAvailableOffCall) return false
                audio.startBluetoothSco()
                audio.isBluetoothScoOn = true
                headsetMicOn = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "No pude activar el micrófono Bluetooth", e)
        }
        return headsetMicOn
    }

    @Suppress("DEPRECATION")
    private fun disableHeadsetMic() {
        if (!headsetMicOn) return
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                audio.clearCommunicationDevice()
            } else {
                audio.isBluetoothScoOn = false
                audio.stopBluetoothSco()
            }
        } catch (e: Exception) { }
        headsetMicOn = false
    }

    private fun shutdownAll() {
        stopWake()
        recognizer?.destroy()
        recognizer = null
        tts?.stop()
        speaking = false
        afterSpeech = null
        abandonFocus()
        disableHeadsetMic()
        state = State.IDLE
        running = false
        HanaLive.post { talking = false }
    }

    // ---------------- Notificación ----------------
    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL, "Hana escuchando", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Aviso mientras Hana está escuchando"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 10, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val talk = PendingIntent.getService(
            this, 11, Intent(this, HanaVoiceService::class.java).setAction(ACTION_LISTEN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 12, Intent(this, HanaVoiceService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(pack?.name ?: "Hana")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Hablar", talk)
            .addAction(0, "Dormir", stop)
            .build()
    }

    private fun updateNotification(text: String) {
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
        } catch (e: Exception) { }
    }
}
