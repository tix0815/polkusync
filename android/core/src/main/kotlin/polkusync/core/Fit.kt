package polkusync.core

import java.io.ByteArrayOutputStream

/*
 * FIT-Aktivitätsdatei aus einem Workout. Übertragen aus src/suunto/fit.py (Aufbau und
 * Feldnummern nach ref/harbour-suuntosync, MIT). Die Ausgabe ist bytegleich mit der
 * des Python-Codes; das prüfen die Tests.
 */

private const val FIT_EPOCH = 631065600L // 1989-12-31T00:00:00Z in Unix-Sekunden

private class BaseType(val code: Int, val size: Int, val invalid: Long, val low: Double, val high: Double)

private val ENUM = BaseType(0x00, 1, 0xFF, 0.0, 254.0)
private val SINT8 = BaseType(0x01, 1, 0x7F, -127.0, 126.0)
private val UINT8 = BaseType(0x02, 1, 0xFF, 0.0, 254.0)
private val UINT16 = BaseType(0x84, 2, 0xFFFF, 0.0, 65534.0)
private val SINT32 = BaseType(0x85, 4, 0x7FFFFFFF, -2147483647.0, 2147483646.0)
private val UINT32 = BaseType(0x86, 4, 0xFFFFFFFFL, 0.0, 4294967294.0)
private val UINT32Z = BaseType(0x8C, 4, 0, 1.0, 4294967295.0)

/** Header.ActivityType der Uhr -> (FIT sport, sub_sport). Unbekanntes wird "generic". */
private val SPORTS = mapOf(
    3 to (1 to 0), 82 to (1 to 3), 93 to (1 to 1), // Laufen, Trail, Laufband
    4 to (2 to 0), 17 to (2 to 6), 5 to (2 to 8), 7 to (2 to 46), 107 to (2 to 11), 108 to (2 to 12), 105 to (2 to 28), // Rad
    12 to (11 to 0), 96 to (17 to 0), 6 to (5 to 0), 15 to (15 to 0), 22 to (12 to 0), 20 to (13 to 0), 18 to (10 to 0),
)

private val CRC_TABLE = intArrayOf(
    0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
    0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400,
)

internal fun fitCrc16(data: ByteArray): Int {
    var crc = 0
    for (byte in data) {
        val b = byte.toInt() and 0xFF
        crc = ((crc shr 4) and 0x0FFF) xor CRC_TABLE[crc and 0x0F] xor CRC_TABLE[b and 0x0F]
        crc = ((crc shr 4) and 0x0FFF) xor CRC_TABLE[crc and 0x0F] xor CRC_TABLE[(b shr 4) and 0x0F]
    }
    return crc
}

/** Eine Nachrichtenart mit fester Feldliste: (Feldnummer, Basistyp). */
private class Message(private val local: Int, globalNumber: Int, private val fields: List<Pair<Int, BaseType>>) {
    val definition: ByteArray = ByteArrayOutputStream().apply {
        write(0x40 or local)
        write(0)
        write(0)
        write(le16(globalNumber))
        write(fields.size)
        for ((number, base) in fields) {
            write(number)
            write(base.size)
            write(base.code)
        }
    }.toByteArray()

    /** Fehlende oder nicht darstellbare Werte werden zum Ungültig-Wert des Typs. */
    fun data(vararg values: Double?): ByteArray {
        require(values.size == fields.size) { "${values.size} Werte für ${fields.size} Felder" }
        val out = ByteArrayOutputStream()
        out.write(local)
        for ((i, field) in fields.withIndex()) {
            val base = field.second
            val rounded = values[i]?.let { pyRound(it) }
            val raw = if (rounded != null && rounded >= base.low && rounded <= base.high) rounded.toLong() else base.invalid
            for (shift in 0 until base.size) out.write((raw shr (8 * shift)).toInt() and 0xFF)
        }
        return out.toByteArray()
    }
}

private val FILE_ID = Message(0, 0, listOf(0 to ENUM, 1 to UINT16, 2 to UINT16, 3 to UINT32Z, 4 to UINT32))
private val EVENT = Message(1, 21, listOf(253 to UINT32, 0 to ENUM, 1 to ENUM))
private val RECORD = Message(
    2, 20,
    listOf(
        253 to UINT32, // timestamp
        0 to SINT32, 1 to SINT32, // position_lat, position_long (Halbkreise)
        2 to UINT16, // altitude: (m + 500) * 5
        5 to UINT32, // distance: m * 100
        6 to UINT16, // speed: m/s * 1000
        3 to UINT8, 4 to UINT8, // heart_rate, cadence
        7 to UINT16, // power
        13 to SINT8, // temperature °C
    ),
)
private val LAP = Message(
    3, 19,
    listOf(
        253 to UINT32, 2 to UINT32, // timestamp (Ende), start_time
        7 to UINT32, 8 to UINT32, 9 to UINT32, // elapsed*1000, timer*1000, distance*100
        11 to UINT16, 13 to UINT16, 14 to UINT16, // calories, avg_speed*1000, max_speed*1000
        15 to UINT8, 16 to UINT8, 17 to UINT8, // avg_hr, max_hr, avg_cadence
        21 to UINT16, 22 to UINT16, // total_ascent, total_descent
    ),
)
private val SESSION = Message(
    4, 18,
    listOf(
        253 to UINT32, 2 to UINT32, // timestamp (Ende), start_time
        5 to ENUM, 6 to ENUM, // sport, sub_sport
        7 to UINT32, 8 to UINT32, 9 to UINT32, // elapsed*1000, timer*1000, distance*100
        11 to UINT16, 14 to UINT16, 15 to UINT16, // calories, avg_speed*1000, max_speed*1000
        16 to UINT8, 17 to UINT8, 18 to UINT8, 19 to UINT8, // avg_hr, max_hr, avg_cad, max_cad
        22 to UINT16, 23 to UINT16, // total_ascent, total_descent (Lap zählt hier 21/22)
        3 to SINT32, 4 to SINT32, // start_position_lat/long
        50 to UINT16, 71 to UINT16, // max_altitude, min_altitude
        57 to SINT8, // avg_temperature
        25 to UINT16, 26 to UINT16, // first_lap_index, num_laps
        64 to UINT8, // min_heart_rate
        24 to UINT8, // total_training_effect * 10
    ),
)
private val ACTIVITY = Message(
    5, 34,
    listOf(
        253 to UINT32, 0 to UINT32, 1 to UINT16, // timestamp, total_timer_time*1000, num_sessions
        2 to ENUM, 3 to ENUM, 4 to ENUM, // type, event, event_type
        5 to UINT32, // local_timestamp
    ),
)

private const val TIMER = 0.0
private const val START = 0.0
private const val STOP_ALL = 4.0

/** Wie Pythons int(x) - FIT_EPOCH: Nachkommastellen abschneiden. */
private fun fitTime(unixSeconds: Double): Double = (unixSeconds.toLong() - FIT_EPOCH).toDouble()

private fun fitTime(unixSeconds: Long): Double = (unixSeconds - FIT_EPOCH).toDouble()

private const val SEMICIRCLES = 2147483648.0 / 180

private fun semicircles(degrees: Double?): Double? = degrees?.let { it * SEMICIRCLES }

private fun scaled(value: Double?, scale: Double, offset: Double = 0.0): Double? = value?.let { (it + offset) * scale }

private class Item(val second: Long, val order: Int, val data: ByteArray)

private class Row {
    var distance: Double? = null
    var speed: Double? = null
    var altitude: Double? = null
    var temperature: Double? = null
    var cadence: Double? = null
    var power: Double? = null
    var lat: Double? = null
    var lon: Double? = null
}

fun encodeFit(workout: Workout): ByteArray {
    val startMs = workout.number("Header.DateTime") ?: throw IllegalArgumentException("Workout ohne Startzeit")
    val start = startMs / 1000
    val elapsed = workout.number("Header.Duration") ?: 0.0
    val timer = workout.duration
    val distance = workout.number("Header.Distance")

    // Ein Record je Sekunde: die Sensorwerte der Uhr kommen im Sekundentakt,
    // GPS seltener. Position steht nur in Sekunden mit echtem Fix.
    val rows = LinkedHashMap<Long, Row>()
    fun row(timeMs: Long): Row = rows.getOrPut(Math.floorDiv(timeMs, 1000L)) { Row() }
    fun fill(name: String, set: Row.(Double) -> Unit) {
        // Höhe mit durchgezogener Höhenkorrektur der Uhr, siehe Workout.altitude()
        val series = if (name == "Altitude") workout.altitude() else workout.series("Sample.$name")
        for (i in 0 until series.size) row(series.times[i]).set(series.values[i])
    }
    fill("Distance") { this.distance = it }
    fill("Speed") { this.speed = it }
    fill("Altitude") { this.altitude = it }
    fill("Temperature") { this.temperature = it }
    fill("Cadence") { this.cadence = it }
    fill("Power") { this.power = it }
    val points = workout.points
    for (point in points) {
        val r = row(point.timeMs)
        r.lat = point.lat
        r.lon = point.lon
    }
    // Der Puls läuft in Pausen weiter; diese Sekunden bleiben als Records
    // erhalten (nur Puls), die Timer-Events markieren die Pause.
    val hr = workout.series("Sample.HR")
    for (time in hr.times) row(time)

    fun heartRate(second: Long): Double? {
        val at = second * 1000 + 999
        val i = hr.lastAtOrBefore(at)
        return if (i >= 0 && at - hr.times[i] <= MAX_AGE_MS) hr.values[i] * 60 else null
    }

    val items = ArrayList<Item>()
    items.add(Item(start.toLong(), 0, EVENT.data(fitTime(start), TIMER, START)))
    var paused = false
    for ((timeMs, state) in workout.pauseEvents) {
        paused = state
        val second = Math.floorDiv(timeMs, 1000L)
        items.add(Item(second, if (paused) 2 else 0, EVENT.data(fitTime(second), TIMER, if (paused) STOP_ALL else START)))
    }
    for ((second, r) in rows) {
        items.add(
            Item(
                second, 1,
                RECORD.data(
                    fitTime(second),
                    semicircles(r.lat), semicircles(r.lon),
                    scaled(r.altitude, 5.0, 500.0),
                    scaled(r.distance, 100.0),
                    scaled(r.speed, 1000.0),
                    heartRate(second),
                    r.cadence?.let { it * 60 },
                    r.power,
                    r.temperature?.let { it - 273.15 },
                ),
            )
        )
    }
    items.sortWith(compareBy<Item> { it.second }.thenBy { it.order })
    val end = maxOf(items.last().second, (start + elapsed).toLong())
    if (!paused) items.add(Item(end, 2, EVENT.data(fitTime(end), TIMER, STOP_ALL)))

    // Kennzahlen: die Zusammenfassung der Uhr (das zeigt auch die Suunto-App).
    // Fehlt dort ein Wert, wird er aus den Messreihen der aktiven Zeit berechnet.
    val bpm = workout.active("Sample.HR").map { it * 60 }
    val rpm = workout.active("Sample.Cadence").map { it * 60 }
    val speeds = workout.series("Sample.Speed").values
    val temps = workout.series("Sample.Temperature").values.toList()
    val sport = SPORTS[workout.number("Header.ActivityType")?.toInt()] ?: (0 to 0)
    val calories = scaled(workout.number("Header.Energy"), 1.0 / 4184)
    val avgSpeed = scaled(
        workout.total("Speed.Avg") ?: if (distance != null && distance != 0.0 && timer != 0.0) distance / timer else null,
        1000.0,
    )
    val maxSpeed = scaled(workout.total("Speed.Max") ?: speeds.maxOrNull(), 1000.0)
    val avgHr = workout.total("HR.Avg", 60.0) ?: pyMean(bpm)
    val maxHr = workout.total("HR.Max", 60.0) ?: bpm.maxOrNull()
    val minHr = workout.total("HR.Min", 60.0) ?: bpm.minOrNull()
    val avgCadence = workout.total("Cadence.Avg", 60.0) ?: pyMean(rpm)
    val maxCadence = workout.total("Cadence.Max", 60.0) ?: rpm.maxOrNull()
    val ascent = workout.number("Header.Ascent")
    val descent = workout.number("Header.Descent")
    val avgTemp = (workout.total("Temperature.Avg") ?: pyMean(temps))?.let { it - 273.15 }

    val body = ByteArrayOutputStream()
    body.write(FILE_ID.definition)
    body.write(FILE_ID.data(4.0, 23.0, null, null, fitTime(start))) // activity, Suunto
    body.write(EVENT.definition)
    body.write(RECORD.definition)
    for (item in items) body.write(item.data)
    body.write(LAP.definition)
    body.write(
        LAP.data(
            fitTime(end), fitTime(start), elapsed * 1000, timer * 1000, scaled(distance, 100.0),
            calories, avgSpeed, maxSpeed, avgHr, maxHr, avgCadence, ascent, descent,
        )
    )
    body.write(SESSION.definition)
    body.write(
        SESSION.data(
            fitTime(end), fitTime(start), sport.first.toDouble(), sport.second.toDouble(),
            elapsed * 1000, timer * 1000, scaled(distance, 100.0),
            calories, avgSpeed, maxSpeed, avgHr, maxHr, avgCadence, maxCadence,
            ascent, descent,
            semicircles(points.firstOrNull()?.lat), semicircles(points.firstOrNull()?.lon),
            scaled(workout.number("Header.Altitude.Max"), 5.0, 500.0),
            scaled(workout.number("Header.Altitude.Min"), 5.0, 500.0),
            avgTemp, 0.0, 1.0,
            minHr, scaled(workout.number("Header.PeakTrainingEffect"), 10.0),
        )
    )
    body.write(ACTIVITY.definition)
    body.write(
        ACTIVITY.data(
            fitTime(end), timer * 1000, 1.0, 0.0, 26.0, 1.0, fitTime(end) + workout.utcOffsetMin * 60,
        )
    ) // manual, event activity/stop

    val out = ByteArrayOutputStream()
    out.write(14)
    out.write(0x20)
    out.write(le16(2140))
    out.write(le32(body.size().toLong()))
    out.write(".FIT".toByteArray(Charsets.US_ASCII))
    out.write(le16(fitCrc16(out.toByteArray())))
    out.write(body.toByteArray())
    out.write(le16(fitCrc16(out.toByteArray())))
    return out.toByteArray()
}
