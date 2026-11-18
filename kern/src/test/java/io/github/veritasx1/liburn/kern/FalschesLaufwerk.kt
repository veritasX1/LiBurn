package io.github.veritasx1.liburn.kern

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A DVD burner on the bulk pipes, built after MMC-6: it reads the command block, answers with data and a status – like
 * the VW-BN1 (slim DVD±RW, says „R-W no“). For the tests of Bulk-Only and the MMC commands, no phone needed.
 */
class FalschesLaufwerk : Rohr {
    /** The disc: profile (0 = none), disc status, erasable, free blocks, capacity. */
    var profil = 0x09
    var discStatus = 0
    var loeschbar = false
    var frei = 359_847L
    var kapazitaet = 0L
    /** Erasing: steps of progress still to report (each TEST UNIT READY one step). */
    var loeschSchritte = 0
    var stallBeiDaten = false
    /** B2: the disc's blocks, the next writable address, what was set and closed. */
    val scheibe = HashMap<Long, ByteArray>()
    var nwa = 0L
    var sitzungStart = 0L
    var schreibart = -1
    var mehrsitzungOffen = false
    val geschlossen = mutableListOf<Int>()
    var reserviert = 0L
    var formatiert = false
    /** every [vollJede]-th WRITE first answers „long write in progress“ (the drive's buffer is full) */
    var vollJede = 0
    /** blocks that cannot be read (scratches) – audio and data */
    var kaputt = setOf<Long>()
    /** READ(10) hands at most this many blocks, with a good status (like a drive with a small transfer limit) */
    var hoechstensBloecke = Int.MAX_VALUE
    /** this many commands are answered with unit attention first */
    var einheitAchtung = 0
    /** pop-up (2) like the slim VW-BN1, tray (1) */
    var ladeArt = 2
    /** ATIP: null = none (pressed CD), false = CD-R, true = CD-RW */
    var atip: Boolean? = false
    /** TOC: (track, start, audio), lead-out */
    var spuren = listOf<Triple<Int, Long, Boolean>>()
    var ausgang = 0L
    private var schreibZaehler = 0
    private var ausLba = 0L
    private var ausCdb = 0
    private val ausPuffer = java.io.ByteArrayOutputStream()
    private var ausRest = 0
    private var ausAnzahl = 0
    var cue = ByteArray(0)
    /** like the VW-BN1: SYNCHRONIZE CACHE / CLOSE with Immed → 5/24/00 */
    var keinImmed = false
    /** state of the last session: 0 empty, 1 incomplete, 3 complete */
    var letzteSitzung = 0
    /** tracks like the VW-BN1 (MMC): the first and last track of the last session; once written into, the invisible track
     *  becomes the incomplete one and a new invisible track follows (Michelle 18.11.) */
    var ersteSpur = 1
    var letzteSpur = 1
    var offeneSpur: Int? = null
    var spurStart = 0L
    var audioModus = false
    /** blocks by LBA with their own size (lead-in 96, audio 2352, data 2048) */
    val roh = HashMap<Long, ByteArray>()

    val befehle = mutableListOf<Int>()
    var zurueckgesetzt = 0
    var halt = 0
    private var tag = 0
    private var antwort = ByteArray(0)
    private var status = 0
    private var sense = byteArrayOf()
    private var phase = 0     // 0 waits for the command, 1 data in, 2 data out, 3 status
    private var stallOffen = false

    override fun senden(daten: ByteArray, laenge: Int, zeitMs: Int): Int {
        if (phase == 2) {
            ausPuffer.write(daten, 0, laenge)
            ausRest -= laenge
            if (ausRest <= 0) { annehmen(); phase = 3 }
            return laenge
        }
        val b = ByteBuffer.wrap(daten, 0, 31).order(ByteOrder.LITTLE_ENDIAN)
        check(b.getInt(0) == BulkOnly.SIGNATUR_CBW) { "keine CBW" }
        tag = b.getInt(4)
        val n = b.getInt(8)
        val ein = (daten[12].toInt() and 0x80) != 0
        val cdb = daten.copyOfRange(15, 15 + daten[14])
        ausfuehren(cdb)
        // like a real drive: answers with a length tell it in their first two bytes
        val op = cdb[0].toInt() and 0xFF
        if (op in setOf(0x43, 0x51, 0x52, 0x5A, 0xAD) && antwort.size >= 4 && antwort[0].toInt() == 0 && antwort[1].toInt() == 0) {
            antwort[0] = ((antwort.size - 2) shr 8).toByte(); antwort[1] = (antwort.size - 2).toByte()
        }
        if (!ein && n > 0) {
            ausCdb = cdb[0].toInt() and 0xFF; ausPuffer.reset(); ausRest = n; ausLba = if (cdb.size >= 6) u32s(cdb, 2) else 0
            ausAnzahl = if (cdb.size >= 10 && ausCdb == 0x2A) ((cdb[7].toInt() and 0xFF) shl 8) or (cdb[8].toInt() and 0xFF) else 0
        }
        antwort = if (ein) antwort.copyOf(minOf(antwort.size, n)) else ByteArray(0)
        phase = if (ein && n > 0) 1 else if (!ein && n > 0) 2 else 3
        if (phase == 1 && stallBeiDaten) { stallOffen = true }
        return laenge
    }

    override fun empfangen(puffer: ByteArray, versatz: Int, laenge: Int, zeitMs: Int): Int {
        if (phase == 1) {
            if (stallOffen) return -1
            val n = minOf(laenge, antwort.size)
            antwort.copyInto(puffer, versatz, 0, n)
            antwort = antwort.copyOfRange(n, antwort.size)
            if (antwort.isEmpty()) phase = 3
            return n
        }
        check(phase == 3)
        if (stallOffen) return -1
        val csw = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
        csw.putInt(BulkOnly.SIGNATUR_CSW).putInt(tag).putInt(0).put(status.toByte())
        csw.array().copyInto(puffer, versatz)
        phase = 0
        return 13
    }

    override fun haltLoesen(eingang: Boolean) {
        halt++
        if (stallOffen) { stallOffen = false; phase = 3 }
    }

    override fun zuruecksetzen() { zurueckgesetzt++; phase = 0 }

    /** The packs from the lead-in written (6-bit symbols back to bytes), each sequence number once. */
    private fun cdText(): ByteArray {
        val packs = sortedMapOf<Int, ByteArray>()
        for (lba in roh.keys.filter { it < -150 }.sorted()) {
            val b = roh[lba]!!
            if (b.size != 96) continue
            for (k in 0 until 4) { val p = CdText.sechsZuAcht(b, k * 24); packs.putIfAbsent(p[2].toInt() and 0xFF, p) }
        }
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(((2 + packs.size * 18) shr 8).toByte(), (2 + packs.size * 18).toByte(), 0, 0))
        packs.values.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun toc(): ByteArray {
        val e = (spuren.map { Triple(it.first, it.second, it.third) } + Triple(0xAA, ausgang, false))
        val b = ByteBuffer.allocate(4 + 8 * e.size)
        b.putShort((2 + 8 * e.size).toShort()).put(1).put(spuren.size.toByte())
        for ((nr, lba, audio) in e) b.put(0).put((if (audio) 0x10 else 0x14).toByte()).put(nr.toByte()).put(0).putInt(lba.toInt())
        return b.array()
    }

    /** The data of a data-out command has arrived. */
    private fun annehmen() {
        val d = ausPuffer.toByteArray()
        when (ausCdb) {
            0x2A -> if (status == 0) {
                val g = if (ausAnzahl > 0) d.size / ausAnzahl else 2048
                for (i in 0 until ausAnzahl) roh[ausLba + i] = d.copyOfRange(i * g, i * g + g)
                if (g == 2048) for (i in 0 until d.size / 2048) scheibe[ausLba + i] = d.copyOfRange(i * 2048, i * 2048 + 2048)
                nwa = maxOf(nwa, ausLba + ausAnzahl.coerceAtLeast(1).toLong().let { if (g == 2048) (d.size / 2048).toLong() else it })
                if (discStatus == 0) discStatus = 1
                letzteSitzung = 1
                if (offeneSpur == null && profil in setOf(0x09, 0x0A, 0x11, 0x14, 0x1B, 0x2B) && schreibart != 2) {
                    offeneSpur = letzteSpur; letzteSpur++; spurStart = ausLba
                }
            }
            0x55 -> {
                val s = 8 + (((d[6].toInt() and 0xFF) shl 8) or (d[7].toInt() and 0xFF))
                schreibart = d[s + 2].toInt() and 0x0F
                mehrsitzungOffen = (d[s + 3].toInt() and 0xC0) == 0xC0
                audioModus = (d[s + 4].toInt() and 0x0F) == 0
            }
            0x04 -> formatiert = true
            0x5D -> cue = d
        }
    }

    /** signed: lead-in LBAs are negative */
    private fun u32s(b: ByteArray, i: Int): Long = ByteBuffer.wrap(b, i, 4).int.toLong()

    private fun u32(b: ByteArray, i: Int) = ((b[i].toLong() and 0xFF) shl 24) or ((b[i + 1].toLong() and 0xFF) shl 16) or
        ((b[i + 2].toLong() and 0xFF) shl 8) or (b[i + 3].toLong() and 0xFF)

    private fun fehler(key: Int, asc: Int, ascq: Int, fort: Int? = null) {
        status = 1
        antwort = ByteArray(0)
        sense = ByteArray(18).also {
            it[0] = 0x70; it[2] = key.toByte(); it[7] = 10; it[12] = asc.toByte(); it[13] = ascq.toByte()
            if (fort != null) { it[15] = 0x80.toByte(); it[16] = (fort shr 8).toByte(); it[17] = fort.toByte() }
        }
    }

    private fun ausfuehren(cdb: ByteArray) {
        val op = cdb[0].toInt() and 0xFF
        befehle += op
        status = 0
        // after a reset: the next commands answer „power on / reset occurred“ (6/29) without being carried out
        if (op != 0x03 && einheitAchtung > 0) { einheitAchtung--; antwort = ByteArray(0); fehler(6, 0x29, 0); return }
        antwort = ByteArray(0)
        when (op) {
            0x00 -> when {
                loeschSchritte > 0 -> { loeschSchritte--; fehler(2, 0x04, 0x07, if (loeschSchritte == 0) 0xFFFF else 0x8000) }
                profil == 0 -> fehler(2, 0x3A, 0x00)
            }
            0x03 -> { antwort = if (sense.isNotEmpty()) sense else ByteArray(18).also { it[0] = 0x70 }; sense = byteArrayOf() }
            0x12 -> antwort = ByteArray(36).also {
                it[0] = 0x05; it[4] = 31
                "HL-DT-ST".toByteArray().copyInto(it, 8)
                "DVDRAM GP65NB60 ".toByteArray().copyInto(it, 16)
                "PF00".toByteArray().copyInto(it, 32)
            }
            0x46 -> antwort = konfiguration()
            0x51 -> if (profil == 0) fehler(2, 0x3A, 0) else antwort = ByteArray(34).also {
                it[1] = 32
                it[2] = ((if (loeschbar) 0x10 else 0) or (letzteSitzung shl 2) or discStatus).toByte()
                it[3] = 1; it[4] = 1; it[5] = ersteSpur.toByte(); it[6] = letzteSpur.toByte()
                it[17] = 97; it[18] = 26; it[19] = 66           // ATIP lead-in start 97:26:66 = LBA −11634
            }
            0x52 -> {
                val nr = u32(cdb, 2).toInt()
                antwort = ByteArray(36).also {
                    it[2] = nr.toByte()
                    val offen = nr == offeneSpur
                    // the written, incomplete track; else the invisible (blank) one – or, for DAO/overwritable, the one track
                    val leer = !offen && (discStatus == 0 || offeneSpur != null || nr == letzteSpur && letzteSpur > ersteSpur)
                    it[6] = if (leer && !(offeneSpur == null && discStatus != 0 && nr < letzteSpur)) 0x40 else 0
                    it[7] = 1
                    ByteBuffer.wrap(it).putInt(8, (if (offen) spurStart else nwa).toInt()).putInt(12, nwa.toInt())
                        .putInt(16, frei.toInt()).putInt(24, frei.toInt())
                }
            }
            0x2A -> if (vollJede > 0 && ++schreibZaehler % vollJede == 0) fehler(2, 0x04, 0x08)
            0xBE -> {
                // audio from the pressed CD: a sine-like pattern per block; [kaputt] blocks fail
                val lba = u32(cdb, 2)
                val n = ((cdb[6].toInt() and 0xFF) shl 16) or ((cdb[7].toInt() and 0xFF) shl 8) or (cdb[8].toInt() and 0xFF)
                if ((0 until n).any { lba + it in kaputt }) fehler(3, 0x11, 0)
                else antwort = ByteArray(n * 2352) { i -> ((lba * 3 + i / 4) % 251).toByte() }
            }
            0x28 -> {
                val lba = u32(cdb, 2)
                val n = ((cdb[7].toInt() and 0xFF) shl 8) or (cdb[8].toInt() and 0xFF)
                // like a real drive: behind what was written there is nothing to read
                if ((0 until n).any { lba + it >= nwa && scheibe[lba + it] == null }) fehler(5, 0x21, 0)
                else if ((0 until n).any { lba + it in kaputt }) fehler(3, 0x11, 0)
                else {
                    val out = java.io.ByteArrayOutputStream()
                    for (i in 0 until minOf(n, hoechstensBloecke)) out.write(scheibe[lba + i] ?: ByteArray(2048))
                    antwort = out.toByteArray()
                }
            }
            0x5A -> antwort = if ((cdb[2].toInt() and 0x3F) == 0x2A)
                ByteArray(8 + 30).also { it[1] = 36; it[8] = 0x2A; it[9] = 28; it[8 + 6] = (ladeArt shl 5).toByte() }
            else ByteArray(8 + 52).also { it[1] = (6 + 52).toByte(); it[8] = 0x85.toByte(); it[9] = 50 }
            0x35 -> if (keinImmed && (cdb[1].toInt() and 0x02) != 0) fehler(5, 0x24, 0)
                // disc-at-once / session-at-once: the drive writes the lead-out and closes the disc by itself
                else if (schreibart == 2 && letzteSitzung == 1) { discStatus = 2; letzteSitzung = 0; offeneSpur = null }
            0x55, 0xBB, 0x5D -> Unit
            0x5B -> if (keinImmed && (cdb[1].toInt() and 0x01) != 0) fehler(5, 0x24, 0)
            // like the VW-BN1: CLOSE TRACK only on the incomplete track
            else if ((cdb[2].toInt() and 0x07) == 1 && offeneSpur != null && (((cdb[4].toInt() and 0xFF) shl 8) or (cdb[5].toInt() and 0xFF)) != offeneSpur) fehler(5, 0x24, 0)
            else {
                val f = cdb[2].toInt() and 0x07
                if (f == 1) offeneSpur = null
                // like the VW-BN1: closing an empty session (nothing written since the last one) changes nothing
                val leereSitzung = f == 2 && letzteSitzung == 0
                if (f == 2 && !leereSitzung) { ersteSpur = letzteSpur }
                geschlossen += f
                if (f == 2 && !leereSitzung) { discStatus = if (mehrsitzungOffen) 1 else 2; letzteSitzung = 0 }
                if (f == 6) discStatus = 2
            }
            0x53 -> reserviert = u32(cdb, 5)
            0x04 -> Unit
            0x23 -> antwort = ByteArray(12 + 8).also {
                it[3] = 16
                ByteBuffer.wrap(it).putInt(4, 2_295_104).putInt(12, 2_295_104); it[16] = (0x26 shl 2).toByte()
            }
            0xAC -> antwort = ByteArray(8 + 32).also {
                ByteBuffer.wrap(it).putInt(8 + 12, 22_160).putInt(8 + 16 + 12, 11_080)
            }
            0x43 -> when (cdb[2].toInt() and 0x0F) {
                0 -> if (letzteSitzung == 1 && ersteSpur == 1 && discStatus != 2) fehler(5, 0x24, 0) else antwort = toc()
                5 -> antwort = cdText()
                4 -> if (atip == null) fehler(5, 0x24, 0) else antwort = ByteArray(28).also { it[1] = 26; it[6] = if (atip == true) 0x40 else 0 }
                else -> antwort = ByteArray(12).also { ByteBuffer.wrap(it).putInt(8, sitzungStart.toInt()) }
            }
            0x25 -> antwort = ByteBuffer.allocate(8).putInt((kapazitaet - 1).toInt()).putInt(2048).array()
            0x1E, 0x1B -> Unit
            0xA1 -> if (!loeschbar) fehler(5, 0x30, 0x05) else loeschSchritte = 3
            else -> fehler(5, 0x20, 0)
        }
    }

    /** GET CONFIGURATION of a slim DVD±RW burner: profile list, CD TAO/SAO (no R-W bit), DVD-R/-RW, DVD+R/+RW, DVD+R DL. */
    private fun konfiguration(): ByteArray {
        val features = mutableListOf<ByteArray>()
        val profile = listOf(0x12, 0x11, 0x13, 0x14, 0x15, 0x1A, 0x1B, 0x2B, 0x10, 0x09, 0x0A, 0x08)
        features += byteArrayOf(0, 0, 0x03, (profile.size * 4).toByte()) +
            profile.flatMap { p -> listOf<Byte>(0, p.toByte(), (if (p == profil) 1 else 0).toByte(), 0) }.toByteArray()
        features += byteArrayOf(0, 0x1F, 0x0B, 4, 0, 0, 0, 0)                               // DVD Read
        features += byteArrayOf(0, 0x2A, 0x05, 4, 0x01, 0, 0, 0)                            // DVD+RW, Write
        features += byteArrayOf(0, 0x2B, 0x01, 4, 0x01, 0, 0, 0)                            // DVD+R, Write
        features += byteArrayOf(0, 0x2D, 0x09, 4, 0x46.toByte(), 0, 0, 0)                   // CD TAO: BUF, Test Write, CD-RW
        features += byteArrayOf(0, 0x2E, 0x09, 4, 0x66.toByte(), 0, 0, 0)                   // CD Mastering: BUF, SAO, Test Write, CD-RW, R-W 0
        features += byteArrayOf(0, 0x2F, 0x09, 4, 0x4E.toByte(), 0, 0, 0)                   // DVD-R/-RW: BUF, RDL, Test Write, DVD-RW
        features += byteArrayOf(0, 0x3B, 0x01, 4, 0x01, 0, 0, 0)                            // DVD+R DL, Write
        val koerper = features.reduce { a, b -> a + b }
        val kopf = ByteBuffer.allocate(8).putInt(koerper.size + 4).putShort(0).putShort(profil.toShort()).array()
        return kopf + koerper
    }
}
