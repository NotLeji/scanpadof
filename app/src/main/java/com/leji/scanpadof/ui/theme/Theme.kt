package com.leji.scanpadof.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val OfficeLightColors = lightColorScheme(
    primary = Color(0xFF1B5EBE),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE8FA),
    onPrimaryContainer = Color(0xFF0D346E),
    secondary = Color(0xFF4A5568),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEEF2F7),
    onSecondaryContainer = Color(0xFF141820),
    background = Color(0xFFF8F9FB),
    onBackground = Color(0xFF141820),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF141820),
    surfaceVariant = Color(0xFFEEF2F7),
    onSurfaceVariant = Color(0xFF4A5568),
    outline = Color(0xFFDDE2EA),
    error = Color(0xFF9B1C1C),
    errorContainer = Color(0xFFFDE8E8),
    onErrorContainer = Color(0xFF9B1C1C),
)

private val OfficeDarkColors = darkColorScheme(
    primary = Color(0xFF8BB8FF),
    onPrimary = Color(0xFF0A2E66),
    primaryContainer = Color(0xFF17458F),
    onPrimaryContainer = Color(0xFFDCE8FA),
    secondary = Color(0xFFB6C2D4),
    onSecondary = Color(0xFF1D2430),
    secondaryContainer = Color(0xFF252D3B),
    onSecondaryContainer = Color(0xFFE5EAF2),
    background = Color(0xFF11151C),
    onBackground = Color(0xFFEFF3F8),
    surface = Color(0xFF181D26),
    onSurface = Color(0xFFEFF3F8),
    surfaceVariant = Color(0xFF232A36),
    onSurfaceVariant = Color(0xFFB6C2D4),
    outline = Color(0xFF333C4D),
    error = Color(0xFFF8B4B4),
    errorContainer = Color(0xFF5C1919),
    onErrorContainer = Color(0xFFFDE8E8),
)

private val ScanPadofShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ScanPadofTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> OfficeDarkColors
        else -> OfficeLightColors
    }

    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = ScanPadofShapes,
        content = content,
    )
}
