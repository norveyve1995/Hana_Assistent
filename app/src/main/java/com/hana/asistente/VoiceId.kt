package com.hana.asistente

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.SpeakerModel
import java.io.File
import kotlin.math.sqrt

/**
 * Reconocimiento de hablante: compara la "huella" de la voz que dijo "Oye Hana"
 * con la que registraste. Todo ocurre en el celular, sin internet.
 */
object VoiceId {
    private var model: SpeakerModel? = null

    /** Carga el modelo de hablante (llamar en hilo de fondo). */
    @Synchronized
    fun load(ctx: Context): SpeakerModel? {
        model?.let { return it }
        return try {
            val dir = copyAssetDir(ctx, "model-spk")
            SpeakerModel(dir.absolutePath).also { model = it }
        } catch (e: Exception) {
            Log.e("HanaVoz", "No se pudo cargar el modelo de hablante", e)
            null
        }
    }

    private fun copyAssetDir(ctx: Context, name: String): File {
        val dest = File(ctx.filesDir, name)
        val uuid = try { ctx.assets.open("$name/uuid").bufferedReader().readText().trim() } catch (e: Exception) { "" }
        val marker = File(dest, "uuid")
        if (uuid.isNotEmpty() && marker.exists() && marker.readText().trim() == uuid) return dest
        dest.deleteRecursively()
        copy(ctx, name, dest)
        return dest
    }

    private fun copy(ctx: Context, assetPath: String, dest: File) {
        val children = ctx.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            ctx.assets.open(assetPath).use { i -> dest.outputStream().use { i.copyTo(it) } }
        } else {
            dest.mkdirs()
            children.forEach { copy(ctx, "$assetPath/$it", File(dest, it)) }
        }
    }

    fun vectorFrom(result: JSONObject): FloatArray? {
        val a = result.optJSONArray("spk") ?: return null
        if (a.length() == 0) return null
        return FloatArray(a.length()) { a.optDouble(it).toFloat() }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i]
        }
        if (na == 0.0 || nb == 0.0) return 0f
        return (dot / (sqrt(na) * sqrt(nb))).toFloat()
    }

    fun saved(): FloatArray? {
        val s = Store.voiceprint
        if (s.isBlank()) return null
        return try {
            val a = JSONArray(s)
            FloatArray(a.length()) { a.optDouble(it).toFloat() }
        } catch (e: Exception) { null }
    }

    fun save(samples: List<FloatArray>) {
        if (samples.isEmpty()) return
        val n = samples.first().size
        val avg = FloatArray(n)
        // Normalizamos cada muestra antes de promediar.
        for (s in samples) {
            var norm = 0.0
            for (v in s) norm += v * v
            val k = if (norm > 0) (1.0 / sqrt(norm)).toFloat() else 0f
            for (i in 0 until n) avg[i] += s[i] * k / samples.size
        }
        val a = JSONArray()
        avg.forEach { a.put(it.toDouble()) }
        Store.voiceprint = a.toString()
    }

    fun clear() {
        Store.voiceprint = ""
        Store.verifyVoice = false
    }
}
