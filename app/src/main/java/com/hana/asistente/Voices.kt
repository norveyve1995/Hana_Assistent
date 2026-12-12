package com.hana.asistente

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

enum class Translit { NONE, KATAKANA, CYRILLIC }

/**
 * Una voz posible para el personaje.
 * - Del celular: un idioma del motor de voz + (opcional) transliteración del español a ese alfabeto,
 *   para que suene como alguien de ese país hablando español.
 * - De Gemini: una voz prediseñada + indicación de estilo/acento.
 */
data class VoiceOption(
    val id: String,
    val label: String,
    val group: String,
    val locale: String = "es-CO",
    val translit: Translit = Translit.NONE,
    val pitchMul: Float = 1f,
    val geminiVoice: String? = null,
    val geminiStyle: String = ""
) {
    val isGemini: Boolean get() = geminiVoice != null
}

object Voices {
    const val GROUP_PHONE = "Del celular (gratis, sin internet)"
    const val GROUP_GEMINI = "Gemini (más natural, usa cuota)"

    val all: List<VoiceOption> = listOf(
        VoiceOption("latina", "🇨🇴 Latina (sin acento)", GROUP_PHONE, "es-CO"),
        VoiceOption("espana", "🇪🇸 Española", GROUP_PHONE, "es-ES"),
        VoiceOption("japonesa", "🇯🇵 Japonesa hablando español", GROUP_PHONE, "ja-JP", Translit.KATAKANA, 1.08f),
        VoiceOption("rusa", "🇷🇺 Rusa hablando español", GROUP_PHONE, "ru-RU", Translit.CYRILLIC, 0.95f),
        VoiceOption("gringa", "🇺🇸 Estadounidense hablando español", GROUP_PHONE, "en-US"),
        VoiceOption("britanica", "🇬🇧 Británica hablando español", GROUP_PHONE, "en-GB"),
        VoiceOption("italiana", "🇮🇹 Italiana hablando español", GROUP_PHONE, "it-IT"),
        VoiceOption("francesa", "🇫🇷 Francesa hablando español", GROUP_PHONE, "fr-FR"),
        VoiceOption("brasilena", "🇧🇷 Brasileña hablando español", GROUP_PHONE, "pt-BR"),

        VoiceOption("g_leda", "Leda · juvenil y dulce", GROUP_GEMINI, geminiVoice = "Leda",
            geminiStyle = "con voz dulce, tierna y juvenil de chica de anime"),
        VoiceOption("g_achernar", "Achernar · suave", GROUP_GEMINI, geminiVoice = "Achernar",
            geminiStyle = "con voz suave, cariñosa y tranquila"),
        VoiceOption("g_laomedeia", "Laomedeia · alegre", GROUP_GEMINI, geminiVoice = "Laomedeia",
            geminiStyle = "con voz alegre, animada y juguetona"),
        VoiceOption("g_japonesa", "Leda · acento japonés", GROUP_GEMINI, geminiVoice = "Leda",
            geminiStyle = "con voz dulce y tierna, como una chica japonesa que habla español con acento japonés marcado"),
        VoiceOption("g_rusa", "Despina · acento ruso", GROUP_GEMINI, geminiVoice = "Despina",
            geminiStyle = "con voz suave y segura, como una chica rusa que habla español con acento ruso"),
        VoiceOption("g_inglesa", "Aoede · acento británico", GROUP_GEMINI, geminiVoice = "Aoede",
            geminiStyle = "con voz ligera y amable, como una chica inglesa que habla español con acento británico"),
        VoiceOption("g_coreana", "Autonoe · acento coreano", GROUP_GEMINI, geminiVoice = "Autonoe",
            geminiStyle = "con voz brillante y tierna, como una chica coreana que habla español con acento coreano")
    )

    fun byId(id: String?): VoiceOption = all.firstOrNull { it.id == id } ?: all.first()

    fun forCharacter(pack: CharacterPack?): VoiceOption = byId(Store.voiceFor(pack?.id ?: "hana"))

    /** Prepara el texto para la voz del celular elegida. */
    fun prepare(option: VoiceOption, text: String): String {
        val withNumbers = SpanishNumbers.expand(text)
        return when (option.translit) {
            Translit.NONE -> withNumbers
            Translit.KATAKANA -> SpanishTranslit.toKatakana(withNumbers)
            Translit.CYRILLIC -> SpanishTranslit.toCyrillic(withNumbers)
        }
    }
}

// ======================= Números a palabras =======================

object SpanishNumbers {
    private val units = listOf("cero", "uno", "dos", "tres", "cuatro", "cinco", "seis", "siete", "ocho", "nueve",
        "diez", "once", "doce", "trece", "catorce", "quince", "dieciséis", "diecisiete", "dieciocho", "diecinueve",
        "veinte", "veintiuno", "veintidós", "veintitrés", "veinticuatro", "veinticinco", "veintiséis", "veintisiete",
        "veintiocho", "veintinueve")
    private val tens = listOf("", "", "", "treinta", "cuarenta", "cincuenta", "sesenta", "setenta", "ochenta", "noventa")
    private val hundreds = listOf("", "ciento", "doscientos", "trescientos", "cuatrocientos", "quinientos",
        "seiscientos", "setecientos", "ochocientos", "novecientos")

    fun words(n: Long): String = when {
        n < 30 -> units[n.toInt()]
        n < 100 -> tens[(n / 10).toInt()] + if (n % 10 != 0L) " y " + units[(n % 10).toInt()] else ""
        n == 100L -> "cien"
        n < 1000 -> hundreds[(n / 100).toInt()] + if (n % 100 != 0L) " " + words(n % 100) else ""
        n < 1_000_000 -> (if (n / 1000 == 1L) "mil" else words(n / 1000) + " mil") + if (n % 1000 != 0L) " " + words(n % 1000) else ""
        else -> n.toString()
    }

    fun expand(text: String): String {
        // Horas "7:30" -> "siete y treinta"
        var t = Regex("\\b(\\d{1,2}):(\\d{2})\\b").replace(text) { m ->
            val h = m.groupValues[1].toLong(); val min = m.groupValues[2].toLong()
            words(h) + if (min == 0L) "" else " y " + words(min)
        }
        t = Regex("\\d{1,7}").replace(t) { m -> words(m.value.toLong()) }
        return t
    }
}

// ======================= Transliteración =======================

object SpanishTranslit {

    /** Convierte la ortografía española en una lista de fonemas simples. */
    private fun phonemes(word: String): List<String> {
        val w = Normalizer.normalize(word.lowercase(), Normalizer.Form.NFD)
            .replace("ñ", "ñ")
            .replace(Regex("\\p{M}"), "")
        val out = mutableListOf<String>()
        var i = 0
        fun at(k: Int) = if (k < w.length) w[k] else ' '
        while (i < w.length) {
            val c = w[i]
            val n = at(i + 1)
            when {
                c == 'c' && n == 'h' -> { out.add("ch"); i += 2; continue }
                c == 'l' && n == 'l' -> { out.add("y"); i += 2; continue }
                c == 'r' && n == 'r' -> { out.add("r"); i += 2; continue }
                c == 'q' && n == 'u' -> { out.add("k"); i += 2; continue }
                c == 'g' && n == 'u' && (at(i + 2) == 'e' || at(i + 2) == 'i') -> { out.add("g"); i += 2; continue }
                c == 'c' && (n == 'e' || n == 'i') -> out.add("s")
                c == 'g' && (n == 'e' || n == 'i') -> out.add("j")
                c == 'c' || c == 'k' || c == 'q' -> out.add("k")
                c == 'z' -> out.add("s")
                c == 'v' -> out.add("b")
                c == 'h' -> {}
                c == 'ñ' -> out.add("ny")
                c == 'x' -> { out.add("k"); out.add("s") }
                c == 'w' -> out.add("u")
                c == 'y' && (i == w.length - 1 || n !in "aeiou") -> out.add("i")
                c in "aeiou" -> out.add(c.toString())
                c in "bdfgjlmnprsty" -> out.add(c.toString())
                c == 'u' -> out.add("u")
                else -> {}
            }
            i++
        }
        return out
    }

    private fun isVowel(p: String) = p.length == 1 && p[0] in "aeiou"

    // ---------- Japonés (katakana) ----------
    private val kana: Map<String, List<String>> = mapOf(
        "" to listOf("ア", "イ", "ウ", "エ", "オ"),
        "k" to listOf("カ", "キ", "ク", "ケ", "コ"),
        "g" to listOf("ガ", "ギ", "グ", "ゲ", "ゴ"),
        "s" to listOf("サ", "シ", "ス", "セ", "ソ"),
        "t" to listOf("タ", "ティ", "トゥ", "テ", "ト"),
        "d" to listOf("ダ", "ディ", "ドゥ", "デ", "ド"),
        "n" to listOf("ナ", "ニ", "ヌ", "ネ", "ノ"),
        "j" to listOf("ハ", "ヒ", "フ", "ヘ", "ホ"),
        "b" to listOf("バ", "ビ", "ブ", "ベ", "ボ"),
        "p" to listOf("パ", "ピ", "プ", "ペ", "ポ"),
        "m" to listOf("マ", "ミ", "ム", "メ", "モ"),
        "y" to listOf("ヤ", "イ", "ユ", "イェ", "ヨ"),
        "r" to listOf("ラ", "リ", "ル", "レ", "ロ"),
        "l" to listOf("ラ", "リ", "ル", "レ", "ロ"),
        "f" to listOf("ファ", "フィ", "フ", "フェ", "フォ"),
        "ch" to listOf("チャ", "チ", "チュ", "チェ", "チョ"),
        "ny" to listOf("ニャ", "ニ", "ニュ", "ニェ", "ニョ")
    )
    private val kanaCoda = mapOf(
        "n" to "ン", "m" to "ン", "s" to "ス", "k" to "ク", "t" to "ト", "d" to "ド", "r" to "ル", "l" to "ル",
        "b" to "ブ", "p" to "プ", "g" to "グ", "j" to "フ", "f" to "フ", "y" to "イ", "ch" to "チ", "ny" to "ン"
    )

    private fun wordToKana(word: String): String {
        val ph = phonemes(word)
        val sb = StringBuilder()
        var i = 0
        while (i < ph.size) {
            val p = ph[i]
            if (isVowel(p)) {
                sb.append(kana.getValue("")["aiueo".indexOf(p)])
                i++
            } else {
                val next = ph.getOrNull(i + 1)
                if (next != null && isVowel(next) && kana.containsKey(p)) {
                    sb.append(kana.getValue(p)["aiueo".indexOf(next)])
                    i += 2
                } else {
                    sb.append(kanaCoda[p] ?: "")
                    i++
                }
            }
        }
        return sb.toString()
    }

    fun toKatakana(text: String): String =
        Regex("[\\p{L}]+").replace(text) { wordToKana(it.value) }
            .replace(",", "、").replace(".", "。").replace("?", "？").replace("!", "！")
            .replace("¿", "").replace("¡", "")

    // ---------- Ruso (cirílico) ----------
    private val cyr = mapOf(
        "a" to "а", "e" to "э", "i" to "и", "o" to "о", "u" to "у",
        "b" to "б", "d" to "д", "f" to "ф", "g" to "г", "j" to "х", "k" to "к", "l" to "л", "m" to "м",
        "n" to "н", "p" to "п", "r" to "р", "s" to "с", "t" to "т", "ch" to "ч", "ny" to "нь", "y" to "й"
    )
    private val yVowel = mapOf("a" to "я", "e" to "е", "i" to "и", "o" to "ё", "u" to "ю")

    private fun wordToCyr(word: String): String {
        val ph = phonemes(word)
        val sb = StringBuilder()
        var i = 0
        while (i < ph.size) {
            val p = ph[i]
            val next = ph.getOrNull(i + 1)
            when {
                p == "y" && next != null && isVowel(next) -> { sb.append(yVowel.getValue(next)); i += 2 }
                p == "ny" && next != null && isVowel(next) -> { sb.append("н").append(yVowel.getValue(next)); i += 2 }
                // después de consonante, "e" se escribe "е"
                p == "e" && i > 0 && !isVowel(ph[i - 1]) -> { sb.append("е"); i++ }
                else -> { sb.append(cyr[p] ?: ""); i++ }
            }
        }
        return sb.toString()
    }

    fun toCyrillic(text: String): String =
        Regex("[\\p{L}]+").replace(text) { wordToCyr(it.value) }.replace("¿", "").replace("¡", "")
}

// ======================= Voz de Gemini =======================

object GeminiTts {
    class Audio(val pcm: ByteArray, val sampleRate: Int)

    fun synth(apiKey: String, model: String, option: VoiceOption, text: String): Audio {
        val prompt = "Lee en voz alta el siguiente texto en español ${option.geminiStyle}. Lee solo el texto, sin agregar nada:\n$text"
        val body = JSONObject()
            .put("contents", JSONArray().put(
                JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            ))
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject().put("voiceConfig",
                    JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", option.geminiVoice))))
            )
        val resp = GeminiClient.post(apiKey, model, body)
        val parts = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?: throw IllegalStateException("Gemini no devolvió audio")
        for (i in 0 until parts.length()) {
            val inline = parts.getJSONObject(i).optJSONObject("inlineData") ?: continue
            val bytes = Base64.decode(inline.optString("data"), Base64.DEFAULT)
            val mime = inline.optString("mimeType")
            return decode(bytes, mime)
        }
        throw IllegalStateException("Gemini no devolvió audio")
    }

    private fun decode(bytes: ByteArray, mime: String): Audio {
        if (bytes.size > 44 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") {
            val rate = le32(bytes, 24)
            var pos = 12
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4, Charsets.US_ASCII)
                val len = le32(bytes, pos + 4)
                if (id == "data") {
                    val end = minOf(bytes.size, pos + 8 + len)
                    return Audio(bytes.copyOfRange(pos + 8, end), rate)
                }
                pos += 8 + len + (len and 1)
            }
            return Audio(bytes.copyOfRange(44, bytes.size), rate)
        }
        val rate = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
        return Audio(bytes, rate)
    }

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or
            ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24)
}
