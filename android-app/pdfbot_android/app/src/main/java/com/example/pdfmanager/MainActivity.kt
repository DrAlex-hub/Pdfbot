package com.example.pdfmanager

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.documentfile.provider.DocumentFile

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences(BotService.PREFS, MODE_PRIVATE) }
    private lateinit var page: LinearLayout
    private lateinit var status: TextView
    private lateinit var folder: TextView
    private lateinit var token: EditText
    private lateinit var channel: EditText
    private lateinit var admin: EditText

    private val bg = Color.rgb(10, 10, 12)
    private val panel = Color.rgb(25, 25, 29)
    private val red = Color.rgb(220, 28, 48)
    private val white = Color.rgb(245, 245, 247)
    private val muted = Color.rgb(165, 165, 173)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showHome()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = GradientDrawable().apply {
            setColor(panel)
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.rgb(48, 48, 54))
        }
    }

    private fun text(value: String, size: Float, color: Int = white, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }

    private fun action(label: String, primary: Boolean = true, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            setTextColor(white)
            backgroundTintList = android.content.res.ColorStateList.valueOf(if (primary) red else Color.rgb(55, 55, 62))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { onClick() }
        }

    private fun basePage(): LinearLayout {
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(22), dp(22), dp(24))
            setBackgroundColor(bg)
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            addView(page)
        })
        return page
    }

    private fun addFull(view: View, top: Int = 0) {
        page.addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(top) })
    }

    private fun showHome() {
        basePage()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        heading.addView(text("PDF BOT", 27f, white, true))
        heading.addView(text("TELEGRAM  ·  MULTI-SOURCE", 11f, red, true))
        header.addView(heading)
        header.addView(action("⚙ Ajustes", false) { showSettings() })
        addFull(header)

        addFull(text("Publica tus PDF con portada y etiquetas.", 14f, muted), 10)

        val statusCard = card()
        statusCard.addView(text("ESTADO DEL BOT", 11f, red, true))
        status = text("Detenido", 20f, white, true)
        statusCard.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        statusCard.addView(text("El servicio se mantiene activo en segundo plano.", 12f, muted), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
        addFull(statusCard, 26)

        val folderCard = card()
        folderCard.addView(text("CARPETA DE DOCUMENTOS", 11f, red, true))
        folder = text("Carpeta: " + folderName(), 14f, white)
        folderCard.addView(folder, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(9) })
        folderCard.addView(action("Seleccionar carpeta PDF", false) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 4102)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        addFull(folderCard, 14)

        addFull(action("▶  INICIAR BOT", true) {
            if (configurationReady()) {
                val i = Intent(this, BotService::class.java).setAction(BotService.START)
                if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
                status.text = "Conectando con Telegram…"
            } else {
                status.text = "Completa los ajustes y selecciona una carpeta."
                showSettings()
            }
        }, 22)
        addFull(action("■  DETENER BOT", false) {
            startService(Intent(this, BotService::class.java).setAction(BotService.STOP))
            status.text = "Detención solicitada."
        }, 8)

        val info = card()
        info.addView(text("COMANDOS DE TELEGRAM", 11f, red, true))
        info.addView(text("/start   ·   /procesar   ·   /estado   ·   /detener", 13f, white), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        addFull(info, 22)
        addFull(text("PDF BOT  •  Versión 0.7", 11f, muted).apply { gravity = Gravity.CENTER }, 24)
    }

    private fun showSettings() {
        basePage()
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(action("‹ Volver", false) { showHome() })
        header.addView(text("  CONFIGURACIÓN", 19f, white, true))
        addFull(header)
        addFull(text("Credenciales y destinos", 13f, muted), 8)

        val settings = card()
        settings.addView(text("TOKEN DE TELEGRAM", 11f, red, true))
        token = field("Token del bot", prefs.getString("token", "") ?: "", true)
        settings.addView(token, fieldParams())
        settings.addView(text("ID DEL CANAL DESTINO", 11f, red, true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(17) })
        channel = field("@canal o ID -100…", prefs.getString("channel", "") ?: "")
        settings.addView(channel, fieldParams())
        settings.addView(text("TU ID DE TELEGRAM (ADMINISTRADOR)", 11f, red, true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(17) })
        admin = field("ID numérico", prefs.getString("admin", "") ?: "")
        admin.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
        settings.addView(admin, fieldParams())
        addFull(settings, 22)

        addFull(action("GUARDAR CONFIGURACIÓN", true) {
            if (save()) {
                Toast.makeText(this, "Configuración guardada de forma privada.", Toast.LENGTH_SHORT).show()
                showHome()
            }
        }, 18)
        addFull(text("El token y los identificadores se guardan en el almacenamiento privado de esta aplicación. No se muestran en la pantalla principal.", 12f, muted), 14)
    }

    private fun field(hintText: String, value: String, secret: Boolean = false) = EditText(this).apply {
        hint = hintText
        setText(value)
        textSize = 15f
        setTextColor(white)
        setHintTextColor(muted)
        setSingleLine(true)
        inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT
        background = GradientDrawable().apply {
            setColor(Color.rgb(15, 15, 18))
            cornerRadius = dp(11).toFloat()
            setStroke(dp(1), Color.rgb(70, 45, 50))
        }
        setPadding(dp(13), dp(11), dp(13), dp(11))
    }

    private fun fieldParams() = LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) }

    private fun folderName(): String {
        val u = prefs.getString("folder_uri", null)?.let(Uri::parse) ?: return "No seleccionada"
        return DocumentFile.fromTreeUri(this, u)?.name ?: "Seleccionada"
    }

    private fun configurationReady(): Boolean =
        !prefs.getString("token", "").isNullOrBlank() &&
        !prefs.getString("channel", "").isNullOrBlank() &&
        (prefs.getString("admin", "0")?.toLongOrNull() ?: 0L) != 0L &&
        !prefs.getString("folder_uri", null).isNullOrBlank()

    private fun save(): Boolean {
        val t = token.text.toString().trim()
        val c = channel.text.toString().trim()
        val a = admin.text.toString().trim()
        if (t.isEmpty() || c.isEmpty() || a.toLongOrNull() == null || a == "0") {
            Toast.makeText(this, "Revisa el token, el canal y el ID numérico.", Toast.LENGTH_LONG).show()
            return false
        }
        prefs.edit().putString("token", t).putString("channel", c).putString("admin", a).apply()
        return true
    }

    @Deprecated("SAF")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 4102 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            contentResolver.takePersistableUriPermission(uri, flags)
            prefs.edit().putString("folder_uri", uri.toString()).apply()
            if (::folder.isInitialized) folder.text = "Carpeta: " + folderName()
        }
    }
}
