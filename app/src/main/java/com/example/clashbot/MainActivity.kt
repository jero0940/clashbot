package com.example.clashbot

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Pantalla mínima: 3 botones, sin layout XML. */
class MainActivity : Activity() {

    private lateinit var status: TextView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
        status = TextView(this).apply { textSize = 16f }

        fun btn(text: String, action: () -> Unit) = Button(this).apply {
            this.text = text
            setOnClickListener { action(); refresh() }
            root.addView(this)
        }

        root.addView(status)
        btn("1. Activar servicio (Accesibilidad)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        btn("2. Empezar a GRABAR mi partida") { withService { it.setRecording(true) } }
        btn("3. Parar grabación / modo BOT") { withService { it.setRecording(false) } }

        setContentView(root)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun withService(f: (ClashBotService) -> Unit) {
        val s = ClashBotService.instance
        if (s == null) Toast.makeText(this, "Activa primero el servicio", Toast.LENGTH_LONG).show()
        else f(s)
    }

    private fun refresh() {
        val s = ClashBotService.instance
        status.text = when {
            s == null -> "Servicio: apagado"
            s.recording -> "Servicio: GRABANDO (juega tú, abre Clash Royale)"
            else -> "Servicio: modo BOT"
        }
    }
}
