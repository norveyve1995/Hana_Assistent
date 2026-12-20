package com.hana.asistente

import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Construye la animación de cada personaje incluido: si algo falla aquí, la app se cerraría al abrir. */
class AvatarMeshTest {
    @Test
    fun sinAnimacion() {
        val m = AvatarMesh(null, 864, 1152)
        assertTrue(m.update(1.3f).all { it.isFinite() })
    }

    @Test
    fun todosLosPersonajes() {
        val dir = listOf(File("src/main/assets/characters"), File("app/src/main/assets/characters")).first { it.exists() }
        val packs = dir.listFiles()!!.filter { File(it, "personaje.json").exists() }
        assertTrue(packs.isNotEmpty())
        for (p in packs) {
            val json = JSONObject(File(p, "personaje.json").readText())
            val anim = json.optJSONObject("animacion")?.toString()
            val m = AvatarMesh(anim, 864, 1152)
            for (t in listOf(0f, 0.7f, 2.9f, 11.4f)) {
                val v = m.update(t)
                assertTrue("${p.name}: vértices inválidos", v.all { it.isFinite() })
            }
        }
    }
}
