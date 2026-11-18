package io.github.veritasx1.liburn.kern

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class BrennenTest {
    private val zeit = 1_763_460_000_000L
    private fun inhalt(n: Int, s: Int) = ByteArray(n) { ((it * 7 + s) % 253).toByte() }
    private fun baum(vararg namen: String) = Ordner("", zeit, namen.mapIndexed { i, n ->
        Datei(n, 50_000L + i * 1000, zeit, { ByteArrayInputStream(inhalt(50_000 + i * 1000, i)) }) as Eintrag }.toMutableList())

    private fun abbild(b: IsoBild) = Abbild(b.bloecke) { senke -> b.schreiben(senke) }

    private fun bild(lw: FalschesLaufwerk, von: Long, bloecke: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (i in 0 until bloecke) out.write(lw.scheibe[von + i] ?: ByteArray(2048))
        return out.toByteArray()
    }

    @Test
    fun `CD-R abschliessen TAO und pruefen`() {
        val lw = FalschesLaufwerk().apply { vollJede = 5 }
        val mmc = Mmc(BulkOnly(lw))
        val phasen = mutableListOf<Phase>()
        val b = Brennvorgang(mmc, object : Beobachter { override fun phase(p: Phase) { phasen += p } })
        val m = mmc.medium()!!
        val iso = IsoBild(baum("a.txt", "b.txt"), "CD", datum = zeit)
        val sha = b.brennen(m, abbild(iso), b.startAdresse(m), abschliessen = true)
        assertEquals(1, lw.schreibart)                       // track at once
        assertFalse(lw.mehrsitzungOffen)
        assertEquals(listOf(1, 2), lw.geschlossen)
        assertEquals(2, lw.discStatus)
        assertTrue(lw.scheibe.size >= Brennvorgang.CD_MINDESTSPUR)
        assertTrue(b.pruefen(0, iso.bloecke, sha))
        assertEquals(listOf(Phase.VORBEREITEN, Phase.BRENNEN, Phase.ABSCHLIESSEN, Phase.PRUEFEN, Phase.FERTIG), phasen)
        lw.scheibe[20]!![5] = 99                              // a bad block is found
        assertFalse(b.pruefen(0, iso.bloecke, sha))
    }

    @Test
    fun `DVD-R abgeschlossen per DAO mit reservierter Spur`() {
        val lw = FalschesLaufwerk().apply { profil = 0x11; frei = 2_298_496 }
        val mmc = Mmc(BulkOnly(lw))
        val m = mmc.medium()!!
        val iso = IsoBild(baum("x.bin"), "DVD", datum = zeit, polster = 0)
        Brennvorgang(mmc).brennen(m, abbild(iso), 0, abschliessen = true)
        assertEquals(2, lw.schreibart)
        assertEquals((iso.bloecke + 15) / 16 * 16, lw.reserviert)
        assertEquals(0L, lw.scheibe.size.toLong() % 16)
        assertTrue(lw.geschlossen.isEmpty())
    }

    @Test
    fun `DVD+RW leer wird formatiert und ab 0 beschrieben`() {
        val lw = FalschesLaufwerk().apply { profil = 0x1A; loeschbar = true; frei = 2_295_104 }
        val mmc = Mmc(BulkOnly(lw))
        val m = mmc.medium()!!
        val b = Brennvorgang(mmc)
        assertEquals(0L, b.startAdresse(m))
        val iso = IsoBild(baum("y.bin"), "RW", datum = zeit, polster = 0)
        val sha = b.brennen(m, abbild(iso), 0, abschliessen = true)
        assertTrue(lw.formatiert)
        assertTrue(b.pruefen(0, iso.bloecke, sha))
    }

    @Test
    fun `Abbruch waehrend des Brennens`() {
        val lw = FalschesLaufwerk()
        val mmc = Mmc(BulkOnly(lw))
        val ab = AtomicBoolean(false)
        val b = Brennvorgang(mmc, object : Beobachter { override fun fortschritt(fertig: Long, gesamt: Long) { if (fertig > 64) ab.set(true) } }, ab)
        try {
            b.brennen(mmc.medium()!!, abbild(IsoBild(baum("a", "b", "c"), "X", datum = zeit)), 0, true)
            org.junit.Assert.fail()
        } catch (_: Abgebrochen) {
        }
        assertTrue(lw.geschlossen.isEmpty())
    }

    @Test
    fun `zweite Sitzung zeigt alte und neue Dateien`() {
        val lw = FalschesLaufwerk()
        val mmc = Mmc(BulkOnly(lw))
        val b = Brennvorgang(mmc)
        val s1 = IsoBild(baum("alt1.txt", "gleich.txt"), "S1", datum = zeit)
        b.brennen(mmc.medium()!!, abbild(s1), 0, abschliessen = false)
        assertTrue(lw.mehrsitzungOffen)
        assertEquals(1, lw.discStatus)
        // the drive starts the next session after lead-out and lead-in – here simply some blocks further
        lw.nwa = lw.nwa + 6900
        val m2 = mmc.medium()!!
        assertEquals(Zustand.ANGEFANGEN, m2.zustand)
        val start2 = b.startAdresse(m2)
        val alt = AlteSitzung.lesen({ lba, n -> mmc.lesen(lba, n) }, 0)!!
        assertEquals(setOf("alt1.txt", "gleich.txt"), alt.kinder.map { it.name }.toSet())
        val neu = AlteSitzung.zusammenfuehren(alt, baum("neu.txt", "gleich.txt"))
        val s2 = IsoBild(neu, "S2", startLba = start2, datum = zeit, polster = 0)
        b.brennen(m2, abbild(s2), start2, abschliessen = true)
        lw.sitzungStart = start2
        val wieder = AlteSitzung.lesen({ lba, n -> mmc.lesen(lba, n) }, mmc.letzteSitzungStart()!!)!!
        assertEquals(setOf("alt1.txt", "gleich.txt", "neu.txt"), wieder.kinder.map { it.name }.toSet())
        // the old file points into session 1, the replaced one into session 2
        val alt1 = wieder.kinder.first { it.name == "alt1.txt" } as Datei
        assertTrue(alt1.alteExtents!![0].first < start2)
        val gleich = wieder.kinder.first { it.name == "gleich.txt" } as Datei
        assertTrue(gleich.alteExtents!![0].first >= start2)
        assertArrayEquals(inhalt(51_000, 1), bild(lw, gleich.alteExtents!![0].first, 25).copyOf(51_000))
        // for xorriso on Ubuntu: the whole disc as a file
        val ende = lw.scheibe.keys.max() + 1
        File("build/iso-probe").mkdirs()
        File("build/iso-probe/zwei-sitzungen.iso").writeBytes(bild(lw, 0, ende))
        File("build/iso-probe/zwei-sitzungen.start").writeText(start2.toString())
    }
}

class Brennen2Test {
    private val zeit = 1_763_460_000_000L
    private fun datei(n: String, g: Int, s: Int) = Datei(n, g.toLong(), zeit, { ByteArrayInputStream(ByteArray(g) { ((it + s) % 251).toByte() }) })

    @Test
    fun `DVD+RW anhaengen ohne Sitzungsverlust`() {
        val lw = FalschesLaufwerk().apply { profil = 0x1A; loeschbar = true; frei = 2_295_104 }
        val mmc = Mmc(BulkOnly(lw))
        val b = Brennvorgang(mmc)
        val s1 = IsoBild(Ordner("", zeit, mutableListOf(datei("eins.jpg", 40_000, 1))), "Korb", datum = zeit, polster = 0)
        b.brennen(mmc.medium()!!, Abbild(s1.bloecke) { s1.schreiben(it) }, 0, abschliessen = false)
        lw.discStatus = 2
        val m = mmc.medium()!!
        val start = b.startAdresse(m, anhaengen = true)
        assertEquals((s1.bloecke + 15) / 16 * 16, start)
        val alt = AlteSitzung.lesen({ l, n -> mmc.lesen(l, n) }, 0)!!
        val neu = AlteSitzung.zusammenfuehren(alt, Ordner("", zeit, mutableListOf(datei("zwei.jpg", 30_000, 2))))
        val s2 = IsoBild(neu, "Korb", startLba = start, datum = zeit, polster = 0)
        b.brennen(m, Abbild(s2.bloecke) { s2.schreiben(it) }, start, abschliessen = false)
        val danach = AlteSitzung.lesen({ l, n -> mmc.lesen(l, n) }, 0)!!
        assertEquals(setOf("eins.jpg", "zwei.jpg"), danach.kinder.map { it.name }.toSet())
        assertEquals(start + s2.bloecke, b.volumenEnde(0))
    }

    @Test
    fun `offene CD-R spaeter abschliessen`() {
        // Michelle 18.11.: „Abgeschlossen“ was said, the disc stayed open – CLOSE SESSION on an empty session does nothing
        val lw = FalschesLaufwerk()
        val mmc = Mmc(BulkOnly(lw))
        val b = Brennvorgang(mmc)
        val s1 = IsoBild(Ordner("", zeit, mutableListOf(datei("a.jpg", 10_000, 1))), "Offen", datum = zeit)
        b.brennen(mmc.medium()!!, Abbild(s1.bloecke) { s1.schreiben(it) }, 0, abschliessen = false)
        assertEquals(1, lw.discStatus)
        try {
            b.abschliessen(mmc.medium()!!)
            org.junit.Assert.fail("darf nicht „abgeschlossen“ melden")
        } catch (e: IllegalStateException) {
            assertEquals(Brennvorgang.NICHT_ABGESCHLOSSEN, e.message)
        }
        assertEquals(1, lw.discStatus)
        // the way that works: a last, small session that allows no further one, with what is on the disc
        lw.nwa += 6900
        val m = mmc.medium()!!
        val start = b.startAdresse(m)
        val alt = AlteSitzung.lesen({ l, n -> mmc.lesen(l, n) }, 0)!!
        val letzte = IsoBild(AlteSitzung.zusammenfuehren(alt, Ordner("", zeit)), b.volumenName(0) ?: "X", startLba = start, datum = zeit)
        b.brennen(m, Abbild(letzte.bloecke) { letzte.schreiben(it) }, start, abschliessen = true)
        assertEquals(2, lw.discStatus)
        assertFalse(lw.mehrsitzungOffen)
        assertEquals("OFFEN", b.volumenName(start))
    }

    @Test
    fun `Laufwerk ohne Immed wie der VW-BN1`() {
        // Michelle 18.11.: „Brennen ging nicht: Das kann dieses Laufwerk nicht.“ at „Abschließen“
        val lw = FalschesLaufwerk().apply { keinImmed = true }
        val mmc = Mmc(BulkOnly(lw))
        val b = Brennvorgang(mmc)
        val s = IsoBild(Ordner("", zeit, mutableListOf(datei("a.jpg", 20_000, 1))), "X", datum = zeit)
        val sha = b.brennen(mmc.medium()!!, Abbild(s.bloecke) { s.schreiben(it) }, 0, abschliessen = false)
        assertEquals(listOf(1, 2), lw.geschlossen)
        assertEquals(2, lw.befehle.count { it == 0x35 })              // with Immed refused, then without
        assertTrue(b.pruefen(0, s.bloecke, sha))
    }

    @Test
    fun `abgebrochene offene Spur wird geschlossen und nicht uebernommen`() {
        val lw = FalschesLaufwerk()
        val mmc = Mmc(BulkOnly(lw))
        val b = Brennvorgang(mmc)
        // the broken-off burn: write page set, 460 blocks written, then nothing more
        val s1 = IsoBild(Ordner("", zeit, mutableListOf(datei("gross.jpg", 2_000_000, 1))), "Kaputt", datum = zeit)
        mmc.schreibParameter(1, offenLassen = true, dvd = false)
        val teil = java.io.ByteArrayOutputStream()
        s1.schreiben { if (teil.size() < 460 * 2048) teil.write(it) }
        mmc.schreiben(0, teil.toByteArray().copyOf(460 * 2048))
        val m = mmc.medium()!!
        assertEquals(Zustand.ANGEFANGEN, m.zustand)
        assertFalse(b.abbildVollstaendig(0))                          // its volume ends far beyond what was written
        assertTrue(b.offeneSpurSchliessen(m))
        assertEquals(listOf(1, 2), lw.geschlossen)
        assertFalse(b.offeneSpurSchliessen(mmc.medium()!!))          // only once
    }

    @Test
    fun `kurze Antwort beim Lesen wird nachgeholt`() {
        // Michelle 18.11.: a rip lost 26 KB at a cell change without any error – the drive handed fewer blocks than asked
        val lw = FalschesLaufwerk()
        val mmc = Mmc(BulkOnly(lw))
        val s = IsoBild(Ordner("", zeit, mutableListOf(datei("v.vob", 200_000, 3))), "X", datum = zeit, polster = 0)
        val sha = Brennvorgang(mmc).brennen(mmc.medium()!!, Abbild(s.bloecke) { s.schreiben(it) }, 0, abschliessen = true)
        lw.hoechstensBloecke = 13
        val d = mmc.lesen(0, 32)
        assertEquals(32 * 2048, d.size)
        assertTrue(Brennvorgang(mmc).pruefen(0, s.bloecke, sha))
    }

    @Test
    fun `Retter findet die guten Bloecke hinter einem Schaden`() {
        val lw = FalschesLaufwerk()
        val mmc = Mmc(BulkOnly(lw))
        val s = IsoBild(Ordner("", zeit, mutableListOf(datei("v.vob", 9_000_000, 5))), "X", datum = zeit, polster = 0)
        Brennvorgang(mmc).brennen(mmc.medium()!!, Abbild(s.bloecke) { s.schreiben(it) }, 0, abschliessen = true)
        val n = s.bloecke
        for (fall in listOf(1000L until 1300L, 1000L until n, 0L until 2500L)) {
            lw.kaputt = fall.toSet()
            val gelesen = java.io.ByteArrayOutputStream()
            val luecken = mutableListOf<Pair<Long, Long>>()
            Retter(mmc).lesen(0, n, { gelesen.write(it) }, { a, b -> luecken += a to b })
            // exactly the damage is missing – nothing readable before or behind it
            val fehlt = minOf(fall.last + 1, n) - fall.first
            assertEquals("Fall $fall", listOf(fall.first to fehlt), luecken)
            assertEquals("Fall $fall", (n - fehlt) * 2048, gelesen.size().toLong())
        }
    }

    @Test
    fun `Unit Attention nach einem Reset wird wiederholt, nicht kein Medium`() {
        val lw = FalschesLaufwerk()
        val mmc = Mmc(BulkOnly(lw))
        lw.einheitAchtung = 2
        assertTrue(mmc.medium() != null)
        assertEquals(0, lw.einheitAchtung)
    }
}
