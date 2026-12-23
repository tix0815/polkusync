package polkusync.core

/* FIT-Aktivitätsdatei -> Session für die Anzeige. Feldnummern laut FIT-Profil (Garmin-SDK). */

private const val FILE_ID = 0
private const val SESSION = 18
private const val LAP = 19
private const val RECORD = 20
private const val EVENT = 21
private const val ACTIVITY = 34

private const val SEMICIRCLE_DEGREES = 180.0 / 2147483648.0

private fun unixMs(fitSeconds: Long): Long = (fitSeconds + FIT_EPOCH_OFFSET) * 1000

/** Höhe: (Rohwert / 5) - 500 m. */
private fun altitude(raw: Double?): Double? = raw?.let { it / 5 - 500 }

private class Column {
    val times = ArrayList<Long>()
    val values = ArrayList<Double>()

    fun add(time: Long, value: Double?) {
        if (value == null) return
        times.add(time)
        values.add(value)
    }

    fun series(): Series? =
        if (times.isEmpty()) null else Series(LongArray(times.size) { times[it] }, DoubleArray(values.size) { values[it] })
}

/** Namen der session-Felder für die Liste "Alle Werte". */
private val SESSION_NAMES = mapOf(
    253 to "timestamp", 2 to "start_time", 5 to "sport", 6 to "sub_sport",
    7 to "total_elapsed_time [ms]", 8 to "total_timer_time [ms]", 9 to "total_distance [cm]",
    10 to "total_cycles", 11 to "total_calories [kcal]", 14 to "avg_speed [mm/s]", 15 to "max_speed [mm/s]",
    16 to "avg_heart_rate", 17 to "max_heart_rate", 64 to "min_heart_rate", 18 to "avg_cadence", 19 to "max_cadence",
    20 to "avg_power", 21 to "max_power", 22 to "total_ascent [m]", 23 to "total_descent [m]",
    24 to "total_training_effect [x10]", 25 to "first_lap_index", 26 to "num_laps",
    49 to "avg_altitude [raw]", 50 to "max_altitude [raw]", 71 to "min_altitude [raw]",
    57 to "avg_temperature", 58 to "max_temperature", 150 to "min_temperature", 59 to "total_moving_time [ms]",
    65 to "time_in_hr_zone [ms]", 124 to "enhanced_avg_speed [mm/s]", 125 to "enhanced_max_speed [mm/s]",
    126 to "enhanced_avg_altitude [raw]", 127 to "enhanced_min_altitude [raw]", 128 to "enhanced_max_altitude [raw]",
)

private val MANUFACTURERS = mapOf(1L to "Garmin", 23L to "Suunto", 32L to "Wahoo", 69L to "Stages", 123L to "Polar", 265L to "Strava", 294L to "Coros")

/**
 * @param id Kennung der Aufzeichnung in der App
 * @param fallbackOffsetMin Zeitzone in Minuten für einen UTC-Zeitpunkt, falls die Datei keine Ortszeit nennt
 */
fun sessionOfFit(id: String, data: ByteArray, fallbackOffsetMin: (Long) -> Int = { 0 }): Session {
    val file = readFit(data)
    val messages = file.messages
    val fileType = messages.firstOrNull { it.number == FILE_ID }?.long(0)
    if (fileType != null && fileType != 4L) throw FitException(tr("keine Aufzeichnung (FIT-Dateityp $fileType)", "not a recording (FIT file type $fileType)"))
    val records = messages.filter { it.number == RECORD && it.long(FIT_TIMESTAMP) != null }
        .sortedBy { it.long(FIT_TIMESTAMP) }
    val sessions = messages.filter { it.number == SESSION }
    if (records.isEmpty() && sessions.isEmpty()) throw FitException(tr("FIT-Datei ohne Aufzeichnung", "FIT file without a recording"))

    // Pausen aus den Timer-Events: stop bzw. stop_all bis zum nächsten start.
    val pauses = ArrayList<Span>()
    var stoppedAt: Long? = null
    for (event in messages.filter { it.number == EVENT && it.long(0) == 0L }.sortedBy { it.long(FIT_TIMESTAMP) ?: 0 }) {
        val time = unixMs(event.long(FIT_TIMESTAMP) ?: continue)
        when (event.long(1)) {
            0L -> {
                stoppedAt?.let { if (time > it) pauses.add(Span(it, time)) }
                stoppedAt = null
            }
            1L, 4L -> if (stoppedAt == null) stoppedAt = time
        }
    }

    val columns = LinkedHashMap<Metric, Column>()
    fun column(metric: Metric) = columns.getOrPut(metric) { Column() }
    val distance = Column()
    val fixTimes = ArrayList<Long>()
    val fixLat = ArrayList<Double>()
    val fixLon = ArrayList<Double>()
    val segmentStarts = ArrayList<Int>()
    var pauseIndex = 0
    for (record in records) {
        val time = unixMs(record.long(FIT_TIMESTAMP)!!)
        column(Metric.ALTITUDE).add(time, altitude(record.double(78) ?: record.double(2)))
        column(Metric.HEART_RATE).add(time, record.double(3))
        column(Metric.SPEED).add(time, (record.double(73) ?: record.double(6))?.let { it / 1000 * 3.6 })
        column(Metric.CADENCE).add(time, record.double(4)?.let { it + (record.double(53) ?: 0.0) / 128 })
        column(Metric.POWER).add(time, record.double(7))
        column(Metric.TEMPERATURE).add(time, record.double(13))
        column(Metric.VERTICAL_SPEED).add(time, record.double(32)?.let { it / 1000 * 60 })
        distance.add(time, record.double(5)?.let { it / 100 })
        val lat = record.double(0)
        val lon = record.double(1)
        if (lat != null && lon != null) {
            var crossed = fixTimes.isEmpty()
            while (pauseIndex < pauses.size && pauses[pauseIndex].startMs < time) {
                crossed = true
                pauseIndex++
            }
            if (crossed) segmentStarts.add(fixTimes.size)
            fixTimes.add(time)
            fixLat.add(lat * SEMICIRCLE_DEGREES)
            fixLon.add(lon * SEMICIRCLE_DEGREES)
        }
    }
    val fixes = Fixes(
        LongArray(fixTimes.size) { fixTimes[it] },
        DoubleArray(fixLat.size) { fixLat[it] },
        DoubleArray(fixLon.size) { fixLon[it] },
        segmentStarts.toIntArray(),
    )
    val channels = LinkedHashMap<Metric, Series>()
    for ((metric, column) in columns) column.series()?.let { channels[metric] = it }
    for (metric in listOf(Metric.CADENCE, Metric.POWER)) {
        if (channels[metric]?.values?.all { it == 0.0 } == true) channels.remove(metric)
    }

    val stats = LinkedHashMap<Stat, Double>()
    val computed = LinkedHashSet<Stat>()
    fun put(stat: Stat, value: Double?) {
        if (value != null && value.isFinite()) stats[stat] = value
    }

    fun compute(stat: Stat, value: Double?) {
        if (stat !in stats && value != null && value.isFinite()) {
            stats[stat] = value
            computed.add(stat)
        }
    }

    val first = sessions.firstOrNull()
    if (sessions.size == 1 && first != null) {
        put(Stat.ELAPSED, first.double(7)?.let { it / 1000 })
        put(Stat.DURATION, first.double(8)?.let { it / 1000 })
        put(Stat.DISTANCE, first.double(9)?.let { it / 100 })
        put(Stat.ENERGY, first.double(11))
        put(Stat.SPEED_AVG, (first.double(124) ?: first.double(14))?.let { it / 1000 })
        put(Stat.SPEED_MAX, (first.double(125) ?: first.double(15))?.let { it / 1000 })
        put(Stat.HR_AVG, first.double(16))
        put(Stat.HR_MAX, first.double(17))
        put(Stat.HR_MIN, first.double(64))
        put(Stat.CADENCE_AVG, first.double(18))
        put(Stat.CADENCE_MAX, first.double(19))
        put(Stat.POWER_AVG, first.double(20))
        put(Stat.POWER_MAX, first.double(21))
        put(Stat.ASCENT, first.double(22))
        put(Stat.DESCENT, first.double(23))
        put(Stat.TRAINING_EFFECT, first.double(24)?.let { it / 10 })
        put(Stat.TEMP_AVG, first.double(57))
        put(Stat.TEMP_MAX, first.double(58))
        put(Stat.TEMP_MIN, first.double(150))
        put(Stat.ALT_MAX, altitude(first.double(128) ?: first.double(50)))
        put(Stat.ALT_MIN, altitude(first.double(127) ?: first.double(71)))
    } else if (sessions.size > 1) {
        // Mehrere Abschnitte (Multisport): nur was sich addieren lässt.
        fun sum(field: Int, divisor: Double) = sessions.mapNotNull { it.double(field) }.takeIf { it.isNotEmpty() }?.sum()?.let { it / divisor }
        put(Stat.ELAPSED, sum(7, 1000.0))
        put(Stat.DURATION, sum(8, 1000.0))
        put(Stat.DISTANCE, sum(9, 100.0))
        put(Stat.ENERGY, sum(11, 1.0))
        put(Stat.ASCENT, sum(22, 1.0))
        put(Stat.DESCENT, sum(23, 1.0))
    }

    val firstTime = records.firstOrNull()?.long(FIT_TIMESTAMP)?.let { unixMs(it) }
    val lastTime = records.lastOrNull()?.long(FIT_TIMESTAMP)?.let { unixMs(it) }
    val startMs = first?.long(2)?.let { unixMs(it) } ?: firstTime
        ?: throw FitException(tr("FIT-Datei ohne Startzeit", "FIT file without a start time"))

    // Was die Datei nicht nennt, aus den Messreihen.
    if (firstTime != null && lastTime != null) {
        compute(Stat.ELAPSED, (lastTime - startMs) / 1000.0)
    }
    val elapsed = stats[Stat.ELAPSED]
    val pausedSeconds = pauses.sumOf { it.seconds }
    compute(Stat.DURATION, elapsed?.let { maxOf(0.0, it - pausedSeconds) })
    val duration = stats[Stat.DURATION]
    if (elapsed != null && duration != null && elapsed - duration >= 0.5) put(Stat.PAUSE, elapsed - duration)
    val distanceSeries = distance.series()
    compute(Stat.DISTANCE, distanceSeries?.values?.last() ?: fixes.takeIf { it.size > 1 }?.along?.last())

    fun active(metric: Metric): List<Double> {
        val series = channels[metric] ?: return emptyList()
        return (0 until series.size).filter { i -> pauses.none { series.times[i] >= it.startMs && series.times[i] < it.endMs } }
            .map { series.values[it] }
    }
    active(Metric.HEART_RATE).takeIf { it.isNotEmpty() }?.let {
        compute(Stat.HR_AVG, it.average()); compute(Stat.HR_MIN, it.min()); compute(Stat.HR_MAX, it.max())
    }
    active(Metric.SPEED).takeIf { it.isNotEmpty() }?.let { compute(Stat.SPEED_MAX, it.max() / 3.6) }
    val total = stats[Stat.DISTANCE]
    if (total != null && duration != null && duration > 0) compute(Stat.SPEED_AVG, total / duration)
    active(Metric.CADENCE).takeIf { it.isNotEmpty() }?.let {
        compute(Stat.CADENCE_AVG, it.average()); compute(Stat.CADENCE_MAX, it.max())
    }
    active(Metric.POWER).takeIf { it.isNotEmpty() }?.let {
        compute(Stat.POWER_AVG, it.average()); compute(Stat.POWER_MAX, it.max())
    }
    active(Metric.TEMPERATURE).takeIf { it.isNotEmpty() }?.let {
        compute(Stat.TEMP_AVG, it.average()); compute(Stat.TEMP_MIN, it.min()); compute(Stat.TEMP_MAX, it.max())
    }
    channels[Metric.ALTITUDE]?.let { series ->
        compute(Stat.ALT_MIN, series.values.min())
        compute(Stat.ALT_MAX, series.values.max())
        val climbed = climb(series, pauses, series.times.first(), series.times.last())
        compute(Stat.ASCENT, climbed.ascent)
        compute(Stat.DESCENT, climbed.descent)
    }

    val laps = messages.filter { it.number == LAP }.mapNotNull { lap ->
        val end = lap.long(FIT_TIMESTAMP)?.let { unixMs(it) } ?: return@mapNotNull null
        val start = lap.long(2)?.let { unixMs(it) } ?: return@mapNotNull null
        Lap(
            startMs = start,
            endMs = end,
            duration = lap.double(8)?.let { it / 1000 },
            distance = lap.double(9)?.let { it / 100 },
            ascent = lap.double(21),
            descent = lap.double(22),
            hrAvg = lap.double(15),
            speedAvg = (lap.double(110) ?: lap.double(13))?.let { it / 1000 },
        )
    }.sortedBy { it.startMs }

    // Zonenzeiten: nur wenn es genau fünf sind; andere Hersteller zählen eine Zone 0 mit.
    val zoneSeconds = first?.list(65)?.map { it.toDouble() / 1000 } ?: emptyList()
    val hrZones = if (zoneSeconds.size == 5 && zoneSeconds.sum() > 0) HrZones(zoneSeconds, emptyList()) else null

    // Ortszeit: activity.local_timestamp minus activity.timestamp.
    val activity = messages.lastOrNull { it.number == ACTIVITY }
    val local = activity?.long(5)
    val utc = activity?.long(FIT_TIMESTAMP)
    val offsetMin = if (local != null && utc != null && Math.abs(local - utc) <= 16 * 3600) {
        Math.round((local - utc) / 900.0).toInt() * 15
    } else {
        fallbackOffsetMin(startMs)
    }

    val details = ArrayList<Pair<String, String>>()
    messages.firstOrNull { it.number == FILE_ID }?.let { id ->
        id.long(1)?.let { details.add(tr("Hersteller", "Manufacturer") to (MANUFACTURERS[it] ?: tr("Nr. $it", "No. $it"))) }
        (id.fields[8] as? String)?.let { details.add(tr("Gerät", "Device") to it) }
        id.long(2)?.let { details.add(tr("Produkt-Nr.", "Product no.") to it.toString()) }
    }
    details.add(tr("FIT-Nachrichten", "FIT messages") to messages.size.toString())
    details.add("Records" to records.size.toString())
    if (!file.intact) details.add(tr("Datei", "File") to tr("Prüfsumme falsch oder abgeschnitten", "Checksum wrong or file truncated"))
    for ((index, session) in sessions.withIndex()) {
        val prefix = if (sessions.size > 1) "session ${index + 1}: " else "session: "
        for ((number, value) in session.fields.toSortedMap()) {
            val text = if (value is Number) detailText(value.toDouble()) else detailText(value)
            details.add(prefix + (SESSION_NAMES[number] ?: tr("Feld $number", "Field $number")) to text)
        }
    }

    return Session(
        id = id,
        source = Source.FIT,
        startMs = startMs,
        utcOffsetMin = offsetMin,
        sport = if (sessions.size > 1) Sport("Multisport", "Multisport", SportGroup.OTHER) else fitSport(first?.long(5)?.toInt(), first?.long(6)?.toInt()),
        stats = stats,
        computed = computed,
        fixes = fixes,
        channels = channels,
        distance = distanceSeries,
        pauses = pauses,
        laps = if (laps.size > 1) laps else emptyList(),
        hrZones = hrZones,
        details = details,
    )
}
