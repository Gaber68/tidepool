package tidepool.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.hazeGlass

// Change the look of the app here.
/** A color theme. [panel] is for pop-ups and covers without a picture, [accent] for buttons. */
data class Look(val id: String, val name: String, val background: Color, val panel: Color, val accent: Color, val ripple: Color)

// The same themes as in the PC panel's app.js.
val themes = listOf(
    Look("ink", "Ink", Color(0xFF000000), Color(0xFF1A1A1A), Color(0xFFFFFFFF), Color(0xFFFFFFFF)),
    Look("abyss", "Abyss", Color(0xFF030A16), Color(0xFF0F1C30), Color(0xFF8EC5FF), Color(0xFF4F9DFF)),
    Look("lagoon", "Lagoon", Color(0xFF020D0E), Color(0xFF0C2224), Color(0xFF8DEBE3), Color(0xFF2CC9BD)),
    Look("kelp", "Kelp", Color(0xFF030D07), Color(0xFF102116), Color(0xFF9BE8B0), Color(0xFF46C46E)),
    Look("amber", "Amber", Color(0xFF100A00), Color(0xFF271B06), Color(0xFFFFD27A), Color(0xFFFFB020)),
    Look("coral", "Coral", Color(0xFF120504), Color(0xFF2A1210), Color(0xFFFFA38F), Color(0xFFFF6B4F)),
    Look("anemone", "Anemone", Color(0xFF12040C), Color(0xFF2B1020), Color(0xFFFFB0D9), Color(0xFFFF5FAE)),
    Look("urchin", "Urchin", Color(0xFF0A0514), Color(0xFF1D1230), Color(0xFFCDB2FF), Color(0xFF9A66FF)),
)

private val White = Color(0xFFFFFFFF)      // main text
private val Silver = Color(0xFFADADAD)     // small text
private val GlassTint = Color(0x24FFFFFF)  // how milky the glass is
private val SimpleGlass = Color(0x24FFFFFF) // stands in for glass when that is off
private val SimpleEdge = Color(0x59FFFFFF)
val Corner = 26.dp                         // roundness of the glass

@Composable
fun TidepoolTheme(look: Look, content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = look.accent, onPrimary = look.background, background = look.background, onBackground = White,
        surface = look.background, onSurface = White, onSurfaceVariant = Silver,
        surfaceContainer = look.panel, surfaceContainerHigh = look.panel, surfaceContainerHighest = look.panel,
        secondaryContainer = Color(0xFF3A3A3A), outline = Color(0xFF8A8A8A), outlineVariant = Color(0xFF3A3A3A),
        inverseSurface = White, inverseOnSurface = look.background,
    ),
    typography = Typography(
        headlineMedium = TextStyle(fontWeight = FontWeight.Black, fontSize = 38.sp, letterSpacing = (-1.5).sp),
        titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp, letterSpacing = (-0.4).sp),
    ),
    content = content,
)

private val glassStyle = GlassStyle.clear.then {
    shape(RoundedCornerShape(Corner))
    tint(GlassTint)
    fallbackColor(Color(0xE6202020)) // phones too old for the effect
}

/** Liquid glass: blurs and bends whatever [behind] captured. */
fun Modifier.glass(behind: HazeState) = if (Effect.GLASS !in Library.effects) {
    background(SimpleGlass, RoundedCornerShape(Corner)).border(1.dp, SimpleEdge, RoundedCornerShape(Corner))
} else {
    hazeGlass(HazeInput.Sources(behind), glassStyle)
}
