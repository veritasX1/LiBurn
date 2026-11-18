package io.github.veritasx1.liburn.kern

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile

/** Card d54b6123 (B7): the UDF reader on LiBurn's own UDF images, and on real video DVD images (system property). */
class DvdLeserTest {
    private val zeit = 1_763_460_000_000L

    @Test
    fun `UDF-Leser liest das eigene Abbild`() {
        val inhalt = ByteArray(100_000) { (it % 233).toByte() }
        val baum = Ordner("", zeit, mutableListOf(
            Ordner("VIDEO_TS", zeit, mutableListOf(Datei("VIDEO_TS.IFO", 2048, zeit, { ByteArrayInputStream(ByteArray(2048) { 7 }) }),
                Datei("VTS_01_1.VOB", inhalt.size.toLong(), zeit, { ByteArrayInputStream(inhalt) }))),
            Ordner("AUDIO_TS", zeit)))
        val iso = IsoBild(baum, "TEST", datum = zeit, polster = 0, udf = true)
        val out = java.io.ByteArrayOutputStream(); iso.schreiben { out.write(it) }
        val d = out.toByteArray()
        val udf = UdfLeser({ s, n -> d.copyOfRange((s * 2048).toInt(), ((s + n) * 2048).toInt()) })
        assertEquals(setOf("VIDEO_TS", "AUDIO_TS"), udf.kinder(udf.wurzel).map { it.name }.toSet())
        val vob = udf.finden("video_ts/vts_01_1.vob")!!
        assertEquals(inhalt.size.toLong(), vob.groesse)
        assertArrayEquals(inhalt, udf.dateiLesen(vob))
        assertEquals(zeit, vob.zeit)
    }

    @Test
    fun `echte DVD-Abbilder`() {
        val liste = System.getProperty("liburn.dvdisos")?.split(',')?.map(::File)?.filter { it.isFile } ?: return
        for (f in liste) RandomAccessFile(f, "r").use { r ->
            val lesen: (Long, Int) -> ByteArray = { s, n -> ByteArray(n * 2048).also { r.seek(s * 2048); r.readFully(it) } }
            val titel = DvdLeser(UdfLeser(lesen)).titel()
            println("${f.name}: " + titel.joinToString { "Titel ${it.nummer} ${it.art} ${it.sekunden} s, Kapitel ${it.kapitel}, ${it.sektoren} Sektoren" })
            // Michelle's B4 images: one title, chapters at 0 / 20 / 32.04 s, 47.04 s
            assertEquals(1, titel.size)
            assertEquals(47.04, titel[0].sekunden, 0.05)
            assertEquals(listOf(0.0, 20.0, 32.04), titel[0].kapitel.map { Math.round(it * 100) / 100.0 })
            // the title's sectors begin with an MPEG pack header
            val erster = lesen(titel[0].bereiche[0].first, 1)
            assertEquals(listOf(0, 0, 1, 0xBA), erster.take(4).map { it.toInt() and 0xFF })
            assertTrue(titel[0].sektoren > 8000)
        }
    }
}
