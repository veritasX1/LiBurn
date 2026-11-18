package io.github.veritasx1.liburn.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.veritasx1.liburn.AudioTitel
import io.github.veritasx1.liburn.BrennerModell
import io.github.veritasx1.liburn.Lage
import io.github.veritasx1.liburn.Seite
import io.github.veritasx1.liburn.kern.Zustand
import io.github.veritasx1.liburn.tr

/** Card 8be6bcca: an audio CD like LiDio's – tracks from audio files (titles from their tags), order, album, pauses,
 *  CD-Text, even loudness; burned in one go. Or the files as they are as an MP3 CD. */
@Composable
fun AudioSeite(m: BrennerModell) {
    val p = palette()
    val a = m.audio
    var gewaehlt by remember { mutableStateOf<AudioTitel?>(null) }
    var tempoWahl by remember { mutableStateOf(false) }
    BackHandler { when { gewaehlt != null -> gewaehlt = null; tempoWahl -> tempoWahl = false; else -> m.seite = Seite.START } }
    LaunchedEffect(Unit) { m.tempiLaden() }
    val dateien = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) m.audioHinzufuegen(it) }
    if (tempoWahl) { TempoWahl(m, tr("Audio-CD")) { tempoWahl = false }; return }

    val md = m.medium
    val grenze = md?.takeIf { it.istCd && it.zustand == Zustand.LEER }?.freieBloecke?.let { it / 75 } ?: (80 * 60L)
    val zuLang = a.sekunden > grenze
    val kann = a.titel.isNotEmpty() && a.liest == 0 && !zuLang && m.lage == Lage.Bereit && md != null && md.istCd && md.zustand == Zustand.LEER

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(p.grouped).windowInsetsPadding(WindowInsets.statusBars)) {
            NavLeiste(tr("LiBurn"), tr("Audio-CD"), { m.seite = Seite.START }, rechts = tr("Brennen"), rechtsAktiv = kann) { m.audioBrennen() }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars)
                .windowInsetsPadding(WindowInsets.ime).padding(bottom = 24.dp)) {
                Abschnitt(tr("Spielzeit"), fuss = when {
                    md == null -> tr("Keine CD eingelegt – angezeigt sind 80 Minuten.")
                    !md.istCd || md.zustand != Zustand.LEER -> tr("Für eine Audio-CD braucht es eine leere CD-R oder CD-RW.")
                    zuLang -> tr("Zu lang – {zeit} zu viel.", "zeit" to zeit(a.sekunden - grenze))
                    else -> tr("Noch {zeit} frei.", "zeit" to zeit(grenze - a.sekunden))
                }) {
                    Column(Modifier.padding(16.dp)) {
                        Row(Modifier.fillMaxWidth()) {
                            BasicText(zeit(a.sekunden), style = style(17f, 600, if (zuLang) p.red else p.label, tabular = true), modifier = Modifier.weight(1f))
                            BasicText(tr("von {zeit}", "zeit" to zeit(grenze)), style = style(17f, 400, p.secondary, tabular = true))
                        }
                        Canvas(Modifier.fillMaxWidth().padding(top = 10.dp).height(8.dp)) {
                            val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
                            drawRoundRect(p.fill, cornerRadius = r)
                            drawRoundRect(if (zuLang) p.red else p.blue, size = size.copy(width = size.width * (a.sekunden.toFloat() / grenze).coerceIn(0f, 1f)), cornerRadius = r)
                        }
                    }
                }

                Abschnitt(tr("Titel"), fuss = tr("Antippen zum Verschieben oder Entfernen.")) {
                    if (a.titel.isEmpty() && a.liest == 0) Zeile(tr("Noch keine Titel"), aktiv = false)
                    a.titel.forEachIndexed { i, t ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { gewaehlt = t }.padding(start = 16.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            BasicText("${i + 1}", style = style(17f, 400, p.secondary, tabular = true), modifier = Modifier.width(28.dp))
                            Box(Modifier.weight(1f)) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        BasicText(t.titel, style = style(17f, 400, p.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (t.interpret.isNotBlank()) BasicText(t.interpret, style = style(13f, 400, p.secondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    BasicText(zeit(t.dauerMs / 1000), style = style(17f, 400, p.secondary, tabular = true))
                                }
                                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(0.5.dp).background(p.separator))
                            }
                        }
                    }
                    if (a.liest > 0) {
                        Zeile(tr("Wird gelesen …"), trenner = false)
                        Fortschritt(-1f, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
                    }
                    Zeile(tr("Titel hinzufügen …"), farbe = p.blue, trenner = false) { dateien.launch(arrayOf("audio/*")) }
                }

                Abschnitt(tr("Album"), fuss = tr("Steht als CD-Text auf der Scheibe – Autoradios und viele Spieler zeigen ihn an.")) {
                    Eingabe(tr("Titel des Albums"), a.album) { a.album = it }
                    Eingabe(tr("Interpret"), a.interpret, trenner = false) { a.interpret = it }
                }

                val opt = m.optionen
                Abschnitt(tr("Brennen")) {
                    SchalterZeile(tr("2 Sekunden Pause zwischen den Titeln"), a.pausen) { a.pausen = it }
                    SchalterZeile(tr("CD-Text"), a.cdText) { a.cdText = it }
                    SchalterZeile(tr("Lautstärke angleichen"), a.angleichen) { a.angleichen = it }
                    Zeile(tr("Tempo"), tempoText(opt.tempoKBs, true), onClick = { tempoWahl = true })
                    SchalterZeile(tr("CD-Text danach prüfen"), opt.pruefen, trenner = false, aktiv = a.cdText) { m.optionen = opt.copy(pruefen = it) }
                }
                Abschnitt(null, fuss = tr("Eine MP3-CD nimmt die Dateien, wie sie sind, als Daten-CD – viel mehr Musik, aber nicht jeder CD-Spieler kann sie abspielen.")) {
                    Zeile(tr("Als MP3-CD brennen …"), farbe = p.blue, aktiv = a.titel.isNotEmpty() && m.lage == Lage.Bereit && md != null, trenner = false) { m.mp3CdBrennen() }
                }
                GefuellterKnopf(tr("Audio-CD brennen"), aktiv = kann, modifier = Modifier.padding(16.dp)) { m.audioBrennen() }
            }
        }
        val g = gewaehlt
        if (g != null) AuswahlBlatt(g.titel, listOf(tr("Nach oben") to p.blue, tr("Nach unten") to p.blue, tr("Entfernen") to p.red), { gewaehlt = null }) { i ->
            when (i) { 0 -> a.verschieben(g, -1); 1 -> a.verschieben(g, 1); 2 -> a.titel.remove(g) }
            gewaehlt = null
        }
    }
}

@Composable
private fun Eingabe(titel: String, wert: String, trenner: Boolean = true, aendern: (String) -> Unit) {
    val p = palette()
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth().padding(end = 16.dp), contentAlignment = Alignment.CenterStart) {
            if (wert.isEmpty()) BasicText(titel, style = style(17f, 400, p.tertiary))
            BasicTextField(wert, { aendern(it.take(160)) }, singleLine = true, textStyle = style(17f, 400, p.label),
                cursorBrush = SolidColor(p.blue), modifier = Modifier.fillMaxWidth().semantics { contentDescription = titel })
        }
        if (trenner) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(0.5.dp).background(p.separator))
    }
}

fun zeit(s: Long) = "%d:%02d".format(s / 60, s % 60)

/** iOS action sheet with several choices. */
@Composable
fun AuswahlBlatt(titel: String, wahl: List<Pair<String, Color>>, abbrechen: () -> Unit, gewaehlt: (Int) -> Unit) {
    val p = palette()
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).clickable(MutableInteractionSource(), null, onClick = abbrechen),
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(8.dp)) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.material)) {
                BasicText(titel, style = style(13f, 600, p.secondary).copy(textAlign = TextAlign.Center), maxLines = 2,
                    modifier = Modifier.fillMaxWidth().padding(16.dp))
                wahl.forEachIndexed { i, (text, farbe) ->
                    Box(Modifier.fillMaxWidth().height(0.5.dp).background(p.separator))
                    BasicText(text, style = style(17f, 400, farbe).copy(textAlign = TextAlign.Center),
                        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { gewaehlt(i) }.padding(vertical = 18.dp))
                }
            }
            BasicText(tr("Abbrechen"), style = style(17f, 600, p.blue).copy(textAlign = TextAlign.Center),
                modifier = Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.cell)
                    .clickable(role = Role.Button, onClick = abbrechen).padding(vertical = 18.dp))
        }
    }
}
