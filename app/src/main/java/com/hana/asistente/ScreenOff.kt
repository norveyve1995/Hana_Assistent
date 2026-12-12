package com.hana.asistente

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.core.content.ContextCompat

/**
 * Apaga la pantalla "como si se acabara el tiempo de espera": el celular se bloquea de forma normal
 * y la huella sigue funcionando (a diferencia del bloqueo de administrador, que obliga a usar el PIN).
 * Truco: baja un momento el tiempo de espera de la pantalla y lo restaura apenas se apaga.
 */
object ScreenOff {
    private const val TEMP_TIMEOUT_MS = 1000

    fun canWrite(ctx: Context): Boolean = Settings.System.canWrite(ctx)

    fun permissionIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.packageName}"))

    fun turnOff(ctx: Context): Boolean {
        if (!canWrite(ctx)) return false
        return try {
            val cr = ctx.contentResolver
            val current = Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, 30_000)
            // Guardamos el valor original solo si no es el nuestro (por si se llama dos veces).
            if (current > TEMP_TIMEOUT_MS * 5 || Store.savedScreenTimeout <= 0) Store.savedScreenTimeout = current
            Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, TEMP_TIMEOUT_MS)
        } catch (e: Exception) {
            false
        }
    }

    /** Devuelve el tiempo de espera original. Se puede llamar varias veces sin problema. */
    fun restore(ctx: Context) {
        val saved = Store.savedScreenTimeout
        if (saved <= 0 || !canWrite(ctx)) return
        try {
            Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, saved)
            Store.savedScreenTimeout = -1
        } catch (e: Exception) { }
    }
}

/** Cortina negra mientras la pantalla termina de apagarse. Tocarla cancela el bloqueo. */
class BlackoutActivity : Activity() {
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            ScreenOff.restore(context)
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val v = View(this).apply {
            setBackgroundColor(Color.BLACK)
            setOnClickListener {
                ScreenOff.restore(this@BlackoutActivity)
                finish()
            }
        }
        setContentView(v)
        window.attributes = window.attributes.apply { screenBrightness = 0f }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        // Seguridad: si en 25 s no se apagó, devolvemos todo como estaba.
        v.postDelayed({
            ScreenOff.restore(this)
            if (!isFinishing) finish()
        }, 25_000)
    }

    override fun onDestroy() {
        try { unregisterReceiver(screenOff) } catch (e: Exception) { }
        super.onDestroy()
    }
}
