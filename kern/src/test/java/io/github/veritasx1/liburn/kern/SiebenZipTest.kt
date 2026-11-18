package io.github.veritasx1.liburn.kern

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class SiebenZipTest {
    private val zeit = 1_795_000_000_000L

    private fun datei(name: String, n: Int, saat: Int) = ByteArray(n) { ((it * 31 + saat) % 251).toByte() }.let { d ->
        Datei(name, d.size.toLong(), zeit, { d.inputStream() })
    }

    @Test
    fun `Archiv hat die angesagte Laenge und den Schluessel wie 7-Zip`() {
        val baum = Ordner("", zeit, mutableListOf(datei("Brief an Erika.txt", 1234, 1), datei("leer.txt", 0, 0),
            Ordner("Fotos Sylt", zeit, mutableListOf(datei("Strand – Möwe.jpg", 300_000, 2), datei("groß.bin", 600_001, 3))),
            Ordner("leerer Ordner", zeit)))
        val z = SiebenZip(baum, "Geheim 123!")
        val bytes = z.oeffnen().readBytes()
        assertEquals(z.groesse, bytes.size.toLong())
        assertEquals("7z", String(bytes, 0, 2))
        // for the check with the real 7-Zip outside the test (7z t -p'Geheim 123!')
        File("build/siebenzip-probe.7z").writeBytes(bytes)
        // 7-Zip's key derivation, 2^0 rounds: SHA-256(salt ‖ password UTF-16LE ‖ 0…0)
        val einfach = SiebenZip.schluessel("a", byteArrayOf(1, 2), 0)
        val erwartet = java.security.MessageDigest.getInstance("SHA-256").digest(byteArrayOf(1, 2, 'a'.code.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0))
        assertEquals(erwartet.toList(), einfach.toList())
    }

    @Test
    fun `LiBurn oeffnet sein Archiv wieder, falsches Passwort wird erkannt`() {
        val inhalte = mapOf("a.txt" to 1234, "Fotos/b.jpg" to 300_000, "Fotos/c.bin" to 600_001, "Fotos/leer.txt" to 0)
        val baum = Ordner("", zeit, mutableListOf(datei("a.txt", 1234, 1),
            Ordner("Fotos", zeit, mutableListOf(datei("b.jpg", 300_000, 2), datei("c.bin", 600_001, 3), datei("leer.txt", 0, 0))),
            Ordner("Leer", zeit)))
        val bytes = SiebenZip(baum, "Pass wort ü").oeffnen().readBytes()
        val lesen = { pos: Long, n: Int -> bytes.copyOfRange(pos.toInt(), (pos + n).toInt()) }
        try { SiebenZipLeser(lesen, "falsch"); org.junit.Assert.fail("falsches Passwort nicht bemerkt") } catch (_: SiebenZipLeser.FalschesPasswort) {}
        val z = SiebenZip(baum, "x")
        val zb = z.oeffnen().readBytes()
        assertEquals(z.kennung, SiebenZipLeser.kennung { pos, n -> zb.copyOfRange(pos.toInt(), (pos + n).toInt()) })
        val l = SiebenZipLeser(lesen, "Pass wort ü")
        assertEquals(listOf("a.txt", "Fotos", "Fotos/b.jpg", "Fotos/c.bin", "Fotos/leer.txt", "Leer"), l.dateien.map { it.pfad })
        assertEquals(listOf(false, true, false, false, false, true), l.dateien.map { it.ordner })
        val saat = mapOf("a.txt" to 1, "Fotos/b.jpg" to 2, "Fotos/c.bin" to 3, "Fotos/leer.txt" to 0)
        var gesehen = 0
        l.auspacken { d, ein ->
            if (!d.ordner) {
                val n = inhalte.getValue(d.pfad)
                assertEquals(d.pfad, ByteArray(n) { ((it * 31 + saat.getValue(d.pfad)) % 251).toByte() }.toList(), ein.readBytes().toList())
                gesehen++
            }
        }
        assertEquals(4, gesehen)
        assertEquals(zeit / 1000, l.dateien[0].zeit / 1000)
    }
}
