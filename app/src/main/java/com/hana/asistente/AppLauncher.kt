package com.hana.asistente

import android.content.Context
import android.content.Intent
import java.text.Normalizer

/** Abre apps instaladas por su nombre ("abre WhatsApp", "abre la cámara"...). */
object AppLauncher {
    data class App(val label: String, val pkg: String, val norm: String)

    @Volatile private var cache: List<App>? = null
    @Volatile private var cacheTime = 0L

    // Formas en que la gente suele decir el nombre de algunas apps.
    private val aliases = mapOf(
        "guasap" to "whatsapp", "wasap" to "whatsapp", "wasa" to "whatsapp", "whats" to "whatsapp", "wpp" to "whatsapp",
        "yutub" to "youtube", "you tube" to "youtube", "insta" to "instagram", "face" to "facebook",
        "maps" to "maps", "mapas" to "maps", "google maps" to "maps", "camara" to "camara", "camera" to "camara",
        "fotos" to "galeria", "galeria" to "galeria", "ajustes" to "ajustes", "configuracion" to "ajustes",
        "spoti" to "spotify", "tik tok" to "tiktok", "calculadora" to "calculadora", "reloj" to "reloj",
        "alarma" to "reloj", "musica" to "musica", "correo" to "gmail", "mensajes" to "mensajes", "llamadas" to "telefono",
        "telefono" to "telefono", "navegador" to "chrome", "uber" to "uber", "didi" to "didi", "netflix" to "netflix"
    )

    fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
            .replace(Regex("[^a-z0-9ñ ]"), " ").replace(Regex("\\s+"), " ").trim()

    fun apps(ctx: Context): List<App> {
        val now = System.currentTimeMillis()
        cache?.let { if (now - cacheTime < 5 * 60_000) return it }
        val pm = ctx.packageManager
        val list = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName, norm(it.loadLabel(pm).toString())) }
            .filter { it.pkg != ctx.packageName }
            .distinctBy { it.pkg }
        cache = list
        cacheTime = now
        return list
    }

    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return d[b.length]
    }

    fun find(ctx: Context, spoken: String): App? {
        var q = norm(spoken)
            .replace(Regex("^(la app de|la aplicacion de|la app|la aplicacion|el app|la|el|mi|los|las)\\s+"), "")
            .replace(Regex("\\s+(por favor|porfa|porfis|app|aplicacion)$"), "")
            .trim()
        if (q.isEmpty()) return null
        aliases[q]?.let { q = it }
        val all = apps(ctx)
        all.firstOrNull { it.norm == q }?.let { return it }
        all.filter { it.norm.startsWith(q) || q.startsWith(it.norm) }.minByOrNull { it.norm.length }?.let { return it }
        all.filter { it.norm.split(' ').any { w -> w == q } || it.norm.contains(q) }.minByOrNull { it.norm.length }?.let { return it }
        // Parecido (por si el reconocimiento escribió el nombre un poco distinto)
        val best = all.map { app ->
            val words = listOf(app.norm.replace(" ", "")) + app.norm.split(' ')
            app to words.minOf { w -> lev(q.replace(" ", ""), w).toFloat() / maxOf(q.length, w.length, 1) }
        }.minByOrNull { it.second }
        return if (best != null && best.second <= 0.3f) best.first else null
    }

    fun launch(ctx: Context, app: App): Boolean = try {
        val i = ctx.packageManager.getLaunchIntentForPackage(app.pkg)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (i != null) { ctx.startActivity(i); true } else false
    } catch (e: Exception) {
        false
    }

    /** Extrae el nombre de la app de frases como "abre WhatsApp" u "Hana, ábreme la cámara". */
    fun parseOpenCommand(text: String): String? {
        val t = norm(text)
        val m = Regex("^(?:oye\\s+)?(?:[a-z]+\\s+)?(?:abre|abrir|abreme|abra|abri|abrime|lanza|inicia|entra a|entra en|entrar a|ve a|vete a|pon|ponme)\\s+(.+)$").find(t)
            ?: return null
        return m.groupValues[1].trim().ifEmpty { null }
    }
}
