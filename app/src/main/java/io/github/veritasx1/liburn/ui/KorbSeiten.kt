package io.github.veritasx1.liburn.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.veritasx1.liburn.BrennerModell
import io.github.veritasx1.liburn.Lage
import io.github.veritasx1.liburn.Platz
import io.github.veritasx1.liburn.Seite
import io.github.veritasx1.liburn.kern.Medium
import io.github.veritasx1.liburn.tr

/** Card 3134a49e: what was shared – burn now (the disc stays open) or into the basket. */
@Composable
fun TeilenSeite(m: BrennerModell) {
    val p = palette()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    BackHandler { m.geteilt.clear(); m.seite = Seite.START }
    val groesse = m.geteilt.sumOf { it.groesse }
    val md = m.medium
    val passt = md != null && Platz.frei(md)?.let { it * 2048 > groesse } == true
    Column(Modifier.fillMaxSize().background(p.grouped).windowInsetsPadding(WindowInsets.statusBars)) {
        NavLeiste(tr("LiBurn"), tr("Geteilt"), { m.geteilt.clear(); m.seite = Seite.START })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)) {
            Abschnitt(objekte(m.geteilt.size) + " · " + groesse(groesse), fuss = m.meldung) {
                if (m.geteilt.isEmpty() && m.teilenGelesen) Zeile(tr("Nichts davon ließ sich lesen."), aktiv = false, trenner = false)
                else if (m.geteilt.isEmpty()) {
                    Zeile(tr("Wird gelesen …"), trenner = false)
                    Fortschritt(-1f, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
                }
                m.geteilt.forEachIndexed { i, w -> Zeile(w.name, groesse(w.groesse), trenner = i < m.geteilt.lastIndex) }
            }
            Abschnitt(tr("Name der Scheibe"), fuss = tr("So heißt die Scheibe am Computer.")) {
                NamensFeld(m.geteiltName, m.heute()) { m.geteiltName = it }
            }
            SchutzAbschnitt(m)
            val kopie = m.korbKopie
            if (kopie != null) Abschnitt(tr("In den Brennkorb")) {
                Zeile(tr("Wird übernommen"), "%d %%".format((kopie * 100).toInt()), trenner = false)
                Fortschritt(kopie, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
            }
            Abschnitt(null, fuss = sitzungsHinweis(md) + " " + tr("Der Brennkorb sammelt, bis du alles in einem Rutsch brennst.")) {
                Zeile(tr("Jetzt brennen (bleibt offen)"), farbe = p.blue, aktiv = m.geteilt.isNotEmpty() && passt && m.lage == Lage.Bereit && kopie == null && schutzBereit(m)) { mitSchutz(ctx, m) { m.geteiltBrennen() } }
                Zeile(tr("In den Brennkorb"), farbe = p.blue, aktiv = m.geteilt.isNotEmpty() && kopie == null, trenner = false) { m.geteiltInDenKorb() }
            }
            if (m.lage != Lage.Bereit) Abschnitt(null, fuss = tr("Zum Brennen den Brenner anschließen und eine Scheibe einlegen.")) {
                Zeile(tr("Kein Brenner bereit"), trenner = false, aktiv = false)
            }
        }
    }
}

/** The basket: what is collected, the room, burn it all (open). */
@Composable
fun KorbSeite(m: BrennerModell) {
    val p = palette()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var leeren by remember { mutableStateOf(false) }
    BackHandler { m.seite = Seite.START }
    val k = m.korb
    val md = m.medium
    val frei = Platz.frei(md)
    val passt = frei != null && frei * 2048 > k.groesse
    Column(Modifier.fillMaxSize().background(p.grouped).windowInsetsPadding(WindowInsets.statusBars)) {
        NavLeiste(tr("LiBurn"), tr("Brennkorb"), { m.seite = Seite.START })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)) {
            Abschnitt(objekte(k.eintraege.size) + " · " + groesse(k.groesse),
                fuss = when {
                    md == null -> tr("Keine CD oder DVD eingelegt.")
                    frei == null -> tr("Auf diese Scheibe lässt sich nichts mehr brennen.")
                    !passt -> tr("Passt nicht – {g} zu viel.", "g" to groesse(k.groesse - frei * 2048))
                    else -> tr("{art} · noch {g} frei", "art" to md.artGenau, "g" to groesse(frei * 2048 - k.groesse))
                }) {
                if (k.eintraege.isEmpty()) Zeile(tr("Der Brennkorb ist leer. Fotos, Videos und Dateien kommen über „Teilen → LiBurn“ hinein."), aktiv = false, trenner = false)
                k.eintraege.toList().forEachIndexed { i, e -> Zeile(e.name, groesse(e.groesse), trenner = i < k.eintraege.lastIndex) }
            }
            Abschnitt(tr("Name der Scheibe"), fuss = tr("So heißt die Scheibe am Computer. Bei einer weiteren Sitzung gilt der neue Name.")) {
                NamensFeld(k.name, m.heute()) { k.benennen(it) }
            }
            SchutzAbschnitt(m)
            Abschnitt(null, fuss = sitzungsHinweis(md) + (m.meldung?.let { " $it" } ?: "")) {
                Zeile(tr("Jetzt brennen (bleibt offen)"), farbe = p.blue, aktiv = k.eintraege.isNotEmpty() && passt && m.lage == Lage.Bereit && schutzBereit(m)) { mitSchutz(ctx, m) { m.korbBrennen() } }
                Zeile(tr("Brennkorb leeren …"), farbe = p.red, aktiv = k.eintraege.isNotEmpty(), trenner = false) { leeren = true }
            }
        }
    }
    if (leeren) BestaetigungsBlatt(tr("Brennkorb leeren?"), tr("Die Kopien im Brennkorb werden gelöscht. Die Originale bleiben, wo sie sind."),
        tr("Leeren"), tr("Abbrechen"), { leeren = false }) { leeren = false; k.eintraege.toList().forEach { k.entfernen(it) } }
}

fun objekte(n: Int) = if (n == 1) tr("1 Objekt") else tr("{n} Objekte", "n" to n)

/** What a further session costs (card 3134a49e: honest): CD ≈ 13,5 MB each, DVD±R little, DVD±RW nothing. */
fun sitzungsHinweis(md: Medium?): String = when {
    md == null -> ""
    md.profil in setOf(0x1A, 0x13, 0x12) -> tr("Auf dieser {art} wird angehängt – es geht nichts verloren.", "art" to md.artGenau)
    md.istCd -> tr("Jede weitere Sitzung kostet auf einer CD etwa 13,5 MB.")
    else -> tr("Jede weitere Sitzung kostet auf einer DVD nur wenig Platz.")
}

/** Olaf 18.11.: the disc's name, typed in – today's date when left empty. */
@Composable
fun NamensFeld(wert: String, vorgabe: String, aendern: (String) -> Unit) {
    val p = palette()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp), contentAlignment = androidx.compose.ui.Alignment.CenterStart) {
        if (wert.isEmpty()) androidx.compose.foundation.text.BasicText(vorgabe, style = style(17f, 400, p.tertiary))
        androidx.compose.foundation.text.BasicTextField(wert, { aendern(it.take(32)) }, singleLine = true, textStyle = style(17f, 400, p.label),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(p.blue),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = tr("Name der Scheibe") })
    }
}
