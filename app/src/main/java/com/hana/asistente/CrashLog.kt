package com.hana.asistente

import android.content.Context
import android.widget.Toast

/** Si Nova se cierra por un error, lo guarda para mostrarlo la próxima vez que se abra. */
object CrashLog {
    private const val PREFS = "hana_crash"

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, previous))
    }

    private class Handler(val app: Context, val previous: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            try {
                val trace = android.util.Log.getStackTraceString(e).lines().take(25).joinToString("\n")
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean("shown", false).putString("last", "Versión ${versionOf(app)} · ${java.util.Date()}\n$trace").commit()
            } catch (x: Exception) { }
            previous?.uncaughtException(t, e)
        }
    }

    private fun versionOf(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) { "?" }

    fun last(ctx: Context): String = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("last", "") ?: ""

    fun clear(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("last").apply()

    /** Muestra un aviso si la última vez Nova se cerró por un error. */
    fun notifyIfCrashed(ctx: Context) {
        val l = last(ctx)
        if (l.isNotEmpty() && !ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("shown", false)) {
            Toast.makeText(ctx, "Nova se cerró por un error. Puedes copiarlo en Ajustes → Último error.", Toast.LENGTH_LONG).show()
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("shown", true).apply()
        }
    }
}
