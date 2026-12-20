package com.hana.asistente

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ChatMessage(val role: String, val text: String) // role: "user" o "hana"
data class Note(val id: Long, val text: String, val createdAt: Long)
data class Reminder(val id: Long, val text: String, val triggerAt: Long, val done: Boolean)

/** Guarda todo en el almacenamiento privado de la app (nada sale del celular salvo el chat que va a Gemini). */
object Store {
    private lateinit var dir: File
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        val app = context.applicationContext
        dir = app.filesDir
        prefs = app.getSharedPreferences("hana_prefs", Context.MODE_PRIVATE)
    }

    // ---------- Ajustes ----------
    var apiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        set(v) = prefs.edit().putString("api_key", v.trim()).apply()

    var model: String
        get() = prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(v) = prefs.edit().putString("model", v.trim().ifEmpty { DEFAULT_MODEL }).apply()

    var userName: String
        get() = prefs.getString("user_name", "") ?: ""
        set(v) = prefs.edit().putString("user_name", v.trim()).apply()

    var voiceEnabled: Boolean
        get() = prefs.getBoolean("voice", true)
        set(v) = prefs.edit().putBoolean("voice", v).apply()

    /** Después de responder, escucha una vez más sin necesidad de repetir su nombre. */
    var continuous: Boolean
        get() = prefs.getBoolean("continuous2", true)
        set(v) = prefs.edit().putBoolean("continuous2", v).apply()

    /** Escucha con la pantalla apagada: "siempre", "auriculares" (solo con casco/audífonos Bluetooth) o "nunca". */
    var screenOffListen: String
        get() = prefs.getString("screen_off_listen", "siempre") ?: "siempre"
        set(v) = prefs.edit().putString("screen_off_listen", v).apply()

    /** Con batería baja (≤15 % y sin cargar), escuchar con pantalla apagada solo si hay casco/audífonos. */
    var lowBatterySaver: Boolean
        get() = prefs.getBoolean("low_battery_saver", true)
        set(v) = prefs.edit().putBoolean("low_battery_saver", v).apply()

    // ---------- Tono de voz ----------
    var detectTone: Boolean
        get() = prefs.getBoolean("detect_tone", true)
        set(v) = prefs.edit().putBoolean("detect_tone", v).apply()
    var toneBaseline: Float
        get() = prefs.getFloat("tone_base", 6f)
        set(v) = prefs.edit().putFloat("tone_base", v).apply()
    var toneSamples: Int
        get() = prefs.getInt("tone_n", 0)
        set(v) = prefs.edit().putInt("tone_n", v).apply()
    var lastTone: String
        get() = prefs.getString("last_tone", "") ?: ""
        set(v) = prefs.edit().putString("last_tone", v).apply()

    // ---------- Modo moto ----------
    var motoAppPkg: String
        get() = prefs.getString("moto_app", "") ?: ""
        set(v) = prefs.edit().putString("moto_app", v).apply()
    var motoBikeApp: Boolean
        get() = prefs.getBoolean("moto_bike", true)
        set(v) = prefs.edit().putBoolean("moto_bike", v).apply()
    var motoWaze: Boolean
        get() = prefs.getBoolean("moto_waze", true)
        set(v) = prefs.edit().putBoolean("moto_waze", v).apply()
    var motoMusic: Boolean
        get() = prefs.getBoolean("moto_music", true)
        set(v) = prefs.edit().putBoolean("moto_music", v).apply()

    /** App de música preferida (paquete). Vacío = la primera instalada. */
    var musicApp: String
        get() = prefs.getString("music_app", "") ?: ""
        set(v) = prefs.edit().putString("music_app", v).apply()

    /** Preguntar "¿Llamo a X?" antes de llamar. */
    var confirmCalls: Boolean
        get() = prefs.getBoolean("confirm_calls", true)
        set(v) = prefs.edit().putBoolean("confirm_calls", v).apply()

    /** Hana en miniatura flotando sobre las demás apps. */
    var bubble: Boolean
        get() = prefs.getBoolean("bubble", false)
        set(v) = prefs.edit().putBoolean("bubble", v).apply()

    var bubbleSizeDp: Float
        get() = prefs.getFloat("bubble_size", 120f)
        set(v) = prefs.edit().putFloat("bubble_size", v).apply()

    var bubbleX: Int
        get() = prefs.getInt("bubble_x", -1)
        set(v) = prefs.edit().putInt("bubble_x", v).apply()

    var bubbleY: Int
        get() = prefs.getInt("bubble_y", -1)
        set(v) = prefs.edit().putInt("bubble_y", v).apply()

    /** Segundos que Hana sigue escuchando (sin pedir su nombre) después de "Dime…" o de responder. */
    var listenWindowSec: Float
        get() = prefs.getFloat("listen_window", 12f)
        set(v) = prefs.edit().putFloat("listen_window", v).apply()

    /** Segundos máximos que Hana puede tardar pensando una respuesta. */
    var thinkLimitSec: Float
        get() = prefs.getFloat("think_limit", 8f)
        set(v) = prefs.edit().putFloat("think_limit", v).apply()

    /** El modelo elegido no acepta "thinkingConfig" (se detecta solo). */
    var noThinkingConfig: Boolean
        get() = prefs.getBoolean("no_thinking_cfg_" + model, false)
        set(v) = prefs.edit().putBoolean("no_thinking_cfg_" + model, v).apply()

    /** Cómo bloquear la pantalla: "pantalla" (apaga la pantalla, la huella funciona) o "admin" (inmediato, pide PIN). */
    var lockMethod: String
        get() = prefs.getString("lock_method", "pantalla") ?: "pantalla"
        set(v) = prefs.edit().putString("lock_method", v).apply()

    /** Tiempo de espera de pantalla original, guardado mientras Hana apaga la pantalla (-1 = nada pendiente). */
    var savedScreenTimeout: Int
        get() = prefs.getInt("saved_timeout", -1)
        set(v) = prefs.edit().putInt("saved_timeout", v).apply()

    var characterId: String
        get() = prefs.getString("character", "hana") ?: "hana"
        set(v) = prefs.edit().putString("character", v).apply()

    var showCaption: Boolean
        get() = prefs.getBoolean("caption", true)
        set(v) = prefs.edit().putBoolean("caption", v).apply()

    /** Al llamarla, traer la app al frente. */
    var popUpOnWake: Boolean
        get() = prefs.getBoolean("popup_wake", true)
        set(v) = prefs.edit().putBoolean("popup_wake", v).apply()

    /** Mostrarse sobre la pantalla de bloqueo y encender la pantalla al llamarla. */
    var showOnLock: Boolean
        get() = prefs.getBoolean("show_on_lock", true)
        set(v) = prefs.edit().putBoolean("show_on_lock", v).apply()

    // ---------- Voz de cada personaje ----------
    fun voiceFor(characterId: String): String = prefs.getString("voice_$characterId", "latina") ?: "latina"
    fun setVoiceFor(characterId: String, voiceId: String) = prefs.edit().putString("voice_$characterId", voiceId).apply()

    // "pitch2_": se reinició el tono por defecto (antes era muy agudo y sonaba robótico)
    fun pitchFor(characterId: String, default: Float): Float = prefs.getFloat("pitch2_$characterId", default)
    fun setPitchFor(characterId: String, v: Float) = prefs.edit().putFloat("pitch2_$characterId", v).apply()

    /** Voz exacta del motor de Google para cada personaje ("" = la de mejor calidad automáticamente). */
    fun ttsVoiceFor(characterId: String): String = prefs.getString("ttsvoice_$characterId", "") ?: ""
    fun setTtsVoiceFor(characterId: String, v: String) = prefs.edit().putString("ttsvoice_$characterId", v).apply()

    fun rateFor(characterId: String): Float = prefs.getFloat("rate_$characterId", 1.05f)
    fun setRateFor(characterId: String, v: Float) = prefs.edit().putFloat("rate_$characterId", v).apply()

    var ttsModel: String
        get() = prefs.getString("tts_model", DEFAULT_TTS_MODEL) ?: DEFAULT_TTS_MODEL
        set(v) = prefs.edit().putString("tts_model", v.trim().ifEmpty { DEFAULT_TTS_MODEL }).apply()

    const val DEFAULT_TTS_MODEL = "gemini-3.8-flash-lite-tts"

    /** Último reconocedor de voz que funcionó ("google", "default", "ondevice", "vosk"). */
    var recognizerMode: String
        get() = prefs.getString("recognizer", "") ?: ""
        set(v) = prefs.edit().putString("recognizer", v).apply()

    // ---------- Reconocer solo mi voz ----------
    var voiceprint: String
        get() = prefs.getString("voiceprint", "") ?: ""
        set(v) = prefs.edit().putString("voiceprint", v).apply()

    var verifyVoice: Boolean
        get() = prefs.getBoolean("verify_voice", false)
        set(v) = prefs.edit().putBoolean("verify_voice", v).apply()

    var voiceThreshold: Float
        get() = prefs.getFloat("voice_threshold", 0.50f)
        set(v) = prefs.edit().putFloat("voice_threshold", v).apply()

    var lastVoiceScore: Float
        get() = prefs.getFloat("last_score", -1f)
        set(v) = prefs.edit().putFloat("last_score", v).apply()

    /** Escuchar "Oye Nova" todo el tiempo (servicio manos libres). */
    var wakeWord: Boolean
        get() = prefs.getBoolean("wake_word2", true)
        set(v) = prefs.edit().putBoolean("wake_word2", v).apply()

    /** Mantener activo el micrófono del casco (Bluetooth) mientras espera "Oye Nova". */
    var helmetMicForWake: Boolean
        get() = prefs.getBoolean("helmet_wake", false)
        set(v) = prefs.edit().putBoolean("helmet_wake", v).apply()

    /** Aviso para que la pantalla de chat se refresque cuando el servicio de voz agrega mensajes. */
    @Volatile
    var onChatChanged: (() -> Unit)? = null

    fun notifyChat() {
        onChatChanged?.invoke()
    }

    const val DEFAULT_MODEL = "gemini-flash-latest"

    @Synchronized
    private fun newId(): Long {
        val id = prefs.getLong("next_id", 1L)
        prefs.edit().putLong("next_id", id + 1).apply()
        return id
    }

    // ---------- Archivos JSON ----------
    @Synchronized
    private fun readArray(name: String): JSONArray {
        val f = File(dir, name)
        if (!f.exists()) return JSONArray()
        return try { JSONArray(f.readText()) } catch (e: Exception) { JSONArray() }
    }

    @Synchronized
    private fun writeArray(name: String, arr: JSONArray) {
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(File(dir, name))
    }

    // ---------- Notas ----------
    @Synchronized
    fun notes(): List<Note> {
        val a = readArray("notes.json")
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Note(o.getLong("id"), o.getString("text"), o.getLong("createdAt"))
        }
    }

    @Synchronized
    private fun saveNotes(list: List<Note>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("text", it.text).put("createdAt", it.createdAt)) }
        writeArray("notes.json", a)
    }

    @Synchronized
    fun addNote(text: String): Note {
        val n = Note(newId(), text.trim(), System.currentTimeMillis())
        saveNotes(notes() + n)
        return n
    }

    @Synchronized
    fun deleteNote(id: Long): Boolean {
        val old = notes()
        val new = old.filterNot { it.id == id }
        saveNotes(new)
        return new.size != old.size
    }

    // ---------- Recordatorios / agenda ----------
    @Synchronized
    fun reminders(): List<Reminder> {
        val a = readArray("reminders.json")
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Reminder(o.getLong("id"), o.getString("text"), o.getLong("triggerAt"), o.optBoolean("done", false))
        }
    }

    @Synchronized
    private fun saveReminders(list: List<Reminder>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("text", it.text).put("triggerAt", it.triggerAt).put("done", it.done))
        }
        writeArray("reminders.json", a)
    }

    @Synchronized
    fun addReminder(text: String, triggerAt: Long): Reminder {
        val r = Reminder(newId(), text.trim(), triggerAt, false)
        saveReminders(reminders() + r)
        return r
    }

    @Synchronized
    fun deleteReminder(id: Long): Boolean {
        val old = reminders()
        val new = old.filterNot { it.id == id }
        saveReminders(new)
        return new.size != old.size
    }

    @Synchronized
    fun markDone(id: Long) {
        saveReminders(reminders().map { if (it.id == id) it.copy(done = true) else it })
    }

    // ---------- Conversación ----------
    @Synchronized
    fun chat(): List<ChatMessage> {
        val a = readArray("chat.json")
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            ChatMessage(o.getString("role"), o.getString("text"))
        }
    }

    @Synchronized
    fun saveChat(list: List<ChatMessage>) {
        val a = JSONArray()
        list.takeLast(80).forEach { a.put(JSONObject().put("role", it.role).put("text", it.text)) }
        writeArray("chat.json", a)
    }
}
