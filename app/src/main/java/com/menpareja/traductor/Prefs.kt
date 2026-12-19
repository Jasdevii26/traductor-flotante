package com.menpareja.traductor

import android.content.Context
import com.google.mlkit.nl.translate.TranslateLanguage
import java.util.Locale

/** Idioma que se está aprendiendo. El texto de la pantalla se asume en español. */
enum class Lang(val code: String, val label: String, val mlkit: String, val locale: Locale) {
    PT("PT", "Portugués", TranslateLanguage.PORTUGUESE, Locale("pt", "BR")),
    IT("IT", "Italiano", TranslateLanguage.ITALIAN, Locale.ITALIAN),
    ZH("ZH", "Mandarín", TranslateLanguage.CHINESE, Locale.SIMPLIFIED_CHINESE);
}

object Prefs {
    private const val FILE = "traductor"
    private const val KEY_LANG = "lang"

    fun lang(ctx: Context): Lang {
        val v = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_LANG, Lang.IT.name)
        return runCatching { Lang.valueOf(v!!) }.getOrDefault(Lang.IT)
    }

    fun setLang(ctx: Context, lang: Lang) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_LANG, lang.name).apply()
    }
}
