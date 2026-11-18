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
    /** Michelle 18.11. (Lenovo TB330FU, MediaTek: „Keine Antwort vom Brenner“, logcat empty): the first transfers and
     *  every failed one go to the log – what the host really answered. */
    private var protokolliert = 0
    private fun log(was: String, r: Int, laenge: Int, ms: Long) {
        if (r < 0 && protokolliert >= 60) letzte.forEach { android.util.Log.i("LiBurn", "USB (davor) $it") }
        if (protokolliert < 60 || r < 0) { protokolliert++; android.util.Log.i("LiBurn", "USB $was: $r von $laenge Bytes, ${ms} ms") }
    }

    override fun senden(daten: ByteArray, laenge: Int, zeitMs: Int): Int {
        val t = System.currentTimeMillis()
        return verbindung.bulkTransfer(ausgang, daten, 0, laenge, zeitMs).also { log("OUT", it, laenge, System.currentTimeMillis() - t) }
    }

    override fun empfangen(puffer: ByteArray, versatz: Int, laenge: Int, zeitMs: Int): Int {
        val t = System.currentTimeMillis()
        return verbindung.bulkTransfer(eingang, puffer, versatz, laenge, zeitMs).also { log("IN", it, laenge, System.currentTimeMillis() - t) }
    }

    private var perSetInterface = UsbBrenner.immerSetInterface

    /** the last two commands – written out when a transfer fails (Michelle: the first 60 were used up at the start) */
    private val letzte = ArrayDeque<String>()
    override fun notiz(text: String) {
        letzte.addLast(text); while (letzte.size > 2) letzte.removeFirst()
        if (protokolliert < 60 || text.startsWith("Unit")) android.util.Log.i("LiBurn", "USB $text")
    }

    override fun haltUnzuverlaessig() {
        if (!perSetInterface) {
            android.util.Log.i("LiBurn", "USB: Halt lösen ab jetzt per SET_INTERFACE")
            // Michelle 18.11.: learnt once for this phone/tablet – also after the app starts anew
            UsbBrenner.immerSetInterface = true
            UsbBrenner.beimLernen?.invoke()
        }
        perSetInterface = true
    }

    override fun haltLoesen(eingang: Boolean) {
        // SET_INTERFACE clears the halt and sets the data toggles back on both sides; plain CLEAR_FEATURE leaves this
        // host's toggle as it was (Michelle 18.11., MediaTek)
        if (perSetInterface && verbindung.setInterface(schnittstelle)) { android.util.Log.i("LiBurn", "USB Halt per SET_INTERFACE"); return }
        val ep = if (eingang) this.eingang else ausgang
        // CLEAR_FEATURE(ENDPOINT_HALT): standard, to the endpoint
        val r = verbindung.controlTransfer(0x02, 0x01, 0, ep.address, null, 0, 1_000)
        android.util.Log.i("LiBurn", "USB CLEAR_FEATURE(HALT) ${"%02x".format(ep.address)}: $r")
    }

    override fun zuruecksetzen() {
        // Bulk-Only Mass Storage Reset (class request 0xFF to the interface), then both halts
        val r = verbindung.controlTransfer(0x21, 0xFF, 0, schnittstelle.id, null, 0, 2_000)
        // Michelle 18.11.: CLEAR_FEATURE by hand resets only the drive's data toggle, not the host's (MediaTek xHCI) – the
        // next transfers get lost. SET_INTERFACE resets endpoint halts and toggles on both sides; CLEAR_FEATURE only if
        // the drive refuses it.
        val s = verbindung.setInterface(schnittstelle)
        android.util.Log.i("LiBurn", "USB Bulk-Only-Reset: $r, SET_INTERFACE: $s")
        if (!s) { haltLoesen(true); haltLoesen(false) }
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
    /** This host loses the data toggle after CLEAR_FEATURE (MediaTek): halts always per SET_INTERFACE. The app keeps it. */
    @Volatile var immerSetInterface = false
    var beimLernen: (() -> Unit)? = null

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
        // first as always; if the drive does not answer: once more with a reset before the first command, then with the
        // device opened anew (Michelle 18.11.: a MediaTek host after the drive was on another host)
        var letzter: UsbFehler? = null
        for (versuch in 0..2) {
            try { return oeffnenEinmal(um, g, versuch) } catch (e: UsbFehler) {
                letzter = e
                android.util.Log.w("LiBurn", "Öffnen Versuch ${versuch + 1}: ${e.message}")
                if (e.message?.startsWith("Das Gerät antwortet nicht") != true) throw e
                Thread.sleep(500L * (versuch + 1))
            }
        }
        throw letzter!!
    }

    private fun oeffnenEinmal(um: UsbManager, g: UsbDevice, versuch: Int): Brenner {
        val i = schnittstelle(g) ?: throw UsbFehler("Kein Massenspeicher")
        val v = um.openDevice(g) ?: throw UsbFehler("Keine Freigabe für das Gerät")
        val geklaut = v.claimInterface(i, true)
        android.util.Log.i("LiBurn", "USB ${g.deviceName} ${"%04x:%04x".format(g.vendorId, g.productId)} „${g.productName}“, " +
            "Schnittstelle ${i.id} Klasse ${i.interfaceClass}/${i.interfaceSubclass}/${i.interfaceProtocol}, claim=$geklaut, Versuch ${versuch + 1}; Endpunkte: " +
            (0 until i.endpointCount).joinToString { n -> i.getEndpoint(n).let { "%02x typ %d max %d".format(it.address, it.type, it.maxPacketSize) } })
        if (!geklaut) {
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
        val rohr = AndroidRohr(v, i, ein, aus)
        if (versuch > 0) rohr.zuruecksetzen()
        val mmc = Mmc(BulkOnly(rohr))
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
