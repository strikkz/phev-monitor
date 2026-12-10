package lt.strikkz.phevmonitor.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Accent = Color(0xFF3DDC97)
val Warn = Color(0xFFFFB547)
val Bad = Color(0xFFFF5C5C)
val Cool = Color(0xFF5CA8FF)
val Muted = Color(0xFF8A94A6)

private val scheme = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF00251A),
    secondary = Cool,
    background = Color(0xFF0E1116),
    onBackground = Color(0xFFE6E9EF),
    surface = Color(0xFF0E1116),
    onSurface = Color(0xFFE6E9EF),
    surfaceVariant = Color(0xFF1A1F27),
    onSurfaceVariant = Color(0xFFB7C0CE),
    surfaceContainer = Color(0xFF151A21),
    error = Bad,
)

@Composable
fun PhevTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
