package io.github.veritasx1.liburn

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.veritasx1.liburn.kern.Brenner
import io.github.veritasx1.liburn.kern.Faehigkeiten
import io.github.veritasx1.liburn.kern.Laufwerk
import io.github.veritasx1.liburn.kern.Medium
import io.github.veritasx1.liburn.kern.ScsiFehler
import io.github.veritasx1.liburn.kern.UsbBrenner
import io.github.veritasx1.liburn.kern.UsbFehler
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Card 7094e5d1 (B1): what LiBurn knows about the burner – found, permitted, opened, its disc – and the long jobs. All
 *  USB work runs on one thread in order; the screen only reads the state. */
sealed interface Lage {
    data object KeinBrenner : Lage
    data class OhneFreigabe(val geraet: UsbDevice) : Lage
    data object Verbinde : Lage
    data class Fehler(val text: String) : Lage
    data object Bereit : Lage
}

data class Arbeit(val titel: String, val fortschritt: Float, val seit: Long = SystemClock.elapsedRealtime())

class BrennerModell(private val context: Context) {
    var lage by mutableStateOf<Lage>(Lage.KeinBrenner)
        private set
    var laufwerk by mutableStateOf<Laufwerk?>(null)
        private set
    var faehig by mutableStateOf<Faehigkeiten?>(null)
        private set
    var medium by mutableStateOf<Medium?>(null)
        private set
    var arbeit by mutableStateOf<Arbeit?>(null)
        private set
    var meldung by mutableStateOf<String?>(null)

    private val um = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val faden = Executors.newSingleThreadExecutor { Thread(it, "LiBurn-USB") }
    private val haupt = Handler(Looper.getMainLooper())
    private val pruefeGerade = AtomicBoolean(false)
    private var brenner: Brenner? = null

    /** Looks for a burner: none → hint, not permitted → the button, permitted → open it. */
    fun suchen() {
        val geraete = UsbBrenner.finden(um)
        val b = brenner
        if (b != null && geraete.any { it.deviceName == b.geraet.deviceName }) return
        if (b != null) trennen()
        val g = geraete.firstOrNull()
        lage = when {
            g == null -> Lage.KeinBrenner
            um.hasPermission(g) -> { verbinden(g); Lage.Verbinde }
            else -> Lage.OhneFreigabe(g)
        }
    }

    fun freigabeErbitten(g: UsbDevice) {
        val i = Intent(FREIGABE).setPackage(context.packageName)
        // Mutable: the system adds the device and the answer to it (explicit by its package, Android 14)
        um.requestPermission(g, PendingIntent.getBroadcast(context, 0, i, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    fun freigabeErhalten(erlaubt: Boolean) {
        if (erlaubt) suchen() else lage = Lage.Fehler(tr("LiBurn darf den Brenner nicht verwenden. Zum Erlauben den Brenner neu anschließen."))
    }

    private fun verbinden(g: UsbDevice) = faden.execute {
        try {
            val b = UsbBrenner.oeffnen(um, g)
            val f = b.mmc.faehigkeiten()
            val m = runCatching { b.mmc.medium() }.getOrNull()
            haupt.post { brenner = b; laufwerk = b.laufwerk; faehig = f; medium = m; lage = Lage.Bereit }
        } catch (e: Exception) {
            haupt.post { lage = Lage.Fehler(e.message ?: e.toString()) }
        }
    }

    /** Every 2 s while the screen is shown: is a disc inserted, which, how full. Never while a job runs. */
    fun mediumPruefen() {
        val b = brenner ?: return
        if (arbeit != null || !pruefeGerade.compareAndSet(false, true)) return
        faden.execute {
            try {
                val m = b.mmc.medium()
                haupt.post { medium = m }
            } catch (_: UsbFehler) {
                haupt.post { trennen(); suchen() }
            } catch (_: ScsiFehler) {
                haupt.post { medium = null }
            } finally {
                pruefeGerade.set(false)
            }
        }
    }

    fun auswerfen() = befehl { it.mmc.auswerfen() }

    fun einziehen() = befehl { it.mmc.einziehen() }

    private fun befehl(was: (Brenner) -> Unit) {
        val b = brenner ?: return
        faden.execute {
            val fehler = runCatching { was(b) }.exceptionOrNull()
            haupt.post { meldung = fehler?.let { tr("Das ging nicht: {grund}", "grund" to (it.message ?: "")) } }
        }
        mediumPruefen()
    }

    /** BLANK, then asking the drive every second how far it is – the screen shows a moving bar if it does not say. */
    fun loeschen(schnell: Boolean) {
        val b = brenner ?: return
        val titel = if (schnell) tr("Schnell löschen") else tr("Vollständig löschen")
        arbeit = Arbeit(titel, -1f)
        meldung = null
        faden.execute {
            val fehler = runCatching {
                b.mmc.loeschen(schnell)
                Thread.sleep(500)
                while (true) {
                    val f = b.mmc.fortschritt() ?: break
                    haupt.post { arbeit = arbeit?.copy(fortschritt = f) }
                    Thread.sleep(1000)
                }
            }.exceptionOrNull()
            haupt.post {
                arbeit = null
                meldung = if (fehler == null) tr("Gelöscht.") else tr("Löschen ging nicht: {grund}", "grund" to (fehler.message ?: ""))
                mediumPruefen()
            }
        }
    }

    fun getrennt(g: UsbDevice?) {
        if (g == null || brenner?.geraet?.deviceName == g.deviceName) {
            trennen()
            suchen()
        }
    }

    private fun trennen() {
        brenner?.let { b -> faden.execute { b.close() } }
        brenner = null
        laufwerk = null; faehig = null; medium = null; arbeit = null
        lage = Lage.KeinBrenner
    }

    fun schliessen() {
        brenner?.let { b -> faden.execute { b.close() } }
        brenner = null
        faden.shutdown()
    }

    companion object {
        const val FREIGABE = "io.github.veritasx1.liburn.FREIGABE"
    }
}
