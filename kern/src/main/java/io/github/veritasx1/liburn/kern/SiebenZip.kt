package io.github.veritasx1.liburn.kern

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Card 458a0baf (B10, Olaf 18.11.: „kann ich gebrannte dvds und cds eigentlich mit einem passwort schützen?“ – „dann
 * hätte ich gerne noch die möglichkeit die medien zu verschlüsseln“): the files as one 7z archive with AES-256, the names
 * encrypted too (encoded header) – 7-Zip (Windows/Linux), Keka (Mac) and LiBurn open it with the password.
 *
 * Written without compression (photos and videos do not get smaller) and as a stream: every size is known before the
 * first byte – the archive's length too, so it can go onto the disc like any other file. The key: SHA-256 over 2^19 rounds
 * of salt + password (UTF-16LE) + counter, as 7-Zip does; AES-256-CBC with a random IV per stream. A wrong password is
 * noticed by the header's CRC.
 */
class SiebenZip(private val wurzel: Ordner, passwort: String, private val zufall: SecureRandom = SecureRandom()) {

    private class Teil(val pfad: String, val ordner: Boolean, val groesse: Long, val zeit: Long, val oeffnen: (() -> InputStream)?)

    private val eintraege = mutableListOf<Teil>().also { sammeln(wurzel, "", it) }
    private val salz = ByteArray(16).also(zufall::nextBytes)
    private val schluessel = schluessel(passwort, salz, ZYKLEN)
    private val ivDaten = ByteArray(16).also(zufall::nextBytes)
    private val ivKopf = ByteArray(16).also(zufall::nextBytes)

    private val datenRoh = eintraege.filter { !it.ordner && it.groesse > 0 }.sumOf { it.groesse }
    private val datenGepackt = (datenRoh + 15) / 16 * 16
    private val kopf: ByteArray = kopfVerschluesselt()
    private val naechster: ByteArray = naechsterKopf()

    /** Tells this archive apart without its password (the encoded header holds the random salt and IV) – for the
     *  password kept behind the fingerprint. */
    val kennung: String = kennung(naechster)

    /** The archive's length in bytes. */
    val groesse: Long = 32 + datenGepackt + kopf.size + naechster.size

    private fun sammeln(o: Ordner, pfad: String, aus: MutableList<Teil>) {
        for (k in o.kinder) {
            val p = if (pfad.isEmpty()) k.name else "$pfad/${k.name}"
            when (k) {
                is Ordner -> { aus += Teil(p, true, 0, k.geaendert, null); sammeln(k, p, aus) }
                is Datei -> aus += Teil(p, false, k.groesse, k.geaendert, k.oeffnen)
                else -> Unit
            }
        }
    }

    private fun aesEigenschaften(iv: ByteArray) = byteArrayOf(
        (ZYKLEN or 0x80 or 0x40).toByte(),                 // cycles, salt and IV present
        (((salz.size - 1) shl 4) or (iv.size - 1)).toByte()) + salz + iv

    /** The plain header: one folder (AES), the files' sizes as sub-streams, names, times, attributes. */
    private fun kopfKlar(): ByteArray = Puffer().apply {
        val mitDaten = eintraege.filter { !it.ordner && it.groesse > 0 }
        byte(0x01)
        if (mitDaten.isNotEmpty()) {
            byte(0x04)
            byte(0x06); zahl(0); zahl(1); byte(0x09); zahl(datenGepackt); byte(0x00)
            byte(0x07); byte(0x0B); zahl(1); byte(0)
            coder(aesEigenschaften(ivDaten))
            byte(0x0C); zahl(datenRoh); byte(0x00)
            byte(0x08); byte(0x0D); zahl(mitDaten.size.toLong())
            if (mitDaten.size > 1) { byte(0x09); mitDaten.dropLast(1).forEach { zahl(it.groesse) } }
            byte(0x00)
            byte(0x00)
        }
        byte(0x05); zahl(eintraege.size.toLong())
        val leer = eintraege.map { it.ordner || it.groesse == 0L }
        if (leer.any { it }) {
            eigenschaft(0x0E, bits(leer))
            val leereDateien = eintraege.filterIndexed { i, _ -> leer[i] }.map { !it.ordner }
            if (leereDateien.any { it }) eigenschaft(0x0F, bits(leereDateien))
        }
        eigenschaft(0x11, Puffer().apply { byte(0); eintraege.forEach { e -> bytes(e.pfad.toByteArray(Charsets.UTF_16LE)); bytes(byteArrayOf(0, 0)) } }.fertig())
        eigenschaft(0x14, Puffer().apply { byte(1); byte(0); eintraege.forEach { e -> u64(e.zeit * 10_000 + 116_444_736_000_000_000L) } }.fertig())
        eigenschaft(0x15, Puffer().apply { byte(1); byte(0); eintraege.forEach { e -> u32(if (e.ordner) 0x10 or (0x41ED shl 16) or 0x8000 else 0x20 or (0x81A4 shl 16) or 0x8000) } }.fertig())
        byte(0x00)
        byte(0x00)
    }.fertig()

    private fun kopfVerschluesselt(): ByteArray = aes(kopfKlar().let { it.copyOf((it.size + 15) / 16 * 16) }, ivKopf)

    /** The header 7-Zip reads first: „encoded header“ – where the encrypted header lies, how to decrypt it, its CRC. */
    private fun naechsterKopf(): ByteArray {
        val klar = kopfKlar()
        return Puffer().apply {
            byte(0x17)
            byte(0x06); zahl(datenGepackt); zahl(1); byte(0x09); zahl(kopf.size.toLong()); byte(0x00)
            byte(0x07); byte(0x0B); zahl(1); byte(0)
            coder(aesEigenschaften(ivKopf))
            byte(0x0C); zahl(klar.size.toLong())
            byte(0x0A); byte(1); u32(crc(klar).toInt())
            byte(0x00)
            byte(0x00)
        }.fertig()
    }

    private fun Puffer.coder(eigenschaften: ByteArray) {
        zahl(1)                                            // one coder
        byte(0x24); bytes(byteArrayOf(0x06, 0xF1.toByte(), 0x07, 0x01))   // 4-byte id, with properties: 7zAES
        zahl(eigenschaften.size.toLong()); bytes(eigenschaften)
    }

    private fun Puffer.eigenschaft(id: Int, daten: ByteArray) { byte(id); zahl(daten.size.toLong()); bytes(daten) }

    private fun bits(b: List<Boolean>): ByteArray {
        val a = ByteArray((b.size + 7) / 8)
        b.forEachIndexed { i, v -> if (v) a[i / 8] = (a[i / 8].toInt() or (0x80 ushr (i % 8))).toByte() }
        return a
    }

    private fun aes(d: ByteArray, iv: ByteArray): ByteArray =
        Cipher.getInstance("AES/CBC/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(schluessel, "AES"), IvParameterSpec(iv)) }.doFinal(d)

    private fun startKopf(): ByteArray {
        val rest = Puffer().apply { u64(datenGepackt + kopf.size); u64(naechster.size.toLong()); u32(crc(naechster).toInt()) }.fertig()
        return byteArrayOf('7'.code.toByte(), 'z'.code.toByte(), 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C, 0, 4) +
            Puffer().apply { u32(crc(rest).toInt()) }.fertig() + rest
    }

    /** The whole archive as a stream: start header, the files encrypted one after the other, the headers. */
    fun oeffnen(): InputStream {
        val dateien = eintraege.filter { !it.ordner && it.groesse > 0 }
        val klar = object : InputStream() {
            private var i = 0
            private var aktuell: InputStream? = null
            private var rest = 0L
            override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                while (true) {
                    if (aktuell == null) {
                        if (i >= dateien.size) return -1
                        aktuell = dateien[i].oeffnen!!(); rest = dateien[i].groesse; i++
                    }
                    if (rest == 0L) { aktuell!!.close(); aktuell = null; continue }
                    val n = aktuell!!.read(b, off, minOf(len.toLong(), rest).toInt())
                    if (n < 0) throw java.io.IOException("Eine Datei ist kürzer als angegeben")
                    rest -= n
                    return n
                }
            }
            override fun close() { aktuell?.close() }
        }
        val verschluesselt = object : InputStream() {
            private val c = Cipher.getInstance("AES/CBC/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(schluessel, "AES"), IvParameterSpec(ivDaten)) }
            private var puffer = ByteArray(0); private var pos = 0; private var ende = false; private var gelesen = 0L
            override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                while (pos >= puffer.size) {
                    if (ende) return -1
                    val roh = ByteArray(256 * 1024)
                    var n = 0
                    while (n < roh.size) { val r = klar.read(roh, n, roh.size - n); if (r < 0) break; n += r }
                    gelesen += n
                    if (n < roh.size || gelesen == datenRoh) {
                        ende = true
                        val ganz = (n + 15) / 16 * 16
                        puffer = c.doFinal(roh.copyOf(ganz))
                    } else puffer = c.update(roh, 0, n) ?: ByteArray(0)
                    pos = 0
                }
                val k = minOf(len, puffer.size - pos)
                System.arraycopy(puffer, pos, b, off, k); pos += k
                return k
            }
            override fun close() = klar.close()
        }
        val teile = java.util.Collections.enumeration(listOf(startKopf().inputStream(), if (datenRoh > 0) verschluesselt else ByteArray(0).inputStream(),
            kopf.inputStream(), naechster.inputStream()))
        return SequenceInputStream(teile)
    }

    /** As a file for the disc. */
    fun alsDatei(name: String, zeit: Long) = Datei(name, groesse, zeit, ::oeffnen)

    private class Puffer {
        private val o = ByteArrayOutputStream()
        fun byte(b: Int) = o.write(b)
        fun bytes(b: ByteArray) = o.write(b)
        fun u32(v: Int) { for (i in 0 until 4) o.write((v ushr (8 * i)) and 0xFF) }
        fun u64(v: Long) { for (i in 0 until 8) o.write(((v ushr (8 * i)) and 0xFF).toInt()) }
        /** 7z's NUMBER: the first byte's leading ones say how many bytes follow. */
        fun zahl(v: Long) {
            var erst = 0; var maske = 0x80; var i = 0
            while (i < 8) {
                if (v < (1L shl (7 * (i + 1)))) { erst = erst or (v ushr (8 * i)).toInt(); break }
                erst = erst or maske; maske = maske ushr 1; i++
            }
            o.write(erst and 0xFF)
            for (j in 0 until i) o.write(((v ushr (8 * j)) and 0xFF).toInt())
        }
        fun fertig(): ByteArray = o.toByteArray()
    }

    companion object {
        const val ZYKLEN = 19

        fun crc(d: ByteArray): Long = CRC32().apply { update(d) }.value

        fun kennung(naechsterKopf: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(naechsterKopf).take(16).joinToString("") { "%02x".format(it) }

        /** 7-Zip's key: SHA-256 over 2^[zyklen] times (salt, password UTF-16LE, 64-bit counter). */
        fun schluessel(passwort: String, salz: ByteArray, zyklen: Int): ByteArray {
            val sha = MessageDigest.getInstance("SHA-256")
            val pw = passwort.toByteArray(Charsets.UTF_16LE)
            val zaehler = ByteArray(8)
            for (r in 0L until (1L shl zyklen)) {
                sha.update(salz); sha.update(pw); sha.update(zaehler)
                for (k in 0 until 8) { zaehler[k]++; if (zaehler[k].toInt() != 0) break }
            }
            return sha.digest()
        }
    }
}
