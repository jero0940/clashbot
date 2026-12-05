package com.example.clashbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Modo grabación: guarda frames (JPG reducido) y las acciones que haces TÚ.
 *
 * Cómo captura tus toques: pone una capa transparente a pantalla completa.
 * La capa recibe tu toque, y al soltar lo REPRODUCE sobre el juego con
 * dispatchGesture. Consecuencia: el juego reacciona al soltar el dedo
 * (el arrastre no se ve "en vivo"), pero la carta se juega igual.
 *
 * Salida: getExternalFilesDir/dataset/
 *   frames/f_<ms>.jpg
 *   log.jsonl   (una línea JSON por frame o acción)
 */
class ClashRecorder(private val svc: AccessibilityService) {

    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val dir = File(svc.getExternalFilesDir(null), "dataset").also { File(it, "frames").mkdirs() }
    private val log = File(dir, "log.jsonl")

    private var overlay: View? = null
    private var lastFrame: String? = null
    private var lastElixir = 0

    // Mismas posiciones que el servicio (proporciones)
    private val cardX = floatArrayOf(0.31f, 0.50f, 0.69f, 0.875f)
    private val cardY = 0.912f

    // ---------- on / off ----------
    fun start() {
        if (overlay != null) return
        val v = object : View(svc) {
            private var x0 = 0f; private var y0 = 0f; private var t0 = 0L
            override fun onTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; t0 = e.eventTime }
                    MotionEvent.ACTION_UP -> onUserGesture(x0, y0, e.rawX, e.rawY, e.eventTime - t0)
                }
                return true
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(v, lp)
        overlay = v
    }

    fun stop() {
        overlay?.let { wm.removeView(it) }
        overlay = null
    }

    // ---------- guardar frame (lo llama el bucle principal) ----------
    fun onFrame(bmp: Bitmap, elixir: Int, enemyElixir: Float = 0f) {
        val t = System.currentTimeMillis()
        val name = "f_$t.jpg"
        val small = Bitmap.createScaledBitmap(bmp, 360, (360f * bmp.height / bmp.width).toInt(), true)
        FileOutputStream(File(dir, "frames/$name")).use { small.compress(Bitmap.CompressFormat.JPEG, 70, it) }
        small.recycle()
        lastFrame = name
        lastElixir = elixir
        append(JSONObject().put("type", "frame").put("t", t).put("frame", name).put("elixir", elixir)
            .put("enemy_elixir", enemyElixir.toDouble()))
    }

    /** Carta del rival detectada: dónde, qué carril y su elixir estimado. */
    fun onEnemySpawn(s: EnemyTracker.Spawn, enemyElixir: Float) {
        append(
            JSONObject().put("type", "enemy_spawn").put("t", s.t).put("frame", lastFrame)
                .put("x", s.x.toDouble()).put("y", s.y.toDouble()).put("lane", s.lane)
                .put("enemy_elixir", enemyElixir.toDouble())
        )
    }

    // ---------- gesto del usuario ----------
    private fun onUserGesture(x0: Float, y0: Float, x1: Float, y1: Float, durMs: Long) {
        val b = wm.currentWindowMetrics.bounds
        val w = b.width().toFloat(); val h = b.height().toFloat()

        // ¿Empezó sobre una carta y terminó en el campo? => jugar carta
        val startedOnCard = abs(y0 / h - cardY) < 0.06f
        val slot = cardX.indices.minByOrNull { abs(cardX[it] - x0 / w) }!!
        val isDrag = hypot(x1 - x0, y1 - y0) > 80f
        if (startedOnCard && isDrag && abs(cardX[slot] - x0 / w) < 0.08f) {
            append(
                JSONObject().put("type", "action").put("t", System.currentTimeMillis())
                    .put("frame", lastFrame).put("elixir", lastElixir)
                    .put("slot", slot).put("x", x1 / w).put("y", y1 / h)
            )
        }
        replay(x0, y0, x1, y1, durMs)
    }

    /** Reproduce tu gesto sobre el juego (con la capa "transparente al toque"). */
    private fun replay(x0: Float, y0: Float, x1: Float, y1: Float, durMs: Long) {
        setTouchable(false)
        val p = Path().apply { moveTo(x0, y0); lineTo(x1, y1) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, durMs.coerceAtLeast(60))).build()
        val done = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) = setTouchable(true)
            override fun onCancelled(d: GestureDescription?) = setTouchable(true)
        }
        if (!svc.dispatchGesture(g, done, null)) setTouchable(true)
    }

    private fun setTouchable(on: Boolean) {
        val v = overlay ?: return
        val lp = v.layoutParams as WindowManager.LayoutParams
        lp.flags = if (on) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        v.post { wm.updateViewLayout(v, lp) }
    }

    private fun append(o: JSONObject) = log.appendText(o.toString() + "\n")
}
