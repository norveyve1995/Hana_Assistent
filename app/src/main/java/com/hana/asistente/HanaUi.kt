package com.hana.asistente

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Rosa = Color(0xFFD94F8A)
private val RosaClaro = Color(0xFFFFE0EC)
private val Fondo = Color(0xFFFFF7FA)
private val Gris = Color(0xFF8A7F85)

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
    var tab by remember { mutableStateOf(0) }
    val tabs = listOf("💬 Chat", "📅 Agenda", "📝 Notas", "⚙️ Ajustes")

    Column(
        Modifier
            .fillMaxSize()
            .background(Fondo)
            .safeDrawingPadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Rosa)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Hana 🌸", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            if (a.busy) Text("pensando…", color = Color.White, fontSize = 13.sp)
        }

        Row(Modifier.fillMaxWidth().background(RosaClaro)) {
            tabs.forEachIndexed { i, label ->
                TextButton(onClick = { tab = i }, modifier = Modifier.weight(1f)) {
                    Text(
                        label,
                        fontSize = 12.sp,
                        maxLines = 1,
                        fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal,
                        color = if (tab == i) Rosa else Gris
                    )
                }
            }
        }

        when (tab) {
            0 -> ChatScreen(a, Modifier.weight(1f))
            1 -> AgendaScreen(a, Modifier.weight(1f))
            2 -> NotesScreen(a, Modifier.weight(1f))
            else -> SettingsScreen(a, Modifier.weight(1f))
        }
    }
}

// ---------------- Chat ----------------
@Composable
fun ChatScreen(a: MainActivity, modifier: Modifier) {
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val count = a.messages.size + if (a.busy) 1 else 0

    LaunchedEffect(count) {
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    Column(modifier.fillMaxWidth()) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            state = listState,
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(a.messages) { m -> Bubble(m) }
            if (a.busy) item { Bubble(ChatMessage("hana", "…")) }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Escríbele a Hana…") },
                maxLines = 4
            )
            Spacer(Modifier.width(6.dp))
            Button(
                onClick = { a.sendTyped(input); input = "" },
                enabled = !a.busy && input.isNotBlank(),
                contentPadding = PaddingValues(horizontal = 14.dp)
            ) { Text("➤") }
            Spacer(Modifier.width(6.dp))
            Button(
                onClick = { a.listen() },
                enabled = !a.busy,
                contentPadding = PaddingValues(horizontal = 14.dp)
            ) { Text("🎤") }
        }
    }
}

@Composable
fun Bubble(m: ChatMessage) {
    val mine = m.role == "user"
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            color = if (mine) Rosa else RosaClaro,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.widthIn(max = 300.dp)
        ) {
            Text(
                m.text,
                color = if (mine) Color.White else Color(0xFF3E0021),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }
}

// ---------------- Agenda ----------------
@Composable
fun AgendaScreen(a: MainActivity, modifier: Modifier) {
    val tick = a.tick
    val all = remember(tick) { Store.reminders().sortedBy { it.triggerAt } }
    val pending = all.filter { !it.done }
    val past = all.filter { it.done }.takeLast(10).reversed()

    LazyColumn(modifier.fillMaxWidth().padding(horizontal = 12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
        item { SectionTitle("Próximos") }
        if (pending.isEmpty()) item {
            Text("No tienes nada pendiente. Dile a Hana, por ejemplo: \"recuérdame pagar el SOAT el viernes a las 9 am\".", color = Gris)
        }
        items(pending) { r -> ItemRow(r.text, HanaBrain.short(r.triggerAt), faded = false) { a.deleteReminder(r.id) } }
        if (past.isNotEmpty()) {
            item { Spacer(Modifier.height(16.dp)); SectionTitle("Ya pasaron") }
            items(past) { r -> ItemRow(r.text, HanaBrain.short(r.triggerAt), faded = true) { a.deleteReminder(r.id) } }
        }
    }
}

// ---------------- Notas ----------------
@Composable
fun NotesScreen(a: MainActivity, modifier: Modifier) {
    val tick = a.tick
    val notes = remember(tick) { Store.notes().reversed() }
    var input by remember { mutableStateOf("") }

    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input, onValueChange = { input = it },
                modifier = Modifier.weight(1f), placeholder = { Text("Nota rápida…") }, maxLines = 3
            )
            Spacer(Modifier.width(6.dp))
            Button(onClick = { a.addNote(input); input = "" }, enabled = input.isNotBlank()) { Text("Guardar") }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            if (notes.isEmpty()) item { Text("Aún no hay notas. También puedes decirle a Hana: \"anota que...\"", color = Gris) }
            items(notes) { n -> ItemRow(n.text, HanaBrain.short(n.createdAt), faded = false) { a.deleteNote(n.id) } }
        }
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(text, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Rosa, modifier = Modifier.padding(bottom = 6.dp))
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

// ---------------- Ajustes ----------------
@Composable
fun SettingsScreen(a: MainActivity, modifier: Modifier) {
    var key by remember { mutableStateOf(Store.apiKey) }
    var model by remember { mutableStateOf(Store.model) }
    var name by remember { mutableStateOf(Store.userName) }
    var voice by remember { mutableStateOf(Store.voiceEnabled) }
    var continuous by remember { mutableStateOf(Store.continuous) }
    val tick = a.tick
    val canExact = remember(tick) { ReminderScheduler.canExact(a) }

    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        SectionTitle("Cerebro (Gemini)")
        OutlinedTextField(
            value = key, onValueChange = { key = it }, label = { Text("API key de Gemini") },
            visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = model, onValueChange = { model = it }, label = { Text("Modelo") },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = name, onValueChange = { name = it }, label = { Text("¿Cómo te llama Hana?") },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        Button(onClick = {
            Store.apiKey = key; Store.model = model; Store.userName = name
            model = Store.model
            android.widget.Toast.makeText(a, "Guardado 🌸", android.widget.Toast.LENGTH_SHORT).show()
        }) { Text("Guardar") }

        Spacer(Modifier.height(20.dp))
        SectionTitle("Voz")
        SwitchRow("Hana habla en voz alta", voice) { voice = it; Store.voiceEnabled = it }
        SwitchRow("Conversación continua (vuelve a escuchar después de responder)", continuous) {
            continuous = it; Store.continuous = it
        }
        OutlinedButton(onClick = { a.speak("¡Hola! Así suena mi voz. ¿Te gusta?", "test") }) { Text("Probar voz") }

        Spacer(Modifier.height(20.dp))
        SectionTitle("Manos libres (moto) 🏍️")
        val wakeOn = remember(tick) { Store.wakeWord }
        var helmet by remember { mutableStateOf(Store.helmetMicForWake) }
        SwitchRow("Escuchar \"Oye Hana\" todo el tiempo", wakeOn) { a.setWakeWord(it) }
        SwitchRow("Usar el micrófono del casco para \"Oye Hana\"", helmet) {
            helmet = it; a.setHelmetMic(it)
        }
        Text(
            "Con el micrófono del casco activo todo el tiempo, la música por el intercomunicador se oye como una llamada. Si te molesta, déjalo apagado y usa el botón del casco: Hana usará el micrófono del casco solo cuando te esté escuchando.",
            color = Gris, fontSize = 13.sp
        )
        OutlinedButton(onClick = { a.listenHandsFree() }) { Text("Probar: que Hana me escuche ahora") }
        Text(
            "Botón del casco: mantén presionado el botón de asistente de tu intercomunicador. Si el celular pregunta qué app usar, elige Hana y \"Siempre\". También puedes elegir a Hana como asistente digital del celular:",
            color = Gris, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)
        )
        OutlinedButton(onClick = { a.openAssistantSettings() }) { Text("Abrir ajustes de asistente") }

        Spacer(Modifier.height(20.dp))
        SectionTitle("Recordatorios")
        if (!canExact) {
            Text("Para que los recordatorios suenen a la hora exacta, permite las alarmas exactas.", color = Gris)
            OutlinedButton(onClick = { a.openExactAlarmSettings() }) { Text("Permitir alarmas exactas") }
        } else {
            Text("Alarmas exactas: activadas ✓", color = Gris)
        }
        Text(
            "En Xiaomi: abre los ajustes de la app y activa \"Inicio automático\", pon Ahorro de batería en \"Sin restricciones\" y permite notificaciones flotantes y en pantalla de bloqueo.",
            color = Gris, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)
        )
        OutlinedButton(onClick = { a.openAppSettings() }) { Text("Abrir ajustes de la app") }

        Spacer(Modifier.height(20.dp))
        SectionTitle("Conversación")
        OutlinedButton(onClick = { a.clearChat() }) { Text("Borrar conversación") }
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
