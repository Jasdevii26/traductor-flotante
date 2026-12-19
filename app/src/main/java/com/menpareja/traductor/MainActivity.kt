package com.menpareja.traductor

import android.Manifest
import android.app.Activity
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Pantalla de configuración: idioma, permisos y añadir el botón al panel. */
class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var overlayButton: Button
    private lateinit var audioButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        fun dp(x: Int) = (x * d).toInt()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(32))
        }
        fun text(t: String, size: Float, bold: Boolean = false, color: String = "#1F1F1F") = TextView(this).apply {
            text = t; textSize = size; setTextColor(Color.parseColor(color))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(6))
        }

        col.addView(text("Traductor", 28f, bold = true))
        col.addView(text("Traduce lo que hay en pantalla, en cualquier app, y pone la traducción debajo del texto original. Versión de prueba.", 15f, color = "#444746"))

        col.addView(text("1. Idioma que estás aprendiendo", 17f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) })
        val group = RadioGroup(this)
        val current = Prefs.lang(this)
        Lang.values().forEach { l ->
            group.addView(RadioButton(this).apply {
                id = l.ordinal + 1
                text = l.label
                textSize = 16f
                isChecked = l == current
            })
        }
        group.setOnCheckedChangeListener { _, id -> Prefs.setLang(this, Lang.values()[id - 1]) }
        col.addView(group)

        col.addView(text("2. Permisos", 17f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) })
        overlayButton = Button(this).apply {
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
        col.addView(overlayButton)
        audioButton = Button(this).apply {
            setOnClickListener { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2) }
        }
        col.addView(audioButton)
        col.addView(text("El audio sirve para subtitular y traducir lo que suena en apps como YouTube. Las apps que no lo permiten (llamadas, Netflix) simplemente no se oyen.", 13f, color = "#5F6368"))

        col.addView(text("3. Botón en el panel de arriba", 17f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) })
        col.addView(Button(this).apply {
            text = "Añadir botón Traductor al panel"
            setOnClickListener { addTile() }
        })
        col.addView(text("Si tu teléfono no lo permite desde aquí: baja el panel, toca el lápiz (editar) y arrastra \"Traductor\" a tus botones.", 13f, color = "#5F6368"))

        col.addView(text("4. Probar", 17f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) })
        col.addView(Button(this).apply {
            text = "Activar ahora"
            setOnClickListener {
                if (OverlayService.running) {
                    Toast.makeText(this@MainActivity, "Ya está activo", Toast.LENGTH_SHORT).show()
                } else startActivity(Intent(this@MainActivity, ProjectionRequestActivity::class.java))
            }
        })
        col.addView(text("Consejos: en juegos usa modo ventana sin bordes si lo hay. Para oír la pronunciación, instala la voz del idioma en Ajustes > Texto a voz.", 13f, color = "#5F6368"))

        status = text("", 13f, color = "#2457D6").apply { gravity = Gravity.START; setPadding(0, dp(16), 0, 0) }
        col.addView(status)

        setContentView(ScrollView(this).apply { addView(col); setBackgroundColor(Color.WHITE) })

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        val ok = Perms.canOverlay(this)
        overlayButton.text = if (ok) "Mostrar sobre otras apps: permitido" else "Permitir mostrar sobre otras apps"
        val audio = Perms.canRecordAudio(this)
        audioButton.text = if (audio) "Captar audio: permitido" else "Permitir captar audio (opcional)"
        audioButton.isEnabled = !audio
        status.text = "Versión ${packageManager.getPackageInfo(packageName, 0).versionName}"
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        onResume()
    }

    private fun addTile() {
        if (Build.VERSION.SDK_INT >= 33) {
            val sbm = getSystemService(StatusBarManager::class.java)
            sbm.requestAddTileService(
                ComponentName(this, TranslatorTileService::class.java),
                getString(R.string.tile_label),
                Icon.createWithResource(this, R.drawable.ic_tile),
                mainExecutor
            ) { }
        } else {
            Toast.makeText(this, "Baja el panel, toca el lápiz y arrastra \"Traductor\"", Toast.LENGTH_LONG).show()
        }
    }
}
