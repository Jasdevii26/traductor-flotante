package com.menpareja.traductor

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import org.json.JSONObject
import java.io.File

/** Paquetes de idioma de ML Kit: se descargan una vez y quedan en el teléfono. */
object LanguagePacks {
    private val manager by lazy { RemoteModelManager.getInstance() }
    private fun model(code: String) = TranslateRemoteModel.Builder(code).build()

    /** Español + los 3 idiomas. */
    private val all = listOf(TranslateLanguage.SPANISH) + Lang.values().map { it.mlkit }

    fun downloaded(): Task<Set<String>> =
        manager.getDownloadedModels(TranslateRemoteModel::class.java).continueWith { t ->
            t.result?.map { it.language }?.toSet() ?: emptySet()
        }

    fun isReady(lang: Lang): Task<Boolean> = downloaded().continueWith { t ->
        val set = t.result ?: emptySet()
        TranslateLanguage.SPANISH in set && lang.mlkit in set
    }

    /** Descarga lo que falte. [wifiOnly] para la descarga automática en segundo plano. */
    fun downloadAll(wifiOnly: Boolean): Task<Void> {
        val cond = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
        return Tasks.whenAll(all.map { manager.download(model(it), cond) })
    }
}

/**
 * Memoria de frases ya traducidas, guardada en el teléfono por idioma.
 * Los menús y textos que se repiten aparecen al instante, incluso tras reiniciar.
 */
class PhraseCache(ctx: Context, lang: Lang) {
    private val file = File(ctx.filesDir, "frases-${lang.name.lowercase()}.json")
    private val map = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 3000
    }
    private var dirty = false

    init {
        runCatching {
            if (file.exists()) {
                val o = JSONObject(file.readText())
                o.keys().forEach { k -> map[k] = o.getString(k) }
            }
        }
    }

    @Synchronized operator fun get(k: String): String? = map[k]
    @Synchronized operator fun set(k: String, v: String) { map[k] = v; dirty = true }

    @Synchronized fun save() {
        if (!dirty) return
        runCatching {
            val o = JSONObject()
            map.forEach { (k, v) -> o.put(k, v) }
            file.writeText(o.toString())
            dirty = false
        }
    }
}
