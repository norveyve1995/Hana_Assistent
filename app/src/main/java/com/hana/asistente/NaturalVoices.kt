package com.hana.asistente

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/** Elige las voces en español más naturales del motor de voz de Google. */
object NaturalVoices {
    private val preferredCountries = listOf("CO", "US", "419", "MX", "ES")

    fun spanish(t: TextToSpeech): List<Voice> = try {
        t.voices.orEmpty()
            .filter { it.locale.language == "es" && !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
            .sortedWith(compareByDescending<Voice> { it.quality }
                .thenBy { if (it.isNetworkConnectionRequired) 1 else 0 }
                .thenBy { preferredCountries.indexOf(it.locale.country).let { i -> if (i < 0) 99 else i } }
                .thenBy { it.name })
    } catch (e: Exception) { emptyList() }

    /** La voz guardada; si no hay, la de mejor calidad (sin internet primero) del país de la opción elegida. */
    fun pick(t: TextToSpeech, saved: String, locale: String): Voice? {
        val all = spanish(t)
        if (saved.isNotEmpty()) all.firstOrNull { it.name == saved }?.let { return it }
        val country = Locale.forLanguageTag(locale).country
        return all.filter { !it.isNetworkConnectionRequired && (country.isEmpty() || it.locale.country == country) }
            .maxByOrNull { it.quality }
            ?: all.firstOrNull { !it.isNetworkConnectionRequired }
    }

    /** Nombre amable: "Español (Estados Unidos) · voz 2 · muy alta calidad · sin internet". */
    fun label(v: Voice, index: Int): String {
        val country = v.locale.getDisplayCountry(Locale.forLanguageTag("es")).ifBlank { v.locale.country }
        val q = when {
            v.quality >= Voice.QUALITY_VERY_HIGH -> "muy alta calidad"
            v.quality >= Voice.QUALITY_HIGH -> "alta calidad"
            else -> "calidad normal"
        }
        val net = if (v.isNetworkConnectionRequired) "con internet" else "sin internet"
        return "Español ($country) · voz $index · $q · $net"
    }
}
