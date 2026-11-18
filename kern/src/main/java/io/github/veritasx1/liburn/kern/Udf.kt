package io.github.veritasx1.liburn.kern

import java.util.Calendar
import java.util.TimeZone

/**
 * Card 98cd85a0 (B4) point 4: a video DVD is read through UDF by every DVD player – so beside ISO 9660 the image gets a UDF
 * 1.02 file system (the „UDF/ISO bridge“ of mkisofs -dvd-video). Both point at the same file data; only the directories
 * and file entries exist twice.
 *
 * Fixed places (2048-byte sectors): 16–18 ISO descriptors, 19–21 the volume recognition sequence (BEA01, NSR02, TEA01),
 * 32–37 the main volume descriptor sequence, 48–53 its reserve copy, 64–65 the logical volume integrity descriptor, 256
 * the anchor (again in the last sector), from 257 the partition: file set descriptor, its terminator, then file entries
 * and directories. The ISO 9660 structures and the files' data follow behind (IsoBild with udf = true).
 */
class UdfBruecke(private val wurzel: Ordner, private val volume: String, private val datum: Long) {

    private class Knoten(val eintrag: Eintrag, val eltern: Knoten?) {
        val kinder = mutableListOf<Knoten>()
        var fe = 0L                    // partition block of the file entry
        var fids = 0L                  // partition block of the directory's identifiers
        var fidLaenge = 0
        val id = laufend++
        companion object { var laufend = 16L }
    }

    private val knoten = mutableListOf<Knoten>()
    private val wurzelK: Knoten
    /** Blocks from sector 257 on that UDF needs (the ISO structures start behind). */
    val partitionsBloecke: Long

    init {
        Knoten.laufend = 16L
        fun bauen(e: Eintrag, eltern: Knoten?): Knoten {
            val k = Knoten(e, eltern)
            knoten += k
            if (e is Ordner) e.kinder.forEach { k.kinder += bauen(it, k) }
            return k
        }
        wurzelK = bauen(wurzel, null)
        var lbn = 2L                                     // 0 file set descriptor, 1 its terminator
        for (k in knoten) {
            k.fe = lbn++
            if (k.eintrag is Ordner) {
                k.fidLaenge = fidLaenge(null) + k.kinder.sumOf { fidLaenge(it.eintrag.name) }
                k.fids = lbn
                lbn += (k.fidLaenge + 2047) / 2048
            }
        }
        partitionsBloecke = lbn
    }

    /** The sectors UDF writes (19 … 256 + its partition blocks, and the last sector), given where the files lie and how
     *  long the whole image is. */
    fun bloecke(lage: (Datei) -> List<Pair<Long, Long>>, gesamt: Long): Map<Long, ByteArray> {
        val aus = HashMap<Long, ByteArray>()
        fun vrs(id: String) = ByteArray(2048).also { it[0] = 0; id.toByteArray().copyInto(it, 1); it[6] = 1 }
        aus[19] = vrs("BEA01"); aus[20] = vrs("NSR02"); aus[21] = vrs("TEA01")
        val partLaenge = gesamt - PARTITION
        for ((start, reserve) in listOf(32L to false, 48L to true)) {
            aus[start] = pvd(start); aus[start + 1] = iuvd(start + 1); aus[start + 2] = pd(start + 2, partLaenge)
            aus[start + 3] = lvd(start + 3); aus[start + 4] = usd(start + 4); aus[start + 5] = tag(8, start + 5, ByteArray(2048), 0)
            if (reserve) Unit
        }
        aus[64] = lvid(partLaenge)
        aus[65] = tag(8, 65, ByteArray(2048), 0)
        aus[256] = avdp(256)
        aus[gesamt - 1] = avdp(gesamt - 1)
        aus[PARTITION] = fsd()
        aus[PARTITION + 1] = tag(8, 1, ByteArray(2048), 0)
        for (k in knoten) {
            aus[PARTITION + k.fe] = fe(k, lage)
            if (k.eintrag is Ordner) {
                val d = fidBloecke(k)
                for (i in 0 until d.size / 2048) aus[PARTITION + k.fids + i] = d.copyOfRange(i * 2048, i * 2048 + 2048)
            }
        }
        return aus
    }

    // ---------- descriptors ----------

    private fun avdp(ort: Long) = ByteArray(2048).also {
        le32(it, 16, 6 * 2048L); le32(it, 20, 32)               // main volume descriptor sequence
        le32(it, 24, 6 * 2048L); le32(it, 28, 48)               // reserve
        tag(2, ort, it, 512 - 16)
    }

    private fun pvd(ort: Long) = ByteArray(2048).also {
        le32(it, 16, 1)                                          // descriptor sequence number
        le32(it, 20, 0)                                          // primary volume descriptor number
        dstring(volume, 32).copyInto(it, 24)
        le16(it, 56, 1); le16(it, 58, 1); le16(it, 60, 2); le16(it, 62, 2); le32(it, 64, 1); le32(it, 68, 1)
        dstring(("%08X".format(datum / 1000)) + " " + volume, 128).copyInto(it, 72)
        zeichensatz().copyInto(it, 200); zeichensatz().copyInto(it, 264)
        regid("*LiBurn", byteArrayOf()).copyInto(it, 344)       // application id
        zeit(datum).copyInto(it, 376)
        regid("*LiBurn", byteArrayOf()).copyInto(it, 388)       // implementation id
        tag(1, ort, it, 512 - 16)
    }

    private fun iuvd(ort: Long) = ByteArray(2048).also {
        le32(it, 16, 2)
        regid("*UDF LV Info", byteArrayOf(0x02, 0x01)).copyInto(it, 20)
        zeichensatz().copyInto(it, 52)
        dstring(volume, 128).copyInto(it, 116)
        regid("*LiBurn", byteArrayOf()).copyInto(it, 352)
        tag(4, ort, it, 512 - 16)
    }

    private fun pd(ort: Long, laenge: Long) = ByteArray(2048).also {
        le32(it, 16, 3)
        le16(it, 20, 1)                                          // allocated
        le16(it, 22, 0)                                          // partition number
        regid("+NSR02", byteArrayOf()).copyInto(it, 24)
        le32(it, 184, 1)                                         // access type: read only
        le32(it, 188, PARTITION); le32(it, 192, laenge)
        regid("*LiBurn", byteArrayOf()).copyInto(it, 196)
        tag(5, ort, it, 512 - 16)
    }

    private fun lvd(ort: Long) = ByteArray(2048).also {
        le32(it, 16, 4)
        zeichensatz().copyInto(it, 20)
        dstring(volume, 128).copyInto(it, 84)
        le32(it, 212, 2048)
        regid("*OSTA UDF Compliant", byteArrayOf(0x02, 0x01, 0x03)).copyInto(it, 216)
        le32(it, 248, 2048); le32(it, 252, 0); le16(it, 256, 0)  // the file set descriptor (long_ad)
        le32(it, 264, 6); le32(it, 268, 1)                       // map table length, 1 partition map
        regid("*LiBurn", byteArrayOf()).copyInto(it, 272)
        le32(it, 432, 2 * 2048L); le32(it, 436, 64)              // integrity sequence
        it[440] = 1; it[441] = 6; le16(it, 442, 1); le16(it, 444, 0)   // type 1 map: volume 1, partition 0
        tag(6, ort, it, 446 - 16)
    }

    private fun usd(ort: Long) = ByteArray(2048).also { le32(it, 16, 5); tag(7, ort, it, 24 - 16) }

    private fun lvid(laenge: Long) = ByteArray(2048).also {
        zeit(datum).copyInto(it, 16)
        le32(it, 28, 1)                                          // close
        le32(it, 40, 0); le32(it, 44, 0)                         // next integrity extent: none
        le32(it, 48, Knoten.laufend + 1); le32(it, 52, 0)        // next unique id
        le32(it, 72, 1); le32(it, 76, 46)                        // partitions, implementation use length
        le32(it, 80, 0)                                          // free space
        le32(it, 84, laenge)                                     // size
        regid("*LiBurn", byteArrayOf()).copyInto(it, 88)
        le32(it, 120, knoten.count { it.eintrag is Datei }.toLong()); le32(it, 124, knoten.count { it.eintrag is Ordner }.toLong() - 1)
        le16(it, 128, 0x0102); le16(it, 130, 0x0102); le16(it, 132, 0x0102)
        tag(9, 64, it, 134 - 16)
    }

    private fun fsd() = ByteArray(2048).also {
        zeit(datum).copyInto(it, 16)
        le16(it, 28, 3); le16(it, 30, 3); le32(it, 32, 1); le32(it, 36, 1); le32(it, 40, 0); le32(it, 44, 0)
        zeichensatz().copyInto(it, 48)
        dstring(volume, 128).copyInto(it, 112)
        zeichensatz().copyInto(it, 240)
        dstring(volume, 32).copyInto(it, 304)
        le32(it, 400, 2048); le32(it, 404, wurzelK.fe); le16(it, 408, 0)     // root directory ICB
        regid("*OSTA UDF Compliant", byteArrayOf(0x02, 0x01, 0x03)).copyInto(it, 416)
        tag(256, 0, it, 512 - 16)
    }

    private fun fe(k: Knoten, lage: (Datei) -> List<Pair<Long, Long>>): ByteArray {
        val b = ByteArray(2048)
        val ordner = k.eintrag is Ordner
        // ICB tag: strategy 4, file type 4 (directory) or 5 (file), allocation descriptors short_ad
        le16(b, 20, 4); le16(b, 22, 0); le16(b, 24, 1); b[27] = if (ordner) 4 else 5
        le16(b, 34, 0)                                           // flags: short_ad
        le32(b, 36, 0xFFFFFFFFL); le32(b, 40, 0xFFFFFFFFL)       // uid, gid
        le32(b, 44, if (ordner) 0x14A5 else 0x1084)              // r-x / r-- for all
        le16(b, 48, if (ordner) 1 + k.kinder.count { it.eintrag is Ordner } else 1)
        val ads = mutableListOf<Pair<Long, Long>>()              // (bytes, partition block)
        val laenge: Long
        if (ordner) {
            laenge = k.fidLaenge.toLong()
            ads += laenge to k.fids
        } else {
            val d = k.eintrag as Datei
            laenge = d.groesse
            for ((lba, n) in lage(d)) {
                // a short_ad holds less than 1 GiB: longer extents (none on a DVD – VOBs are ≤ 1 GiB) are cut
                var rest = n; var ort = lba - PARTITION
                while (rest > 0 || ads.isEmpty() && n == 0L) {
                    val teil = minOf(rest, 0x3FFFF800L)
                    ads += teil to ort
                    ort += (teil + 2047) / 2048; rest -= teil
                    if (n == 0L) break
                }
            }
        }
        le64(b, 56, laenge)
        le64(b, 64, ads.sumOf { (it.first + 2047) / 2048 })
        val z = zeit(k.eintrag.geaendert)
        z.copyInto(b, 72); z.copyInto(b, 84); z.copyInto(b, 96)
        le32(b, 108, 1)                                          // checkpoint
        regid("*LiBurn", byteArrayOf()).copyInto(b, 128)
        le64(b, 160, k.id)                                       // unique id
        le32(b, 168, 0)                                          // extended attributes
        le32(b, 172, ads.size * 8L)
        ads.forEachIndexed { i, (n, ort) -> le32(b, 176 + i * 8, n); le32(b, 180 + i * 8, ort) }
        tag(261, k.fe, b, 176 + ads.size * 8 - 16)
        return b
    }

    private fun fidLaenge(name: String?): Int {
        val n = if (name == null) 0 else 1 + name.length
        val l = 38 + n
        return (l + 3) / 4 * 4
    }

    private fun fid(lbnHier: Long, ziel: Knoten, name: String?, eltern: Boolean): ByteArray {
        val l = fidLaenge(name)
        val b = ByteArray(l)
        le16(b, 16, 1)                                           // file version
        b[18] = ((if (ziel.eintrag is Ordner) 0x02 else 0) or (if (eltern) 0x08 else 0)).toByte()
        val nb = if (name == null) ByteArray(0) else byteArrayOf(8) + name.toByteArray(Charsets.ISO_8859_1)
        b[19] = nb.size.toByte()
        le32(b, 20, 2048); le32(b, 24, ziel.fe); le16(b, 28, 0)   // ICB long_ad
        le32(b, 32, ziel.id and 0xFFFFFFFFL)                      // implementation use: unique id (UDF 2.3.4.3)
        le16(b, 36, 0)
        nb.copyInto(b, 38)
        tag(257, lbnHier, b, l - 16)
        return b
    }

    private fun fidBloecke(k: Knoten): ByteArray {
        val d = ByteArray(((k.fidLaenge + 2047) / 2048) * 2048)
        var pos = 0
        fun dazu(ziel: Knoten, name: String?, eltern: Boolean) {
            val f = fid(k.fids + pos / 2048, ziel, name, eltern)
            f.copyInto(d, pos); pos += f.size
        }
        dazu(k.eltern ?: k, null, true)
        k.kinder.forEach { dazu(it, it.eintrag.name, false) }
        return d
    }

    companion object {
        const val PARTITION = 257L

        /** Descriptor tag (ECMA-167 7.2): id, version 2, checksum, serial 0, CRC over the body, location. */
        fun tag(id: Int, ort: Long, b: ByteArray, crcLaenge: Int): ByteArray {
            le16(b, 0, id); le16(b, 2, 2); b[5] = 0; le16(b, 6, 0)
            val c = crc(b, 16, crcLaenge)
            le16(b, 8, c); le16(b, 10, crcLaenge); le32(b, 12, ort)
            var s = 0
            for (i in 0 until 16) if (i != 4) s += b[i].toInt() and 0xFF
            b[4] = s.toByte()
            return b
        }

        /** CRC-ITU-T (x^16 + x^12 + x^5 + 1), start 0 – UDF's descriptor CRC. */
        fun crc(b: ByteArray, von: Int, n: Int): Int {
            var c = 0
            for (i in von until von + n) {
                c = c xor ((b[i].toInt() and 0xFF) shl 8)
                repeat(8) { c = if (c and 0x8000 != 0) (c shl 1) xor 0x1021 else c shl 1 }
                c = c and 0xFFFF
            }
            return c
        }

        /** dstring: compression id 8 (8-bit), the characters, the length used in the last byte. */
        fun dstring(s: String, laenge: Int): ByteArray {
            val b = ByteArray(laenge)
            if (s.isEmpty()) return b
            val t = byteArrayOf(8) + s.toByteArray(Charsets.ISO_8859_1).take(laenge - 2).toByteArray()
            t.copyInto(b, 0)
            b[laenge - 1] = t.size.toByte()
            return b
        }

        fun regid(id: String, suffix: ByteArray) = ByteArray(32).also {
            id.toByteArray(Charsets.US_ASCII).copyInto(it, 1)
            suffix.copyInto(it, 24)
        }

        /** charspec: CS0 with „OSTA Compressed Unicode“. */
        fun zeichensatz() = ByteArray(64).also { "OSTA Compressed Unicode".toByteArray().copyInto(it, 1) }

        fun zeit(ms: Long): ByteArray {
            val c = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = ms }
            val b = ByteArray(12)
            le16(b, 0, 0x1000)                                   // local time, offset 0
            le16(b, 2, c.get(Calendar.YEAR)); b[4] = (c.get(Calendar.MONTH) + 1).toByte(); b[5] = c.get(Calendar.DAY_OF_MONTH).toByte()
            b[6] = c.get(Calendar.HOUR_OF_DAY).toByte(); b[7] = c.get(Calendar.MINUTE).toByte(); b[8] = c.get(Calendar.SECOND).toByte()
            b[9] = (c.get(Calendar.MILLISECOND) / 10).toByte()
            return b
        }

        private fun le16(b: ByteArray, i: Int, v: Int) { b[i] = v.toByte(); b[i + 1] = (v shr 8).toByte() }
        private fun le32(b: ByteArray, i: Int, v: Long) { for (k in 0..3) b[i + k] = (v shr (8 * k)).toByte() }
        private fun le32(b: ByteArray, i: Int, v: Int) = le32(b, i, v.toLong())
        private fun le64(b: ByteArray, i: Int, v: Long) { for (k in 0..7) b[i + k] = (v shr (8 * k)).toByte() }
    }
}
