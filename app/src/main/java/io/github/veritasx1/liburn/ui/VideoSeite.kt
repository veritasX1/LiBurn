package io.github.veritasx1.liburn.ui

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.veritasx1.liburn.BrennerModell
import io.github.veritasx1.liburn.Clip
import io.github.veritasx1.liburn.Lage
import io.github.veritasx1.liburn.Platz
import io.github.veritasx1.liburn.Qualitaet
import io.github.veritasx1.liburn.Seite
import io.github.veritasx1.liburn.VideoDvd
import io.github.veritasx1.liburn.kern.Zustand
import io.github.veritasx1.liburn.tr
import java.text.DateFormat
import java.util.Date

/** Card 98cd85a0: camcorder clips as a video DVD – order, title, quality with „fits“, chapters; converting takes long, so
 *  LiBurn says how long and runs on with a notification. */
@Composable
fun VideoSeite(m: BrennerModell) {
    val p = palette()
    val v = m.video
    val c = LocalContext.current
    var gewaehlt by remember { mutableStateOf<Clip?>(null) }
    var qualitaetWahl by remember { mutableStateOf(false) }
    BackHandler { when { gewaehlt != null -> gewaehlt = null; qualitaetWahl -> qualitaetWahl = false; else -> m.seite = Seite.START } }
    val clips = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) m.videosHinzufuegen(it) }
    val hd = v.art == io.github.veritasx1.liburn.DiscArt.AVCHD
    val isoZiel = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-iso9660-image")) { u ->
        u?.let { if (m.video.art == io.github.veritasx1.liburn.DiscArt.AVCHD) m.avchdBrennen(isoZiel = it) else m.videoBrennen(isoZiel = it) } }
    val brennen = { if (hd) m.avchdBrennen() else m.videoBrennen() }
    // Android 13+: the notification while converting needs the permission
    val mitteilung = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33) mitteilung.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    val md = m.medium
    val bytes = VideoDvd.nutzbar(Platz.frei(md)?.takeIf { md?.istDvd == true } ?: Platz.DVD)
    val rate = m.videoRate(md)
    val hdBytes = io.github.veritasx1.liburn.AvchdDisc.nutzbar(Platz.frei(md)?.takeIf { md?.istDvd == true } ?: Platz.DVD)
    val passtMin = if (hd) io.github.veritasx1.liburn.AvchdDisc.minuten(v.hdFormat, hdBytes) else VideoDvd.minuten(rate, bytes)
    val dvds = if (v.clips.isEmpty()) 0 else if (hd) VideoDvd.verteilen(v.clips.filter { it.info != null },
        v.hdFormat.videoKbit + io.github.veritasx1.liburn.AvchdDisc.AUDIO_KBIT - VideoDvd.AUDIO_KBIT, hdBytes).size
        else VideoDvd.verteilen(v.clips.filter { it.info != null }, rate, bytes).size
    val laedt = run {
        val b = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val s = b?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        s == BatteryManager.BATTERY_STATUS_CHARGING || s == BatteryManager.BATTERY_STATUS_FULL
    }
    val dvdBereit = m.lage == Lage.Bereit && md != null && md.istDvd && (md.zustand == Zustand.LEER || md.profil in setOf(0x1A, 0x13))
    val bereit = v.clips.any { it.info != null } && v.liest == 0

    if (qualitaetWahl) {
        Column(Modifier.fillMaxSize().background(p.grouped).windowInsetsPadding(WindowInsets.statusBars)) {
            NavLeiste(tr("Video-DVD"), tr("Qualität"), { qualitaetWahl = false })
            Abschnitt(null, fuss = tr("„Passend“ nimmt die beste Qualität, mit der alles auf eine DVD passt.")) {
                Qualitaet.entries.forEachIndexed { i, q ->
                    val r = q.kbit ?: (VideoDvd.passendeRate(v.sekunden, bytes) ?: 3000)
                    Zeile(qualitaetName(q), tr("bis {zeit} h", "zeit" to zeitH(VideoDvd.minuten(r, bytes))), zeichen = if (v.qualitaet == q) Zeichen.HAKEN else null,
                        trenner = i < Qualitaet.entries.size - 1) { v.qualitaet = q; qualitaetWahl = false }
                }
            }
        }
        return
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(p.grouped).windowInsetsPadding(WindowInsets.statusBars)) {
            NavLeiste(tr("LiBurn"), if (hd) tr("HD-Disc") else tr("Video-DVD"), { m.seite = Seite.START }, rechts = tr("Brennen"), rechtsAktiv = bereit && dvdBereit) { brennen() }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars)
                .windowInsetsPadding(WindowInsets.ime).padding(bottom = 24.dp)) {
                // card B8 point 4: which kind of disc – with what it plays in
                Abschnitt(tr("Art der Scheibe"), fuss = if (hd)
                    tr("HD-Disc (AVCHD): volle HD-Auflösung. Läuft in Blu-ray-Spielern, auf der PlayStation und am Rechner – nicht in normalen DVD-Spielern.")
                    else tr("Video-DVD: läuft in jedem DVD- und Blu-ray-Spieler, in DVD-Auflösung.")) {
                    Zeile(tr("Video-DVD"), tr("DVD-Spieler"), zeichen = if (!hd) Zeichen.HAKEN else null) { v.art = io.github.veritasx1.liburn.DiscArt.VIDEO_DVD }
                    Zeile(tr("HD-Disc (AVCHD)"), tr("Blu-ray-Spieler"), zeichen = if (hd) Zeichen.HAKEN else null, trenner = false) { v.art = io.github.veritasx1.liburn.DiscArt.AVCHD }
                }
                if (hd) Abschnitt(tr("Bild"), fuss = if (v.hdFormat == io.github.veritasx1.liburn.HdFormat.FULL_HD)
                    tr("1920 × 1080 mit 25 Bildern je Sekunde – volle Schärfe; die meisten Blu-ray-Spieler spielen es.")
                    else tr("1280 × 720 mit 50 Bildern je Sekunde – genau nach AVCHD-Norm, flüssige Bewegung; falls ein Spieler Full HD nicht annimmt.")) {
                    Zeile(tr("Full HD 1080"), zeichen = if (v.hdFormat == io.github.veritasx1.liburn.HdFormat.FULL_HD) Zeichen.HAKEN else null) { v.hdFormat = io.github.veritasx1.liburn.HdFormat.FULL_HD }
                    Zeile(tr("HD 720, flüssig"), zeichen = if (v.hdFormat == io.github.veritasx1.liburn.HdFormat.HD_720) Zeichen.HAKEN else null, trenner = false) { v.hdFormat = io.github.veritasx1.liburn.HdFormat.HD_720 }
                }
                Abschnitt(tr("Laufzeit"), fuss = when {
                    dvds > 1 -> tr("Passt nicht auf eine DVD – es werden {n} DVDs, nacheinander gebrannt.", "n" to dvds)
                    hd -> tr("passt: {zeit} h von {max} h", "zeit" to zeitH(v.sekunden / 60), "max" to zeitH(passtMin))
                    else -> tr("passt: {zeit} h von {max} h bei „{q}“", "zeit" to zeitH(v.sekunden / 60), "max" to zeitH(passtMin), "q" to qualitaetName(v.qualitaet))
                }) {
                    if (!hd) Zeile(tr("Qualität"), qualitaetName(v.qualitaet), onClick = { qualitaetWahl = true })
                    Zeile(tr("Spielzeit"), spielzeit(v.sekunden), trenner = false)
                }

                Abschnitt(tr("Clips"), fuss = tr("Jeder Clip wird ein Kapitel. Antippen zum Verschieben oder Entfernen.")) {
                    if (v.clips.isEmpty() && v.liest == 0) Zeile(tr("Noch keine Clips"), aktiv = false)
                    v.clips.forEachIndexed { i, k ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(role = Role.Button) { gewaehlt = k }.padding(start = 16.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            BasicText("${i + 1}", style = style(17f, 400, p.secondary, tabular = true), modifier = Modifier.width(28.dp))
                            Box(Modifier.weight(1f)) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        BasicText(k.name, style = style(17f, 400, p.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val info = k.info
                                        BasicText(k.fehler ?: (DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(k.datum)) +
                                            (info?.let { " · ${it.breite}×${it.hoehe}${if (it.halbbilder != null) "i" else "p"}" } ?: "")),
                                            style = style(13f, 400, if (k.fehler != null) p.red else p.secondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    BasicText(k.info?.let { zeit(it.sekunden.toLong()) } ?: "–", style = style(17f, 400, p.secondary, tabular = true))
                                }
                                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(0.5.dp).background(p.separator))
                            }
                        }
                    }
                    if (v.liest > 0) {
                        Zeile(tr("Clips werden geprüft …"), trenner = false)
                        Fortschritt(-1f, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
                    }
                    Zeile(tr("Clips hinzufügen …"), farbe = p.blue, trenner = false) { clips.launch(arrayOf("video/*")) }
                }

                Abschnitt(tr("Titel"), fuss = tr("Der Name der DVD.")) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                        if (v.titel.isEmpty()) BasicText(tr("Video-DVD"), style = style(17f, 400, p.tertiary))
                        BasicTextField(v.titel, { v.titel = it.take(30) }, singleLine = true, textStyle = style(17f, 400, p.label),
                            cursorBrush = SolidColor(p.blue), modifier = Modifier.fillMaxWidth().semantics { contentDescription = tr("Titel") })
                    }
                }

                if (!hd) Abschnitt(tr("Kapitel und Menü"), fuss = if (v.menue == io.github.veritasx1.liburn.Menue.KEINS) tr("Ohne Menü spielt die DVD sofort los.")
                    else tr("Das Menü zeigt ein Standbild des ersten Clips, den Titel und die Clips zum Anwählen.")) {
                    SchalterZeile(tr("Zusätzlich alle 5 Minuten ein Kapitel"), v.kapitelFuenfMin) { v.kapitelFuenfMin = it }
                    listOf(io.github.veritasx1.liburn.Menue.DUNKEL to tr("Menü dunkel"), io.github.veritasx1.liburn.Menue.HELL to tr("Menü hell"),
                        io.github.veritasx1.liburn.Menue.KEINS to tr("Ohne Menü")).forEachIndexed { i, (a, name) ->
                        Zeile(name, zeichen = if (v.menue == a) Zeichen.HAKEN else null, trenner = i < 2) { v.menue = a }
                    }
                }

                Abschnitt(null, fuss = (if (!bereit && v.clips.isNotEmpty()) tr("Noch kein Clip ist geprüft – erst dann geht es weiter.") + " " else "") +
                    tr("Das Umwandeln braucht auf dem Handy etwa so lange wie die Videos selbst, oft länger. LiBurn läuft mit einer Mitteilung weiter, auch wenn das Handy weggelegt wird.") +
                    (if (!laedt) " " + tr("Am besten das Ladekabel anschließen.") else "") + (m.meldung?.let { " $it" } ?: "")) {
                    Zeile(tr("Als ISO-Datei sichern …"), farbe = p.blue, aktiv = bereit) { isoZiel.launch(v.titel.ifBlank { if (hd) "AVCHD" else "DVD" } + ".iso") }
                    Zeile(tr("Nächste DVD brennen"), farbe = p.blue, aktiv = m.weitereDvds.isNotEmpty() && dvdBereit, trenner = false) { m.naechsteDvd() }
                }
                GefuellterKnopf(if (hd) tr("HD-Disc brennen") else tr("Video-DVD brennen"), aktiv = bereit && dvdBereit, modifier = Modifier.padding(16.dp)) { brennen() }
                if (!dvdBereit) BasicText(tr("Zum Brennen eine leere DVD±R oder eine DVD±RW einlegen."), style = style(13f, 400, p.secondary),
                    modifier = Modifier.padding(horizontal = 32.dp))
            }
        }
        val g = gewaehlt
        if (g != null) AuswahlBlatt(g.name, listOf(tr("Nach oben") to p.blue, tr("Nach unten") to p.blue, tr("Entfernen") to p.red), { gewaehlt = null }) { i ->
            when (i) { 0 -> v.verschieben(g, -1); 1 -> v.verschieben(g, 1); 2 -> v.clips.remove(g) }
            gewaehlt = null
        }
    }
}

fun zeitH(minuten: Double) = "%d:%02d".format((minuten / 60).toInt(), (minuten % 60).toInt())

/** Michelle 18.11.: 47 s showed as „0:00 h“ – under an hour as minutes and seconds. */
fun spielzeit(sekunden: Double) = if (sekunden < 3600) tr("{zeit} min", "zeit" to "%d:%02d".format((sekunden / 60).toInt(), (sekunden % 60).toInt()))
    else zeitH(sekunden / 60) + " h"

fun qualitaetName(q: Qualitaet) = when (q) {
    Qualitaet.PASSEND -> tr("Passend")
    Qualitaet.BESTE -> tr("Beste")
    Qualitaet.STANDARD -> tr("Standard")
    Qualitaet.LANG -> tr("Lange Laufzeit")
}
