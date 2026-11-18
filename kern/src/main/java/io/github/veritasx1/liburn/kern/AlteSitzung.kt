package io.github.veritasx1.liburn.kern

/**
 * Card 8338b35e point 3 („Mehrsitzung“): a further session must show the files of the earlier ones too. Reads the last
 * session's directory tree (Joliet when there, else ISO 9660 with Rock Ridge names) – the files stay where they are on
 * the disc, the new session's directories point at them ([Datei.alteExtents]).
 */
object AlteSitzung {
    /** [lesen](lba, blocks) reads from the disc; [start] = first block of the last session. Null when there is no ISO 9660. */
    fun lesen(lesen: (Long, Int) -> ByteArray, start: Long): Ordner? {
        var joliet: ByteArray? = null
        var primaer: ByteArray? = null
        for (i in 16 until 32) {
            val d = lesen(start + i, 1)
            if (String(d, 1, 5, Charsets.US_ASCII) != "CD001") return primaer?.let { wurzel(lesen, it, false) }
            when (d[0].toInt() and 0xFF) {
                1 -> primaer = d
                2 -> if (d[88] == '%'.code.toByte() && d[89] == '/'.code.toByte()) joliet = d
                0xFF -> break
            }
        }
        return when {
            joliet != null -> wurzel(lesen, joliet, true)
            primaer != null -> wurzel(lesen, primaer, false)
            else -> null
        }
    }

    private fun wurzel(lesen: (Long, Int) -> ByteArray, deskriptor: ByteArray, joliet: Boolean): Ordner {
        val lba = le32(deskriptor, 156 + 2)
        val laenge = le32(deskriptor, 156 + 10)
        val o = Ordner("", System.currentTimeMillis())
        verzeichnis(lesen, lba, laenge, joliet, o, 0)
        return o
    }

    private class Satz(val name: String, val lba: Long, val laenge: Long, val ordner: Boolean, val mehr: Boolean, val zeit: Long)

    private fun verzeichnis(lesen: (Long, Int) -> ByteArray, lba: Long, laenge: Long, joliet: Boolean, ziel: Ordner, tiefe: Int) {
        if (tiefe > 64) return
        val d = lesen(lba, ((laenge + 2047) / 2048).toInt())
        val saetze = mutableListOf<Satz>()
        var pos = 0
        while (pos < minOf(d.size.toLong(), laenge).toInt()) {
            val l = d[pos].toInt() and 0xFF
            if (l == 0) { pos = (pos / 2048 + 1) * 2048; continue }
            val nl = d[pos + 32].toInt() and 0xFF
            val nb = d.copyOfRange(pos + 33, pos + 33 + nl)
            val flags = d[pos + 25].toInt()
            if (!(nl == 1 && (nb[0].toInt() == 0 || nb[0].toInt() == 1))) {
                val name = if (joliet) String(nb, Charsets.UTF_16BE) else rrName(d, pos, l, nl) ?: String(nb, Charsets.US_ASCII)
                saetze += Satz(name.substringBefore(';').removeSuffix(if (!joliet && (flags and 2) == 0) "." else "\u0000"),
                    le32(d, pos + 2), le32(d, pos + 10), (flags and 2) != 0, (flags and 0x80) != 0, zeit(d, pos + 18))
            }
            pos += l
        }
        var i = 0
        while (i < saetze.size) {
            val s = saetze[i]
            if (s.ordner) {
                val k = Ordner(s.name, s.zeit)
                verzeichnis(lesen, s.lba, s.laenge, joliet, k, tiefe + 1)
                ziel.kinder += k
                i++
            } else {
                val ext = mutableListOf(s.lba to s.laenge)
                var j = i
                while (saetze[j].mehr && j + 1 < saetze.size) { j++; ext += saetze[j].lba to saetze[j].laenge }
                ziel.kinder += Datei(s.name, ext.sumOf { it.second }, s.zeit, { throw IllegalStateException("liegt schon auf der Scheibe") }, ext)
                i = j + 1
            }
        }
    }

    /** The Rock Ridge NM entry of a record, if any. */
    private fun rrName(d: ByteArray, pos: Int, l: Int, nl: Int): String? {
        var i = pos + 33 + nl + (if (nl % 2 == 0) 1 else 0)
        val ende = pos + l
        val sb = StringBuilder()
        while (i + 4 <= ende) {
            val len = d[i + 2].toInt() and 0xFF
            if (len < 4) break
            if (d[i] == 'N'.code.toByte() && d[i + 1] == 'M'.code.toByte()) sb.append(String(d, i + 5, len - 5, Charsets.UTF_8))
            i += len
        }
        return sb.toString().ifEmpty { null }
    }

    private fun zeit(d: ByteArray, i: Int): Long = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
        set(1900 + (d[i].toInt() and 0xFF), (d[i + 1].toInt() and 0xFF) - 1, d[i + 2].toInt() and 0xFF, d[i + 3].toInt() and 0xFF,
            d[i + 4].toInt() and 0xFF, d[i + 5].toInt() and 0xFF)
        set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun le32(b: ByteArray, i: Int): Long =
        (b[i].toLong() and 0xFF) or ((b[i + 1].toLong() and 0xFF) shl 8) or ((b[i + 2].toLong() and 0xFF) shl 16) or ((b[i + 3].toLong() and 0xFF) shl 24)

    /** Joins the old tree and the new files: new ones win by name (case-insensitive like Joliet), folders are merged. */
    fun zusammenfuehren(alt: Ordner, neu: Ordner): Ordner {
        val aus = Ordner(neu.name, neu.geaendert)
        val nachName = linkedMapOf<String, Eintrag>()
        for (k in alt.kinder) nachName[k.name.lowercase()] = k
        for (k in neu.kinder) {
            val vorher = nachName[k.name.lowercase()]
            nachName[k.name.lowercase()] = if (vorher is Ordner && k is Ordner) zusammenfuehren(vorher, k) else k
        }
        aus.kinder += nachName.values
        return aus
    }
}
