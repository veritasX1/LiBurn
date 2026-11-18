package io.github.veritasx1.liburn.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.veritasx1.liburn.BrennerModell
import io.github.veritasx1.liburn.Lage
import io.github.veritasx1.liburn.Seite
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.github.veritasx1.liburn.kern.Faehigkeiten
import io.github.veritasx1.liburn.kern.Medium
import io.github.veritasx1.liburn.kern.Zustand
import io.github.veritasx1.liburn.tr
import kotlinx.coroutines.delay
import java.util.Locale

/** Card 7094e5d1 point 2: the start screen – the burner (name, what it can write), the inserted disc (kind, empty or
 *  written, room), eject and erase. Without a burner a clear hint, including the power. */
/** The app: the start page, the data disc page, the burn under way. */
@Composable
fun App(m: BrennerModell, bildschirmAn: (Boolean) -> Unit) {
    LaunchedEffect(m.arbeit != null || m.vorgang?.gut == null && m.vorgang != null) {
        bildschirmAn(m.arbeit != null || m.vorgang?.gut == null && m.vorgang != null)
    }
    when (m.seite) {
        Seite.START -> Startseite(m)
        Seite.DATEN -> DatenSeite(m)
        Seite.VORGANG -> if (m.vorgang != null) VorgangSeite(m) else Startseite(m)
        Seite.TEILEN -> TeilenSeite(m)
        Seite.KORB -> KorbSeite(m)
        Seite.AUDIO -> AudioSeite(m)
        Seite.VIDEO -> VideoSeite(m)
        Seite.DVD_HOLEN -> DvdHolenSeite(m)
        Seite.OEFFNEN -> OeffnenSeite(m)
    }
}

@Composable
fun Startseite(m: BrennerModell) {
    val p = palette()
    var loeschFrage by remember { mutableStateOf(false) }
    var abschliessenFrage by remember { mutableStateOf(false) }

    // Every 2 s: what is inserted (the drive tells no one when a disc goes in)
    LaunchedEffect(m.lage) {
        while (m.lage == Lage.Bereit) {
            m.mediumPruefen()
            delay(2000)
        }
    }

    Box(Modifier.fillMaxSize().background(p.grouped)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)) {
            GrosserTitel("LiBurn", Modifier.padding(top = 36.dp))
            when (val l = m.lage) {
                Lage.KeinBrenner -> Abschnitt(null, fuss = tr("Den Brenner per USB-C anschließen. Viele Brenner brauchen mehr Strom, als das Handy liefert – dann mit Netzteil oder einem Y-Kabel mit zweitem Stecker anschließen.")) {
                    Zeile(tr("Kein Brenner angeschlossen"), trenner = false)
                }
                is Lage.OhneFreigabe -> {
                    Abschnitt(null, fuss = tr("Android fragt einmal, ob LiBurn den Brenner verwenden darf.")) {
                        Zeile(l.geraet.productName?.trim()?.takeIf { it.isNotEmpty() } ?: tr("USB-Brenner"), trenner = false)
                    }
                    GefuellterKnopf(tr("Brenner verwenden"), modifier = Modifier.padding(16.dp)) { m.freigabeErbitten(l.geraet) }
                }
                Lage.Verbinde -> Abschnitt(null) {
                    Zeile(tr("Verbinde mit dem Brenner …"), trenner = false)
                    Fortschritt(-1f, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
                }
                is Lage.Fehler -> Abschnitt(null, fuss = l.text) {
                    Zeile(tr("Der Brenner antwortet nicht"))
                    Zeile(tr("Erneut versuchen"), farbe = p.blue, trenner = false) { m.suchen() }
                }
                Lage.Bereit -> Bereit(m, { loeschFrage = true }) { abschliessenFrage = true }
            }
            // Michelle 18.11.: putting together, the basket and saving an ISO work without a burner – only burning needs it
            BrennenAbschnitt(m)
        }
        LoeschBlatt(loeschFrage, m.medium, { loeschFrage = false }) { schnell ->
            loeschFrage = false
            m.loeschen(schnell)
        }
        // card 3134a49e: close an open disc later
        if (abschliessenFrage) BestaetigungsBlatt(tr("Scheibe abschließen?"),
            tr("Danach lässt sich nichts mehr dazubrennen. Dafür liest jedes Laufwerk die Scheibe, auch alte CD- und DVD-Spieler."),
            tr("Abschließen"), tr("Abbrechen"), { abschliessenFrage = false }) { abschliessenFrage = false; m.scheibeAbschliessen() }
    }
}

@Composable
private fun Bereit(m: BrennerModell, loeschen: () -> Unit, abschliessen: () -> Unit) {
    val p = palette()
    val lw = m.laufwerk ?: return
    Abschnitt(tr("Brenner")) {
        Zeile(tr("Name"), lw.name)
        Zeile(tr("Firmware"), lw.revision, trenner = false)
    }
    m.faehig?.let { FaehigkeitenAbschnitt(it) }

    val a = m.arbeit
    if (a != null) {
        var jetzt by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
        LaunchedEffect(a.seit) { while (true) { jetzt = SystemClock.elapsedRealtime(); delay(500) } }
        val sek = (jetzt - a.seit) / 1000
        val wert = if (a.fortschritt >= 0) "%d %%".format((a.fortschritt * 100).toInt()) else "%d:%02d".format(sek / 60, sek % 60)
        Abschnitt(a.titel, fuss = tr("Den Brenner währenddessen nicht trennen.")) {
            Zeile(tr("Läuft"), wert, trenner = false)
            Fortschritt(a.fortschritt, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
        }
    }

    val md = m.medium
    val fuss = when {
        md?.profil == 0x1A -> tr("DVD+RW wird beim Brennen einfach überschrieben – Löschen ist nicht nötig.")
        md == null -> null
        md.zustand == Zustand.ABGESCHLOSSEN && !md.kannLoeschen -> tr("Diese Scheibe ist abgeschlossen – auf sie lässt sich nichts mehr brennen.")
        else -> null
    }
    Abschnitt(tr("Medium"), fuss = fuss) {
        if (md == null) Zeile(tr("Keine CD oder DVD eingelegt"), trenner = false)
        else MediumZeilen(md)
    }

    Abschnitt(null, fuss = m.meldung) {
        val arbeitet = m.arbeit != null
        val danach = md != null && (md.kannLoeschen || md.zustand == Zustand.ANGEFANGEN && md.profil !in setOf(0x1A, 0x13, 0x12))
        Zeile(tr("Auswerfen"), farbe = p.blue, aktiv = !arbeitet, trenner = m.kannEinziehen || danach) { m.auswerfen() }
        if (m.kannEinziehen) Zeile(tr("Einziehen"), farbe = p.blue, aktiv = !arbeitet, trenner = danach) { m.einziehen() }
        val offen = md != null && md.zustand == Zustand.ANGEFANGEN && md.profil !in setOf(0x1A, 0x13, 0x12)
        if (offen) Zeile(tr("Abschließen …"), farbe = p.blue, aktiv = !arbeitet, trenner = md?.kannLoeschen == true) { abschliessen() }
        if (md?.kannLoeschen == true) Zeile(tr("Löschen …"), farbe = p.red, aktiv = !arbeitet, trenner = false, onClick = loeschen)
    }
}

/** Card 8338b35e and later: what LiBurn can make – always there, with or without a burner. */
@Composable
private fun BrennenAbschnitt(m: BrennerModell) {
    val p = palette()
    val md = m.medium
    val iso = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) m.abbildBrennen(uris) }
    val sichernNach = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(m::scheibeSichern) }
    Abschnitt(tr("Brennen")) {
        Zeile(tr("Daten-CD oder -DVD …"), farbe = p.blue, aktiv = m.arbeit == null) { m.seite = Seite.DATEN }
        Zeile(tr("Audio-CD …"), farbe = p.blue, aktiv = m.arbeit == null) { m.seite = Seite.AUDIO }
        Zeile(tr("Video-DVD oder HD-Disc …"), farbe = p.blue, aktiv = m.arbeit == null) { m.seite = Seite.VIDEO }
        Zeile(tr("DVD aufs Handy holen …"), farbe = p.blue, aktiv = m.arbeit == null) { m.seite = Seite.DVD_HOLEN }
        Zeile(tr("Brennkorb"), if (m.korb.eintraege.isEmpty()) tr("leer") else "${m.korb.eintraege.size} · ${groesse(m.korb.groesse)}") { m.seite = Seite.KORB }
        Zeile(tr("Abbild brennen (ISO oder BIN/CUE) …"), farbe = p.blue, aktiv = m.arbeit == null && md != null, trenner = false) {
            iso.launch(arrayOf("application/x-iso9660-image", "application/octet-stream", "*/*"))
        }
    }
    // Olaf 18.11.: keep a disc as a file, or burn it anew
    val voll = md != null && md.zustand != Zustand.LEER
    Abschnitt(tr("Sichern und kopieren"), fuss = tr("Audio-CDs werden BIN und CUE mit CD-Text, alle anderen Scheiben eine ISO-Datei. Kopieren geht mit einem Laufwerk: erst lesen, dann den Rohling einlegen. Kopiergeschützte Scheiben liest LiBurn nicht.")) {
        Zeile(tr("Scheibe als Datei sichern …"), farbe = p.blue, aktiv = m.arbeit == null && voll) { sichernNach.launch(null) }
        Zeile(tr("Scheibe kopieren …"), farbe = p.blue, aktiv = m.arbeit == null && voll) { m.scheibeKopieren() }
        Zeile(tr("Verschlüsselte Scheibe öffnen …"), farbe = p.blue, aktiv = m.arbeit == null && voll, trenner = false) { m.seite = Seite.OEFFNEN }
    }

}

@Composable
private fun FaehigkeitenAbschnitt(f: Faehigkeiten) {
    val zeilen = listOf(
        "CD-R" to f.cdR, "CD-RW" to f.cdRw, "DVD-R" to f.dvdMinusR, "DVD-RW" to f.dvdMinusRw, "DVD+R" to f.dvdPlusR,
        "DVD+RW" to f.dvdPlusRw, tr("Double Layer (DVD±R DL)") to f.doppelschicht, tr("CD am Stück (Disc-at-Once)") to f.sao,
        tr("CD-Text laut Laufwerk") to f.cdTextHinweis,
    )
    Abschnitt(tr("Kann brennen"), fuss = tr("Ob CD-Text wirklich auf die CD kommt, meldet nicht jedes Laufwerk richtig – LiBurn liest es nach dem Brennen zurück.")) {
        zeilen.forEachIndexed { i, (name, ja) ->
            Zeile(name, zeichen = if (ja) Zeichen.HAKEN else Zeichen.STRICH, trenner = i < zeilen.lastIndex)
        }
    }
}

@Composable
private fun MediumZeilen(md: Medium) {
    // Michelle 18.11.: a closed audio CD-R is a „CD-R“ with tracks and time, not „CD-ROM, 9,4 MB“
    Zeile(tr("Art"), when {
        md.istAudioCd -> tr("Audio-{art} · {n} Titel · {zeit}", "art" to md.artGenau, "n" to md.audioSpuren,
            "zeit" to "%d:%02d".format(md.audioSekunden / 60, md.audioSekunden % 60))
        md.audioSpuren > 0 -> tr("{art} mit Audio und Daten", "art" to md.artGenau)
        else -> md.artGenau
    })
    Zeile(tr("Zustand"), when (md.zustand) {
        Zustand.LEER -> tr("Leer")
        Zustand.ANGEFANGEN -> when (md.sitzungen) { 0 -> tr("Offen"); 1 -> tr("Offen · 1 Sitzung"); else -> tr("Offen · {n} Sitzungen", "n" to md.sitzungen) }
        Zustand.ABGESCHLOSSEN -> tr("Abgeschlossen")
        Zustand.ANDERS -> tr("Unbekannt")
    })
    if (md.zustand != Zustand.ABGESCHLOSSEN) Zeile(tr("Frei"), platz(md, md.freieBloecke, true))
    if (md.belegteBloecke > 0 && !md.istAudioCd) Zeile(tr("Belegt"), platz(md, md.belegteBloecke, false))
    Zeile(tr("Wiederbeschreibbar"), if (md.loeschbar) tr("Ja") else tr("Nein"), trenner = false)
}

/** CD sizes in MB as one says „700 MB“ (MiB) and with the audio minutes, DVD sizes in GB as on the box („4,7 GB“). */
fun platz(md: Medium, bloecke: Long, mitMinuten: Boolean): String {
    val bytes = bloecke * 2048
    val l = Locale.getDefault()
    return if (md.istDvd) String.format(l, "%.2f GB", bytes / 1e9)
    else {
        val mb = String.format(l, "%.1f MB", bytes / 1048576.0)
        val s = bloecke / 75
        if (mitMinuten && md.istCd) "$mb · ${s / 60}:%02d min".format(s % 60) else mb
    }
}

/** iOS action sheet: erase quickly or completely, or cancel – at the bottom, the page dimmed behind. */
@Composable
private fun LoeschBlatt(offen: Boolean, md: Medium?, abbrechen: () -> Unit, los: (Boolean) -> Unit) {
    val p = palette()
    if (offen) BackHandler(onBack = abbrechen)
    AnimatedVisibility(offen, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f))
            .clickable(MutableInteractionSource(), null, onClick = abbrechen))
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(offen, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
            Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(8.dp)) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.material)) {
                    BasicText(tr("{art} löschen?", "art" to (md?.artGenau ?: "")), style = style(13f, 600, p.secondary).copy(textAlign = TextAlign.Center),
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp))
                    BasicText(tr("Alles auf der Scheibe geht verloren."), style = style(13f, 400, p.secondary).copy(textAlign = TextAlign.Center),
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 14.dp))
                    BlattKnopf(tr("Schnell löschen (etwa eine Minute)"), p.red) { los(true) }
                    BlattKnopf(tr("Vollständig löschen (dauert so lange, wie die Scheibe lang ist)"), p.red) { los(false) }
                }
                Box(Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.cell)) {
                    BlattKnopf(tr("Abbrechen"), p.blue, fett = true, trenner = false, onClick = abbrechen)
                }
            }
        }
    }
}

@Composable
private fun BlattKnopf(text: String, farbe: Color, fett: Boolean = false, trenner: Boolean = true, onClick: () -> Unit) {
    val p = palette()
    Column {
        if (trenner) Box(Modifier.fillMaxWidth().padding(0.dp).heightIn(min = 0.5.dp, max = 0.5.dp).background(p.separator))
        Row(Modifier.fillMaxWidth().heightIn(min = 57.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BasicText(text, style = style(17f, if (fett) 600 else 400, farbe).copy(textAlign = TextAlign.Center), modifier = Modifier.fillMaxWidth())
        }
    }
}
