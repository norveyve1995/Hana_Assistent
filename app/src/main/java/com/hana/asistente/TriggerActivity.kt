package com.hana.asistente

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat

/**
 * Pantalla invisible que se abre con el botón de asistente del casco / audífonos Bluetooth
 * (VOICE_COMMAND) o si eliges a Hana como asistente del celular (ASSIST).
 * Solo le pide al servicio de voz que escuche y se cierra.
 */
class TriggerActivity : ComponentActivity() {
    private var fired = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
    }

    override fun onResume() {
        super.onResume()
        if (fired) return
        fired = true
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            try {
                HanaVoiceService.start(this, HanaVoiceService.ACTION_LISTEN)
            } catch (e: Exception) {
                startActivity(Intent(this, MainActivity::class.java))
            }
        } else {
            startActivity(Intent(this, MainActivity::class.java))
        }
        finish()
    }
}
