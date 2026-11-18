package io.github.veritasx1.liburn.kern

import java.io.InputStream
import java.io.OutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Card 458a0baf (B10): opening an encrypted disc again on the phone – a 7z archive with AES-256 (as [SiebenZip] writes it,
 * also 7-Zip's own „store“ archives with encrypted names). [lesen] gives bytes from a position; the wrong password is
 * told by [FalschesPasswort] (the header's CRC).
 */
class SiebenZipLeser(private val lesen: (Long, Int) -> ByteArray, passwort: String) {

    class FalschesPasswort : Exception("Das Passwort stimmt nicht.")

    class Datei(val pfad: String, val ordner: Boolean, val groesse: Long, val zeit: Long)

    private class Coder(val id: ByteArray, val eigenschaften: ByteArray)
    private class Strom(val packPos: Long, val packGroesse: Long, val coder: List<Coder>, val roh: Long, val crc: Long?)

    val dateien: List<Datei>
    private val daten: Strom?
    private val pw = passwort

    init {
        val start = lesen(0, 32)
        if (!(start[0] == '7'.code.toByte() && start[1] == 'z'.code.toByte() && (start[2].toInt() and 0xFF) == 0xBC))
            throw java.io.IOException("Kein 7z-Archiv")
        val nhOrt = le(start, 12, 8); val nhLaenge = le(start, 20, 8)
        var kopf = lesen(32 + nhOrt, nhLaenge.toInt())
        if (kopf[0].toInt() == 0x17) {
            val z = Z(kopf, 1)
            val s = stromInfo(z).first
            kopf = entpacken(s)
            if (s.crc != null && SiebenZip.crc(kopf) != s.crc) throw FalschesPasswort()
        }
        val z = Z(kopf, 0)
        if (z.byte() != 0x01) throw java.io.IOException("7z-Kopf unbekannt")
        var strom: Strom? = null
        var unterGroessen = listOf<Long>()
        val liste = mutableListOf<Datei>()
        while (true) {
            when (z.byte()) {
                0x00 -> break
                0x04 -> { val (s, u) = stromInfo(z); strom = s; unterGroessen = u }
                0x05 -> liste += dateiListe(z, unterGroessen)
                else -> throw java.io.IOException("7z-Kopf unbekannt")
            }
        }
        daten = strom
        dateien = liste
    }

    private fun le(d: ByteArray, i: Int, n: Int): Long { var v = 0L; for (k in n - 1 downTo 0) v = (v shl 8) or (d[i + k].toLong() and 0xFF); return v }

    private class Z(val d: ByteArray, var i: Int) {
        fun byte() = d[i++].toInt() and 0xFF
        fun bytes(n: Int) = d.copyOfRange(i, i + n).also { i += n }
        fun u32(): Long { var v = 0L; for (k in 0 until 4) v = v or ((d[i + k].toLong() and 0xFF) shl (8 * k)); i += 4; return v }
        fun u64(): Long { var v = 0L; for (k in 0 until 8) v = v or ((d[i + k].toLong() and 0xFF) shl (8 * k)); i += 8; return v }
        fun zahl(): Long {
            val erst = byte(); var maske = 0x80; var v = 0L
            for (n in 0 until 8) {
                if (erst and maske == 0) return v or ((erst and (maske - 1)).toLong() shl (8 * n))
                v = v or (byte().toLong() shl (8 * n)); maske = maske ushr 1
            }
            return v
        }
    }

    /** StreamsInfo: PackInfo, UnPackInfo (one folder, one coder – no compression) and SubStreamsInfo (the files' sizes). */
    private fun stromInfo(z: Z): Pair<Strom, List<Long>> {
        var packPos = 0L; var packGroesse = 0L; var coder = listOf<Coder>(); var roh = 0L; var crc: Long? = null
        var groessen: List<Long>? = null
        while (true) {
            when (z.byte()) {
                0x00 -> return Strom(packPos, packGroesse, coder, roh, crc) to (groessen ?: listOf(roh))
                0x06 -> {
                    packPos = z.zahl(); val n = z.zahl().toInt()
                    while (true) when (z.byte()) {
                        0x00 -> break
                        0x09 -> { packGroesse = z.zahl(); repeat(n - 1) { z.zahl() } }
                        0x0A -> { if (z.byte() == 0) throw java.io.IOException("7z: CRC-Liste"); repeat(n) { z.u32() } }
                        else -> throw java.io.IOException("7z: PackInfo")
                    }
                }
                0x07 -> {
                    if (z.byte() != 0x0B) throw java.io.IOException("7z: Folder")
                    if (z.zahl() != 1L || z.byte() != 0) throw java.io.IOException("7z: mehrere Folder")
                    val nCoder = z.zahl().toInt()
                    coder = (0 until nCoder).map {
                        val f = z.byte()
                        val id = z.bytes(f and 0x0F)
                        if (f and 0x10 != 0) throw java.io.IOException("7z: komplexe Coder")
                        Coder(id, if (f and 0x20 != 0) z.bytes(z.zahl().toInt()) else ByteArray(0))
                    }
                    if (nCoder > 1) throw java.io.IOException("Dieses 7z-Archiv ist gepackt – LiBurn öffnet nur ungepackte.")
                    while (true) when (z.byte()) {
                        0x00 -> break
                        0x0C -> roh = z.zahl()
                        0x0A -> { z.byte(); crc = z.u32() }
                        else -> throw java.io.IOException("7z: UnPackInfo")
                    }
                }
                0x08 -> {
                    var anzahl = 1
                    while (true) when (z.byte()) {
                        0x00 -> break
                        0x0D -> anzahl = z.zahl().toInt()
                        0x09 -> { val teil = (0 until anzahl - 1).map { z.zahl() }; groessen = teil + (roh - teil.sum()) }
                        0x0A -> { if (z.byte() == 0) throw java.io.IOException("7z: CRC-Liste"); repeat(anzahl) { z.u32() } }
                        else -> throw java.io.IOException("7z: SubStreamsInfo")
                    }
                    if (groessen == null) groessen = if (anzahl == 1) listOf(roh) else emptyList()
                }
                else -> throw java.io.IOException("7z: StreamsInfo")
            }
        }
    }

    private fun dateiListe(z: Z, groessen: List<Long>): List<Datei> {
        val n = z.zahl().toInt()
        var leer = BooleanArray(n); var leereDatei = BooleanArray(0)
        var namen = List(n) { "" }; var zeiten = LongArray(n)
        var attrib = LongArray(n)
        fun bits(d: ByteArray, anzahl: Int) = BooleanArray(anzahl) { (d[it / 8].toInt() and (0x80 ushr (it % 8))) != 0 }
        while (true) {
            val typ = z.byte()
            if (typ == 0x00) break
            val laenge = z.zahl().toInt()
            val d = z.bytes(laenge)
            when (typ) {
                0x0E -> leer = bits(d, n)
                0x0F -> leereDatei = bits(d, leer.count { it })
                0x11 -> { val s = String(d, 1, d.size - 1, Charsets.UTF_16LE); namen = s.split('\u0000').take(n) }
                0x14 -> { val t = Z(d, 2); for (k in 0 until n) zeiten[k] = (t.u64() - 116_444_736_000_000_000L) / 10_000 }
                0x15 -> { val t = Z(d, 2); for (k in 0 until n) attrib[k] = t.u32() }
                else -> Unit
            }
        }
        var e = 0; var s = 0
        return (0 until n).map { k ->
            if (leer[k]) {
                val istDatei = leereDatei.getOrElse(e++) { false }
                Datei(namen[k].replace('\\', '/'), !istDatei && (attrib[k] and 0x10L != 0L || !istDatei), 0, zeiten[k])
            } else Datei(namen[k].replace('\\', '/'), false, groessen[s++], zeiten[k])
        }
    }

    private fun cipher(c: Coder): Cipher {
        if (!c.id.contentEquals(byteArrayOf(0x06, 0xF1.toByte(), 0x07, 0x01))) throw java.io.IOException("Dieses 7z-Archiv ist nicht mit AES verschlüsselt.")
        val p = c.eigenschaften
        val zyklen = p[0].toInt() and 0x3F
        val salzLaenge = (if (p[0].toInt() and 0x80 != 0) 1 else 0) + ((p[1].toInt() and 0xFF) ushr 4)
        val ivLaenge = (if (p[0].toInt() and 0x40 != 0) 1 else 0) + (p[1].toInt() and 0x0F)
        val salz = p.copyOfRange(2, 2 + salzLaenge)
        val iv = p.copyOfRange(2 + salzLaenge, 2 + salzLaenge + ivLaenge).copyOf(16)
        val k = SiebenZip.schluessel(pw, salz, zyklen)
        return Cipher.getInstance("AES/CBC/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), IvParameterSpec(iv)) }
    }

    private fun entpacken(s: Strom): ByteArray = cipher(s.coder.single()).doFinal(lesen(32 + s.packPos, s.packGroesse.toInt())).copyOf(s.roh.toInt())

    /** All files in order: [ziel] gets each file and its content stream (folders and empty files with an empty stream). */
    fun auspacken(fortschritt: (Long) -> Unit = {}, ziel: (Datei, InputStream) -> Unit) {
        val s = daten
        val c = s?.let { cipher(it.coder.single()) }
        var pos = 0L                       // in the packed stream
        var klar = ByteArray(0); var kp = 0
        var fertig = 0L
        fun nachfuellen() {
            val n = minOf(1L shl 20, s!!.packGroesse - pos).toInt()
            val d = lesen(32 + s.packPos + pos, n); pos += n
            klar = if (pos >= s.packGroesse) c!!.doFinal(d) else c!!.update(d) ?: ByteArray(0); kp = 0
        }
        for (d in dateien) {
            if (d.ordner || d.groesse == 0L) { ziel(d, ByteArray(0).inputStream()); continue }
            var rest = d.groesse
            val ein = object : InputStream() {
                override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (rest == 0L) return -1
                    while (kp >= klar.size) nachfuellen()
                    val k = minOf(len.toLong(), rest, (klar.size - kp).toLong()).toInt()
                    System.arraycopy(klar, kp, b, off, k); kp += k; rest -= k; fertig += k; fortschritt(fertig)
                    return k
                }
            }
            ziel(d, ein)
            while (ein.read(ByteArray(64 * 1024)) >= 0) Unit     // what the caller did not read
        }
    }

    companion object {
        /** [SiebenZip.kennung] of an archive, read without the password. */
        fun kennung(lesen: (Long, Int) -> ByteArray): String {
            val s = lesen(0, 32)
            fun le(i: Int, n: Int): Long { var v = 0L; for (k in n - 1 downTo 0) v = (v shl 8) or (s[i + k].toLong() and 0xFF); return v }
            return SiebenZip.kennung(lesen(32 + le(12, 8), le(20, 8).toInt()))
        }

        /** Copies a file of the archive into [aus]. */
        fun kopieren(ein: InputStream, aus: OutputStream) = ein.copyTo(aus, 1 shl 20)
    }
}
