package io.github.veritasx1.liburn.kern

/**
 * Card 8be6bcca (B3): CD-Text like on a bought CD – disc and track titles and artists in the lead-in (Red Book annex /
 * MMC-3 annex J). LiDio's lesson (7a5f8454): the CD-Text lead-in must be written explicitly – here LiBurn writes it
 * itself: 18-byte packs (type, track, sequence, character position, 12 text bytes, CRC), a size pack at the end, all of it
 * spread to 6-bit symbols (4 packs per 96-byte lead-in block) and repeated through the whole lead-in.
 */
class CdText(val albumTitel: String, val albumInterpret: String, val titel: List<String>, val interpreten: List<String>,
             val sprache: Int = DEUTSCH) {

    /** All packs in order: titles (0x80), performers (0x81), size information (0x8F). 18 bytes each. */
    fun packs(): List<ByteArray> {
        val aus = mutableListOf<ByteArray>()
        val anzahl = IntArray(16)
        var seq = 0
        for ((typ, texte) in listOf(0x80 to listOf(albumTitel) + titel, 0x81 to listOf(albumInterpret) + interpreten)) {
            if (texte.all { it.isEmpty() }) continue
            val n = textPacks(typ, texte, seq)
            aus += n; seq += n.size; anzahl[typ - 0x80] += n.size
        }
        anzahl[0x0F] = 3
        val info = ByteArray(36)
        info[0] = 0x00                                       // ISO 8859-1
        info[1] = 1; info[2] = titel.size.toByte(); info[3] = 0
        for (i in 0 until 16) info[4 + i] = anzahl[i].toByte()
        info[20] = (seq + 3 - 1).toByte()                    // last sequence number of block 0
        info[28] = sprache.toByte()
        for (k in 0 until 3) {
            val p = ByteArray(18)
            p[0] = 0x8F.toByte(); p[1] = k.toByte(); p[2] = (seq + k).toByte(); p[3] = 0
            info.copyInto(p, 4, k * 12, k * 12 + 12)
            crc(p)
            aus += p
        }
        return aus
    }

    private fun textPacks(typ: Int, texte: List<String>, startSeq: Int): List<ByteArray> {
        // the strings, each ending in 0, one after the other; a pack says which track its first character belongs to
        val zeichen = mutableListOf<Pair<Byte, Int>>()          // byte, track
        texte.forEachIndexed { spur, s -> latin1(s).forEach { zeichen += it to spur }; zeichen += 0.toByte() to spur }
        val packs = mutableListOf<ByteArray>()
        var i = 0
        while (i < zeichen.size) {
            val p = ByteArray(18)
            val spur = zeichen[i].second
            // characters of this track's string before this pack (0–15)
            var pos = 0
            var j = i - 1
            while (j >= 0 && zeichen[j].second == spur && zeichen[j].first != 0.toByte()) { pos++; j-- }
            p[0] = typ.toByte(); p[1] = spur.toByte(); p[2] = (startSeq + packs.size).toByte(); p[3] = minOf(pos, 15).toByte()
            for (k in 0 until 12) p[4 + k] = if (i + k < zeichen.size) zeichen[i + k].first else 0
            crc(p)
            packs += p
            i += 12
        }
        return packs
    }

    /** The lead-in's R-W data: 4 packs per 96-byte block, each pack as 24 six-bit symbols, the packs repeated. */
    fun leadIn(bloecke: Int): ByteArray {
        val p = packs()
        val aus = ByteArray(bloecke * 96)
        var n = 0
        for (b in 0 until bloecke) for (k in 0 until 4) {
            achtZuSechs(p[n % p.size], aus, b * 96 + k * 24)
            n++
        }
        return aus
    }

    companion object {
        const val DEUTSCH = 0x08
        const val ENGLISCH = 0x09
        const val FRANZOESISCH = 0x0F

        /** CD-Text is ISO 8859-1: umlauts fit, anything beyond becomes „?“; at most 160 characters each. */
        fun latin1(s: String): ByteArray = s.take(160).map { c -> if (c.code in 0x20..0xFF) c.code.toByte() else '?'.code.toByte() }.toByteArray()

        /** CRC-16 CCITT (x^16 + x^12 + x^5 + 1) over the first 16 bytes, inverted, into bytes 16–17. */
        fun crc(p: ByteArray) {
            var c = 0
            for (i in 0 until 16) {
                c = c xor ((p[i].toInt() and 0xFF) shl 8)
                repeat(8) { c = if (c and 0x8000 != 0) (c shl 1) xor 0x1021 else c shl 1 }
                c = c and 0xFFFF
            }
            c = c.inv() and 0xFFFF
            p[16] = (c shr 8).toByte(); p[17] = c.toByte()
        }

        fun crcStimmt(p: ByteArray): Boolean {
            val q = p.copyOf(); crc(q); return q[16] == p[16] && q[17] == p[17]
        }

        /** 3 bytes → 4 symbols of 6 bits (cdrecord's eight2six). */
        fun achtZuSechs(p: ByteArray, aus: ByteArray, an: Int) {
            for (g in 0 until 6) {
                val b0 = p[g * 3].toInt() and 0xFF; val b1 = p[g * 3 + 1].toInt() and 0xFF; val b2 = p[g * 3 + 2].toInt() and 0xFF
                aus[an + g * 4] = (b0 shr 2).toByte()
                aus[an + g * 4 + 1] = (((b0 and 3) shl 4) or (b1 shr 4)).toByte()
                aus[an + g * 4 + 2] = (((b1 and 0x0F) shl 2) or (b2 shr 6)).toByte()
                aus[an + g * 4 + 3] = (b2 and 0x3F).toByte()
            }
        }

        fun sechsZuAcht(s: ByteArray, an: Int): ByteArray {
            val p = ByteArray(18)
            for (g in 0 until 6) {
                val a = s[an + g * 4].toInt() and 0x3F; val b = s[an + g * 4 + 1].toInt() and 0x3F
                val c = s[an + g * 4 + 2].toInt() and 0x3F; val d = s[an + g * 4 + 3].toInt() and 0x3F
                p[g * 3] = ((a shl 2) or (b shr 4)).toByte()
                p[g * 3 + 1] = (((b and 0x0F) shl 4) or (c shr 2)).toByte()
                p[g * 3 + 2] = (((c and 3) shl 6) or d).toByte()
            }
            return p
        }

        /** Reads packs back (READ TOC format 5): track → text per type; TAB (0x09) means „same as the track before“. */
        fun lesen(packs: List<ByteArray>): Map<Int, Map<Int, String>> {
            val aus = mutableMapOf<Int, MutableMap<Int, String>>()
            for (typ in listOf(0x80, 0x81)) {
                val ps = packs.filter { (it[0].toInt() and 0xFF) == typ && (it[3].toInt() and 0x70) == 0 }.sortedBy { it[2].toInt() and 0xFF }
                if (ps.isEmpty()) continue
                var spur = ps[0][1].toInt() and 0x7F
                val sb = StringBuilder()
                val m = mutableMapOf<Int, String>()
                for (p in ps) for (k in 4 until 16) {
                    val b = p[k].toInt() and 0xFF
                    if (b == 0) {
                        m[spur] = if (sb.toString() == "\t") m[spur - 1] ?: "" else sb.toString()
                        sb.clear(); spur++
                    } else sb.append(b.toChar())
                }
                aus[typ] = m
            }
            return aus
        }
    }
}
