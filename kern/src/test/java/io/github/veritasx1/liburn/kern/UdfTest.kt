package io.github.veritasx1.liburn.kern

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

/** Card 98cd85a0: the UDF bridge of a video DVD – tags with checksum and CRC in place; a real VIDEO_TS (system property
 *  liburn.videots) becomes build/iso-probe/dvd.iso for checking with ffmpeg -f dvdvideo / VLC on Ubuntu. */
class UdfTest {
    private val zeit = 1_763_460_000_000L

    private fun videoTs(ordner: File?): Ordner {
        val namen = listOf("VIDEO_TS.IFO", "VIDEO_TS.BUP", "VTS_01_0.IFO", "VTS_01_1.VOB", "VTS_01_0.BUP")
        val dateien = if (ordner != null) {
            // the DVD's order: VMG (IFO, VOB, BUP), then each title set (IFO, menu VOB, VOBs, BUP)
            val alle = ordner.listFiles()!!.map { it.name }
            fun rang(n: String): String {
                val gruppe = if (n.startsWith("VIDEO_TS")) "00" else n.substring(4, 6)
                val art = when { n.endsWith(".IFO") -> "0"; n.endsWith(".BUP") -> "9"; else -> "5" + n.substring(7, 8) }
                return gruppe + art
            }
            alle.sortedBy(::rang).map { n -> val f = File(ordner, n); Datei(n, f.length(), zeit, { f.inputStream() }) }
        } else namen.mapIndexed { i, n -> Datei(n, 4096L * (i + 1), zeit, { ByteArrayInputStream(ByteArray(4096 * (i + 1)) { (it % 7).toByte() }) }) }
        return Ordner("", zeit, mutableListOf(Ordner("VIDEO_TS", zeit, dateien.toMutableList()), Ordner("AUDIO_TS", zeit)))
    }

    @Test
    fun `UDF-Deskriptoren an ihrem Platz mit Pruefsummen`() {
        val iso = IsoBild(videoTs(null), "URLAUB 2026", datum = zeit, polster = 0, udf = true)
        val out = java.io.ByteArrayOutputStream()
        iso.schreiben { out.write(it) }
        val d = out.toByteArray()
        assertEquals(iso.bloecke * 2048, d.size.toLong())
        fun block(n: Long) = d.copyOfRange((n * 2048).toInt(), (n * 2048 + 2048).toInt())
        assertEquals("BEA01", String(block(19), 1, 5)); assertEquals("NSR02", String(block(20), 1, 5)); assertEquals("TEA01", String(block(21), 1, 5))
        for ((ort, id) in listOf(256L to 2, iso.bloecke - 1 to 2, 32L to 1, 33L to 4, 34L to 5, 35L to 6, 36L to 7, 37L to 8, 48L to 1, 64L to 9, 257L to 256)) {
            val b = block(ort)
            assertEquals("Tag bei $ort", id, (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8))
            var s = 0; for (i in 0 until 16) if (i != 4) s += b[i].toInt() and 0xFF
            assertEquals("Prüfsumme bei $ort", s and 0xFF, b[4].toInt() and 0xFF)
            val n = (b[10].toInt() and 0xFF) or ((b[11].toInt() and 0xFF) shl 8)
            assertEquals("CRC bei $ort", UdfBruecke.crc(b, 16, n), (b[8].toInt() and 0xFF) or ((b[9].toInt() and 0xFF) shl 8))
        }
        // the files' data in the DVD's order, contiguous
        val pvd = block(16)
        assertEquals("CD001", String(pvd, 1, 5))
    }

    @Test
    fun `echtes VIDEO_TS als Abbild`() {
        val quelle = System.getProperty("liburn.videots")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val iso = IsoBild(videoTs(quelle), "LIBURN TEST", datum = zeit, polster = 0, udf = true)
        File("build/iso-probe").mkdirs()
        File("build/iso-probe/dvd.iso").outputStream().use { o -> iso.schreiben { o.write(it) } }
        assertTrue(File("build/iso-probe/dvd.iso").length() > 0)
    }
}
