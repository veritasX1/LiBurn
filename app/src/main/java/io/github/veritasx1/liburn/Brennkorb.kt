package io.github.veritasx1.liburn

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.github.veritasx1.liburn.kern.Datei
import io.github.veritasx1.liburn.kern.Ordner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Card 3134a49e (B6, Olaf: „ja, mit brennkorb klingt gut“): photos, videos and files shared to LiBurn are collected and
 * burned in one go later. A share's permission ends with the sharing – so the basket keeps copies in the app's own
 * storage until they are on the disc (then they are deleted).
 */
class KorbEintrag(val name: String, val datei: File, val groesse: Long, val dazu: Long)

class Brennkorb(context: Context) {
    private val prefs = context.getSharedPreferences("brennkorb", Context.MODE_PRIVATE)
    /** Olaf 18.11.: „brennkorb soll man selber benennen können“ – the disc's name, kept until changed (empty: today's date). */
    var name by androidx.compose.runtime.mutableStateOf(prefs.getString("name", "") ?: "")
        private set

    fun benennen(n: String) { name = n.take(32); prefs.edit().putString("name", name).apply() }
    private val ordner = File(context.getExternalFilesDir(null) ?: context.filesDir, "brennkorb").apply { mkdirs() }
    private val liste = File(ordner, "korb.json")
    val eintraege = mutableStateListOf<KorbEintrag>()

    init {
        runCatching {
            val a = JSONArray(liste.readText())
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val f = File(o.getString("datei"))
                if (f.exists()) eintraege += KorbEintrag(o.getString("name"), f, f.length(), o.optLong("dazu"))
            }
        }
    }

    val groesse get() = eintraege.sumOf { it.groesse }

    private fun sichern() {
        val a = JSONArray()
        for (e in eintraege) a.put(JSONObject().put("name", e.name).put("datei", e.datei.path).put("dazu", e.dazu))
        liste.writeText(a.toString())
    }

    /** Copies a shared item into the basket (on the reading thread); [fortschritt] gets the bytes copied. */
    fun aufnehmen(context: Context, uri: Uri, name: String, fortschritt: (Long) -> Unit = {}): KorbEintrag {
        val ziel = File(ordner, "${System.currentTimeMillis()}-${name.replace('/', '_')}")
        var n = 0L
        context.contentResolver.openInputStream(uri)?.use { ein ->
            ziel.outputStream().use { aus ->
                val puffer = ByteArray(256 * 1024)
                while (true) {
                    val r = ein.read(puffer)
                    if (r < 0) break
                    aus.write(puffer, 0, r)
                    n += r
                    fortschritt(n)
                }
            }
        } ?: throw java.io.IOException(tr("„{name}“ lässt sich nicht öffnen.", "name" to name))
        return KorbEintrag(eindeutig(name), ziel, n, System.currentTimeMillis())
    }

    fun dazu(e: KorbEintrag) { eintraege += e; sichern() }

    fun entfernen(e: KorbEintrag) { eintraege.remove(e); e.datei.delete(); sichern() }

    /** After a good burn: what was on the disc goes. */
    fun gebrannt(welche: List<KorbEintrag>) { welche.forEach { eintraege.remove(it); it.datei.delete() }; sichern() }

    private fun eindeutig(name: String): String {
        val vorhanden = eintraege.map { it.name.lowercase() }.toSet()
        if (name.lowercase() !in vorhanden) return name
        val p = name.lastIndexOf('.')
        var i = 2
        while (true) {
            val n = if (p > 0) "${name.substring(0, p)} ($i)${name.substring(p)}" else "$name ($i)"
            if (n.lowercase() !in vorhanden) return n
            i++
        }
    }

    fun wurzel(welche: List<KorbEintrag> = eintraege.toList()): Ordner =
        Ordner("", System.currentTimeMillis(), welche.map { e -> Datei(e.name, e.groesse, e.datei.lastModified(), { e.datei.inputStream() }) }.toMutableList())
}
