package io.github.veritasx1.liburn

import android.content.Context
import org.json.JSONObject
import java.util.Locale

/** German is the source language; English and French come from assets/locale/<code>.json (like LiDio). Placeholders
 *  in braces: tr("{n} MB frei", "n" to 700). */
object Texte {
    private var katalog: Map<String, String> = emptyMap()

    fun laden(context: Context, sprache: String = Locale.getDefault().language) {
        katalog = if (sprache == "de") emptyMap() else runCatching {
            val o = JSONObject(context.assets.open("locale/$sprache.json").bufferedReader().readText())
            o.keys().asSequence().associateWith { o.getString(it) }
        }.getOrDefault(emptyMap())
    }

    fun tr(text: String, vararg werte: Pair<String, Any>): String {
        var s = katalog[text] ?: text
        for ((k, v) in werte) s = s.replace("{$k}", v.toString())
        return s
    }
}

fun tr(text: String, vararg werte: Pair<String, Any>) = Texte.tr(text, *werte)
