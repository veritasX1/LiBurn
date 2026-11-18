package io.github.veritasx1.liburn.kern

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reading a damaged disc (Michelle 18.11., Olaf's AVCHD DVD+R DL: unreadable from clip 18 on). Good stretches are read in
 * pieces of 32 blocks; a bad block is tried once more alone, after three bad ones the reader jumps ahead, further each time
 * (16 blocks … 16 MB). Because a jump may land far behind the end of the damage, every jump that ends on a good block –
 * and a last jump that ran to the end – is searched back (halving) for the first good block, so nothing readable behind the
 * damage is lost. The caller gets the data and the gaps in order.
 */
class Retter(private val mmc: Mmc, private val abbruch: AtomicBoolean = AtomicBoolean(false),
             private val zeitMs: Int = 10_000, private val einzelnMs: Int = 8_000) {

    /** Blocks [start] … [start]+[n]: [daten] gets what was read, [luecke] (offset, count) what was not – both in order. */
    fun lesen(start: Long, n: Long, daten: (ByteArray) -> Unit, luecke: (Long, Long) -> Unit, fortschritt: (Long) -> Unit = {}) {
        var s = 0L
        var schlecht = 0
        var sprung = 16L
        var lueckeAb = -1L            // where the current gap began
        var letzterSchlecht = -1L     // the last block known to be bad
        var gesprungen = false        // blocks between letzterSchlecht and s were not tried
        fun einzeln(x: Long) = runCatching { mmc.lesen(start + x, 1, einzelnMs) }.getOrNull()
        fun ersterGuter(schlechtBei: Long, gutBei: Long): Long {
            var lo = schlechtBei; var hi = gutBei
            while (hi - lo > 1) {
                if (abbruch.get()) throw Abgebrochen()
                val mitte = (lo + hi) / 2
                if (einzeln(mitte) != null) hi = mitte else lo = mitte
            }
            return hi
        }
        fun schliessen(bis: Long) { if (lueckeAb in 0 until bis) luecke(lueckeAb, bis - lueckeAb); lueckeAb = -1 }
        while (s < n) {
            if (abbruch.get()) throw Abgebrochen()
            val k = minOf(32L, n - s).toInt()
            val d = runCatching { mmc.lesen(start + s, k, zeitMs) }.getOrNull() ?: einzeln(s)
            if (d != null) {
                if (gesprungen && letzterSchlecht >= 0 && s - letzterSchlecht > 1) {
                    gesprungen = false
                    val g = ersterGuter(letzterSchlecht, s)
                    if (g < s) { s = g; continue }
                }
                gesprungen = false
                schliessen(s)
                daten(d)
                s += d.size / 2048; schlecht = 0; sprung = 16
            } else {
                if (lueckeAb < 0) lueckeAb = s
                letzterSchlecht = s
                schlecht++
                if (schlecht >= 3) {
                    s += minOf(sprung, n - s); gesprungen = true
                    sprung = minOf(sprung * 2, 8192)
                    // ran to the end: is the end itself readable? then look back for where the good part begins
                    if (s >= n && n - 1 > letzterSchlecht && einzeln(n - 1) != null) {
                        s = ersterGuter(letzterSchlecht, n - 1); gesprungen = false; schlecht = 0; sprung = 16
                    }
                } else s += 1
            }
            fortschritt(minOf(s, n))
        }
        schliessen(n)
    }
}
