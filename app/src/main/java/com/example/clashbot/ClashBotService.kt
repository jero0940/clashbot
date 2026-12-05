package com.example.clashbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.*
import kotlin.coroutines.resume

/**
 * Bot base: lee elixir + juega cartas.
 * Todas las posiciones son PROPORCIONES de la pantalla (0..1) para no
 * depender de la resolución. Calibra con capturas de TU móvil.
 */
class ClashBotService : AccessibilityService() {

    companion object { var instance: ClashBotService? = null }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    @Volatile private var inClash = false
    private var recorder: ClashRecorder? = null
    private val enemy = EnemyTracker()
    @Volatile var recording = false
        private set

    // ---------- CALIBRACIÓN (ajusta con tus capturas) ----------
    // Barra de elixir: 10 segmentos entre xStart y xEnd, a altura y
    private val elixirY = 0.981f
    private val elixirXStart = 0.285f
    private val elixirXEnd = 0.968f

    // Las 4 cartas de la mano
    private val cardY = 0.912f
    private val cardX = floatArrayOf(0.31f, 0.50f, 0.69f, 0.875f)

    // Zonas del campo (tu mitad es la de abajo)
    private val defendPoint = floatArrayOf(0.50f, 0.62f)   // cerca de tus torres
    private val attackPointL = floatArrayOf(0.20f, 0.50f)  // puente izquierdo
    private val attackPointR = floatArrayOf(0.79f, 0.50f)  // puente derecho
    // -----------------------------------------------------------

    override fun onServiceConnected() {
        instance = this
        recorder = ClashRecorder(this)
        scope.launch { mainLoop() }
    }

    /** true = grabar tus partidas (el bot NO juega). false = bot juega. */
    fun setRecording(on: Boolean) {
        recording = on
        if (on) recorder?.start() else recorder?.stop()
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        // Ignorar ventanas propias, barra del sistema y teclados
        if (pkg == packageName || pkg == "com.android.systemui" ||
            pkg.contains("inputmethod") || pkg.contains("keyboard")) return
        inClash = pkg == "com.supercell.clashroyale"
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        recorder?.stop()
        instance = null
        scope.cancel()
        super.onDestroy()
    }

    // ===================== BUCLE PRINCIPAL =====================
    private suspend fun mainLoop() {
        while (scope.isActive) {
            delay(400)
            try {
                // Respaldo: preguntar qué app está en primer plano
                rootInActiveWindow?.packageName?.toString()?.let {
                    if (it != packageName && it != "com.android.systemui" &&
                        !it.contains("inputmethod") && !it.contains("keyboard")) {
                        inClash = it == "com.supercell.clashroyale"
                    }
                }
                if (!inClash) continue

                val shot = screenshot() ?: continue
                val elixir = readElixir(shot)
                val now = System.currentTimeMillis()
                val spawn = enemy.update(shot, now)

                if (recording) {
                    recorder?.onFrame(shot, elixir, enemy.elixir)
                    if (spawn != null) recorder?.onEnemySpawn(spawn, enemy.elixir)
                } else {
                    decide(elixir, now)
                }
                shot.recycle()
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    private fun logError(t: Throwable) {
        try {
            java.io.File(getExternalFilesDir(null), "dataset/error.txt")
                .appendText("${System.currentTimeMillis()} ${t.stackTraceToString()}\n")
        } catch (_: Throwable) {}
    }

    // ===================== DECISIÓN (reglas simples) =====================
    private var nextCard = 0

    private suspend fun decide(elixir: Int, now: Long) {
        val sp = enemy.recentSpawn(now)
        when {
            // Defender en el carril donde el rival acaba de jugar
            sp != null && elixir >= 4 -> {
                val x = if (sp.x < 0.5f) 0.30f else 0.70f
                playCard(pickCard(), floatArrayOf(x, 0.62f))
                enemy.consume()
            }

            // Castigar: el rival está sin elixir y yo tengo de sobra
            enemy.elixir <= 3f && elixir >= 6 -> attack()

            // No desperdiciar elixir
            elixir >= 9 -> attack()
        }
    }

    private suspend fun attack() {
        val side = if (Math.random() < 0.5) attackPointL else attackPointR
        playCard(pickCard(), side)
    }

    // Rota entre las 4 cartas (luego: elegir según coste/tipo)
    private fun pickCard(): Int {
        nextCard = (nextCard + 1) % 4
        return nextCard
    }

    // ===================== LEER ELIXIR =====================
    /** Cuenta cuántos de los 10 segmentos tienen color rosa/morado de elixir. */
    private fun readElixir(bmp: Bitmap): Int {
        val w = bmp.width
        val h = bmp.height
        val y = (h * elixirY).toInt()
        var filled = 0
        for (i in 0 until 10) {
            val frac = elixirXStart + (elixirXEnd - elixirXStart) * (i + 0.75f) / 10f
            val px = bmp.getPixel((w * frac).toInt(), y)
            if (isElixirColor(px)) filled++
        }
        return filled
    }

    // El elixir es magenta: rojo y azul altos, verde bajo
    private fun isElixirColor(c: Int): Boolean {
        val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
        return r > 150 && b > 150 && g < 120
    }

    // ===================== CAPTURA =====================
    private suspend fun screenshot(): Bitmap? = suspendCancellableCoroutine { cont ->
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                    val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    hw?.recycle()
                    r.hardwareBuffer.close()
                    cont.resume(soft)
                }
                override fun onFailure(code: Int) { cont.resume(null) }
            })
    }

    // ===================== JUGAR CARTA =====================
    /** Arrastra la carta [slot] (0..3) hasta [target] (proporciones). */
    private suspend fun playCard(slot: Int, target: FloatArray) {
        val m = resources.displayMetrics
        val path = Path().apply {
            moveTo(m.widthPixels * cardX[slot], m.heightPixels * cardY)
            lineTo(m.widthPixels * target[0], m.heightPixels * target[1])
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 180)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        delay(1200) // evita spamear antes de que la mano se actualice
    }
}
