package com.menpareja.traductor

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Escucha el audio que reproducen otras apps (Android 10+) y lo pasa a texto con Vosk, sin internet.
 * Las apps que no permiten la captura (llamadas, Netflix…) simplemente llegan en silencio.
 */
@SuppressLint("MissingPermission")
class AudioCaptioner(
    private val ctx: Context,
    private val projection: MediaProjection,
    private val onStatus: (String) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit
) {
    companion object {
        private const val TAG = "AudioCaptioner"
        private const val RATE = 16000
        private const val MODEL_NAME = "vosk-model-small-es-0.42"
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/$MODEL_NAME.zip"

        fun supported() = Build.VERSION.SDK_INT >= 29
    }

    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        if (running || !supported()) return
        running = true
        thread = Thread({ runLoop() }, "audio").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    private fun modelDir(): File = File(ctx.filesDir, MODEL_NAME)

    /** La primera vez descarga el modelo de español (~40 MB) y lo descomprime. */
    private fun ensureModel(): File? {
        val dir = modelDir()
        if (File(dir, "DONE").exists()) return dir
        onStatus("Descargando reconocimiento de voz (unos 40 MB, solo la primera vez)…")
        return runCatching {
            dir.deleteRecursively()
            val conn = URL(MODEL_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            ZipInputStream(conn.inputStream.buffered()).use { zip ->
                while (running) {
                    val e = zip.nextEntry ?: break
                    // El zip trae una carpeta raíz con el nombre del modelo.
                    val rel = e.name.substringAfter('/', "")
                    if (rel.isEmpty()) continue
                    val out = File(dir, rel)
                    if (!out.canonicalPath.startsWith(dir.canonicalPath)) continue
                    if (e.isDirectory) out.mkdirs()
                    else { out.parentFile?.mkdirs(); out.outputStream().use { zip.copyTo(it) } }
                }
            }
            conn.disconnect()
            if (!running) return null
            File(dir, "DONE").writeText("ok")
            dir
        }.onFailure { Log.w(TAG, "modelo", it); onStatus("No se pudo descargar el reconocimiento de voz. Revisa tu conexión.") }
            .getOrNull()
    }

    private fun runLoop() {
        if (Build.VERSION.SDK_INT < 29) return
        val dir = ensureModel() ?: run { running = false; return }
        var record: AudioRecord? = null
        var model: Model? = null
        var rec: Recognizer? = null
        try {
            model = Model(dir.absolutePath)
            rec = Recognizer(model, RATE.toFloat())
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuf * 2, RATE))
                .setAudioPlaybackCaptureConfig(config)
                .build()
            record.startRecording()
            onStatus("Escuchando el audio de las apps que lo permiten")
            val buf = ShortArray(RATE / 5)
            var lastPartial = ""
            while (running) {
                val n = record.read(buf, 0, buf.size)
                if (n <= 0) continue
                if (rec.acceptWaveForm(buf, n)) {
                    val text = JSONObject(rec.result).optString("text").trim()
                    lastPartial = ""
                    if (text.isNotEmpty()) onFinal(text)
                } else {
                    val p = JSONObject(rec.partialResult).optString("partial").trim()
                    if (p != lastPartial) { lastPartial = p; onPartial(p) }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "audio", t)
            onStatus("No se pudo captar el audio en este teléfono")
        } finally {
            runCatching { record?.stop() }
            runCatching { record?.release() }
            runCatching { rec?.close() }
            runCatching { model?.close() }
            running = false
        }
    }
}
