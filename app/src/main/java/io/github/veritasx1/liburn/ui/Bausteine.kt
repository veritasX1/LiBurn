package io.github.veritasx1.liburn.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The Li building blocks (LI-GESTALTUNG.md, after LiMail Android ui/Components.kt): large title, inset grouped section,
 *  row, filled button, progress bar. */

@Composable
fun GrosserTitel(text: String, modifier: Modifier = Modifier) {
    BasicText(text, style = style(34f, 700, palette().label), maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp).semantics { heading() })
}

@Composable
fun Abschnitt(titel: String?, fuss: String? = null, inhalt: @Composable ColumnScope.() -> Unit) {
    val p = palette()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (titel != null) BasicText(titel.uppercase(java.util.Locale.getDefault()), style = style(13f, 400, p.secondary),
            modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 7.dp).semantics { heading() })
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.cell), content = inhalt)
        if (fuss != null) BasicText(fuss, style = style(13f, 400, p.secondary), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
    }
}

enum class Zeichen { HAKEN, STRICH }

/** A row: title, value grey on the right, or a check / dash; [farbe] for actions (blue, red for destructive ones). */
@Composable
fun Zeile(titel: String, wert: String? = null, zeichen: Zeichen? = null, farbe: Color? = null, trenner: Boolean = true,
          aktiv: Boolean = true, onClick: (() -> Unit)? = null) {
    val p = palette()
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        // Michelle 18.11.: a blocked row says so to accessibility services (disabled), not only by its grey
        .then(if (onClick != null) Modifier.clickable(enabled = aktiv, role = Role.Button, onClick = onClick) else Modifier)
        .padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(titel, style = style(17f, 400, if (!aktiv) p.tertiary else farbe ?: p.label), modifier = Modifier.weight(1f))
                if (wert != null) BasicText(wert, style = style(17f, 400, p.secondary, tabular = true), modifier = Modifier.padding(start = 8.dp))
                when (zeichen) {
                    Zeichen.HAKEN -> Haken(p.green, 18.dp)
                    Zeichen.STRICH -> BasicText("–", style = style(17f, 400, p.tertiary))
                    null -> Unit
                }
            }
            if (trenner) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(0.5.dp).background(p.separator))
        }
    }
}

@Composable
fun Haken(farbe: Color, groesse: Dp) = Canvas(Modifier.size(groesse)) {
    val w = size.width
    val s = w * 0.12f
    drawLine(farbe, Offset(w * 0.15f, w * 0.52f), Offset(w * 0.40f, w * 0.76f), s, StrokeCap.Round)
    drawLine(farbe, Offset(w * 0.40f, w * 0.76f), Offset(w * 0.86f, w * 0.24f), s, StrokeCap.Round)
}

@Composable
fun GefuellterKnopf(text: String, aktiv: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = palette()
    Box(modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(14.dp)).background(if (aktiv) p.blue else p.fill)
        .clickable(enabled = aktiv, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        BasicText(text, style = style(17f, 600, if (aktiv) Color.White else p.tertiary))
    }
}

/** A progress bar like iOS (4 dp, blue on fill). [wert] < 0: the drive does not say how far – a moving piece instead of a
 *  standing bar (Olaf 25.10.: waiting never as a still picture). */
@Composable
fun Fortschritt(wert: Float, modifier: Modifier = Modifier) {
    val p = palette()
    val lauf by rememberInfiniteTransition(label = "lauf").animateFloat(0f, 1f,
        infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), label = "lauf")
    Canvas(modifier.fillMaxWidth().height(4.dp)) {
        val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
        drawRoundRect(p.fill, cornerRadius = r)
        if (wert >= 0f) {
            drawRoundRect(p.blue, size = size.copy(width = size.width * wert.coerceIn(0f, 1f)), cornerRadius = r)
        } else {
            val b = size.width * 0.3f
            val x = -b + (size.width + b) * lauf
            drawRoundRect(p.blue, topLeft = Offset(x.coerceAtLeast(0f), 0f),
                size = size.copy(width = (minOf(x + b, size.width) - x.coerceAtLeast(0f)).coerceAtLeast(0f)), cornerRadius = r)
        }
    }
}

@Composable
fun Abstand(h: Dp) = Spacer(Modifier.height(h).width(1.dp))

/** The navigation bar of a pushed page (LI-GESTALTUNG „Zurück-Knopf“): a drawn back arrow 24 dp and the previous page's
 *  title, both blue, at least 44 dp; the page's title small in the middle. */
@Composable
fun NavLeiste(zurueck: String, titel: String, onZurueck: () -> Unit, rechts: String? = null, rechtsAktiv: Boolean = true, onRechts: () -> Unit = {}) {
    val p = palette()
    Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
        BasicText(titel, style = style(17f, 600, p.label), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 110.dp).semantics { heading() })
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onZurueck).heightIn(min = 44.dp).padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(24.dp)) {
                    val w = size.width
                    drawLine(p.blue, Offset(w * 0.62f, w * 0.18f), Offset(w * 0.30f, w * 0.5f), w * 0.11f, StrokeCap.Round)
                    drawLine(p.blue, Offset(w * 0.30f, w * 0.5f), Offset(w * 0.62f, w * 0.82f), w * 0.11f, StrokeCap.Round)
                }
                BasicText(zurueck, style = style(17f, 400, p.blue), maxLines = 1)
            }
            Spacer(Modifier.weight(1f))
            if (rechts != null) BasicText(rechts, style = style(17f, 600, if (rechtsAktiv) p.blue else p.tertiary),
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = rechtsAktiv, role = Role.Button, onClick = onRechts)
                    .padding(horizontal = 8.dp, vertical = 10.dp))
        }
    }
}

/** A switch like the iPhone's (LI-GESTALTUNG „Schalter“): track 51 × 31 dp, green when on, knob 27 dp white. The whole row
 *  is the switch. */
@Composable
fun SchalterZeile(titel: String, an: Boolean, trenner: Boolean = true, aktiv: Boolean = true, onWechsel: (Boolean) -> Unit) {
    val p = palette()
    val x by androidx.compose.animation.core.animateDpAsState(if (an) 22.dp else 2.dp, label = "knopf")
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .then(if (aktiv) Modifier.clickable(role = Role.Switch) { onWechsel(!an) } else Modifier)
        .semantics { stateDescription = if (an) "Ein" else "Aus" }
        .padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(titel, style = style(17f, 400, if (aktiv) p.label else p.tertiary), modifier = Modifier.weight(1f))
                Box(Modifier.size(51.dp, 31.dp).clip(RoundedCornerShape(50)).background(if (an) p.green else p.fill)) {
                    Box(Modifier.padding(start = x, top = 2.dp).size(27.dp).shadow(2.dp, CircleShape).background(Color.White, CircleShape))
                }
            }
            if (trenner) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(0.5.dp).background(p.separator))
        }
    }
}
