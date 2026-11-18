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
import android.net.Uri
import io.github.veritasx1.liburn.kern.Abbild
import io.github.veritasx1.liburn.kern.Abgebrochen
import io.github.veritasx1.liburn.kern.AlteSitzung
import io.github.veritasx1.liburn.kern.Beobachter
import io.github.veritasx1.liburn.kern.Brenner
import io.github.veritasx1.liburn.kern.Brennvorgang
import io.github.veritasx1.liburn.kern.IsoBild
import io.github.veritasx1.liburn.kern.Ordner
import java.io.File
import androidx.compose.ui.graphics.asImageBitmap
import io.github.veritasx1.liburn.kern.AudioBrennvorgang
import io.github.veritasx1.liburn.kern.AudioSpur
import io.github.veritasx1.liburn.kern.CdText
import io.github.veritasx1.liburn.kern.Pegel
import io.github.veritasx1.liburn.kern.Phase
import io.github.veritasx1.liburn.kern.Zustand
import io.github.veritasx1.liburn.ui.groesse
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

enum class Seite { START, DATEN, VORGANG, TEILEN, KORB, AUDIO, VIDEO, DVD_HOLEN, OEFFNEN }

/** A burn (or saving an ISO file) under way: its phase, how far, since when – and in the end the result. */
data class Vorgang(
    val titel: String,
    val phase: Phase = Phase.VORBEREITEN,
    val fertig: Long = 0,
    val gesamt: Long = 0,
    val seit: Long = SystemClock.elapsedRealtime(),
    val phaseSeit: Long = SystemClock.elapsedRealtime(),
    val ergebnis: String? = null,
    val gut: Boolean? = null,
    /** a more exact phase text („Titel 3 von 12 einlesen“) */
    val hinweis: String? = null,
    /** a burn (not saving an ISO file): the result offers „Auswerfen“ */
    val brennt: Boolean = true,
    /** the disc stays open: the closing step is „Sitzung schließen“, not „Abschließen“ */
    val offen: Boolean = false,
    /** card B7: the videos fetched from a DVD – offered as a new video DVD afterwards */
    val geholt: List<Uri> = emptyList(),
    /** the page's heading while it runs (Michelle 18.11.: fetching from a DVD said „Brennen“) */
    val kopf: String? = null,
    /** a disc copy: its image is still on the phone – „Noch eine Kopie brennen“ */
    val nochmal: Boolean = false,
)

/** Burn options (B2 point 3): speed (null = fastest), close the disc, check afterwards. */
data class Optionen(val tempoKBs: Int? = null, val abschliessen: Boolean = true, val pruefen: Boolean = true)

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
    /** Only a drive with a motor tray pulls it in (mode page 2Ah); slim drives are pushed in by hand. */
    var kannEinziehen by mutableStateOf(false)
        private set
    var seite by mutableStateOf(Seite.START)
    val projekt = DatenProjekt()
    /** Card 3134a49e: the basket, and what was just shared to LiBurn. */
    val korb = Brennkorb(context)
    val geteilt = androidx.compose.runtime.mutableStateListOf<Wahl>()
    /** Copying shared items into the basket: 0…1, null when nothing is copied. */
    var korbKopie by mutableStateOf<Float?>(null)
        private set
    var vorgang by mutableStateOf<Vorgang?>(null)
        private set
    var tempi by mutableStateOf<List<Int>>(emptyList())
        private set
    var optionen by mutableStateOf(Optionen())
    private val abbruch = AtomicBoolean(false)
    /** Reading folders runs beside the USB thread – it must not wait behind a burn. */
    private val leser = Executors.newSingleThreadExecutor { Thread(it, "LiBurn-Dateien") }

    private val um = context.getSystemService(Context.USB_SERVICE) as UsbManager

    init {
        // what the USB layer learnt about this host (tablet: SET_INTERFACE instead of CLEAR_FEATURE), kept across starts
        val usb = context.getSharedPreferences("usb", Context.MODE_PRIVATE)
        UsbBrenner.immerSetInterface = usb.getBoolean("setInterface", false)
        UsbBrenner.beimLernen = { usb.edit().putBoolean("setInterface", true).apply() }
    }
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
            val lade = b.mmc.ladeArt()
            val m = runCatching { b.mmc.medium() }.getOrNull()
            haupt.post { brenner = b; laufwerk = b.laufwerk; faehig = f; medium = m; kannEinziehen = lade == 1; lage = Lage.Bereit }
        } catch (e: Exception) {
            haupt.post { lage = Lage.Fehler(e.message ?: e.toString()) }
        }
    }

    /** Every 2 s while the screen is shown: is a disc inserted, which, how full. Never while a job runs. */
    fun mediumPruefen() {
        val b = brenner ?: return
        if (arbeit != null || vorgang?.gut == null && vorgang != null || !pruefeGerade.compareAndSet(false, true)) return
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
            haupt.post { meldung = fehler?.let { tr(it.message ?: tr("Das ging nicht.")) } }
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
                meldung = if (fehler == null) tr("Gelöscht.") else tr("Löschen ging nicht: {grund}", "grund" to tr(fehler.message ?: ""))
                mediumPruefen()
            }
        }
    }

    // ---------- B2: data disc ----------

    fun dateienHinzufuegen(uris: List<Uri>) {
        projekt.liest++
        leser.execute {
            val neu = uris.mapNotNull { runCatching { Quellen.datei(context, it) }.getOrNull() }
            haupt.post { projekt.eintraege += neu; projekt.liest-- }
        }
    }

    fun ordnerHinzufuegen(baum: Uri) {
        projekt.liest++
        leser.execute {
            val w = runCatching { Quellen.ordner(context, baum) }.getOrNull()
            haupt.post { w?.let { projekt.eintraege += it }; projekt.liest-- }
        }
    }

    /** The drive's write speeds for the inserted disc (asked when the data page opens). */
    fun tempiLaden() {
        val b = brenner ?: return
        faden.execute { val t = b.mmc.schreibTempi(); haupt.post { tempi = t } }
    }

    fun datenBrennen() {
        val opt = optionen
        val name = projekt.name.ifBlank { tr("Daten") }
        datenBrennen(geschuetzt(projekt.wurzel(), name), name, opt.abschliessen, opt.pruefen) {}
    }

    // ---------- B10 458a0baf: a disc with a password ----------

    var schutzAn by mutableStateOf(false)
    var schutzPasswort by mutableStateOf("")
    var schutzWiederholung by mutableStateOf("")
    var schutzMerken by mutableStateOf(false)
    /** unlocked by the fingerprint right before the burn: keeps this disc's password behind it */
    var merkCipher: javax.crypto.Cipher? = null

    /** With a password: the files as one encrypted 7z archive (+ LIESMICH.txt) – the password fields are emptied then. */
    private fun geschuetzt(wurzel: Ordner, name: String): Ordner {
        if (!schutzAn || schutzPasswort.isEmpty()) return wurzel
        val (o, z) = Schutz.verpacken(wurzel, name, schutzPasswort)
        merkCipher?.let { c -> runCatching { Schutz.merken(context, z.kennung, schutzPasswort, c) }.onFailure { android.util.Log.w("LiBurn", "Passwort merken", it) } }
        merkCipher = null
        schutzPasswort = ""; schutzWiederholung = ""
        return o
    }

    /** An encrypted archive on the inserted disc. */
    class Behaelter(val name: String, val groesse: Long, val kennung: String, val lesen: (Long, Int) -> ByteArray)
    var behaelter by mutableStateOf<Behaelter?>(null)
        private set
    var behaelterHinweis by mutableStateOf<String?>(null)
    var behaelterLiest by mutableStateOf(false)
        private set

    /** Looks for the 7z archive on the disc (the last session's files). */
    fun behaelterSuchen() {
        val b = brenner ?: run { behaelterHinweis = tr("Kein Brenner angeschlossen"); return }
        behaelterLiest = true; behaelter = null; behaelterHinweis = null
        faden.execute {
            val e = runCatching {
                b.mmc.medium() ?: throw IllegalStateException(tr("Keine CD oder DVD eingelegt"))
                val start = b.mmc.letzteSitzungStart() ?: 0L
                val baum = AlteSitzung.lesen({ l, n -> b.mmc.lesen(l, n) }, start) ?: throw IllegalStateException(tr("Auf der Disk sind keine Dateien."))
                fun suchen(o: Ordner): io.github.veritasx1.liburn.kern.Datei? =
                    o.kinder.filterIsInstance<io.github.veritasx1.liburn.kern.Datei>().firstOrNull { it.name.endsWith(".7z", true) }
                        ?: o.kinder.filterIsInstance<Ordner>().firstNotNullOfOrNull { suchen(it) }
                val d = suchen(baum) ?: throw IllegalStateException(tr("Auf dieser Disk ist nichts verschlüsselt."))
                val lesen = extentLeser(b, d.alteExtents.orEmpty())
                Behaelter(d.name, d.groesse, io.github.veritasx1.liburn.kern.SiebenZipLeser.kennung(lesen), lesen)
            }
            haupt.post {
                behaelterLiest = false
                e.onSuccess { behaelter = it }.onFailure { behaelterHinweis = tr(it.message ?: it.toString()); android.util.Log.w("LiBurn", "Behälter suchen", it) }
            }
        }
    }

    /** Bytes of a file on the disc by its extents (absolute block, bytes). */
    private fun extentLeser(b: Brenner, extents: List<Pair<Long, Long>>): (Long, Int) -> ByteArray = { pos, n ->
        val aus = java.io.ByteArrayOutputStream(n)
        var p = pos; var rest = n.toLong(); var basis = 0L
        for ((block, bytes) in extents) {
            if (rest <= 0) break
            if (p >= basis + bytes) { basis += bytes; continue }
            var innen = p - basis
            while (rest > 0 && innen < bytes) {
                val erster = block + innen / 2048
                val versatz = (innen % 2048).toInt()
                val wieviel = minOf(rest, bytes - innen)
                val bloecke = ((versatz + wieviel + 2047) / 2048).toInt().coerceAtMost(32)
                val d = b.mmc.lesen(erster, bloecke)
                val k = minOf(wieviel, (bloecke * 2048 - versatz).toLong()).toInt()
                aus.write(d, versatz, k)
                innen += k; p += k; rest -= k
            }
            basis += bytes
        }
        aus.toByteArray()
    }

    /** Michelle 18.11.: the password is checked first (the header's CRC) – only then is the target folder asked for. */
    fun behaelterPruefen(passwort: String, ok: () -> Unit) {
        val bh = behaelter ?: return
        behaelterLiest = true; behaelterHinweis = null
        faden.execute {
            val e = runCatching { io.github.veritasx1.liburn.kern.SiebenZipLeser(bh.lesen, passwort) }.exceptionOrNull()
            haupt.post {
                behaelterLiest = false
                when (e) {
                    null -> ok()
                    is io.github.veritasx1.liburn.kern.SiebenZipLeser.FalschesPasswort -> behaelterHinweis = tr("Das Passwort stimmt nicht.")
                    else -> behaelterHinweis = tr("Öffnen ging nicht: {grund}", "grund" to tr(e.message ?: e.toString()))
                }
            }
        }
    }

    /** Unpacks the archive into a new folder of the chosen place. */
    fun behaelterOeffnen(baum: Uri, passwort: String) {
        val b = brenner ?: return
        val bh = behaelter ?: return
        abbruch.set(false)
        vorgang = Vorgang(tr("„{name}“ öffnen", "name" to bh.name), Phase.BRENNEN, brennt = false, kopf = tr("Öffnen"))
        seite = Seite.VORGANG
        BrennDienst.starten(context, vorgang!!.titel)
        faden.execute {
            var anzahl = 0
            val e = runCatching {
                val l = io.github.veritasx1.liburn.kern.SiebenZipLeser(bh.lesen, passwort)
                val gesamt = l.dateien.sumOf { it.groesse }.coerceAtLeast(1)
                val cr = context.contentResolver
                val wurzelDoc = android.provider.DocumentsContract.buildDocumentUriUsingTree(baum, android.provider.DocumentsContract.getTreeDocumentId(baum))
                val ziel = android.provider.DocumentsContract.createDocument(cr, wurzelDoc, android.provider.DocumentsContract.Document.MIME_TYPE_DIR,
                    bh.name.substringBeforeLast('.')) ?: throw java.io.IOException(tr("Die Datei lässt sich nicht anlegen."))
                val ordner = HashMap<String, Uri>().apply { put("", ziel) }
                fun ordnerFuer(pfad: String): Uri = ordner.getOrPut(pfad) {
                    val eltern = ordnerFuer(pfad.substringBeforeLast('/', ""))
                    android.provider.DocumentsContract.createDocument(cr, eltern, android.provider.DocumentsContract.Document.MIME_TYPE_DIR, pfad.substringAfterLast('/'))
                        ?: throw java.io.IOException(tr("Die Datei lässt sich nicht anlegen."))
                }
                melder()(0, gesamt)
                val m = melder()
                l.auspacken({ f -> if (abbruch.get()) throw Abgebrochen(); m(f, gesamt) }) { d, ein ->
                    if (d.ordner) { ordnerFuer(d.pfad); return@auspacken }
                    val doc = android.provider.DocumentsContract.createDocument(cr, ordnerFuer(d.pfad.substringBeforeLast('/', "")), "application/octet-stream", d.pfad.substringAfterLast('/'))
                        ?: throw java.io.IOException(tr("Die Datei lässt sich nicht anlegen."))
                    cr.openOutputStream(doc, "w")?.use { ein.copyTo(it, 1 shl 20) }
                    anzahl++
                }
            }.exceptionOrNull()
            if (e != null) android.util.Log.w("LiBurn", "Behälter öffnen", e)
            haupt.post {
                BrennDienst.beenden(context)
                vorgang = vorgang?.copy(phase = Phase.FERTIG, gut = e == null, ergebnis = when (e) {
                    null -> tr("{n} Dateien entschlüsselt und auf dem Gerät abgelegt.", "n" to anzahl)
                    is io.github.veritasx1.liburn.kern.SiebenZipLeser.FalschesPasswort -> tr("Das Passwort stimmt nicht.")
                    is Abgebrochen -> tr("Abgebrochen.")
                    else -> tr("Öffnen ging nicht: {grund}", "grund" to tr(e.message ?: e.toString()))
                })
            }
        }
    }

    /** A data image of [neu] onto the disc. Not closed: on a disc with something on it a further session (CD, DVD-R,
     *  DVD+R) or – overwritable discs – added behind the old file system; the old files stay visible (B2, B6). */
    private fun datenBrennen(neu: Ordner, name: String, abschliessen: Boolean, pruefen: Boolean, nachErfolg: () -> Unit) {
        brennen(tr("„{name}“ brennen", "name" to name), abschliessen, pruefen, nachErfolg) { b, m, bv ->
            val rw = m.profil in setOf(0x1A, 0x13, 0x12)
            val anhaengen = !abschliessen && m.zustand != Zustand.LEER
            val start = bv.startAdresse(m, anhaengen = anhaengen && rw)
            val altStart = when {
                rw && start > 0 -> 0L
                !rw && m.zustand == Zustand.ANGEFANGEN -> b.mmc.letzteSitzungStart()
                else -> null
            }
            // only a complete earlier session is taken over (one that broke off has files that end in nothing)
            val alt = altStart?.takeIf { bv.abbildVollstaendig(it) }?.let { s -> runCatching { AlteSitzung.lesen({ l, n -> b.mmc.lesen(l, n) }, s) }.getOrNull() }
            val wurzel = if (alt != null) AlteSitzung.zusammenfuehren(alt, neu) else neu
            val iso = IsoBild(wurzel, name, startLba = start, polster = if (m.istCd) 150 else 0)
            start to Abbild(iso.bloecke) { iso.schreiben(it) }
        }
    }

    // ---------- B3: audio CD ----------

    val audio = AudioProjekt()

    fun audioHinzufuegen(uris: List<Uri>) {
        audio.liest++
        leser.execute {
            val neu = uris.mapNotNull { AudioDateien.lesen(context, it) }
            val alb = if (audio.titel.isEmpty()) uris.firstOrNull()?.let { AudioDateien.album(context, it) } else null
            haupt.post {
                audio.titel += neu
                if (alb != null) { if (audio.album.isEmpty()) audio.album = alb.first; if (audio.interpret.isEmpty()) audio.interpret = alb.second }
                audio.liest--
            }
        }
    }

    /**
     * Card 0c2021e9 (B5): LiDio hands over an audio CD. The exchange format (JSON in EXTRA_TEXT, the files in the
     * ClipData with read permission):
     * {"liburn": 1, "album", "interpret", "pausen", "cdText", "titel": [{"titel", "interpret", "datei": index} |
     *  {"titel", "stilleSekunden"}]}
     */
    fun audioUebernehmen(json: String, uris: List<Uri>) {
        val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: run { meldung = tr("Die Übergabe von LiDio ließ sich nicht lesen."); return }
        audio.titel.clear()
        audio.album = o.optString("album"); audio.interpret = o.optString("interpret")
        audio.pausen = o.optBoolean("pausen", true); audio.cdText = o.optBoolean("cdText", true)
        seite = Seite.AUDIO
        audio.liest++
        leser.execute {
            val liste = o.optJSONArray("titel") ?: org.json.JSONArray()
            val neu = (0 until liste.length()).mapNotNull { i ->
                val t = liste.getJSONObject(i)
                if (t.has("stilleSekunden")) AudioTitel(Uri.EMPTY, "", t.optString("titel", tr("Stille")), "", (t.getDouble("stilleSekunden") * 1000).toLong(), stille = true)
                else uris.getOrNull(t.optInt("datei", -1))?.let { u ->
                    AudioDateien.lesen(context, u)?.also { a ->
                        t.optString("titel").takeIf { it.isNotBlank() }?.let { a.titel = it }
                        t.optString("interpret").takeIf { it.isNotBlank() }?.let { a.interpret = it }
                    }
                }
            }
            haupt.post { audio.titel += neu; audio.liest-- }
        }
    }

    /** Two passes over the files: first count every track's exact length (the cue sheet needs it) and – if wanted – its
     *  loudness; then decode again and burn. Nothing is stored on the phone in between. */
    fun audioBrennen() {
        val b = brenner ?: return
        val titel = audio.titel.toList()
        val pause = if (audio.pausen) 150L else 0L
        val angleichen = audio.angleichen
        val text = if (audio.cdText) CdText(audio.album, audio.interpret, titel.map { it.titel }, titel.map { it.interpret.ifBlank { audio.interpret } },
            when (java.util.Locale.getDefault().language) { "fr" -> CdText.FRANZOESISCH; "en" -> CdText.ENGLISCH; else -> CdText.DEUTSCH }) else null
        val opt = optionen
        abbruch.set(false)
        vorgang = Vorgang(tr("„{name}“ brennen", "name" to audio.album.ifBlank { tr("Audio-CD") }))
        seite = Seite.VORGANG
        faden.execute {
            val ergebnis = runCatching {
                val m = b.mmc.medium() ?: throw IllegalStateException(tr("Keine CD oder DVD eingelegt"))
                val spuren = mutableListOf<AudioSpur>()
                val gains = mutableListOf<Double>()
                titel.forEachIndexed { i, t ->
                    haupt.post { vorgang = vorgang?.copy(phase = Phase.VORBEREITEN, fertig = i.toLong(), gesamt = titel.size.toLong(),
                        hinweis = tr("Titel {n} von {gesamt} einlesen", "n" to (i + 1), "gesamt" to titel.size)) }
                    var proben = 0L
                    val pegel = Pegel()
                    if (t.stille) proben = t.dauerMs * 44_100 / 1000
                    else Dekoder.dekodieren(context, t.uri, { abbruch.get() }) { s -> proben += s.size / 2; if (angleichen) pegel.messen(s) }
                    spuren += AudioSpur(t.titel, t.interpret, (proben + 587) / 588, if (i == 0) 150 else pause)
                    gains += if (angleichen) Pegel.verstaerkung(pegel) else 1.0
                }
                haupt.post { vorgang = vorgang?.copy(hinweis = null) }
                val ab = AudioBrennvorgang(b.mmc, beobachter(), abbruch)
                ab.brennen(m, spuren, text, { i, senke ->
                    // a silent track: nothing to hand out – the burner fills the track's length with silence
                    if (!titel[i].stille) Dekoder.dekodieren(context, titel[i].uri, { abbruch.get() }) { s -> Pegel.anwenden(s, gains[i]); senke(Dekoder.bytes(s)) }
                }, opt.tempoKBs)
                if (text != null && opt.pruefen) ab.cdTextPruefen(text) else null
            }
            haupt.post {
                val ok = ergebnis.isSuccess
                vorgang = vorgang?.copy(phase = Phase.FERTIG, gut = ok && ergebnis.getOrNull() != false, hinweis = null,
                    ergebnis = ergebnis.fold(
                        { p -> when (p) { true -> tr("Gebrannt. Der CD-Text ist zurückgelesen und stimmt."); false -> tr("Gebrannt, aber der CD-Text kam nicht an. Die Musik ist trotzdem drauf."); null -> tr("Gebrannt.") } },
                        { e -> if (e is Abgebrochen) tr("Abgebrochen. Eine einmal beschreibbare Disk ist danach meist nicht mehr zu gebrauchen.") else tr("Brennen ging nicht: {grund}", "grund" to tr(e.message ?: e.toString())) }))
                mediumPruefen()
            }
        }
    }

    /** „MP3-CD“: the audio files as they are on a data CD, numbered in the chosen order („01 Titel – Interpret.mp3“). */
    fun mp3CdBrennen() {
        val titel = audio.titel.toList()
        val o = Ordner("", System.currentTimeMillis())
        titel.filterNot { it.stille }.forEachIndexed { i, t ->
            val w = Quellen.datei(context, t.uri) ?: return@forEachIndexed
            val endung = t.datei.substringAfterLast('.', "mp3")
            val name = "%02d %s%s.%s".format(i + 1, t.titel, t.interpret.takeIf { it.isNotBlank() }?.let { " – $it" } ?: "", endung).replace('/', '_')
            o.kinder += io.github.veritasx1.liburn.kern.Datei(name, w.groesse, System.currentTimeMillis(), (w.eintrag as io.github.veritasx1.liburn.kern.Datei).oeffnen)
        }
        datenBrennen(o, audio.album.ifBlank { tr("MP3-CD") }, optionen.abschliessen, optionen.pruefen) {}
    }

    // ---------- B4: video DVD ----------

    val video = VideoProjekt()
    /** Clips still to burn after this DVD (a project longer than one DVD), with the rate chosen for all. */
    var weitereDvds by mutableStateOf<List<List<Clip>>>(emptyList())
        private set
    private var dvdRate = 5000

    fun videosHinzufuegen(uris: List<Uri>) {
        video.liest += uris.size
        for (u in uris) leser.execute {
            val w = runCatching { Quellen.datei(context, u) }.getOrNull()
            val datum = runCatching {
                val r = android.media.MediaMetadataRetriever()
                try { r.setDataSource(context, u); r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DATE) } finally { r.release() }
            }.getOrNull()?.let { s -> runCatching { java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss", java.util.Locale.ROOT).parse(s.take(15))?.time }.getOrNull() }
                // Michelle 18.11.: MP4's „0“ is 1 January 1904 – only a plausible recording date counts, else the file's
                ?.takeIf { it > 631_152_000_000L }                                   // after 1990
            val clip = Clip(u, w?.name ?: u.lastPathSegment ?: "Video", datum ?: (w?.eintrag?.geaendert?.takeIf { it > 631_152_000_000L } ?: System.currentTimeMillis()))
            val info = runCatching { VideoDvd.pruefen(context, u) }
            info.onFailure { android.util.Log.w("LiBurn", "Analyse fehlgeschlagen: $u", it) }
            haupt.post {
                info.onSuccess { clip.info = it }.onFailure { clip.fehler = it.message ?: it.javaClass.simpleName }
                video.clips += clip
                if (video.titel.isEmpty()) video.titel = java.text.SimpleDateFormat("d. MMMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(clip.datum))
                video.liest--
            }
        }
    }

    /** The video rate for the project on [m]: the step chosen, or for „Passend“ the highest that fits one DVD. */
    fun videoRate(m: Medium?): Int {
        val bytes = VideoDvd.nutzbar(Platz.frei(m) ?: Platz.DVD)
        return video.qualitaet.kbit ?: VideoDvd.passendeRate(video.sekunden, bytes) ?: 3000
    }

    /** Converts every clip (FFmpeg), builds VIDEO_TS (dvdauthor), then the UDF/ISO image is burned and checked. Several
     *  DVDs: the clips of this one, the rest waits for the next disc (weitereDvds). */
    fun videoBrennen(nur: List<Clip>? = null, isoZiel: Uri? = null) {
        val b = brenner
        val m = medium
        if (isoZiel == null && (b == null || m == null)) return
        val bytes = VideoDvd.nutzbar(Platz.frei(m) ?: Platz.DVD)
        val alle = nur ?: video.clips.filter { it.info != null }
        val rate = if (nur != null) dvdRate else videoRate(m)
        dvdRate = rate
        val teile = if (nur != null) listOf(nur) else VideoDvd.verteilen(alle, rate, bytes)
        val diese = teile.first()
        weitereDvds = teile.drop(1)
        val breitbild = diese.count { (it.info?.seitenverhaeltnis ?: 1.78) >= 1.5 } * 2 >= diese.size
        val ordner = File(context.getExternalFilesDir(null) ?: context.filesDir, "dvd").apply { deleteRecursively(); mkdirs() }
        val gesamt = diese.sumOf { it.info!!.sekunden }
        val frei = (context.getExternalFilesDir(null) ?: context.filesDir).usableSpace
        // MPEG + VIDEO_TS, and the copy of the largest clip while it is converted (Michelle 18.11.)
        val groessterClip = diese.maxOfOrNull { k -> runCatching { Quellen.datei(context, k.uri)?.groesse }.getOrNull() ?: 0L } ?: 0L
        val brauche = ((rate + VideoDvd.AUDIO_KBIT + 16) * 1000.0 / 8 * gesamt * 2.1).toLong() + groessterClip
        if (frei < brauche) { meldung = tr("Auf dem Handy fehlt Platz: {g} nötig, {f} frei.", "g" to io.github.veritasx1.liburn.ui.groesse(brauche), "f" to io.github.veritasx1.liburn.ui.groesse(frei)); return }
        abbruch.set(false)
        vorgang = Vorgang(tr("„{name}“ als Video-DVD", "name" to video.titel.ifBlank { tr("Video-DVD") }), Phase.VORBEREITEN, brennt = isoZiel == null)
        seite = Seite.VORGANG
        BrennDienst.starten(context, vorgang!!.titel)
        val fuenf = video.kapitelFuenfMin
        val menueArt = video.menue
        val titel = video.titel
        faden.execute {
            val ergebnis = runCatching {
                // 1. convert – honest time left from the speed so far
                val vobs = mutableListOf<Pair<File, Double>>()
                var fertigS = 0.0
                diese.forEachIndexed { i, c ->
                    val ziel = File(ordner, "%02d.mpg".format(i + 1))
                    val vorher = fertigS
                    VideoDvd.umwandeln(context, c, ziel, rate, breitbild, abbruch, ordner) { s ->
                        val f = vorher + s
                        haupt.post {
                            vorgang = vorgang?.copy(phase = Phase.VORBEREITEN, fertig = (f * 10).toLong(), gesamt = (gesamt * 10).toLong(),
                                hinweis = tr("Umwandeln: Clip {n} von {gesamt}", "n" to (i + 1), "gesamt" to diese.size))
                            BrennDienst.melden(context, vorgang?.titel ?: "", f / gesamt)
                        }
                    }
                    fertigS += c.info!!.sekunden
                    vobs += ziel to c.info!!.sekunden
                }
                // 2. the DVD's structure
                haupt.post { vorgang = vorgang?.copy(hinweis = tr("DVD-Struktur anlegen"), fertig = 0, gesamt = 0) }
                val aus = File(ordner, "DVD")
                val menue = if (menueArt != Menue.KEINS) {
                    haupt.post { vorgang = vorgang?.copy(hinweis = tr("Menü anlegen")) }
                    val datum = java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG).let { f ->
                        val von = diese.minOf { it.datum }; val bis = diese.maxOf { it.datum }
                        if (f.format(java.util.Date(von)) == f.format(java.util.Date(bis))) f.format(java.util.Date(von))
                        else f.format(java.util.Date(von)) + " – " + f.format(java.util.Date(bis))
                    }
                    VideoDvd.menueBauen(context, ordner, titel, datum, diese, VideoDvd.clipKapitel(diese.map { it.info!!.sekunden }, fuenf), breitbild, menueArt)
                } else null
                val steuer = File(ordner, "dvdauthor.xml").apply { writeText(VideoDvd.steuerdatei(aus, vobs, breitbild, fuenf, menue)) }
                VideoDvd.autorisieren(context, steuer)
                vobs.forEach { it.first.delete() }                      // the MPEGs are in the VOBs now
                // 3. UDF/ISO and burn, closed (a DVD player wants a closed disc), then check
                haupt.post { vorgang = vorgang?.copy(hinweis = null) }
                val iso = IsoBild(VideoDvd.baum(aus), titel.ifBlank { "DVD" }.uppercase(), polster = 0, udf = true)
                if (isoZiel != null) {
                    // card point 5 / testing without a blank: the DVD as an ISO file
                    haupt.post { vorgang = vorgang?.copy(phase = Phase.BRENNEN, hinweis = tr("ISO-Datei schreiben")) }
                    context.contentResolver.openOutputStream(isoZiel, "w")?.use { o -> iso.schreiben { o.write(it) } }
                        ?: throw java.io.IOException(tr("Die Datei lässt sich nicht anlegen."))
                    true
                } else {
                    val m2 = b!!.mmc.medium() ?: throw IllegalStateException(tr("Keine CD oder DVD eingelegt"))
                    val bv = Brennvorgang(b.mmc, beobachter(), abbruch)
                    val sha = bv.brennen(m2, Abbild(iso.bloecke) { iso.schreiben(it) }, 0, true, optionen.tempoKBs)
                    bv.pruefen(0, iso.bloecke, sha)
                }
            }
            // Michelle 18.11.: a run that failed left an empty .iso behind – the file made for it goes again
            if (isoZiel != null && ergebnis.isFailure) runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, isoZiel) }
            haupt.post {
                ordner.deleteRecursively()
                BrennDienst.beenden(context)
                val gut = ergebnis.getOrNull() == true
                vorgang = vorgang?.copy(phase = Phase.FERTIG, gut = gut, hinweis = null,
                    ergebnis = ergebnis.fold(
                        { ok -> if (ok && isoZiel != null) tr("Video-DVD als ISO-Datei gesichert.")
                                else if (ok) (if (weitereDvds.isEmpty()) tr("Video-DVD gebrannt und geprüft – sie läuft im DVD-Spieler.")
                                         else tr("DVD {n} fertig. Für den Rest bitte die nächste DVD einlegen.", "n" to 1))
                                else tr("Gebrannt, aber beim Prüfen weicht etwas ab. Die Disk besser nicht verwenden.") },
                        { e -> if (e is Abgebrochen) tr("Abgebrochen.") else tr("Video-DVD ging nicht: {grund}", "grund" to tr(e.message ?: e.toString())) }))
                if (!gut) weitereDvds = emptyList()
                mediumPruefen()
            }
        }
    }

    /** The next DVD of a long project. */
    fun naechsteDvd() { weitereDvds.firstOrNull()?.let { if (video.art == DiscArt.AVCHD) avchdBrennen(it) else videoBrennen(it) } }

    /** A file on the phone as an image to burn (its SHA-256 for the check afterwards). */
    private fun dateiAbbild(datei: File) = Abbild((datei.length() + 2047) / 2048) { senke ->
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        datei.inputStream().buffered(1 shl 20).use { ein ->
            val puffer = ByteArray(64 * 2048)
            while (true) {
                var n = 0
                while (n < puffer.size) { val r = ein.read(puffer, n, puffer.size - n); if (r < 0) break; n += r }
                if (n == 0) break
                val ganz = (n + 2047) / 2048 * 2048
                val stueck = puffer.copyOf(ganz).also { if (ganz > n) it.fill(0, n, ganz) }
                sha.update(stueck); senke(stueck)
                if (n < puffer.size) break
            }
        }
        sha.digest()
    }

    /** Card B8: the clips as an AVCHD disc – convert (H.264 + AC-3), tsMuxeR → ISO with UDF 2.50, burn closed, check. */
    fun avchdBrennen(nur: List<Clip>? = null, isoZiel: Uri? = null) {
        val b = brenner
        val m = medium
        if (isoZiel == null && (b == null || m == null)) return
        val f = video.hdFormat
        val bytes = AvchdDisc.nutzbar(Platz.frei(m) ?: Platz.DVD)
        val alle = nur ?: video.clips.filter { it.info != null }
        val teile = if (nur != null) listOf(nur) else VideoDvd.verteilen(alle, f.videoKbit + AvchdDisc.AUDIO_KBIT - VideoDvd.AUDIO_KBIT, bytes)
        val diese = teile.first()
        weitereDvds = teile.drop(1)
        val ordner = File(context.getExternalFilesDir(null) ?: context.filesDir, "avchd").apply { deleteRecursively(); mkdirs() }
        val gesamt = diese.sumOf { it.info!!.sekunden }
        val frei = (context.getExternalFilesDir(null) ?: context.filesDir).usableSpace
        val groessterClip = diese.maxOfOrNull { k -> runCatching { Quellen.datei(context, k.uri)?.groesse }.getOrNull() ?: 0L } ?: 0L
        // the MKVs and the ISO beside them, and the copy of the largest clip while it is converted
        val brauche = ((f.videoKbit + AvchdDisc.AUDIO_KBIT) * 1000.0 / 8 * gesamt * 2.15).toLong() + groessterClip
        if (frei < brauche) { meldung = tr("Auf dem Handy fehlt Platz: {g} nötig, {f} frei.", "g" to groesse(brauche), "f" to groesse(frei)); return }
        abbruch.set(false)
        val titel = video.titel.ifBlank { tr("HD-Disc") }
        vorgang = Vorgang(tr("„{name}“ als HD-Disc", "name" to titel), Phase.VORBEREITEN, brennt = isoZiel == null)
        seite = Seite.VORGANG
        BrennDienst.starten(context, vorgang!!.titel)
        faden.execute {
            val ergebnis = runCatching {
                val mkvs = mutableListOf<Pair<File, Double>>()
                var fertigS = 0.0
                diese.forEachIndexed { i, c ->
                    val ziel = File(ordner, "%02d.mkv".format(i + 1))
                    val vorher = fertigS
                    AvchdDisc.umwandeln(context, c, ziel, f, abbruch, ordner) { s ->
                        val g = vorher + s
                        haupt.post {
                            vorgang = vorgang?.copy(phase = Phase.VORBEREITEN, fertig = (g * 10).toLong(), gesamt = (gesamt * 10).toLong(),
                                hinweis = tr("Umwandeln: Clip {n} von {gesamt}", "n" to (i + 1), "gesamt" to diese.size))
                            BrennDienst.melden(context, vorgang?.titel ?: "", g / gesamt)
                        }
                    }
                    fertigS += c.info!!.sekunden
                    mkvs += ziel to c.info!!.sekunden
                }
                haupt.post { vorgang = vorgang?.copy(hinweis = tr("AVCHD-Struktur anlegen"), fertig = 0, gesamt = 0) }
                val steuer = File(ordner, "avchd.meta").apply { writeText(AvchdDisc.steuerdatei(mkvs, f, titel)) }
                val iso = File(ordner, "avchd.iso")
                AvchdDisc.iso(context, steuer, iso, abbruch)
                mkvs.forEach { it.first.delete() }
                haupt.post { vorgang = vorgang?.copy(hinweis = null) }
                if (isoZiel != null) {
                    haupt.post { vorgang = vorgang?.copy(phase = Phase.BRENNEN, hinweis = tr("ISO-Datei schreiben")) }
                    context.contentResolver.openOutputStream(isoZiel, "w")?.use { o -> iso.inputStream().use { it.copyTo(o, 1 shl 20) } }
                        ?: throw java.io.IOException(tr("Die Datei lässt sich nicht anlegen."))
                    true
                } else {
                    val m2 = b!!.mmc.medium() ?: throw IllegalStateException(tr("Keine CD oder DVD eingelegt"))
                    val abbild = dateiAbbild(iso)
                    if (m2.freieBloecke in 1 until abbild.bloecke) throw IllegalStateException(tr("Die HD-Disc passt nicht auf diese Disk."))
                    val bv = Brennvorgang(b.mmc, beobachter(), abbruch)
                    val sha = bv.brennen(m2, abbild, 0, true, optionen.tempoKBs)
                    bv.pruefen(0, abbild.bloecke, sha)
                }
            }
            if (isoZiel != null && ergebnis.isFailure) runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, isoZiel) }
            ergebnis.exceptionOrNull()?.let { android.util.Log.w("LiBurn", "HD-Disc", it) }
            haupt.post {
                ordner.deleteRecursively()
                BrennDienst.beenden(context)
                val gut = ergebnis.getOrNull() == true
                vorgang = vorgang?.copy(phase = Phase.FERTIG, gut = gut, hinweis = null,
                    ergebnis = ergebnis.fold(
                        { ok -> if (ok && isoZiel != null) tr("HD-Disc als ISO-Datei gesichert.")
                                else if (ok) (if (weitereDvds.isEmpty()) tr("HD-Disc gebrannt und geprüft – sie läuft in Blu-ray-Spielern und am Rechner, nicht in DVD-Spielern.")
                                         else tr("DVD {n} fertig. Für den Rest bitte die nächste DVD einlegen.", "n" to 1))
                                else tr("Gebrannt, aber beim Prüfen weicht etwas ab. Die Disk besser nicht verwenden.") },
                        { e -> if (e is Abgebrochen) tr("Abgebrochen.") else tr("HD-Disc ging nicht: {grund}", "grund" to tr(e.message ?: e.toString())) }))
                if (!gut) weitereDvds = emptyList()
                mediumPruefen()
            }
        }
    }

    // ---------- B7: own camcorder DVDs onto the phone ----------

    var dvdTitel by mutableStateOf<List<io.github.veritasx1.liburn.kern.DvdTitel>?>(null)
        private set
    var dvdName by mutableStateOf("")
        private set
    var dvdHinweis by mutableStateOf<String?>(null)
        private set
    var dvdLiest by mutableStateOf(false)
        private set
    val vorschauen = androidx.compose.runtime.mutableStateMapOf<Int, androidx.compose.ui.graphics.ImageBitmap>()
    val dvdWahl = androidx.compose.runtime.mutableStateListOf<Int>()
    var rippFormat by mutableStateOf(RippFormat.VERLUSTFREI)

    /** Reads what is on the inserted DVD (titles, chapters, length) – a protected disc is not read at all. */
    fun dvdLesen() {
        val b = brenner ?: run { dvdHinweis = tr("Kein Brenner angeschlossen"); return }
        dvdLiest = true; dvdHinweis = null; dvdTitel = null; vorschauen.clear(); dvdWahl.clear()
        faden.execute {
            val e = runCatching {
                if (b.mmc.bereit()?.keinMedium == true) throw IllegalStateException(tr("Keine CD oder DVD eingelegt"))
                if ((b.mmc.kopierschutz() ?: 0) != 0) throw IllegalStateException(tr("Diese DVD ist kopiergeschützt. LiBurn liest nur eigene Aufnahmen ohne Kopierschutz."))
                val ende = runCatching { b.mmc.kapazitaet() - 1 }.getOrNull()
                val udf = io.github.veritasx1.liburn.kern.UdfLeser({ s, n -> b.mmc.lesen(s, n) }, ende)
                udf.name to io.github.veritasx1.liburn.kern.DvdLeser(udf).titel()
            }
            haupt.post {
                dvdLiest = false
                e.onSuccess { (name, titel) ->
                    dvdName = name; dvdTitel = titel
                    dvdWahl.addAll(titel.map { it.nummer })
                    if (titel.isEmpty()) dvdHinweis = tr("Auf dieser Disk ist kein Video (DVD-Video oder DVD-VR).")
                    // the stills one after the other, while the list is already there
                    faden.execute {
                        for (t in titel) DvdRippen.vorschau(context, b.mmc, t)?.let { bild -> haupt.post { vorschauen[t.nummer] = bild.asImageBitmap() } }
                    }
                }.onFailure { dvdHinweis = it.message ?: tr("Die DVD ließ sich nicht lesen."); android.util.Log.w("LiBurn", "DVD lesen", it) }
            }
        }
    }

    fun dvdHolen() {
        val b = brenner ?: return
        val titel = dvdTitel?.filter { it.nummer in dvdWahl } ?: return
        if (titel.isEmpty()) return
        val format = rippFormat
        val name = dvdName.ifBlank { heute() }
        abbruch.set(false)
        vorgang = Vorgang(tr("„{name}“ aufs Handy holen", "name" to name), Phase.BRENNEN, brennt = false, kopf = tr("Holen"))
        seite = Seite.VORGANG
        BrennDienst.starten(context, vorgang!!.titel)
        faden.execute {
            val geholt = mutableListOf<Uri>()
            val fehlstellen = mutableListOf<String>()
            val nichtGeholt = mutableListOf<String>()
            val e = runCatching {
                titel.forEachIndexed { i, t ->
                    haupt.post { vorgang = vorgang?.copy(hinweis = tr("Titel {n} von {gesamt}", "n" to (i + 1), "gesamt" to titel.size), fertig = 0, gesamt = 1000) }
                    val r = try {
                        DvdRippen.rippen(context, b.mmc, t, name, format, abbruch) { a ->
                            haupt.post { vorgang = vorgang?.copy(fertig = (a * 1000).toLong()) }
                            BrennDienst.melden(context, vorgang?.titel ?: "", ((i + a) / titel.size).toDouble())
                        }
                    } catch (x: Abgebrochen) { throw x } catch (x: Exception) {
                        // Michelle 18.11.: one unreadable title does not stop the others – it is said in plain words
                        android.util.Log.w("LiBurn", "Titel ${t.nummer}", x)
                        nichtGeholt += if (x is DvdRippen.Unlesbar) tr("Titel {n} ließ sich nicht lesen – die Disk ist dort beschädigt.", "n" to t.nummer)
                            else tr("Titel {n}: {grund}", "n" to t.nummer, "grund" to tr(x.message ?: x.toString()))
                        return@forEachIndexed
                    }
                    geholt += r.uri
                    if (r.fehlstellen.isNotEmpty()) fehlstellen += tr("Titel {n}: {stellen}", "n" to t.nummer,
                        "stellen" to r.fehlstellen.filter { it >= 0 }.map { it.toInt() }.distinct().let { z ->
                            z.take(6).joinToString { "%d:%02d".format(it / 60, it % 60) } + if (z.size > 6) " …" else "" }.ifEmpty { tr("Stellen ohne Zeitangabe") })
                }
            }.exceptionOrNull()
            haupt.post {
                BrennDienst.beenden(context)
                vorgang = vorgang?.copy(phase = Phase.FERTIG, gut = e == null && geholt.isNotEmpty() && nichtGeholt.isEmpty(), hinweis = null, geholt = geholt,
                    ergebnis = (if (nichtGeholt.isEmpty() || e != null) "" else nichtGeholt.joinToString("\n", postfix = "\n")) + when {
                        e == null && geholt.isEmpty() -> tr("Kein Titel ließ sich holen.")
                        e is Abgebrochen -> tr("Abgebrochen.") + (if (geholt.isNotEmpty()) " " + tr("{n} Titel sind schon auf dem Handy.", "n" to geholt.size) else "")
                        e != null -> tr("Holen ging nicht: {grund}", "grund" to tr(e.message ?: e.toString()))
                        fehlstellen.isEmpty() -> tr("{n} Titel in Filme/LiBurn/{name}.", "n" to geholt.size, "name" to name)
                        else -> tr("{n} Titel in Filme/LiBurn/{name}. Nicht lesbare Stellen wurden übersprungen – {stellen}", "n" to geholt.size,
                            "name" to name, "stellen" to fehlstellen.joinToString("; "))
                    })
            }
        }
    }

    /** B7 point 5: the fetched videos as a new video DVD. */
    fun alsVideoDvd(uris: List<Uri>) {
        vorgang = null
        video.clips.clear(); video.titel = ""
        videosHinzufuegen(uris)
        seite = Seite.VIDEO
    }

    // ---------- B6: share → LiBurn, the basket ----------

    var teilenGelesen by mutableStateOf(false)
        private set
    /** The disc's name for „Jetzt brennen (bleibt offen)“ from a share (Olaf 18.11.: name it yourself). */
    var geteiltName by mutableStateOf("")

    /** The default name of a disc: today's date (instead of „BRENNKORB“/„GETEILT“). */
    fun heute(): String = java.text.SimpleDateFormat("d. MMMM yyyy", java.util.Locale.getDefault()).format(java.util.Date())

    fun teilen(uris: List<Uri>) {
        geteilt.clear()
        teilenGelesen = false
        meldung = null
        seite = Seite.TEILEN
        leser.execute {
            val w = uris.mapNotNull { runCatching { Quellen.datei(context, it) }.getOrNull() }
            haupt.post {
                geteilt += w
                teilenGelesen = true
                if (w.size < uris.size) meldung = tr("{n} geteilte Objekte ließen sich nicht lesen.", "n" to (uris.size - w.size))
            }
        }
    }

    /** „Jetzt brennen (bleibt offen)“ straight from the share (its permission lasts while LiBurn is open). */
    fun geteiltBrennen() {
        val o = Ordner("", System.currentTimeMillis(), geteilt.map { it.eintrag }.toMutableList())
        val name = geteiltName.ifBlank { heute() }
        datenBrennen(geschuetzt(o, name), name, abschliessen = false, pruefen = true) { geteilt.clear() }
    }

    fun geteiltInDenKorb() {
        val welche = geteilt.toList()
        val gesamt = welche.sumOf { it.groesse }.coerceAtLeast(1)
        korbKopie = 0f
        leser.execute {
            var fertig = 0L
            val fehler = mutableListOf<String>()
            for (w in welche) {
                runCatching {
                    val e = korb.aufnehmen(context, w.uri, w.name) { n -> val f = (fertig + n).toFloat() / gesamt; haupt.post { korbKopie = f } }
                    haupt.post { korb.dazu(e) }
                    fertig += w.groesse
                }.onFailure { fehler += w.name }
            }
            haupt.post {
                korbKopie = null
                geteilt.clear()
                meldung = if (fehler.isEmpty()) tr("Im Brennkorb.") else tr("Nicht übernommen: {namen}", "namen" to fehler.joinToString(", "))
                seite = Seite.KORB
            }
        }
    }

    fun korbBrennen() {
        val welche = korb.eintraege.toList()
        val name = korb.name.ifBlank { heute() }
        datenBrennen(geschuetzt(korb.wurzel(welche), name), name, abschliessen = false, pruefen = true) { korb.gebrannt(welche) }
    }

    /** Close an open disc (card 3134a49e: „später Abschließen“). Michelle 18.11.: on a CD-R whose last session is already
     *  closed, CLOSE SESSION changes nothing – the drive takes it and the disc stays open. So a write-once disc gets a last,
     *  small session that allows no further one, with everything on the disc taken over (cdrecord does the same); DVD+R
     *  is finalised directly, and only a disc that then really says „complete“ counts as closed. */
    fun scheibeAbschliessen() {
        val b = brenner ?: return
        val m = medium ?: return
        if (m.profil in setOf(0x1B, 0x2B)) {
            abbruch.set(false)
            vorgang = Vorgang(tr("Disk abschließen"), Phase.ABSCHLIESSEN)
            seite = Seite.VORGANG
            faden.execute {
                val e = runCatching { Brennvorgang(b.mmc, beobachter(), abbruch).abschliessen(m) }.exceptionOrNull()
                haupt.post {
                    if (e?.message == Brennvorgang.NICHT_ABGESCHLOSSEN) { vorgang = null; letzteSitzungSchreiben(b) }
                    else vorgang = vorgang?.copy(phase = Phase.FERTIG, gut = e == null,
                        ergebnis = if (e == null) tr("Abgeschlossen – die Disk läuft jetzt in jedem Laufwerk.") else tr("Abschließen ging nicht: {grund}", "grund" to tr(e.message ?: "")))
                    mediumPruefen()
                }
            }
        } else letzteSitzungSchreiben(b)
    }

    private fun letzteSitzungSchreiben(b: Brenner) {
        // Michelle 18.11. (tablet ANR): the drive is asked on the USB thread, never on the main thread
        vorgang = Vorgang(tr("Disk abschließen"), Phase.VORBEREITEN)
        seite = Seite.VORGANG
        faden.execute {
            val name = runCatching { b.mmc.letzteSitzungStart()?.let { Brennvorgang(b.mmc).volumenName(it) } }.getOrNull() ?: tr("Daten")
            haupt.post {
                datenBrennen(Ordner("", System.currentTimeMillis()), name, abschliessen = true, pruefen = true) {}
                vorgang = vorgang?.copy(titel = tr("Disk abschließen"))
            }
        }
    }

    fun isoBrennen(uri: Uri) {
        val iso = runCatching { Quellen.isoAbbild(context, uri) }.getOrNull()
        if (iso == null) { meldung = tr("Die ISO-Datei lässt sich nicht lesen."); return }
        brennen(tr("„{name}“ brennen", "name" to iso.first), optionen.abschliessen, optionen.pruefen) { _, m, bv -> bv.startAdresse(m) to iso.second }
    }

    private fun brennen(titel: String, abschliessen: Boolean, pruefen: Boolean, nachErfolg: () -> Unit = {},
                        abbildMachen: (Brenner, Medium, Brennvorgang) -> Pair<Long, Abbild>) {
        val b = brenner ?: return
        val opt = optionen.copy(abschliessen = abschliessen, pruefen = pruefen)
        abbruch.set(false)
        vorgang = Vorgang(titel, offen = !abschliessen)
        seite = Seite.VORGANG
        faden.execute {
            val bv = Brennvorgang(b.mmc, beobachter(), abbruch)
            val ergebnis = runCatching {
                val m0 = b.mmc.medium() ?: throw IllegalStateException(tr("Keine CD oder DVD eingelegt"))
                // a burn that broke off left an open track: close it first, then the disc takes a new session
                val m = if (bv.offeneSpurSchliessen(m0)) b.mmc.medium() ?: m0 else m0
                val (start, abbild) = abbildMachen(b, m, bv)
                val sha = bv.brennen(m, abbild, start, opt.abschliessen, opt.tempoKBs)
                if (opt.pruefen) bv.pruefen(start, abbild.bloecke, sha) else null
            }
            haupt.post {
                if (ergebnis.isSuccess && ergebnis.getOrNull() != false) nachErfolg()
                vorgang = vorgang?.copy(phase = Phase.FERTIG, gut = ergebnis.isSuccess && ergebnis.getOrNull() != false,
                    ergebnis = ergebnis.fold(
                        { ok -> when (ok) { true -> tr("Gebrannt und geprüft – alles stimmt."); false -> tr("Gebrannt, aber beim Prüfen weicht etwas ab. Die Disk besser nicht verwenden."); null -> tr("Gebrannt.") } },
                        { e -> if (e is Abgebrochen) tr("Abgebrochen. Eine einmal beschreibbare Disk ist danach meist nicht mehr zu gebrauchen.") else tr("Brennen ging nicht: {grund}", "grund" to tr(e.message ?: e.toString())) }))
                mediumPruefen()
            }
        }
    }

    /** B2 point 5: the compilation as an ISO file (to keep, or to burn later). */
    fun isoSichern(ziel: Uri) {
        val name = projekt.name.ifBlank { tr("Daten") }
        val iso = IsoBild(geschuetzt(projekt.wurzel(), name), name)
        abbruch.set(false)
        vorgang = Vorgang(tr("ISO-Datei sichern"), Phase.BRENNEN, 0, iso.bloecke, brennt = false, kopf = tr("Sichern"))
        seite = Seite.VORGANG
        leser.execute {
            val e = runCatching {
                var fertig = 0L
                context.contentResolver.openOutputStream(ziel, "w")?.use { aus ->
                    iso.schreiben { stueck ->
                        if (abbruch.get()) throw Abgebrochen()
                        aus.write(stueck)
                        fertig += stueck.size / 2048
                        val f = fertig
                        haupt.post { vorgang = vorgang?.copy(fertig = f) }
                    }
                } ?: throw java.io.IOException(tr("Die Datei lässt sich nicht anlegen."))
            }.exceptionOrNull()
            if (e != null) runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, ziel) }
            haupt.post {
                vorgang = vorgang?.copy(phase = Phase.FERTIG, gut = e == null,
                    ergebnis = if (e == null) tr("ISO-Datei gesichert.") else if (e is Abgebrochen) tr("Abgebrochen.") else tr("Sichern ging nicht: {grund}", "grund" to (e.message ?: "")))
            }
        }
    }

    fun abbrechen() = abbruch.set(true)

    fun vorgangFertig() {
        vorgang = null
        seite = Seite.START
        kopieWeg()
    }

    // ---------- Olaf 18.11.: „dass ich die sachen ggf. sichern kann oder auch selber neu brennen kann“ ----------

    /** What is on the disc, for saving or copying: an audio CD (tracks, CD-Text) or data (blocks, name). */
    private class Inhalt(val audio: Boolean, val bloecke: Long, val name: String, val cue: Sichern.Cue?, val auslauf: Long = 0)

    private fun inhaltLesen(b: Brenner): Inhalt {
        val m = b.mmc.medium() ?: throw IllegalStateException(tr("Keine CD oder DVD eingelegt"))
        if (m.zustand == Zustand.LEER) throw IllegalStateException(tr("Die Disk ist leer."))
        // protected discs (CSS) are not read – § 95a UrhG, no exception for a private copy
        if (!m.istCd && (b.mmc.kopierschutz() ?: 0) != 0)
            throw IllegalStateException(tr("Diese Disk ist kopiergeschützt. LiBurn sichert und kopiert nur Disks ohne Kopierschutz."))
        if (m.audioSpuren > 0 && m.datenSpuren > 0) throw IllegalStateException(tr("CDs mit Musik und Daten zusammen kann LiBurn noch nicht sichern."))
        if (m.istAudioCd) {
            val toc = b.mmc.inhaltsverzeichnis()
            val ct = b.mmc.cdTextLesen()
            val titel = ct?.get(0x80).orEmpty(); val wer = ct?.get(0x81).orEmpty()
            val cue = Sichern.Cue(titel[0].orEmpty().trim(), wer[0].orEmpty().trim(),
                toc.spuren.filter { it.audio }.map { Triple(it.start, titel[it.nummer].orEmpty().trim(), wer[it.nummer].orEmpty().trim()) })
            return Inhalt(true, toc.ende, cue.album.ifBlank { tr("Audio-CD") }, cue)
        }
        val kap = b.mmc.kapazitaet()
        if (kap <= 0) throw IllegalStateException(tr("Die Disk ist leer."))
        // only the ISO volume, without run-out and padding (Michelle 18.11.); without ISO (UDF only) everything, and on a CD
        // the 2 run-out blocks at the end are not reported as unreadable
        val starts = runCatching { b.mmc.inhaltsverzeichnis().spuren.filter { !it.audio }.map { it.start } }.getOrNull().orEmpty() + 0L
        val volumen = io.github.veritasx1.liburn.kern.Volumen.groesse({ b.mmc.lesen(it, 1) }, starts, kap)
        val name = runCatching { Brennvorgang(b.mmc).volumenName(0) }.getOrNull()?.trim()?.ifBlank { null } ?: heute()
        return Inhalt(false, volumen ?: kap, name, null,
            if (volumen == null && m.istCd) io.github.veritasx1.liburn.kern.Volumen.CD_AUSLAUF else 0)
    }

    private fun dateiName(s: String) = s.replace(Regex("""[\\/:*?"<>|]+"""), "_").trim().take(60).ifBlank { "Disk" }

    /** Progress into the page and the notification – at most every half percent. */
    private fun melder(): (Long, Long) -> Unit {
        var zuletzt = -1L
        return { f, g ->
            val stufe = if (g > 0) f * 200 / g else 0
            if (stufe != zuletzt) {
                zuletzt = stufe
                haupt.post { vorgang = vorgang?.copy(fertig = f, gesamt = g) }
                BrennDienst.melden(context, vorgang?.titel ?: "", if (g > 0) f.toDouble() / g else 0.0)
            }
        }
    }

    private fun luecken(fehler: Long, audio: Boolean) = if (fehler == 0L) "" else " " +
        (if (audio) tr("{n} Blöcke ließen sich nicht lesen (dort Stille).", "n" to fehler) else tr("{n} Blöcke ließen sich nicht lesen (dort Nullen).", "n" to fehler))

    /** The whole disc as a file into the chosen folder: ISO (data, video, AVCHD) or BIN + CUE with CD-Text (audio CD). */
    fun scheibeSichern(baum: Uri) {
        val b = brenner ?: return
        abbruch.set(false)
        vorgang = Vorgang(tr("Disk sichern"), brennt = false, kopf = tr("Sichern"))
        seite = Seite.VORGANG
        BrennDienst.starten(context, vorgang!!.titel)
        faden.execute {
            val angelegt = mutableListOf<Uri>()
            var fehler = 0L; var name = ""; var audio = false
            val e = runCatching {
                val inh = inhaltLesen(b); name = inh.name; audio = inh.audio
                haupt.post { vorgang = vorgang?.copy(titel = tr("„{name}“ sichern", "name" to inh.name), phase = Phase.BRENNEN, gesamt = inh.bloecke) }
                val cr = context.contentResolver
                val ordner = android.provider.DocumentsContract.buildDocumentUriUsingTree(baum, android.provider.DocumentsContract.getTreeDocumentId(baum))
                fun anlegen(n: String, mime: String) = (android.provider.DocumentsContract.createDocument(cr, ordner, mime, n)
                    ?: throw java.io.IOException(tr("Die Datei lässt sich nicht anlegen."))).also { angelegt += it }
                val basis = dateiName(inh.name)
                val ziel = anlegen(if (inh.audio) "$basis.bin" else "$basis.iso", if (inh.audio) "application/octet-stream" else "application/x-iso9660-image")
                (cr.openOutputStream(ziel, "w") ?: throw java.io.IOException(tr("Die Datei lässt sich nicht anlegen."))).buffered(1 shl 20).use { aus ->
                    fehler = if (inh.audio) Sichern.audio(b.mmc, inh.bloecke, aus, abbruch, melder()) else Sichern.daten(b.mmc, inh.bloecke, aus, abbruch, melder(), inh.auslauf)
                }
                inh.cue?.let { c ->
                    val cue = anlegen("$basis.cue", "application/octet-stream")
                    cr.openOutputStream(cue, "w")?.use { it.write(Sichern.cue("$basis.bin", c.album, c.interpret, c.spuren).toByteArray()) }
                }
            }.exceptionOrNull()
            if (e != null) angelegt.forEach { runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, it) } }
            if (e != null) android.util.Log.w("LiBurn", "Disk sichern", e)
            haupt.post {
                BrennDienst.beenden(context)
                vorgang = vorgang?.copy(phase = Phase.FERTIG, gut = e == null, hinweis = null, ergebnis = when {
                    e == null -> (if (audio) tr("„{name}“ ist als BIN und CUE (mit CD-Text) gesichert.", "name" to name)
                                  else tr("„{name}“ ist als ISO-Datei gesichert.", "name" to name)) + luecken(fehler, audio)
                    e is Abgebrochen -> tr("Abgebrochen.")
                    else -> tr("Sichern ging nicht: {grund}", "grund" to tr(e.message ?: e.toString()))
                })
            }
        }
    }

    /** A copy with the one drive: the disc into the phone, then a blank in, burn, check. */
    private class Kopie(val datei: File, val audio: Boolean, val bloecke: Long, val name: String, val cue: Sichern.Cue?, val sha: ByteArray?)
    private var kopie: Kopie? = null

    private fun kopieWeg() { kopie?.datei?.delete(); kopie = null }

    fun scheibeKopieren() {
        val b = brenner ?: return
        kopieWeg()
        abbruch.set(false)
        vorgang = Vorgang(tr("Disk kopieren"), kopf = tr("Kopieren"))
        seite = Seite.VORGANG
        BrennDienst.starten(context, vorgang!!.titel)
        faden.execute {
            val e = runCatching {
                val inh = inhaltLesen(b)
                val ordner = File(context.getExternalFilesDir(null) ?: context.filesDir, "kopie").apply { mkdirs() }
                val bytes = inh.bloecke * (if (inh.audio) 2352 else 2048)
                if (android.os.StatFs(ordner.path).availableBytes < bytes + (200L shl 20))
                    throw IllegalStateException(tr("Auf dem Handy ist zu wenig Platz: {n} nötig.", "n" to groesse(bytes)))
                haupt.post { vorgang = vorgang?.copy(titel = tr("„{name}“ kopieren", "name" to inh.name), phase = Phase.VORBEREITEN,
                    hinweis = tr("Die Disk wird ins Handy gelesen …"), gesamt = inh.bloecke) }
                val datei = File(ordner, "abbild.bin")
                val sha = java.security.MessageDigest.getInstance("SHA-256")
                val fehler = java.security.DigestOutputStream(datei.outputStream(), sha).buffered(1 shl 20).use { aus ->
                    if (inh.audio) Sichern.audio(b.mmc, inh.bloecke, aus, abbruch, melder()) else Sichern.daten(b.mmc, inh.bloecke, aus, abbruch, melder(), inh.auslauf)
                }
                kopie = Kopie(datei, inh.audio, inh.bloecke, inh.name, inh.cue, if (inh.audio) null else sha.digest())
                if (fehler > 0) haupt.post { meldung = tr("Beim Lesen der Vorlage:") + luecken(fehler, inh.audio) }
                runCatching { b.mmc.auswerfen() }
            }.exceptionOrNull()
            if (e != null) {
                kopieWeg()
                haupt.post {
                    BrennDienst.beenden(context)
                    vorgang = vorgang?.copy(phase = Phase.FERTIG, gut = false, hinweis = null, brennt = false,
                        ergebnis = if (e is Abgebrochen) tr("Abgebrochen.") else tr("Kopieren ging nicht: {grund}", "grund" to tr(e.message ?: e.toString())))
                }
            } else kopieBrennen(b)
        }
    }

    /** After a good copy: the same image onto one more blank. */
    fun nochEineKopie() {
        val b = brenner ?: return
        if (kopie == null) return
        abbruch.set(false)
        vorgang = vorgang?.copy(phase = Phase.VORBEREITEN, gut = null, ergebnis = null, fertig = 0, nochmal = false, seit = SystemClock.elapsedRealtime())
        BrennDienst.starten(context, vorgang?.titel ?: "")
        faden.execute { runCatching { b.mmc.auswerfen() }; kopieBrennen(b) }
    }

    /** On the USB thread: wait for a fitting blank (eject a wrong one), then burn the image and check it. */
    private fun kopieBrennen(b: Brenner) {
        val k = kopie ?: return
        val e = runCatching {
            var m: Medium? = null
            var zuletzt = ""
            while (m == null) {
                if (abbruch.get()) throw Abgebrochen()
                val jetzt = runCatching { if (b.mmc.bereit() == null) b.mmc.medium() else null }.getOrNull()
                val hinweis = when {
                    jetzt == null -> tr("Jetzt einen Rohling einlegen ({art}).", "art" to if (k.audio) "CD-R" else if (k.bloecke > Platz.CD) "DVD" else tr("CD oder DVD"))
                    jetzt.zustand != Zustand.LEER -> tr("Diese Disk ist nicht leer – bitte einen leeren Rohling einlegen.")
                    k.audio && !jetzt.istCd -> tr("Für eine Audio-CD braucht es eine CD-R.")
                    jetzt.freieBloecke in 1 until (if (k.audio) k.bloecke + 150 else k.bloecke) ->
                        tr("Der Rohling ist zu klein – bitte einen größeren einlegen.")
                    else -> { m = jetzt; null }
                }
                if (hinweis != null) {
                    if (hinweis != zuletzt) {
                        zuletzt = hinweis
                        haupt.post { vorgang = vorgang?.copy(phase = Phase.VORBEREITEN, hinweis = hinweis, fertig = 0, gesamt = 0) }
                        BrennDienst.melden(context, hinweis, 0.0)
                        if (jetzt != null) runCatching { b.mmc.auswerfen() }
                    }
                    Thread.sleep(2000)
                }
            }
            val medium = m!!
            haupt.post { vorgang = vorgang?.copy(hinweis = null) }
            if (k.audio) {
                val c = k.cue!!
                val spuren = Sichern.spuren(c, k.bloecke)
                val ein = k.datei.inputStream().buffered(1 shl 20)
                ein.use {
                    var gelesen = 0L
                    AudioBrennvorgang(b.mmc, beobachter(), abbruch).brennen(medium, spuren, Sichern.cdText(c), { i, senke ->
                        val von = c.spuren[i].first * 2352
                        if (von > gelesen) { ein.skip(von - gelesen); gelesen = von }
                        var rest = spuren[i].bloecke * 2352
                        val puffer = ByteArray(27 * 2352)
                        while (rest > 0) {
                            val r = ein.read(puffer, 0, minOf(rest, puffer.size.toLong()).toInt())
                            if (r <= 0) break
                            senke(puffer.copyOf(r)); rest -= r; gelesen += r
                        }
                    }, optionen.tempoKBs)
                }
                null
            } else {
                val bv = Brennvorgang(b.mmc, beobachter(), abbruch)
                val start = bv.startAdresse(medium)
                val abbild = Abbild(k.bloecke) { senke ->
                    val sha = java.security.MessageDigest.getInstance("SHA-256")
                    k.datei.inputStream().buffered(1 shl 20).use { ein ->
                        val puffer = ByteArray(64 * 2048)
                        while (true) {
                            var n = 0
                            while (n < puffer.size) { val r = ein.read(puffer, n, puffer.size - n); if (r < 0) break; n += r }
                            if (n == 0) break
                            val stueck = puffer.copyOf(n); sha.update(stueck); senke(stueck)
                            if (n < puffer.size) break
                        }
                    }
                    sha.digest()
                }
                val sha = bv.brennen(medium, abbild, start, abschliessen = true, tempoKBs = optionen.tempoKBs)
                bv.pruefen(start, k.bloecke, sha)
            }
        }
        haupt.post {
            BrennDienst.beenden(context)
            val ok = e.isSuccess && e.getOrNull() != false
            vorgang = vorgang?.copy(phase = Phase.FERTIG, gut = ok, hinweis = null, brennt = true, nochmal = ok && kopie != null,
                ergebnis = e.fold(
                    { p -> when (p) { true -> tr("Kopie gebrannt und geprüft – alles stimmt."); false -> tr("Gebrannt, aber beim Prüfen weicht etwas ab. Die Disk besser nicht verwenden."); null -> tr("Kopie gebrannt.") } },
                    { x -> if (x is Abgebrochen) tr("Abgebrochen.") else tr("Brennen ging nicht: {grund}", "grund" to tr(x.message ?: x.toString())) }))
            if (!ok && e.exceptionOrNull() is Abgebrochen) kopieWeg()
            mediumPruefen()
        }
    }

    /** „Abbild brennen …“: an ISO file as before, or a saved audio CD (its CUE and BIN chosen together). */
    fun abbildBrennen(uris: List<Uri>) {
        fun name(u: Uri) = Quellen.datei(context, u)?.name.orEmpty()
        val cueUri = uris.firstOrNull { name(it).endsWith(".cue", true) }
        if (cueUri == null) { uris.firstOrNull()?.let { isoBrennen(it) }; return }
        val binUri = uris.firstOrNull { it != cueUri } ?: run { meldung = tr("Bitte die CUE- und die BIN-Datei zusammen auswählen."); return }
        val b = brenner ?: return
        val c = runCatching { Sichern.cueLesen(context.contentResolver.openInputStream(cueUri)!!.use { it.readBytes().toString(Charsets.UTF_8) }) }.getOrNull()
        val laenge = Quellen.datei(context, binUri)?.groesse ?: 0L
        if (c == null || c.spuren.isEmpty() || laenge <= 0) { meldung = tr("Die CUE-Datei lässt sich nicht lesen."); return }
        kopieWeg()
        abbruch.set(false)
        vorgang = Vorgang(tr("„{name}“ brennen", "name" to c.album.ifBlank { tr("Audio-CD") }))
        seite = Seite.VORGANG
        BrennDienst.starten(context, vorgang!!.titel)
        faden.execute {
            // the BIN is copied into the phone first: a shared file can not be read twice reliably
            val e = runCatching {
                val ordner = File(context.getExternalFilesDir(null) ?: context.filesDir, "kopie").apply { mkdirs() }
                val datei = File(ordner, "abbild.bin")
                context.contentResolver.openInputStream(binUri)!!.use { ein -> datei.outputStream().use { ein.copyTo(it, 1 shl 20) } }
                kopie = Kopie(datei, true, laenge / 2352, c.album, c, null)
            }.exceptionOrNull()
            if (e != null) haupt.post { vorgang = vorgang?.copy(phase = Phase.FERTIG, gut = false, ergebnis = tr("Brennen ging nicht: {grund}", "grund" to (e.message ?: ""))) }
            else kopieBrennen(b)
        }
    }

    private fun beobachter() = object : Beobachter {
        override fun phase(p: Phase) = haupt.post {
            vorgang = vorgang?.copy(phase = p, fertig = 0, gesamt = 0, phaseSeit = SystemClock.elapsedRealtime())
        }.let { }

        override fun fortschritt(fertig: Long, gesamt: Long) = haupt.post { vorgang = vorgang?.copy(fertig = fertig, gesamt = gesamt) }.let { }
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
        abbruch.set(true)
        brenner?.let { b -> faden.execute { b.close() } }
        brenner = null
        faden.shutdown()
        leser.shutdown()
    }

    companion object {
        const val FREIGABE = "io.github.veritasx1.liburn.FREIGABE"
    }
}
