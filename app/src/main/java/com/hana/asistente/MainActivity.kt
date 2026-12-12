package com.hana.asistente

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : ComponentActivity() {

    private var tts: TextToSpeech? = null
    private var lastInputWasVoice = false

    val messages = mutableStateListOf<ChatMessage>()
    var busy by mutableStateOf(false)
    var tick by mutableStateOf(0) // sube cada vez que cambian agenda/notas, para refrescar pantallas

    private val speechLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val text = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (result.resultCode == RESULT_OK && !text.isNullOrBlank()) {
                lastInputWasVoice = true
                send(text)
            }
        }

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private var afterMicPermission: (() -> Unit)? = null
    private val micPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) afterMicPermission?.invoke()
            else Toast.makeText(this, "Hana necesita el micrófono para el modo manos libres.", Toast.LENGTH_LONG).show()
            afterMicPermission = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Notifier.createChannel(this)
        enableEdgeToEdge()

        reloadChat()
        Store.onChatChanged = { runOnUiThread { if (!busy) reloadChat() } }

        initTts()

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        // Si el modo "Oye Hana" estaba activo (por ejemplo, después de reiniciar el celular), lo retomamos.
        if (Store.wakeWord && hasMic() && !HanaVoiceService.running) {
            try { HanaVoiceService.start(this, HanaVoiceService.ACTION_START) } catch (e: Exception) { }
        }

        setContent { HanaTheme { HanaApp(this) } }
    }

    override fun onResume() {
        super.onResume()
        if (!busy) reloadChat()
        tick++
    }

    override fun onDestroy() {
        Store.onChatChanged = null
        tts?.shutdown()
        super.onDestroy()
    }

    private fun reloadChat() {
        messages.clear()
        messages.addAll(Store.chat())
        if (messages.isEmpty()) {
            messages.add(ChatMessage("hana", "¡Hola! Soy Hana 🌸 Puedes escribirme, tocar el micrófono o activar \"Oye Hana\" en Ajustes para hablarme sin manos."))
        }
    }

    // ---------------- Manos libres ----------------
    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun withMic(action: () -> Unit) {
        if (hasMic()) action() else {
            afterMicPermission = action
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun setWakeWord(enabled: Boolean) {
        if (enabled) {
            withMic {
                Store.wakeWord = true
                HanaVoiceService.start(this, HanaVoiceService.ACTION_START)
                tick++
            }
        } else {
            Store.wakeWord = false
            if (HanaVoiceService.running) HanaVoiceService.start(this, HanaVoiceService.ACTION_STOP)
            tick++
        }
    }

    fun setHelmetMic(enabled: Boolean) {
        Store.helmetMicForWake = enabled
        if (Store.wakeWord && HanaVoiceService.running) HanaVoiceService.start(this, HanaVoiceService.ACTION_START)
    }

    fun listenHandsFree() {
        withMic { HanaVoiceService.start(this, HanaVoiceService.ACTION_LISTEN) }
    }

    fun openAssistantSettings() {
        val intents = listOf(
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in intents) {
            try {
                startActivity(i)
                return
            } catch (e: Exception) { }
        }
    }

    // ---------------- Voz ----------------
    private fun initTts() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.let { t ->
                    for (tag in listOf("es-CO", "es-419", "es-US", "es-MX", "es-ES", "es")) {
                        if (t.setLanguage(Locale.forLanguageTag(tag)) >= TextToSpeech.LANG_AVAILABLE) break
                    }
                    t.setPitch(1.3f)      // voz un poco más aguda y tierna
                    t.setSpeechRate(1.05f)
                    t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            if (utteranceId == "reply" && lastInputWasVoice && Store.continuous) {
                                runOnUiThread { listen() }
                            }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {}
                    })
                }
            }
        }
    }

    fun speak(text: String, id: String = "reply") {
        tts?.speak(HanaBrain.cleanForSpeech(text), TextToSpeech.QUEUE_FLUSH, null, id)
    }

    fun listen() {
        tts?.stop()
        // Si el modo manos libres está activo, él tiene el micrófono: le pedimos que escuche.
        if (HanaVoiceService.running) {
            listenHandsFree()
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-CO")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Te escucho… 🌸")
        }
        try {
            speechLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "No encontré el reconocimiento de voz. Instala o actualiza la app de Google.", Toast.LENGTH_LONG).show()
        }
    }

    // ---------------- Chat ----------------
    fun sendTyped(text: String) {
        lastInputWasVoice = false
        send(text)
    }

    private fun send(text: String) {
        val t = text.trim()
        if (t.isEmpty() || busy) return
        messages.add(ChatMessage("user", t))
        Store.saveChat(messages)
        busy = true
        val snapshot = messages.toList()
        lifecycleScope.launch {
            val reply = withContext(Dispatchers.IO) {
                try {
                    HanaBrain.reply(applicationContext, snapshot)
                } catch (e: Exception) {
                    HanaBrain.friendlyError(e)
                }
            }
            messages.add(ChatMessage("hana", reply))
            Store.saveChat(messages)
            busy = false
            tick++
            if (Store.voiceEnabled) speak(reply)
        }
    }

    fun clearChat() {
        messages.clear()
        messages.add(ChatMessage("hana", "¡Listo! Empecemos de nuevo 🌸 ¿En qué te ayudo?"))
        Store.saveChat(messages)
    }

    // ---------------- Agenda / notas ----------------
    fun deleteReminder(id: Long) {
        ReminderScheduler.cancel(this, id)
        Store.deleteReminder(id)
        tick++
    }

    fun deleteNote(id: Long) {
        Store.deleteNote(id)
        tick++
    }

    fun addNote(text: String) {
        if (text.isBlank()) return
        Store.addNote(text)
        tick++
    }

    // ---------------- Permisos ----------------
    fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= 31) {
            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        }
    }

    fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }
}
