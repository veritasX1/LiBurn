package io.github.veritasx1.liburn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AvchdTest {
    @Test
    fun `Steuerdatei fuer tsMuxeR`() {
        val s = AvchdDisc.steuerdatei(listOf(File("/x/01.mkv") to 83.4, File("/x/02.mkv") to 3725.0, File("/x/03.mkv") to 10.0), HdFormat.FULL_HD, "Urlaub 2026 – Sylt")
        val z = s.lines()
        assertTrue(z[0].startsWith("MUXOPT ") && " --avchd " in z[0])
        assertTrue("--custom-chapters=00:00:00.000;00:01:23.400;01:03:28.400 " in z[0])
        assertTrue("--label=\"Urlaub 2026 _ Sylt\"" in z[0])
        assertEquals("V_MPEG4/ISO/AVC, \"/x/01.mkv\"+\"/x/02.mkv\"+\"/x/03.mkv\", fps=25, insertSEI, contSPS, track=1", z[1])
        assertEquals("A_AC3, \"/x/01.mkv\"+\"/x/02.mkv\"+\"/x/03.mkv\", track=2", z[2])
    }

    @Test
    fun `Platz und Filter`() {
        // a DVD-5 holds about 43 min Full HD, a DVD-9 about 81 min
        assertEquals(43.0, AvchdDisc.minuten(HdFormat.FULL_HD, AvchdDisc.nutzbar(2_295_104)), 1.5)
        assertEquals(81.0, AvchdDisc.minuten(HdFormat.FULL_HD, AvchdDisc.nutzbar(4_173_824)), 2.0)
        val hoch = ClipInfo(10.0, 1080, 1920, 1.0, 30.0, null, true)
        assertEquals("scale=iw*sar:ih,setsar=1,scale=1920:1080:force_original_aspect_ratio=decrease,pad=1920:1080:(ow-iw)/2:(oh-ih)/2:black,setsar=1,fps=25,format=yuv420p",
            AvchdDisc.filter(hoch, HdFormat.FULL_HD))
    }
}
