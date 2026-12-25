package polkusync.app

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import polkusync.core.StageNames
import polkusync.core.choosePlaceName
import polkusync.core.haversine
import polkusync.core.Texts
import polkusync.core.tr

private const val TAG = "PolkuSync"

/**
 * Abstand zwischen zwei Abfragen. Die Nutzungsregeln von Nominatim erlauben höchstens
 * eine Abfrage je Sekunde über alle Nutzer einer App; wir bleiben deutlich darunter.
 */
private const val REQUEST_GAP_MS = 2_500L

/** Ein schon nachgeschlagener Punkt in diesem Umkreis beantwortet die Frage ohne neue Abfrage. */
private const val SAME_PLACE_METERS = 150.0

/**
 * Liegen Start und Ziel so nah beieinander, ist es eine Runde: Beide bekommen den
 * Namen des Starts, statt dass eine Ortsgrenze dazwischen zwei Namen ergibt.
 */
private const val LOOP_METERS = 500.0

/** Ohne Netz erst nach dieser Zeit wieder versuchen. */
private const val OFFLINE_PAUSE_MS = 5 * 60_000L

/** Lehnt der Server ab (gesperrt oder zu viele Abfragen), lange Ruhe geben. */
private const val REFUSED_PAUSE_MS = 6 * 3_600_000L

/** Was zu einer Aufzeichnung an Namen gespeichert ist. */
data class StageRecord(
    /** Frei vergebener Name der Etappe. */
    val custom: String? = null,
    /** Nachgeschlagene Orte. */
    val startAuto: String? = null,
    val endAuto: String? = null,
    /** Von Hand eingetragene Orte; sie gelten vor den nachgeschlagenen. Leerer Text: ausdrücklich ohne Ort. */
    val startManual: String? = null,
    val endManual: String? = null,
    /** Schon nachgeschlagen, auch wenn nichts gefunden wurde. */
    val startTried: Boolean = false,
    val endTried: Boolean = false,
) {
    fun names() = StageNames(
        custom,
        (startManual ?: startAuto)?.ifEmpty { null },
        (endManual ?: endAuto)?.ifEmpty { null },
    )

    val isEmpty: Boolean
        get() = custom == null && startAuto == null && endAuto == null && startManual == null && endManual == null && !startTried && !endTried
}

private class KnownPlace(val lat: Double, val lon: Double, val name: String?)

private class LookupRefused(message: String) : IOException(message)

/**
 * Namen der Aufzeichnungen: eigener Etappenname und die Orte an Start und Ziel.
 *
 * Die Orte kommen aus einer Rückwärtssuche bei Nominatim (OpenStreetMap). Das ist
 * neben den Kartenkacheln der zweite Netzzugriff der App, und er überträgt die
 * Koordinaten von Start und Ziel. Deshalb: abschaltbar, jede Stelle nur einmal
 * (Ergebnisse bleiben auf dem Gerät), nie mehr als eine Abfrage zugleich, und der
 * Server lässt sich in den Einstellungen ändern, ohne die App neu zu bauen.
 * Nutzungsregeln: https://operations.osmfoundation.org/policies/nominatim/
 */
class NameStore(context: Context, private val settings: Settings, private val library: Library) {
    private val file = File(context.filesDir, "names.json")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val records = LinkedHashMap<String, StageRecord>()
    private val places = ArrayList<KnownPlace>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val userAgent = "${context.getString(R.string.app_name)}/${BuildConfig.VERSION_NAME} (Android; ${context.packageName})"
    private var lastRequestAt = 0L

    /**
     * Gewünschte Sprachen der Ortsnamen: zuerst die Sprache der App („Biel“ statt „Biel/Bienne“),
     * dann die des Geräts. Ohne passende Sprache liefert der Server den Namen, wie er vor Ort heißt.
     */
    private val languages: String
        get() = listOf(Texts.lang.name.lowercase(Locale.ROOT), Locale.getDefault().toLanguageTag()).distinct().joinToString(",")

    @Volatile
    private var pausedUntil = 0L

    private val _names = MutableStateFlow<Map<String, StageNames>>(emptyMap())

    /** Namen je Aufzeichnung (Schlüssel: ihre id); nur Einträge, die etwas enthalten. */
    val names: StateFlow<Map<String, StageNames>> = _names

    private val _status = MutableStateFlow("")

    /** Ein Satz zum Stand des Nachschlagens, für die Einstellungen. */
    val status: StateFlow<String> = _status

    init {
        read()
        publish()
        scope.launch { worker() }
    }

    fun record(id: String): StageRecord = synchronized(lock) { records[id] } ?: StageRecord()

    /** Übernimmt, was im Dialog steht. Ein Ort, der dem nachgeschlagenen gleicht, gilt nicht als von Hand gesetzt. */
    fun edit(id: String, custom: String, start: String, end: String) {
        fun manual(text: String, auto: String?): String? {
            val clean = text.trim()
            return if (clean == (auto ?: "")) null else clean
        }
        change(id) {
            it.copy(
                custom = custom.trim().ifEmpty { null },
                startManual = manual(start, it.startAuto),
                endManual = manual(end, it.endAuto),
            )
        }
        wake()
    }

    /** Verwirft die Orte dieser Aufzeichnung (auch von Hand gesetzte) und fragt neu; der eigene Name bleibt. */
    fun lookUpAgain(id: String, startPoint: Pair<Double, Double>?, endPoint: Pair<Double, Double>?) {
        synchronized(lock) {
            // Auch die gemerkten Stellen in der Nähe vergessen, sonst käme dieselbe Antwort ohne Abfrage zurück.
            for (point in listOfNotNull(startPoint, endPoint)) {
                places.removeAll { haversine(it.lat, it.lon, point.first, point.second) <= SAME_PLACE_METERS }
            }
        }
        change(id) { StageRecord(custom = it.custom) }
        pausedUntil = 0
        wake()
    }

    /** Stößt das Nachschlagen fehlender Orte an; kehrt sofort zurück. */
    fun wake() {
        wake.trySend(Unit)
    }

    /** Nach einem Wechsel des Servers oder auf Wunsch: eine laufende Wartezeit beenden und gleich versuchen. */
    fun retryNow() {
        pausedUntil = 0
        wake()
    }

    /** Vergisst die Namen gelöschter Aufzeichnungen. */
    fun forget(id: String) {
        synchronized(lock) { records.remove(id) }
        save()
        publish()
    }

    private fun change(id: String, block: (StageRecord) -> StageRecord) {
        synchronized(lock) {
            val next = block(records[id] ?: StageRecord())
            if (next.isEmpty) records.remove(id) else records[id] = next
        }
        save()
        publish()
    }

    private fun publish() {
        _names.value = synchronized(lock) {
            records.mapValues { it.value.names() }.filterValues { !it.isEmpty }
        }
    }

    // --- Nachschlagen ------------------------------------------------------

    private suspend fun worker() {
        while (true) {
            wake.receive()
            try {
                runOnce()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Ortsnamen: ${error.message}")
                _status.value = tr("Nachschlagen abgebrochen: ${error.message}", "Lookup aborted: ${error.message}")
            }
        }
    }

    /** [start]/[end]: welche Orte der Aufzeichnung der Name dieser Stelle füllt. */
    private class Wanted(val id: String, val start: Boolean, val end: Boolean, val lat: Double, val lon: Double)

    private fun pending(): List<Wanted> {
        val summaries = library.summaries.value ?: return emptyList()
        val out = ArrayList<Wanted>()
        synchronized(lock) {
            for (summary in summaries) { // neueste zuerst
                val record = records[summary.id] ?: StageRecord()
                val s = summary.startPoint
                val e = summary.endPoint
                val wantStart = s != null && !record.startTried && record.startManual == null
                val wantEnd = e != null && !record.endTried && record.endManual == null
                val loop = s != null && e != null && haversine(s.first, s.second, e.first, e.second) <= LOOP_METERS
                when {
                    // Runde: eine Abfrage am Start benennt auch das Ziel.
                    loop && (wantStart || wantEnd) -> out.add(Wanted(summary.id, wantStart, wantEnd, s.first, s.second))
                    else -> {
                        if (wantStart) out.add(Wanted(summary.id, true, false, s.first, s.second))
                        if (wantEnd) out.add(Wanted(summary.id, false, true, e.first, e.second))
                    }
                }
            }
        }
        return out
    }

    private fun savedText(): String {
        val count = synchronized(lock) { places.count { it.name != null } }
        return if (count == 1) tr("1 Stelle gespeichert", "1 place stored") else tr("$count Stellen gespeichert", "$count places stored")
    }

    private suspend fun runOnce() {
        if (!settings.placeLookup.value) {
            _status.value = tr("Ausgeschaltet. ${savedText()}.", "Switched off. ${savedText()}.")
            return
        }
        val todo = pending()
        if (todo.isEmpty()) {
            _status.value = tr("Alle Orte sind nachgeschlagen. ${savedText()}.", "All places have been looked up. ${savedText()}.")
            return
        }
        if (System.currentTimeMillis() < pausedUntil) return
        for ((done, want) in todo.withIndex()) {
            if (!settings.placeLookup.value) return
            _status.value = tr("Schlägt nach: ${done + 1} von ${todo.size} …", "Looking up: ${done + 1} of ${todo.size} …")
            val name = try {
                resolve(want.lat, want.lon)
            } catch (error: LookupRefused) {
                pausedUntil = System.currentTimeMillis() + REFUSED_PAUSE_MS
                _status.value = tr("Der Server lehnt Abfragen ab (${error.message}). Nächster Versuch frühestens in 6 Stunden.", "The server refuses requests (${error.message}). Next attempt in 6 hours at the earliest.")
                return
            } catch (error: IOException) {
                pausedUntil = System.currentTimeMillis() + OFFLINE_PAUSE_MS
                _status.value = tr("Nicht erreichbar (${error.message}). Es fehlen noch ${todo.size - done} Orte; nächster Versuch beim nächsten Öffnen.", "Not reachable (${error.message}). ${todo.size - done} places are still missing; next attempt when the app is opened again.")
                return
            }
            change(want.id) {
                val withStart = if (want.start) it.copy(startAuto = name, startTried = true) else it
                if (want.end) withStart.copy(endAuto = name, endTried = true) else withStart
            }
        }
        _status.value = tr("Alle Orte sind nachgeschlagen. ${savedText()}.", "All places have been looked up. ${savedText()}.")
    }

    /** Name der Stelle: aus dem Gemerkten, sonst vom Server. null: dort ist nichts Benanntes. */
    private suspend fun resolve(lat: Double, lon: Double): String? {
        synchronized(lock) {
            places.firstOrNull { haversine(it.lat, it.lon, lat, lon) <= SAME_PLACE_METERS }?.let { return it.name }
        }
        val wait = lastRequestAt + REQUEST_GAP_MS - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastRequestAt = System.currentTimeMillis()
        val name = fetch(lat, lon)
        synchronized(lock) { places.add(KnownPlace(lat, lon, name)) }
        return name
    }

    private fun fetch(lat: Double, lon: Double): String? {
        val base = settings.placeServer.value.trim().trimEnd('/')
        if (!base.startsWith("https://")) throw IOException(tr("die Server-Adresse muss mit https:// beginnen", "the server address must start with https://"))
        // Vier Nachkommastellen (rund 10 m) reichen für einen Ortsnamen; genauer wird nichts übertragen.
        val url = String.format(
            Locale.ROOT, "%s/reverse?format=jsonv2&lat=%.4f&lon=%.4f&zoom=18&addressdetails=1&layer=address,poi,natural&accept-language=%s",
            base, lat, lon, URLEncoder.encode(languages, "UTF-8"),
        )
        val connection = URL(url).openConnection() as HttpURLConnection
        val text = try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", userAgent)
            when (val code = connection.responseCode) {
                200 -> connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                403, 429 -> throw LookupRefused("HTTP $code")
                else -> throw IOException("HTTP $code")
            }
        } finally {
            connection.disconnect()
        }
        val answer = try {
            JSONObject(text)
        } catch (error: Exception) {
            throw IOException(tr("unerwartete Antwort", "unexpected answer"))
        }
        if (answer.has("error")) return null // dort kennt OpenStreetMap nichts
        val address = HashMap<String, String>()
        answer.optJSONObject("address")?.let { for (key in it.keys()) address[key] = it.optString(key) }
        val foundLat = answer.optString("lat").toDoubleOrNull() ?: lat
        val foundLon = answer.optString("lon").toDoubleOrNull() ?: lon
        return choosePlaceName(
            answer.optString("category").ifEmpty { null }, answer.optString("type").ifEmpty { null },
            answer.optString("name").ifEmpty { null }, address, haversine(lat, lon, foundLat, foundLon),
        )
    }

    // --- Datei -------------------------------------------------------------

    /** Nimmt die Namen aus einem Backup auf. Was hier schon einen Namen hat, behält ihn. */
    fun restore(text: String): Boolean {
        val before = synchronized(lock) { records.size + places.size }
        take(JSONObject(text))
        val grown = synchronized(lock) { records.size + places.size } > before
        if (grown) {
            save()
            publish()
        }
        return grown
    }

    private fun read() {
        if (!file.exists()) return
        try {
            take(JSONObject(file.readText()))
        } catch (error: Exception) {
            Log.w(TAG, "Namen unlesbar: ${error.message}")
        }
    }

    private fun take(root: JSONObject) {
        synchronized(lock) {
            fun text(o: JSONObject, key: String): String? = if (o.isNull(key)) null else o.getString(key)
            val stages = root.optJSONObject("stages") ?: JSONObject()
            for (id in stages.keys()) {
                val o = stages.getJSONObject(id)
                if (id in records) continue
                records[id] = StageRecord(
                    text(o, "custom"), text(o, "startAuto"), text(o, "endAuto"), text(o, "startManual"), text(o, "endManual"),
                    o.optBoolean("startTried"), o.optBoolean("endTried"),
                )
            }
            val list = root.optJSONArray("places") ?: JSONArray()
            for (i in 0 until list.length()) {
                val o = list.getJSONObject(i)
                val lat = o.getDouble("lat")
                val lon = o.getDouble("lon")
                if (places.none { it.lat == lat && it.lon == lon }) places.add(KnownPlace(lat, lon, text(o, "name")))
            }
        }
    }

    private fun save() {
        val root = JSONObject().put("version", 1)
        synchronized(lock) {
            val stages = JSONObject()
            for ((id, r) in records) {
                stages.put(
                    id,
                    JSONObject()
                        .put("custom", r.custom ?: JSONObject.NULL)
                        .put("startAuto", r.startAuto ?: JSONObject.NULL).put("endAuto", r.endAuto ?: JSONObject.NULL)
                        .put("startManual", r.startManual ?: JSONObject.NULL).put("endManual", r.endManual ?: JSONObject.NULL)
                        .put("startTried", r.startTried).put("endTried", r.endTried),
                )
            }
            val list = JSONArray()
            for (p in places) list.put(JSONObject().put("lat", p.lat).put("lon", p.lon).put("name", p.name ?: JSONObject.NULL))
            root.put("stages", stages).put("places", list)
            val part = File(file.path + ".part")
            part.writeText(root.toString())
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
