package com.hana.asistente

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Anima la imagen del personaje deformando una malla (drawBitmapMesh).
 * Zonas en "animacion" de personaje.json (en píxeles de la imagen original):
 *  - "cola" / "colas": partes que cuelgan y se balancean como péndulo (cola, cola de caballo, mechones de pelo)
 *  - "orejas": se mueven y hacen un "tic" de vez en cuando
 *  - "cabeza": la cabeza se inclina suavemente
 *  - "respirar": el cuerpo sube y baja un poquito
 */
class AvatarMesh(animJson: String?, private val bw: Int, private val bh: Int) {

    val meshW = 40
    val meshH = 54
    private val n = (meshW + 1) * (meshH + 1)
    private val baseX = FloatArray(n)
    private val baseY = FloatArray(n)
    val verts = FloatArray(n * 2)
    // Deben declararse ANTES del bloque init (que llama a update): Kotlin inicializa en orden.
    private val dx = FloatArray(n)
    private val dy = FloatArray(n)

    private val breathe: Boolean

    /** Una zona que rota alrededor de un punto. Solo guarda los vértices que de verdad se mueven. */
    private class Zone(val idx: IntArray, val w: FloatArray, val vx: FloatArray, val vy: FloatArray, val f: FloatArray, val dn: FloatArray)

    private class Pendulum(val zone: Zone, val angle: Float, val period: Float, val phase: Float)
    private val pendulums = mutableListOf<Pendulum>()

    private class Ear(val zone: Zone, val side: Float, val phase: Float)
    private val ears = mutableListOf<Ear>()

    private var head: Zone? = null
    private var headAngle = 0f
    private var headPeriod = 5f

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    private fun zone(px: Float, py: Float, len: Float, weight: (Int, Float) -> Float): Zone {
        val idx = ArrayList<Int>(); val w = ArrayList<Float>(); val vx = ArrayList<Float>(); val vy = ArrayList<Float>()
        val f = ArrayList<Float>(); val dn = ArrayList<Float>()
        for (k in 0 until n) {
            val dx = baseX[k] - px; val dy = baseY[k] - py
            val d = sqrt(dx * dx + dy * dy)
            val ww = weight(k, d)
            if (ww > 0.002f) {
                idx.add(k); w.add(ww); vx.add(dx); vy.add(dy)
                val dd = (d / len).coerceIn(0f, 1.2f)
                dn.add(dd); f.add(dd.pow(1.4f))
            }
        }
        return Zone(idx.toIntArray(), w.toFloatArray(), vx.toFloatArray(), vy.toFloatArray(), f.toFloatArray(), dn.toFloatArray())
    }

    init {
        for (j in 0..meshH) for (i in 0..meshW) {
            val k = j * (meshW + 1) + i
            baseX[k] = bw * i / meshW.toFloat()
            baseY[k] = bh * j / meshH.toFloat()
        }
        val cfg = try { animJson?.let { JSONObject(it) } } catch (e: Exception) { null }
        breathe = cfg?.optBoolean("respirar", true) ?: true
        if (cfg != null) {
            val sx = bw / cfg.optDouble("ancho", bw.toDouble()).toFloat()
            val sy = bh / cfg.optDouble("alto", bh.toDouble()).toFloat()

            fun addPendulum(c: JSONObject, i: Int) {
                val base = c.optJSONArray("base") ?: return
                val px = base.optDouble(0).toFloat() * sx
                val py = base.optDouble(1).toFloat() * sy
                val len = c.optDouble("largo", 250.0).toFloat() * sx
                val cutY = c.optDouble("corte_y", 0.0).toFloat() * sy
                val up = c.optJSONArray("borde_arriba")
                val down = c.optJSONArray("borde_abajo")
                val endY = c.optJSONArray("fin_y")
                fun edge(a: JSONArray?, x: Float) = if (a != null) smooth(a.optDouble(0).toFloat() * sx, a.optDouble(1).toFloat() * sx, x) else 1f
                val z = zone(px, py, len) { k, d ->
                    val x = baseX[k]; val y = baseY[k]
                    val mx = edge(if (y < cutY) up else down, x)
                    val my = if (endY != null) 1 - smooth(endY.optDouble(0).toFloat() * sy, endY.optDouble(1).toFloat() * sy, y) else 1f
                    val below = if (c.optBoolean("solo_abajo", false)) smooth(py - 10 * sy, py + 20 * sy, y) else 1f
                    mx * my * below * (1 - smooth(len * 1.1f, len * 1.35f, d))
                }
                pendulums.add(Pendulum(
                    z,
                    (c.optDouble("angulo", 7.0) * PI / 180).toFloat(),
                    c.optDouble("periodo", 2.6).toFloat(),
                    c.optDouble("fase", i * 0.9).toFloat()
                ))
            }
            cfg.optJSONObject("cola")?.let { addPendulum(it, 0) }
            cfg.optJSONArray("colas")?.let { arr -> for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { addPendulum(it, i + 1) } }

            cfg.optJSONArray("orejas")?.let { arr ->
                for (e in 0 until arr.length()) {
                    val o = arr.optJSONObject(e) ?: continue
                    val base = o.optJSONArray("base") ?: continue
                    val bx = base.optDouble(0).toFloat() * sx
                    val by = base.optDouble(1).toFloat() * sy
                    val r = o.optDouble("radio", 60.0).toFloat() * sx
                    val z = zone(bx, by, r) { k, d ->
                        val above = 1 - smooth(by - 5 * sy, by + 12 * sy, baseY[k])
                        (1 - smooth(r * 0.75f, r, d)) * above * (d / r).coerceIn(0f, 1f)
                    }
                    ears.add(Ear(z, o.optDouble("lado", if (e == 0) -1.0 else 1.0).toFloat(), e * 0.7f))
                }
            }

            cfg.optJSONObject("cabeza")?.let { h ->
                val p = h.optJSONArray("pivote") ?: return@let
                val px = p.optDouble(0).toFloat() * sx
                val py = p.optDouble(1).toFloat() * sy
                val r = h.optDouble("radio", 260.0).toFloat() * sx
                headAngle = (h.optDouble("angulo", 1.6) * PI / 180).toFloat()
                headPeriod = h.optDouble("periodo", 5.5).toFloat()
                head = zone(px, py, r) { k, d ->
                    // Solo lo que está por encima del cuello, desvaneciéndose hacia afuera.
                    val above = 1 - smooth(py - 15 * sy, py + 25 * sy, baseY[k])
                    above * (1 - smooth(r * 0.75f, r, d))
                }
            }
        }
        update(0f)
    }

    /** Pequeño "tic" de oreja de vez en cuando. */
    private fun twitch(t: Float, every: Float, offset: Float): Float {
        val p = (t + offset) % every
        return if (p < 0.28f) sin(PI.toFloat() * p / 0.28f) else 0f
    }

    private fun rotate(z: Zone, ang: Float) {
        val c = cos(ang); val s = sin(ang)
        for (m in z.idx.indices) {
            val k = z.idx[m]; val w = z.w[m]; val vx = z.vx[m]; val vy = z.vy[m]
            dx[k] += (vx * c - vy * s - vx) * w
            dy[k] += (vx * s + vy * c - vy) * w
        }
    }

    fun update(t: Float): FloatArray {
        val twoPi = 2 * PI.toFloat()
        val breath = if (breathe) 0.004f * sin(twoPi * t / 3.8f) else 0f
        for (k in 0 until n) { dx[k] = 0f; dy[k] = -(bh - baseY[k]) * breath }

        head?.let { rotate(it, headAngle * sin(twoPi * t / headPeriod)) }

        for (p in pendulums) {
            val omega = twoPi * t / p.period + p.phase
            val z = p.zone
            for (m in z.idx.indices) {
                val k = z.idx[m]
                val ang = p.angle * sin(omega - 1.8f * z.dn[m]) * z.f[m]
                val c = cos(ang); val s = sin(ang)
                val vx = z.vx[m]; val vy = z.vy[m]; val w = z.w[m]
                dx[k] += (vx * c - vy * s - vx) * w
                dy[k] += (vx * s + vy * c - vy) * w
            }
        }
        for ((i, ear) in ears.withIndex()) {
            val deg = 3f * sin(twoPi * t / 3.1f + ear.phase) +
                10f * twitch(t, if (i == 0) 5.3f else 6.7f, if (i == 0) 1.1f else 3.4f)
            rotate(ear.zone, ear.side * deg * PI.toFloat() / 180f)
        }
        for (k in 0 until n) {
            verts[2 * k] = baseX[k] + dx[k]
            verts[2 * k + 1] = baseY[k] + dy[k]
        }
        return verts
    }
}
