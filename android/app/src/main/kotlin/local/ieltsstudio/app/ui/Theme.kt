package local.ieltsstudio.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

/** Orange is the Mac app's vocabulary tint; green and red mark right and wrong answers there too. */
private val Light = lightColorScheme(
    primary = Color(0xFFD9630B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE2CC),
    onPrimaryContainer = Color(0xFF4A1F00),
    secondary = Color(0xFF5C4DDB),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6E1FF),
    onSecondaryContainer = Color(0xFF1C1366),
    tertiary = Color(0xFF2199CC),
    background = Color(0xFFFFFBF7),
    surface = Color(0xFFFFFBF7),
    surfaceContainerLow = Color(0xFFFFF4EB),
    surfaceContainer = Color(0xFFFCEEE2),
    surfaceContainerHigh = Color(0xFFF7E7DA),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFFFB27A),
    onPrimary = Color(0xFF4A1F00),
    primaryContainer = Color(0xFF6B3200),
    onPrimaryContainer = Color(0xFFFFE2CC),
    secondary = Color(0xFFC7BFFF),
    onSecondary = Color(0xFF2A1F8A),
    secondaryContainer = Color(0xFF3F33B0),
    onSecondaryContainer = Color(0xFFE6E1FF),
    tertiary = Color(0xFF7FD0F5),
    background = Color(0xFF17130F),
    surface = Color(0xFF17130F),
    surfaceContainerLow = Color(0xFF201A15),
    surfaceContainer = Color(0xFF261F19),
    surfaceContainerHigh = Color(0xFF30281F),
)

object Palette {
    val correct: Color @Composable @ReadOnlyComposable get() = if (isSystemInDarkTheme()) Color(0xFF6FD49A) else Color(0xFF1F8A4C)
    val wrong: Color @Composable @ReadOnlyComposable get() = if (isSystemInDarkTheme()) Color(0xFFFF8A80) else Color(0xFFC62828)
    val hard: Color @Composable @ReadOnlyComposable get() = if (isSystemInDarkTheme()) Color(0xFFFFD27A) else Color(0xFFB26A00)
}

/** Headwords and sentences use a serif face, as on the Mac. */
val Serif = FontFamily.Serif

@Composable
fun IeltsTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
