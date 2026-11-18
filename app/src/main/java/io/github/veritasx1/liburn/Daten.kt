package io.github.veritasx1.liburn

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.documentfile.provider.DocumentFile
import io.github.veritasx1.liburn.kern.Abbild
import io.github.veritasx1.liburn.kern.Datei
import io.github.veritasx1.liburn.kern.Eintrag
import io.github.veritasx1.liburn.kern.Medium
import io.github.veritasx1.liburn.kern.Ordner
import java.security.MessageDigest

/** Card 8338b35e point 1: what goes onto the data disc – files and folders from the system's file picker (no storage
 *  permission), each already read into the tree the image is made from. */
class Wahl(val name: String, val ordner: Boolean, val groesse: Long, val anzahl: Int, val eintrag: Eintrag, val uri: Uri = Uri.EMPTY)

class DatenProjekt {
    val eintraege = mutableStateListOf<Wahl>()
    var name by mutableStateOf("")
    /** Folders being read (a big folder takes a moment – the row shows it moving). */
    var liest by mutableStateOf(0)

    val groesse get() = eintraege.sumOf { it.groesse }

    /** The disc's root: everything chosen, names made unique the way the file picker would show them. */
    fun wurzel(): Ordner {
        val o = Ordner("", System.currentTimeMillis())
        o.kinder += eintraege.map { it.eintrag }
        return o
    }
}

object Quellen {
    fun datei(c: Context, uri: Uri): Wahl? {
        var name = uri.lastPathSegment ?: "Datei"
        var groesse = -1L
        c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { k ->
            if (k.moveToFirst()) {
                k.getString(0)?.let { name = it }
                if (!k.isNull(1)) groesse = k.getLong(1)
            }
        }
        if (groesse < 0) return null
        val geaendert = DocumentFile.fromSingleUri(c, uri)?.lastModified()?.takeIf { it > 0 } ?: System.currentTimeMillis()
        val d = Datei(name, groesse, geaendert, { c.contentResolver.openInputStream(uri) ?: throw java.io.IOException("„$name“ lässt sich nicht öffnen") })
        return Wahl(name, false, groesse, 1, d, uri)
    }

    /** A whole folder with everything inside (tree URI). */
    fun ordner(c: Context, baum: Uri): Wahl? {
        val wurzel = DocumentFile.fromTreeUri(c, baum) ?: return null
        var groesse = 0L
        var anzahl = 0
        fun lesen(df: DocumentFile, tiefe: Int): Eintrag? {
            val name = df.name ?: return null
            return if (df.isDirectory) {
                val o = Ordner(name, df.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis())
                if (tiefe < 32) for (k in df.listFiles()) lesen(k, tiefe + 1)?.let { o.kinder += it }
                o
            } else {
                val n = df.length()
                groesse += n; anzahl++
                val uri = df.uri
                Datei(name, n, df.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis(),
                    { c.contentResolver.openInputStream(uri) ?: throw java.io.IOException("„$name“ lässt sich nicht öffnen") })
            }
        }
        val e = lesen(wurzel, 0) ?: return null
        return Wahl(e.name, true, groesse, anzahl, e)
    }

    /** An ISO file as it is (B2 point 5), filled up to whole blocks. */
    fun isoAbbild(c: Context, uri: Uri): Pair<String, Abbild>? {
        val w = datei(c, uri) ?: return null
        val bloecke = (w.groesse + 2047) / 2048
        return w.name to Abbild(bloecke) { senke ->
            val sha = MessageDigest.getInstance("SHA-256")
            val puffer = ByteArray(64 * 2048)
            var noch = w.groesse
            (w.eintrag as Datei).oeffnen().use { ein ->
                while (noch > 0) {
                    val soll = minOf(noch, puffer.size.toLong()).toInt()
                    var n = 0
                    while (n < soll) {
                        val r = ein.read(puffer, n, soll - n)
                        if (r < 0) throw java.io.IOException("Die ISO-Datei ist kürzer als angegeben")
                        n += r
                    }
                    noch -= soll
                    val ganz = ((soll + 2047) / 2048) * 2048
                    val stueck = if (ganz == soll) puffer.copyOf(soll) else puffer.copyOf(ganz).also { it.fill(0, soll, ganz) }
                    sha.update(stueck); senke(stueck)
                }
            }
            sha.digest()
        }
    }
}

/** Nominal sizes when no disc is in (CD 80 min, DVD single and double layer). */
object Platz {
    const val CD = 359_847L
    const val DVD = 2_295_104L
    const val DVD_DL = 4_173_824L

    /** What fits on the inserted disc in blocks, or null (none, or closed). Overwritable discs: their whole size. */
    fun frei(m: Medium?): Long? = when {
        m == null -> null
        m.profil in setOf(0x1A, 0x13, 0x12) -> maxOf(m.freieBloecke, m.belegteBloecke).takeIf { it > 0 } ?: DVD
        m.freieBloecke > 0 -> m.freieBloecke
        else -> null
    }
}
