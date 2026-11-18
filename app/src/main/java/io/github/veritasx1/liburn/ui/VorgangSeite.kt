package io.github.veritasx1.liburn.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.veritasx1.liburn.BrennerModell
import io.github.veritasx1.liburn.kern.Phase
import io.github.veritasx1.liburn.tr
import kotlinx.coroutines.delay

/** Card 8338b35e point 4: the burn under way – phase, progress with the time left, cancel (asked first); the result. */
@Composable
fun VorgangSeite(m: BrennerModell) {
    val p = palette()
    val v = m.vorgang ?: return
    var frage by remember { mutableStateOf(false) }
    var jetzt by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(v.gut) { while (v.gut == null) { jetzt = SystemClock.elapsedRealtime(); delay(500) } }
    BackHandler { if (v.gut != null) m.vorgangFertig() else frage = true }

    Column(Modifier.fillMaxSize().background(p.grouped).windowInsetsPadding(WindowInsets.statusBars)) {
        GrosserTitel(if (v.gut == null) (v.kopf ?: tr("Brennen")) else if (v.gut) tr("Fertig") else tr("Nicht fertig"), Modifier.padding(top = 36.dp))
        val phase = when (v.phase) {
            Phase.VORBEREITEN -> tr("Vorbereiten")
            Phase.FORMATIEREN -> tr("Scheibe vorbereiten (Formatieren)")
            Phase.BRENNEN -> v.kopf ?: tr("Brennen")
            Phase.ABSCHLIESSEN -> if (v.offen) tr("Spur schließen (Scheibe bleibt offen)") else tr("Abschließen")
            Phase.PRUEFEN -> tr("Prüfen")
            Phase.FERTIG -> tr("Fertig")
        }
        if (v.gut == null) {
            val anteil = if (v.gesamt > 0) (v.fertig.toFloat() / v.gesamt).coerceIn(0f, 1f) else -1f
            val sek = (jetzt - v.phaseSeit) / 1000f
            // time left from the rate so far – only once a few seconds have passed, else it jumps about
            val rest = if (anteil in 0.02f..0.999f && sek > 5) ((sek / anteil) * (1 - anteil)).toLong() else null
            val gesamtSek = (jetzt - v.seit) / 1000
            Abschnitt(v.titel, fuss = if (v.brennt && v.phase == Phase.ABSCHLIESSEN && m.medium?.istDvd == true)
                                          tr("Das Abschließen kann bei einer DVD bis zu 10 Minuten dauern. Den Brenner nicht trennen.")
                                      else if (v.brennt) tr("Den Brenner nicht trennen und das Handy nicht bewegen. Der Bildschirm bleibt an.")
                                      else tr("Das Handy kann dabei liegen bleiben – LiBurn läuft mit einer Mitteilung weiter.")) {
                Zeile(v.hinweis ?: phase, if (anteil >= 0) "%d %%".format((anteil * 100).toInt()) else null)
                Zeile(tr("Restzeit"), rest?.let { "%d:%02d".format(it / 60, it % 60) } ?: "–")
                Zeile(tr("Läuft seit"), "%d:%02d".format(gesamtSek / 60, gesamtSek % 60), trenner = false)
                Fortschritt(anteil, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
            }
            Abschnitt(null) {
                Zeile(tr("Abbrechen"), farbe = p.red, trenner = false) { frage = true }
            }
        } else {
            Abschnitt(v.titel, fuss = v.ergebnis) {
                if (v.brennt) Zeile(tr("Auswerfen"), farbe = p.blue) { m.auswerfen() }
                // card B7 point 5: what came from a DVD, as a new video DVD
                if (v.nochmal) Zeile(tr("Noch eine Kopie brennen"), farbe = p.blue) { m.nochEineKopie() }
                if (v.geholt.isNotEmpty()) Zeile(tr("Als Video-DVD zusammenstellen"), farbe = p.blue) { m.alsVideoDvd(v.geholt) }
                Zeile(tr("Fertig"), farbe = p.blue, trenner = false) { m.vorgangFertig() }
            }
        }
    }
    if (frage && v.gut == null) {
        BestaetigungsBlatt(tr("Brennen abbrechen?"), tr("Eine einmal beschreibbare Scheibe ist danach meist nicht mehr zu gebrauchen."),
            tr("Abbrechen"), tr("Weiterbrennen"), { frage = false }) { frage = false; m.abbrechen() }
    }
}

/** iOS action sheet with one destructive choice and „cancel“ – the page dimmed behind. */
@Composable
fun BestaetigungsBlatt(titel: String, text: String, ja: String, nein: String, onNein: () -> Unit, onJa: () -> Unit) {
    val p = palette()
    BackHandler(onBack = onNein)
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.35f))
        .clickable(androidx.compose.foundation.interaction.MutableInteractionSource(), null, onClick = onNein),
        contentAlignment = androidx.compose.ui.Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(8.dp)) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.material)) {
                BasicText(titel, style = style(13f, 600, p.secondary).copy(textAlign = TextAlign.Center),
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp))
                BasicText(text, style = style(13f, 400, p.secondary).copy(textAlign = TextAlign.Center),
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 14.dp))
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(0.5.dp).background(p.separator))
                BasicText(ja, style = style(17f, 400, p.red).copy(textAlign = TextAlign.Center),
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onJa).padding(vertical = 18.dp))
            }
            BasicText(nein, style = style(17f, 600, p.blue).copy(textAlign = TextAlign.Center),
                modifier = Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.cell)
                    .clickable(role = Role.Button, onClick = onNein).padding(vertical = 18.dp))
        }
    }
}
