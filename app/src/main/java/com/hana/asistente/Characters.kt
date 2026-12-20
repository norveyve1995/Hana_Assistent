package com.hana.asistente

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.text.Normalizer
import java.util.zip.ZipInputStream

/**
 * Un personaje = un conjunto de imágenes de expresiones + (opcional) personaje.json.
 * Las imágenes se reconocen por palabras en el nombre del archivo, por ejemplo:
 *   01_hana_dulce_sonrisa.png  -> base        02_hana_parpadeando.png -> parpadeo
 *   03_hana_abriendo_boca.png  -> hablando    04_hana_sonrojada.png   -> sonrojada
 */
data class CharacterPack(
    val id: String,
    val name: String,
    val builtIn: Boolean,
    val wakePhrases: List<String>,      // frases para el detector offline (minúsculas, sin tildes)
    val wakeDisplay: List<String>,      // cómo se muestran al usuario
    val personality: String,            // vacío = personalidad por defecto
    val pitch: Float,
    val images: Map<String, String>,    // expresión -> ruta ("asset:..." o archivo)
    val greetings: List<String> = listOf("Dime..."),
    val animation: String? = null,      // zonas de cola/orejas (JSON "animacion" de personaje.json)
    val layers: Map<String, String> = emptyMap(), // expresión -> recorte del personaje sin fondo (para mover solo el pelo)
    val fill: String? = null,           // el fondo "detrás" del personaje
    val bubbleCrop: List<Float>? = null, // recorte para la burbuja flotante [x, y, ancho, alto] en píxeles originales
    val sourceWidth: Int = 0            // ancho original de las imágenes (para escalar el recorte)
) {
    /** Frases offline para dormirla ("ana duerme", "ana a dormir"...). */
    val sleepPhrases: List<String>
        get() {
            val bare = wakePhrases.minByOrNull { it.length } ?: "ana"
            return listOf("$bare duerme", "$bare a dormir", "$bare vete a dormir", "$bare descansa", "oye $bare duerme")
        }

    /** Frases offline para bloquear la pantalla ("ana bloqueo", "bloquea la pantalla"...). */
    val lockPhrases: List<String>
        get() {
            val bare = wakePhrases.minByOrNull { it.length } ?: "ana"
            return listOf("$bare bloqueo", "$bare bloquea la pantalla", "oye $bare bloquea la pantalla", "bloquea la pantalla")
        }

    /** Emociones que el modelo puede usar (todas menos las de animación). */
    val emotions: List<String>
        get() = images.keys.filter { it != Expr.BLINK && it != Expr.TALK && it != Expr.BASE }
}

object Expr {
    const val BASE = "base"
    const val BLINK = "parpadeo"
    const val TALK = "hablando"
    const val THINK = "pensando"
}

object Characters {

    // El orden importa: se prueban primero las palabras más específicas.
    private val keywords: List<Pair<String, List<String>>> = listOf(
        Expr.BLINK to listOf("parpade", "blink", "ojos_cerrados"),
        Expr.TALK to listOf("abriendo_boca", "hablando", "boca_abierta", "talk"),
        Expr.THINK to listOf("pensando", "think"),
        "sonrojada" to listOf("sonroj", "blush"),
        "enojada" to listOf("enoj", "brava", "angry"),
        "reganando" to listOf("reganando", "regan", "scold"),
        "avergonzada" to listOf("avergonz", "embarr"),
        "sorprendida" to listOf("sorprend", "surpris"),
        "triste" to listOf("triste", "sad", "llorando"),
        "feliz" to listOf("feliz", "alegre", "happy", "riendo"),
        "dormida" to listOf("dormida", "sleep"),
        Expr.BASE to listOf("dulce", "sonrisa", "base", "neutral", "normal", "smile")
    )

    private fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase()

    private fun isImage(name: String): Boolean {
        val l = name.lowercase()
        return l.endsWith(".png") || l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".webp")
    }

    private fun classify(fileName: String): String? {
        val n = norm(fileName.substringBeforeLast('.'))
        for ((key, words) in keywords) if (words.any { n.contains(it) }) return key
        return null
    }

    private fun nameFromFiles(files: List<String>): String {
        val first = files.sorted().firstOrNull() ?: return "Personaje"
        val token = first.substringBeforeLast('.').split('_', '-', ' ')
            .firstOrNull { it.isNotBlank() && it.any { c -> c.isLetter() } } ?: "Personaje"
        return token.replaceFirstChar { it.uppercase() }
    }

    private fun defaultWake(name: String): List<String> {
        var p = norm(name).trim()
        if (p.startsWith("h")) p = p.drop(1) // la "h" es muda en español: Hana se oye "Ana"
        return listOf("oye $p", "$p san", "hola $p", p)
    }

    private fun build(id: String, builtIn: Boolean, files: List<String>, pathOf: (String) -> String, json: JSONObject?): CharacterPack {
        val images = LinkedHashMap<String, String>()
        val layers = HashMap<String, String>()
        val all = files.filter { isImage(it) }
        fun isLayer(f: String) = f.substringBeforeLast('.').endsWith("_capa")
        fun isFill(f: String) = f.substringBeforeLast('.').let { it == "relleno" || it == "fondo_relleno" }
        val sorted = all.filter { !isLayer(it) && !isFill(it) }.sorted()
        for (f in sorted) {
            val key = classify(f) ?: continue
            if (!images.containsKey(key)) {
                images[key] = pathOf(f)
                all.firstOrNull { isLayer(it) && it.substringBeforeLast('.') == f.substringBeforeLast('.') + "_capa" }
                    ?.let { layers[key] = pathOf(it) }
            }
        }
        val fill = all.firstOrNull { isFill(it) }?.let(pathOf)
        if (!images.containsKey(Expr.BASE) && sorted.isNotEmpty()) images[Expr.BASE] = pathOf(sorted.first())

        val name = json?.optString("nombre")?.takeIf { it.isNotBlank() } ?: nameFromFiles(sorted)
        val vosk = json?.optJSONArray("palabras_vosk")?.toList()?.map { norm(it) }?.takeIf { it.isNotEmpty() }
            ?: defaultWake(name)
        val display = json?.optJSONArray("palabras_activacion")?.toList()?.takeIf { it.isNotEmpty() }
            ?: listOf("Oye $name", "$name-san", name)
        return CharacterPack(
            id = id,
            name = name,
            builtIn = builtIn,
            wakePhrases = vosk,
            wakeDisplay = display,
            personality = json?.optString("personalidad").orEmpty(),
            pitch = (json?.optDouble("tono_voz", 1.3) ?: 1.3).toFloat(),
            images = images,
            layers = if (fill != null) layers else emptyMap(),
            fill = fill,
            animation = json?.optJSONObject("animacion")?.toString(),
            bubbleCrop = json?.optJSONObject("flotante")?.optJSONArray("recorte")?.let { a -> (0 until a.length()).map { a.optDouble(it).toFloat() } },
            sourceWidth = json?.optJSONObject("flotante")?.optInt("ancho", 0)?.takeIf { it > 0 }
                ?: json?.optJSONObject("animacion")?.optInt("ancho", 0) ?: 0,
            greetings = json?.optJSONArray("saludos")?.toList()?.takeIf { it.isNotEmpty() }
                ?: listOf("Dime...", "¿Sí? Dime...", "Dime, te escucho...")
        )
    }

    private fun JSONArray.toList(): List<String> = (0 until length()).map { optString(it) }.filter { it.isNotBlank() }

    // ---------- Listado ----------
    fun all(ctx: Context): List<CharacterPack> {
        val out = mutableListOf<CharacterPack>()
        val am = ctx.assets
        for (id in am.list("characters").orEmpty().sorted()) {
            val files = am.list("characters/$id").orEmpty().toList()
            val json = try { JSONObject(am.open("characters/$id/personaje.json").bufferedReader().readText()) } catch (e: Exception) { null }
            out.add(build(id, true, files, { "asset:characters/$id/$it" }, json))
        }
        val dir = File(ctx.filesDir, "characters")
        dir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { d ->
            val files = d.list().orEmpty().toList()
            val jf = File(d, "personaje.json")
            val json = try { if (jf.exists()) JSONObject(jf.readText()) else null } catch (e: Exception) { null }
            val pack = build(d.name, false, files, { File(d, it).absolutePath }, json)
            if (pack.images.isNotEmpty()) {
                out.removeAll { it.id == pack.id }
                out.add(pack)
            }
        }
        return out
    }

    fun active(ctx: Context): CharacterPack {
        val list = all(ctx)
        return list.firstOrNull { it.id == Store.characterId } ?: list.first()
    }

    // ---------- Imágenes ----------
    fun loadBitmap(ctx: Context, path: String, maxHeight: Int = 1400): Bitmap? = try {
        fun open(): InputStream =
            if (path.startsWith("asset:")) ctx.assets.open(path.removePrefix("asset:")) else File(path).inputStream()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outHeight / (sample * 2) >= maxHeight) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        open().use { BitmapFactory.decodeStream(it, null, opts) }
    } catch (e: Exception) {
        null
    }

    // ---------- Importar / borrar ----------
    fun importZip(ctx: Context, uri: Uri): CharacterPack {
        val tmp = File(ctx.cacheDir, "import_${System.currentTimeMillis()}")
        tmp.mkdirs()
        try {
            val input = ctx.contentResolver.openInputStream(uri) ?: error("No pude abrir el archivo")
            input.use { ins ->
                ZipInputStream(BufferedInputStream(ins)).use { zip ->
                    var e = zip.nextEntry
                    while (e != null) {
                        val base = File(e.name).name // ignora carpetas internas (evita rutas peligrosas)
                        if (!e.isDirectory && !base.startsWith(".") && !e.name.contains("__MACOSX") &&
                            (isImage(base) || base.equals("personaje.json", ignoreCase = true))
                        ) {
                            File(tmp, if (isImage(base)) base else "personaje.json").outputStream().use { zip.copyTo(it) }
                        }
                        zip.closeEntry()
                        e = zip.nextEntry
                    }
                }
            }
            val files = tmp.list().orEmpty().toList()
            require(files.any { isImage(it) }) { "El zip no tiene imágenes (.png, .jpg o .webp)" }
            val jf = File(tmp, "personaje.json")
            val json = try { if (jf.exists()) JSONObject(jf.readText()) else null } catch (e: Exception) { null }
            val preview = build("tmp", false, files, { it }, json)
            val id = norm(preview.name).replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "personaje" } + "_propio"
            val dest = File(ctx.filesDir, "characters/$id")
            dest.deleteRecursively()
            dest.parentFile?.mkdirs()
            if (!tmp.renameTo(dest)) {
                tmp.copyRecursively(dest, overwrite = true)
            }
            return all(ctx).first { it.id == id }
        } finally {
            tmp.deleteRecursively()
        }
    }

    fun delete(ctx: Context, id: String) {
        File(ctx.filesDir, "characters/$id").deleteRecursively()
        if (Store.characterId == id) Store.characterId = "hana"
    }
}
