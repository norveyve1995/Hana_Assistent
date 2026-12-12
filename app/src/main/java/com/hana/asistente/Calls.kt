package com.hana.asistente

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

/** Llamar a tus contactos por voz: llamada normal o por WhatsApp (voz o video). */
object Calls {
    enum class Via { PHONE, WHATSAPP, WHATSAPP_VIDEO }

    data class Contact(val id: Long, val name: String, val norm: String, val number: String)
    data class Match(val contact: Contact, val sure: Boolean)

    private val waPackages = listOf("com.whatsapp", "com.whatsapp.w4b")

    fun hasContacts(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun hasCallPhone(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

    // ---------- Entender la orden ----------
    /** "llama a mamá por WhatsApp", "hazle una videollamada a Juan", "llama a Pedro" → (nombre, medio). */
    fun parse(text: String, names: List<String> = listOf("hana", "ana")): Pair<String, Via>? {
        val t = AppLauncher.norm(text)
        // Solo órdenes de llamar (no "haz una nota", ni "recuérdame llamar a…").
        if (!Regex("llam|marca").containsMatchIn(t)) return null
        val prefix = names.map { Regex.escape(AppLauncher.norm(it)) }.filter { it.isNotEmpty() }.joinToString("|")
        val m = Regex(
            "^(?:(?:oye|hey|hola)\\s+)?(?:(?:$prefix)(?:\\s+san)?\\s+)?(?:por favor\\s+|porfa\\s+)?(?:llama|llamale|llamame a|llamar|marca|marcale|marcar|hazle una|haz una|haz|hacer una)\\s+" +
                "(?:(?:una\\s+)?(?:llamada|videollamada|video llamada)\\s+)?(?:por\\s+(?:whatsapp|wasap|guasap|wasa|telefono|celular|llamada normal|llamada|video)\\s+)?" +
                "(?:a\\s+)?(.+?)$"
        ).find(t) ?: return null
        var who = m.groupValues[1]
        val via = when {
            Regex("video").containsMatchIn(t) && Regex("whatsapp|wasap|guasap|wasa|video").containsMatchIn(t) -> Via.WHATSAPP_VIDEO
            Regex("whatsapp|wasap|guasap|wasa|wpp").containsMatchIn(t) -> Via.WHATSAPP
            else -> Via.PHONE
        }
        who = who.replace(Regex("\\s+(?:por|al|en)\\s+(?:whatsapp|wasap|guasap|wasa|wpp|telefono|celular|llamada normal|llamada|video|videollamada|numero)(?:\\s+.*)?$"), "")
            .replace(Regex("^(?:a\\s+)?(?:mi\\s+|la\\s+|el\\s+)?"), "")
            .replace(Regex("\\s+(?:por favor|porfa|ya|ahora)$"), "")
            .trim()
        if (who.isEmpty() || who in listOf("llamada", "videollamada", "whatsapp")) return null
        return who to via
    }

    // ---------- Contactos ----------
    fun contacts(ctx: Context): List<Contact> {
        if (!hasContacts(ctx)) return emptyList()
        val best = LinkedHashMap<Long, Pair<Contact, Int>>()
        val proj = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY
        )
        ctx.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(1) ?: continue
                val number = c.getString(2) ?: continue
                val type = c.getInt(3)
                val primary = c.getInt(4) == 1
                // Preferimos: número principal > celular > cualquiera
                val score = (if (primary) 4 else 0) + (if (type == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE) 2 else 0)
                val prev = best[id]
                if (prev == null || score > prev.second) best[id] = Contact(id, name, AppLauncher.norm(name), number) to score
            }
        }
        return best.values.map { it.first }
    }

    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return d[b.length]
    }

    /** Busca el contacto. "sure" = coincidencia clara y única (se puede llamar sin preguntar). */
    fun find(ctx: Context, spoken: String): Match? {
        val q = AppLauncher.norm(spoken)
        if (q.isEmpty()) return null
        val all = contacts(ctx)
        val exact = all.filter { it.norm == q }
        if (exact.size == 1) return Match(exact[0], true)
        if (exact.size > 1) return Match(exact[0], false)
        val starts = all.filter { it.norm.startsWith("$q ") || it.norm.split(' ').firstOrNull() == q }
        if (starts.size == 1) return Match(starts[0], true)
        if (starts.size > 1) return Match(starts.minBy { it.norm.length }, false)
        val words = all.filter { c -> q.split(' ').all { w -> c.norm.split(' ').contains(w) } }
        if (words.isNotEmpty()) return Match(words.minBy { it.norm.length }, words.size == 1)
        val fuzzy = all.map { c ->
            val cand = listOf(c.norm) + c.norm.split(' ')
            c to cand.minOf { w -> lev(q, w).toFloat() / maxOf(q.length, w.length, 1) }
        }.minByOrNull { it.second }
        return if (fuzzy != null && fuzzy.second <= 0.34f) Match(fuzzy.first, false) else null
    }

    // ---------- Llamar ----------
    fun call(ctx: Context, c: Contact, via: Via): Boolean = when (via) {
        Via.PHONE -> callPhone(ctx, c)
        Via.WHATSAPP -> callWhatsApp(ctx, c, video = false)
        Via.WHATSAPP_VIDEO -> callWhatsApp(ctx, c, video = true)
    }

    private fun callPhone(ctx: Context, c: Contact): Boolean = try {
        val uri = Uri.parse("tel:" + Uri.encode(c.number))
        // Con permiso de llamadas marca directo; si no, abre el marcador con el número listo.
        val i = Intent(if (hasCallPhone(ctx)) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        true
    } catch (e: Exception) {
        false
    }

    private fun callWhatsApp(ctx: Context, c: Contact, video: Boolean): Boolean {
        val kind = if (video) "video.call" else "voip.call"
        for (pkg in waPackages) {
            val mime = "vnd.android.cursor.item/vnd.$pkg.$kind"
            val dataId = ctx.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data._ID),
                "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                arrayOf(c.id.toString(), mime), null
            )?.use { cur -> if (cur.moveToFirst()) cur.getLong(0) else null } ?: continue
            try {
                val i = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse("content://com.android.contacts/data/$dataId"), mime)
                    .setPackage(pkg)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
                return true
            } catch (e: Exception) { }
        }
        // Respaldo: abrir el chat de WhatsApp con ese número (de ahí es un toque para llamar).
        return try {
            var digits = c.number.filter { it.isDigit() }
            if (digits.length == 10 && digits.startsWith("3")) digits = "57$digits" // celular colombiano sin indicativo
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            false
        } catch (e: Exception) {
            false
        }
    }

    fun hasWhatsAppEntry(ctx: Context, c: Contact): Boolean = waPackages.any { pkg ->
        ctx.contentResolver.query(
            ContactsContract.Data.CONTENT_URI, arrayOf(ContactsContract.Data._ID),
            "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
            arrayOf(c.id.toString(), "vnd.android.cursor.item/vnd.$pkg.voip.call"), null
        )?.use { it.moveToFirst() } == true
    }
}
