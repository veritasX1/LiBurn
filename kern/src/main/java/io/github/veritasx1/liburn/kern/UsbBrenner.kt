package io.github.veritasx1.liburn.kern

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.Closeable

/** Android's USB host API as a [Rohr]: the interface is claimed with force (the kernel's usb-storage lets go). */
class AndroidRohr(
    private val verbindung: UsbDeviceConnection,
    private val schnittstelle: UsbInterface,
    private val eingang: UsbEndpoint,
    private val ausgang: UsbEndpoint,
) : Rohr {
    override fun senden(daten: ByteArray, laenge: Int, zeitMs: Int) = verbindung.bulkTransfer(ausgang, daten, 0, laenge, zeitMs)

    override fun empfangen(puffer: ByteArray, versatz: Int, laenge: Int, zeitMs: Int) =
        verbindung.bulkTransfer(eingang, puffer, versatz, laenge, zeitMs)

    override fun haltLoesen(eingang: Boolean) {
        val ep = if (eingang) this.eingang else ausgang
        // CLEAR_FEATURE(ENDPOINT_HALT): standard, to the endpoint
        verbindung.controlTransfer(0x02, 0x01, 0, ep.address, null, 0, 1_000)
    }

    override fun zuruecksetzen() {
        // Bulk-Only Mass Storage Reset (class request 0xFF to the interface), then both halts
        verbindung.controlTransfer(0x21, 0xFF, 0, schnittstelle.id, null, 0, 2_000)
        haltLoesen(true)
        haltLoesen(false)
    }
}

/** An opened burner: its name, the MMC commands, closing gives the interface back. */
class Brenner(val geraet: UsbDevice, private val verbindung: UsbDeviceConnection, private val schnittstelle: UsbInterface,
              val mmc: Mmc, val laufwerk: Laufwerk) : Closeable {
    override fun close() {
        runCatching { verbindung.releaseInterface(schnittstelle) }
        runCatching { verbindung.close() }
    }
}

object UsbBrenner {
    /** Mass storage with Bulk-Only (protocol 0x50); subclass 2 = MMC-5 (ATAPI, CD/DVD drives such as the VW-BN1),
     *  5 = SFF-8070i, 6 = SCSI transparent (some burners, also every USB stick – INQUIRY decides). */
    private fun passend(i: UsbInterface) =
        i.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE && i.interfaceProtocol == 0x50 && i.interfaceSubclass in setOf(2, 5, 6)

    fun schnittstelle(g: UsbDevice): UsbInterface? = (0 until g.interfaceCount).map { g.getInterface(it) }.firstOrNull(::passend)

    /** Likely burners first (subclass 2/5), then the rest that might be one. */
    fun finden(um: UsbManager): List<UsbDevice> =
        um.deviceList.values.filter { schnittstelle(it) != null }.sortedBy { if (schnittstelle(it)!!.interfaceSubclass == 6) 1 else 0 }

    /** Opens the device and asks it who it is. Throws [UsbFehler] when it cannot be opened or is no CD/DVD drive. */
    fun oeffnen(um: UsbManager, g: UsbDevice): Brenner {
        val i = schnittstelle(g) ?: throw UsbFehler("Kein Massenspeicher")
        val v = um.openDevice(g) ?: throw UsbFehler("Keine Freigabe für das Gerät")
        if (!v.claimInterface(i, true)) {
            v.close()
            throw UsbFehler("Das Gerät ist belegt")
        }
        val eps = (0 until i.endpointCount).map { i.getEndpoint(it) }.filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        val ein = eps.firstOrNull { it.direction == UsbConstants.USB_DIR_IN }
        val aus = eps.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT }
        if (ein == null || aus == null) {
            v.releaseInterface(i); v.close()
            throw UsbFehler("Keine Bulk-Endpunkte")
        }
        val mmc = Mmc(BulkOnly(AndroidRohr(v, i, ein, aus)))
        val lw = try {
            mmc.inquiry()
        } catch (e: Exception) {
            v.releaseInterface(i); v.close()
            throw UsbFehler("Das Gerät antwortet nicht: ${e.message}")
        }
        if (!lw.istBrenner) {
            v.releaseInterface(i); v.close()
            throw UsbFehler("Kein CD/DVD-Laufwerk")
        }
        return Brenner(g, v, i, mmc, lw)
    }
}
