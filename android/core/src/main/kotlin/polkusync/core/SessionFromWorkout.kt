package polkusync.core

/* Workout der Uhr -> Session für die Anzeige. */

private fun scaled(series: Series, factor: Double, offset: Double = 0.0): Series =
    Series(series.times, DoubleArray(series.size) { series.values[it] * factor + offset })

/** Rohfeld der Uhr -> (Messgröße, Faktor, Versatz) in Anzeige-Einheiten. */
private val WATCH_CHANNELS = listOf(
    Triple("Sample.Altitude", Metric.ALTITUDE, 1.0 to 0.0),
    Triple("Sample.HR", Metric.HEART_RATE, 60.0 to 0.0), // Hz
    Triple("Sample.Speed", Metric.SPEED, 3.6 to 0.0), // m/s
    Triple("Sample.Cadence", Metric.CADENCE, 60.0 to 0.0), // Hz
    Triple("Sample.Power", Metric.POWER, 1.0 to 0.0),
    Triple("Sample.Temperature", Metric.TEMPERATURE, 1.0 to -273.15), // K
    Triple("Sample.VerticalSpeed", Metric.VERTICAL_SPEED, 60.0 to 0.0), // m/s
    Triple("Sample.GPSAltitude", Metric.GPS_ALTITUDE, 1.0 to 0.0),
    Triple("Sample.NumberOfSatellites", Metric.SATELLITES, 1.0 to 0.0),
    Triple("Sample.Satellite5BestSNR", Metric.SNR, 1.0 to 0.0),
    Triple("Sample.AbsPressure", Metric.PRESSURE, 0.01 to 0.0), // Pa
    Triple("Sample.SeaLevelPressure", Metric.SEA_PRESSURE, 0.01 to 0.0),
    Triple("Sample.BatteryCharge", Metric.BATTERY, 100.0 to 0.0), // 0..1
)

/** Fenster-Typen der Uhr, die eine Runde beschreiben: Lap, Autolap, Interval. */
private val LAP_WINDOWS = setOf(2.0, 3.0, 5.0)

fun sessionOf(workout: Workout): Session {
    val stats = LinkedHashMap<Stat, Double>()
    val computed = LinkedHashSet<Stat>()

    fun put(stat: Stat, value: Double?) {
        if (value != null && value.isFinite()) stats[stat] = value
    }

    val elapsed = workout.number("Header.Duration")
    val paused = workout.number("Header.PauseDuration")
    put(Stat.ELAPSED, elapsed)
    put(Stat.PAUSE, paused)
    put(Stat.DURATION, elapsed?.let { it - (paused ?: 0.0) })
    put(Stat.DISTANCE, workout.number("Header.Distance"))
    put(Stat.ASCENT, workout.number("Header.Ascent"))
    put(Stat.DESCENT, workout.number("Header.Descent"))
    put(Stat.ASCENT_TIME, workout.number("Header.AscentTime"))
    put(Stat.DESCENT_TIME, workout.number("Header.DescentTime"))
    put(Stat.ALT_MIN, workout.number("Header.Altitude.Min"))
    put(Stat.ALT_MAX, workout.number("Header.Altitude.Max"))
    put(Stat.ENERGY, workout.number("Header.Energy")?.let { it / 4184 }) // J -> kcal
    put(Stat.STEPS, workout.number("Header.StepCount")?.takeIf { it > 0 })
    put(Stat.RECOVERY, workout.number("Header.RecoveryTime")?.takeIf { it > 0 })
    put(Stat.TRAINING_EFFECT, workout.number("Header.PeakTrainingEffect")?.takeIf { it > 0 })
    put(Stat.EPOC, workout.number("Header.EPOC")?.takeIf { it > 0 })
    put(Stat.FEELING, workout.number("Header.Feeling")?.takeIf { it > 0 })
    put(Stat.HR_PERSONAL_MAX, workout.number("Header.Personal.MaxHR")?.let { it * 60 })

    // Zusammenfassung der Uhr; fehlt sie, aus den Messreihen der aktiven Zeit.
    fun fromWatch(stat: Stat, name: String, factor: Double = 1.0, offset: Double = 0.0): Boolean {
        val value = workout.total(name) ?: return false
        put(stat, value * factor + offset)
        return true
    }

    fun fromSamples(avg: Stat?, min: Stat?, max: Stat?, field: String, factor: Double, offset: Double = 0.0) {
        val values = workout.active(field)
        if (values.isEmpty()) return
        for ((stat, value) in listOf(avg to values.average(), min to values.min(), max to values.max())) {
            if (stat != null && stat !in stats) {
                put(stat, value * factor + offset)
                computed.add(stat)
            }
        }
    }

    fromWatch(Stat.HR_AVG, "HR.Avg", 60.0)
    fromWatch(Stat.HR_MIN, "HR.Min", 60.0)
    fromWatch(Stat.HR_MAX, "HR.Max", 60.0)
    fromSamples(Stat.HR_AVG, Stat.HR_MIN, Stat.HR_MAX, "Sample.HR", 60.0)
    fromWatch(Stat.SPEED_AVG, "Speed.Avg")
    fromWatch(Stat.SPEED_MAX, "Speed.Max")
    fromSamples(Stat.SPEED_AVG, null, Stat.SPEED_MAX, "Sample.Speed", 1.0)
    fromWatch(Stat.CADENCE_AVG, "Cadence.Avg", 60.0)
    fromWatch(Stat.CADENCE_MAX, "Cadence.Max", 60.0)
    fromSamples(Stat.CADENCE_AVG, null, Stat.CADENCE_MAX, "Sample.Cadence", 60.0)
    fromWatch(Stat.POWER_AVG, "Power.Avg")
    fromWatch(Stat.POWER_MAX, "Power.Max")
    fromSamples(Stat.POWER_AVG, null, Stat.POWER_MAX, "Sample.Power", 1.0)
    fromWatch(Stat.TEMP_AVG, "Temperature.Avg", 1.0, -273.15)
    fromWatch(Stat.TEMP_MIN, "Temperature.Min", 1.0, -273.15)
    fromWatch(Stat.TEMP_MAX, "Temperature.Max", 1.0, -273.15)
    fromSamples(Stat.TEMP_AVG, Stat.TEMP_MIN, Stat.TEMP_MAX, "Sample.Temperature", 1.0, -273.15)

    val channels = LinkedHashMap<Metric, Series>()
    for ((field, metric, scale) in WATCH_CHANNELS) {
        // Höhe mit durchgezogener Höhenkorrektur der Uhr, siehe Workout.altitude()
        val series = if (metric == Metric.ALTITUDE) workout.altitude() else workout.series(field)
        if (series.size > 0) channels[metric] = scaled(series, scale.first, scale.second)
    }
    // Ohne Trittfrequenz- oder Leistungsmesser schreibt die Uhr durchgehend 0.
    for (metric in listOf(Metric.CADENCE, Metric.POWER)) {
        if (channels[metric]?.values?.all { it == 0.0 } == true) channels.remove(metric)
    }

    val points = workout.points
    val starts = IntArray(workout.segments.size)
    var index = 0
    for ((i, segment) in workout.segments.withIndex()) {
        starts[i] = index
        index += segment.size
    }
    val fixes = Fixes(
        LongArray(points.size) { points[it].timeMs },
        DoubleArray(points.size) { points[it].lat },
        DoubleArray(points.size) { points[it].lon },
        starts,
    )

    val startMs = (workout.number("Header.DateTime") ?: 0.0).toLong()
    val endMs = startMs + ((elapsed ?: 0.0) * 1000).toLong()
    val pauses = ArrayList<Span>()
    var pausedSince: Long? = null
    for ((time, isPaused) in workout.pauseEvents) {
        if (isPaused) {
            if (pausedSince == null) pausedSince = time
        } else {
            pausedSince?.let { if (time > it) pauses.add(Span(it, time)) }
            pausedSince = null
        }
    }
    // Die Aufzeichnung endet mit einem Pause-Event; das ist keine Pause.
    pausedSince?.let { if (endMs - it > 1000) pauses.add(Span(it, endMs)) }

    // Annahme: Runden stehen als eigene Fenster in /Summary, Zeitstempel = Ende
    // der Runde. An dieser Uhr bisher nicht gesehen (beide Workouts ohne Runden).
    val laps = workout.windowTimes
        .filter { (_, window) -> window["Windows.Window.Type"] in LAP_WINDOWS }
        .map { (time, window) ->
            fun value(name: String) = window["Windows.Window.$name"] as? Double
            val duration = value("Duration")
            Lap(
                startMs = time - ((duration ?: 0.0) * 1000).toLong(),
                endMs = time,
                duration = duration,
                distance = value("Distance"),
                ascent = value("Ascent"),
                descent = value("Descent"),
                hrAvg = value("HR.Avg")?.let { it * 60 },
                speedAvg = value("Speed.Avg"),
            )
        }

    val zoneSeconds = (1..5).mapNotNull { workout.number("Header.HrZones.Zone${it}Duration") }
    val zoneLimits = (2..5).mapNotNull { workout.number("Header.HrZones.Zone${it}LowerLimit")?.let { hz -> hz * 60 } }
    val hrZones = if (zoneSeconds.size == 5 && zoneSeconds.sum() > 0) {
        HrZones(zoneSeconds, if (zoneLimits.size == 4) zoneLimits else emptyList())
    } else {
        null
    }

    val details = ArrayList<Pair<String, String>>()
    for ((time, offset) in workout.altitudeCorrections) {
        val minute = (time - startMs) / 60_000
        details.add(tr("Höhenkorrektur der Uhr", "Altitude correction by the watch") to tr("${detailText(offset)} m nach $minute min, auf die Werte davor übertragen", "${detailText(offset)} m after $minute min, applied to the values before it"))
    }
    for ((name, value) in workout.header) details.add(name to detailText(value))
    for ((name, value) in workout.totals) details.add(name to detailText(value))

    return Session(
        id = "w${workout.id}",
        source = Source.WATCH,
        startMs = startMs,
        utcOffsetMin = workout.utcOffsetMin,
        sport = watchSport(workout.number("Header.ActivityType")?.toInt()),
        stats = stats,
        computed = computed,
        fixes = fixes,
        channels = channels,
        distance = workout.series("Sample.Distance").takeIf { it.size > 0 },
        pauses = pauses,
        laps = laps,
        hrZones = hrZones,
        details = details,
    )
}

internal fun detailText(value: Any?): String = when (value) {
    null -> "–"
    is Double -> if (value == Math.rint(value) && Math.abs(value) < 1e15) value.toLong().toString() else fixed(value, 4).trimEnd('0').trimEnd('.')
    is List<*> -> tr("${value.size} Werte", "${value.size} values")
    else -> value.toString()
}
