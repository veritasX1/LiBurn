package io.github.veritasx1.liburn.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.veritasx1.liburn.BrennerModell
import io.github.veritasx1.liburn.Platz
import io.github.veritasx1.liburn.Seite
import io.github.veritasx1.liburn.kern.IsoBild
import io.github.veritasx1.liburn.kern.Zustand
import io.github.veritasx1.liburn.tr
import java.util.Locale

/** Card 8338b35e points 1–3, 5: put a data disc together – files and folders, how much room is left, name, speed,
 *  close or leave open, check; burn, or save as an ISO file. */
@Composable
fun DatenSeite(m: BrennerModell) {
    val p = palette()
    val pr = m.projekt
    var tempoWahl by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    BackHandler { if (tempoWahl) tempoWahl = false else m.seite = Seite.START }
    LaunchedEffect(Unit) { m.tempiLaden() }

    val dateien = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) m.dateienHinzufuegen(uris) }
    val ordner = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(m::ordnerHinzufuegen) }
    val isoZiel = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-iso9660-image")) { uri: Uri? -> uri?.let(m::isoSichern) }
    // Michelle 18.11. (tablet, ZUI): no answer to the ISO type – then the save dialog for any file
    val isoZielAllgemein = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? -> uri?.let(m::isoSichern) }

    if (tempoWahl) {
        TempoWahl(m, tr("Daten-CD/DVD")) { tempoWahl = false }
        return
    }

    val md = m.medium
    val name = pr.name.ifBlank { tr("Daten") }
    // the image's real size (directories, descriptors, padding) – laid out without reading a file
    val bloecke = remember(pr.eintraege.size, pr.name, md?.istCd) {
        if (pr.eintraege.isEmpty()) 0L else IsoBild(pr.wurzel(), name, polster = if (md?.istCd != false) 150 else 0).bloecke
    }
    val frei = Platz.frei(md)
    val zuGross = frei != null && bloecke > frei
    val kannBrennen = pr.eintraege.isNotEmpty() && pr.liest == 0 && md != null && frei != null && !zuGross && m.arbeit == null

    Column(Modifier.fillMaxSize().background(p.grouped).windowInsetsPadding(WindowInsets.statusBars)) {
        NavLeiste(tr("LiBurn"), tr("Daten-CD/DVD"), { m.seite = Seite.START }, rechts = tr("Brennen"), rechtsAktiv = kannBrennen && schutzBereit(m)) { mitSchutz(ctx, m) { m.datenBrennen() } }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars)
            .windowInsetsPadding(WindowInsets.ime).padding(bottom = 24.dp)) {

            Abschnitt(tr("Platz"), fuss = platzFuss(md, frei, bloecke, zuGross)) {
                PlatzBalken(bloecke, frei ?: if (md?.istDvd == true) Platz.DVD else Platz.CD, zuGross)
            }

            Abschnitt(tr("Inhalt"), fuss = if (md?.zustand == Zustand.ANGEFANGEN) tr("Auf der Scheibe ist schon etwas – es kommt als weitere Sitzung dazu, die bisherigen Dateien bleiben sichtbar.") else null) {
                if (pr.eintraege.isEmpty() && pr.liest == 0) Zeile(tr("Noch nichts ausgewählt"), aktiv = false)
                pr.eintraege.toList().forEach { w ->
                    EintragZeile(w.name, if (w.ordner) tr("{n} Dateien · {g}", "n" to w.anzahl, "g" to groesse(w.groesse)) else groesse(w.groesse),
                        w.ordner) { pr.eintraege.remove(w) }
                }
                if (pr.liest > 0) {
                    Zeile(tr("Ordner wird gelesen …"), trenner = false)
                    Fortschritt(-1f, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
                }
                if (pr.eintraege.isNotEmpty() || pr.liest > 0) Box(Modifier.fillMaxWidth().height(0.5.dp).background(p.separator))
                Zeile(tr("Dateien hinzufügen …"), farbe = p.blue) { dateien.launch(arrayOf("*/*")) }
                Zeile(tr("Ordner hinzufügen …"), farbe = p.blue, trenner = false) { ordner.launch(null) }
            }

            Abschnitt(tr("Name der Scheibe"), fuss = tr("So heißt die Scheibe am Computer.")) {
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                    if (pr.name.isEmpty()) BasicText(tr("Daten"), style = style(17f, 400, p.tertiary))
                    BasicTextField(pr.name, { pr.name = it.take(32) }, singleLine = true, textStyle = style(17f, 400, p.label),
                        cursorBrush = SolidColor(p.blue), modifier = Modifier.fillMaxWidth().semantics { contentDescription = tr("Name der Scheibe") })
                }
            }

            SchutzAbschnitt(m)
            val opt = m.optionen
            Abschnitt(tr("Brennen"), fuss = if (opt.abschliessen) tr("Abgeschlossen läuft die Scheibe in jedem Laufwerk. Offen lässt sich später mehr dazubrennen.")
                                           else tr("Offen lässt sich später mehr dazubrennen – manche alten Geräte lesen solche Scheiben nicht.") + " " + sitzungsHinweis(md)) {
                Zeile(tr("Tempo"), tempoText(opt.tempoKBs, md?.istCd != false), onClick = { tempoWahl = true })
                SchalterZeile(tr("Scheibe abschließen"), opt.abschliessen) { m.optionen = opt.copy(abschliessen = it) }
                SchalterZeile(tr("Danach prüfen"), opt.pruefen, trenner = false) { m.optionen = opt.copy(pruefen = it) }
            }

            Abschnitt(null, fuss = listOfNotNull(tr("Als ISO-Datei lässt sich die Zusammenstellung aufheben oder später brennen."),
                    if (pr.eintraege.isEmpty()) tr("Erst Dateien oder Ordner hinzufügen.") else null, schutzGrund(m), m.meldung).joinToString(" ")) {
                Zeile(tr("Als ISO-Datei sichern …"), farbe = p.blue, aktiv = pr.eintraege.isNotEmpty() && pr.liest == 0 && schutzBereit(m), trenner = false) {
                    try { isoZiel.launch("$name.iso") } catch (_: android.content.ActivityNotFoundException) {
                        runCatching { isoZielAllgemein.launch("$name.iso") }.onFailure { m.meldung = tr("Auf diesem Gerät gibt es keinen Dialog zum Speichern.") }
                    }
                }
            }
            GefuellterKnopf(tr("Brennen"), aktiv = kannBrennen && schutzBereit(m), modifier = Modifier.padding(16.dp)) { mitSchutz(ctx, m) { m.datenBrennen() } }
        }
    }
}

@Composable
private fun EintragZeile(name: String, wert: String, ordner: Boolean, entfernen: () -> Unit) {
    val p = palette()
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    BasicText((if (ordner) "▸ " else "") + name, style = style(17f, 400, p.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicText(wert, style = style(13f, 400, p.secondary, tabular = true))
                }
                // remove: a grey ⊖ like iOS lists
                Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = tr("Entfernen"), onClick = entfernen)
                    .semantics { contentDescription = tr("„{name}“ entfernen", "name" to name) }, contentAlignment = Alignment.Center) {
                    Canvas(Modifier.size(22.dp)) {
                        drawCircle(p.fill)
                        drawLine(p.secondary, Offset(size.width * 0.3f, size.height / 2), Offset(size.width * 0.7f, size.height / 2), size.width * 0.09f, StrokeCap.Round)
                    }
                }
            }
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(0.5.dp).background(p.separator))
        }
    }
}

@Composable
private fun PlatzBalken(bloecke: Long, frei: Long, zuGross: Boolean) {
    val p = palette()
    Column(Modifier.padding(16.dp)) {
        Row(Modifier.fillMaxWidth()) {
            BasicText(groesse(bloecke * 2048), style = style(17f, 600, if (zuGross) p.red else p.label, tabular = true), modifier = Modifier.weight(1f))
            BasicText(tr("von {g}", "g" to groesse(frei * 2048)), style = style(17f, 400, p.secondary, tabular = true))
        }
        Canvas(Modifier.fillMaxWidth().padding(top = 10.dp).height(8.dp)) {
            val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
            drawRoundRect(p.fill, cornerRadius = r)
            val anteil = if (frei > 0) (bloecke.toFloat() / frei).coerceIn(0f, 1f) else 0f
            drawRoundRect(if (zuGross) p.red else p.blue, size = size.copy(width = size.width * anteil), cornerRadius = r)
        }
    }
}

private fun platzFuss(md: io.github.veritasx1.liburn.kern.Medium?, frei: Long?, bloecke: Long, zuGross: Boolean): String = when {
    md == null -> tr("Keine CD oder DVD eingelegt – angezeigt ist eine CD mit 80 Minuten.")
    frei == null -> tr("Auf diese Scheibe lässt sich nichts mehr brennen.")
    zuGross -> tr("Passt nicht – {g} zu viel.", "g" to groesse((bloecke - frei) * 2048))
    else -> tr("{art} · noch {g} frei", "art" to md.art, "g" to groesse((frei - bloecke) * 2048))
}

/** Sizes as on the disc's box: CD in MB (MiB, „700 MB“), from 1 GB on in GB (decimal, „4,7 GB“). */
fun groesse(bytes: Long): String {
    val l = Locale.getDefault()
    return when {
        bytes >= 1_000_000_000L -> String.format(l, "%.2f GB", bytes / 1e9)
        bytes >= 1_048_576L -> String.format(l, "%.1f MB", bytes / 1048576.0)
        else -> String.format(l, "%d kB", (bytes + 1023) / 1024)
    }
}

/** kB/s as the „×“ one knows: CD 1× = 176,4 kB/s, DVD 1× = 1385 kB/s. */
fun tempoText(kBs: Int?, cd: Boolean): String =
    if (kBs == null) tr("Höchstes") else "%d×".format(Math.round(kBs / (if (cd) 176.4 else 1385.0)).toInt().coerceAtLeast(1))

@Composable
fun TempoWahl(m: BrennerModell, zurueckTitel: String, zurueck: () -> Unit) {
    val p = palette()
    val cd = m.medium?.istCd != false
    Column(Modifier.fillMaxSize().background(p.grouped).windowInsetsPadding(WindowInsets.statusBars)) {
        NavLeiste(zurueckTitel, tr("Tempo"), zurueck)
        Column(Modifier.verticalScroll(rememberScrollState())) {
            val werte = listOf<Int?>(null) + m.tempi
            Abschnitt(null, fuss = tr("Langsamer brennt sicherer, wenn eine Scheibe in einem alten Gerät nicht läuft.")) {
                werte.forEachIndexed { i, w ->
                    Zeile(tempoText(w, cd), zeichen = if (m.optionen.tempoKBs == w) Zeichen.HAKEN else null, trenner = i < werte.lastIndex) {
                        m.optionen = m.optionen.copy(tempoKBs = w); zurueck()
                    }
                }
            }
        }
    }
}
