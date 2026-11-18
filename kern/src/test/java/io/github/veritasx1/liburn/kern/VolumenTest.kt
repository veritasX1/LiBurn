package io.github.veritasx1.liburn.kern

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VolumenTest {
    private fun pvd(groesse: Long) = ByteArray(2048).also { d ->
        d[0] = 1; "CD001".toByteArray().copyInto(d, 1)
        for (i in 0..3) { d[80 + i] = (groesse shr (8 * i)).toByte(); d[87 - i] = (groesse shr (8 * i)).toByte() }
    }

    @Test fun eineSitzungWieMichellesCd() {
        // GEHEIMTEST: volume 203, READ CAPACITY 302 (300 minimum track + 2 run-out)
        assertEquals(203L, Volumen.groesse({ if (it == 16L) pvd(203) else null }, listOf(0), 302))
    }

    @Test fun neuesteSitzungZaehlt() {
        val bloecke = mapOf(16L to pvd(400), 11416L to pvd(12000))
        assertEquals(12000L, Volumen.groesse({ bloecke[it] }, listOf(0, 11400), 12302))
    }

    @Test fun ohneIsoKeineGroesse() {
        assertNull(Volumen.groesse({ ByteArray(2048) }, listOf(0), 500))
        assertNull(Volumen.groesse({ throw IllegalStateException("5/21") }, listOf(0), 500))
        assertNull(Volumen.groesse({ pvd(900) }, listOf(0), 500))       // larger than the disc: not believed
    }

    @Test fun auslaufZaehltNicht() {
        assertEquals(0L, Volumen.zaehlen(300, 2, 302, Volumen.CD_AUSLAUF))
        assertEquals(3L, Volumen.zaehlen(297, 5, 302, Volumen.CD_AUSLAUF))
        assertEquals(4L, Volumen.zaehlen(10, 4, 302, Volumen.CD_AUSLAUF))
        assertEquals(2L, Volumen.zaehlen(300, 2, 302, 0))
    }
}
