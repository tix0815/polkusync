package polkusync.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import polkusync.core.HealthMetric
import polkusync.core.Metric
import polkusync.core.SportGroup

private val Light = lightColorScheme(
    primary = Color(0xFF0B6B5B), onPrimary = Color.White,
    primaryContainer = Color(0xFFA6F2DE), onPrimaryContainer = Color(0xFF00201A),
    secondary = Color(0xFF4A635C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCE8DF), onSecondaryContainer = Color(0xFF06201A),
    tertiary = Color(0xFF426277), onTertiary = Color.White,
    background = Color(0xFFF4F7F5), onBackground = Color(0xFF171D1B),
    surface = Color(0xFFF4F7F5), onSurface = Color(0xFF171D1B),
    surfaceVariant = Color(0xFFDBE5E0), onSurfaceVariant = Color(0xFF3F4945),
    outline = Color(0xFF6F7975), outlineVariant = Color(0xFFC6CFCA),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEBEFEC), surfaceContainerHigh = Color(0xFFE5E9E6),
    surfaceContainerHighest = Color(0xFFDFE4E0),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF5FDBC0), onPrimary = Color(0xFF00382E),
    primaryContainer = Color(0xFF005144), onPrimaryContainer = Color(0xFFA6F2DE),
    secondary = Color(0xFFB1CCC3), onSecondary = Color(0xFF1C352F),
    secondaryContainer = Color(0xFF334B45), onSecondaryContainer = Color(0xFFCCE8DF),
    tertiary = Color(0xFFA9CBE3), onTertiary = Color(0xFF0F3447),
    background = Color(0xFF0B0F0E), onBackground = Color(0xFFDEE4E0),
    surface = Color(0xFF0B0F0E), onSurface = Color(0xFFDEE4E0),
    surfaceVariant = Color(0xFF3F4945), onSurfaceVariant = Color(0xFFBFC9C4),
    outline = Color(0xFF89938F), outlineVariant = Color(0xFF343C39),
    surfaceContainerLowest = Color(0xFF070A09), surfaceContainerLow = Color(0xFF191919),
    surfaceContainer = Color(0xFF1B211F), surfaceContainerHigh = Color(0xFF252B29),
    surfaceContainerHighest = Color(0xFF303634),
)

/**
 * Farben für Diagramme und Karte. Die acht Reihenfarben stehen in fester
 * Reihenfolge und sind für hellen und dunklen Grund getrennt gewählt; jede
 * Messgröße und jede Sportgruppe behält ihre Farbe.
 */
@Immutable
class Viz(
    val dark: Boolean,
    val surface: Color,
    val grid: Color,
    val axis: Color,
    val text: Color,
    val textSecondary: Color,
    private val series: List<Color>,
    /** eine Farbe, hell nach dunkel: für Größen auf der Spur */
    val ramp: List<Color>,
) {
    fun color(metric: Metric): Color = when (metric) {
        Metric.SPEED -> series[0]
        Metric.TEMPERATURE -> series[1]
        Metric.VERTICAL_SPEED -> series[2]
        Metric.POWER -> series[3]
        Metric.GPS_ALTITUDE -> series[4]
        Metric.ALTITUDE -> series[5]
        Metric.CADENCE -> series[6]
        Metric.HEART_RATE -> series[7]
        else -> textSecondary // technische Größen: neutral
    }

    /** Gesundheitswerte: Puls in derselben Farbe wie im Workout, die übrigen in fester Zuordnung. */
    fun color(metric: HealthMetric): Color = when (metric) {
        HealthMetric.STEPS -> series[0]
        HealthMetric.ENERGY -> series[1]
        HealthMetric.RESOURCES -> series[2]
        HealthMetric.RESTING_HR, HealthMetric.HR_AVG, HealthMetric.SLEEP_HR -> series[7]
        HealthMetric.SLEEP -> series[6]
        HealthMetric.DEEP_SLEEP -> series[5]
        HealthMetric.SLEEP_QUALITY -> series[3]
    }

    /** Farbe für die n-te von mehreren gleichartigen Reihen, in fester Reihenfolge. */
    fun category(index: Int): Color = series[index % series.size]

    fun color(group: SportGroup): Color = when (group) {
        SportGroup.BIKE -> series[0]
        SportGroup.RUN -> series[1]
        SportGroup.SWIM -> series[2]
        SportGroup.GYM -> series[3]
        SportGroup.WATER -> series[4]
        SportGroup.HIKE -> series[5]
        SportGroup.WINTER -> series[6]
        SportGroup.OTHER -> textSecondary
    }
}

private val RAMP = listOf(0xFFB6D5F8, 0xFF84B9F3, 0xFF519CED, 0xFF257DE0, 0xFF1B64BE, 0xFF0F4A96, 0xFF0E3D7E).map { Color(it) }

private val VizLight = Viz(
    dark = false,
    surface = Color(0xFFFFFFFF), grid = Color(0xFFE7E7E7), axis = Color(0xFFC2C2C2),
    text = Color(0xFF191919), textSecondary = Color(0xFF666666),
    series = listOf(0xFF257DE0, 0xFFF47230, 0xFF00B894, 0xFFF2A600, 0xFFEE7FAC, 0xFF008A17, 0xFF6A4CE2, 0xFFEC4647).map { Color(it) },
    ramp = RAMP,
)

private val VizDark = Viz(
    dark = true,
    surface = Color(0xFF191919), grid = Color(0xFF303030), axis = Color(0xFF474747),
    text = Color(0xFFEFEFEF), textSecondary = Color(0xFF9C9C9C),
    series = listOf(0xFF338CED, 0xFFE76624, 0xFF00A888, 0xFFD28E05, 0xFFE24D8B, 0xFF0AAC23, 0xFF9887EF, 0xFFEB6263).map { Color(it) },
    ramp = RAMP,
)

val LocalViz = staticCompositionLocalOf { VizLight }

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalViz provides if (dark) VizDark else VizLight) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
    }
}
