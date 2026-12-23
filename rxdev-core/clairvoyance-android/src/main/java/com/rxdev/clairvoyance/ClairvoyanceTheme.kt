package com.rxdev.clairvoyance

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Official RxDev Palette
val CvSage = Color(0xFF76877D)
val CvParchment = Color(0xFFFCF6ED)
val CvParchmentLight = Color(0xFFFFFBF5)
val CvParchmentDeep = Color(0xFFF3E7D4)
val CvCrimson = Color(0xFF713232)
val CvCrimsonLight = Color(0xFF8C4444)
val CvObsidian = Color(0xFF0C0910)
val CvMutedInk = Color(0xFF4F4848)

private val ClairvoyanceColorScheme = lightColorScheme(
    primary = CvCrimson,
    onPrimary = CvParchmentLight,
    primaryContainer = Color(0xFFE8D0C8),
    onPrimaryContainer = CvCrimson,
    secondary = CvSage,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE4DF),
    onSecondaryContainer = CvObsidian,
    background = CvParchment,
    onBackground = CvObsidian,
    surface = CvParchmentLight,
    onSurface = CvObsidian,
    surfaceVariant = CvParchmentDeep,
    onSurfaceVariant = CvMutedInk,
    outline = CvObsidian.copy(alpha = 0.25f),
    error = CvCrimson,
    onError = Color.White,
)

@Composable
fun ClairvoyanceTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ClairvoyanceColorScheme,
        content = content,
    )
}
