package io.github.veritasx1.liburn.kern

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest

/** The file system LiBurn makes: block layout, descriptors, names – and real images in build/iso-probe/ for checking them
 *  with isoinfo/xorriso (Claude checks them on Ubuntu). */
class IsoBildTest {
    private val zeit = 1_763_460_000_000L     // 18.11.2025, fixed so the image is the same every time

    private fun inhalt(n: Int, saat: Int) = ByteArray(n) { ((it * 31 + saat) % 251).toByte() }

    private fun datei(name: String, n: Int, saat: Int) = Datei(name, n.toLong(), zeit, { ByteArrayInputStream(inhalt(n, saat)) })

    private fun baum(): Ordner {
        val musik = Ordner("Musik", zeit, mutableListOf(datei("01 Ein sehr langer Liedtitel mit Umlauten äöü.flac", 70_000, 1),
            datei("02 Zweites Lied.flac", 5000, 2), Ordner("Leer", zeit)))
        return Ordner("", zeit, mutableListOf(musik, datei("Liesmich.txt", 123, 3), datei("liesmich.TXT", 77, 4),
            datei("groß.bin", 300_000, 5), datei("leer.dat", 0, 6)))
    }

    private fun bild(b: IsoBild): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val sha = b.schreiben { out.write(it) }
        val d = out.toByteArray()
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(d), sha)
        return d
    }

    @Test
    fun `Bloecke und Deskriptoren`() {
        val b = IsoBild(baum(), "Testdaten 18.11.", datum = zeit, polster = 0)
        val d = bild(b)
        assertEquals(b.bloecke * 2048, d.size.toLong())
        assertEquals("CD001", String(d, 16 * 2048 + 1, 5))
        assertEquals(1, d[16 * 2048].toInt()); assertEquals(2, d[17 * 2048].toInt()); assertEquals(0xFF, d[18 * 2048].toInt() and 0xFF)
        assertEquals("TESTDATEN_18_11_", String(d, 16 * 2048 + 40, 32).trim())
        assertEquals("%/E", String(d, 17 * 2048 + 88, 3))
        val raum = (d[16 * 2048 + 80].toLong() and 0xFF) or ((d[16 * 2048 + 81].toLong() and 0xFF) shl 8) or ((d[16 * 2048 + 82].toLong() and 0xFF) shl 16)
        assertEquals(b.bloecke, raum)
    }

    @Test
    fun `immer gleich und mit Polster`() {
        val a = bild(IsoBild(baum(), "X", datum = zeit))
        val b = bild(IsoBild(baum(), "X", datum = zeit))
        assertArrayEquals(a, b)
        assertTrue(a.copyOfRange(a.size - 150 * 2048, a.size).all { it == 0.toByte() })
    }

    @Test
    fun `Proben fuer isoinfo`() {
        val ziel = File("build/iso-probe").apply { mkdirs() }
        File(ziel, "probe.iso").writeBytes(bild(IsoBild(baum(), "Testdaten", datum = zeit)))
        // several extents: limit 64 KiB – groß.bin (300 000 bytes) gets 5
        File(ziel, "extents.iso").writeBytes(bild(IsoBild(baum(), "Extents", datum = zeit, extentGrenze = 65536)))
        // a further session from block 1000 (addresses absolute; written only the new part)
        File(ziel, "sitzung2.bin").writeBytes(bild(IsoBild(baum(), "Sitzung2", startLba = 1000, datum = zeit, polster = 0)))
        for (i in 0 until 3) File(ziel, "inhalt$i.bin").writeBytes(inhalt(listOf(70_000, 300_000, 77)[i], listOf(1, 5, 4)[i]))
    }
}
