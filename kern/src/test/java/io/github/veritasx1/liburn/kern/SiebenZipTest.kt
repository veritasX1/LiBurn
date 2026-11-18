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
}
