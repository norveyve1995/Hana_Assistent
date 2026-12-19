package com.hana.asistente

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/** "Nova, modo moto": abre la app de la moto, Waze y la música de una sola vez. */
object MotoMode {

    /** Entiende "modo moto", "modo moto a la oficina", "vamos", "vámonos"… Devuelve el destino ("" si no dijo). */
    fun parseStart(text: String, names: List<String>): String? {
        var t = AppLauncher.norm(text)
        val prefix = names.map { AppLauncher.norm(it) }.filter { it.isNotEmpty() }.joinToString("|") { Regex.escape(it) }
        if (prefix.isNotEmpty()) t = t.replace(Regex("^(?:(?:oye|hey|hola) )?(?:(?:$prefix)(?: san)? )?"), "")
        t = t.replace(Regex(" (?:por favor|porfa)$"), "").trim()
        Regex("^(?:activa |pon |inicia |arranca )?(?:el )?modo (?:moto|motero|motocicleta)(?: (?:a|hacia|para|rumbo a)(?: la| el)? (.+))?$").find(t)?.let {
            return it.groupValues[1].trim()
        }
        if (Regex("^(?:vamos|vamonos|arrancamos|arranquemos|nos vamos|a rodar)$").matches(t)) return ""
        Regex("^(?:vamos|vamonos|arrancamos|nos vamos) (?:para|pa|a)(?: la| el| mi)? (.+)$").find(t)?.let { return it.groupValues[1].trim() }
        return null
    }

    fun isStop(text: String): Boolean {
        val t = AppLauncher.norm(text)
        return Regex("(?:^|\\s)(?:ya )?llegue$").containsMatchIn(t) ||
            Regex("(?:desactiva|apaga|termina|quita|sal del?|cierra)(?: el)? modo (?:moto|motero)").containsMatchIn(t)
    }

    // ---------- App de la moto ----------
    fun bikeApp(ctx: Context): AppLauncher.App? {
        val saved = Store.motoAppPkg
        val apps = AppLauncher.apps(ctx)
        if (saved.isNotEmpty()) apps.firstOrNull { it.pkg == saved }?.let { return it }
        return apps.firstOrNull { it.norm.split(' ').contains("tvs") || it.pkg.contains("tvs", true) }
            ?: apps.firstOrNull { it.norm.contains("tvs") }
    }

    // ---------- Waze ----------
    private fun wazeIntent(destination: String): Intent {
        val d = AppLauncher.norm(destination)
        val uri = when {
            d.isEmpty() -> null
            Regex("^(?:la |mi )?(?:casa|hogar|apartamento|apto)$").matches(d) -> "https://waze.com/ul?favorite=home&navigate=yes"
            Regex("^(?:el |la |mi )?(?:trabajo|oficina|chamba|camello)$").matches(d) -> "https://waze.com/ul?favorite=work&navigate=yes"
            else -> "https://waze.com/ul?q=${Uri.encode(destination)}&navigate=yes"
        }
        return if (uri != null) Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage("com.waze")
        else Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage("com.waze")
    }

    private fun start(ctx: Context, i: Intent): Boolean = try {
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) { false }

    private fun bringWazeFront(ctx: Context) {
        ctx.packageManager.getLaunchIntentForPackage("com.waze")?.let {
            start(ctx, it.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    data class Result(val bike: String?, val waze: Boolean, val music: Boolean)

    /** Ejecuta el modo moto. Las apps se abren escalonadas para que Waze quede encima. */
    fun startAll(ctx: Context, destination: String, done: (Result) -> Unit) {
        val h = Handler(Looper.getMainLooper())
        var delay = 0L
        val bike = if (Store.motoBikeApp) bikeApp(ctx) else null
        if (bike != null) {
            AppLauncher.launch(ctx, bike)
            delay = 4_000L // tiempo para que la app de la moto se conecte
        }
        h.postDelayed({
            val waze = Store.motoWaze && start(ctx, wazeIntent(destination))
            var music = false
            h.postDelayed({
                if (Store.motoMusic) {
                    MusicControl.key(ctx, KeyEvent.KEYCODE_MEDIA_PLAY)
                    h.postDelayed({
                        if (!MusicControl.isPlaying(ctx)) {
                            music = MusicControl.playSearch(ctx, "", null)
                            // La app de música se abrió encima: devolvemos Waze al frente.
                            if (music && waze) h.postDelayed({ bringWazeFront(ctx) }, 3_000)
                        } else music = true
                        done(Result(bike?.label, waze, music))
                    }, 1_500)
                } else done(Result(bike?.label, waze, false))
            }, if (waze) 2_500L else 0L)
        }, delay)
    }

    /** "Llegué": pausa la música. */
    fun stopAll(ctx: Context) {
        if (MusicControl.isPlaying(ctx)) MusicControl.key(ctx, KeyEvent.KEYCODE_MEDIA_PAUSE)
    }
}
