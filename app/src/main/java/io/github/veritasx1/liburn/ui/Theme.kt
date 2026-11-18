package io.github.veritasx1.liburn.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.veritasx1.liburn.R

/** Colours and type of the Li apps (~/Team/LI-GESTALTUNG.md, copy of LiMail Android ui/Theme.kt): Apple's system colours,
 *  light and dark, and Inter. Change the values there, then in every app. */
class Palette(val dark: Boolean) {
    val grouped = if (dark) Color(0xFF000000) else Color(0xFFF2F2F7)
    val cell = if (dark) Color(0xFF1C1C1E) else Color(0xFFFFFFFF)
    val label = if (dark) Color.White else Color.Black
    val secondary = if (dark) Color(0x99EBEBF5) else Color(0x993C3C43)
    val tertiary = if (dark) Color(0x4DEBEBF5) else Color(0x4D3C3C43)
    val separator = if (dark) Color(0xFF38383A) else Color(0xFFC6C6C8)
    val fill = if (dark) Color(0x3D767680) else Color(0x1F767680)
    val material = if (dark) Color(0xFF252527) else Color(0xFFEDEDF0)
    val blue = if (dark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    val red = if (dark) Color(0xFFFF453A) else Color(0xFFFF3B30)
    val orange = if (dark) Color(0xFFFF9F0A) else Color(0xFFFF9500)
    val green = if (dark) Color(0xFF30D158) else Color(0xFF34C759)
}

val LocalPalette = staticCompositionLocalOf { Palette(false) }

@Composable
fun palette() = LocalPalette.current

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val Inter = FontFamily(
    listOf(300, 400, 500, 600, 700, 800).map { weight ->
        Font(R.font.inter, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
    }
)

fun style(size: Float, weight: Int = 400, color: Color = Color.Unspecified, tabular: Boolean = false) =
    TextStyle(fontFamily = Inter, fontSize = size.sp, fontWeight = FontWeight(weight), color = color,
        fontFeatureSettings = if (tabular) "tnum" else null, letterSpacing = if (size >= 28) (-0.6).sp else 0.sp)
