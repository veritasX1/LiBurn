package io.github.veritasx1.liburn.kern

import java.io.InputStream
import java.security.MessageDigest
import java.util.Calendar
import java.util.TimeZone

/**
 * Card 8338b35e (B2) point 2: the file system of a data CD/DVD, made by LiBurn itself – ISO 9660 (level 3: files over
 * 4 GB in several extents), Joliet (long names for Windows/macOS, UCS-2) and Rock Ridge (long names and times for Linux).
 * Streamed block by block straight to the burner: nothing is copied on the phone first.
 *
 * Layout (relative blocks): 0–15 system area, 16 primary descriptor, 17 Joliet descriptor, 18 terminator, the four path
 * tables, the primary directories, the Joliet directories, the files' data, [polster] empty blocks (CD: 150, like
 * genisoimage -pad, so readers' read-ahead does not hit the end). With [startLba] > 0 the image is a further session:
 * every address is absolute, earlier sessions' files ([Datei.alteExtents]) stay where they are.
 */
sealed class Eintrag(val name: String, val geaendert: Long)

class Datei(name: String, val groesse: Long, geaendert: Long, val oeffnen: () -> InputStream,
            /** a file of an earlier session: its extents (absolute block, bytes) – nothing is written for it */
            val alteExtents: List<Pair<Long, Long>>? = null) : Eintrag(name, geaendert)

class Ordner(name: String, geaendert: Long, val kinder: MutableList<Eintrag> = mutableListOf()) : Eintrag(name, geaendert)

class IsoBild(
    private val wurzel: Ordner,
    volume: String,
    private val startLba: Long = 0,
    private val datum: Long = System.currentTimeMillis(),
    private val rockRidge: Boolean = true,
    private val polster: Int = 150,
    /** tests only: a smaller extent limit to try several extents without 4 GB of data (a multiple of 2048) */
    private val extentGrenze: Long = MAX_EXTENT,
    /** Card 98cd85a0: a video DVD – UDF 1.02 beside ISO 9660 (UdfBruecke), the files' data in the order given (VIDEO_TS.IFO,
     *  its VOB, its BUP, then the title sets – the IFOs count sectors from that order). Single session only. */
    private val udf: Boolean = false,
) {
    private val volumeIso = dZeichen(volume.ifBlank { "LIBURN" }, 32)
    private val volumeJoliet = volume.ifBlank { "LiBurn" }.take(16)

    /** A directory of the tree with its records' places, for both name spaces. */
    private inner class Verz(val ordner: Ordner, val eltern: Verz?) {
        val kinder = mutableListOf<Verz>()
        var nummer = 0                 // in the path table (1 = root)
        var nummerJ = 0
        var lba = 0L; var lbaJ = 0L
        var groesse = 0L; var groesseJ = 0L
        val namenIso = mutableMapOf<Eintrag, String>()
        val namenJ = mutableMapOf<Eintrag, String>()
    }

    private val dateiLage = mutableMapOf<Datei, List<Pair<Long, Long>>>()    // absolute extents of new files
    private lateinit var wurzelV: Verz
    private val alle = mutableListOf<Verz>()        // breadth first
    private var pfadGroesse = 0; private var pfadGroesseJ = 0
    private var pfadL = 0L; private var pfadM = 0L; private var pfadLJ = 0L; private var pfadMJ = 0L
    private val neueDateien = mutableListOf<Datei>()

    /** Blocks of this image (what gets written). */
    val bloecke: Long
    private val bruecke: UdfBruecke? = if (udf) UdfBruecke(wurzel, volume.ifBlank { "DVD" }.take(30), datum) else null

    init {
        require(!udf || startLba == 0L) { "UDF nur in der ersten Sitzung" }
        wurzelV = Verz(wurzel, null)
        val schlange = ArrayDeque(listOf(wurzelV))
        while (schlange.isNotEmpty()) {
            val v = schlange.removeFirst()
            alle += v
            namenVergeben(v)
            for (k in v.ordner.kinder.filterIsInstance<Ordner>().sortedBy { v.namenIso[it] }) {
                val kv = Verz(k, v); v.kinder += kv; schlange += kv
            }
        }
        // path table order: by level, then parent number, then name – breadth first by sorted names gives exactly that
        alle.forEachIndexed { i, v -> v.nummer = i + 1 }
        val alleJ = joletOrdnung()
        alleJ.forEachIndexed { i, v -> v.nummerJ = i + 1 }
        pfadGroesse = alle.sumOf { 8 + gerade(bytesIso(it).size) }
        pfadGroesseJ = alleJ.sumOf { 8 + gerade(bytesJ(it).size) }
        var lba = if (bruecke != null) UdfBruecke.PARTITION + bruecke.partitionsBloecke else startLba + 19
        pfadL = lba; lba += bloeckeFuer(pfadGroesse.toLong())
        pfadM = lba; lba += bloeckeFuer(pfadGroesse.toLong())
        pfadLJ = lba; lba += bloeckeFuer(pfadGroesseJ.toLong())
        pfadMJ = lba; lba += bloeckeFuer(pfadGroesseJ.toLong())
        for (v in alle) { v.groesse = verzeichnisGroesse(v, false); v.lba = lba; lba += v.groesse / 2048 }
        for (v in alleJ) { v.groesseJ = verzeichnisGroesse(v, true); v.lbaJ = lba; lba += v.groesseJ / 2048 }
        for (v in alle) for (d in v.ordner.kinder.filterIsInstance<Datei>().let { l -> if (udf) l else l.sortedBy { v.namenIso[it] } }) {
            if (d.alteExtents != null) { dateiLage[d] = d.alteExtents; continue }
            val ext = mutableListOf<Pair<Long, Long>>()
            var rest = d.groesse
            do {
                val teil = minOf(rest, extentGrenze)
                ext += lba to teil
                lba += bloeckeFuer(teil)
                rest -= teil
            } while (rest > 0)
            dateiLage[d] = ext
            neueDateien += d
        }
        bloecke = lba - startLba + polster + (if (bruecke != null) 1 else 0)     // UDF: the anchor again in the last sector
    }

    private fun joletOrdnung(): List<Verz> {
        val aus = mutableListOf<Verz>()
        val q = ArrayDeque(listOf(wurzelV))
        while (q.isNotEmpty()) {
            val v = q.removeFirst(); aus += v
            q += v.kinder.sortedBy { v.namenJ[it.ordner] }
        }
        return aus
    }

    // ---------- names ----------

    private fun namenVergeben(v: Verz) {
        val benutztIso = mutableSetOf<String>()
        val benutztJ = mutableSetOf<String>()
        for (e in v.ordner.kinder.sortedBy { it.name }) {
            v.namenIso[e] = eindeutig(isoName(e), benutztIso, e is Ordner)
            v.namenJ[e] = eindeutigJ(e.name.replace(Regex("[*/:;?\\\\]"), "_"), benutztJ, e is Ordner)
        }
    }

    /** ISO 9660 level 2/3 name: d-characters, at most 30 (plus „;1“ for files). */
    private fun isoName(e: Eintrag): String {
        val n = e.name.uppercase().map { if (it in 'A'..'Z' || it in '0'..'9' || it == '_') it else if (it == '.') '.' else '_' }.joinToString("")
        if (e is Ordner) return n.replace('.', '_').take(30).ifEmpty { "_" }
        val punkt = n.lastIndexOf('.')
        val (stamm, endung) = if (punkt > 0) n.substring(0, punkt).replace('.', '_') to n.substring(punkt + 1).replace('.', '_') else n to ""
        val e3 = endung.take(8)
        val s = stamm.take(30 - e3.length - 1).ifEmpty { "_" }
        return "$s.$e3"
    }

    private fun eindeutig(name: String, benutzt: MutableSet<String>, ordner: Boolean): String {
        var n = name
        var i = 1
        while (n in benutzt) {
            val anhang = "_$i"
            n = if (ordner) name.take(30 - anhang.length) + anhang
            else name.substringBeforeLast('.').take(30 - anhang.length - name.substringAfterLast('.', "").length - 1) + anhang + "." + name.substringAfterLast('.', "")
            i++
        }
        benutzt += n
        return n
    }

    private fun eindeutigJ(name: String, benutzt: MutableSet<String>, ordner: Boolean): String {
        fun kuerzen(s: String, max: Int): String {
            if (s.length <= max) return s
            val p = s.lastIndexOf('.')
            return if (!ordner && p > 0 && s.length - p <= 10) s.substring(0, max - (s.length - p)) + s.substring(p) else s.take(max)
        }
        var n = kuerzen(name.ifEmpty { "_" }, 64)
        var i = 1
        while (n.lowercase() in benutzt) {
            val p = name.lastIndexOf('.')
            n = if (!ordner && p > 0) kuerzen(name.substring(0, p) + " ($i)" + name.substring(p), 64) else kuerzen("$name ($i)", 64)
            i++
        }
        benutzt += n.lowercase()
        return n
    }

    private fun bytesIso(v: Verz): ByteArray =
        if (v.eltern == null) byteArrayOf(0) else v.eltern.namenIso[v.ordner]!!.toByteArray(Charsets.US_ASCII)

    private fun bytesJ(v: Verz): ByteArray = if (v.eltern == null) byteArrayOf(0) else v.eltern.namenJ[v.ordner]!!.toByteArray(Charsets.UTF_16BE)

    // ---------- directory records ----------

    private class Satz(val name: ByteArray, val lba: Long, val laenge: Long, val ordner: Boolean, val zeit: Long,
                       val mehr: Boolean = false, val rr: ByteArray = ByteArray(0))

    /** The records of a directory in ISO order. Before the places are known (sizes) the addresses are 0 – the records'
     *  lengths do not depend on them. */
    private fun saetze(v: Verz, joliet: Boolean): List<Satz> {
        val aus = mutableListOf<Satz>()
        val e = v.eltern ?: v
        val rrPunkt = if (!joliet && rockRidge) (if (v.eltern == null) SP + ER else ByteArray(0)) + rr(null, true, v.ordner.geaendert) else ByteArray(0)
        aus += Satz(byteArrayOf(0), if (joliet) v.lbaJ else v.lba, if (joliet) v.groesseJ else v.groesse, true, v.ordner.geaendert, rr = rrPunkt)
        aus += Satz(byteArrayOf(1), if (joliet) e.lbaJ else e.lba, if (joliet) e.groesseJ else e.groesse, true, e.ordner.geaendert,
            rr = if (!joliet && rockRidge) rr(null, true, e.ordner.geaendert) else ByteArray(0))
        val namen = if (joliet) v.namenJ else v.namenIso
        val sortiert = v.ordner.kinder.map { it to namenBytes(namen[it]!!, it, joliet) }.sortedWith { (_, a), (_, b) -> vergleich(a, b) }
        for ((k, nb) in sortiert) {
            val rrDaten = if (!joliet && rockRidge) rr(k.name, k is Ordner, k.geaendert) else ByteArray(0)
            when (k) {
                is Ordner -> {
                    val kv = v.kinder.first { it.ordner === k }
                    aus += Satz(nb, if (joliet) kv.lbaJ else kv.lba, if (joliet) kv.groesseJ else kv.groesse, true, k.geaendert, rr = rrDaten)
                }
                is Datei -> {
                    val ext = dateiLage[k] ?: List(k.alteExtents?.size ?: maxOf(1L, (k.groesse + extentGrenze - 1) / extentGrenze).toInt()) { 0L to 0L }
                    ext.forEachIndexed { i, (lba, n) ->
                        aus += Satz(nb, lba, n, false, k.geaendert, mehr = i < ext.lastIndex, rr = rrDaten)
                    }
                }
            }
        }
        return aus
    }

    /** ISO 9660 9.3: identifiers compared byte by byte, the shorter padded (with spaces – they sort before every name byte). */
    private fun vergleich(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = if (i < a.size) a[i].toInt() and 0xFF else 0x20
            val y = if (i < b.size) b[i].toInt() and 0xFF else 0x20
            if (x != y) return x - y
        }
        return 0
    }

    private fun namenBytes(n: String, e: Eintrag, joliet: Boolean): ByteArray {
        val s = if (e is Datei) "$n;1" else n
        return if (joliet) s.toByteArray(Charsets.UTF_16BE) else s.toByteArray(Charsets.US_ASCII)
    }

    private fun satzLaenge(s: Satz): Int {
        val n = 33 + s.name.size + (if (s.name.size % 2 == 0) 1 else 0) + s.rr.size
        return n + (n and 1)
    }

    private fun verzeichnisGroesse(v: Verz, joliet: Boolean): Long {
        var bloecke = 1L
        var frei = 2048
        for (s in saetze(v, joliet)) {
            val l = satzLaenge(s)
            if (l > frei) { bloecke++; frei = 2048 }
            frei -= l
        }
        return bloecke * 2048
    }

    private fun satzBytes(s: Satz): ByteArray {
        val l = satzLaenge(s)
        val b = ByteArray(l)
        b[0] = l.toByte()
        beide32(b, 2, s.lba)
        beide32(b, 10, s.laenge)
        zeit7(b, 18, s.zeit)
        b[25] = ((if (s.ordner) 2 else 0) or (if (s.mehr) 0x80 else 0)).toByte()
        beide16(b, 28, 1)
        b[32] = s.name.size.toByte()
        s.name.copyInto(b, 33)
        s.rr.copyInto(b, 33 + s.name.size + (if (s.name.size % 2 == 0) 1 else 0))
        return b
    }

    private fun verzeichnisBloecke(v: Verz, joliet: Boolean): ByteArray {
        val groesse = (if (joliet) v.groesseJ else v.groesse).toInt()
        val d = ByteArray(groesse)
        var pos = 0
        for (s in saetze(v, joliet)) {
            val sb = satzBytes(s)
            if (pos % 2048 + sb.size > 2048) pos = (pos / 2048 + 1) * 2048
            sb.copyInto(d, pos)
            pos += sb.size
        }
        return d
    }

    // ---------- Rock Ridge (SUSP/RRIP 1.09) ----------

    private fun rr(name: String?, ordner: Boolean, zeit: Long): ByteArray {
        val px = ByteArray(36).also {
            it[0] = 'P'.code.toByte(); it[1] = 'X'.code.toByte(); it[2] = 36; it[3] = 1
            beide32(it, 4, if (ordner) 0x416D else 0x8124)            // 040555 / 0100444
            beide32(it, 12, if (ordner) 2 else 1)
        }
        val tf = ByteArray(12).also {
            it[0] = 'T'.code.toByte(); it[1] = 'F'.code.toByte(); it[2] = 12; it[3] = 1; it[4] = 0x02   // modify time
            zeit7(it, 5, zeit)
        }
        if (name == null) return px + tf
        var nb = name.toByteArray(Charsets.UTF_8)
        // a record holds at most 255 bytes: very long names are cut (Joliet keeps 64 characters anyway)
        val max = 255 - 33 - 31 - 1 - 2 - px.size - tf.size - 5
        if (nb.size > max) nb = String(nb, 0, max, Charsets.UTF_8).toByteArray(Charsets.UTF_8).let { if (it.size > max) it.copyOf(max) else it }
        val nm = byteArrayOf('N'.code.toByte(), 'M'.code.toByte(), (5 + nb.size).toByte(), 1, 0) + nb
        return px + tf + nm
    }

    // ---------- descriptors and path tables ----------

    private fun deskriptor(joliet: Boolean): ByteArray {
        val b = ByteArray(2048)
        b[0] = if (joliet) 2 else 1
        "CD001".toByteArray().copyInto(b, 1)
        b[6] = 1
        fun text(pos: Int, len: Int, s: String) {
            if (joliet) {
                val u = s.toByteArray(Charsets.UTF_16BE).take(len - len % 2)
                for (i in 0 until len - 1 step 2) { b[pos + i] = 0; b[pos + i + 1] = 0x20 }
                if (len % 2 == 1) b[pos + len - 1] = 0x20
                u.forEachIndexed { i, x -> b[pos + i] = x }
            } else {
                val a = s.padEnd(len).take(len).toByteArray(Charsets.US_ASCII)
                a.copyInto(b, pos)
            }
        }
        text(8, 32, "")
        if (joliet) text(40, 32, volumeJoliet) else text(40, 32, volumeIso)
        beide32(b, 80, startLba + bloecke)
        if (joliet) { b[88] = '%'.code.toByte(); b[89] = '/'.code.toByte(); b[90] = 'E'.code.toByte() }
        beide16(b, 120, 1); beide16(b, 124, 1); beide16(b, 128, 2048)
        beide32(b, 132, (if (joliet) pfadGroesseJ else pfadGroesse).toLong())
        le32(b, 140, if (joliet) pfadLJ else pfadL)
        be32(b, 148, if (joliet) pfadMJ else pfadM)
        val w = Satz(byteArrayOf(0), if (joliet) wurzelV.lbaJ else wurzelV.lba, if (joliet) wurzelV.groesseJ else wurzelV.groesse, true, wurzel.geaendert)
        satzBytes(w).copyOf(34).copyInto(b, 156)
        text(190, 128, ""); text(318, 128, ""); text(446, 128, "")
        text(574, 128, "LIBURN")
        text(702, 37, ""); text(739, 37, ""); text(776, 37, "")
        zeit17(b, 813, datum); zeit17(b, 830, datum)
        for (i in 847 until 863) b[i] = '0'.code.toByte()
        zeit17(b, 864, datum)
        b[881] = 1
        return b
    }

    private fun pfadTabelle(joliet: Boolean, grossEndian: Boolean): ByteArray {
        val liste = if (joliet) joletOrdnung() else alle
        val out = java.io.ByteArrayOutputStream()
        for (v in liste) {
            val n = if (joliet) bytesJ(v) else bytesIso(v)
            val r = ByteArray(8 + gerade(n.size))
            r[0] = n.size.toByte()
            val lba = if (joliet) v.lbaJ else v.lba
            val eltern = (v.eltern ?: v).let { if (joliet) it.nummerJ else it.nummer }
            if (grossEndian) { be32(r, 2, lba); r[6] = (eltern shr 8).toByte(); r[7] = eltern.toByte() }
            else { le32(r, 2, lba); r[6] = eltern.toByte(); r[7] = (eltern shr 8).toByte() }
            n.copyInto(r, 8)
            out.write(r)
        }
        val d = out.toByteArray()
        return d.copyOf(bloeckeFuer(d.size.toLong()).toInt() * 2048)
    }

    // ---------- writing ----------

    /** Hands the image out in pieces of whole blocks, in order (the burner writes them as they come). The SHA-256 of
     *  everything handed out is returned – the read-back compares with it. */
    fun schreiben(senke: (ByteArray) -> Unit): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        val raus: (ByteArray) -> Unit = { sha.update(it); senke(it) }
        raus(ByteArray(16 * 2048))
        raus(deskriptor(false))
        raus(deskriptor(true))
        raus(ByteArray(2048).also { it[0] = 0xFF.toByte(); "CD001".toByteArray().copyInto(it, 1); it[6] = 1 })
        val udfBloecke = bruecke?.bloecke({ dateiLage[it]!! }, startLba + bloecke)
        if (bruecke != null) for (s in 19L until UdfBruecke.PARTITION + bruecke.partitionsBloecke) raus(udfBloecke!![s] ?: ByteArray(2048))
        raus(pfadTabelle(false, false)); raus(pfadTabelle(false, true))
        raus(pfadTabelle(true, false)); raus(pfadTabelle(true, true))
        for (v in alle) raus(verzeichnisBloecke(v, false))
        for (v in joletOrdnung()) raus(verzeichnisBloecke(v, true))
        val puffer = ByteArray(STUECK)
        for (d in neueDateien) {
            var noch = d.groesse
            d.oeffnen().use { ein ->
                while (noch > 0) {
                    val soll = minOf(noch, STUECK.toLong()).toInt()
                    var gelesen = 0
                    while (gelesen < soll) {
                        val r = ein.read(puffer, gelesen, soll - gelesen)
                        if (r < 0) throw java.io.IOException("Datei „${d.name}“ ist kürzer geworden")
                        gelesen += r
                    }
                    noch -= soll
                    val ganz = if (noch == 0L) bloeckeFuer(soll.toLong()).toInt() * 2048 else soll
                    raus(if (ganz == soll) puffer.copyOf(soll) else puffer.copyOf(ganz).also { it.fill(0, soll, ganz) })
                }
            }
            // each extent but the last fills whole blocks (MAX_EXTENT is a multiple of 2048), so the file stays aligned
        }
        if (polster > 0) raus(ByteArray(polster * 2048))
        if (bruecke != null) raus(udfBloecke!![startLba + bloecke - 1]!!)
        return sha.digest()
    }

    companion object {
        /** The largest extent: 4 GiB − 2048 (ISO 9660 level 3: larger files in several). */
        const val MAX_EXTENT = 0xFFFFF800L
        const val STUECK = 64 * 2048
        private val SP = byteArrayOf('S'.code.toByte(), 'P'.code.toByte(), 7, 1, 0xBE.toByte(), 0xEF.toByte(), 0)
        /** Extension reference: without it Linux takes Joliet instead of Rock Ridge when both are there. */
        private val ER = byteArrayOf('E'.code.toByte(), 'R'.code.toByte(), 18, 1, 10, 0, 0, 1) + "RRIP_1991A".toByteArray(Charsets.US_ASCII)

        fun bloeckeFuer(bytes: Long) = (bytes + 2047) / 2048
        private fun gerade(n: Int) = n + (n and 1)

        fun dZeichen(s: String, max: Int) =
            s.uppercase().map { if (it in 'A'..'Z' || it in '0'..'9' || it == '_') it else '_' }.joinToString("").take(max)

        private fun le32(b: ByteArray, i: Int, v: Long) { for (k in 0..3) b[i + k] = (v shr (8 * k)).toByte() }
        private fun be32(b: ByteArray, i: Int, v: Long) { for (k in 0..3) b[i + k] = (v shr (8 * (3 - k))).toByte() }
        private fun beide32(b: ByteArray, i: Int, v: Long) { le32(b, i, v); be32(b, i + 4, v) }
        private fun beide32(b: ByteArray, i: Int, v: Int) = beide32(b, i, v.toLong())
        private fun beide16(b: ByteArray, i: Int, v: Int) { b[i] = v.toByte(); b[i + 1] = (v shr 8).toByte(); b[i + 2] = (v shr 8).toByte(); b[i + 3] = v.toByte() }

        private fun utc(ms: Long) = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = ms }

        private fun zeit7(b: ByteArray, i: Int, ms: Long) {
            val c = utc(ms)
            b[i] = (c.get(Calendar.YEAR) - 1900).toByte(); b[i + 1] = (c.get(Calendar.MONTH) + 1).toByte()
            b[i + 2] = c.get(Calendar.DAY_OF_MONTH).toByte(); b[i + 3] = c.get(Calendar.HOUR_OF_DAY).toByte()
            b[i + 4] = c.get(Calendar.MINUTE).toByte(); b[i + 5] = c.get(Calendar.SECOND).toByte(); b[i + 6] = 0
        }

        private fun zeit17(b: ByteArray, i: Int, ms: Long) {
            val c = utc(ms)
            "%04d%02d%02d%02d%02d%02d%02d".format(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND), c.get(Calendar.MILLISECOND) / 10)
                .toByteArray(Charsets.US_ASCII).copyInto(b, i)
            b[i + 16] = 0
        }
    }
}
