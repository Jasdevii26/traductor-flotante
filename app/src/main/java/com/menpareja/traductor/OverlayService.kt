package com.menpareja.traductor

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.math.abs

/**
 * Corazón de la app: graba la pantalla, lee el texto (OCR), lo traduce
 * y dibuja la traducción debajo del original. Vive mientras el botón del panel está encendido.
 */
class OverlayService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_PAUSE = "pause"
        const val ACTION_LISTEN = "listen"
        const val ACTION_STOP = "stop"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "traductor"
        private const val NOTIF_ID = 7
        private const val TICK_MS = 800L
        private const val TAG = "Traductor"

        @Volatile var running = false
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var worker: HandlerThread
    private lateinit var workHandler: Handler
    private lateinit var wm: WindowManager

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var screenW = 0
    private var screenH = 0
    private var dpi = 0

    private var overlay: OverlayView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var bubble: LinearLayout? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleMain: TextView? = null
    private var bubbleMenu: LinearLayout? = null
    private var pauseButton: Button? = null
    private var listenModeButton: Button? = null
    private var audioButton: Button? = null
    private var captioner: AudioCaptioner? = null
    private val clearCaption = Runnable { overlay?.setCaption("", null, null) }

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var translator: Translator? = null
    @Volatile private var modelReady = false
    private var cache: PhraseCache? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private lateinit var lang: Lang
    @Volatile private var paused = false
    @Volatile private var listenMode = false
    @Volatile private var busy = false
    @Volatile private var generation = 0
    private var current: List<OverlayItem> = emptyList()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
        worker = HandlerThread("captura").also { it.start() }
        workHandler = Handler(worker.looper)
        lang = Prefs.lang(this)
        tts = TextToSpeech(this) { status -> ttsReady = status == TextToSpeech.SUCCESS }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_PAUSE -> togglePause()
            ACTION_LISTEN -> speakAll()
            ACTION_STOP -> stopSelf()
        }
        return START_NOT_STICKY
    }

    // ---------- Arranque ----------

    private fun start(intent: Intent) {
        if (running) return
        createChannel()
        // Android exige que el servicio esté en primer plano ANTES de usar el permiso de grabación.
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, buildNotification())
        }
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            else intent.getParcelableExtra(EXTRA_DATA)
        if (data == null) { stopSelf(); return }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = runCatching { mpm.getMediaProjection(code, data) }.getOrNull()
        if (mp == null) { stopSelf(); return }
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { stopSelf() } }
        }, main)

        running = true
        TranslatorTileService.requestRefresh(this)
        try {
            setupCapture()
        } catch (e: Exception) {
            Log.w(TAG, "captura", e)
            toast("No se pudo empezar a grabar la pantalla: ${e.javaClass.simpleName}")
            stopSelf(); return
        }
        try {
            addOverlay()
            addBubble()
        } catch (e: Exception) {
            Log.w(TAG, "overlay", e)
            toast("Android no deja a Traductor mostrarse sobre otras apps. Revisa ese permiso en Ajustes > Apps > Traductor.")
            stopSelf(); return
        }
        prepareTranslator()
        workHandler.postDelayed(tick, TICK_MS)
    }

    // ---------- Subtítulos del audio ----------

    private fun toggleAudio() {
        toggleMenu(false)
        if (captioner != null) {
            captioner?.stop(); captioner = null
            main.removeCallbacks(clearCaption); overlay?.setCaption("", null, null)
            audioButton?.text = "Subtítulos del audio: no"
            return
        }
        if (!AudioCaptioner.supported()) { toast("Los subtítulos del audio necesitan Android 10 o superior"); return }
        if (!Perms.canRecordAudio(this)) {
            toast("Abre Traductor y toca \"Permitir captar audio\"")
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val mp = projection ?: return
        captioner = AudioCaptioner(this, mp,
            onStatus = { toast(it) },
            onPartial = { p -> main.post { showCaption(p, null) } },
            onFinal = { f -> main.post { translateCaption(f) } }
        ).also { it.start() }
        audioButton?.text = "Subtítulos del audio: sí"
    }

    private fun showCaption(original: String, translated: String?) {
        if (paused || original.isBlank()) return
        overlay?.setCaption(original, translated, if (translated != null && lang == Lang.ZH) pinyin(translated) else null)
        main.removeCallbacks(clearCaption)
        main.postDelayed(clearCaption, 8000)
    }

    private fun translateCaption(text: String) {
        val t = translator
        if (t == null || !modelReady) { showCaption(text, null); return }
        showCaption(text, null)
        t.translate(text).addOnSuccessListener { tr -> showCaption(text, tr) }
    }

    private fun readScreenSize() {
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            screenW = b.width(); screenH = b.height()
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(dm)
            screenW = dm.widthPixels; screenH = dm.heightPixels
        }
        dpi = resources.displayMetrics.densityDpi
    }

    @SuppressLint("WrongConstant")
    private fun setupCapture() {
        readScreenSize()
        val r = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        reader = r
        virtualDisplay = projection?.createVirtualDisplay(
            "traductor", screenW, screenH, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, workHandler
        )
    }

    /** Al girar el teléfono (muchos juegos van en horizontal) rehacemos la captura con el nuevo tamaño. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!running) return
        workHandler.post {
            val oldW = screenW
            readScreenSize()
            if (oldW == screenW) return@post
            val old = reader
            @SuppressLint("WrongConstant")
            val r = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
            reader = r
            virtualDisplay?.resize(screenW, screenH, dpi)
            virtualDisplay?.surface = r.surface
            old?.close()
            main.post { current = emptyList(); overlay?.setItems(current) }
        }
    }

    private fun prepareTranslator() {
        translator?.close()
        modelReady = false
        cache?.save()
        cache = PhraseCache(this, lang)
        val t = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.SPANISH)
                .setTargetLanguage(lang.mlkit)
                .build()
        )
        translator = t
        val wanted = lang
        LanguagePacks.isReady(lang).addOnCompleteListener { r ->
            if (wanted != lang) return@addOnCompleteListener
            if (r.isSuccessful && r.result == true) {
                modelReady = true   // ya está en el teléfono: nada que esperar
                return@addOnCompleteListener
            }
            toast("Descargando ${lang.label.lowercase()} (solo esta vez, unos 30 MB)…")
            t.downloadModelIfNeeded(DownloadConditions.Builder().build())
                .addOnSuccessListener { if (wanted == lang) { modelReady = true; toast("Listo: traduciendo a ${lang.label.lowercase()}") } }
                .addOnFailureListener { toast("No se pudo descargar el idioma. Revisa tu conexión.") }
        }
    }

    // ---------- Bucle: capturar, leer, traducir ----------

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            try { captureOnce() } catch (e: Exception) { Log.w(TAG, "captura", e) }
            workHandler.postDelayed(this, TICK_MS)
        }
    }

    private fun captureOnce() {
        if (paused || busy || !modelReady || listenMode) return
        val image = reader?.acquireLatestImage() ?: return
        val bmp: Bitmap
        try {
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowPadding = plane.rowStride - pixelStride * image.width
            val full = Bitmap.createBitmap(image.width + rowPadding / pixelStride, image.height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(plane.buffer)
            bmp = if (rowPadding == 0) full else Bitmap.createBitmap(full, 0, 0, image.width, image.height)
        } finally {
            image.close()
        }
        busy = true
        val gen = ++generation
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { text ->
                val ownTexts = current.map { it.translated }.toHashSet()
                val blocks = text.textBlocks.mapNotNull { b ->
                    val box = b.boundingBox ?: return@mapNotNull null
                    val clean = b.text.replace('\n', ' ').trim()
                    if (clean.length < 2 || clean.none { it.isLetter() } || clean in ownTexts) null
                    else Triple(box, b.lines.size, clean)
                }
                translateAll(gen, blocks)
            }
            .addOnFailureListener { busy = false }
    }

    private fun translateAll(gen: Int, blocks: List<Triple<Rect, Int, String>>) {
        val t = translator
        if (t == null || blocks.isEmpty()) {
            busy = false
            if (blocks.isEmpty()) { current = emptyList(); overlay?.setItems(current) }
            return
        }
        val c = cache
        // Primero, al instante, lo que ya conocemos.
        val known = blocks.mapNotNull { (box, lines, src) ->
            val tr = c?.get(src) ?: return@mapNotNull null
            if (sameText(tr, src)) null else OverlayItem(box, lines, src, tr, if (lang == Lang.ZH) pinyin(tr) else null)
        }
        if (known.size == blocks.size || known.isNotEmpty()) { current = known; overlay?.setItems(known) }
        if (known.size == blocks.size) { busy = false; return }
        val tasks: List<Task<String>> = blocks.map { (_, _, src) ->
            c?.get(src)?.let { Tasks.forResult(it) } ?: t.translate(src).addOnSuccessListener { c?.set(src, it) }
        }
        Tasks.whenAllComplete(tasks).addOnCompleteListener {
            busy = false
            if (gen != generation || paused) return@addOnCompleteListener
            val items = blocks.mapIndexedNotNull { i, (box, lines, src) ->
                val tr = tasks[i].takeIf { it.isSuccessful }?.result ?: return@mapIndexedNotNull null
                if (sameText(tr, src)) return@mapIndexedNotNull null   // nombres propios, números: no hace falta
                OverlayItem(box, lines, src, tr, if (lang == Lang.ZH) pinyin(tr) else null)
            }
            current = items
            overlay?.setItems(items)
        }
    }

    private fun sameText(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

    private fun pinyin(zh: String): String? =
        if (Build.VERSION.SDK_INT >= 29) runCatching {
            android.icu.text.Transliterator.getInstance("Han-Latin").transliterate(zh)
        }.getOrNull() else null

    // ---------- Capa de traducciones ----------

    private fun overlayType() = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun addOverlay() {
        val v = OverlayView(this)
        v.onItemTapped = { item -> speak(item.translated); v.highlight(item); main.postDelayed({ v.highlight(null) }, 2500) }
        v.onOutsideTapped = { setListenMode(false) }
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            baseOverlayFlags() or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) {
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        wm.addView(v, p)
        overlay = v
        overlayParams = p
    }

    /**
     * FLAG_SECURE hace que nuestras propias cajitas no salgan en la grabación,
     * así no intentamos traducir nuestras traducciones.
     */
    private fun baseOverlayFlags() =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_SECURE

    private fun setListenMode(on: Boolean) {
        listenMode = on
        val v = overlay ?: return
        val p = overlayParams ?: return
        p.flags = if (on) baseOverlayFlags() else baseOverlayFlags() or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        wm.updateViewLayout(v, p)
        listenModeButton?.text = if (on) "Salir de tocar para escuchar" else "Tocar para escuchar"
        if (on) toast("Toca una traducción para oírla. Toca fuera para volver.")
    }

    // ---------- Burbuja flotante ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble() {
        val d = resources.displayMetrics.density
        fun dp(x: Int) = (x * d).toInt()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        val circle = TextView(this).apply {
            text = lang.code
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#2457D6")) }
            elevation = dp(6).toFloat()
            contentDescription = "Menú del traductor"
        }
        root.addView(circle, LinearLayout.LayoutParams(dp(52), dp(52)))

        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(Color.WHITE) }
            elevation = dp(8).toFloat()
            visibility = View.GONE
        }
        val langRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        Lang.values().forEach { l ->
            langRow.addView(Button(this).apply {
                text = l.code
                setOnClickListener { changeLang(l) }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        menu.addView(langRow)
        audioButton = Button(this).apply { text = "Subtítulos del audio: no"; setOnClickListener { toggleAudio() } }
        menu.addView(audioButton)
        listenModeButton = Button(this).apply { text = "Tocar para escuchar"; setOnClickListener { setListenMode(!listenMode); toggleMenu(false) } }
        menu.addView(listenModeButton)
        menu.addView(Button(this).apply { text = "Escuchar todo"; setOnClickListener { speakAll() } })
        pauseButton = Button(this).apply { text = "Pausar"; setOnClickListener { togglePause() } }
        menu.addView(pauseButton)
        menu.addView(Button(this).apply { text = "Apagar"; setOnClickListener { stopSelf() } })
        root.addView(menu, LinearLayout.LayoutParams(dp(230), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.END
        p.x = dp(8)
        p.y = (resources.displayMetrics.heightPixels * 0.35).toInt()

        // Arrastrar la burbuja arriba/abajo; un toque corto abre el menú.
        var downY = 0f; var startY = 0; var moved = false
        circle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downY = e.rawY; startY = p.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - downY
                    if (abs(dy) > dp(8)) moved = true
                    if (moved) { p.y = (startY + dy).toInt().coerceAtLeast(0); wm.updateViewLayout(root, p) }
                }
                MotionEvent.ACTION_UP -> if (!moved) toggleMenu(menu.visibility != View.VISIBLE)
            }
            true
        }
        wm.addView(root, p)
        bubble = root; bubbleParams = p; bubbleMain = circle; bubbleMenu = menu
    }

    private fun toggleMenu(show: Boolean) { bubbleMenu?.visibility = if (show) View.VISIBLE else View.GONE }

    private fun changeLang(l: Lang) {
        if (l == lang) { toggleMenu(false); return }
        lang = l
        Prefs.setLang(this, l)
        bubbleMain?.text = l.code
        current = emptyList(); overlay?.setItems(current)
        generation++
        prepareTranslator()
        updateNotification()
        TranslatorTileService.requestRefresh(this)
        toggleMenu(false)
    }

    private fun togglePause() {
        paused = !paused
        cache?.save()
        if (paused) { current = emptyList(); overlay?.setItems(current); generation++ }
        pauseButton?.text = if (paused) "Reanudar" else "Pausar"
        (bubbleMain?.background as? GradientDrawable)?.setColor(Color.parseColor(if (paused) "#6B7075" else "#2457D6"))
        updateNotification()
    }

    // ---------- Voz ----------

    private fun speak(text: String) {
        val t = tts ?: return
        if (!ttsReady) { toast("La voz aún no está lista"); return }
        val res = t.setLanguage(lang.locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            toast("Tu teléfono no tiene voz en ${lang.label.lowercase()}. Instálala en Ajustes > Texto a voz.")
            return
        }
        t.setSpeechRate(0.9f)
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "tr")
    }

    private fun speakAll() {
        if (current.isEmpty()) { toast("No hay traducciones en pantalla"); return }
        val ordered = current.sortedWith(compareBy({ it.source.top }, { it.source.left }))
        speak(ordered.joinToString(". ") { it.translated })
    }

    // ---------- Notificación ----------

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Traductor activo", NotificationManager.IMPORTANCE_LOW))
    }

    private fun action(act: String, req: Int): PendingIntent =
        PendingIntent.getService(this, req, Intent(this, OverlayService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val status = if (paused) "En pausa · ${lang.label}" else "Traduciendo a ${lang.label.lowercase()}"
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("Traductor activo")
            .setContentText(status)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, if (paused) "Reanudar" else "Pausar", action(ACTION_PAUSE, 1)).build())
            .addAction(Notification.Action.Builder(null, "Escuchar todo", action(ACTION_LISTEN, 2)).build())
            .addAction(Notification.Action.Builder(null, "Apagar", action(ACTION_STOP, 3)).build())
            .build()
    }

    private fun updateNotification() {
        if (!running) return
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
    }

    private fun toast(msg: String) = main.post { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }

    // ---------- Apagado ----------

    override fun onDestroy() {
        running = false
        captioner?.stop(); captioner = null
        main.removeCallbacks(clearCaption)
        workHandler.removeCallbacksAndMessages(null)
        runCatching { overlay?.let { wm.removeView(it) } }
        runCatching { bubble?.let { wm.removeView(it) } }
        overlay = null; bubble = null
        runCatching { virtualDisplay?.release() }
        runCatching { reader?.close() }
        runCatching { projection?.stop() }
        projection = null
        cache?.save()
        translator?.close()
        recognizer.close()
        tts?.shutdown()
        worker.quitSafely()
        TranslatorTileService.requestRefresh(this)
        super.onDestroy()
    }
}
