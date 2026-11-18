package io.github.veritasx1.liburn.kern

/**
 * Card d54b6123 (B7): what is on a camcorder DVD – DVD-Video (titles with chapters from the IFOs) or DVD-VR (one
 * recording file VR_MOVIE.VRO). A title is a list of sector ranges of its MPEG program stream, read straight from the disc.
 * The IFOs are big-endian (DVD-Video spec); the sectors of a title set's cells count from its first title VOB.
 */
class DvdTitel(
    val nummer: Int,
    val sekunden: Double,
    /** chapter starts in seconds (0 first) */
    val kapitel: List<Double>,
    /** absolute (sector, count) ranges of the title's MPEG-PS */
    val bereiche: List<Pair<Long, Long>>,
    val datum: Long,
    val art: String,
    /** FFmpeg's input format: „mpeg“ (DVD program stream) or „mpegts“ (AVCHD m2ts) */
    val format: String = "mpeg",
    val name: String = "",
    /** the length is estimated from the size (its clip info could not be read) */
    val geschaetzt: Boolean = false,
) {
    val sektoren get() = bereiche.sumOf { it.second }
}

class DvdLeser(private val udf: UdfLeser) {

    /** DVD-Video titles, or the DVD-VR recording, or nothing (no video disc). */
    fun titel(): List<DvdTitel> = videoTitel() ?: avchdTitel() ?: vrTitel() ?: emptyList()

    /**
     * Michelle 18.11.: Olaf's camcorder disc is AVCHD (BDMV on a DVD, UDF 2.50) – each recording a stream file
     * (BDMV/STREAM/nnnnn.m2ts, on some cameras PRIVATE/AVCHD/BDMV/STREAM/nnnnn.MTS); its length from the clip info
     * (CLIPINF/nnnnn.clpi: presentation start/end at 45 kHz).
     */
    private fun avchdTitel(): List<DvdTitel>? {
        val wurzel = listOf("BDMV", "PRIVATE/AVCHD/BDMV").firstNotNullOfOrNull { b -> udf.finden("$b/STREAM")?.let { b to it } } ?: return null
        val (bdmv, strom) = wurzel
        val clips = udf.kinder(strom).filter { it.name.substringAfterLast('.').lowercase() in setOf("m2ts", "mts") }.sortedBy { it.name }
        return clips.mapIndexed { i, c ->
            val basis = c.name.substringBeforeLast('.')
            val sek = listOf("$bdmv/CLIPINF/$basis.clpi", "$bdmv/CLIPINF/$basis.CPI").firstNotNullOfOrNull { udf.finden(it) }
                ?.let { runCatching { clipLaenge(udf.dateiLesen(it)) }.getOrNull() } ?: 0.0
            val bereiche = c.extents.map { (s, n) -> s to (n + 2047) / 2048 }
            DvdTitel(i + 1, sek, listOf(0.0), bereiche, c.zeit, "AVCHD", "mpegts", c.name)
        }.let { liste ->
            // Michelle 18.11.: on a damaged disc some clip infos are unreadable – the length from the size, at the others' rate
            val bekannt = liste.filter { it.sekunden > 0 && it.sektoren > 0 }
            val rate = if (bekannt.isEmpty()) 0.0 else bekannt.sumOf { it.sekunden } / bekannt.sumOf { it.sektoren }
            liste.map { if (it.sekunden <= 0 && rate > 0) DvdTitel(it.nummer, it.sektoren * rate, it.kapitel, it.bereiche, it.datum, it.art, it.format, it.name, geschaetzt = true) else it }
        }.takeIf { it.isNotEmpty() }
    }

    private fun videoTitel(): List<DvdTitel>? {
        val vmg = udf.finden("VIDEO_TS/VIDEO_TS.IFO") ?: return null
        val v = udf.dateiLesen(vmg)
        if (String(v, 0, 12, Charsets.US_ASCII) != "DVDVIDEO-VMG") return null
        val tt = be32(v, 0xC4).toInt() * 2048
        val anzahl = be16(v, tt)
        val aus = mutableListOf<DvdTitel>()
        val vtsCache = HashMap<Int, Pair<ByteArray, List<Pair<Long, Long>>>>()
        for (n in 0 until anzahl) {
            val e = tt + 8 + n * 12
            val vtsN = v[e + 6].toInt() and 0xFF
            val ttN = v[e + 7].toInt() and 0xFF
            val (vts, vobs) = vtsCache.getOrPut(vtsN) {
                val ifo = udf.finden("VIDEO_TS/VTS_%02d_0.IFO".format(vtsN)) ?: return@getOrPut ByteArray(0) to emptyList()
                // the title VOBs one after the other: their sectors as one space (cells count from its start)
                val ext = (1..9).mapNotNull { udf.finden("VIDEO_TS/VTS_%02d_%d.VOB".format(vtsN, it)) }.flatMap { it.extents }
                udf.dateiLesen(ifo) to ext
            }
            if (vts.isEmpty()) continue
            val datum = udf.finden("VIDEO_TS/VTS_%02d_1.VOB".format(vtsN))?.zeit ?: 0
            pgc(vts, ttN)?.let { (sek, kap, zellen) ->
                aus += DvdTitel(n + 1, sek, kap, abbilden(zellen, vobs), datum, "DVD-Video")
            }
        }
        return aus
    }

    /** Title [ttN] of a title set: (length, chapter starts, cell sector ranges relative to the title VOBs). */
    private fun pgc(vts: ByteArray, ttN: Int): Triple<Double, List<Double>, List<Pair<Long, Long>>>? {
        if (String(vts, 0, 12, Charsets.US_ASCII) != "DVDVIDEO-VTS") return null
        // VTS_PTT_SRPT: the title's first part names its program chain
        val ptt = be32(vts, 0xC8).toInt() * 2048
        val pgcN = runCatching { be16(vts, ptt + be32(vts, ptt + 8 + (ttN - 1) * 4).toInt()) }.getOrDefault(ttN)
        val pgci = be32(vts, 0xCC).toInt() * 2048
        val pgc = pgci + be32(vts, pgci + 8 + (pgcN - 1) * 8 + 4).toInt()
        val programme = vts[pgc + 2].toInt() and 0xFF
        val zellenN = vts[pgc + 3].toInt() and 0xFF
        val gesamt = bcdZeit(vts, pgc + 4)
        val karte = pgc + be16(vts, pgc + 0xE6)
        val zellInfo = pgc + be16(vts, pgc + 0xE8)
        val zellen = (0 until zellenN).map { c -> val z = zellInfo + c * 24; Triple(bcdZeit(vts, z + 4), be32(vts, z + 8), be32(vts, z + 20)) }
        val startZelle = (0 until programme).map { (vts[karte + it].toInt() and 0xFF) - 1 }
        val vorher = zellen.runningFold(0.0) { s, z -> s + z.first }
        val kapitel = startZelle.mapNotNull { vorher.getOrNull(it) }
        return Triple(gesamt.takeIf { it > 0 } ?: zellen.sumOf { it.first }, kapitel, zellen.map { (_, a, b) -> a to (b - a + 1) })
    }

    /** Ranges relative to the title VOBs' space → absolute sectors (the VOBs may lie in several extents). */
    private fun abbilden(zellen: List<Pair<Long, Long>>, vobs: List<Pair<Long, Long>>): List<Pair<Long, Long>> {
        val aus = mutableListOf<Pair<Long, Long>>()
        for ((rel, n) in zellen) {
            var r = rel; var rest = n
            var basis = 0L
            for ((s, bytes) in vobs) {
                val laenge = (bytes + 2047) / 2048
                if (rest <= 0) break
                if (r < basis + laenge) {
                    val ab = r - basis
                    val k = minOf(rest, laenge - ab)
                    if (s >= 0) aus += (s + ab) to k
                    r += k; rest -= k
                }
                basis += laenge
            }
        }
        // neighbouring ranges joined
        val z = mutableListOf<Pair<Long, Long>>()
        for (b in aus) if (z.isNotEmpty() && z.last().first + z.last().second == b.first) z[z.lastIndex] = z.last().first to z.last().second + b.second else z += b
        return z
    }

    /** DVD-VR (camcorders recording on DVD-RAM/-RW): all recordings in one file – as one title for now. */
    private fun vrTitel(): List<DvdTitel>? {
        val vro = udf.finden("DVD_RTAV/VR_MOVIE.VRO") ?: return null
        val bereiche = vro.extents.filter { it.first >= 0 }.map { it.first to (it.second + 2047) / 2048 }
        return listOf(DvdTitel(1, 0.0, listOf(0.0), bereiche, vro.zeit, "DVD-VR"))
    }

    companion object {
        /** CLPI: SequenceInfo (address at byte 8) – the first STC sequence's presentation start and end (45 kHz). */
        fun clipLaenge(d: ByteArray): Double {
            val si = be32(d, 8).toInt()
            var i = si + 4 + 1
            val atc = d[i].toInt() and 0xFF; i++
            var gesamt = 0.0
            repeat(atc) {
                i += 4
                val stc = d[i].toInt() and 0xFF; i += 2
                repeat(stc) {
                    val start = be32(d, i + 6); val ende = be32(d, i + 10)
                    gesamt += (ende - start).coerceAtLeast(0) / 45000.0
                    i += 14
                }
            }
            return gesamt
        }

        fun be16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
        fun be32(b: ByteArray, i: Int): Long = (be16(b, i).toLong() shl 16) or be16(b, i + 2).toLong()

        /** DVD time: hours, minutes, seconds in BCD, then frames (BCD, bits 7–6 the rate: 01 = 25, 11 = 30). */
        fun bcdZeit(b: ByteArray, i: Int): Double {
            fun bcd(x: Int) = ((x shr 4) and 0xF) * 10 + (x and 0xF)
            val h = bcd(b[i].toInt() and 0xFF); val m = bcd(b[i + 1].toInt() and 0xFF); val s = bcd(b[i + 2].toInt() and 0xFF)
            val f = b[i + 3].toInt() and 0xFF
            val rate = if ((f shr 6) == 3) 30.0 else 25.0
            return h * 3600.0 + m * 60 + s + bcd(f and 0x3F) / rate
        }
    }
}
