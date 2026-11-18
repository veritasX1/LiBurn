package io.github.veritasx1.liburn.kern

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class AudioTest {
    private val text = CdText("Testalbum Übermut", "Testband", listOf("Erstes Lied", "Zweites – mit Ümläuten", "Drei"),
        listOf("Testband", "Testband", "Gast"))

    @Test
    fun `CD-Text Packs mit CRC und Groessenpack`() {
        val p = text.packs()
        assertTrue(p.all { it.size == 18 && CdText.crcStimmt(it) })
        assertEquals(listOf(0x80, 0x81, 0x8F), p.map { it[0].toInt() and 0xFF }.distinct())
        assertEquals((0 until p.size).toList(), p.map { it[2].toInt() and 0xFF })            // sequence numbers
        val info = p.filter { (it[0].toInt() and 0xFF) == 0x8F }.flatMap { it.copyOfRange(4, 16).toList() }
        assertEquals(3, info[2].toInt())                                                        // last track
        assertEquals(p.size - 1, info[20].toInt())
        assertEquals(CdText.DEUTSCH, info[28].toInt())
        val lesen = CdText.lesen(p)
        assertEquals("Zweites – mit Ümläuten".replace('–', '?'), lesen[0x80]!![2])
        assertEquals("Testalbum Übermut", lesen[0x80]!![0])
        assertEquals("Gast", lesen[0x81]!![3])
    }

    @Test
    fun `sechs Bit hin und zurueck`() {
        val p = text.packs()[1]
        val s = ByteArray(24)
        CdText.achtZuSechs(p, s, 0)
        assertTrue(s.all { (it.toInt() and 0xC0) == 0 })
        assertArrayEquals(p, CdText.sechsZuAcht(s, 0))
    }

    @Test
    fun `Cue-Sheet mit Vorlauf, Pausen und Lead-out`() {
        val spuren = listOf(AudioSpur("a", "x", 1000, 150), AudioSpur("b", "x", 2000, 0), AudioSpur("c", "x", 500, 150))
        val c = CueSheet.bauen(spuren, mitCdText = true)
        val e = c.toList().chunked(8)
        assertEquals(0x41, e[0][3].toInt())                                  // lead-in with CD-Text from the host
        assertEquals(listOf(1, 0, 0, 0, 0), listOf(e[1][1], e[1][2], e[1][5], e[1][6], e[1][7]).map { it.toInt() })  // track 1 index 0 at 00:00:00
        assertEquals(listOf(1, 1, 0, 2, 0), listOf(e[2][1], e[2][2], e[2][5], e[2][6], e[2][7]).map { it.toInt() })  // index 1 at 00:02:00
        assertEquals(2, e[3][1].toInt()); assertEquals(1, e[3][2].toInt())   // track 2 without pause: only index 1
        assertEquals(3, e[4][1].toInt()); assertEquals(0, e[4][2].toInt())   // track 3 pause
        val ende = e.last()
        assertEquals(0xAA, ende[1].toInt() and 0xFF)
        val f = 150 + 1000 + 2000 + 150 + 500
        assertEquals(listOf(f / 4500, f / 75 % 60, f % 75), listOf(ende[5], ende[6], ende[7]).map { it.toInt() })
        assertEquals(3650L, CueSheet.programm(spuren))
    }

    @Test
    fun `Audio-CD am Stueck mit CD-Text, zurueckgelesen`() {
        val lw = FalschesLaufwerk()
        val mmc = Mmc(BulkOnly(lw))
        val spuren = listOf(AudioSpur("Erstes Lied", "Testband", 300), AudioSpur("Zweites – mit Ümläuten", "Testband", 200, 75),
            AudioSpur("Drei", "Gast", 100, 150))
        val ab = AudioBrennvorgang(mmc)
        ab.brennen(mmc.medium()!!, spuren, text, { spur, senke ->
            val n = spuren[spur].bloecke.toInt() * 2352
            senke(ByteArray(n) { ((it / 4 + spur * 7) % 200).toByte() })
        })
        assertEquals(2, lw.schreibart)
        assertTrue(lw.audioModus)
        assertEquals(0x41, lw.cue[3].toInt())
        assertEquals(-11634L, lw.roh.keys.min())
        assertEquals(96, lw.roh[-11634L]!!.size)
        assertEquals(2352, lw.roh[-150L]!!.size)
        assertTrue(lw.roh[-150L]!!.all { it == 0.toByte() })                                 // pregap silence
        assertEquals(300L + 75 + 200 + 150 + 100, lw.roh.keys.filter { it >= 0 }.size.toLong())
        assertEquals(((0 / 4 + 0) % 200).toByte(), lw.roh[0L]!![0])
        assertTrue(lw.roh[300L]!!.all { it == 0.toByte() })                                  // the pause before track 2
        assertTrue(ab.cdTextPruefen(text))
    }

    @Test
    fun `Resampler 48 kHz Sinus bleibt 1 kHz`() {
        val r = Resampler(48_000, 1)
        val ein = ShortArray(48_000) { (10_000 * sin(2 * PI * 1000 * it / 48_000.0)).toInt().toShort() }
        val aus = r.umsetzen(ein.copyOfRange(0, 24_000)) + r.umsetzen(ein.copyOfRange(24_000, 48_000), ende = true)
        val frames = aus.size / 2
        assertTrue("$frames", frames in 44_000..44_200)
        val links = ShortArray(frames) { aus[2 * it] }
        var nulldurchgaenge = 0
        for (i in 1000 until frames - 1000) if ((links[i - 1] < 0) != (links[i] < 0)) nulldurchgaenge++
        val hz = nulldurchgaenge / 2.0 / ((frames - 2000) / 44_100.0)
        assertEquals(1000.0, hz, 5.0)
        assertTrue(links.drop(1000).take(40_000).maxOf { it.toInt() } in 9_500..10_500)
    }

    @Test
    fun `Pegel bringt leise und laute Titel zusammen`() {
        val leise = Pegel().apply { messen(ShortArray(44_100 * 2) { (3000 * sin(it / 20.0)).toInt().toShort() }) }
        val laut = Pegel().apply { messen(ShortArray(44_100 * 2) { (20000 * sin(it / 20.0)).toInt().toShort() }) }
        val gl = Pegel.verstaerkung(leise); val gk = Pegel.verstaerkung(laut)
        assertTrue(gl > 1 && gk < 1)
        assertEquals(leise.laut() * gl, laut.laut() * gk, 300.0)
        assertTrue(leise.spitze * gl <= 32767)
        // very quiet: at most +12 dB (4×) – it stays quieter rather than pumping up noise
        val sehrLeise = Pegel().apply { messen(ShortArray(44_100 * 2) { (500 * sin(it / 20.0)).toInt().toShort() }) }
        assertEquals(4.0, Pegel.verstaerkung(sehrLeise), 0.001)
    }
}
