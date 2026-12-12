package com.hana.asistente

import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Anima la imagen del personaje deformando una malla (drawBitmapMesh):
 * la cola se balancea, las orejas se mueven y el cuerpo "respira".
 * Las zonas vienen de "animacion" en personaje.json (en píxeles de la imagen original).
 */
class AvatarMesh(animJson: String?, private val bw: Int, private val bh: Int) {

    val meshW = 48
    val meshH = 64
    private val n = (meshW + 1) * (meshH + 1)
    private val baseX = FloatArray(n)
    private val baseY = FloatArray(n)
    val verts = FloatArray(n * 2)

    private val breathe: Boolean

    // Cola
    private var hasTail = false
    private val tailW = FloatArray(n)
    private val tailVx = FloatArray(n)
    private val tailVy = FloatArray(n)
    private val tailDn = FloatArray(n)
    private val tailF = FloatArray(n)
    private var tailAngle = 0f
    private var tailPeriod = 2.6f

    // Orejas
    private class Ear(val w: FloatArray, val vx: FloatArray, val vy: FloatArray, val side: Float, val phase: Float)
    private val ears = mutableListOf<Ear>()

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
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

            cfg.optJSONObject("cola")?.let { c ->
                val base = c.optJSONArray("base")
                if (base != null) {
                    hasTail = true
                    val px = base.optDouble(0).toFloat() * sx
                    val py = base.optDouble(1).toFloat() * sy
                    val len = c.optDouble("largo", 250.0).toFloat() * sx
                    tailAngle = (c.optDouble("angulo", 7.0) * PI / 180).toFloat()
                    tailPeriod = c.optDouble("periodo", 2.6).toFloat()
                    val cutY = c.optDouble("corte_y", 0.0).toFloat() * sy
                    val up = c.optJSONArray("borde_arriba")
                    val down = c.optJSONArray("borde_abajo")
                    val endY = c.optJSONArray("fin_y")
                    for (k in 0 until n) {
                        val x = baseX[k]; val y = baseY[k]
                        val vx = x - px; val vy = y - py
                        val d = sqrt(vx * vx + vy * vy)
                        val edge = if (y < cutY) up else down
                        val mx = if (edge != null) smooth(edge.optDouble(0).toFloat() * sx, edge.optDouble(1).toFloat() * sx, x) else 1f
                        val my = if (endY != null) 1 - smooth(endY.optDouble(0).toFloat() * sy, endY.optDouble(1).toFloat() * sy, y) else 1f
                        val reg = 1 - smooth(len * 1.1f, len * 1.35f, d)
                        tailW[k] = mx * my * reg
                        tailVx[k] = vx; tailVy[k] = vy
                        val dn = (d / len).coerceIn(0f, 1.2f)
                        tailDn[k] = dn
                        tailF[k] = dn.pow(1.4f)
                    }
                }
            }

            cfg.optJSONArray("orejas")?.let { arr ->
                for (e in 0 until arr.length()) {
                    val o = arr.optJSONObject(e) ?: continue
                    val base = o.optJSONArray("base") ?: continue
                    val bx = base.optDouble(0).toFloat() * sx
                    val by = base.optDouble(1).toFloat() * sy
                    val r = o.optDouble("radio", 60.0).toFloat() * sx
                    val w = FloatArray(n); val vxs = FloatArray(n); val vys = FloatArray(n)
                    for (k in 0 until n) {
                        val vx = baseX[k] - bx; val vy = baseY[k] - by
                        val d = sqrt(vx * vx + vy * vy)
                        val above = 1 - smooth(by - 5 * sy, by + 12 * sy, baseY[k])
                        w[k] = (1 - smooth(r * 0.75f, r, d)) * above * (d / r).coerceIn(0f, 1f)
                        vxs[k] = vx; vys[k] = vy
                    }
                    ears.add(Ear(w, vxs, vys, o.optDouble("lado", if (e == 0) -1.0 else 1.0).toFloat(), e * 0.7f))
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

    fun update(t: Float): FloatArray {
        val breath = if (breathe) 0.004f * sin(2 * PI.toFloat() * t / 3.8f) else 0f
        val earAngles = ears.mapIndexed { i, ear ->
            val deg = 3f * sin(2 * PI.toFloat() * t / 3.1f + ear.phase) +
                10f * twitch(t, if (i == 0) 5.3f else 6.7f, if (i == 0) 1.1f else 3.4f)
            ear.side * deg * PI.toFloat() / 180f
        }
        val earCos = earAngles.map { cos(it) }
        val earSin = earAngles.map { sin(it) }
        val omega = 2 * PI.toFloat() * t / tailPeriod

        for (k in 0 until n) {
            var dx = 0f
            var dy = -(bh - baseY[k]) * breath

            if (hasTail) {
                val w = tailW[k]
                if (w > 0.001f) {
                    val ang = tailAngle * sin(omega - 1.8f * tailDn[k]) * tailF[k]
                    val c = cos(ang); val s = sin(ang)
                    val vx = tailVx[k]; val vy = tailVy[k]
                    dx += (vx * c - vy * s - vx) * w
                    dy += (vx * s + vy * c - vy) * w
                }
            }
            for (e in ears.indices) {
                val ear = ears[e]
                val w = ear.w[k]
                if (w > 0.001f) {
                    val c = earCos[e]; val s = earSin[e]
                    val vx = ear.vx[k]; val vy = ear.vy[k]
                    dx += (vx * c - vy * s - vx) * w
                    dy += (vx * s + vy * c - vy) * w
                }
            }
            verts[2 * k] = baseX[k] + dx
            verts[2 * k + 1] = baseY[k] + dy
        }
        return verts
    }
}
