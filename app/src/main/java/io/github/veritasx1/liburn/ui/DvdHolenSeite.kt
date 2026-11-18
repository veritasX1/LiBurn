package io.github.veritasx1.liburn.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.veritasx1.liburn.BrennerModell
import io.github.veritasx1.liburn.Lage
import io.github.veritasx1.liburn.RippFormat
import io.github.veritasx1.liburn.Seite
import io.github.veritasx1.liburn.tr
import java.text.DateFormat
import java.util.Date

/** Card d54b6123 (B7): the own camcorder DVD – its titles with still, date, length and chapters; which ones and how they
 *  come onto the phone. */
@Composable
fun DvdHolenSeite(m: BrennerModell) {
    val p = palette()
    BackHandler { m.seite = Seite.START }
    LaunchedEffect(m.lage, m.medium?.profil) { if (m.lage == Lage.Bereit && m.dvdTitel == null && !m.dvdLiest) m.dvdLesen() }
    val titel = m.dvdTitel
    Column(Modifier.fillMaxSize().background(p.grouped).windowInsetsPadding(WindowInsets.statusBars)) {
        NavLeiste(tr("LiBurn"), tr("DVD aufs Handy holen"), { m.seite = Seite.START }, rechts = tr("Holen"),
            rechtsAktiv = titel != null && m.dvdWahl.isNotEmpty()) { m.dvdHolen() }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)) {
            if (m.lage != Lage.Bereit) {
                Abschnitt(null, fuss = tr("Den Brenner anschließen und die DVD einlegen.")) { Zeile(tr("Kein Brenner bereit"), aktiv = false, trenner = false) }
                return@Column
            }
            Abschnitt(m.dvdName.ifBlank { null } ?: tr("Eingelegte DVD"), fuss = m.dvdHinweis ?: tr("Eigene Aufnahmen vom Camcorder: DVD-Video, DVD-VR oder AVCHD. Kopiergeschützte DVDs liest LiBurn nicht.") + " " +
                tr("8-cm-Scheiben (Mini-DVD vom Camcorder) passen nur in Laufwerke mit Schublade und 8-cm-Mulde – nie in ein Slot-Laufwerk stecken.")) {
                if (m.dvdLiest) { Zeile(tr("Die DVD wird gelesen …"), trenner = false); Fortschritt(-1f, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) }
                if (titel != null && titel.size > 1) {
                    val alle = m.dvdWahl.size == titel.size
                    Zeile(if (alle) tr("Keine auswählen") else tr("Alle auswählen"), farbe = p.blue) {
                        m.dvdWahl.clear(); if (!alle) m.dvdWahl.addAll(titel.map { it.nummer })
                    }
                }
                titel?.forEachIndexed { i, t ->
                    val gewaehlt = t.nummer in m.dvdWahl
                    // Michelle 18.11.: the tick's state for accessibility services (toggleable = checked/unchecked)
                    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).toggleable(gewaehlt, role = Role.Checkbox) { an ->
                        if (an) m.dvdWahl.add(t.nummer) else m.dvdWahl.remove(t.nummer)
                    }.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(80.dp, 45.dp).clip(RoundedCornerShape(6.dp)).background(p.fill)) {
                            m.vorschauen[t.nummer]?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        }
                        Box(Modifier.weight(1f).padding(start = 12.dp)) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    BasicText(tr("Titel {n}", "n" to t.nummer), style = style(17f, 400, p.label))
                                    BasicText(listOfNotNull(
                                        t.datum.takeIf { it > 631_152_000_000L }?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) },
                                        t.sekunden.takeIf { it > 0 }?.let { (if (t.geschaetzt) "≈ " else "") + spielzeit(it) },
                                        t.kapitel.size.takeIf { it > 1 }?.let { tr("{n} Kapitel", "n" to it) },
                                        groesse(t.sektoren * 2048), t.art).joinToString(" · "), style = style(13f, 400, p.secondary))
                                }
                                if (gewaehlt) Haken(p.blue, 20.dp)
                            }
                            if (i < titel.lastIndex) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(0.5.dp).background(p.separator))
                        }
                    }
                }
                if (!m.dvdLiest) Zeile(tr("Erneut lesen"), farbe = p.blue, trenner = false) { m.dvdLesen() }
            }
            Abschnitt(tr("Wie aufs Handy"), fuss = if (m.rippFormat == RippFormat.VERLUSTFREI)
                tr("So wie auf der DVD (MPEG-2) in einer MKV-Datei – schnell und ohne Verlust; manche Handy-Apps spielen MKV nicht.")
                else tr("MP4 mit H.264 und AAC – läuft überall, Halbbilder sauber entflochten; dauert länger.")) {
                Zeile(tr("Verlustfrei (MKV)"), zeichen = if (m.rippFormat == RippFormat.VERLUSTFREI) Zeichen.HAKEN else null) { m.rippFormat = RippFormat.VERLUSTFREI }
                Zeile(tr("Handytauglich (MP4)"), zeichen = if (m.rippFormat == RippFormat.HANDY) Zeichen.HAKEN else null, trenner = false) { m.rippFormat = RippFormat.HANDY }
            }
            GefuellterKnopf(tr("Auf das Handy holen"), aktiv = titel != null && m.dvdWahl.isNotEmpty(), modifier = Modifier.padding(16.dp)) { m.dvdHolen() }
            BasicText(tr("Ablage: Filme/LiBurn/<DVD-Name>, mit Datum im Dateinamen und den Kapiteln. Zerkratzte Stellen werden übersprungen und genannt."),
                style = style(13f, 400, p.secondary), modifier = Modifier.padding(horizontal = 32.dp))
        }
    }
}
