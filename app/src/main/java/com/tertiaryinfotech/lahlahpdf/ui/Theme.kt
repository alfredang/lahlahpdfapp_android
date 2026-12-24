package com.tertiaryinfotech.lahlahpdf.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** The LahLah family look: warm paper, dark ink and one ember accent. Light only. */
object Brand {
    val sand = Color(0xFFF3F1EB)
    val panel = Color(0xFFFCFBF8)
    val ink = Color(0xFF1C1B19)
    val muted = Color(0xFF6B6961)
    val hairline = Color(0x14000000)
    val ember = Color(0xFFE8743B)
    val emberInk = Color(0xFFB4521F)
    val emberSoft = Color(0x1FE8743B)
    val stage = Color(0xFFE9E6DD)
}

@Composable
fun LahLahTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = lightColorScheme(
        primary = Brand.emberInk, onPrimary = Color.White, primaryContainer = Color(0xFFFBE3D7), onPrimaryContainer = Brand.ink,
        secondary = Brand.emberInk, secondaryContainer = Color(0xFFFBE3D7), onSecondaryContainer = Brand.emberInk,
        background = Brand.sand, onBackground = Brand.ink, surface = Brand.panel, onSurface = Brand.ink,
        surfaceVariant = Color(0xFFEFECE4), onSurfaceVariant = Brand.muted, surfaceTint = Color.White,
        surfaceContainer = Brand.panel, surfaceContainerHigh = Color.White, surfaceContainerHighest = Color.White,
        surfaceContainerLow = Brand.panel, surfaceContainerLowest = Color.White, outline = Color(0xFFB9B5A9), outlineVariant = Color(0xFFDEDACF),
    ),
    content = content,
)

@Composable
fun InkButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) = Button(
    onClick, modifier, enabled, RoundedCornerShape(12.dp), ButtonDefaults.buttonColors(containerColor = Brand.ink, contentColor = Color.White),
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), content = content,
)

@Composable
fun CardButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) = OutlinedButton(
    onClick, modifier, enabled, RoundedCornerShape(12.dp), ButtonDefaults.outlinedButtonColors(containerColor = Color.White, contentColor = Brand.ink),
    border = BorderStroke(1.dp, Color(0xFFDEDACF)), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), content = content,
)
