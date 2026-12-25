package polkusync.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import polkusync.core.NOTIFY_CHAR
import polkusync.core.Transport
import polkusync.core.WHITEBOARD_SERVICE
import polkusync.core.WRITE_CHAR
import polkusync.core.tr

open class WatchException(message: String) : Exception(message)

private class NoConfirmation(message: String) : WatchException(message)

private val SERVICE_UUID = UUID.fromString(WHITEBOARD_SERVICE)
private val WRITE_UUID = UUID.fromString(WRITE_CHAR)
private val NOTIFY_UUID = UUID.fromString(NOTIFY_CHAR)
private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

// ATT-/Stack-Fehler, die "erst koppeln" bedeuten.
private val AUTH_ERRORS = setOf(
    BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION,
    BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION,
    137, // GATT_AUTH_FAIL
)

private fun statusText(status: Int): String = when (status) {
    0 -> "ok"
    5 -> tr("Kopplung nötig (5)", "pairing required (5)")
    8 -> tr("Funkverbindung abgerissen (8)", "radio link lost (8)")
    15 -> tr("Verschlüsselung nötig (15)", "encryption required (15)")
    19 -> tr("von der Uhr getrennt (19)", "disconnected by the watch (19)")
    22 -> tr("vom Handy getrennt (22)", "disconnected by the phone (22)")
    133 -> tr("Verbindungsfehler (133)", "connection error (133)")
    137 -> tr("Kopplung fehlgeschlagen (137)", "pairing failed (137)")
    147 -> tr("Verbindungsaufbau abgebrochen (147)", "connection attempt aborted (147)")
    else -> "Status $status"
}

/**
 * Die BLE-Verbindung zur Uhr: suchen, verbinden, koppeln, Notify abonnieren,
 * gestückelt schreiben. Sendet von sich aus nichts außer dem Notify-Abo;
 * alles Weitere kommt vom Whiteboard-Client aus dem Kern.
 */
@SuppressLint("MissingPermission") // Die Activity startet den Abruf erst mit erteilten Berechtigungen.
class WatchLink(private val context: Context, private val say: (String) -> Unit, private val trace: Trace) : Transport {
    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java).adapter
    private val thread = HandlerThread("watch-gatt").apply { start() }
    private val handler = Handler(thread.looper)
    private val operation = Mutex()

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var device: BluetoothDevice? = null
    @Volatile private var writeChar: BluetoothGattCharacteristic? = null
    @Volatile private var mtu = 23
    @Volatile private var connecting: CompletableDeferred<Unit>? = null
    @Volatile private var discovering: CompletableDeferred<Int>? = null
    @Volatile private var writing: CompletableDeferred<Int>? = null
    @Volatile private var bondRejected = false
    private var receiverRegistered = false

    /** Jede Notification der Uhr; vor connect() setzen. */
    @Volatile var onNotify: (ByteArray) -> Unit = {}

    /** Wird fertig, sobald die Verbindung weg ist; der Wert ist der Grund. */
    private val lost = CompletableDeferred<String>()

    @Volatile private var lostReason: String? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            trace.note(tr("Verbindung: Status $status, Zustand $newState", "Connection: status $status, state $newState"))
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connecting?.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val error = WatchException(tr("Verbindung getrennt: ${statusText(status)}", "Disconnected: ${statusText(status)}"))
                connecting?.completeExceptionally(error)
                discovering?.completeExceptionally(error)
                writing?.completeExceptionally(error)
                lostReason = error.message
                lost.complete(error.message!!)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            discovering?.complete(status)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            writing?.complete(status)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            writing?.complete(status)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid != NOTIFY_UUID) return
            trace.record("rx", value)
            onNotify(value)
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            trace.note(tr("MTU $mtu (Status $status)", "MTU $mtu (status $status)"))
            if (status == BluetoothGatt.GATT_SUCCESS) this@WatchLink.mtu = mtu
        }
    }

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val changed = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
            if (changed.address != device?.address) return
            val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
            val previous = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR)
            trace.note(tr("Kopplung: $previous -> $state", "Pairing: $previous -> $state"))
            if (previous == BluetoothDevice.BOND_BONDING && state == BluetoothDevice.BOND_NONE) bondRejected = true
        }
    }

    /** Erste Uhr in Reichweite: Whiteboard-Service in der Anzeige oder "Suunto" im Namen. */
    suspend fun find(timeoutMs: Long = 20_000): BluetoothDevice {
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
            ?: throw WatchException(tr("Bluetooth ist ausgeschaltet.", "Bluetooth is switched off."))
        val found = CompletableDeferred<BluetoothDevice>()
        val scan = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord
                val name = record?.deviceName ?: result.device.name ?: ""
                val hasService = record?.serviceUuids?.any { it.uuid == SERVICE_UUID } == true
                if (hasService || name.contains("suunto", ignoreCase = true)) {
                    if (found.complete(result.device)) watchName = name
                }
            }

            override fun onScanFailed(errorCode: Int) {
                found.completeExceptionally(WatchException(tr("Suche fehlgeschlagen (Fehler $errorCode).", "Scan failed (error $errorCode).")))
            }
        }
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scan)
        try {
            return withTimeoutOrNull(timeoutMs) { found.await() }
                ?: throw WatchException(tr("Keine Uhr gefunden. Ist sie in Reichweite und mit keinem anderen Gerät verbunden?", "No watch found. Is it in range and not connected to another device?"))
        } finally {
            scanner.stopScan(scan)
        }
    }

    /** Der Name, unter dem sich die Uhr meldet; null, solange keine gefunden ist. */
    var watchName: String? = null
        private set

    /** Verbinden, Services suchen, Notify abonnieren. */
    suspend fun connect(device: BluetoothDevice) {
        this.device = device
        context.registerReceiver(
            bondReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), Context.RECEIVER_EXPORTED,
        )
        receiverRegistered = true
        trace.note(tr("verbinde mit ${device.name}, Kopplungszustand ${device.bondState}", "connecting to ${device.name}, bond state ${device.bondState}"))

        // Vor dem eigenen Verbinden gefragt: Steht die Verbindung schon, hält sie eine andere App (meist die Suunto-App).
        val shared = context.getSystemService(BluetoothManager::class.java).getConnectedDevices(BluetoothProfile.GATT).any { it.address == device.address }
        trace.note(tr("Uhr schon verbunden: $shared", "Watch already connected: $shared"))
        if (shared) say(tr("Eine andere App ist schon mit der Uhr verbunden, vermutlich die Suunto-App.", "Another app is already connected to the watch, probably the Suunto app."))

        val ready = CompletableDeferred<Unit>()
        connecting = ready
        val gatt = device.connectGatt(
            context, false, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler,
        ) ?: throw WatchException(tr("Verbindung ließ sich nicht starten.", "The connection could not be started."))
        this.gatt = gatt
        withTimeoutOrNull(30_000) { ready.await() }
            ?: throw WatchException(
                tr("Die Uhr nimmt die Verbindung nicht an. Sie hält nur eine Kopplung: ", "The watch refuses the connection. It keeps only one pairing: ") +
                    tr("ist sie noch mit einem anderen Gerät gekoppelt, dort bzw. an der Uhr erst entkoppeln.", "if it is still paired with another device, unpair it there or on the watch first.")
            )

        val discovered = CompletableDeferred<Int>()
        discovering = discovered
        if (!gatt.discoverServices()) throw WatchException(tr("Service-Suche ließ sich nicht starten.", "Service discovery could not be started."))
        val status = withTimeoutOrNull(30_000) { discovered.await() }
            ?: throw WatchException(tr("Service-Suche ohne Ergebnis.", "Service discovery returned nothing."))
        if (status != BluetoothGatt.GATT_SUCCESS) throw WatchException(tr("Service-Suche: ${statusText(status)}", "Service discovery: ${statusText(status)}"))

        val service = gatt.getService(SERVICE_UUID)
            ?: throw WatchException(tr("Das Gerät bietet den Whiteboard-Service nicht an.", "The device does not offer the Whiteboard service."))
        writeChar = service.getCharacteristic(WRITE_UUID)
            ?: throw WatchException(tr("Write-Characteristic fehlt.", "Write characteristic missing."))
        val notify = service.getCharacteristic(NOTIFY_UUID)
            ?: throw WatchException(tr("Notify-Characteristic fehlt.", "Notify characteristic missing."))
        val cccd = notify.getDescriptor(CCCD_UUID) ?: throw WatchException(tr("Notify-Descriptor fehlt.", "Notify descriptor missing."))
        if (!gatt.setCharacteristicNotification(notify, true)) throw WatchException(tr("Notify ließ sich nicht einschalten.", "Notifications could not be enabled."))
        // Die Uhr fordert die Kopplung gleich nach dem Verbinden an, und Android
        // hält Schreibzugriffe zurück, solange sie läuft (beobachtet: das
        // Notify-Abo blieb über 10 s unbestätigt). Also erst zu Ende koppeln.
        awaitBonded()
        val enable = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        try {
            gattWrite(tr("Notify-Abo", "Notify subscription")) { gatt.writeDescriptor(cccd, enable) }
        } catch (error: NoConfirmation) {
            // Gesehen an einem zweiten Handy, das mit der Uhr schon gekoppelt war; neu Koppeln hat geholfen.
            throw WatchException(
                tr(
                    "Die Uhr ist verbunden, antwortet aber nicht. Entkopple sie in den Bluetooth-Einstellungen des Handys und auf der Uhr und synchronisiere neu; das Handy fragt dann nach dem Code auf der Uhr. Ist die Suunto-App installiert, nimm ihr vorher die Berechtigung „Geräte in der Nähe“, sonst hält sie die Uhr besetzt.",
                    "The watch is connected but does not answer. Unpair it in the phone's Bluetooth settings and on the watch, then sync again; the phone will ask for the code shown on the watch. If the Suunto app is installed, take away its “Nearby devices” permission first, otherwise it keeps the watch busy.",
                ),
            )
        }
        trace.note(tr("verbunden, Notify abonniert, MTU $mtu", "connected, notifications enabled, MTU $mtu"))
    }

    /** Eine GATT-Schreiboperation zur Zeit; wartet auf die Bestätigung des Stacks. */
    private suspend fun gattWrite(what: String, start: () -> Int) = operation.withLock {
        for (attempt in 0..1) {
            val done = CompletableDeferred<Int>()
            writing = done
            val accepted = start()
            if (accepted != BluetoothStatusCodes.SUCCESS) {
                throw WatchException(tr("$what: vom Bluetooth-Stack abgelehnt (Code $accepted).", "$what: rejected by the Bluetooth stack (code $accepted)."))
            }
            var status = withTimeoutOrNull(10_000) { done.await() }
            if (status == null && device?.bondState == BluetoothDevice.BOND_BONDING) {
                trace.note(tr("$what: wartet auf die laufende Kopplung", "$what: waiting for the pairing in progress"))
                awaitBonded()
                status = withTimeoutOrNull(10_000) { done.await() }
            }
            if (status == null) throw NoConfirmation(tr("$what: keine Bestätigung.", "$what: no confirmation."))
            if (status == BluetoothGatt.GATT_SUCCESS) return@withLock
            if (attempt == 0 && status in AUTH_ERRORS) {
                trace.note(tr("$what: ${statusText(status)}, warte auf Kopplung und wiederhole", "$what: ${statusText(status)}, waiting for pairing and retrying"))
                awaitBonded()
                continue
            }
            throw WatchException("$what: ${statusText(status)}")
        }
    }

    /** Write Without Response, gestückelt auf das, was die Verbindung trägt (wie am Mac: 20 Byte). */
    override suspend fun write(data: ByteArray) {
        val gatt = gatt ?: throw WatchException(tr("nicht verbunden", "not connected"))
        val characteristic = writeChar ?: throw WatchException(tr("nicht verbunden", "not connected"))
        lostReason?.let { throw WatchException(it) }
        val size = mtu - 3
        var offset = 0
        while (offset < data.size) {
            val chunk = data.copyOfRange(offset, minOf(data.size, offset + size))
            gattWrite(tr("Schreiben", "Write")) {
                gatt.writeCharacteristic(characteristic, chunk, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
            }
            trace.record("tx", chunk)
            offset += chunk.size
        }
    }

    /**
     * Wartet, bis Uhr und Handy gekoppelt sind. Die Uhr fordert die Kopplung nach
     * dem Verbinden selbst an (so am Mac beobachtet) und zeigt einen Code, den
     * Android per Dialog abfragt.
     */
    suspend fun awaitBonded() {
        val device = device ?: throw WatchException(tr("nicht verbunden", "not connected"))
        if (device.bondState == BluetoothDevice.BOND_BONDED) return
        say(tr("Uhr und Handy sind noch nicht gekoppelt. Das Handy fragt erst, ob gekoppelt werden soll, dann nach dem Code, den die Uhr zeigt (die Abfrage kann auch in den Benachrichtigungen stecken).", "Watch and phone are not paired yet. The phone first asks whether to pair, then for the code shown on the watch (the prompt may also sit in the notifications)."))
        val waitForWatch = SystemClock.elapsedRealtime() + 8_000
        while (device.bondState == BluetoothDevice.BOND_NONE && SystemClock.elapsedRealtime() < waitForWatch) delay(250)
        if (device.bondState == BluetoothDevice.BOND_NONE) {
            trace.note(tr("Uhr hat keine Kopplung angefordert, starte sie vom Handy aus", "The watch did not request pairing, starting it from the phone"))
            bondRejected = false
            if (!device.createBond()) throw WatchException(tr("Kopplung ließ sich nicht starten.", "Pairing could not be started."))
        }
        val deadline = SystemClock.elapsedRealtime() + 120_000
        while (device.bondState != BluetoothDevice.BOND_BONDED) {
            if (bondRejected) throw WatchException(tr("Kopplung abgebrochen oder abgelehnt. Stimmt der Code? Hält die Uhr noch eine andere Kopplung?", "Pairing cancelled or rejected. Is the code right? Does the watch still keep another pairing?"))
            lostReason?.let { throw WatchException(it) }
            if (SystemClock.elapsedRealtime() > deadline) throw WatchException(tr("Kopplung nicht abgeschlossen (2 Minuten gewartet).", "Pairing not completed (waited 2 minutes)."))
            delay(250)
        }
        say(tr("Gekoppelt.", "Paired."))
        delay(1_000) // der Verschlüsselung der Verbindung einen Moment geben
    }

    /** Führt block aus und bricht ihn sofort ab, wenn die Verbindung verloren geht. */
    suspend fun <T> whileConnected(block: suspend () -> T): T = coroutineScope {
        val watchdog = launch { throw WatchException(lost.await()) }
        try {
            block()
        } finally {
            watchdog.cancel()
        }
    }

    fun close() {
        if (receiverRegistered) {
            receiverRegistered = false
            try {
                context.unregisterReceiver(bondReceiver)
            } catch (_: IllegalArgumentException) {
                // war schon abgemeldet
            }
        }
        gatt?.let {
            try {
                it.disconnect()
                it.close()
            } catch (_: Exception) {
                // Bluetooth inzwischen aus o. ä.; es gibt nichts mehr aufzuräumen
            }
        }
        gatt = null
        thread.quitSafely()
    }
}
