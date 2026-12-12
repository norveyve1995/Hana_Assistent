package com.hana.asistente

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    var tick by mutableStateOf(0) // sube cuando cambian agenda/notas/ajustes, para refrescar pantallas

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { askMicIfNeeded() }

    private var afterMicPermission: (() -> Unit)? = null
    private val micPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) afterMicPermission?.invoke()
            else Toast.makeText(this, "Hana necesita el micrófono para escucharte.", Toast.LENGTH_LONG).show()
            afterMicPermission = null
        }

    private val zipPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) importCharacter(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Notifier.createChannel(this)
        enableEdgeToEdge()
        setContent { HanaTheme { HanaApp(this) } }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            askMicIfNeeded()
        }
    }

    override fun onResume() {
        super.onResume()
        tick++
        wakeUpHana()
    }

    // ---------------- Escucha ----------------
    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun withMic(action: () -> Unit) {
        if (hasMic()) action() else {
            afterMicPermission = action
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun askMicIfNeeded() {
        if (!hasMic()) withMic { wakeUpHana() } else wakeUpHana()
    }

    /** Al abrir la app, Hana empieza a escuchar sola (si el modo de escucha está activo). */
    private fun wakeUpHana() {
        if (Store.wakeWord && hasMic() && !HanaVoiceService.running) {
            try { HanaVoiceService.start(this, HanaVoiceService.ACTION_START) } catch (e: Exception) { }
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

    fun restartListening() {
        if (Store.wakeWord && hasMic()) HanaVoiceService.start(this, HanaVoiceService.ACTION_START)
    }

    fun setHelmetMic(enabled: Boolean) {
        Store.helmetMicForWake = enabled
        if (HanaVoiceService.running) restartListening()
    }

    fun listenNow() {
        withMic { HanaVoiceService.start(this, HanaVoiceService.ACTION_LISTEN) }
    }

    fun enrollVoice() {
        withMic { HanaVoiceService.start(this, HanaVoiceService.ACTION_ENROLL) }
    }

    fun previewVoice(voiceId: String) {
        val name = Characters.active(this).name
        val sample = "[feliz] ¡Hola! Soy $name. Mañana a las 7:30 te recuerdo la reunión, ¿te gusta cómo sueno así?"
        withMic { HanaVoiceService.start(this, HanaVoiceService.ACTION_SAY, sample, voiceId) }
    }

    fun openTtsSettings() {
        val intents = listOf(
            Intent("com.android.settings.TTS_SETTINGS"),
            Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in intents) {
            try {
                startActivity(i)
                return
            } catch (e: Exception) { }
        }
    }

    // ---------------- Personajes ----------------
    fun pickCharacterZip() {
        try {
            zipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        } catch (e: Exception) {
            Toast.makeText(this, "No pude abrir el selector de archivos.", Toast.LENGTH_LONG).show()
        }
    }

    private fun importCharacter(uri: Uri) {
        Toast.makeText(this, "Importando personaje…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try { Result.success(Characters.importZip(applicationContext, uri)) } catch (e: Exception) { Result.failure(e) }
            }
            result.onSuccess { pack ->
                selectCharacter(pack.id)
                Toast.makeText(this@MainActivity, "¡${pack.name} lista! (${pack.images.size} expresiones)", Toast.LENGTH_LONG).show()
            }.onFailure { e ->
                Toast.makeText(this@MainActivity, "No pude importar: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun selectCharacter(id: String) {
        Store.characterId = id
        HanaLive.characterVersion++
        HanaLive.expression = Expr.BASE
        if (HanaVoiceService.running) restartListening()
        tick++
    }

    fun deleteCharacter(id: String) {
        Characters.delete(this, id)
        HanaLive.characterVersion++
        if (HanaVoiceService.running) restartListening()
        tick++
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

    fun clearHistory() {
        Store.saveChat(emptyList())
        Toast.makeText(this, "Historial borrado", Toast.LENGTH_SHORT).show()
    }

    // ---------------- Ajustes del sistema ----------------
    fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= 31) {
            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        }
    }

    fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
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
}
