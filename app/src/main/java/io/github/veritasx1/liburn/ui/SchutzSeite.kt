package io.github.veritasx1.liburn.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.veritasx1.liburn.BrennerModell
import io.github.veritasx1.liburn.Lage
import io.github.veritasx1.liburn.Schutz
import io.github.veritasx1.liburn.Seite
import io.github.veritasx1.liburn.tr

/** A password field: dots, the password keyboard, the label for accessibility services. */
@Composable
fun PasswortFeld(platzhalter: String, wert: String, aendern: (String) -> Unit) {
    val p = palette()
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
        if (wert.isEmpty()) BasicText(platzhalter, style = style(17f, 400, p.tertiary))
        BasicTextField(wert, { aendern(it.take(128)) }, singleLine = true, textStyle = style(17f, 400, p.label),
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            cursorBrush = SolidColor(p.blue), modifier = Modifier.fillMaxWidth().semantics { contentDescription = platzhalter })
    }
}

/** Card B10: „Mit Passwort verschlüsseln“ – on the data, basket and share pages, before „Brennen“. */
@Composable
fun SchutzAbschnitt(m: BrennerModell) {
    val p = palette()
    val c = LocalContext.current
    val fingerabdruck = remember { Schutz.fingerabdruckMoeglich(c) }
    val pw = m.schutzPasswort
    val fuss = when {
        !m.schutzAn -> tr("Mit Passwort liegen alle Dateien verschlüsselt (AES-256) in einer 7z-Datei – auch ihre Namen. Öffnen mit LiBurn, 7-Zip oder Keka.")
        pw.isEmpty() -> tr("Mindestens {n} Zeichen.", "n" to MINDESTENS) + " " + tr("Ohne das Passwort ist nichts zu retten – auch nicht von LiBurn. Gut aufheben.")
        pw.length < MINDESTENS -> tr("Zu kurz: mindestens {n} Zeichen.", "n" to MINDESTENS)
        m.schutzWiederholung.isNotEmpty() && m.schutzWiederholung != pw -> tr("Die beiden Passwörter sind nicht gleich.")
        else -> when (Schutz.staerke(pw)) { 0 -> tr("Schwaches Passwort – besser länger, mit Ziffern und Zeichen."); 1 -> tr("Mittleres Passwort."); else -> tr("Starkes Passwort.") } +
            " " + tr("Ohne das Passwort ist nichts zu retten – auch nicht von LiBurn. Gut aufheben.")
    }
    Abschnitt(tr("Passwort"), fuss = fuss) {
        SchalterZeile(tr("Mit Passwort verschlüsseln"), m.schutzAn, trenner = m.schutzAn) { m.schutzAn = it }
        if (m.schutzAn) {
            PasswortFeld(tr("Passwort"), pw) { m.schutzPasswort = it }
            Box(Modifier.fillMaxWidth().padding(start = 16.dp).heightIn(min = 0.5.dp).background(p.separator)) {}
            PasswortFeld(tr("Passwort wiederholen"), m.schutzWiederholung) { m.schutzWiederholung = it }
            if (fingerabdruck) {
                Box(Modifier.fillMaxWidth().padding(start = 16.dp).heightIn(min = 0.5.dp).background(p.separator)) {}
                SchalterZeile(tr("Am Handy mit Fingerabdruck öffnen"), m.schutzMerken, trenner = false) { m.schutzMerken = it }
            }
        }
    }
}

/** May the burn start (password chosen and typed twice the same)? */
fun schutzBereit(m: BrennerModell) = !m.schutzAn || (m.schutzPasswort.length >= MINDESTENS && m.schutzPasswort == m.schutzWiederholung)

const val MINDESTENS = 8

/** Why a burn with password cannot start yet – for the page's footer; null when it can. */
fun schutzGrund(m: BrennerModell): String? = when {
    schutzBereit(m) -> null
    m.schutzPasswort.length < MINDESTENS -> tr("Erst ein Passwort mit mindestens {n} Zeichen eingeben.", "n" to MINDESTENS)
    else -> tr("Erst das Passwort ein zweites Mal gleich eingeben.")
}

/** Starts a burn – with „open with fingerprint“ first the fingerprint, which unlocks the key that keeps the password. */
fun mitSchutz(c: android.content.Context, m: BrennerModell, los: () -> Unit) {
    if (m.schutzAn && m.schutzMerken && Schutz.fingerabdruckMoeglich(c)) {
        val cipher = runCatching { Schutz.zumMerken() }.getOrNull() ?: run { los(); return }
        Schutz.fragen(c, tr("Passwort mit Fingerabdruck merken"), cipher, { m.merkCipher = it; los() }) { m.meldung = it }
    } else los()
}

/** Card B10: opening an encrypted disc on the phone – by password or fingerprint, into a folder of choice. */
@Composable
fun OeffnenSeite(m: BrennerModell) {
    val p = palette()
    val c = LocalContext.current
    BackHandler { m.seite = Seite.START }
    var pw by remember { mutableStateOf("") }
    var fertigesPw by remember { mutableStateOf<String?>(null) }
    val ziel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> val w = fertigesPw; if (u != null && w != null) m.behaelterOeffnen(u, w) }
    LaunchedEffect(m.lage) { if (m.lage == Lage.Bereit && m.behaelter == null && !m.behaelterLiest) m.behaelterSuchen() }
    val bh = m.behaelter
    Column(Modifier.fillMaxSize().background(p.grouped).windowInsetsPadding(WindowInsets.statusBars)) {
        NavLeiste(tr("LiBurn"), tr("Verschlüsselte Scheibe"), { m.seite = Seite.START })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBars)
            .windowInsetsPadding(WindowInsets.ime).padding(bottom = 24.dp)) {
            Abschnitt(tr("Auf der Scheibe"), fuss = m.behaelterHinweis ?: if (bh != null) tr("Die Dateien kommen entschlüsselt in einen neuen Ordner, den du wählst.") else null) {
                when {
                    bh != null -> Zeile(bh.name, if (m.behaelterLiest) tr("prüfe …") else groesse(bh.groesse), trenner = false)
                    m.behaelterLiest -> Zeile(tr("Die Scheibe wird gelesen …"), trenner = false)
                    else -> Zeile(tr("Erneut lesen"), farbe = p.blue, trenner = false) { m.behaelterSuchen() }
                }
            }
            if (bh != null) {
                Abschnitt(tr("Passwort")) { PasswortFeld(tr("Passwort"), pw) { pw = it } }
                GefuellterKnopf(tr("Öffnen …"), aktiv = pw.isNotEmpty() && !m.behaelterLiest, modifier = Modifier.padding(16.dp)) { val w = pw; m.behaelterPruefen(w) { fertigesPw = w; ziel.launch(null) } }
                val cipher = remember(bh.kennung) { Schutz.zumHolen(c, bh.kennung) }
                if (cipher != null) Abschnitt(null) {
                    Zeile(tr("Mit Fingerabdruck öffnen …"), farbe = p.blue, trenner = false) {
                        Schutz.fragen(c, tr("Scheibe öffnen"), cipher, { cc ->
                            runCatching { Schutz.holen(c, bh.kennung, cc) }.onSuccess { fertigesPw = it; ziel.launch(null) }
                                .onFailure { m.behaelterHinweis = tr("Fingerabdruck ging nicht.") }
                        }) { m.behaelterHinweis = it }
                    }
                }
            }
        }
    }
}
