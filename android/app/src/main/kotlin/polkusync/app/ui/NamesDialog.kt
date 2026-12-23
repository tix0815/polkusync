package polkusync.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import polkusync.app.App
import polkusync.core.StageNames
import polkusync.core.tr

/** Namen der Aufzeichnung [id], wie sie überall gezeigt werden; folgt Änderungen. */
@Composable
fun rememberNames(id: String): StageNames {
    val all by App.instance.names.names.collectAsState()
    return all[id] ?: StageNames.NONE
}

/**
 * Name einer Etappe und die Orte an Start und Ziel bearbeiten.
 * [startPoint] und [endPoint] (Breite, Länge) braucht nur das erneute Nachschlagen.
 */
@Composable
fun NamesDialog(
    id: String,
    sport: String,
    startPoint: Pair<Double, Double>?,
    endPoint: Pair<Double, Double>?,
    onDismiss: () -> Unit,
) {
    val store = App.instance.names
    val lookupOn by App.instance.settings.placeLookup.collectAsState()
    val current = rememberNames(id)
    var custom by rememberSaveable(id) { mutableStateOf(current.custom ?: "") }
    var start by rememberSaveable(id) { mutableStateOf(current.start ?: "") }
    var end by rememberSaveable(id) { mutableStateOf(current.end ?: "") }
    var startTouched by rememberSaveable(id) { mutableStateOf(false) }
    var endTouched by rememberSaveable(id) { mutableStateOf(false) }
    // Trifft ein nachgeschlagener Ort ein, während der Dialog offen ist, füllt er das noch unberührte Feld.
    LaunchedEffect(current.start) { if (!startTouched) start = current.start ?: "" }
    LaunchedEffect(current.end) { if (!endTouched) end = current.end ?: "" }

    val automatic = StageNames(null, start.trim().ifEmpty { null }, end.trim().ifEmpty { null }).title(sport)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Name und Orte", "Name and places")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = custom, onValueChange = { custom = it.take(80) }, singleLine = true,
                    label = { Text(tr("Name der Etappe", "Stage name")) }, placeholder = { Text(automatic) },
                    supportingText = { Text(tr("Leer: „$automatic“", "Empty: “$automatic”")) }, modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = start, onValueChange = { start = it.take(60); startTouched = true }, singleLine = true,
                    label = { Text("Start") }, modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = end, onValueChange = { end = it.take(60); endTouched = true }, singleLine = true,
                    label = { Text(tr("Ziel", "Finish")) }, modifier = Modifier.fillMaxWidth(),
                )
                if (startPoint != null) {
                    Spacer(Modifier.height(4.dp))
                    if (lookupOn) {
                        TextButton(onClick = {
                            startTouched = false
                            endTouched = false
                            store.lookUpAgain(id, startPoint, endPoint)
                        }) { Text(tr("Orte neu nachschlagen", "Look up places again")) }
                    }
                    Text(
                        if (lookupOn) tr("Nachgeschlagene Ortsnamen: © OpenStreetMap-Mitwirkende.", "Looked-up place names: © OpenStreetMap contributors.")
                        else tr("Das Nachschlagen von Ortsnamen ist in den Einstellungen ausgeschaltet.", "Looking up place names is switched off in the settings."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                store.edit(id, custom, start, end)
                onDismiss()
            }) { Text(tr("Speichern", "Save")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen", "Cancel")) } },
    )
}
