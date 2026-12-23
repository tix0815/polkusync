package polkusync.app.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import polkusync.app.App
import polkusync.app.MapFeature
import polkusync.app.MapLook
import polkusync.app.MapOverlay
import polkusync.app.MapStyle
import polkusync.core.tr
import kotlin.math.roundToInt

/* Was alle Kartenansichten gemeinsam haben: die Schaltflächen, der Urhebervermerk und das Blatt mit den Ebenen. */

@Composable
fun MapButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = 3.dp, modifier = Modifier.size(42.dp),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, description, Modifier.size(22.dp)) }
    }
}

/** Der Urhebervermerk aller sichtbaren Ebenen. Links bleibt Platz für den Maßstab. */
@Composable
fun MapAttribution(look: MapLook, modifier: Modifier = Modifier) {
    val text = look.attribution
    if (text.isEmpty()) return
    Text(
        text, fontSize = 9.sp, lineHeight = 11.sp, color = Color(0xFF191919), textAlign = TextAlign.End,
        modifier = modifier.padding(start = 150.dp).background(Color(0xCCFFFFFF)).padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

/**
 * Das Blatt hinter dem Ebenen-Symbol: Grundkarte, Überlagerungen, Detailgrad und was die App selbst
 * einzeichnet. Die Karte darüber bleibt sichtbar und folgt jeder Änderung sofort. Die Einstellungen
 * gelten für alle Kartenansichten.
 */
@Composable
fun MapLayersSheet(
    camera: MapCamera,
    /** Was diese Ansicht selbst einzeichnen kann. */
    features: List<MapFeature>,
    onDismiss: () -> Unit,
    /** Weitere Abschnitte, die nur diese Ansicht hat. */
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    val settings = App.instance.settings
    val look by settings.mapLook.collectAsState()
    val density = LocalDensity.current.density
    val online = look.style.url != null

    // Das Blatt nimmt nur knapp die untere Hälfte ein und rollt in sich: So bleibt die Karte darüber
    // zu sehen, auch während man weiter unten am Detailgrad schiebt.
    val room = LocalConfiguration.current.screenHeightDp.dp * 0.4f
    ModalBottomSheet(
        onDismissRequest = onDismiss, scrimColor = Color.Transparent,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = room).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text(tr("Kartenebenen", "Map layers"), style = MaterialTheme.typography.titleLarge)

            LayerLabel(tr("Grundkarte", "Base map"))
            for (option in MapStyle.entries) {
                Row(
                    Modifier.fillMaxWidth()
                        .selectable(selected = look.style == option, role = Role.RadioButton, onClick = { settings.setMapStyle(option) })
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = look.style == option, onClick = null)
                    LayerText(option.label, option.operator.takeIf { it.isNotEmpty() }?.let { tr("Kacheln von $it", "Tiles from $it") }, Modifier.padding(start = 14.dp))
                }
            }

            LayerLabel(tr("Überlagerungen", "Overlays"))
            for (overlay in MapOverlay.entries) {
                LayerSwitch(
                    overlay.label, tr("Kacheln von ${overlay.operator}", "Tiles from ${overlay.operator}"),
                    checked = overlay in look.overlays, enabled = online,
                ) { settings.setMapOverlay(overlay, it) }
            }
            if (!online) LayerHint(tr("Ohne Karte bleibt die App ohne Netz, also auch ohne Überlagerungen.", "Without a map the app stays offline, so there are no overlays either."))

            LayerLabel(tr("Detailgrad", "Level of detail"))
            val sliderName = tr("Detailgrad der Karte", "Map level of detail")
            val edge = with(LocalDensity.current) { 20.dp.toPx() }
            // Wert, Zwischenstufen, Bereich: jede Stufe ist genau eine Kachelstufe.
            val slider = rememberSliderState(
                look.detail.toFloat(), MapLook.MAX_DETAIL - MapLook.MIN_DETAIL - 1,
                MapLook.MIN_DETAIL.toFloat()..MapLook.MAX_DETAIL.toFloat(),
            )
            Slider(
                state = slider,
                onValueChange = {
                    slider.value = it
                    settings.setMapDetail(it.roundToInt())
                },
                enabled = online,
                // An den Anschlägen liegt der Griff im Randstreifen der Zurück-Geste; ohne die Ausnahme schlösse Ziehen das Blatt.
                // Sie reicht bis an den Bildschirmrand, weil der Finger selten genau die Mitte des Griffs trifft.
                modifier = Modifier
                    .systemGestureExclusion { Rect(-edge, 0f, it.size.width + edge, it.size.height.toFloat()) }
                    .semantics { contentDescription = sliderName },
            )
            Row(Modifier.fillMaxWidth()) {
                LayerHint(tr("gröber, größere Schrift", "coarser, larger labels"))
                Spacer(Modifier.weight(1f))
                LayerHint(tr("feiner, mehr Einzelheiten", "finer, more detail"))
            }
            Spacer(Modifier.height(6.dp))
            val level = tileLevel(camera.zoom, density, look.detail, look.style.maxZoom)
            val usual = tileLevel(camera.zoom, density, 0, look.style.maxZoom)
            LayerHint(
                when {
                    !online -> tr("Ohne Karte gibt es nichts einzustellen.", "Without a map there is nothing to adjust.")
                    look.detail == 0 -> tr("Kartenstufe $level für diesen Ausschnitt (Standard).", "Tile level $level for this view (default).")
                    level == usual -> tr("Kartenstufe $level: Weiter reicht diese Karte bei diesem Ausschnitt nicht.", "Tile level $level: this map goes no further for this view.")
                    look.detail > 0 -> tr(
                        "Kartenstufe $level statt $usual: mehr Einzelheiten, kleinere Schrift, etwa viermal so viele Kacheln.",
                        "Tile level $level instead of $usual: more detail, smaller labels, about four times as many tiles.",
                    )
                    else -> tr(
                        "Kartenstufe $level statt $usual: weniger Einzelheiten, größere Schrift, weniger Kacheln.",
                        "Tile level $level instead of $usual: less detail, larger labels, fewer tiles.",
                    )
                }
            )

            LayerLabel(tr("Auf der Karte", "On the map"))
            for (feature in features) {
                LayerSwitch(feature.label, null, checked = look.shows(feature)) { settings.setMapFeature(feature, it) }
            }

            extra()
        }
    }
}

@Composable
fun LayerLabel(text: String) {
    Text(
        text, Modifier.padding(top = 20.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun LayerHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun LayerText(title: String, detail: String?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (detail != null) LayerHint(detail)
    }
}

@Composable
private fun LayerSwitch(title: String, detail: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LayerText(title, detail, Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
