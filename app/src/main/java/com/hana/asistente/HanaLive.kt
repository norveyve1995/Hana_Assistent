package com.hana.asistente

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class Mode { OFF, LOADING, WAITING, LISTENING, THINKING, SPEAKING, ENROLL }

/** Estado en vivo que comparten el servicio de voz y la pantalla del avatar. */
object HanaLive {
    var mode by mutableStateOf(Mode.OFF)
    var expression by mutableStateOf(Expr.BASE)
    var talking by mutableStateOf(false)
    var caption by mutableStateOf("")
    var info by mutableStateOf("")            // texto pequeño extra (ej. progreso del registro de voz)
    var characterVersion by mutableStateOf(0) // sube cuando cambia el personaje o se importa uno
    var voiceVersion by mutableStateOf(0)     // sube cuando cambia la huella de voz o el último puntaje

    /** La pantalla de Hana está visible (no es estado de Compose). */
    @Volatile
    var appVisible = false

    /** La pantalla del avatar se registra aquí para poder esconderse antes de bloquear el celular. */
    @Volatile
    var onHide: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())

    fun post(block: HanaLive.() -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block(this) else main.post { block(this) }
    }
}
