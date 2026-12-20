package com.hana.asistente

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.random.Random

private val Rosa = Color(0xFFD94F8A)
private val RosaClaro = Color(0xFFFFE0EC)
private val Fondo = Color(0xFFFFF7FA)
private val Gris = Color(0xFF8A7F85)
private val Tinta = Color(0xFF3E2430)

@Composable
fun HanaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Rosa,
            onPrimary = Color.White,
            primaryContainer = RosaClaro,
            onPrimaryContainer = Color(0xFF3E0021),
            background = Fondo,
            surface = Fondo
        ),
        content = content
    )
}

@Composable
fun HanaApp(a: MainActivity) {
    var screen by remember { mutableStateOf("avatar") }
    BackHandler(enabled = screen != "avatar") {
        screen = if (screen == "ajustes") "avatar" else "ajustes"
    }
    when (screen) {
        "avatar" -> AvatarScreen(a) { screen = "ajustes" }
        "agenda" -> SubScreen("Agenda", { screen = "ajustes" }) { AgendaList(a) }
        "notas" -> SubScreen("Notas", { screen = "ajustes" }) { NotesList(a) }
        else -> SubScreen("Ajustes", { screen = "avatar" }) {
            SettingsScreen(a, openAgenda = { screen = "agenda" }, openNotes = { screen = "notas" })
        }
    }
}

// ======================= Avatar =======================

private class LoadedPack(
    val images: Map<String, android.graphics.Bitmap>,
    val background: Color,
    val mesh: AvatarMesh?,
    val layers: Map<String, android.graphics.Bitmap> = emptyMap(),
    val fill: android.graphics.Bitmap? = null
)

@Composable
fun AvatarScreen(a: MainActivity, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val version = HanaLive.characterVersion
    val pack = remember(version) { Characters.active(ctx) }
    val loaded by produceState<LoadedPack?>(null, pack.id, version) {
        value = withContext(Dispatchers.IO) {
            var bg = Fondo
            val map = LinkedHashMap<String, android.graphics.Bitmap>()
            for ((key, path) in pack.images) {
                val bmp = Characters.loadBitmap(ctx, path) ?: continue
                if (key == Expr.BASE) bg = Color(bmp.getPixel(4, 4))
                map[key] = bmp
            }
            val layers = HashMap<String, android.graphics.Bitmap>()
            for ((key, path) in pack.layers) Characters.loadBitmap(ctx, path)?.let { layers[key] = it }
            val fill = pack.fill?.let { Characters.loadBitmap(ctx, it) }
            val first = map[Expr.BASE] ?: map.values.firstOrNull()
            val mesh = first?.let { runCatching { AvatarMesh(pack.animation, it.width, it.height) }.getOrNull() }
            LoadedPack(map, bg, mesh, layers, fill)
        }
    }

    var blink by remember { mutableStateOf(false) }
    var mouthOpen by remember { mutableStateOf(false) }
    val talking = HanaLive.talking

    LaunchedEffect(pack.id) {
        while (true) {
            delay(Random.nextLong(2500, 6000))
            if (!HanaLive.talking) {
                blink = true
                delay(140)
                blink = false
            }
        }
    }
    LaunchedEffect(talking) {
        mouthOpen = false
        while (talking) {
            delay(Random.nextLong(110, 230))
            mouthOpen = !mouthOpen
        }
    }

    val images = loaded?.images.orEmpty()
    val expr = HanaLive.expression
    // La boca y el parpadeo se animan sobre la expresión base (las imágenes coinciden entre sí).
    val baseLike = expr == Expr.BASE || !images.containsKey(expr)
    val key = when {
        talking && mouthOpen && baseLike && images.containsKey(Expr.TALK) -> Expr.TALK
        blink && baseLike && !talking && images.containsKey(Expr.BLINK) -> Expr.BLINK
        images.containsKey(expr) -> expr
        else -> Expr.BASE
    }
    val img = images[key] ?: images[Expr.BASE] ?: images.values.firstOrNull()

    Box(
        Modifier
            .fillMaxSize()
            .background(loaded?.background ?: Fondo)
    ) {
        if (img != null) {
            AnimatedAvatar(
                bitmap = img,
                mesh = loaded?.mesh,
                layer = loaded?.layers?.get(key),
                fill = loaded?.fill,
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(top = 8.dp, bottom = 72.dp)
                    .clickable { a.onAvatarTap() }
            )
        }

        // Engranaje de ajustes (oculto con el celular bloqueado, para proteger tus ajustes)
        var locked by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            val km = ctx.getSystemService(android.app.KeyguardManager::class.java)
            while (true) {
                locked = km?.isKeyguardLocked == true
                delay(1000)
            }
        }
        if (!locked) Box(
            Modifier
                .align(Alignment.TopEnd)
                .safeDrawingPadding()
                .padding(12.dp)
                .size(44.dp)
                .background(Color.White.copy(alpha = 0.6f), CircleShape)
                .clickable { onSettings() },
            contentAlignment = Alignment.Center
        ) { Text("⚙", fontSize = 22.sp, color = Tinta) }

        // Subtítulo y estado
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .safeDrawingPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val caption = HanaLive.caption
            if (Store.showCaption && caption.isNotBlank() && (HanaLive.mode == Mode.SPEAKING || talking)) {
                Surface(color = Color.White.copy(alpha = 0.85f), shape = RoundedCornerShape(14.dp)) {
                    Text(
                        caption, color = Tinta, fontSize = 15.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 340.dp).padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
            val wake = pack.wakeDisplay.firstOrNull() ?: "Oye ${pack.name}"
            val status = when (HanaLive.mode) {
                Mode.OFF -> if (HanaLive.info.startsWith("Ahorro")) HanaLive.info else "Dormida · tócala para despertarla"
                Mode.LOADING -> "Despertando…"
                Mode.WAITING -> "Di \"$wake\""
                Mode.LISTENING -> "Te escucho…"
                Mode.THINKING -> "Pensando…"
                Mode.SPEAKING -> ""
                Mode.ENROLL -> HanaLive.info.ifBlank { "Registrando tu voz…" }
            }
            val extra = if (HanaLive.mode == Mode.WAITING) HanaLive.info else ""
            if (status.isNotEmpty()) {
                Surface(color = Color.White.copy(alpha = 0.7f), shape = RoundedCornerShape(50)) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        val dot = when (HanaLive.mode) {
                            Mode.LISTENING -> Color(0xFF2E9E5B)
                            Mode.THINKING, Mode.LOADING -> Color(0xFFE0A33A)
                            Mode.OFF -> Gris
                            else -> Rosa
                        }
                        Box(Modifier.size(8.dp).background(dot, CircleShape))
                        Spacer(Modifier.width(8.dp))
                        Text(status, color = Tinta, fontSize = 13.sp)
                    }
                }
            }
            if (extra.isNotBlank()) {
                Text(extra, color = Gris, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

// ======================= Pantallas secundarias =======================

@Composable
fun SubScreen(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(Fondo).safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().background(Rosa).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) { Text("←", color = Color.White, fontSize = 22.sp) }
            Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(text, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Rosa, modifier = Modifier.padding(top = 20.dp, bottom = 6.dp))
}

@Composable
fun Hint(text: String) {
    Text(text, color = Gris, fontSize = 13.sp, modifier = Modifier.padding(vertical = 4.dp))
}

@Composable
fun SwitchRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), color = if (enabled) Color.Unspecified else Gris)
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
fun ItemRow(title: String, subtitle: String, faded: Boolean, onDelete: () -> Unit) {
    Surface(
        color = if (faded) Color(0xFFF3EEF0) else Color.White,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
    ) {
        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = if (faded) Gris else Color(0xFF2B1A22))
                Text(subtitle, fontSize = 12.sp, color = Gris)
            }
            TextButton(onClick = onDelete) { Text("✕", color = Gris) }
        }
    }
}

@Composable
fun AgendaList(a: MainActivity) {
    val tick = a.tick
    val all = remember(tick) { Store.reminders().sortedBy { it.triggerAt } }
    val pending = all.filter { !it.done }
    val past = all.filter { it.done }.takeLast(10).reversed()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
        if (pending.isEmpty()) item { Hint("No tienes nada pendiente. Dile a Nova: \"recuérdame pagar el SOAT el viernes a las 9\".") }
        items(pending) { r -> ItemRow(r.text, HanaBrain.short(r.triggerAt), faded = false) { a.deleteReminder(r.id) } }
        if (past.isNotEmpty()) {
            item { SectionTitle("Ya pasaron") }
            items(past) { r -> ItemRow(r.text, HanaBrain.short(r.triggerAt), faded = true) { a.deleteReminder(r.id) } }
        }
    }
}

@Composable
fun NotesList(a: MainActivity) {
    val tick = a.tick
    val notes = remember(tick) { Store.notes().reversed() }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
        if (notes.isEmpty()) item { Hint("Aún no hay notas. Dile a Nova: \"anota que tengo que comprar aceite para la moto\".") }
        items(notes) { n -> ItemRow(n.text, HanaBrain.short(n.createdAt), faded = false) { a.deleteNote(n.id) } }
    }
}

// ======================= Ajustes =======================

@Composable
fun SettingsScreen(a: MainActivity, openAgenda: () -> Unit, openNotes: () -> Unit) {
    val ctx = LocalContext.current
    val tick = a.tick
    val charVersion = HanaLive.characterVersion
    val voiceVersion = HanaLive.voiceVersion
    val packs = remember(tick, charVersion) { Characters.all(ctx) }
    val activeId = remember(tick, charVersion) { Characters.active(ctx).id }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        // ---------- Personaje ----------
        SectionTitle("Personaje")
        packs.forEach { p ->
            Surface(
                color = if (p.id == activeId) RosaClaro else Color.White,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable { a.selectCharacter(p.id) }
            ) {
                Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = p.id == activeId, onClick = { a.selectCharacter(p.id) })
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontWeight = FontWeight.Bold, color = Tinta)
                        Text(
                            "${p.images.size} expresiones · se activa con: ${p.wakeDisplay.joinToString(", ")}",
                            fontSize = 12.sp, color = Gris
                        )
                    }
                    if (!p.builtIn) TextButton(onClick = { a.deleteCharacter(p.id) }) { Text("Borrar", color = Gris) }
                }
            }
        }
        OutlinedButton(onClick = { a.pickCharacterZip() }, modifier = Modifier.padding(top = 6.dp)) { Text("Agregar personaje (.zip)") }
        Hint("El zip lleva las imágenes de las expresiones. Nova reconoce cada una por el nombre del archivo: sonrisa/dulce (base), parpadeando, abriendo_boca, sonrojada, enojada, reganando, avergonzada, sorprendida, pensando, triste, feliz. Las de parpadear y hablar deben tener la misma pose que la base.")

        // ---------- Voz ----------
        val activePack = remember(tick, charVersion) { Characters.active(ctx) }
        SectionTitle("Voz de ${activePack.name}")
        var selectedVoice by remember(activePack.id) { mutableStateOf(Store.voiceFor(activePack.id)) }
        var pitch by remember(activePack.id) { mutableFloatStateOf(Store.pitchFor(activePack.id, activePack.pitch)) }
        var rate by remember(activePack.id) { mutableFloatStateOf(Store.rateFor(activePack.id)) }
        Voices.all.groupBy { it.group }.forEach { (group, options) ->
            Text(group, fontSize = 13.sp, color = Gris, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
            options.forEach { v ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { selectedVoice = v.id; Store.setVoiceFor(activePack.id, v.id) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = selectedVoice == v.id, onClick = { selectedVoice = v.id; Store.setVoiceFor(activePack.id, v.id) })
                    Text(v.label, modifier = Modifier.weight(1f), color = Tinta, fontSize = 14.sp)
                    TextButton(onClick = { a.previewVoice(v.id) }) { Text("Escuchar") }
                }
            }
        }
        // Voces más naturales del motor de Google
        LaunchedEffect(Unit) { a.loadNaturalVoices() }
        val natural = a.naturalVoices
        var chosenNatural by remember(activePack.id) { mutableStateOf(Store.ttsVoiceFor(activePack.id)) }
        Text("Voz del celular más natural", fontSize = 13.sp, color = Gris, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
        Hint("Se usa con las voces Latina y Española. Las de \"muy alta calidad\" suenan bastante menos robóticas.")
        Row(Modifier.fillMaxWidth().clickable { chosenNatural = ""; Store.setTtsVoiceFor(activePack.id, "") }, verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = chosenNatural.isEmpty(), onClick = { chosenNatural = ""; Store.setTtsVoiceFor(activePack.id, "") })
            Text("Automática (la mejor disponible)", modifier = Modifier.weight(1f), color = Tinta, fontSize = 14.sp)
        }
        natural.take(12).forEachIndexed { i, v ->
            Row(Modifier.fillMaxWidth().clickable { chosenNatural = v.name; Store.setTtsVoiceFor(activePack.id, v.name) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = chosenNatural == v.name, onClick = { chosenNatural = v.name; Store.setTtsVoiceFor(activePack.id, v.name) })
                Text(NaturalVoices.label(v, i + 1), modifier = Modifier.weight(1f), color = Tinta, fontSize = 13.sp)
                TextButton(onClick = { chosenNatural = v.name; a.previewNaturalVoice(activePack.id, v.name) }) { Text("Escuchar") }
            }
        }
        if (natural.isEmpty()) Hint("No encontré voces en español instaladas. Toca \"Instalar voces del celular\" y descarga Español (Estados Unidos) en alta calidad.")
        Text("Tono: %.2f".format(pitch), color = Tinta, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
        Slider(value = pitch, onValueChange = { pitch = it }, onValueChangeFinished = { Store.setPitchFor(activePack.id, pitch) }, valueRange = 0.6f..2.0f)
        Text("Velocidad: %.2f".format(rate), color = Tinta, fontSize = 14.sp)
        Slider(value = rate, onValueChange = { rate = it }, onValueChangeFinished = { Store.setRateFor(activePack.id, rate) }, valueRange = 0.6f..1.6f)
        Hint("Tono y velocidad aplican a las voces del celular. Para la japonesa y la rusa (y otras que falten), instala ese idioma en el motor de voz de Google:")
        OutlinedButton(onClick = { a.openTtsSettings() }) { Text("Instalar voces del celular") }
        var ttsModel by remember { mutableStateOf(Store.ttsModel) }
        OutlinedTextField(
            value = ttsModel, onValueChange = { ttsModel = it; Store.ttsModel = it },
            label = { Text("Modelo de voz de Gemini") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
        )
        Hint("Las voces de Gemini hacen una llamada extra por cada respuesta (gastan más cuota y tardan un poco más). Si fallan, Nova usa la voz del celular y te avisa abajo en la pantalla.")

        // ---------- Solo mi voz ----------
        SectionTitle("Responder solo a mi voz")
        val hasPrint = remember(voiceVersion, tick) { VoiceId.saved() != null }
        var verify by remember(voiceVersion, tick) { mutableStateOf(Store.verifyVoice) }
        var threshold by remember { mutableFloatStateOf(Store.voiceThreshold) }
        val lastScore = remember(voiceVersion, tick) { Store.lastVoiceScore }
        Hint(
            if (hasPrint) "Tu voz está registrada." else
                "Registra tu voz para que Nova solo te responda a ti (y no gaste la cuota de Gemini con otras personas)."
        )
        Button(onClick = { a.enrollVoice() }) { Text(if (hasPrint) "Volver a registrar mi voz" else "Registrar mi voz") }
        SwitchRow("Responder solo a mi voz", verify && hasPrint, enabled = hasPrint) {
            verify = it; Store.verifyVoice = it
        }
        Text("Exigencia: %.2f".format(threshold), color = Tinta, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
        Slider(
            value = threshold,
            onValueChange = { threshold = it },
            onValueChangeFinished = { Store.voiceThreshold = threshold },
            valueRange = 0.20f..0.90f
        )
        Hint(
            (if (lastScore >= 0f) "Última vez que la llamaste: parecido %.2f. ".format(lastScore) else "") +
                "Si no te responde a ti, baja la exigencia; si responde a otras personas, súbela."
        )
        if (hasPrint) TextButton(onClick = { VoiceId.clear(); HanaLive.voiceVersion++ }) { Text("Borrar mi voz registrada", color = Gris) }

        // ---------- Escucha ----------
        SectionTitle("Escucha")
        val wakeOn = remember(tick) { Store.wakeWord }
        var helmet by remember { mutableStateOf(Store.helmetMicForWake) }
        var follow by remember { mutableStateOf(Store.continuous) }
        var caption by remember { mutableStateOf(Store.showCaption) }
        SwitchRow("Nova despierta (escucha su nombre)", wakeOn) { a.setWakeWord(it) }
        SwitchRow("Seguir conversando sin repetir su nombre", follow) { follow = it; Store.continuous = it }
        var window by remember { mutableFloatStateOf(Store.listenWindowSec) }
        Text("Tiempo que te sigue escuchando: %.0f s".format(window), color = Tinta, fontSize = 14.sp)
        Slider(value = window, onValueChange = { window = it }, onValueChangeFinished = { Store.listenWindowSec = window }, valueRange = 5f..30f)
        Hint("Después de \"Dime…\" o de cada respuesta, Nova espera este tiempo a que hables. Di \"gracias\" o \"eso es todo\" para terminar la conversación.")
        SwitchRow("Usar el micrófono del casco mientras espera su nombre", helmet) { helmet = it; a.setHelmetMic(it) }
        Hint("Con el micrófono del casco activo todo el tiempo, la música por el intercomunicador se oye como llamada. Apagado, Nova usa el micrófono del casco solo mientras te escucha.")
        SwitchRow("Mostrar subtítulos", caption) { caption = it; Store.showCaption = it }
        Hint("Botón del casco (Q58 Max): toca dos veces el botón de asistente. Si el celular pregunta con qué app, elige Nova → Siempre.")
        OutlinedButton(onClick = { a.openAssistantSettings() }) { Text("Abrir ajustes de asistente") }

        // ---------- Funciones del celular ----------
        SectionTitle("Funciones del celular")
        Hint("Pídele: \"pon una alarma a las 6\", \"temporizador de 10 minutos\", \"llévame a Unicentro en Waze\", \"escríbele a mamá que ya voy\", \"prende la linterna\", \"brillo al 30\", \"activa no molestar\", \"abre el wifi\", \"¿cuánta batería tengo?\", \"toma una selfie\", \"agenda reunión mañana a las 3\", \"¿dónde estoy?\", \"comparte mi ubicación con Juan\".")
        val locOk = remember(tick) { PhoneActions.hasLocation(ctx) }
        val calOk = remember(tick) { PhoneActions.hasCalendar(ctx) }
        val dndOk = remember(tick) { PhoneActions.dndGranted(ctx) }
        PermRow("Ubicación", locOk) { a.requestPhonePermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)) }
        PermRow("Calendario", calOk) { a.requestPhonePermissions(arrayOf(android.Manifest.permission.READ_CALENDAR, android.Manifest.permission.WRITE_CALENDAR)) }
        PermRow("No molestar", dndOk) { a.openDndSettings() }
        PermRow("Brillo (modificar ajustes del sistema)", remember(tick) { a.canTurnScreenOff() }) { a.openWriteSettings() }
        PermRow("Contactos (WhatsApp y llamadas)", remember(tick) { a.hasCallPermissions() }) { a.requestCallPermissions() }
        Hint("Los mensajes de WhatsApp quedan escritos en el chat y tú tocas enviar: WhatsApp no deja que otra app los envíe sola.")

        // ---------- Modo moto ----------
        SectionTitle("Modo moto 🏍️")
        Hint("Di \"Nova, modo moto\" o \"modo moto a la oficina\" (también \"vámonos para la casa\"). Abre la app de tu moto, luego Waze y tu música. \"Casa\" y \"trabajo\" usan tus favoritos de Waze. Al llegar di \"Nova, llegué\" y pausa la música.")
        val allApps = remember(tick) { AppLauncher.apps(ctx).sortedBy { it.norm } }
        val bike = remember(tick) { MotoMode.bikeApp(ctx) }
        var motoBike by remember { mutableStateOf(Store.motoBikeApp) }
        var motoWaze by remember { mutableStateOf(Store.motoWaze) }
        var motoMusic by remember { mutableStateOf(Store.motoMusic) }
        SwitchRow("Abrir la app de la moto (${bike?.label ?: "no encontrada"})", motoBike) { motoBike = it; Store.motoBikeApp = it }
        var pickBike by remember { mutableStateOf(false) }
        TextButton(onClick = { pickBike = !pickBike }) { Text(if (pickBike) "Cerrar lista" else "Elegir otra app de la moto") }
        if (pickBike) allApps.forEach { app ->
            Row(Modifier.fillMaxWidth().clickable { Store.motoAppPkg = app.pkg; pickBike = false; a.tick++ }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = bike?.pkg == app.pkg, onClick = { Store.motoAppPkg = app.pkg; pickBike = false; a.tick++ })
                Text(app.label, color = Tinta, fontSize = 14.sp)
            }
        }
        SwitchRow("Abrir Waze", motoWaze) { motoWaze = it; Store.motoWaze = it }
        SwitchRow("Poner música", motoMusic) { motoMusic = it; Store.motoMusic = it }

        // ---------- Música ----------
        SectionTitle("Música")
        val musicApps = remember(tick) { MusicControl.installed(ctx) }
        var musicApp by remember { mutableStateOf(Store.musicApp) }
        Hint("Di \"reproduce música\", \"pon Karol G en Spotify\", \"pausa\", \"siguiente\", \"anterior\", \"sube el volumen\". Suena por el casco si está conectado.")
        if (musicApps.isEmpty()) {
            Hint("No encontré apps de música instaladas (Spotify, YouTube Music, Deezer…).")
        } else {
            Text("App de música:", color = Tinta, fontSize = 14.sp)
            musicApps.forEachIndexed { i, (pkg, label) ->
                val selected = musicApp == pkg || (musicApp.isEmpty() && i == 0)
                Row(Modifier.fillMaxWidth().clickable { musicApp = pkg; Store.musicApp = pkg }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = selected, onClick = { musicApp = pkg; Store.musicApp = pkg })
                    Text(label, color = Tinta)
                }
            }
        }
        var pickMusic by remember { mutableStateOf(false) }
        TextButton(onClick = { pickMusic = !pickMusic }) { Text(if (pickMusic) "Cerrar lista" else "Elegir otra app de música") }
        if (pickMusic) remember(tick) { AppLauncher.apps(ctx).sortedBy { it.norm } }.forEach { app ->
            Row(Modifier.fillMaxWidth().clickable { musicApp = app.pkg; Store.musicApp = app.pkg; pickMusic = false; a.tick++ }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = musicApp == app.pkg, onClick = { musicApp = app.pkg; Store.musicApp = app.pkg; pickMusic = false; a.tick++ })
                Text(app.label, color = Tinta, fontSize = 14.sp)
            }
        }
        Hint("Con DailyTube y apps parecidas, \"reproduce música\" reanuda lo último; pedir una canción específica abre su buscador (si la app no lo permite, solo la abre).")

        // ---------- Tono de voz ----------
        SectionTitle("Tono de tu voz")
        var detectTone by remember { mutableStateOf(Store.detectTone) }
        SwitchRow("Reconocer si hablo fuerte, suave o en susurro", detectTone) { detectTone = it; Store.detectTone = it }
        val lastTone = remember(voiceVersion, tick) { Store.lastTone }
        Hint(
            (if (lastTone.isNotEmpty()) "La última vez te escuchó: $lastTone. " else "") +
                "Si le susurras, te responde bajito; si le hablas fuerte, te pregunta si estás bien. Las primeras frases las usa para aprender tu voz normal. Con mucho viento o ruido en la moto puede confundirse."
        )
        TextButton(onClick = { Store.toneSamples = 0; Store.lastTone = ""; a.tick++ }) { Text("Volver a aprender mi voz normal", color = Gris) }

        // ---------- Ahorro de batería ----------
        SectionTitle("Ahorro de batería 🔋")
        var offListen by remember { mutableStateOf(Store.screenOffListen) }
        var lowSaver by remember { mutableStateOf(Store.lowBatterySaver) }
        Text("Con la pantalla apagada, escuchar su nombre:", color = Tinta, fontSize = 14.sp)
        listOf(
            "siempre" to "Siempre",
            "auriculares" to "Solo con el casco o audífonos conectados (recomendado)",
            "nunca" to "Nunca (solo con la pantalla prendida)"
        ).forEach { (k, label) ->
            Row(Modifier.fillMaxWidth().clickable { offListen = k; Store.screenOffListen = k; a.restartListening() }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = offListen == k, onClick = { offListen = k; Store.screenOffListen = k; a.restartListening() })
                Text(label, color = Tinta, fontSize = 14.sp)
            }
        }
        SwitchRow("Con batería baja (15 % o menos), escuchar con pantalla apagada solo si hay casco o audífonos", lowSaver) {
            lowSaver = it; Store.lowBatterySaver = it
        }
        Hint("Escuchar su nombre todo el tiempo es lo que más batería gasta. La animación ya se pausa sola cuando no la estás viendo.")

        // ---------- Llamadas ----------
        SectionTitle("Llamadas por voz")
        val callsOk = remember(tick) { a.hasCallPermissions() }
        var confirmCalls by remember { mutableStateOf(Store.confirmCalls) }
        Hint("Di \"llama a mamá\", \"llama a Juan por WhatsApp\" o \"hazle una videollamada a Laura\".")
        if (callsOk) Text("✓ Permisos listos", color = Color(0xFF2E9E5B), fontWeight = FontWeight.Bold)
        else OutlinedButton(onClick = { a.requestCallPermissions() }) { Text("Permitir contactos y llamadas") }
        SwitchRow("Preguntar \"¿Llamo a…?\" antes de llamar", confirmCalls) { confirmCalls = it; Store.confirmCalls = it }
        Hint("Si lo apagas, Nova llama de una cuando el nombre es claro; si hay dudas, igual te pregunta.")

        // ---------- Hana flotante ----------
        SectionTitle("Nova flotante")
        var bubbleOn by remember(tick) { mutableStateOf(Store.bubble && a.canDrawOverlays()) }
        var bubbleSize by remember { mutableFloatStateOf(Store.bubbleSizeDp) }
        SwitchRow("Mostrar a ${activePack.name} flotando sobre otras apps", bubbleOn) { bubbleOn = it; a.setBubble(it) }
        Text("Tamaño: %.0f".format(bubbleSize), color = Tinta, fontSize = 14.sp)
        Slider(
            value = bubbleSize, onValueChange = { bubbleSize = it },
            onValueChangeFinished = { Store.bubbleSizeDp = bubbleSize; if (Store.bubble) a.restartListening() },
            valueRange = 80f..200f
        )
        Hint("Tócala para hablarle (si está hablando, la interrumpes), arrástrala para moverla y mantenla presionada para abrir la app completa. El borde cambia de color: verde escuchando, amarillo pensando, rosado hablando.")

        // ---------- Al llamarla ----------
        SectionTitle("Cuando la llamas")
        var popUp by remember { mutableStateOf(Store.popUpOnWake) }
        var onLock by remember { mutableStateOf(Store.showOnLock) }
        SwitchRow("Abrir la app y decir \"Dime...\"", popUp) { popUp = it; Store.popUpOnWake = it }
        SwitchRow("Aparecer también con el celular bloqueado", onLock) { onLock = it; Store.showOnLock = it; a.applyLockScreenMode() }
        Hint("Si llevas el celular en el bolsillo, apaga la segunda opción para que la pantalla no se encienda sola.")
        val overlayOk = remember(tick) { a.canDrawOverlays() }
        val fullOk = remember(tick) { a.canFullScreen() }
        Hint("Para que Android deje aparecer a Nova estando en otra app, dale estos permisos:")
        OutlinedButton(onClick = { a.openOverlaySettings() }) { Text((if (overlayOk) "✓ " else "") + "Mostrar sobre otras apps") }
        OutlinedButton(onClick = { a.openXiaomiPermissions() }) { Text("Permisos de Xiaomi") }
        Hint("En \"Permisos de Xiaomi\" activa \"Mostrar ventanas emergentes mientras se ejecuta en segundo plano\" y \"Mostrar en pantalla de bloqueo\".")
        if (!fullOk) OutlinedButton(onClick = { a.openFullScreenSettings() }) { Text("Permitir notificaciones de pantalla completa") }

        // ---------- Bloquear pantalla ----------
        SectionTitle("Bloquear pantalla por voz")
        val lockOk = remember(tick) { a.isLockVoiceOn() }
        Hint("Di \"Nova, bloqueo\" o \"Bloquea la pantalla\". Funciona sin internet y no gasta cuota.")
        var lockMethod by remember { mutableStateOf(Store.lockMethod) }
        val writeOk = remember(tick) { a.canTurnScreenOff() }
        Row(Modifier.fillMaxWidth().clickable { lockMethod = "pantalla"; Store.lockMethod = "pantalla" }, verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = lockMethod == "pantalla", onClick = { lockMethod = "pantalla"; Store.lockMethod = "pantalla" })
            Column(Modifier.weight(1f)) {
                Text("Apagar la pantalla (recomendado)", color = Tinta)
                Text("La huella sigue funcionando. Se oscurece al instante y se apaga en unos segundos.", fontSize = 12.sp, color = Gris)
            }
        }
        Row(Modifier.fillMaxWidth().clickable { lockMethod = "admin"; Store.lockMethod = "admin" }, verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = lockMethod == "admin", onClick = { lockMethod = "admin"; Store.lockMethod = "admin" })
            Column(Modifier.weight(1f)) {
                Text("Bloqueo inmediato", color = Tinta)
                Text("Android pedirá el PIN en vez de la huella al desbloquear.", fontSize = 12.sp, color = Gris)
            }
        }
        if (lockMethod == "pantalla") {
            if (writeOk) Text("✓ Permiso listo", color = Color(0xFF2E9E5B), fontWeight = FontWeight.Bold)
            else {
                OutlinedButton(onClick = { a.openWriteSettings() }) { Text("Dar permiso \"Modificar ajustes del sistema\"") }
                Hint("Se usa solo para bajar un instante el tiempo de espera de la pantalla y devolverlo apenas se apaga.")
            }
            if (lockOk) {
                Hint("Ya no necesitas el permiso de administrador. Quítalo (también lo necesitarías quitar para desinstalar Nova):")
                TextButton(onClick = { a.disableLockPermission() }) { Text("Quitar permiso de administrador", color = Gris) }
            }
        } else {
            if (lockOk) {
                Text("✓ Activado", color = Color(0xFF2E9E5B), fontWeight = FontWeight.Bold)
                TextButton(onClick = { a.disableLockPermission() }) { Text("Quitar permiso de administrador", color = Gris) }
            } else {
                OutlinedButton(onClick = { a.enableLockPermission() }) { Text("Activar bloqueo inmediato") }
            }
        }

        // ---------- Cerebro ----------
        SectionTitle("Cerebro (Gemini)")
        var limit by remember { mutableFloatStateOf(Store.thinkLimitSec) }
        Text("Tiempo máximo para pensar: %.0f s".format(limit), color = Tinta, fontSize = 14.sp)
        Slider(value = limit, onValueChange = { limit = it }, onValueChangeFinished = { Store.thinkLimitSec = limit }, valueRange = 5f..10f, steps = 4)
        Hint("Si se pasa del tiempo, Nova te avisa en vez de quedarse pensando. Para respuestas aún más rápidas, usa el modelo \"gemini-flash-lite-latest\".")
        var key by remember { mutableStateOf(Store.apiKey) }
        var model by remember { mutableStateOf(Store.model) }
        var name by remember { mutableStateOf(Store.userName) }
        OutlinedTextField(
            value = key, onValueChange = { key = it }, label = { Text("API key de Gemini") },
            visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text("Modelo") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("¿Cómo te llama?") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        Button(onClick = {
            Store.apiKey = key; Store.model = model; Store.userName = name
            model = Store.model
            android.widget.Toast.makeText(a, "Guardado 🌸", android.widget.Toast.LENGTH_SHORT).show()
        }) { Text("Guardar") }

        // ---------- Agenda y notas ----------
        SectionTitle("Agenda y notas")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = openAgenda) { Text("Ver agenda") }
            OutlinedButton(onClick = openNotes) { Text("Ver notas") }
        }
        val canExact = remember(tick) { ReminderScheduler.canExact(a) }
        if (!canExact) {
            Hint("Para que los recordatorios suenen a la hora exacta, permite las alarmas exactas.")
            OutlinedButton(onClick = { a.openExactAlarmSettings() }) { Text("Permitir alarmas exactas") }
        }
        Hint("En Xiaomi: en los ajustes de la app activa \"Inicio automático\" y pon Ahorro de batería en \"Sin restricciones\".")
        OutlinedButton(onClick = { a.openAppSettings() }) { Text("Abrir ajustes de la app") }
        TextButton(onClick = { a.clearHistory() }) { Text("Borrar historial de conversación", color = Gris) }
        val lastErr = remember(tick) { CrashLog.last(ctx) }
        if (lastErr.isNotEmpty()) {
            SectionTitle("Último error")
            Text(lastErr.lines().take(4).joinToString("\n"), color = Gris, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { a.copyLastError() }) { Text("Copiar error") }
                TextButton(onClick = { CrashLog.clear(ctx); a.tick++ }) { Text("Borrar", color = Gris) }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}


/** Dibuja al personaje con la malla animada (cola, orejas, respiración). */
@Composable
fun AnimatedAvatar(
    bitmap: android.graphics.Bitmap,
    mesh: AvatarMesh?,
    modifier: Modifier,
    layer: android.graphics.Bitmap? = null,
    fill: android.graphics.Bitmap? = null
) {
    var time by remember { mutableFloatStateOf(0f) }
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(mesh, lifecycle) {
        if (mesh == null) return@LaunchedEffect
        val start = System.nanoTime()
        // Solo anima mientras la app está en pantalla, a ~30 fps (ahorra batería).
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                withFrameNanos { time = (System.nanoTime() - start) / 1_000_000_000f }
                kotlinx.coroutines.delay(28)
            }
        }
    }
    val paint = remember { android.graphics.Paint().apply { isFilterBitmap = true; isAntiAlias = true } }
    androidx.compose.foundation.Canvas(modifier) {
        val t = time
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        val scale = minOf(size.width / bw, size.height / bh)
        val ox = (size.width - bw * scale) / 2f
        val oy = (size.height - bh * scale) / 2f
        drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            nc.save()
            nc.translate(ox, oy)
            nc.scale(scale, scale)
            if (mesh != null && layer != null && fill != null) {
                // Fondo quieto + relleno detrás del personaje + personaje (sin fondo) animado.
                nc.drawBitmap(bitmap, 0f, 0f, paint)
                nc.drawBitmap(fill, null, android.graphics.RectF(0f, 0f, bw, bh), paint)
                nc.save()
                nc.scale(bw / layer.width, bh / layer.height)
                nc.drawBitmapMesh(layer, mesh.meshW, mesh.meshH, mesh.update(t).let { v ->
                    // la malla está en coordenadas de la imagen principal: la pasamos al tamaño del recorte
                    if (layer.width == bitmap.width) v else v.copyOf().also { c -> val k = layer.width / bw; for (i in c.indices) c[i] *= k }
                }, 0, null, 0, paint)
                nc.restore()
            } else if (mesh != null && mesh.verts.isNotEmpty()) {
                val v = mesh.update(t)
                nc.drawBitmapMesh(bitmap, mesh.meshW, mesh.meshH, v, 0, null, 0, paint)
            } else {
                nc.drawBitmap(bitmap, 0f, 0f, paint)
            }
            nc.restore()
        }
    }
}


@Composable
fun PermRow(label: String, ok: Boolean, onGrant: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), color = Tinta, fontSize = 14.sp)
        if (ok) Text("✓", color = Color(0xFF2E9E5B), fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 12.dp))
        else TextButton(onClick = onGrant) { Text("Permitir") }
    }
}
