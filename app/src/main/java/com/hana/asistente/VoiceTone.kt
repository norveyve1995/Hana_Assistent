package com.hana.asistente

/**
 * Estima el tono con que hablaste (susurro, suave, normal o fuerte) a partir del volumen
 * que reporta el reconocedor de voz mientras hablas. Se calibra solo con tu forma normal de hablar.
 */
object VoiceTone {
    enum class Tone(val label: String, val forModel: String) {
        WHISPER("susurro", "en susurro, muy bajito (puede que no quiera que lo escuchen; respóndele también bajito y con complicidad)"),
        SOFT("suave", "en voz suave y tranquila (respóndele con calma y ternura)"),
        NORMAL("normal", ""),
        LOUD("fuerte", "en voz fuerte o dura (puede estar molesto, apurado o en un sitio ruidoso; si parece molesto, pregúntale con cariño si está bien)")
    }

    private val samples = ArrayList<Float>()
    private var speaking = false

    fun start() { samples.clear(); speaking = false }
    fun beginSpeech() { speaking = true }
    fun rms(db: Float) { samples.add(db) }

    /** Devuelve el tono de la frase que acaba de decir (o null si no hay datos suficientes). */
    fun finish(): Tone? {
        if (samples.size < 6) return null
        val sorted = samples.sorted()
        val floor = sorted[(sorted.size * 0.15f).toInt()]          // ruido de fondo
        val speech = sorted.drop((sorted.size * 0.5f).toInt())       // la mitad más fuerte = la voz
        val level = speech.average().toFloat()
        val peak = sorted[(sorted.size * 0.95f).toInt().coerceAtMost(sorted.size - 1)]
        val contrast = level - floor                                 // qué tanto sobresale la voz del ruido

        val n = Store.toneSamples
        val base = Store.toneBaseline
        val tone = when {
            n < 4 -> when {                                          // sin calibrar: umbrales generales
                contrast < 2.0f && peak < 4f -> Tone.WHISPER
                level < 3.5f -> Tone.SOFT
                peak > 10.5f -> Tone.LOUD
                else -> Tone.NORMAL
            }
            level < base - 3.2f || (contrast < 2.0f && level < base - 1.5f) -> Tone.WHISPER
            level < base - 1.6f -> Tone.SOFT
            level > base + 2.2f || peak > base + 5.5f -> Tone.LOUD
            else -> Tone.NORMAL
        }
        // Aprendemos tu nivel normal solo con frases normales.
        if (tone == Tone.NORMAL || n < 4) {
            Store.toneBaseline = if (n == 0) level else base * 0.85f + level * 0.15f
            Store.toneSamples = n + 1
        }
        return tone
    }
}
