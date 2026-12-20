package com.hana.asistente

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.KeyguardManager
import android.os.PowerManager
import java.io.File
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.annotation.SuppressLint
import android.media.AudioTrack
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
import android.view.KeyEvent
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
        const val EXTRA_VOICE = "voice"
        private const val NOTIF_ID = 4242
        const val WAKE_NOTIF_ID = 4343
        private const val WAKE_CHANNEL = "hana_llamada"
        private const val CHANNEL = "hana_escucha"
        private const val TAG = "HanaVoz"
        private const val ENROLL_SAMPLES = 5

        @Volatile
        var running = false
            private set

        fun start(ctx: Context, action: String, text: String? = null, voice: String? = null) {
            val i = Intent(ctx, HanaVoiceService::class.java).setAction(action)
            if (text != null) i.putExtra(EXTRA_TEXT, text)
            if (voice != null) i.putExtra(EXTRA_VOICE, voice)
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
    /** Hasta cuándo seguimos escuchando sin pedir "Oye Nova" (ventana de conversación). */
    private var listenUntil = 0L
    private var bubble: FloatingHana? = null
    private var musicStartedAt = 0L

    private data class PendingCall(val contact: Calls.Contact, val via: Calls.Via, val until: Long)
    private var pendingCall: PendingCall? = null
    @Volatile private var inCall = false
    private var modeListener: Any? = null
    private var speaking = false
    private var afterSpeech: (() -> Unit)? = null
    private var pendingListen = false
    private val enrollSamples = mutableListOf<FloatArray>()
    private var track: AudioTrack? = null
    private var askVosk: SpeechService? = null
    private var askCandidates: List<String> = emptyList()
    private var askAttempt = 0
    private var lastAskPartial = ""
    private var lastErrors = mutableListOf<String>()

    private val speechAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Store.init(this)
        ScreenOff.restore(this) // por si algo quedó pendiente
        audio = getSystemService(AudioManager::class.java)
        androidx.core.content.ContextCompat.registerReceiver(this, screenReceiver, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
        }, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        audio.registerAudioDeviceCallback(deviceCallback, main)
        Thread { try { MusicControl.rememberLabels(this) } catch (e: Exception) { } }.start()
        main.postDelayed(micCheck, 20_000)
        if (Build.VERSION.SDK_INT >= 31) {
            val l = AudioManager.OnModeChangedListener { am -> main.post { onAudioMode(am) } }
            audio.addOnModeChangedListener(ContextCompat.getMainExecutor(this), l)
            modeListener = l
        }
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
            val mic = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            val withLoc = if (Build.VERSION.SDK_INT >= 30 && PhoneActions.hasLocation(this)) mic or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else mic
            try {
                ServiceCompat.startForeground(this, NOTIF_ID, buildNotification("Nova está contigo 🌸"), withLoc)
            } catch (e: Exception) {
                // Android no deja usar la ubicación si arrancó en segundo plano: seguimos solo con micrófono.
                ServiceCompat.startForeground(this, NOTIF_ID, buildNotification("Nova está contigo 🌸"), mic)
            }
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
        updateBubble()

        when (intent?.action) {
            ACTION_STOP -> {
                Store.wakeWord = false
                shutdownAll()
                HanaLive.post { mode = Mode.OFF }
                stopSelf()
            }
            ACTION_LISTEN -> if (model == null && Store.wakeWord) { pendingListen = true; ensureModels() } else onWake()
            ACTION_ENROLL -> startEnroll()
            ACTION_SAY -> intent.getStringExtra(EXTRA_TEXT)?.let { stopWake(); stopAskers(); stopAllAudio(); speakThen(it, voiceOverride = intent.getStringExtra(EXTRA_VOICE)) }
            else -> if (state == State.IDLE || state == State.WAKE) restartWake()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(micCheck)
        try { unregisterReceiver(screenReceiver) } catch (e: Exception) { }
        try { audio.unregisterAudioDeviceCallback(deviceCallback) } catch (e: Exception) { }
        if (Build.VERSION.SDK_INT >= 31) {
            (modeListener as? AudioManager.OnModeChangedListener)?.let { try { audio.removeOnModeChangedListener(it) } catch (e: Exception) { } }
        }
        bubble?.hide()
        bubble = null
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
        updateNotification("Preparando el oído de Nova…")
        scope.launch {
            spkModel = withContext(Dispatchers.IO) { VoiceId.load(applicationContext) }
            StorageService.unpack(this@HanaVoiceService, "model-es", "model",
                { m: Model ->
                    loadingModel = false
                    model = m
                    when {
                        state == State.ENROLL -> startVosk()
                        pendingListen -> { pendingListen = false; onWake() }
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
        if (inCall) {
            state = State.IDLE
            return
        }
        if (Store.wakeWord && shouldPauseForBattery()) {
            // Ahorro de batería: con la pantalla apagada no escuchamos (se retoma al prenderla).
            state = State.IDLE
            pausedForBattery = true
            disableHeadsetMic()
            HanaLive.post { mode = Mode.OFF; info = "Ahorro de batería · prende la pantalla para hablarme" }
            updateNotification("En pausa para ahorrar batería")
            return
        }
        if (pausedForBattery) {
            pausedForBattery = false
            HanaLive.post { info = "" }
        }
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
        // Con música sonando no activamos el micrófono del casco: la música saldría con calidad de llamada.
        val musicOn = audio.isMusicActive || System.currentTimeMillis() - musicStartedAt < 15_000
        if (Store.helmetMicForWake && !musicOn) enableHeadsetMic() else disableHeadsetMic()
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
        val cp = pack ?: Characters.active(this)
        val phrases = (cp.wakePhrases + cp.lockPhrases + cp.sleepPhrases).distinct()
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
        val cp = pack ?: Characters.active(this)
        fun matches(list: List<String>) = list.any { text == it || text.endsWith(" $it") }
        val isLock = matches(cp.lockPhrases)
        val isSleep = matches(cp.sleepPhrases)
        if (!isLock && !isSleep && !matches(cp.wakePhrases)) return
        val vector = VoiceId.vectorFrom(result)
        Log.i(TAG, "Palabra de activación: \"$text\" (huella: ${vector != null})")

        if (state == State.ENROLL) {
            if (!isLock && !isSleep) onEnrollSample(vector)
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
        when {
            isLock -> lockScreen()
            isSleep -> sleepNow()
            else -> onWake()
        }
    }

    // ---------------- Llamadas ----------------
    private fun viaText(v: Calls.Via) = when (v) {
        Calls.Via.PHONE -> "por llamada normal"
        Calls.Via.WHATSAPP -> "por WhatsApp"
        Calls.Via.WHATSAPP_VIDEO -> "por videollamada de WhatsApp"
    }

    private fun isYes(text: String) =
        Regex("^(si|sip|dale|claro|ok|okay|okey|hazlo|llama|llamale|por favor|porfa|correcto|exacto|eso|de una|obvio|va|listo|bueno)\\b.*").matches(AppLauncher.norm(text))

    private fun isNo(text: String) =
        Regex("^(no|nop|cancela|cancelar|mejor no|olvidalo|deja|espera)\\b.*").matches(AppLauncher.norm(text))

    private fun handleCallCommand(name: String, via: Calls.Via) {
        followUp = false
        state = State.THINKING
        if (!Calls.hasContacts(this)) {
            speakThen("[triste] Para llamar necesito permiso para ver tus contactos. Dámelo en mis ajustes, ¿sí?")
            return
        }
        val m = Calls.find(this, name)
        if (m == null) {
            speakThen("[triste] No encontré a \"$name\" en tus contactos.")
            return
        }
        if (!Store.confirmCalls && m.sure) {
            placeCall(m.contact, via)
            return
        }
        pendingCall = PendingCall(m.contact, via, System.currentTimeMillis() + 30_000)
        speakThen("[normal] ¿Llamo a ${m.contact.name} ${viaText(via)}?") {
            state = State.IDLE
            askNow(withBeep = false)
        }
    }

    private fun placeCall(c: Calls.Contact, via: Calls.Via) {
        followUp = false
        Store.saveChat(Store.chat() + ChatMessage("hana", "Llamando a ${c.name} ${viaText(via)}"))
        speakThen("[feliz] Llamando a ${c.name}…") {
            stopWake()
            stopAskers()
            disableHeadsetMic()
            val ok = Calls.call(this, c, via)
            state = State.IDLE
            when {
                ok -> {
                    HanaLive.post { mode = Mode.WAITING; info = "Llamando a ${c.name}…" }
                    // Si la llamada no cambia el audio en unos segundos (o termina), volvemos a escuchar.
                    main.postDelayed({ if (!inCall && state == State.IDLE) restartWake() }, 8_000)
                }
                via != Calls.Via.PHONE -> speakThen("[normal] ${c.name} no aparece en tu WhatsApp, así que te abrí su chat.")
                else -> speakThen("[triste] No pude hacer la llamada.")
            }
        }
    }

    /** Durante una llamada (normal o de WhatsApp) Hana suelta el micrófono y deja de escuchar. */
    private fun onAudioMode(am: Int) {
        val call = am == AudioManager.MODE_IN_CALL || am == AudioManager.MODE_IN_COMMUNICATION ||
            am == AudioManager.MODE_RINGTONE || (Build.VERSION.SDK_INT >= 30 && am == AudioManager.MODE_CALL_SCREENING)
        if (call && !inCall) {
            inCall = true
            stopWake()
            stopAskers()
            stopAllAudio()
            speaking = false
            afterSpeech = null
            pendingCall = null
            state = State.IDLE
            HanaLive.post { mode = Mode.WAITING; talking = false; info = "En llamada…" }
            updateNotification("En llamada: Nova espera en silencio")
        } else if (!call && inCall) {
            inCall = false
            HanaLive.post { info = "" }
            main.postDelayed({ if (!inCall && (state == State.IDLE || state == State.WAKE)) restartWake() }, 1_500)
        }
    }

    // ---------------- Dormir ----------------
    private fun isSleepCommand(text: String): Boolean =
        Regex("^(?:oye )?(?:[a-z]+ )?(?:ya )?(?:duerme|duermete|a dormir|vete a dormir|ve a dormir|desactivate|apagate|descansa)(?: ya| por favor| porfa| un rato)?$")
            .matches(AppLauncher.norm(text))

    private fun sleepNow() {
        followUp = false
        pendingCall = null
        stopWake()
        stopAskers()
        speakThen("[sonrojada] Está bien, me voy a dormir. Cuando me necesites, abre la app y tócame~") {
            Store.wakeWord = false
            bubble?.hide()
            shutdownAll()
            HanaLive.post { mode = Mode.OFF; info = ""; expression = Expr.BASE }
            stopSelf()
        }
    }

    // ---------------- ¿Android le quitó el micrófono? ----------------
    /**
     * Si Nova se reinició mientras estaba en segundo plano, Android puede "silenciar" su micrófono:
     * graba, pero solo silencio, y nunca oye su nombre. Lo revisamos cada rato y lo avisamos.
     */
    private var micSilenced = false
    private val micCheck = object : Runnable {
        override fun run() {
            if (Build.VERSION.SDK_INT >= 29 && state == State.WAKE) {
                val silenced = try {
                    audio.activeRecordingConfigurations.any { it.isClientSilenced }
                } catch (e: Exception) { false }
                if (silenced != micSilenced) {
                    micSilenced = silenced
                    if (silenced) {
                        Log.w(TAG, "Android silenció el micrófono de Nova")
                        HanaLive.post { info = "Android pausó mi micrófono · ábreme o toca la notificación" }
                        updateNotification("Toca aquí para que vuelva a escucharte")
                        restartWake() // a veces basta con volver a abrirlo
                    } else {
                        HanaLive.post { if (info.startsWith("Android pausó")) info = "" }
                    }
                }
            }
            main.postDelayed(this, 15_000)
        }
    }

    // ---------------- Ahorro de batería ----------------
    private var pausedForBattery = false

    private fun headsetConnected(): Boolean = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
    }

    private fun batteryLow(): Boolean {
        val bm = getSystemService(android.os.BatteryManager::class.java)
        return bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) <= 15 && !bm.isCharging
    }

    /** ¿Debe dejar de escuchar ahora para ahorrar batería? Solo aplica con la pantalla apagada. */
    private fun shouldPauseForBattery(): Boolean {
        if (getSystemService(android.os.PowerManager::class.java).isInteractive) return false
        val policy = if (Store.lowBatterySaver && batteryLow() && Store.screenOffListen == "siempre") "auriculares" else Store.screenOffListen
        return when (policy) {
            "nunca" -> true
            "auriculares" -> !headsetConnected()
            else -> false
        }
    }

    private fun reevaluateListening() {
        if (!Store.wakeWord) return
        if (state == State.WAKE || state == State.IDLE) {
            val pause = shouldPauseForBattery()
            if (pause != pausedForBattery || (state == State.IDLE && !pause)) restartWake()
        }
    }

    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { main.postDelayed({ reevaluateListening() }, 300) }
    }

    private val deviceCallback = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) { main.postDelayed({ reevaluateListening() }, 800) }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) { main.postDelayed({ reevaluateListening() }, 800) }
    }

    // ---------------- Modo moto ----------------
    private fun startMotoMode(destination: String) {
        followUp = false
        disableHeadsetMic()
        val where = if (destination.isBlank()) "" else " rumbo a $destination"
        speakThen("[feliz] ¡Modo moto$where! Maneja con cuidado, ¿sí?") {
            if (isLocked()) HanaLive.post { onHide?.invoke() }
            musicStartedAt = System.currentTimeMillis()
            state = State.IDLE
            restartWake()
            MotoMode.startAll(this, destination) { r ->
                musicStartedAt = System.currentTimeMillis()
                val missing = buildList {
                    if (Store.motoBikeApp && r.bike == null) add("la app de la moto")
                    if (Store.motoWaze && !r.waze) add("Waze")
                    if (Store.motoMusic && !r.music) add("la música")
                }
                if (missing.isNotEmpty() && (state == State.WAKE || state == State.IDLE)) {
                    speakThen("[triste] No pude abrir ${missing.joinToString(" ni ")}. Revísalo en mis ajustes de modo moto.")
                }
            }
        }
    }

    // ---------------- Música ----------------
    private fun handleMusic(cmd: MusicControl.Cmd) {
        followUp = false
        // Soltamos el micrófono del casco para que la música vuelva a sonar en alta calidad por el casco.
        disableHeadsetMic()
        when (cmd) {
            MusicControl.Cmd.Pause -> {
                MusicControl.key(this, KeyEvent.KEYCODE_MEDIA_PAUSE)
                speakThen("[normal] Listo, pausé la música.")
            }
            MusicControl.Cmd.Next -> { MusicControl.key(this, KeyEvent.KEYCODE_MEDIA_NEXT); quietDone() }
            MusicControl.Cmd.Previous -> { MusicControl.key(this, KeyEvent.KEYCODE_MEDIA_PREVIOUS); quietDone() }
            MusicControl.Cmd.VolumeUp -> { MusicControl.volume(this, true); quietDone() }
            MusicControl.Cmd.VolumeDown -> { MusicControl.volume(this, false); quietDone() }
            MusicControl.Cmd.Play -> speakThen("[feliz] ¡Dale, música!") {
                musicStartedAt = System.currentTimeMillis()
                MusicControl.key(this, KeyEvent.KEYCODE_MEDIA_PLAY)
                // Si no había nada en pausa, abrimos la app de música para que empiece a sonar.
                main.postDelayed({
                    if (!MusicControl.isPlaying(this)) {
                        if (!MusicControl.playSearch(this, "", null)) {
                            speakThen("[triste] No encontré una app de música. Instala Spotify o YouTube Music.")
                            return@postDelayed
                        }
                    }
                }, 1_500)
                state = State.IDLE
                restartWake()
            }
            is MusicControl.Cmd.PlayQuery -> {
                val app = MusicControl.nameOf(cmd.pkg ?: MusicControl.preferred(this))
                speakThen("[feliz] Poniendo ${cmd.query} en $app~") {
                    musicStartedAt = System.currentTimeMillis()
                    if (isLocked()) HanaLive.post { onHide?.invoke() }
                    if (MusicControl.playSearch(this, cmd.query, cmd.pkg)) {
                        state = State.IDLE
                        restartWake()
                    } else {
                        speakThen("[triste] No encontré una app de música. Instala Spotify o YouTube Music.")
                    }
                }
            }
        }
    }

    /** Para órdenes rápidas (siguiente, volumen): un pitido y a seguir escuchando, sin hablar encima de la música. */
    private fun quietDone() {
        beep()
        state = State.IDLE
        HanaLive.post { mode = Mode.WAITING; expression = Expr.BASE }
        restartWake()
    }

    // ---------------- Abrir apps ----------------
    private fun openApp(app: AppLauncher.App) {
        followUp = false
        state = State.THINKING
        if (isLocked()) HanaLive.post { onHide?.invoke() }
        val ok = AppLauncher.launch(this, app)
        Store.saveChat(Store.chat() + ChatMessage("hana", "Abriendo ${app.label}"))
        speakThen(if (ok) "[feliz] Abriendo ${app.label}~" else "[triste] No pude abrir ${app.label}. Revisa en mis ajustes el permiso de mostrarme sobre otras apps.")
    }

    private fun isLocked(): Boolean = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    /** Órdenes simples del celular que no necesitan a Gemini (no gastan cuota). */
    private fun quickPhoneAction(text: String): String? {
        val t = AppLauncher.norm(text).replace(Regex("^(?:oye |hey |hola )?(?:[a-z]+ )?(?:san )?"), "").trim()
        val full = AppLauncher.norm(text)
        fun has(r: String) = Regex(r).containsMatchIn(full)
        return when {
            has("\\b(prende|enciende|activa|pon|prendeme)\\b.*\\blinterna\\b") ->
                PhoneActions.torch(this, true).let { if (it.has("error")) "[triste] ${it.getString("error")}" else "[feliz] Linterna prendida." }
            has("\\b(apaga|desactiva|quita|apagame)\\b.*\\blinterna\\b") ->
                PhoneActions.torch(this, false).let { if (it.has("error")) "[triste] ${it.getString("error")}" else "[normal] Linterna apagada." }
            has("\\b(cuanta|que|como esta la|nivel de)\\b.*\\bbateria\\b") || t == "bateria" -> {
                val b = PhoneActions.battery(this)
                val pct = b.optInt("porcentaje")
                val extra = if (b.optBoolean("cargando")) ", y está cargando" else if (pct <= 20) ". ¡Cárgalo pronto, porfa!" else ""
                "[${if (pct <= 20 && !b.optBoolean("cargando")) "triste" else "normal"}] Tienes $pct por ciento de batería$extra."
            }
            else -> null
        }
    }

    private fun isGoodbye(text: String): Boolean {
        val t = AppLauncher.norm(text)
        return Regex("^(gracias|muchas gracias|listo|eso es todo|nada mas|chao|adios|hasta luego|nos vemos|ya|ya no|no gracias|nada)( [a-z]+)?$").matches(t)
    }

    // ---------------- Modo Shazam ----------------
    private fun isListenCommand(text: String): Boolean {
        val t = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "")
        return listOf(
            "(que|cual) (cancion|tema|musica|canciones) (es|suena|esta sonando|estan poniendo|es esta|es esa)",
            "como se llama (esta|esa|la) (cancion|musica|tema)",
            "(que|cual) es (esta|esa) (cancion|musica|tema)",
            "(que|cual) (sonido|ruido) es",
            "que es (ese|este) (sonido|ruido)",
            "(reconoce|identifica|escucha) (esta|esa|la|esto|eso|este|ese)",
            "\\bshazam\\b",
            "que esta sonando"
        ).any { Regex(it).containsMatchIn(t) }
    }

    private fun identifySound(question: String) {
        state = State.THINKING
        followUp = false
        speakThen("[feliz] ¡A ver, déjame escuchar!") {
            state = State.THINKING
            HanaLive.post { mode = Mode.LISTENING; info = "Escuchando lo que suena…"; expression = Expr.BASE; caption = "" }
            updateNotification("Escuchando lo que suena…")
            scope.launch {
                val wav = withContext(Dispatchers.IO) { recordWav(8_000) }
                if (wav == null) {
                    speakThen("[triste] No pude usar el micrófono para escuchar.")
                    return@launch
                }
                HanaLive.post { mode = Mode.THINKING; expression = Expr.THINK; info = "" }
                updateNotification("Pensando…")
                val reply = withContext(Dispatchers.IO) {
                    try {
                        HanaBrain.identifySound(applicationContext, wav)
                    } catch (e: Exception) {
                        "[triste] " + HanaBrain.friendlyError(e)
                    }
                }
                val (_, clean) = HanaBrain.parseEmotion(reply)
                Store.saveChat(Store.chat() + ChatMessage("user", question) + ChatMessage("hana", clean))
                followUp = Store.continuous
                speakThen(reply)
            }
        }
    }

    /** Graba unos segundos con el micrófono del celular (el ambiente, no el del casco) y devuelve un WAV. */
    @SuppressLint("MissingPermission")
    private fun recordWav(ms: Int): ByteArray? {
        val rate = 16_000
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, rate))
        } catch (e: Exception) { return null }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
        val total = rate * 2 * ms / 1000
        val pcm = ByteArray(total)
        var off = 0
        try {
            rec.startRecording()
            while (off < total) {
                val n = rec.read(pcm, off, minOf(4096, total - off))
                if (n <= 0) break
                off += n
            }
        } catch (e: Exception) {
            Log.e(TAG, "Grabación falló", e)
        } finally {
            try { rec.stop() } catch (e: Exception) { }
            rec.release()
        }
        if (off < rate) return null
        return wavHeader(off, rate) + pcm.copyOf(off)
    }

    private fun wavHeader(dataLen: Int, rate: Int): ByteArray {
        val b = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt(36 + dataLen); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1)
        b.putInt(rate); b.putInt(rate * 2); b.putShort(2); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(dataLen)
        return b.array()
    }

    // ---------------- Bloquear pantalla por voz ----------------
    private fun isLockCommand(text: String): Boolean {
        val t = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "").trim().trimEnd('.', '!')
        return Regex("\\b(bloquea|bloquear|bloqueame|bloquealo|apaga)\\b.*\\bpantalla\\b").containsMatchIn(t) ||
            Regex("^(oye\\s+)?(\\p{L}+\\s+)?bloqueo$").matches(t) ||
            t == "bloquea" || t == "bloquealo"
    }

    private fun lockScreen() {
        stopWake()
        stopAskers()
        disableHeadsetMic()
        followUp = false
        val useAdmin = Store.lockMethod == "admin" && HanaAdmin.isEnabled(this)
        if (!useAdmin && !ScreenOff.canWrite(this)) {
            speakThen(
                if (Store.lockMethod == "admin") "[triste] Para bloquear la pantalla necesito que me des el permiso de bloqueo en mis ajustes, ¿sí?"
                else "[triste] Para apagar la pantalla necesito el permiso \"Modificar ajustes del sistema\". Actívalo en mis ajustes, ¿sí?"
            )
            return
        }
        stopAllAudio()
        HanaLive.post { onHide?.invoke(); expression = Expr.BASE; caption = "" }
        beep()
        main.postDelayed({
            if (useAdmin) {
                if (!HanaAdmin.lock(this)) Log.w(TAG, "No se pudo bloquear la pantalla")
            } else if (ScreenOff.turnOff(this)) {
                try {
                    startActivity(Intent(this, BlackoutActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) { Log.w(TAG, "Sin cortina negra", e) }
                main.postDelayed({ ScreenOff.restore(this) }, 30_000)
            }
            state = State.IDLE
            restartWake()
        }, 450)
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
        stopAskers()
        stopAllAudio()
        enrollSamples.clear()
        followUp = false
        state = State.ENROLL
        val p = pack ?: Characters.active(this)
        val phrase = p.wakeDisplay.firstOrNull() ?: "Oye ${p.name}"
        HanaLive.post { mode = Mode.ENROLL; info = "Registro de voz 0 de $ENROLL_SAMPLES"; expression = Expr.BASE }
        updateNotification("Registrando tu voz…")
        speakThen("[feliz] Vamos a registrar tu voz. Di \"$phrase\" cinco veces, haciendo una pausa después de cada una.", null) {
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
    /** La llamaron: se asoma, dice "Dime..." y luego escucha. */
    private fun onWake() {
        if (state == State.ASKING || state == State.THINKING || state == State.ENROLL) return
        stopWake()
        stopAskers()
        stopAllAudio()
        bringAppToFront()
        val p = pack ?: Characters.active(this)
        val greeting = p.greetings.random()
        speakThen("[feliz] $greeting", cacheAudio = true) { askNow(withBeep = false) }
    }

    // ---------------- Hana flotante ----------------
    private fun updateBubble() {
        val b = bubble ?: FloatingHana(
            this,
            onTap = { onBubbleTap() },
            onLongPress = {
                try {
                    startActivity(Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                } catch (e: Exception) { }
            }
        ).also { bubble = it }
        b.update()
    }

    private fun onBubbleTap() {
        when (state) {
            State.SPEAKING -> {
                // Interrumpirla y escucharte
                stopAllAudio()
                speaking = false
                afterSpeech = null
                HanaLive.post { talking = false }
                state = State.IDLE
                askNow()
            }
            State.ASKING, State.THINKING, State.ENROLL -> {}
            else -> onWake()
        }
    }

    private fun bringAppToFront() {
        if (!Store.popUpOnWake || HanaLive.appVisible) return
        // Si Hana flotante está en pantalla, ella basta (salvo con el celular bloqueado).
        if (bubble?.isShowing == true && !isLocked()) return
        val i = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("from_wake", true)
        try { startActivity(i) } catch (e: Exception) { Log.w(TAG, "No pude abrir la app", e) }

        // Con la pantalla bloqueada o apagada, Android solo deja aparecer con una notificación de pantalla completa.
        val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        val screenOff = getSystemService(PowerManager::class.java)?.isInteractive == false
        if (Store.showOnLock && (locked || screenOff)) {
            try {
                val nm = getSystemService(NotificationManager::class.java)
                nm.createNotificationChannel(
                    NotificationChannel(WAKE_CHANNEL, "Nova te contesta", NotificationManager.IMPORTANCE_HIGH).apply {
                        setSound(null, null); enableVibration(false)
                    }
                )
                val pi = PendingIntent.getActivity(this, 20, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val n = NotificationCompat.Builder(this, WAKE_CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle(p().name)
                    .setContentText("Dime...")
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .setFullScreenIntent(pi, true)
                    .setAutoCancel(true)
                    .setTimeoutAfter(20_000)
                    .build()
                nm.notify(WAKE_NOTIF_ID, n)
            } catch (e: Exception) { Log.w(TAG, "Notificación de pantalla completa falló", e) }
        }
    }

    private fun p(): CharacterPack = pack ?: Characters.active(this)

    private fun askNow(withBeep: Boolean = true) {
        if (state == State.ASKING || state == State.THINKING || state == State.ENROLL) return
        stopWake()
        stopAllAudio()
        speaking = false
        afterSpeech = null
        stopAskers()
        state = State.ASKING
        HanaLive.post { mode = Mode.LISTENING; talking = false; info = "" }
        updateNotification("Te escucho…")
        if (withBeep) beep()
        val usedHeadset = enableHeadsetMic()
        // Orden de reconocedores: primero el que funcionó la última vez.
        askCandidates = (listOf(Store.recognizerMode) + listOf("google", "default", "ondevice", "vosk"))
            .filter { it.isNotEmpty() }.distinct()
        askAttempt = 0
        lastErrors.clear()
        listenUntil = System.currentTimeMillis() + (Store.listenWindowSec * 1000).toLong()
        // Esperamos a que el detector suelte el micrófono (y a que conecte el del casco).
        main.postDelayed({ if (state == State.ASKING) startAsker() }, if (usedHeadset) 1000L else 600L)
    }

    private fun stopAskers() {
        recognizer?.let { try { it.cancel() } catch (e: Exception) { }; try { it.destroy() } catch (e: Exception) { } }
        recognizer = null
        askVosk?.let { try { it.stop() } catch (e: Exception) { }; try { it.shutdown() } catch (e: Exception) { } }
        askVosk = null
    }

    /** Prueba el siguiente reconocedor disponible. */
    private fun startAsker() {
        stopAskers()
        while (askAttempt < askCandidates.size) {
            val mode = askCandidates[askAttempt]
            val ok = when (mode) {
                "vosk" -> startVoskAsk()
                else -> startAndroidRecognizer(mode)
            }
            if (ok) return
            lastErrors.add("$mode: no disponible")
            askAttempt++
        }
        // Ninguno funcionó.
        disableHeadsetMic()
        followUp = false
        Log.e(TAG, "Ningún reconocedor funcionó: $lastErrors")
        HanaLive.post { info = "Reconocedores: " + lastErrors.joinToString(" · ") }
        speakThen("[triste] No pude usar el micrófono para entenderte. Revisa en Ajustes que Nova tenga permiso de micrófono.")
    }

    private fun askerFailed(mode: String, why: String) {
        Log.w(TAG, "Reconocedor $mode falló: $why")
        lastErrors.add("$mode: $why")
        stopAskers()
        if (state != State.ASKING) return
        askAttempt++
        main.postDelayed({ if (state == State.ASKING) startAsker() }, 300)
    }

    private fun askerWorked(mode: String, text: String) {
        if (Store.recognizerMode != mode) Store.recognizerMode = mode
        lastTone = if (Store.detectTone && mode != "vosk") VoiceTone.finish() else null
        lastTone?.let { t -> Store.lastTone = t.label; HanaLive.post { voiceVersion++ } }
        stopAskers()
        handleQuestion(text)
    }

    private fun askerHeardNothing(mode: String) {
        if (Store.recognizerMode.isEmpty()) Store.recognizerMode = mode
        stopAskers()
        // El reconocedor se rinde rápido con el silencio: seguimos escuchando hasta que se acabe la ventana.
        if (state == State.ASKING && System.currentTimeMillis() < listenUntil) {
            main.postDelayed({ if (state == State.ASKING) startAsker() }, 150)
            return
        }
        // Silencio largo: volvemos a esperar su nombre sin gastar cuota.
        pendingCall = null
        disableHeadsetMic()
        followUp = false
        backToWake()
    }

    private fun createAndroidRecognizer(mode: String): SpeechRecognizer? = try {
        when (mode) {
            "google" -> {
                val googlePkg = "com.google.android.googlequicksearchbox"
                packageManager.getPackageInfo(googlePkg, 0)
                SpeechRecognizer.createSpeechRecognizer(
                    this, ComponentName(googlePkg, "com.google.android.voicesearch.serviceapi.GoogleRecognitionService")
                )
            }
            "default" -> if (SpeechRecognizer.isRecognitionAvailable(this)) SpeechRecognizer.createSpeechRecognizer(this) else null
            "ondevice" -> if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this))
                SpeechRecognizer.createOnDeviceSpeechRecognizer(this) else null
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    private fun errorName(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "audio"
        SpeechRecognizer.ERROR_CLIENT -> "cliente"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "permisos"
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "red"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ocupado"
        SpeechRecognizer.ERROR_SERVER -> "servidor"
        else -> "código $code"
    }

    /** Tono con que habló la última frase (para que Nova responda acorde). */
    private var lastTone: VoiceTone.Tone? = null

    private fun startAndroidRecognizer(mode: String): Boolean {
        VoiceTone.start()
        val r = createAndroidRecognizer(mode) ?: return false
        recognizer = r
        r.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() { VoiceTone.beginSpeech() }
            override fun onRmsChanged(rmsdB: Float) { VoiceTone.rms(rmsdB) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                if (recognizer !== r) return
                val noSpeech = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (noSpeech) askerHeardNothing(mode) else askerFailed(mode, errorName(error))
            }

            override fun onResults(results: Bundle?) {
                if (recognizer !== r) return
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank()) askerHeardNothing(mode) else askerWorked(mode, text)
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-CO")
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        }
        return try {
            r.startListening(intent)
            true
        } catch (e: Exception) {
            recognizer = null
            try { r.destroy() } catch (x: Exception) { }
            false
        }
    }

    /** Reconocimiento sin internet con el modelo Vosk (respaldo). */
    private fun startVoskAsk(): Boolean {
        val m = model ?: return false
        return try {
            lastAskPartial = ""
            val rec = Recognizer(m, 16000.0f)
            askVosk = SpeechService(rec, 16000.0f).also { it.startListening(voskAskListener, 10_000) }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Vosk (pregunta) falló", e)
            false
        }
    }

    private val voskAskListener = object : org.vosk.android.RecognitionListener {
        private fun textOf(json: String?, key: String) = try { JSONObject(json ?: "{}").optString(key).trim() } catch (e: Exception) { "" }
        override fun onPartialResult(hypothesis: String?) {
            val t = textOf(hypothesis, "partial")
            if (t.isNotEmpty()) lastAskPartial = t
        }
        override fun onResult(hypothesis: String?) {
            if (state != State.ASKING || askVosk == null) return
            val t = textOf(hypothesis, "text")
            if (t.isNotEmpty()) askerWorked("vosk", t)
        }
        override fun onFinalResult(hypothesis: String?) = onResult(hypothesis)
        override fun onError(exception: Exception?) {
            if (state == State.ASKING && askVosk != null) askerFailed("vosk", exception?.message ?: "error")
        }
        override fun onTimeout() {
            if (state != State.ASKING || askVosk == null) return
            if (lastAskPartial.isNotEmpty()) askerWorked("vosk", lastAskPartial) else askerHeardNothing("vosk")
        }
    }

    private fun handleQuestion(text: String) {
        disableHeadsetMic()
        // ¿Respuesta a "¿Llamo a X?"
        pendingCall?.let { pc ->
            pendingCall = null
            if (System.currentTimeMillis() < pc.until) {
                when {
                    isYes(text) -> { placeCall(pc.contact, pc.via); return }
                    isNo(text) -> { followUp = false; speakThen("[normal] Listo, no llamo."); return }
                }
            }
        }
        quickPhoneAction(text)?.let { reply ->
            followUp = false
            Store.saveChat(Store.chat() + ChatMessage("user", text) + ChatMessage("hana", HanaBrain.parseEmotion(reply).second))
            speakThen(reply)
            return
        }
        if (isSleepCommand(text)) {
            sleepNow()
            return
        }
        val p = pack ?: Characters.active(this)
        Calls.parse(text, listOf(p.name, p.wakePhrases.minByOrNull { it.length } ?: ""))?.let { (who, via) ->
            handleCallCommand(who, via)
            return
        }
        if (isLockCommand(text)) {
            lockScreen()
            return
        }
        if (isListenCommand(text)) {
            identifySound(text)
            return
        }
        val names = listOf(p.name, p.wakePhrases.minByOrNull { it.length } ?: "")
        if (MotoMode.isStop(text)) {
            followUp = false
            MotoMode.stopAll(this)
            speakThen("[feliz] ¡Bienvenido! Qué bueno que llegaste bien~")
            return
        }
        MotoMode.parseStart(text, names)?.let { dest ->
            startMotoMode(dest)
            return
        }
        MusicControl.parse(text, listOf(p.name, p.wakePhrases.minByOrNull { it.length } ?: ""))?.let { cmd ->
            handleMusic(cmd)
            return
        }
        AppLauncher.parseOpenCommand(text)?.let { name ->
            val app = AppLauncher.find(this, name)
            if (app != null) {
                openApp(app)
                return
            }
        }
        state = State.THINKING
        HanaLive.post { mode = Mode.THINKING; expression = Expr.THINK; caption = "" }
        updateNotification("Pensando…")
        val history = Store.chat() + ChatMessage("user", text)
        Store.saveChat(history)
        // A Gemini le contamos cómo lo dijo (sin guardarlo en el historial).
        val tone = lastTone
        val forModel = if (tone != null && tone.forModel.isNotEmpty())
            history.dropLast(1) + ChatMessage("user", "$text\n[Nota del sistema, no la menciones literalmente: lo dijo ${tone.forModel}.]")
        else history
        scope.launch {
            val reply = withContext(Dispatchers.IO) {
                try {
                    HanaBrain.reply(applicationContext, forModel, handsFree = true)
                } catch (e: Exception) {
                    "[triste] " + HanaBrain.friendlyError(e)
                }
            }
            val (_, clean) = HanaBrain.parseEmotion(reply)
            Store.saveChat(Store.chat() + ChatMessage("hana", clean))
            followUp = Store.continuous && !isGoodbye(text)
            speakThen(reply) {
                lastTone = null
                if (followUp) { state = State.IDLE; askNow() } else backToWake()
            }
        }
    }

    // ---------------- Hablar ----------------
    /** Habla un texto (puede traer etiqueta de emoción) y luego ejecuta [then] o vuelve a escuchar. */
    private fun speakThen(raw: String, voiceOverride: String? = null, cacheAudio: Boolean = false, then: (() -> Unit)? = null) {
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
        if (clean.isEmpty()) {
            main.postDelayed({ onSpeechDone() }, 300)
            return
        }
        val option = if (voiceOverride != null) Voices.byId(voiceOverride) else Voices.forCharacter(p)
        requestFocus()
        if (option.isGemini && Store.apiKey.isNotBlank()) {
            val spokenText = HanaBrain.cleanForSpeech(clean)
            scope.launch {
                val audio = withContext(Dispatchers.IO) {
                    try {
                        if (cacheAudio) cachedTts(option, spokenText)
                        else GeminiTts.synth(Store.apiKey, Store.ttsModel, option, spokenText)
                    } catch (e: Exception) {
                        Log.w(TAG, "Voz de Gemini falló, uso la del celular", e)
                        val why = if (e is GeminiException) "error ${e.code}" else (e.message ?: "error")
                        HanaLive.post { info = "La voz de Gemini falló ($why); usé la del celular" }
                        null
                    }
                }
                if (!speaking) return@launch
                if (audio != null && audio.pcm.size > 1000) playPcm(audio) else deviceSpeak(clean, Voices.byId("latina"), p)
            }
        } else {
            deviceSpeak(clean, if (option.isGemini) Voices.byId("latina") else option, p)
        }
    }

    /** Guarda en caché frases cortas (como "Dime...") para que suenen al instante con la voz de Gemini. */
    private fun cachedTts(option: VoiceOption, text: String): GeminiTts.Audio {
        val f = File(cacheDir, "voz_${option.id}_${Store.ttsModel.hashCode()}_${text.hashCode()}.pcm")
        if (f.exists() && f.length() > 1004) {
            val bytes = f.readBytes()
            val rate = (bytes[0].toInt() and 0xff) or ((bytes[1].toInt() and 0xff) shl 8) or
                ((bytes[2].toInt() and 0xff) shl 16) or ((bytes[3].toInt() and 0xff) shl 24)
            return GeminiTts.Audio(bytes.copyOfRange(4, bytes.size), rate)
        }
        val audio = GeminiTts.synth(Store.apiKey, Store.ttsModel, option, text)
        try {
            f.outputStream().use { out ->
                val r = audio.sampleRate
                out.write(byteArrayOf((r and 0xff).toByte(), ((r shr 8) and 0xff).toByte(), ((r shr 16) and 0xff).toByte(), ((r shr 24) and 0xff).toByte()))
                out.write(audio.pcm)
            }
        } catch (e: Exception) { }
        return audio
    }

    private fun deviceSpeak(text: String, option: VoiceOption, p: CharacterPack) {
        val t = tts
        if (t == null || !ttsReady) {
            main.postDelayed({ onSpeechDone() }, 400)
            return
        }
        var useOption = option
        val loc = Locale.forLanguageTag(option.locale)
        if (t.setLanguage(loc) < TextToSpeech.LANG_AVAILABLE) {
            HanaLive.post { info = "Falta instalar la voz \"${option.label}\" en el celular" }
            useOption = Voices.byId("latina")
            for (tag in listOf("es-CO", "es-419", "es-US", "es-MX", "es-ES", "es")) {
                if (t.setLanguage(Locale.forLanguageTag(tag)) >= TextToSpeech.LANG_AVAILABLE) break
            }
        }
        if (useOption.translit == Translit.NONE && useOption.locale.startsWith("es")) {
            NaturalVoices.pick(t, Store.ttsVoiceFor(p.id), useOption.locale)?.let { v -> try { t.voice = v } catch (e: Exception) { } }
        }
        t.setPitch(Store.pitchFor(p.id, p.pitch) * useOption.pitchMul)
        // Si le susurraste, ella también responde más bajito y despacio.
        val whisper = lastTone == VoiceTone.Tone.WHISPER && state != State.ENROLL
        val soft = lastTone == VoiceTone.Tone.SOFT
        t.setSpeechRate(Store.rateFor(p.id) * (if (whisper) 0.88f else if (soft) 0.95f else 1f))
        val params = Bundle().apply {
            if (whisper) putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 0.45f)
            else if (soft) putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 0.75f)
        }
        t.speak(Voices.prepare(useOption, HanaBrain.cleanForSpeech(text)), TextToSpeech.QUEUE_FLUSH, params, "svc")
    }

    private val trackTimeout = Runnable { finishTrack() }

    private fun playPcm(audio: GeminiTts.Audio) {
        stopTrack()
        val pcm = if (audio.pcm.size % 2 == 0) audio.pcm else audio.pcm.copyOf(audio.pcm.size - 1)
        try {
            val t = AudioTrack.Builder()
                .setAudioAttributes(speechAttrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(audio.sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size)
                .build()
            t.write(pcm, 0, pcm.size)
            val frames = pcm.size / 2
            t.setNotificationMarkerPosition(frames - 1)
            t.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(track: AudioTrack?) { main.post { finishTrack() } }
                override fun onPeriodicNotification(track: AudioTrack?) {}
            }, main)
            track = t
            HanaLive.post { talking = true }
            t.play()
            main.postDelayed(trackTimeout, frames * 1000L / audio.sampleRate + 800)
        } catch (e: Exception) {
            Log.e(TAG, "No pude reproducir el audio de Gemini", e)
            finishTrack()
        }
    }

    private fun finishTrack() {
        main.removeCallbacks(trackTimeout)
        if (track == null && !speaking) return
        stopTrack()
        onSpeechDone()
    }

    private fun stopTrack() {
        main.removeCallbacks(trackTimeout)
        track?.let {
            try { it.stop() } catch (e: Exception) { }
            try { it.release() } catch (e: Exception) { }
        }
        track = null
    }

    private fun stopAllAudio() {
        tts?.stop()
        stopTrack()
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
        stopAskers()
        stopAllAudio()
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
        val ch = NotificationChannel(CHANNEL, "Nova escuchando", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Aviso mientras Nova está escuchando"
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
            .setContentTitle(pack?.name ?: "Nova")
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
