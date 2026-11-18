package io.github.veritasx1.liburn.kern

/**
 * Card d54b6123 (B7): reading a DVD's UDF file system – camcorder discs: DVD-Video (UDF 1.02 bridge), DVD-VR on DVD-RAM
 * (UDF 2.0), and DVD-R/RW the camcorder did not close (a virtual partition with its VAT). Read only: anchor (256), volume
 * descriptors (partition, logical volume and its maps), the file set, file entries (FE/EFE) with short, long or embedded
 * allocation, directories (file identifiers, 8- or 16-bit names).
 */
class UdfLeser(private val lesen: (Long, Int) -> ByteArray, private val letzterSektor: Long? = null) {

    class Eintrag(val name: String, val ordner: Boolean, val groesse: Long, val zeit: Long,
                  /** (absolute sector, bytes) of the data; a sector −1 = not recorded (reads as zeros) */
                  val extents: List<Pair<Long, Long>>, internal val eingebettet: ByteArray? = null,
                  internal val icb: Pair<Long, Int>? = null)

    private var blockGroesse = 2048
    private val partitionStart = HashMap<Int, Long>()     // partition number → first sector
    private val karten = mutableListOf<Karte>()            // partition reference → map
    private var fsd: Pair<Long, Int> = 0L to 0
    private var vat: LongArray? = null

    private sealed class Karte {
        data class Physisch(val partition: Int) : Karte()
        data class Virtuell(val partition: Int) : Karte()
        /** UDF 2.50 (AVCHD camcorders, Blu-ray): file entries and directories live in the metadata file's space – its
         *  extents (in the physical partition) map a metadata block to a sector. */
        data class Metadaten(val partition: Int, val datei: Long, val spiegel: Long) : Karte() { var extents: List<Pair<Long, Long>> = emptyList() }
    }

    val wurzel: Eintrag
    /** The disc's name (logical volume identifier). */
    var name: String = ""
        private set

    init {
        val anker = lesen(256, 1)
        if (u16(anker, 0) != 2) throw java.io.IOException("Kein UDF (Anker fehlt)")
        val vdsLaenge = u32(anker, 16); val vdsOrt = u32(anker, 20)
        var lvd: ByteArray? = null
        for (i in 0 until (vdsLaenge / 2048).coerceAtMost(64)) {
            val d = lesen(vdsOrt + i, 1)
            when (u16(d, 0)) {
                5 -> partitionStart[u16(d, 22)] = u32(d, 188)
                6 -> if (lvd == null) lvd = d
                8 -> break
            }
        }
        val l = lvd ?: throw java.io.IOException("Kein UDF (logisches Volume fehlt)")
        blockGroesse = u32(l, 212).toInt()
        name = runCatching { val n = l[84 + 127].toInt() and 0xFF; if (n > 1) dName(l, 84, n) else "" }.getOrDefault("").trim()
        fsd = u32(l, 252) to u16(l, 256)
        val anzahl = u32(l, 268).toInt()
        var p = 440
        repeat(anzahl) {
            val typ = l[p].toInt() and 0xFF; val len = l[p + 1].toInt() and 0xFF
            if (typ == 1) karten += Karte.Physisch(u16(l, p + 4))
            else if (typ == 2) {
                val id = String(l, p + 5, 23, Charsets.US_ASCII).trimEnd('\u0000', ' ')
                karten += when {
                    id.startsWith("*UDF Virtual Partition") -> Karte.Virtuell(u16(l, p + 38))
                    id.startsWith("*UDF Metadata Partition") -> Karte.Metadaten(u16(l, p + 38), u32(l, p + 40), u32(l, p + 44))
                    else -> Karte.Physisch(u16(l, p + 38))
                }
            }
            p += len
        }
        if (karten.any { it is Karte.Virtuell }) vat = vatLesen()
        for (k in karten.filterIsInstance<Karte.Metadaten>()) {
            // the metadata file's entry lies in the physical partition (its mirror as a stand-in if the first is unreadable)
            val start = partitionStart[k.partition] ?: 0
            val fe = listOf(k.datei, k.spiegel).firstNotNullOfOrNull { lbn ->
                runCatching { lesen(start + lbn, 1) }.getOrNull()?.takeIf { u16(it, 0) == 261 || u16(it, 0) == 266 }
            } ?: throw java.io.IOException("UDF-Metadaten nicht lesbar")
            k.extents = eintragAus(fe, karten.indexOfFirst { it is Karte.Physisch && it.partition == k.partition }.coerceAtLeast(0), "").extents
        }
        val f = block(fsd.first, fsd.second)
        if (u16(f, 0) != 256) throw java.io.IOException("Kein UDF (File Set fehlt)")
        wurzel = eintrag("", u32(f, 404) to u16(f, 408))
    }

    /** A partition block of partition reference [ref] as an absolute sector. */
    fun sektor(lbn: Long, ref: Int): Long = when (val k = karten.getOrNull(ref) ?: Karte.Physisch(0)) {
        is Karte.Physisch -> (partitionStart[k.partition] ?: 0) + lbn
        is Karte.Virtuell -> (partitionStart[k.partition] ?: 0) + (vat?.getOrNull(lbn.toInt()) ?: lbn)
        is Karte.Metadaten -> {
            var rest = lbn
            var s = -1L
            for ((sek, bytes) in k.extents) {
                val n = (bytes + 2047) / 2048
                if (rest < n) { s = sek + rest; break }
                rest -= n
            }
            if (s < 0) throw java.io.IOException("UDF-Metadatenblock $lbn außerhalb")
            s
        }
    }

    private fun block(lbn: Long, ref: Int) = lesen(sektor(lbn, ref), 1)

    /** UDF 1.5/2.x on a disc not closed: the VAT is the last written block (its file entry, file type 248). */
    private fun vatLesen(): LongArray? {
        val ende = letzterSektor ?: return null
        for (s in ende downTo maxOf(0, ende - 16)) {
            val d = runCatching { lesen(s, 1) }.getOrNull() ?: continue
            val tag = u16(d, 0)
            if ((tag == 261 || tag == 266) && (d[27].toInt() and 0xFF) == 248) {
                val e = eintragAus(d, 0, "VAT")
                val daten = dateiLesen(e)
                // UDF 2.x: a header (length at 0) before the entries; 1.5: the entries, then „*UDF Virtual Alloc Tbl“
                val start = if (tag == 266 || u16(daten, 0) in 152..daten.size) u16(daten, 0) else 0
                val n = (daten.size - start) / 4
                return LongArray(n) { u32(daten, start + it * 4) }
            }
        }
        return null
    }

    private fun eintrag(name: String, icb: Pair<Long, Int>): Eintrag = eintragAus(block(icb.first, icb.second), icb.second, name, icb)

    private fun eintragAus(d: ByteArray, ref: Int, name: String, icb: Pair<Long, Int>? = null): Eintrag {
        val tag = u16(d, 0)
        val erweitert = tag == 266
        if (tag != 261 && !erweitert) throw java.io.IOException("Kein Dateieintrag (Tag $tag)")
        val typ = d[27].toInt() and 0xFF
        val flags = u16(d, 34) and 7
        val laenge = u64(d, 56)
        val zeit = zeit(d, if (erweitert) 92 else 84)                // modification time
        val lEa = u32(d, if (erweitert) 208 else 168).toInt()
        val lAd = u32(d, if (erweitert) 212 else 172).toInt()
        val ad = (if (erweitert) 216 else 176) + lEa
        val ext = mutableListOf<Pair<Long, Long>>()
        var eingebettet: ByteArray? = null
        when (flags) {
            0 -> { var i = 0; while (i + 8 <= lAd) { val l = u32(d, ad + i); i += 8
                    val art = (l ushr 30).toInt(); val n = l and 0x3FFFFFFF
                    if (n == 0L) break
                    if (art == 3) break                                  // continued elsewhere – rare on DVDs
                    ext += (if (art == 0) sektor(u32(d, ad + i - 4), ref) else -1L) to n } }
            1 -> { var i = 0; while (i + 16 <= lAd) { val l = u32(d, ad + i); i += 16
                    val art = (l ushr 30).toInt(); val n = l and 0x3FFFFFFF
                    if (n == 0L) break
                    if (art == 3) break
                    ext += (if (art == 0) sektor(u32(d, ad + i - 12), u16(d, ad + i - 8)) else -1L) to n } }
            3 -> eingebettet = d.copyOfRange(ad, ad + lAd)
        }
        return Eintrag(name, typ == 4, laenge, zeit, ext, eingebettet, icb)
    }

    /** The whole content of a (small) file – directories, IFOs. */
    fun dateiLesen(e: Eintrag): ByteArray {
        e.eingebettet?.let { return it.copyOf(minOf(it.size.toLong(), e.groesse).toInt()) }
        val out = java.io.ByteArrayOutputStream()
        for ((s, n) in e.extents) {
            val bloecke = ((n + 2047) / 2048).toInt()
            val d = if (s < 0) ByteArray(bloecke * 2048) else lesen(s, bloecke)
            out.write(d, 0, minOf(d.size.toLong(), n).toInt())
        }
        val a = out.toByteArray()
        return if (a.size > e.groesse) a.copyOf(e.groesse.toInt()) else a
    }

    /** The entries of a directory (without the parent, without deleted ones). */
    fun kinder(ordner: Eintrag): List<Eintrag> {
        val d = dateiLesen(ordner)
        val aus = mutableListOf<Eintrag>()
        var i = 0
        while (i + 38 <= d.size) {
            if (u16(d, i) != 257) break
            val art = d[i + 18].toInt() and 0xFF
            val lFi = d[i + 19].toInt() and 0xFF
            val lIu = u16(d, i + 36)
            if (art and 0x0C == 0 && lFi > 0) {
                val name = dName(d, i + 38 + lIu, lFi)
                runCatching { eintrag(name, u32(d, i + 24) to u16(d, i + 28)) }.getOrNull()?.let { aus += it }
            }
            i += (38 + lIu + lFi + 3) / 4 * 4
        }
        return aus
    }

    /** A path like „VIDEO_TS/VTS_01_1.VOB“ (case-insensitive), or null. */
    fun finden(pfad: String): Eintrag? {
        var e = wurzel
        for (teil in pfad.split('/').filter { it.isNotEmpty() }) e = kinder(e).firstOrNull { it.name.equals(teil, ignoreCase = true) } ?: return null
        return e
    }

    companion object {
        private fun dName(d: ByteArray, i: Int, n: Int): String = when (d[i].toInt() and 0xFF) {
            16 -> String(d, i + 1, n - 1, Charsets.UTF_16BE)
            else -> String(d, i + 1, n - 1, Charsets.ISO_8859_1)
        }

        private fun zeit(d: ByteArray, i: Int): Long = runCatching {
            java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
                set(u16(d, i + 2), (d[i + 4].toInt() and 0xFF) - 1, d[i + 5].toInt() and 0xFF, d[i + 6].toInt() and 0xFF,
                    d[i + 7].toInt() and 0xFF, d[i + 8].toInt() and 0xFF)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
        }.getOrDefault(0L)

        internal fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
        internal fun u32(b: ByteArray, i: Int): Long = (u16(b, i).toLong()) or (u16(b, i + 2).toLong() shl 16)
        internal fun u64(b: ByteArray, i: Int): Long = u32(b, i) or (u32(b, i + 4) shl 32)
    }
}
