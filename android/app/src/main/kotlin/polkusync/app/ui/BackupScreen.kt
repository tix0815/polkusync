package polkusync.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import polkusync.app.App
import polkusync.app.BackupConfig
import polkusync.app.BackupKind
import polkusync.app.BackupPlace
import polkusync.app.BackupScheduler
import polkusync.app.BackupStatus
import polkusync.app.BackupStore
import polkusync.app.FolderStore
import polkusync.core.SftpTarget
import polkusync.core.UnknownHostKey
import polkusync.core.hostKeyFingerprint
import polkusync.core.hostKeyType
import polkusync.core.tr

private fun moment(ms: Long): String =
    DateTimeFormatter.ofPattern(tr("dd.MM.yyyy, HH:mm", "yyyy-MM-dd, HH:mm")).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(ms))

/** Ein Satz zum Stand, für diese Seite und die Einstellungen. */
fun backupLine(config: BackupConfig?, status: BackupStatus): String = when {
    config == null -> tr("Nicht eingerichtet. Geht das Handy verloren, sind auch die Daten weg.", "Not set up. If the phone is lost, so is the data.")
    status.running || status.restoring -> status.progress
    !config.on -> tr("Ausgeschaltet.", "Switched off.")
    status.error != null -> status.error!!.trimEnd('.').let { tr("Letzter Versuch: $it.", "Last attempt: $it.") }
    status.lastOkMs == 0L -> tr("Eingerichtet, noch nichts gesichert.", "Set up, nothing backed up yet.")
    else -> tr("Aktuell. Zuletzt verglichen: ${moment(status.lastOkMs)}.", "Up to date. Last compared: ${moment(status.lastOkMs)}.")
}

fun backupTitle(kind: BackupKind): String = when (kind) {
    BackupKind.SERVER -> tr("Eigener Server", "Your own server")
    BackupKind.FOLDER -> tr("Ordner auf dem Gerät", "Folder on the device")
}

/** Backup auf einen eigenen Server, in einen Ordner oder beides: einrichten, Stand ansehen, wiederherstellen. */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val app = App.instance
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.imePadding()) {
            TopAppBar(
                title = { Text("Backup") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(AppIcons.Back, tr("Zurück", "Back")) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
                Column(Modifier.padding(horizontal = 32.dp, vertical = 8.dp)) {
                    Small(
                        tr(
                            "Gesichert wird alles, was in ${App.name} liegt: Workouts, Gesundheit, Fotos, Namen und Einstellungen. Du kannst eines der beiden Ziele nutzen oder beide zugleich. Jedes Backup enthält alles, geschrieben wird aber nur, was neu ist. Ältere Stände bleiben: je Tag einer für 30 Tage, davor je Monat einer für ein Jahr. Workouts und Fotos löscht die App im Backup nie.",
                            "Everything in ${App.name} is backed up: workouts, health, photos, names and settings. You can use either target or both at once. Every backup contains everything, but only what is new gets written. Older states remain: one per day for 30 days, before that one per month for a year. The app never deletes workouts or photos from the backup.",
                        ),
                    )
                }
                for (store in app.backups) BackupTarget(store)
            }
        }
    }
}

/** Eines der beiden Ziele mit allem, was dazugehört. */
@Composable
private fun BackupTarget(store: BackupStore) {
    val app = App.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config by store.config.collectAsState()
    val status by store.status.collectAsState()
    val summaries by app.library.summaries.collectAsState()
    val report by store.restored.collectAsState()
    val server = store.kind == BackupKind.SERVER
    var editing by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var offers by remember { mutableStateOf<List<BackupStore.Offer>?>(null) }
    var forgetting by remember { mutableStateOf(false) }

    fun task(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = null
        scope.launch {
            try {
                block()
            } catch (error: IOException) {
                problem = error.message
            } finally {
                busy = false
            }
        }
    }

    fun change(next: BackupConfig) {
        store.save(next)
        BackupScheduler.plan(context)
        BackupScheduler.request(context, store)
    }

    // Ein erstes Wiederherstellen dauert Minuten; ein gesperrtes Handy würde die App dabei anhalten.
    val view = LocalView.current
    DisposableEffect(status.restoring) {
        view.keepScreenOn = status.restoring
        onDispose { view.keepScreenOn = false }
    }

    fun saved(next: BackupConfig) {
        editing = false
        store.save(next)
        BackupScheduler.plan(context)
        task {
            val found = store.offers()
            // Auf einem leeren Handy will wohl jemand zurückholen, nicht sichern.
            if (summaries.isNullOrEmpty() && found.isNotEmpty()) offers = found else BackupScheduler.request(context, store, manual = true)
        }
    }

    Section(backupTitle(store.kind)) {
        val current = config
        if (current == null || editing) {
            Small(
                if (server) tr("Per SFTP auf ein NAS oder einen Server deiner Wahl. Schützt auch, wenn das Handy verloren geht.", "By SFTP to a NAS or server of your choice. Also protects you if the phone is lost.")
                else tr("Gerätespeicher, SD-Karte oder USB-Stick. Geht das Handy verloren, hilft ein Ordner darauf nur, wenn eine andere App ihn weiter überträgt.", "Device storage, SD card or USB stick. If the phone is lost, a folder on it only helps if another app copies it elsewhere."),
            )
            Spacer(Modifier.height(12.dp))
            if (server && !editing) {
                OutlinedButton(onClick = { editing = true }) { Text(tr("Server einrichten", "Set up server")) }
            } else {
                if (server) ServerForm(store, current, ::saved) else FolderForm(store, current, ::saved)
                if (editing) TextButton(onClick = { editing = false }) { Text(tr("Abbrechen", "Cancel")) }
            }
        } else {
            Text(
                backupLine(current, status), style = MaterialTheme.typography.bodyLarge,
                color = if (status.error != null && !status.running && !status.restoring && current.on) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            if (status.running || status.restoring || busy) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (status.lastOkMs > 0) {
                Spacer(Modifier.height(6.dp))
                val size = number(status.bytes / 1_000_000.0, 1)
                Small(
                    tr("Im Backup: ${status.files} Dateien, $size MB.", "In the backup: ${status.files} files, $size MB.") +
                        if (status.error != null) tr(" Zuletzt aktuell: ${moment(status.lastOkMs)}.", " Last up to date: ${moment(status.lastOkMs)}.") else "",
                )
            }
            Spacer(Modifier.height(4.dp))
            val where = when (val place = current.place) {
                is BackupPlace.Server -> "${place.target.user}@${place.target.host}:${place.target.port} · ${place.target.folder}"
                is BackupPlace.Folder -> FolderStore.label(Uri.parse(place.uri))
            }
            Small("$where · " + if (current.passphrase.isEmpty()) tr("nicht verschlüsselt", "not encrypted") else tr("verschlüsselt", "encrypted"))
            problem?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(14.dp))
            val free = !status.running && !status.restoring && !busy
            Button(enabled = free, onClick = { problem = null; BackupScheduler.request(context, store, manual = true) }, modifier = Modifier.fillMaxWidth()) { Text(tr("Jetzt sichern", "Back up now")) }
            OutlinedButton(enabled = free, onClick = { task { offers = store.offers() } }, modifier = Modifier.fillMaxWidth()) { Text(tr("Wiederherstellen …", "Restore …")) }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Automatisch sichern", "Back up automatically"), style = MaterialTheme.typography.bodyLarge)
                    Small(tr("Nach jedem Abruf und Import, beim Öffnen der App und nach Plan. Jedes Mal wird verglichen, was wirklich im Backup liegt.", "After every sync and import, when the app is opened and on schedule. Each time the app compares what is really in the backup."))
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = current.on, onCheckedChange = { change(current.copy(on = it)) })
            }
            if (current.on) {
                Spacer(Modifier.height(8.dp))
                if (server) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!current.mobile, { change(current.copy(mobile = false)) }, { Text(tr("Nur WLAN", "Wi-Fi only")) })
                        FilterChip(current.mobile, { change(current.copy(mobile = true)) }, { Text(tr("WLAN und mobil", "Wi-Fi and mobile")) })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(current.everyDays == 1, { change(current.copy(everyDays = 1)) }, { Text(tr("Täglich", "Daily")) })
                    FilterChip(current.everyDays == 7, { change(current.copy(everyDays = 7)) }, { Text(tr("Wöchentlich", "Weekly")) })
                }
                if (server) {
                    Small(
                        if (current.mobile) tr("Auch unterwegs, im Ausland über Roaming. Nach dem ersten Mal geht nur noch Neues hinaus, meist unter 1 MB je Workout, dazu neue Fotos.", "On the road as well, abroad via roaming. After the first time only new data is sent, usually less than 1 MB per workout, plus new photos.")
                        else tr("Auf Reisen ohne WLAN bleibt das Backup auf dem Stand der Abfahrt. „Jetzt sichern“ nimmt immer jedes Netz.", "When travelling without Wi-Fi the backup stays as it was when you left. “Back up now” always uses any network."),
                    )
                }
            }
            FlowRow {
                TextButton(onClick = { editing = true }) { Text(if (server) tr("Zugang ändern", "Change access") else tr("Ordner ändern", "Change folder")) }
                TextButton(onClick = { forgetting = true }) { Text(tr("Trennen", "Disconnect")) }
            }
        }
    }

    offers?.let { list -> RestoreDialog(list, onClose = { offers = null; if (summaries?.isNotEmpty() == true) BackupScheduler.request(context, store) }, onRestore = { offers = null; store.startRestore(it) }) }

    report?.let { done ->
        AlertDialog(
            onDismissRequest = { store.clearRestored() },
            confirmButton = { TextButton(onClick = { store.clearRestored() }) { Text("OK") } },
            title = { Text(tr("Wiederherstellen", "Restore")) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (done.error != null) Text(tr("Nicht fertig geworden: ${done.error}. Was schon da ist, bleibt; starte es einfach noch einmal.", "Not finished: ${done.error}. What has arrived stays; just start it again."))
                    else Text(tr("Fertig: ${done.fresh} von ${done.files} Dateien geholt oder ergänzt, der Rest war schon da.", "Done: ${done.fresh} of ${done.files} files fetched or merged, the rest was already here."))
                    for (line in done.failed) {
                        Spacer(Modifier.height(6.dp))
                        Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
        )
    }

    if (forgetting) {
        AlertDialog(
            onDismissRequest = { forgetting = false },
            confirmButton = { TextButton(onClick = { forgetting = false; store.forget(); BackupScheduler.plan(context) }) { Text(tr("Trennen", "Disconnect")) } },
            dismissButton = { TextButton(onClick = { forgetting = false }) { Text(tr("Abbrechen", "Cancel")) } },
            title = { Text(tr("Backup trennen?", "Disconnect the backup?")) },
            text = { Text(tr("Die App vergisst dieses Ziel samt Passwörtern und sichert nicht mehr dorthin. Das Backup selbst bleibt liegen.", "The app forgets this target and its passwords and stops backing up there. The backup itself stays where it is.")) },
        )
    }
}

@Composable
private fun RestoreDialog(offers: List<BackupStore.Offer>, onClose: () -> Unit, onRestore: (BackupStore.Offer) -> Unit) {
    var chosen by remember { mutableStateOf(offers.firstOrNull()) }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { if (chosen != null) TextButton(onClick = { onRestore(chosen!!) }) { Text(tr("Wiederherstellen", "Restore")) } },
        dismissButton = { TextButton(onClick = onClose) { Text(tr("Jetzt nicht", "Not now")) } },
        title = { Text(tr("Aus Backup wiederherstellen", "Restore from backup")) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (offers.isEmpty()) {
                    Text(tr("Im Backup liegt noch kein Stand.", "There is no state in the backup yet."))
                    return@Column
                }
                Text(tr("Holt, was hier fehlt. Was schon da ist, bleibt unverändert.", "Fetches what is missing here. What is already here stays unchanged."), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
                for (offer in offers) {
                    val state = offer.state
                    Surface(
                        onClick = { chosen = offer }, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        color = if (offer === chosen) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(moment(state.createdS * 1000), style = MaterialTheme.typography.titleSmall)
                            Text(
                                tr("${state.workouts} Workouts · ${number(state.entries.sumOf { it.size } / 1_000_000.0, 1)} MB · ${state.device}", "${state.workouts} workouts · ${number(state.entries.sumOf { it.size } / 1_000_000.0, 1)} MB · ${state.device}"),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        },
    )
}

/** Hält fest, was beim Einrichten beider Ziele gleich ist: prüfen, dann anlegen oder vorhandenes Backup öffnen. */
private class Setup(private val store: BackupStore, private val scope: CoroutineScope, private val current: BackupConfig?, private val onDone: (BackupConfig) -> Unit) {
    var busy by mutableStateOf(false)
    var problem by mutableStateOf<String?>(null)
    var asked by mutableStateOf<String?>(null)
    var found by mutableStateOf<Pair<BackupPlace, BackupStore.Found>?>(null)

    private fun attempt(block: suspend () -> Unit) {
        busy = true
        problem = null
        scope.launch {
            try {
                block()
            } catch (error: UnknownHostKey) {
                asked = error.key
            } catch (error: IOException) {
                problem = error.message
            } finally {
                busy = false
            }
        }
    }

    fun check(place: BackupPlace) = attempt { found = place to store.probe(place) }

    fun finish(passphrase: String) = attempt {
        val place = found!!.first
        val config = current?.copy(place = place, passphrase = passphrase) ?: BackupConfig(place, passphrase)
        store.prepare(config)
        found = null
        onDone(config)
    }
}

/** Ordner über die Dateiauswahl von Android wählen. */
@Composable
private fun FolderForm(store: BackupStore, current: BackupConfig?, onDone: (BackupConfig) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val setup = remember { Setup(store, scope, current, onDone) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            setup.check(BackupPlace.Folder(uri.toString()))
        }
    }
    OutlinedButton(enabled = !setup.busy, onClick = { picker.launch(null) }) { Text(if (setup.busy) tr("Prüfe …", "Checking …") else tr("Ordner wählen", "Choose folder")) }
    Spacer(Modifier.height(6.dp))
    Small(tr("Am besten ein eigener, leerer Ordner; in der Auswahl lässt er sich gleich anlegen.", "Best use a separate, empty folder; you can create one right in the chooser."))
    setup.problem?.takeIf { setup.found == null }?.let {
        Spacer(Modifier.height(8.dp))
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
    FoundDialog(setup, current)
}

/** Zugangsdaten eingeben und prüfen; ruft [onDone] erst, wenn Anmeldung, Ordner und Backup-Passwort stimmen. */
@Composable
private fun ServerForm(store: BackupStore, current: BackupConfig?, onDone: (BackupConfig) -> Unit) {
    val scope = rememberCoroutineScope()
    val setup = remember { Setup(store, scope, current, onDone) }
    val before = current?.place as? BackupPlace.Server
    var host by rememberSaveable { mutableStateOf(before?.target?.host ?: "") }
    var port by rememberSaveable { mutableStateOf((before?.target?.port ?: 22).toString()) }
    var user by rememberSaveable { mutableStateOf(before?.target?.user ?: "") }
    var folder by rememberSaveable { mutableStateOf(before?.target?.folder ?: "/backup/polkusync") }
    var password by remember { mutableStateOf(before?.password ?: "") }
    var trusted by remember { mutableStateOf<String?>(null) }

    fun target(): SftpTarget {
        val name = host.trim()
        // Derselbe Server wie bisher: Sein Schlüssel ist schon bestätigt.
        val known = before?.target?.takeIf { it.host == name && it.port == port.toIntOrNull() }?.hostKey
        return SftpTarget(name, port.toInt(), user.trim(), folder.trim(), trusted ?: known)
    }

    fun check() = setup.check(BackupPlace.Server(target(), password))

    fun edited() {
        trusted = null
        setup.problem = null
    }

    val wide = Modifier.fillMaxWidth()
    OutlinedTextField(host, { host = it.take(200); edited() }, wide, singleLine = true, label = { Text(tr("Server (Name oder IP-Adresse)", "Server (name or IP address)")) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
    OutlinedTextField(port, { text -> port = text.filter { it.isDigit() }.take(5); edited() }, wide, singleLine = true, label = { Text("Port") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    OutlinedTextField(user, { user = it.take(100); setup.problem = null }, wide, singleLine = true, label = { Text(tr("Benutzer", "User")) }, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
    PasswordField(password, { password = it; setup.problem = null }, tr("Passwort des Benutzers", "Password of the user"))
    OutlinedTextField(folder, { folder = it.take(200); setup.problem = null }, wide, singleLine = true, label = { Text(tr("Ordner", "Folder")) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
    Spacer(Modifier.height(6.dp))
    Small(
        tr(
            "Synology: SFTP unter Systemsteuerung > Dateidienste > FTP einschalten und einen eigenen Benutzer anlegen, der nur auf den Backup-Ordner darf. Der Pfad beginnt mit dem freigegebenen Ordner.",
            "Synology: enable SFTP under Control Panel > File Services > FTP and create a separate user who may access the backup folder only. The path starts with the shared folder.",
        ),
    )
    setup.problem?.takeIf { setup.found == null }?.let {
        Spacer(Modifier.height(8.dp))
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
    Spacer(Modifier.height(12.dp))
    val complete = host.isNotBlank() && user.isNotBlank() && password.isNotEmpty() && folder.isNotBlank() && (port.toIntOrNull() ?: 0) in 1..65535
    Button(enabled = complete && !setup.busy, onClick = ::check, modifier = wide) { Text(if (setup.busy) tr("Verbinde …", "Connecting …") else tr("Verbinden und prüfen", "Connect and check")) }

    setup.asked?.let { key ->
        AlertDialog(
            onDismissRequest = { setup.asked = null },
            confirmButton = { TextButton(onClick = { trusted = key; setup.asked = null; check() }) { Text(tr("Vertrauen", "Trust")) } },
            dismissButton = { TextButton(onClick = { setup.asked = null }) { Text(tr("Abbrechen", "Cancel")) } },
            title = { Text(tr("Ist das dein Server?", "Is this your server?")) },
            text = {
                Column {
                    Text(tr("Er weist sich mit diesem Schlüssel aus. Die App merkt ihn sich und verbindet sich künftig nur noch damit. Das Passwort wurde noch nicht gesendet. Am sichersten bestätigst du im eigenen WLAN.", "It identifies itself with this key. The app remembers it and will only connect to it from now on. The password has not been sent yet. It is safest to confirm this on your own Wi-Fi."))
                    Spacer(Modifier.height(10.dp))
                    Text("${hostKeyType(key)}\n${hostKeyFingerprint(key)}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            },
        )
    }

    FoundDialog(setup, current)
}

/** Zweiter Schritt des Einrichtens: neues Backup anlegen (mit oder ohne Passwort) oder das vorhandene öffnen. */
@Composable
private fun FoundDialog(setup: Setup, current: BackupConfig?) {
    setup.found?.second?.let { there ->
        val locked = there.exists && there.encrypted
        var encrypt by remember(there) { mutableStateOf(locked || (!there.exists && current?.passphrase?.isNotEmpty() == true)) }
        var first by remember(there) { mutableStateOf(current?.passphrase ?: "") }
        var second by remember(there) { mutableStateOf("") }
        val ready = !encrypt || (first.isNotEmpty() && (locked || (first == second && first.length >= 8)))
        AlertDialog(
            onDismissRequest = { setup.found = null; setup.problem = null },
            properties = DialogProperties(dismissOnClickOutside = false), // sonst wäre das getippte Passwort weg
            confirmButton = { TextButton(enabled = ready && !setup.busy, onClick = { setup.finish(if (encrypt) first else "") }) { Text(if (there.exists) tr("Verwenden", "Use") else tr("Anlegen", "Create")) } },
            dismissButton = { TextButton(onClick = { setup.found = null; setup.problem = null }) { Text(tr("Abbrechen", "Cancel")) } },
            title = { Text(if (there.exists) tr("Backup gefunden", "Backup found") else tr("Neues Backup", "New backup")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (there.exists) {
                        Text(
                            if (locked) tr("In diesem Ordner liegt ein verschlüsseltes Backup. Gib das Passwort ein, das beim Anlegen gewählt wurde.", "This folder holds an encrypted backup. Enter the password chosen when it was created.")
                            else tr("In diesem Ordner liegt schon ein Backup, nicht verschlüsselt. Es wird weiter benutzt; vorhandene Stände bleiben.", "This folder already holds a backup, not encrypted. It will be used; existing states remain."),
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("Verschlüsseln", "Encrypt"), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            Switch(encrypt, { encrypt = it })
                        }
                        Text(
                            if (encrypt) tr("Notiere das Passwort außerhalb des Handys. Ohne es kommt niemand mehr an das Backup, auch du nicht.", "Write the password down somewhere other than the phone. Without it nobody can get at the backup, not even you.")
                            else tr("Wer an den Ordner kommt, kann alles lesen, auch wo deine Workouts beginnen. Dafür lassen sich die FIT-Dateien dort direkt öffnen. Später umstellen geht nur mit einem neuen Ordner.", "Anyone with access to the folder can read everything, including where your workouts start. In return, the FIT files there can be opened directly. Changing this later needs a new folder."),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (encrypt) {
                        Spacer(Modifier.height(8.dp))
                        PasswordField(first, { first = it; setup.problem = null }, tr("Backup-Passwort", "Backup password") + if (locked) "" else tr(" (ab 8 Zeichen)", " (8 characters or more)"))
                        if (!locked) PasswordField(second, { second = it }, tr("Noch einmal", "Again"))
                    }
                    setup.problem?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    }
                    if (setup.busy) {
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            },
        )
    }
}

@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, label: String) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value, { onChange(it.take(200)) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(label) },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = { TextButton(onClick = { visible = !visible }) { Text(if (visible) tr("Verbergen", "Hide") else tr("Zeigen", "Show")) } },
    )
}
