package polkusync.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import polkusync.app.App
import polkusync.app.BuildConfig
import polkusync.app.MapStyle
import polkusync.app.Publisher
import polkusync.app.Settings
import polkusync.app.SyncSnapshot
import polkusync.core.tr

@Composable
fun SettingsScreen(
    sync: SyncSnapshot,
    onBack: () -> Unit,
    onSync: () -> Unit,
    /** Prüfabruf: alles noch einmal lesen und vergleichen. */
    onVerify: () -> Unit,
    /** Nur die GPS-Hilfsdaten erneuern, auch bei aktuellem Stand der Uhr. */
    onGnss: () -> Unit,
    onShowSync: () -> Unit,
    onImport: () -> Unit,
    onBackup: () -> Unit,
) {
    val app = App.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val look by app.settings.mapLook.collectAsState()
    val publish by app.settings.publish.collectAsState()
    val generation by app.tiles.generation.collectAsState()
    var cacheBytes by remember { mutableStateOf<Long?>(null) }
    val placeLookup by app.settings.placeLookup.collectAsState()
    val placeServer by app.settings.placeServer.collectAsState()
    val placeStatus by app.names.status.collectAsState()
    var serverText by remember(placeServer) { mutableStateOf(placeServer) }
    val health by app.settings.health.collectAsState()
    val setClock by app.settings.setClock.collectAsState()
    val gnss by app.settings.gnss.collectAsState()
    val sleep by app.settings.sleep.collectAsState()
    val sleepGoal by app.settings.sleepGoal.collectAsState()
    var sleepGoalText by remember(sleepGoal) { mutableStateOf(hoursText(sleepGoal)) }
    val stepGoal by app.settings.stepGoal.collectAsState()
    var goalText by remember(stepGoal) { mutableStateOf(stepGoal.toString()) }
    LaunchedEffect(generation / 20) { cacheBytes = app.tiles.sizeBytes() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column {
            TopAppBar(
                title = { Text(tr("Einstellungen", "Settings")) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, tr("Zurück", "Back")) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
                Section(tr("Uhr", "Watch")) {
                    Body(
                        when {
                            sync.running -> sync.status
                            sync.error != null -> tr("Letzter Abruf nicht fertig geworden: ${sync.error}", "Last sync not finished: ${sync.error}")
                            sync.result != null -> tr("Letzter Abruf: ${sync.result}", "Last sync: ${sync.result}")
                            else -> tr("Holt alle Workouts, die auf der Uhr liegen und hier noch fehlen. Workouts, Tagesaktivität und Ressourcen werden nur gelesen; was die App auf die Uhr schreibt, steht unten.", "Fetches every workout that is on the watch and still missing here. Workouts, daily activity and resources are only read; what the app writes to the watch is listed below.")
                        },
                    )
                    Spacer(Modifier.height(12.dp))
                    Row {
                        Button(onClick = onSync, enabled = !sync.running) {
                            Icon(AppIcons.Sync, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (sync.running) tr("Abruf läuft …", "Sync running …") else tr("Synchronisieren", "Sync"))
                        }
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = onShowSync) { Text(tr("Protokoll", "Log")) }
                    }
                    Spacer(Modifier.height(8.dp))
                    Small(tr("Der Abruf läuft im Hintergrund weiter, wenn du die App verlässt. Die Uhr hält nur eine Kopplung: solange sie mit der Suunto-App verbunden ist, weist sie diese App ab.", "The sync keeps running in the background when you leave the app. The watch keeps only one pairing: as long as it is connected to the Suunto app, it refuses this app."))
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = onVerify, enabled = !sync.running) { Text(tr("Prüfabruf", "Verify")) }
                    Spacer(Modifier.height(8.dp))
                    Small(tr("Liest alle Workouts noch einmal von der Uhr und vergleicht sie Byte für Byte mit den gespeicherten Rohdaten. Dauert so lange wie ein erster Abruf; gespeichert oder überschrieben wird nichts, die Uhr wird nur gelesen.", "Reads every workout from the watch once more and compares it byte by byte with the stored raw data. Takes as long as a first sync; nothing is saved or overwritten, the watch is only read."))
                }

                Section(tr("Auf die Uhr schreiben", "Writing to the watch")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("Uhrzeit stellen", "Set the time"), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                tr("Stellt bei jedem Abruf Uhrzeit und Zeitzone der Uhr nach dem Handy, wie es die Suunto-App tut. Nötig zum Beispiel nach leerem Akku.", "On every sync, sets the watch's time and time zone from the phone, as the Suunto app does. Needed after an empty battery, for example."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = setClock, onCheckedChange = { app.settings.setSetClock(it) })
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("GPS-Hilfsdaten erneuern", "Renew GPS assistance data"), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                tr("Bringt der Uhr die Bahnvorhersagen der Satelliten, damit sie draußen schneller einen GPS-Fix bekommt (in der Suunto-App „Optimizing GPS performance“). Dafür lädt die App eine Datei von einem Server von Suunto (devices.suunto-operations.com), ohne Konto und ohne Angaben zu dir oder der Uhr, und schreibt sie unverändert auf die Uhr. Bei jedem Abruf, aber nur wenn die Daten der Uhr älter als 3 Tage sind.", "Brings the watch the satellites' predicted orbits so that it gets a GPS fix faster outdoors (“Optimizing GPS performance” in the Suunto app). For this the app downloads a file from a Suunto server (devices.suunto-operations.com), without an account and without any details about you or the watch, and writes it to the watch unchanged. On every sync, but only when the watch's data is more than 3 days old."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = gnss, onCheckedChange = { app.settings.setGnss(it) })
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onGnss, enabled = !sync.running) { Text(tr("Jetzt erneuern", "Renew now")) }
                    Spacer(Modifier.height(8.dp))
                    Small(tr("Lädt die Datei und schreibt sie sofort auf die Uhr, auch wenn deren Daten noch keine 3 Tage alt sind, zum Beispiel vor einer Tour. Die Uhr muss dafür in der Nähe sein; sonst wird dabei nichts gelesen und nichts geschrieben. Gilt unabhängig vom Schalter.", "Downloads the file and writes it to the watch right away, even if the watch's data is less than 3 days old, for example before a trip. The watch has to be nearby; nothing else is read or written. Works regardless of the switch."))
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("Schlaf lesen", "Read sleep"), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                tr("Die Uhr gibt den Schlaf nur über eine Datei heraus, die sie auf Anfrage anlegt. Die App liest diese Datei und löscht sie danach auf der Uhr wieder, wie es die Suunto-App tut. Dauert bei jedem Abruf einige Sekunden länger. Gilt nur, wenn unten „Gesundheitsdaten abrufen“ eingeschaltet ist.", "The watch hands out sleep only through a file it creates on request. The app reads this file and deletes it on the watch afterwards, as the Suunto app does. Makes every sync a few seconds longer. Only applies while “Fetch health data” below is switched on."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = sleep, onCheckedChange = { app.settings.setSleep(it) })
                    }
                    Spacer(Modifier.height(12.dp))
                    Small(tr("Das sind die drei einzigen Schreibzugriffe der App auf die Uhr. Alle senden genau das, was die Suunto-App an einer Suunto 9 Baro sendet. Vorher prüft die App, ob die Uhr dieselben Angaben macht wie die Testuhr, und schreibt sonst nicht. Die Uhrzeit wird nur in Zeitzonen mit Sommerzeit gestellt. Mitgeschnitten ist der Fall während der Normalzeit; in der Sommerzeit schreibt die App denselben Aufbau mit gesetztem Sommerzeit-Feld und prüft danach, ob die Uhr mit demselben Versatz rechnet wie das Handy. In einer Zone ohne Sommerzeit stellt sie nicht und sagt es im Ergebnis des Abrufs.", "These are the app's only three writes to the watch. All of them send exactly what the Suunto app sends to a Suunto 9 Baro. Before writing, the app checks that the watch reports the same things as the test watch, and does not write otherwise. The time is only set in time zones with daylight saving time. The captured case is standard time; during summer time the app writes the same layout with the daylight-saving field set and then checks that the watch uses the same offset as the phone. In a zone without daylight saving time it does not set the time and says so in the sync result."))
                }

                Section(tr("Gesundheit", "Health")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("Gesundheitsdaten abrufen", "Fetch health data"), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                tr("Liest bei jedem Abruf nach den Workouts auch Schritte, aktive Energie und Puls in 10-Minuten-Blöcken und, falls die Uhr sie herausgibt, die Ressourcen. Der erste Abruf reicht 30 Tage zurück und dauert entsprechend länger.", "On every sync, after the workouts, also reads steps, active energy and heart rate in ten-minute blocks and, if the watch hands them out, the resources. The first sync goes back 30 days and takes correspondingly longer."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = health, onCheckedChange = { app.settings.setHealth(it) })
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = goalText, onValueChange = { text -> goalText = text.filter { it.isDigit() }.take(6) }, singleLine = true,
                        label = { Text(tr("Tagesziel Schritte", "Daily step goal")) }, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    TextButton(
                        enabled = goalText.toIntOrNull()?.let { it in 1_000..100_000 && it != stepGoal } == true,
                        onClick = { goalText.toIntOrNull()?.let { app.settings.setStepGoal(it) } },
                    ) { Text(tr("Übernehmen", "Apply")) }
                    OutlinedTextField(
                        value = sleepGoalText, onValueChange = { text -> sleepGoalText = text.filter { it.isDigit() || it == ':' }.take(5) }, singleLine = true,
                        label = { Text(tr("Schlafziel je Nacht (Stunden:Minuten)", "Sleep goal per night (hours:minutes)")) }, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    )
                    TextButton(
                        enabled = minutesOf(sleepGoalText)?.let { it in 240..720 && it != sleepGoal } == true,
                        onClick = { minutesOf(sleepGoalText)?.let { app.settings.setSleepGoal(it) } },
                    ) { Text(tr("Übernehmen", "Apply")) }
                    Small(tr("Tagesaktivität und Ressourcen werden nur gelesen. Für den Puls rund um die Uhr und für Puls und Güte im Schlaf muss an der Uhr „Tages-HF“ eingeschaltet sein. Schrittziel und Schlafziel (4 bis 12 Stunden) gelten nur in dieser App; die Ziele der Uhr liest die App nicht. Das Lesen des Schlafs steht oben unter „Auf die Uhr schreiben“.", "Daily activity and resources are only read. For round-the-clock heart rate and for heart rate and quality during sleep, “Daily HR” must be switched on at the watch. Step goal and sleep goal (4 to 12 hours) apply in this app only; the app does not read the watch's own goals. Reading sleep is found above under “Writing to the watch”."))
                }

                Section("Backup") {
                    val set = app.backups.map { Triple(it.kind, it.config.collectAsState().value, it.status.collectAsState().value) }.filter { it.second != null }
                    if (set.isEmpty()) Body(tr("Nicht eingerichtet. Geht das Handy verloren, sind auch die Daten weg.", "Not set up. If the phone is lost, so is the data."))
                    for ((kind, config, status) in set) Body("${backupTitle(kind)}: ${backupLine(config, status)}")
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = onBackup) { Text(if (set.isEmpty()) tr("Einrichten oder wiederherstellen", "Set up or restore") else tr("Backup öffnen", "Open backup")) }
                }

                Section("Import") {
                    Body(tr("Workouts, die nicht mehr auf der Uhr sind, kommen als FIT-Dateien herein: einzeln, mehrere auf einmal oder als ZIP-Archiv. Was schon vorhanden ist, wird erkannt und nicht doppelt angelegt.", "Workouts that are no longer on the watch come in as FIT files: one at a time, several at once or as a ZIP archive. What is already here is recognised and not added twice."))
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = onImport) {
                        Icon(AppIcons.Download, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(tr("Dateien auswählen", "Choose files"))
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(tr("Von der Suunto-App umziehen", "Moving from the Suunto app"), style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    Body(tr("Die ganze Historie kommt über den Daten-Export deines Suunto-Kontos. Fordere ihn in der Suunto-App in den Kontoeinstellungen an; Suunto schickt dir per E-Mail einen Link zu einem ZIP-Archiv, das kann einige Tage dauern. Wähle das Archiv dann hier aus, so wie es ist.", "The whole history comes through the data export of your Suunto account. Request it in the Suunto app in the account settings; Suunto sends you a link to a ZIP archive by e-mail, which can take a few days. Then choose the archive here, just as it is."))
                    Spacer(Modifier.height(8.dp))
                    Small(tr("Übernommen werden alle Workouts mit Track, dazu Fotos, Tagesaktivität, Ressourcen und Schlaf. Was schon da ist, wird nicht verdoppelt, und Daten von der Uhr gehen vor; am Ende steht, was im Archiv lag und was davon neu war. Welches Foto zu welchem Workout gehört, steht nicht im Archiv: ${App.name} ordnet sie nach der Zeit zu und fragt, wo das nicht eindeutig ist. Routen werden gespeichert, aber noch nicht gezeigt. Für den Import geht die App nicht ins Netz, und sie braucht kein Suunto-Konto.", "All workouts with their track are taken over, plus photos, daily activity, resources and sleep. What is already here is not doubled, and data from the watch takes precedence; at the end you see what the archive held and how much of it was new. The archive does not say which photo belongs to which workout: ${App.name} assigns them by time and asks where that is not clear. Routes are stored but not shown yet. The app does not go online for the import, and it needs no Suunto account."))
                    Spacer(Modifier.height(8.dp))
                    Small(tr("Android lässt keine App an die Daten einer anderen; deshalb der Weg über Dateien. Bietet eine App eine FIT-Datei oder ein ZIP über „Teilen“ oder „Öffnen mit“ an, kannst du ${App.name} direkt als Ziel wählen.", "Android lets no app read another app's data; hence the way through files. If an app offers a FIT file or a ZIP through “Share” or “Open with”, you can pick ${App.name} directly as the target."))
                }

                Section(tr("Karte", "Map")) {
                    for (option in MapStyle.entries) {
                        Row(
                            Modifier.fillMaxWidth().clickable { app.settings.setMapStyle(option) }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = look.style == option, onClick = { app.settings.setMapStyle(option) })
                            Column(Modifier.padding(start = 4.dp)) {
                                Text(option.label, style = MaterialTheme.typography.bodyLarge)
                                if (option.operator.isNotEmpty()) {
                                    Text(tr("Kacheln von ${option.operator}", "Tiles from ${option.operator}"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Small(tr("Überlagerungen (Wander-, Rad- und Mountainbike-Routen), den Detailgrad und was auf der Karte eingezeichnet wird, stellst du über das Ebenen-Symbol auf jeder Karte ein.", "Overlays (hiking, cycling and mountain bike routes), the level of detail and what is drawn on the map are set with the layers button on every map."))
                    Spacer(Modifier.height(8.dp))
                    Small(tr("Kartenkacheln und, wenn eingeschaltet, Ortsnamen und die GPS-Hilfsdaten für die Uhr sind die einzigen Netzzugriffe der App. Der Betreiber der Kacheln sieht dabei, welche Kartenausschnitte geladen werden, also ungefähr, wo deine Touren liegen. Geladene Kacheln bleiben auf dem Gerät und werden nicht erneut geholt.", "Map tiles and, if switched on, place names and the GPS assistance data for the watch are the app's only network access. The tile operator sees which map sections are loaded, so roughly where your tours are. Loaded tiles stay on the device and are not fetched again."))
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tr("Kartenspeicher: ${cacheBytes?.let { megabytes(it) } ?: "…"}", "Map cache: ${cacheBytes?.let { megabytes(it) } ?: "…"}"),
                            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        )
                        TextButton(onClick = { scope.launch { app.tiles.clear(); cacheBytes = app.tiles.sizeBytes() } }) { Text(tr("Leeren", "Clear")) }
                    }
                }

                Section(tr("Ortsnamen", "Place names")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("Start und Ziel nachschlagen", "Look up start and finish"), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                tr("Benennt jede Etappe nach den Orten an Start und Ziel („Ort A – Ort B“): in der Übersicht, in Touren und in exportierten Dateien.", "Names every stage after the places at start and finish (“Place A – Place B”): in the overview, in tours and in exported files."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = placeLookup, onCheckedChange = { app.settings.setPlaceLookup(it) })
                    }
                    Spacer(Modifier.height(8.dp))
                    Small(tr("Dafür gehen die Koordinaten von Start und Ziel, auf rund 10 m gerundet, einmal je Stelle an den Dienst Nominatim von OpenStreetMap; der Betreiber sieht dabei auch die IP-Adresse. Beginnt ein Workout zu Hause, ist das dein Wohnort. Die Antworten bleiben auf dem Gerät, dieselbe Stelle wird nicht noch einmal gefragt. Namen von Hand eintragen geht immer, auch wenn das hier aus ist.", "For this the coordinates of start and finish, rounded to about 10 m, go once per place to OpenStreetMap's Nominatim service; the operator also sees the IP address. If a workout starts at home, that is where you live. The answers stay on the device, the same place is not asked again. Entering names by hand always works, even when this is off."))
                    if (placeStatus.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Body(placeStatus)
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = serverText, onValueChange = { serverText = it.take(200) }, singleLine = true,
                        label = { Text("Server") }, modifier = Modifier.fillMaxWidth(),
                    )
                    Row {
                        TextButton(
                            enabled = serverText.trim() != placeServer,
                            onClick = { app.settings.setPlaceServer(serverText); app.names.retryNow() },
                        ) { Text(tr("Übernehmen", "Apply")) }
                        TextButton(
                            enabled = placeServer != Settings.DEFAULT_PLACE_SERVER,
                            onClick = { app.settings.setPlaceServer(""); app.names.retryNow() },
                        ) { Text(tr("Zurücksetzen", "Reset")) }
                    }
                    Small(tr("Der öffentliche Server wird von der OpenStreetMap-Stiftung für alle betrieben und hat Regeln: höchstens eine Abfrage je Sekunde, keine Massenabfragen, Ergebnisse speichern, keine persönlichen Daten. Die App fragt höchstens alle 2,5 Sekunden und jede Stelle nur einmal. Wer sehr viele Workouts importiert oder das nicht möchte, trägt hier einen eigenen Nominatim-Server ein oder schaltet das Nachschlagen aus. Regeln: ${Settings.PLACE_POLICY.removePrefix("https://")}", "The public server is run by the OpenStreetMap Foundation for everyone and has rules: at most one request per second, no bulk requests, store the results, no personal data. The app asks at most every 2.5 seconds and each place only once. If you import a great many workouts or do not want this, enter your own Nominatim server here or switch the lookup off. Rules: ${Settings.PLACE_POLICY.removePrefix("https://")}"))
                }

                Section("Export") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("Dateien in den Download-Ordner kopieren", "Copy files to the Download folder"), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                tr("Nach jedem Abruf GPX, FIT und Rohdaten nach Download/${Publisher.FOLDER}. Einzelne Workouts lassen sich auch aus der Detailansicht teilen.", "After every sync GPX, FIT and raw data go to Download/${Publisher.FOLDER}. Single workouts can also be shared from the detail view."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = publish, onCheckedChange = { app.settings.setPublish(it) })
                    }
                }

                Section(tr("Sprache", "Language")) {
                    Small(tr("Die App folgt der Sprache des Geräts: Deutsch auf deutschen Geräten, sonst Englisch. In den Android-Einstellungen lässt sich die Sprache nur für diese App festlegen.", "The app follows the device language: German on German devices, English otherwise. In the Android settings the language can be set for this app alone."))
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = {
                        try {
                            context.startActivity(
                                Intent(android.provider.Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            )
                        } catch (error: ActivityNotFoundException) {
                            // Geräte ohne diese Seite: dann bleibt es bei der Sprache des Geräts.
                        }
                    }) { Text(tr("Sprache der App wählen", "Choose app language")) }
                }

                Section(tr("Über", "About")) {
                    Body("${App.name} ${BuildConfig.VERSION_NAME}")
                    Spacer(Modifier.height(4.dp))
                    Small(tr("Deine Daten bleiben auf diesem Gerät und, wenn du ein Backup einrichtest, auf deinem Server. Keine Konten, keine Cloud. Kartendaten und Ortsnamen: © OpenStreetMap-Mitwirkende (ODbL). Das Protokoll der Uhr stammt aus dem Projekt harbour-suuntosync (MIT-Lizenz).", "All workouts stay on this device. No accounts, no cloud, no writing to the watch. Map data and place names: © OpenStreetMap contributors (ODbL). The watch protocol comes from the harbour-suuntosync project (MIT licence)."))
                }
            }
        }
    }
}

private fun megabytes(bytes: Long): String = "${number(bytes / 1_000_000.0, 1)} MB"

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun Body(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun Small(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Minuten als „8:00“. */
private fun hoursText(minutes: Int): String = "${minutes / 60}:${"%02d".format(minutes % 60)}"

/** „8“, „7:30“ -> Minuten; null, wenn es keine Dauer ist. */
private fun minutesOf(text: String): Int? {
    val parts = text.trim().split(":")
    val hours = parts.getOrNull(0)?.toIntOrNull() ?: return null
    val minutes = if (parts.size > 1) parts[1].toIntOrNull() ?: return null else 0
    if (parts.size > 2 || minutes !in 0..59) return null
    return hours * 60 + minutes
}
