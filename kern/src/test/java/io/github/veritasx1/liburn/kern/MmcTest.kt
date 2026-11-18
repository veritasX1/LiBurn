package io.github.veritasx1.liburn.kern

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MmcTest {
    private val lw = FalschesLaufwerk()
    private val mmc = Mmc(BulkOnly(lw))

    @Test
    fun `inquiry nennt den Brenner`() {
        val l = mmc.inquiry()
        assertEquals("HL-DT-ST DVDRAM GP65NB60", l.name)
        assertEquals("PF00", l.revision)
        assertTrue(l.istBrenner)
    }

    @Test
    fun `faehigkeiten aus den Features`() {
        val f = mmc.faehigkeiten()
        assertTrue(f.cdR && f.cdRw && f.tao && f.sao)
        assertTrue(f.dvdMinusR && f.dvdMinusRw && f.dvdPlusR && f.dvdPlusRw)
        assertTrue(f.dvdMinusRDl && f.dvdPlusRDl && f.doppelschicht)
        assertTrue(f.bufe && f.testSchreiben && f.liestDvd)
        assertFalse("das R-W-Bit fehlt wie beim VW-BN1 – nur ein Hinweis", f.cdTextHinweis)
        assertTrue(0x1B in f.profile)
    }

    @Test
    fun `leere CD-R mit Platz in Bloecken`() {
        val m = mmc.medium()!!
        assertEquals("CD-R", m.art)
        assertEquals(Zustand.LEER, m.zustand)
        assertEquals(359_847L, m.freieBloecke)
        assertEquals(359_847L / 75, m.freiSekundenAudio)        // 79:57
        assertEquals(0L, m.belegteBloecke)
        assertFalse(m.kannLoeschen)
    }

    @Test
    fun `beschriebene DVD+RW belegt und abgeschlossen`() {
        lw.profil = 0x1A; lw.discStatus = 2; lw.loeschbar = true; lw.kapazitaet = 2_295_104
        val m = mmc.medium()!!
        assertEquals("DVD+RW", m.art)
        assertEquals(Zustand.ABGESCHLOSSEN, m.zustand)
        assertEquals(0L, m.freieBloecke)
        assertEquals(2_295_104L * 2048, m.belegtBytes)
        assertFalse("DVD+RW wird überschrieben, nicht gelöscht", m.kannLoeschen)
        assertTrue(m.istDvd)
    }

    @Test
    fun `ohne Medium null und Sense keinMedium`() {
        lw.profil = 0
        assertNull(mmc.medium())
        assertTrue(mmc.bereit()!!.keinMedium)
    }

    @Test
    fun `CD-RW schnell loeschen mit Fortschritt`() {
        lw.profil = 0x0A; lw.discStatus = 2; lw.loeschbar = true; lw.kapazitaet = 300_000
        assertTrue(mmc.medium()!!.kannLoeschen)
        mmc.loeschen(schnell = true)
        val werte = generateSequence { mmc.fortschritt() }.toList()
        assertEquals(listOf(0.5f, 0.5f, 65535f / 65536f), werte)
        assertNull(mmc.fortschritt())
    }

    @Test
    fun `nicht loeschbar gibt ScsiFehler mit Sense`() {
        try {
            mmc.loeschen(schnell = false)
            fail()
        } catch (e: ScsiFehler) {
            assertEquals(5, e.sense!!.key)
            assertEquals(0x30, e.sense!!.asc)
        }
    }

    @Test
    fun `Stall in der Datenphase wird geloest`() {
        lw.stallBeiDaten = true
        val d = BulkOnly(lw).befehl(byteArrayOf(0x12, 0, 0, 0, 36, 0), Richtung.LESEN, 36)
        assertEquals(0, d.size)
        assertEquals(1, lw.halt)
        lw.stallBeiDaten = false
        assertEquals("PF00", mmc.inquiry().revision)
    }

    @Test
    fun `auswerfen schickt ALLOW und START STOP`() {
        mmc.auswerfen()
        assertEquals(listOf(0x1E, 0x1B), lw.befehle.takeLast(2))
    }

    @Test
    fun `Sense mit Fortschritt lesen`() {
        val d = ByteArray(18).also { it[0] = 0x70; it[2] = 2; it[12] = 4; it[13] = 7; it[15] = 0x80.toByte(); it[16] = 0x40 }
        val s = Sense.aus(d)!!
        assertTrue(s.beschaeftigt)
        assertEquals(0.25f, s.fortschritt!!, 0.0001f)
    }

    @Test
    fun `abgeschlossene Audio-CD-R mit TOC und ATIP`() {
        // Michelle 18.11.: shown as „CD-ROM, Belegt 9,4 MB“ – it is a CD-R with 3 audio tracks, 1:04
        lw.profil = 0x08; lw.discStatus = 2; lw.kapazitaet = 4800; lw.atip = false
        lw.spuren = listOf(Triple(1, 0L, true), Triple(2, 1500L, true), Triple(3, 3300L, true)); lw.ausgang = 4800
        val m = mmc.medium()!!
        assertEquals("CD-R", m.artGenau)
        assertTrue(m.istAudioCd)
        assertEquals(3, m.audioSpuren)
        assertEquals(64L, m.audioSekunden)
        lw.atip = null
        assertEquals("CD-ROM", mmc.medium()!!.artGenau)
    }

    @Test
    fun `Ladeart und Klartext`() {
        assertEquals(2, mmc.ladeArt())
        lw.ladeArt = 1
        assertEquals(1, mmc.ladeArt())
        try {
            mmc.loeschen(schnell = true)
            fail()
        } catch (e: ScsiFehler) {
            assertEquals("Diese Scheibe lässt sich nicht löschen.", e.message)
        }
    }

    @Test
    fun `Audio lesen mit Kratzer`() {
        val d = mmc.audioLesen(100, 5)
        assertEquals(5 * 2352, d.size)
        assertEquals(((100L * 3) % 251).toByte(), d[0])
        lw.kaputt = setOf(102L)
        val fehler = mutableListOf<Long>()
        val e = mmc.audioLesen(100, 5) { fehler += it }
        assertEquals(listOf(102L), fehler)
        assertTrue(e.copyOfRange(2 * 2352, 3 * 2352).all { it == 0.toByte() })   // silence where it could not be read
        assertEquals(((103L * 3) % 251).toByte(), e[3 * 2352])                      // the rest is there
    }
}
