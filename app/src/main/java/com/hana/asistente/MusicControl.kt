package com.hana.asistente

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.MediaStore
import android.view.KeyEvent

/** Reproducir y controlar música por voz (sale por donde esté conectado el audio: el casco, si está conectado). */
object MusicControl {

    sealed class Cmd {
        object Play : Cmd()
        data class PlayQuery(val query: String, val pkg: String?) : Cmd()
        object Pause : Cmd()
        object Next : Cmd()
        object Previous : Cmd()
        object VolumeUp : Cmd()
        object VolumeDown : Cmd()
    }

    val known = listOf(
        "com.spotify.music" to "Spotify",
        "free.daily.tube.background" to "DailyTube",
        "com.google.android.apps.youtube.music" to "YouTube Music",
        "deezer.android.app" to "Deezer",
        "com.apple.android.music" to "Apple Music",
        "com.amazon.mp3" to "Amazon Music",
        "com.google.android.youtube" to "YouTube",
        "com.miui.player" to "Música"
    )

    private fun isInstalled(ctx: Context, pkg: String) =
        try { ctx.packageManager.getPackageInfo(pkg, 0); true } catch (e: Exception) { false }

    /** Apps de música conocidas + cualquier "DailyTube" instalada + la que él haya elegido de la lista completa. */
    fun installed(ctx: Context): List<Pair<String, String>> {
        rememberLabels(ctx)
        val out = known.filter { isInstalled(ctx, it.first) }.toMutableList()
        val apps = AppLauncher.apps(ctx)
        apps.filter { it.norm.replace(" ", "").contains("dailytube") && out.none { o -> o.first == it.pkg } }
            .forEach { out.add(it.pkg to it.label) }
        val chosen = Store.musicApp
        if (chosen.isNotEmpty() && out.none { it.first == chosen }) apps.firstOrNull { it.pkg == chosen }?.let { out.add(it.pkg to it.label) }
        return out
    }

    fun preferred(ctx: Context): String? =
        Store.musicApp.takeIf { it.isNotEmpty() && isInstalled(ctx, it) } ?: installed(ctx).firstOrNull()?.first

    private var labels: Map<String, String> = emptyMap()

    fun nameOf(pkg: String?): String =
        known.firstOrNull { it.first == pkg }?.second ?: labels[pkg] ?: "tu app de música"

    fun rememberLabels(ctx: Context) {
        labels = AppLauncher.apps(ctx).associate { it.pkg to it.label }
    }

    private fun dailyTubePkg(): String = labels.entries.firstOrNull { it.value.lowercase().replace(" ", "").contains("dailytube") }?.key
        ?: "free.daily.tube.background"

    private fun appFromText(t: String): String? = when {
        Regex("spotify|spoti").containsMatchIn(t) -> "com.spotify.music"
        Regex("daily ?tube|deili ?tub|daili ?tub").containsMatchIn(t) -> dailyTubePkg()
        Regex("youtube music|yt music|you tube music").containsMatchIn(t) -> "com.google.android.apps.youtube.music"
        Regex("youtube|yutub|you tube").containsMatchIn(t) -> "com.google.android.youtube"
        Regex("deezer").containsMatchIn(t) -> "deezer.android.app"
        Regex("apple music").containsMatchIn(t) -> "com.apple.android.music"
        else -> null
    }

    // ---------- Entender la orden ----------
    fun parse(text: String, names: List<String>): Cmd? {
        var t = AppLauncher.norm(text)
        val prefix = names.map { AppLauncher.norm(it) }.filter { it.isNotEmpty() }.joinToString("|") { Regex.escape(it) }
        if (prefix.isNotEmpty()) t = t.replace(Regex("^(?:(?:oye|hey|hola) )?(?:(?:$prefix)(?: san)? )?"), "")
        t = t.replace(Regex("^(?:por favor|porfa) "), "").replace(Regex(" (?:por favor|porfa|ya)$"), "").trim()

        if (Regex("^(?:pausa|pausala|pausar|pon pausa|para|parala|deten|detente|silencio|stop)(?: (?:la )?(?:musica|cancion))?$").matches(t) ||
            Regex("^(?:para|deten|quita|apaga|pausa) la (?:musica|cancion)$").matches(t)) return Cmd.Pause
        if (Regex("^(?:siguiente|la siguiente|siguiente cancion|otra|otra cancion|pasala|pasa la cancion|saltala|salta|salta la cancion|cambia(?:la)?(?: de)?(?: la)? cancion|next)$").matches(t)) return Cmd.Next
        if (Regex("^(?:anterior|la anterior|cancion anterior|devuelvela|regresa la cancion|la de antes)$").matches(t)) return Cmd.Previous
        if (Regex("^(?:sube|subele|subir|aumenta)(?: el| al)? (?:volumen|musica)(?: .*)?$").matches(t) || t == "mas volumen") return Cmd.VolumeUp
        if (Regex("^(?:baja|bajale|bajar|disminuye)(?: el| al)? (?:volumen|musica)(?: .*)?$").matches(t) || t == "menos volumen") return Cmd.VolumeDown

        if (Regex("^(?:reproduce|reproducir|pon|ponme|pone|coloca|dale play|play|reanuda|continua|sigue con|quiero escuchar|toca)(?: (?:la|mi|algo de|un poco de))? ?(?:musica|cancion|canciones)?$").matches(t)) return Cmd.Play

        val m = Regex("^(?:reproduce|reproducir|ponme|pon|coloca|quiero escuchar|toca|reproduceme)\\s+(.+)$").find(t) ?: return null
        val verb = t.substringBefore(' ')
        var q = m.groupValues[1]
        val pkg = appFromText(q)
        q = q.replace(Regex("\\s+(?:en|por|de)\\s+(?:spotify|spoti|youtube music|yt music|you tube music|youtube|yutub|deezer|apple music|daily ?tube|deili ?tub|daili ?tub)$"), "")
            .replace(Regex("^(?:la cancion|el tema|musica de|canciones de|algo de|un poco de|la musica de|las canciones de)\\s+"), "")
            .trim()
        // Con "pon" solo es música si lo dice claro (para no confundir con "pon una alarma").
        val musicWords = Regex("musica|cancion|canciones|album|playlist|lista|tema|reggaeton|salsa|rock|vallenato|bachata|merengue|pop|rap|electronica|cumbia|baladas")
        if (verb in listOf("pon", "ponme", "coloca") && pkg == null && !musicWords.containsMatchIn(m.groupValues[1])) return null
        if (q.isEmpty()) return Cmd.Play
        return Cmd.PlayQuery(q, pkg)
    }

    // ---------- Acciones ----------
    fun key(ctx: Context, code: Int) {
        val am = ctx.getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    fun isPlaying(ctx: Context): Boolean = ctx.getSystemService(AudioManager::class.java).isMusicActive

    fun volume(ctx: Context, up: Boolean) {
        val am = ctx.getSystemService(AudioManager::class.java)
        repeat(2) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
        }
    }

    fun playSearch(ctx: Context, query: String, pkg: String?): Boolean {
        val target = pkg ?: preferred(ctx)
        val i = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .putExtra(SearchManager.QUERY, query)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (target != null) i.setPackage(target)
        if (try { ctx.startActivity(i); true } catch (e: Exception) { false }) return true
        // Apps como DailyTube no aceptan "reproducir búsqueda": probamos su buscador.
        if (query.isNotBlank() && target != null) {
            val search = Intent(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY, query).setPackage(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (try { ctx.startActivity(search); true } catch (e: Exception) { false }) return true
        }
        return try {
            throw IllegalStateException()
        } catch (e: Exception) {
            // Si esa app no acepta la búsqueda, al menos la abrimos.
            try {
                val launch = target?.let { ctx.packageManager.getLaunchIntentForPackage(it) }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (launch != null) { ctx.startActivity(launch); true } else false
            } catch (x: Exception) { false }
        }
    }
}
