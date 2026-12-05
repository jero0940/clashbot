package com.example.clashbot

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 1) Detecta DÓNDE el rival acaba de poner una carta (diferencia entre frames
 *    en su mitad del campo: algo "nuevo" aparece de golpe).
 * 2) Estima el elixir del rival (empieza en 5, sube con el tiempo, baja al jugar).
 *
 * Es una heurística: puede fallar con hechizos, proyectiles de torre o
 * tropas que cruzan el río. Ajusta los valores de CALIBRACIÓN.
 */
class EnemyTracker {

    data class Spawn(val x: Float, val y: Float, val lane: String, val t: Long)

    // ---------- CALIBRACIÓN ----------
    private val regionTop = 0.14f      // inicio de su mitad (debajo del marcador)
    private val regionBottom = 0.42f   // justo antes del río
    private val gw = 48                // celdas horizontales
    private val gh = 28                // celdas verticales
    private val diffThreshold = 28     // cuánto debe cambiar una celda (0-255)
    private val minCells = 6           // tamaño mínimo de una "tropa nueva"
    private val assumedCost = 4.0f     // coste medio asumido por carta rival
    private val doubleElixirAfterMs = 120_000L // x2 elixir en el último minuto
    // ---------------------------------

    var elixir = 5f
        private set

    private var prevLum: IntArray? = null
    private var prevChanged = BooleanArray(gw * gh)
    private var startT = 0L
    private var lastT = 0L
    private var lastSpawn: Spawn? = null

    fun reset(now: Long) {
        elixir = 5f
        prevLum = null
        prevChanged = BooleanArray(gw * gh)
        startT = now
        lastT = now
        lastSpawn = null
    }

    /** Spawn reciente (para defender), o null. */
    fun recentSpawn(now: Long, windowMs: Long = 4000): Spawn? =
        lastSpawn?.takeIf { now - it.t <= windowMs }

    fun consume() { lastSpawn = null }

    /** Llamar con cada frame. Devuelve un Spawn si detecta una carta nueva. */
    fun update(bmp: Bitmap, now: Long): Spawn? {
        if (lastT == 0L || now - lastT > 10_000) reset(now) // se salió de la partida
        tickElixir(now)

        val w = bmp.width
        val h = bmp.height
        val y0 = (h * regionTop).toInt()
        val rh = (h * (regionBottom - regionTop)).toInt()
        val crop = Bitmap.createBitmap(bmp, 0, y0, w, rh)
        val small = Bitmap.createScaledBitmap(crop, gw, gh, true)
        crop.recycle()

        val px = IntArray(gw * gh)
        small.getPixels(px, 0, gw, 0, 0, gw, gh)
        small.recycle()
        val lum = IntArray(px.size) {
            (Color.red(px[it]) * 3 + Color.green(px[it]) * 6 + Color.blue(px[it])) / 10
        }

        val prev = prevLum
        prevLum = lum
        if (prev == null) return null

        val changed = BooleanArray(lum.size) { abs(lum[it] - prev[it]) > diffThreshold }

        // Componentes conexos de celdas cambiadas
        val seen = BooleanArray(lum.size)
        var found: Spawn? = null
        for (start in lum.indices) {
            if (!changed[start] || seen[start]) continue
            val comp = ArrayList<Int>()
            val stack = ArrayDeque<Int>()
            stack.addLast(start); seen[start] = true
            while (stack.isNotEmpty()) {
                val c = stack.removeLast(); comp.add(c)
                val cx = c % gw; val cy = c / gw
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = cx + dx; val ny = cy + dy
                    if (nx !in 0 until gw || ny !in 0 until gh) continue
                    val n = ny * gw + nx
                    if (changed[n] && !seen[n]) { seen[n] = true; stack.addLast(n) }
                }
            }
            if (comp.size < minCells || comp.size > 300) continue

            // Descarta lo que toca el borde del río (tropas mías que entran)
            if (comp.any { it / gw >= gh - 1 }) continue

            // ¿Es NUEVO? Si ya había cambios cerca en el frame anterior, es movimiento
            val isNew = comp.none { touchesPrev(it) }
            if (!isNew) continue

            val cx = comp.map { it % gw }.average().toFloat() + 0.5f
            val cy = comp.map { it / gw }.average().toFloat() + 0.5f
            val fx = cx / gw
            val fy = regionTop + (cy / gh) * (regionBottom - regionTop)
            found = Spawn(fx, fy, if (fx < 0.5f) "izq" else "der", now)
            break
        }
        prevChanged = changed

        found?.let { s ->
            val last = lastSpawn
            // Varias unidades de una misma carta: no descontar elixir dos veces
            val sameCard = last != null && now - last.t < 1500 &&
                hypot(s.x - last.x, s.y - last.y) < 0.2f
            if (!sameCard) elixir = max(0f, elixir - assumedCost)
            lastSpawn = s
            return if (sameCard) null else s
        }
        return null
    }

    private fun touchesPrev(cell: Int): Boolean {
        val cx = cell % gw; val cy = cell / gw
        for (dy in -1..1) for (dx in -1..1) {
            val nx = cx + dx; val ny = cy + dy
            if (nx in 0 until gw && ny in 0 until gh && prevChanged[ny * gw + nx]) return true
        }
        return false
    }

    private fun tickElixir(now: Long) {
        val dt = (now - lastT) / 1000f
        lastT = now
        val perSec = if (now - startT > doubleElixirAfterMs) 1f / 1.4f else 1f / 2.8f
        elixir = min(10f, elixir + dt * perSec)
    }
}
