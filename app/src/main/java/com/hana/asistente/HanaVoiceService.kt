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
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.SpeechService
import org.vosk.android.StorageService
import java.io.IOException
import java.util.Locale

/**
 * Modo manos libres: escucha "Oye Hana" sin internet (Vosk), luego reconoce la pregunta
 * con el reconocedor de Google, responde con Gemini y habla por el casco / parlante.
 */
class HanaVoiceService : Service() {

    companion object {
        const val ACTION_START = "com.hana.asistente.START"
        const val ACTION_LISTEN = "com.hana.asistente.LISTEN"
        const val ACTION_STOP = "com.hana.asistente.STOP"
        private const val NOTIF_ID = 4242
        private const val CHANNEL = "hana_escucha"
        private const val TAG = "HanaVoz"

        // "Hana" se pronuncia "Ana" en español; el modelo offline la reconoce así.
        private const val WAKE_GRAMMAR = "[\"oye ana\", \"hola ana\", \"[unk]\"]"

        @Volatile
        var running = false
            private set

        fun start(ctx: Context, action: String) {
            val i = Intent(ctx, HanaVoiceService::class.java).setAction(action)
            ContextCompat.startForegroundService(ctx, i)
        }
    }

    private enum class State { IDLE, WAKE, ASKING, THINKING, SPEAKING }

    private var state = State.IDLE
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var model: Model? = null
    private var loadingModel = false
    private var wakeService: SpeechService? = null
    private var recognizer: SpeechRecognizer? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private lateinit var audio: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var headsetMicOn = false
    private var isForeground = false
    private var followUp = false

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
                    t.setPitch(1.3f)
                    t.setSpeechRate(1.05f)
                    t.setAudioAttributes(speechAttrs)
                    t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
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
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification("Hana está lista 🌸"), type)
            isForeground = true
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo iniciar en primer plano", e)
            if (!isForeground) {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        running = true

        when (intent?.action) {
            ACTION_STOP -> {
                Store.wakeWord = false
                shutdownAll()
                stopSelf()
            }
            ACTION_LISTEN -> askNow()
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
        super.onDestroy()
    }

    // ---------------- Palabra de activación ----------------
    private fun restartWake() {
        stopWake()
        if (!Store.wakeWord) {
            state = State.IDLE
            disableHeadsetMic()
            shutdownAll()
            stopSelf()
            return
        }
        val m = model
        if (m == null) {
            loadModel()
            return
        }
        if (Store.helmetMicForWake) enableHeadsetMic() else disableHeadsetMic()
        try {
            val rec = Recognizer(m, 16000.0f, WAKE_GRAMMAR)
            wakeService = SpeechService(rec, 16000.0f).also { it.startListening(wakeListener) }
            state = State.WAKE
            updateNotification("Di \"Oye Hana\" para hablarme 🌸")
        } catch (e: Exception) {
            Log.e(TAG, "No pude abrir el micrófono", e)
            updateNotification("No pude abrir el micrófono")
            main.postDelayed({ if (state == State.IDLE || state == State.WAKE) restartWake() }, 5000)
        }
    }

    private fun loadModel() {
        if (loadingModel) return
        loadingModel = true
        updateNotification("Preparando el oído de Hana…")
        StorageService.unpack(this, "model-es", "model",
            { m: Model ->
                loadingModel = false
                model = m
                restartWake()
            },
            { e: IOException ->
                loadingModel = false
                Log.e(TAG, "No se pudo cargar el modelo de voz", e)
                updateNotification("No encontré el modelo de voz \"Oye Hana\"")
            })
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
        if (state != State.WAKE) return
        val text = try { JSONObject(json ?: "{}").optString("text") } catch (e: Exception) { "" }
        if (text.contains("oye ana") || text.contains("hola ana")) {
            Log.i(TAG, "Palabra de activación: $text")
            askNow()
        }
    }

    private fun stopWake() {
        wakeService?.let {
            try { it.stop() } catch (e: Exception) { }
            try { it.shutdown() } catch (e: Exception) { }
        }
        wakeService = null
    }

    // ---------------- Escuchar la pregunta ----------------
    private fun askNow() {
        if (state == State.ASKING || state == State.THINKING) return
        stopWake()
        tts?.stop()
        recognizer?.destroy()
        recognizer = null
        state = State.ASKING
        updateNotification("Te escucho…")
        beep()
        val usedHeadset = enableHeadsetMic()
        // El micrófono Bluetooth tarda un poco en conectarse.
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
            speakThen("No encontré el reconocimiento de voz de Google en este celular.")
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
                val noSpeech = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (noSpeech && followUp) {
                    followUp = false
                    backToWake()
                } else {
                    followUp = false
                    speakThen(if (noSpeech) "No te escuché bien~" else "Tuve un problemita con el micrófono.")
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
            speakThen("No pude abrir el reconocimiento de voz.")
        }
    }

    private fun handleQuestion(text: String) {
        disableHeadsetMic()
        recognizer?.destroy()
        recognizer = null
        state = State.THINKING
        updateNotification("Pensando…")
        val history = Store.chat() + ChatMessage("user", text)
        Store.saveChat(history)
        Store.notifyChat()
        scope.launch {
            val reply = withContext(Dispatchers.IO) {
                try {
                    HanaBrain.reply(applicationContext, history, handsFree = true)
                } catch (e: Exception) {
                    HanaBrain.friendlyError(e)
                }
            }
            Store.saveChat(Store.chat() + ChatMessage("hana", reply))
            Store.notifyChat()
            followUp = Store.continuous
            speakThen(reply)
        }
    }

    // ---------------- Hablar ----------------
    private fun speakThen(text: String) {
        state = State.SPEAKING
        updateNotification("Hablando…")
        val t = tts
        if (t == null || !ttsReady) {
            main.postDelayed({ onSpeechDone() }, 300)
            return
        }
        requestFocus()
        t.speak(HanaBrain.cleanForSpeech(text), TextToSpeech.QUEUE_FLUSH, null, "svc")
    }

    private fun onSpeechDone() {
        if (state != State.SPEAKING) return
        abandonFocus()
        if (followUp) {
            state = State.IDLE
            askNow()
        } else {
            backToWake()
        }
    }

    private fun backToWake() {
        state = State.IDLE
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
        abandonFocus()
        disableHeadsetMic()
        state = State.IDLE
        running = false
    }

    // ---------------- Notificación ----------------
    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL, "Hana manos libres", NotificationManager.IMPORTANCE_LOW).apply {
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
            .setContentTitle("Hana 🌸")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Hablar", talk)
            .addAction(0, "Detener", stop)
            .build()
    }

    private fun updateNotification(text: String) {
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
        } catch (e: Exception) { }
    }
}
