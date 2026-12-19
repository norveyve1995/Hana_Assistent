package com.hana.asistente

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Funciones del celular que Nova puede usar por voz (sin permisos de accesibilidad). */
object PhoneActions {

    private fun ok(vararg kv: Pair<String, Any>) = JSONObject().put("ok", true).apply { kv.forEach { put(it.first, it.second) } }
    private fun err(msg: String) = JSONObject().put("error", msg)

    private fun has(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    private fun start(ctx: Context, i: Intent): Boolean = try {
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        false
    }

    private fun locked(ctx: Context) = ctx.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    // ---------- Alarmas y temporizadores ----------
    fun alarm(ctx: Context, time: String, label: String): JSONObject {
        val m = Regex("(\\d{1,2}):(\\d{2})").find(time) ?: return err("Hora inválida, usa HH:MM")
        val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h)
            .putExtra(AlarmClock.EXTRA_MINUTES, min)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotBlank()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return if (start(ctx, i)) ok("hora" to "%d:%02d".format(h, min)) else err("No encontré la app de reloj")
    }

    fun timer(ctx: Context, seconds: Int, label: String): JSONObject {
        if (seconds <= 0) return err("Duración inválida")
        val i = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotBlank()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return if (start(ctx, i)) ok("segundos" to seconds) else err("No encontré la app de reloj")
    }

    // ---------- Navegación ----------
    fun navigate(ctx: Context, destination: String, app: String): JSONObject {
        val q = Uri.encode(destination)
        val wantWaze = app.contains("waze", true)
        val waze = Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?q=$q&navigate=yes")).setPackage("com.waze")
        val maps = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$q")).setPackage("com.google.android.apps.maps")
        val order = if (wantWaze) listOf(waze to "Waze", maps to "Google Maps") else listOf(maps to "Google Maps", waze to "Waze")
        for ((i, name) in order) if (start(ctx, i)) return ok("app" to name)
        return if (start(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")))) ok("app" to "mapas") else err("No hay app de mapas")
    }

    // ---------- WhatsApp ----------
    private fun waDigits(number: String): String {
        var d = number.filter { it.isDigit() }
        if (d.length == 10 && d.startsWith("3")) d = "57$d"
        return d
    }

    fun whatsappMessage(ctx: Context, contact: String, message: String): JSONObject {
        if (!Calls.hasContacts(ctx)) return err("Necesito permiso de contactos (en mis ajustes).")
        val m = Calls.find(ctx, contact) ?: return err("No encontré a \"$contact\" en los contactos.")
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=${waDigits(m.contact.number)}&text=${Uri.encode(message)}")
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            if (start(ctx, Intent(Intent.ACTION_VIEW, uri).setPackage(pkg)))
                return ok("contacto" to m.contact.name, "nota" to "El chat quedó abierto con el mensaje escrito; él debe tocar enviar.")
        }
        return err("WhatsApp no está instalado")
    }

    // ---------- Linterna ----------
    fun torch(ctx: Context, on: Boolean): JSONObject = try {
        val cm = ctx.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return err("Este celular no tiene linterna disponible")
        cm.setTorchMode(id, on)
        ok("encendida" to on)
    } catch (e: Exception) {
        err("No pude usar la linterna (¿la cámara está en uso?)")
    }

    // ---------- Brillo, volumen, no molestar ----------
    fun brightness(ctx: Context, percent: Int): JSONObject {
        if (!Settings.System.canWrite(ctx)) return err("Necesito el permiso \"Modificar ajustes del sistema\" (en mis ajustes).")
        return try {
            val cr = ctx.contentResolver
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, (percent.coerceIn(1, 100) * 255 / 100))
            ok("brillo" to percent)
        } catch (e: Exception) { err("No pude cambiar el brillo") }
    }

    fun autoBrightness(ctx: Context): JSONObject {
        if (!Settings.System.canWrite(ctx)) return err("Necesito el permiso \"Modificar ajustes del sistema\".")
        return try {
            Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
            ok()
        } catch (e: Exception) { err("No pude cambiar el brillo") }
    }

    fun volume(ctx: Context, percent: Int): JSONObject {
        val am = ctx.getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, (max * percent.coerceIn(0, 100) + 50) / 100, 0)
        return ok("volumen" to percent)
    }

    fun doNotDisturb(ctx: Context, on: Boolean): JSONObject {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) return err("Necesito el permiso de \"No molestar\" (en mis ajustes).")
        nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        return ok("no_molestar" to on)
    }

    // ---------- Paneles de conexión ----------
    fun panel(ctx: Context, which: String): JSONObject {
        val w = AppLauncher.norm(which)
        val i = when {
            w.contains("wifi") -> if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_WIFI) else Intent(Settings.ACTION_WIFI_SETTINGS)
            w.contains("bluetooth") -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            w.contains("avion") -> Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
            w.contains("ubicacion") || w.contains("gps") -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            else -> if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(Settings.ACTION_WIRELESS_SETTINGS)
        }
        return if (start(ctx, i)) ok("nota" to "Abrí el panel; Android no deja que una app lo cambie sola, él debe tocar el interruptor.")
        else err("No pude abrir ese ajuste")
    }

    // ---------- Batería ----------
    fun battery(ctx: Context): JSONObject {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return ok("porcentaje" to pct, "cargando" to bm.isCharging)
    }

    // ---------- Cámara ----------
    fun camera(ctx: Context, mode: String): JSONObject {
        val m = AppLauncher.norm(mode)
        val i = when {
            m.contains("video") -> Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA)
            locked(ctx) -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE)
            else -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        }
        if (m.contains("selfie") || m.contains("frontal")) {
            i.putExtra("android.intent.extras.CAMERA_FACING", 1)
            i.putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
            i.putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
        }
        return if (start(ctx, i)) ok("nota" to "La cámara quedó abierta lista para disparar.") else err("No pude abrir la cámara")
    }

    // ---------- Calendario ----------
    fun hasCalendar(ctx: Context) = has(ctx, Manifest.permission.WRITE_CALENDAR) && has(ctx, Manifest.permission.READ_CALENDAR)

    @SuppressLint("MissingPermission")
    fun calendarEvent(ctx: Context, title: String, startIso: String, minutes: Int, place: String): JSONObject {
        val startMs = try {
            LocalDateTime.parse(startIso.trim().replace(' ', 'T').take(16)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        } catch (e: Exception) { return err("Fecha inválida, usa YYYY-MM-DDTHH:MM") }
        val end = startMs + minutes.coerceIn(5, 24 * 60) * 60_000L
        if (hasCalendar(ctx)) {
            try {
                val calId = ctx.contentResolver.query(
                    CalendarContract.Calendars.CONTENT_URI,
                    arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.Calendars.IS_PRIMARY),
                    "${CalendarContract.Calendars.VISIBLE} = 1 AND ${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}",
                    null, null
                )?.use { c ->
                    var best: Long? = null; var bestScore = -1
                    while (c.moveToNext()) {
                        val score = (if (c.getString(1) == "com.google") 2 else 0) + (if (c.getInt(2) == 1) 1 else 0)
                        if (score > bestScore) { bestScore = score; best = c.getLong(0) }
                    }
                    best
                }
                if (calId != null) {
                    val v = ContentValues().apply {
                        put(CalendarContract.Events.CALENDAR_ID, calId)
                        put(CalendarContract.Events.TITLE, title)
                        put(CalendarContract.Events.DTSTART, startMs)
                        put(CalendarContract.Events.DTEND, end)
                        put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                        if (place.isNotBlank()) put(CalendarContract.Events.EVENT_LOCATION, place)
                    }
                    ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v)
                    return ok("cuando" to HanaBrain.human(startMs))
                }
            } catch (e: Exception) { /* abajo: abrir la app */ }
        }
        val i = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
            .putExtra(CalendarContract.Events.EVENT_LOCATION, place)
        return if (start(ctx, i)) ok("nota" to "Abrí el calendario con el evento listo; él debe tocar guardar.")
        else err("No encontré una app de calendario")
    }

    // ---------- Ubicación ----------
    fun hasLocation(ctx: Context) = has(ctx, Manifest.permission.ACCESS_FINE_LOCATION) || has(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)

    @SuppressLint("MissingPermission")
    private fun location(ctx: Context): Location? {
        if (!hasLocation(ctx)) return null
        val lm = ctx.getSystemService(LocationManager::class.java)
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { lm.isProviderEnabled(it) }
        if (Build.VERSION.SDK_INT >= 30) {
            for (p in providers.reversed()) { // primero red (rápido), luego GPS
                val latch = CountDownLatch(1)
                var got: Location? = null
                try {
                    lm.getCurrentLocation(p, null, ctx.mainExecutor) { got = it; latch.countDown() }
                    latch.await(4, TimeUnit.SECONDS)
                } catch (e: Exception) { }
                if (got != null) return got
            }
        }
        return providers.mapNotNull { try { lm.getLastKnownLocation(it) } catch (e: Exception) { null } }.maxByOrNull { it.time }
    }

    @Suppress("DEPRECATION")
    private fun address(ctx: Context, loc: Location): String? = try {
        Geocoder(ctx, Locale.forLanguageTag("es-CO")).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()?.let { a ->
            listOfNotNull(a.thoroughfare?.let { t -> a.subThoroughfare?.let { "$t # $it" } ?: t }, a.subLocality, a.locality)
                .distinct().joinToString(", ").ifBlank { a.getAddressLine(0) }
        }
    } catch (e: Exception) { null }

    fun whereAmI(ctx: Context): JSONObject {
        if (!hasLocation(ctx)) return err("Necesito permiso de ubicación (en mis ajustes).")
        val loc = location(ctx) ?: return err("No pude obtener la ubicación. ¿El GPS está encendido?")
        return ok("direccion" to (address(ctx, loc) ?: "sin dirección"), "lat" to loc.latitude, "lon" to loc.longitude)
    }

    fun shareLocation(ctx: Context, contact: String): JSONObject {
        if (!hasLocation(ctx)) return err("Necesito permiso de ubicación (en mis ajustes).")
        val loc = location(ctx) ?: return err("No pude obtener la ubicación.")
        val link = "https://maps.google.com/?q=%.6f,%.6f".format(Locale.US, loc.latitude, loc.longitude)
        return whatsappMessage(ctx, contact, "Estoy aquí: $link")
    }

    // ---------- Permisos (para Ajustes) ----------
    fun dndGranted(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
    fun dndSettingsIntent() = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
}
