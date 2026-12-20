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
            else Toast.makeText(this, "Nova necesita el micrófono para escucharte.", Toast.LENGTH_LONG).show()
            afterMicPermission = null
        }

    private val callPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }

    private val phonePermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            tick++
            if (HanaVoiceService.running) restartListening()
        }

    fun requestPhonePermissions(perms: Array<String>) = phonePermissions.launch(perms)

    fun openDndSettings() {
        try { startActivity(PhoneActions.dndSettingsIntent()) } catch (e: Exception) { openAppSettings() }
    }

    fun hasCallPermissions(): Boolean = Calls.hasContacts(this) && Calls.hasCallPhone(this)

    fun requestCallPermissions() {
        callPermissions.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE))
    }

    /** Tocar a Hana: si está dormida la despierta; si no, le hablas. */
    fun onAvatarTap() {
        if (!Store.wakeWord) {
            withMic {
                Store.wakeWord = true
                HanaVoiceService.start(this, HanaVoiceService.ACTION_SAY, "[feliz] ¡Ya desperté! Llámame cuando me necesites.")
                tick++
            }
        } else {
            listenNow()
        }
    }

    private val zipPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) importCharacter(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        Store.init(this)
        CrashLog.notifyIfCrashed(this)
        Notifier.createChannel(this)
        enableEdgeToEdge()
        applyLockScreenMode()
        HanaLive.onHide = { hideForLock() }
        ScreenOff.restore(this)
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
        // Al volver de dar el permiso de superposición, actualizamos la burbuja.
        if (Store.bubble && HanaVoiceService.running) restartListening()
        HanaLive.appVisible = true
        try { getSystemService(android.app.NotificationManager::class.java).cancel(HanaVoiceService.WAKE_NOTIF_ID) } catch (e: Exception) { }
        tick++
        wakeUpHana()
    }

    override fun onDestroy() {
        try { listTts?.shutdown() } catch (e: Exception) { }
        if (HanaLive.onHide != null) HanaLive.onHide = null
        super.onDestroy()
    }

    override fun onPause() {
        HanaLive.appVisible = false
        super.onPause()
    }

    /** Permite que Hana aparezca sobre la pantalla de bloqueo cuando la llamas. */
    fun applyLockScreenMode() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(Store.showOnLock)
            setTurnScreenOn(Store.showOnLock)
        }
    }

    // ---------------- Permisos para aparecer al llamarla ----------------
    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(this)

    fun canFullScreen(): Boolean =
        Build.VERSION.SDK_INT < 34 || getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent()

    fun openOverlaySettings() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (e: Exception) { openAppSettings() }
    }

    fun openFullScreenSettings() {
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
                return
            } catch (e: Exception) { }
        }
        openAppSettings()
    }

    /** Antes de bloquear: que Hana no se quede encima de la pantalla de bloqueo. */
    fun hideForLock() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(false)
            setTurnScreenOn(false)
        }
        moveTaskToBack(true)
    }

    fun isLockVoiceOn(): Boolean = HanaAdmin.isEnabled(this)

    fun enableLockPermission() {
        try {
            startActivity(HanaAdmin.requestIntent(this))
        } catch (e: Exception) { openAppSettings() }
    }

    fun setBubble(enabled: Boolean) {
        Store.bubble = enabled
        if (enabled && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Activa \"Mostrar sobre otras apps\" para Nova y vuelve", Toast.LENGTH_LONG).show()
            openOverlaySettings()
            return
        }
        if (enabled && !Store.wakeWord) {
            Toast.makeText(this, "Nova flotante necesita que Nova esté despierta", Toast.LENGTH_LONG).show()
        }
        if (HanaVoiceService.running || (enabled && Store.wakeWord)) restartListening()
        tick++
    }

    fun copyLastError() {
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Error de Nova", CrashLog.last(this)))
        Toast.makeText(this, "Error copiado: pégamelo en el chat", Toast.LENGTH_LONG).show()
    }

    fun canTurnScreenOff(): Boolean = ScreenOff.canWrite(this)

    fun openWriteSettings() {
        try { startActivity(ScreenOff.permissionIntent(this)) } catch (e: Exception) { openAppSettings() }
    }

    fun disableLockPermission() {
        HanaAdmin.disable(this)
        tick++
    }

    /** Permisos especiales de Xiaomi (ventanas emergentes en segundo plano, pantalla de bloqueo). */
    fun openXiaomiPermissions() {
        val i = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
            putExtra("extra_pkgname", packageName)
        }
        try { startActivity(i) } catch (e: Exception) { openAppSettings() }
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

    /** Motor de voz solo para listar las voces disponibles en Ajustes. */
    private var listTts: android.speech.tts.TextToSpeech? = null
    var naturalVoices by mutableStateOf<List<android.speech.tts.Voice>>(emptyList())

    fun loadNaturalVoices() {
        if (listTts != null) return
        listTts = android.speech.tts.TextToSpeech(this) { st ->
            if (st == android.speech.tts.TextToSpeech.SUCCESS) {
                val list = listTts?.let { NaturalVoices.spanish(it) }.orEmpty()
                runOnUiThread { naturalVoices = list }
            }
        }
    }

    fun previewNaturalVoice(characterId: String, voiceName: String) {
        Store.setTtsVoiceFor(characterId, voiceName)
        // Si eligió una voz del celular, la opción debe ser una voz del celular sin acento
        val cur = Voices.byId(Store.voiceFor(characterId))
        if (cur.isGemini || cur.translit != Translit.NONE || !cur.locale.startsWith("es")) Store.setVoiceFor(characterId, "latina")
        previewVoice(Store.voiceFor(characterId))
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
