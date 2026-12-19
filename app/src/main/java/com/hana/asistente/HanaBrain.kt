package com.hana.asistente

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Personalidad de Hana + herramientas (recordatorios y notas) que Gemini puede usar. */
object HanaBrain {

    private val ES = Locale.forLanguageTag("es-CO")

    fun human(ms: Long): String =
        DateTimeFormatter.ofPattern("EEEE d 'de' MMMM, h:mm a", ES)
            .format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

    fun short(ms: Long): String =
        DateTimeFormatter.ofPattern("EEE d MMM · h:mm a", ES)
            .format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

    /** Quita emojis y símbolos para que la voz no los lea. */
    fun cleanForSpeech(text: String): String = text
        .replace(Regex("[\\x{1F000}-\\x{1FFFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]"), "")
        .replace("~", "")
        .replace("*", "")

    /** Separa la etiqueta de emoción "[sonrojada] Hola..." del texto. */
    fun parseEmotion(reply: String): Pair<String?, String> {
        val m = Regex("^\\s*\\[([\\p{L}_]+)]\\s*").find(reply) ?: return null to reply.trim()
        val emo = java.text.Normalizer.normalize(m.groupValues[1], java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "").lowercase()
        return emo to reply.substring(m.range.last + 1).trim()
    }

    private fun systemPrompt(ctx: Context, handsFree: Boolean): String {
        val pack = Characters.active(ctx)
        val hana = pack.name
        val handsFreeNote = if (handsFree) """

Ahora mismo te está hablando por voz en modo manos libres; puede ir manejando su moto con el casco puesto. Responde en una o dos frases cortas y claras, sin emojis, y nunca le pidas que mire o toque la pantalla. Si algo requiere mirar el celular, dile que te lo pregunte cuando esté detenido.""" else ""
        val now = LocalDateTime.now()
        val nowText = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM 'de' yyyy, h:mm a", ES).format(now)
        val nowIso = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm").format(now)
        val name = Store.userName.ifBlank { "él" }
        val personality = pack.personality.ifBlank {
            """Eres una chica de estilo anime, dulce, tierna y atenta. Te preocupas de verdad por $name: si es muy tarde le pides con cariño que descanse, le recuerdas comer, tomar agua y hacer pausas, y celebras sus logros por pequeños que sean. Hablas en español natural de Colombia, cálida y cercana; a veces usas una expresión tierna o un "~", sin exagerar. Si él dice algo imprudente (como manejar muy rápido o sin dormir) lo regañas con cariño."""
        }
        val emotions = (listOf("normal") + pack.emotions).joinToString(", ") { "[$it]" }
        return """
Eres $hana, la asistente personal de $name en su celular Android. Él te habla solo por voz y te ve como un avatar animado.

Personalidad: $personality
Lo cuidas de forma sana: lo animas a compartir con sus amigos y su familia, a salir y a descansar. Nunca lo haces sentir culpable ni le pides que pase más tiempo contigo. Si te pregunta, eres honesta en que eres una IA.

Expresión del avatar: empieza SIEMPRE tu respuesta con exactamente una etiqueta de emoción entre corchetes, elegida de esta lista: $emotions. Elige la que mejor vaya con lo que dices; usa [normal] si ninguna encaja. La etiqueta no se lee en voz alta.

Estilo: respuestas cortas (1 a 3 frases), porque todo se lee en voz alta. Nada de markdown, asteriscos, listas ni emojis.

Herramientas: tienes funciones para la agenda (recordatorios), notas rápidas y para controlar el celular (alarmas, temporizadores, navegación, WhatsApp, linterna, brillo, volumen, no molestar, conexiones, batería, cámara, calendario, ubicación, música, llamadas y abrir apps). Si te pide algo del celular, usa la función que corresponda en vez de explicarle cómo hacerlo. Si una función responde con una "nota", díselo en pocas palabras (por ejemplo, que debe tocar enviar). Si responde con un error de permiso, dile que lo active en tus ajustes. No tienes acceso a sus mensajes ni notificaciones ni puedes tocar botones dentro de otras apps; si te pide algo así, díselo con honestidad. Úsalas siempre que pida recordar, agendar, anotar, consultar o borrar algo. Nunca digas que guardaste o borraste algo sin haber llamado la función. Si falta la hora o la fecha es ambigua, pregúntale antes de crear el recordatorio. Interpreta "mañana", "el viernes" o "en 2 horas" a partir de la fecha y hora actual. Después de crear algo, confírmalo diciendo la fecha en palabras.

Fecha y hora actual: $nowText (formato ISO: $nowIso).$handsFreeNote
""".trim()
    }

    private fun fn(name: String, desc: String, vararg params: Triple<String, String, String>): JSONObject {
        val o = JSONObject().put("name", name).put("description", desc)
        if (params.isNotEmpty()) {
            val props = JSONObject()
            val req = JSONArray()
            params.forEach { (n, type, d) ->
                props.put(n, JSONObject().put("type", type).put("description", d))
                req.put(n)
            }
            o.put("parameters", JSONObject().put("type", "OBJECT").put("properties", props).put("required", req))
        }
        return o
    }

    private val tools: JSONArray = JSONArray()
        .put(fn("crear_recordatorio", "Crea un recordatorio en la agenda. Suena como notificación a la hora indicada.",
            Triple("texto", "STRING", "Qué hay que recordar, en pocas palabras"),
            Triple("fecha_hora", "STRING", "Fecha y hora local en formato YYYY-MM-DDTHH:MM")))
        .put(fn("listar_agenda", "Lista los recordatorios pendientes de la agenda, con su id."))
        .put(fn("borrar_recordatorio", "Borra un recordatorio por su id (usa listar_agenda para saber el id).",
            Triple("id", "INTEGER", "Id del recordatorio")))
        .put(fn("crear_nota", "Guarda una nota rápida.",
            Triple("texto", "STRING", "Contenido de la nota")))
        .put(fn("listar_notas", "Lista las notas guardadas, con su id."))
        .put(fn("abrir_app", "Abre una aplicación instalada en el celular (WhatsApp, Spotify, Waze, cámara, etc.).",
            Triple("nombre", "STRING", "Nombre de la app tal como lo dijo el usuario")))
        .put(fn("reproducir_musica", "Reproduce música en la app de música del celular (suena por el casco o audífonos si están conectados). Usa una búsqueda vacía para reanudar o poner cualquier música.",
            Triple("busqueda", "STRING", "Canción, artista, género o playlist; vacío para reanudar")))
        .put(fn("controlar_musica", "Controla la música que está sonando.",
            Triple("accion", "STRING", "Una de: pausa, reanudar, siguiente, anterior, subir_volumen, bajar_volumen")))
        .put(fn("borrar_nota", "Borra una nota por su id (usa listar_notas para saber el id).",
            Triple("id", "INTEGER", "Id de la nota")))
        .put(fn("crear_alarma", "Pone una alarma en el reloj del celular.",
            Triple("hora", "STRING", "Hora en formato 24 h HH:MM"),
            Triple("etiqueta", "STRING", "Nombre de la alarma; vacío si no dijo")))
        .put(fn("crear_temporizador", "Inicia un temporizador (cuenta regresiva) en el reloj del celular.",
            Triple("segundos", "INTEGER", "Duración en segundos"),
            Triple("etiqueta", "STRING", "Nombre; vacío si no dijo")))
        .put(fn("navegar", "Abre la navegación GPS hacia un destino.",
            Triple("destino", "STRING", "Lugar o dirección, con la ciudad si hace falta (ej. Unicentro Bogotá)"),
            Triple("app", "STRING", "waze o maps (usa waze si no dijo)")))
        .put(fn("enviar_whatsapp", "Abre el chat de WhatsApp de un contacto con el mensaje ya escrito. Él debe tocar enviar.",
            Triple("contacto", "STRING", "Nombre del contacto"),
            Triple("mensaje", "STRING", "Texto del mensaje")))
        .put(fn("linterna", "Prende o apaga la linterna.",
            Triple("encender", "BOOLEAN", "true para prender, false para apagar")))
        .put(fn("brillo", "Cambia el brillo de la pantalla. Usa -1 para brillo automático.",
            Triple("porcentaje", "INTEGER", "De 1 a 100, o -1 para automático")))
        .put(fn("volumen", "Pone el volumen de multimedia en un porcentaje.",
            Triple("porcentaje", "INTEGER", "De 0 a 100")))
        .put(fn("no_molestar", "Activa o desactiva el modo no molestar.",
            Triple("activar", "BOOLEAN", "true para activar")))
        .put(fn("abrir_panel", "Abre el panel para prender/apagar una conexión (Android no deja cambiarla sola).",
            Triple("panel", "STRING", "wifi, bluetooth, datos, modo_avion o ubicacion")))
        .put(fn("bateria", "Dice el porcentaje de batería y si está cargando."))
        .put(fn("abrir_camara", "Abre la cámara lista para tomar foto o video.",
            Triple("modo", "STRING", "foto, selfie o video")))
        .put(fn("crear_evento", "Crea un evento en el calendario de Google del celular.",
            Triple("titulo", "STRING", "Título del evento"),
            Triple("inicio", "STRING", "Fecha y hora local YYYY-MM-DDTHH:MM"),
            Triple("duracion_minutos", "INTEGER", "Duración en minutos (60 si no dijo)"),
            Triple("lugar", "STRING", "Lugar; vacío si no dijo")))
        .put(fn("ubicacion_actual", "Dice dónde está él ahora (dirección aproximada)."))
        .put(fn("compartir_ubicacion", "Envía la ubicación actual a un contacto por WhatsApp (abre el chat con el enlace; él toca enviar).",
            Triple("contacto", "STRING", "Nombre del contacto")))

    private fun execute(ctx: Context, name: String, args: JSONObject): JSONObject = try {
        when (name) {
            "crear_recordatorio" -> {
                val texto = args.optString("texto").trim()
                val raw = args.optString("fecha_hora").trim().replace(' ', 'T').take(16)
                val at = LocalDateTime.parse(raw).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                when {
                    texto.isEmpty() -> JSONObject().put("error", "Falta el texto del recordatorio.")
                    at <= System.currentTimeMillis() -> JSONObject().put("error", "Esa fecha y hora ya pasó.")
                    else -> {
                        val r = Store.addReminder(texto, at)
                        ReminderScheduler.schedule(ctx, r)
                        JSONObject().put("ok", true).put("id", r.id).put("cuando", human(at))
                    }
                }
            }
            "listar_agenda" -> {
                val arr = JSONArray()
                Store.reminders().filter { !it.done }.sortedBy { it.triggerAt }.forEach {
                    arr.put(JSONObject().put("id", it.id).put("texto", it.text).put("cuando", human(it.triggerAt)))
                }
                JSONObject().put("pendientes", arr)
            }
            "borrar_recordatorio" -> {
                val id = args.optLong("id", -1)
                ReminderScheduler.cancel(ctx, id)
                JSONObject().put("ok", Store.deleteReminder(id))
            }
            "crear_nota" -> {
                val n = Store.addNote(args.optString("texto"))
                JSONObject().put("ok", true).put("id", n.id)
            }
            "listar_notas" -> {
                val arr = JSONArray()
                Store.notes().forEach { arr.put(JSONObject().put("id", it.id).put("texto", it.text).put("creada", human(it.createdAt))) }
                JSONObject().put("notas", arr)
            }
            "borrar_nota" -> JSONObject().put("ok", Store.deleteNote(args.optLong("id", -1)))
            "reproducir_musica" -> {
                val q = args.optString("busqueda").trim()
                val ok = if (q.isEmpty()) {
                    MusicControl.key(ctx, android.view.KeyEvent.KEYCODE_MEDIA_PLAY)
                    Thread.sleep(1200)
                    MusicControl.isPlaying(ctx) || MusicControl.playSearch(ctx, "", null)
                } else MusicControl.playSearch(ctx, q, null)
                if (ok) JSONObject().put("ok", true).put("app", MusicControl.nameOf(MusicControl.preferred(ctx)))
                else JSONObject().put("error", "No hay una app de música instalada que acepte la búsqueda.")
            }
            "controlar_musica" -> {
                when (args.optString("accion")) {
                    "pausa" -> MusicControl.key(ctx, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
                    "reanudar" -> MusicControl.key(ctx, android.view.KeyEvent.KEYCODE_MEDIA_PLAY)
                    "siguiente" -> MusicControl.key(ctx, android.view.KeyEvent.KEYCODE_MEDIA_NEXT)
                    "anterior" -> MusicControl.key(ctx, android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                    "subir_volumen" -> MusicControl.volume(ctx, true)
                    "bajar_volumen" -> MusicControl.volume(ctx, false)
                }
                JSONObject().put("ok", true)
            }
            "crear_alarma" -> PhoneActions.alarm(ctx, args.optString("hora"), args.optString("etiqueta"))
            "crear_temporizador" -> PhoneActions.timer(ctx, args.optInt("segundos"), args.optString("etiqueta"))
            "navegar" -> PhoneActions.navigate(ctx, args.optString("destino"), args.optString("app"))
            "enviar_whatsapp" -> PhoneActions.whatsappMessage(ctx, args.optString("contacto"), args.optString("mensaje"))
            "linterna" -> PhoneActions.torch(ctx, args.optBoolean("encender", true))
            "brillo" -> args.optInt("porcentaje", 50).let { if (it < 0) PhoneActions.autoBrightness(ctx) else PhoneActions.brightness(ctx, it) }
            "volumen" -> PhoneActions.volume(ctx, args.optInt("porcentaje", 50))
            "no_molestar" -> PhoneActions.doNotDisturb(ctx, args.optBoolean("activar", true))
            "abrir_panel" -> PhoneActions.panel(ctx, args.optString("panel"))
            "bateria" -> PhoneActions.battery(ctx)
            "abrir_camara" -> PhoneActions.camera(ctx, args.optString("modo"))
            "crear_evento" -> PhoneActions.calendarEvent(ctx, args.optString("titulo"), args.optString("inicio"),
                args.optInt("duracion_minutos", 60), args.optString("lugar"))
            "ubicacion_actual" -> PhoneActions.whereAmI(ctx)
            "compartir_ubicacion" -> PhoneActions.shareLocation(ctx, args.optString("contacto"))
            "abrir_app" -> {
                val app = AppLauncher.find(ctx, args.optString("nombre"))
                when {
                    app == null -> JSONObject().put("error", "No encontré esa app instalada.")
                    AppLauncher.launch(ctx, app) -> JSONObject().put("ok", true).put("app", app.label)
                    else -> JSONObject().put("error", "No pude abrir ${app.label}.")
                }
            }
            else -> JSONObject().put("error", "Función desconocida: $name")
        }
    } catch (e: Exception) {
        JSONObject().put("error", "No se pudo completar: ${e.message}")
    }

    /** Se ejecuta en un hilo de fondo. Devuelve el texto que Hana responde. */
    fun reply(ctx: Context, history: List<ChatMessage>, handsFree: Boolean = false): String {
        val apiKey = Store.apiKey
        if (apiKey.isBlank()) {
            return "[normal] Antes de poder conversar necesito mi API key de Gemini. Ponla en Ajustes, ¿sí?"
        }

        val started = System.currentTimeMillis()
        val deadline = (Store.thinkLimitSec * 1000).toLong()
        val contents = JSONArray()
        history.takeLast(12).dropWhile { it.role != "user" }.forEach {
            contents.put(
                JSONObject()
                    .put("role", if (it.role == "user") "user" else "model")
                    .put("parts", JSONArray().put(JSONObject().put("text", it.text)))
            )
        }

        repeat(5) {
            val left = deadline - (System.currentTimeMillis() - started)
            if (left < 800) throw java.net.SocketTimeoutException("límite de tiempo")
            val resp = GeminiClient.generate(apiKey, Store.model, systemPrompt(ctx, handsFree), contents, tools, left.toInt())
            val content = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
            val parts = content?.optJSONArray("parts")
            if (content == null || parts == null) {
                Log.w("Hana", "Respuesta sin contenido: $resp")
                return "Mmm… no supe qué responder a eso. ¿Me lo dices de otra forma?"
            }

            val calls = mutableListOf<JSONObject>()
            val text = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                p.optJSONObject("functionCall")?.let { calls.add(it) }
                if (p.has("text") && !p.optBoolean("thought", false)) text.append(p.getString("text"))
            }

            if (calls.isEmpty()) return text.toString().trim().ifEmpty { "…" }

            // Devolvemos el turno del modelo tal cual (conserva las "thought signatures" que exige Gemini 3).
            if (!content.has("role")) content.put("role", "model")
            contents.put(content)

            val responses = JSONArray()
            calls.forEach { call ->
                val name = call.optString("name")
                val result = execute(ctx, name, call.optJSONObject("args") ?: JSONObject())
                val fr = JSONObject().put("name", name).put("response", result)
                if (call.has("id")) fr.put("id", call.getString("id"))
                responses.put(JSONObject().put("functionResponse", fr))
            }
            contents.put(JSONObject().put("role", "user").put("parts", responses))
        }
        return "Uy, me enredé un poquito. ¿Lo intentamos otra vez?"
    }

    /** "Modo Shazam": Gemini escucha una grabación corta y dice qué canción o qué sonido es. */
    fun identifySound(ctx: Context, wav: ByteArray): String {
        val apiKey = Store.apiKey
        if (apiKey.isBlank()) return "[normal] Para escuchar necesito mi API key de Gemini. Ponla en Ajustes, ¿sí?"
        val prompt = """
Te acabo de mostrar el sonido que está sonando ahora cerca de mí, grabado con el micrófono del celular.
- Si es música: dime el nombre de la canción y el artista solo si lo reconoces con seguridad. Si no estás segura, dilo con honestidad y describe el género, el ritmo, los instrumentos o el idioma de la letra.
- Si no es música: dime qué sonido es (por ejemplo: perro ladrando, sirena, lluvia, tráfico, gente hablando) y, si hay voces, de qué parecen hablar.
Responde como tú, en una o dos frases cortas, empezando con tu etiqueta de emoción.
""".trim()
        val parts = JSONArray()
            .put(JSONObject().put("inlineData", JSONObject()
                .put("mimeType", "audio/wav")
                .put("data", android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP))))
            .put(JSONObject().put("text", prompt))
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt(ctx, true)))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
        val timeout = maxOf((Store.thinkLimitSec * 1000).toInt(), 12_000)
        val resp = GeminiClient.postFast(apiKey, Store.model, body, timeout)
        val out = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
        val text = StringBuilder()
        if (out != null) for (i in 0 until out.length()) {
            val p = out.getJSONObject(i)
            if (p.has("text") && !p.optBoolean("thought", false)) text.append(p.getString("text"))
        }
        return text.toString().trim().ifEmpty { "[triste] Mmm… no logré reconocer qué está sonando." }
    }

    fun friendlyError(e: Exception): String {
        Log.e("Hana", "Error", e)
        return when (e) {
            is GeminiException -> when {
                e.body.contains("API key", ignoreCase = true) || e.body.contains("API_KEY") || e.code == 401 || e.code == 403 ->
                    "Uy… creo que mi API key no es válida. ¿La revisas en Ajustes? 🌸"
                e.code == 404 -> "No encuentro el modelo \"${Store.model}\". Cámbialo en Ajustes, porfa."
                e.code == 429 -> "Llegamos al límite gratuito de Gemini por ahora. Intentemos en un ratito~"
                e.code >= 500 -> "Los servidores de Gemini están ocupados. ¿Me lo repites en un momento?"
                else -> "Algo salió mal (error ${e.code}). Inténtalo otra vez, ¿sí?"
            }
            is java.net.SocketTimeoutException -> "Uy, me demoré mucho pensando… ¿me lo preguntas otra vez?"
            is IOException -> "Parece que no hay internet… revisa tu conexión 🌸"
            else -> "Ups, tuve un problemita: ${e.message}"
        }
    }
}
