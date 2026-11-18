package io.github.veritasx1.liburn.kern

/** How much of a data disc is really the image (Michelle 18.11.): READ CAPACITY also counts the TAO run-out (2 blocks
 *  that can never be read) and the 4-second minimum track. The ISO 9660 volume of the last session says the true size –
 *  with several sessions it counts from block 0, so the newest session alone is enough. */
object Volumen {
    /** The volume size from the primary volume descriptor at [starts] + 16 (newest session first), or null when there
     *  is no ISO 9660 there (UDF only) or the value does not fit into [kapazitaet]. */
    fun groesse(lesen: (Long) -> ByteArray?, starts: List<Long>, kapazitaet: Long): Long? {
        for (s in starts.distinct().sortedDescending()) {
            val d = runCatching { lesen(s + 16) }.getOrNull() ?: continue
            if (d.size < 88 || d[0] != 1.toByte() || String(d, 1, 5, Charsets.US_ASCII) != "CD001") continue
            val n = (d[80].toLong() and 0xFF) or ((d[81].toLong() and 0xFF) shl 8) or
                    ((d[82].toLong() and 0xFF) shl 16) or ((d[83].toLong() and 0xFF) shl 24)
            if (n in (s + 17)..kapazitaet) return n
        }
        return null
    }

    /** The blocks of a gap [ab] .. [ab] + [n] that count as unreadable – not those in the run-out at the end of a CD. */
    fun zaehlen(ab: Long, n: Long, bloecke: Long, auslauf: Long): Long =
        n - (minOf(ab + n, bloecke) - maxOf(ab, bloecke - auslauf)).coerceAtLeast(0)

    /** A CD written track-at-once ends every track with 2 run-out blocks. */
    const val CD_AUSLAUF = 2L
}
