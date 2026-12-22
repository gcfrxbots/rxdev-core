package com.keepebble.companion.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Palette derived directly from the RX logo (#262626 charcoal + #A52929/#892223 crimson red)
val RxBgDark = Color(0xFF1A1A1A)
val RxCharcoal = Color(0xFF262626)
val RxCharcoalElevated = Color(0xFF313131)
val RxBorder = Color(0xFF3E3E3E)

val RxRed = Color(0xFFA52929)
val RxRedDeep = Color(0xFF892223)
val RxRedBright = Color(0xFFD64545)
val RxRedContainer = Color(0xFF3D191A)

val RxTextPrimary = Color(0xFFF2F2F2)
val RxTextSecondary = Color(0xFFA6A6A6)

val RxActiveGreen = Color(0xFF4ADE80)
val RxActiveGreenBg = Color(0xFF1A3324)
val RxAmber = Color(0xFFF5C542)
val RxAmberBg = Color(0xFF362D14)
val RxErrorRed = Color(0xFFF87171)

private val RxDarkColorScheme = darkColorScheme(
    primary = RxRedBright,
    onPrimary = Color.White,
    primaryContainer = RxRedContainer,
    onPrimaryContainer = Color(0xFFFFDAD8),
    secondary = RxRed,
    onSecondary = Color.White,
    secondaryContainer = RxRedDeep,
    onSecondaryContainer = Color.White,
    background = RxBgDark,
    onBackground = RxTextPrimary,
    surface = RxCharcoal,
    onSurface = RxTextPrimary,
    surfaceVariant = RxCharcoalElevated,
    onSurfaceVariant = RxTextSecondary,
    outline = RxBorder,
    error = RxErrorRed,
    onError = Color.Black,
)

@Composable
fun RxDevTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RxDarkColorScheme,
        content = content,
    )
}
