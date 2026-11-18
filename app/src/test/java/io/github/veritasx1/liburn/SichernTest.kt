package io.github.veritasx1.liburn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SichernTest {
    @Test
    fun `CUE hin und zurueck mit CD-Text`() {
        val spuren = listOf(Triple(0L, "Erstes", "Erika"), Triple(15_000L, "Zweites \"Lied\"", ""), Triple(31_337L, "Drittes", "Gast"))
        val text = Sichern.cue("Probe.bin", "Testalbum", "Testband", spuren)
        val c = Sichern.cueLesen(text)
        assertEquals("Testalbum", c.album)
        assertEquals("Testband", c.interpret)
        assertEquals(listOf(0L, 15_000L, 31_337L), c.spuren.map { it.first })
        assertEquals(listOf("Erstes", "Zweites 'Lied'", "Drittes"), c.spuren.map { it.second })
        assertEquals("Erika", c.spuren[0].third)
        // lengths from the starts and the BIN's length; track 1 keeps its 2 s pregap, the gaps stay inside the tracks
        val s = Sichern.spuren(c, 40_000L)
        assertEquals(listOf(15_000L, 16_337L, 8_663L), s.map { it.bloecke })
        assertEquals(listOf(150L, 0L, 0L), s.map { it.pauseVorher })
        assertEquals(listOf("Erika", "Testband", "Gast"), Sichern.cdText(c)!!.interpreten)
    }

    @Test
    fun `CUE ohne CD-Text und MSF`() {
        assertEquals("00:02:00", Sichern.msf(150))
        assertEquals("74:59:74", Sichern.msf(74L * 4500 + 59 * 75 + 74))
        val c = Sichern.cueLesen("FILE \"x.bin\" BINARY\n  TRACK 01 AUDIO\n    INDEX 01 00:00:00\n  TRACK 02 AUDIO\n    INDEX 00 03:00:00\n    INDEX 01 03:02:00\n")
        assertEquals(listOf(0L, 13_650L), c.spuren.map { it.first })
        assertNull(Sichern.cdText(c))
    }
}
