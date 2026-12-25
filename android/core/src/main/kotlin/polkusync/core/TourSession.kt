package polkusync.core

/*
 * Eine Tour als eine einzige Aufzeichnung: Karte, Diagramme und Kennzahlen laufen über alle
 * Etappen durch, Kilometer zählen vom Start der ersten bis zum Ziel der letzten.
 *
 * Dafür rücken die Etappen auf der Zeitachse zusammen (eine Nacht dazwischen hätte sonst die
 * Breite des ganzen Diagramms). Die Messwerte selbst bleiben unverändert; [JoinedTour.realMs]
 * nennt zu jeder Stelle die wirkliche Uhrzeit.
 */

/** Abstand zweier Etappen auf der gemeinsamen Zeitachse. Länger als MAX_AGE_MS, damit kein Wert hinüberreicht. */
const val STAGE_GAP_MS = 60_000L

class JoinedStage(
    val session: Session,
    /** Tag 1, 2, … der Kalendertage mit einer Etappe. */
    val day: Int,
    /** Anfang und Ende auf der gemeinsamen Zeitachse. */
    val fromMs: Long,
    val toMs: Long,
    /** Gemeinsame Zeit minus wirkliche Zeit. */
    val shiftMs: Long,
    /** Meter der Tour am Anfang und am Ende dieser Etappe. */
    val fromMeters: Double,
    val toMeters: Double,
    /** Index des ersten Fixes dieser Etappe in der gemeinsamen Spur. */
    val firstFix: Int,
)

class JoinedTour(val session: Session, val stages: List<JoinedStage>, /** Ausgelassen, weil ohne GPS-Spur. */ val left: List<Session>) {
    fun stageAt(timeMs: Long): JoinedStage = stages.lastOrNull { it.fromMs <= timeMs } ?: stages.first()

    /** Die wirkliche Zeit zu einer Stelle der gemeinsamen Zeitachse. */
    fun realMs(timeMs: Long): Long = timeMs - stageAt(timeMs).shiftMs
}

private val SUMMED = listOf(
    Stat.DURATION, Stat.PAUSE, Stat.DISTANCE, Stat.ASCENT, Stat.DESCENT, Stat.ASCENT_TIME, Stat.DESCENT_TIME, Stat.ENERGY, Stat.STEPS,
)
private val HIGHEST = listOf(Stat.SPEED_MAX, Stat.ALT_MAX, Stat.HR_MAX, Stat.HR_PERSONAL_MAX, Stat.CADENCE_MAX, Stat.POWER_MAX, Stat.TEMP_MAX)
private val LOWEST = listOf(Stat.ALT_MIN, Stat.HR_MIN, Stat.TEMP_MIN)

/** Mittelwerte, gewichtet mit der Dauer der Etappe. */
private val AVERAGED = listOf(Stat.HR_AVG, Stat.CADENCE_AVG, Stat.POWER_AVG, Stat.TEMP_AVG)

/**
 * Kennzahlen der Tour aus denen der Etappen, nicht aus den Messreihen: Die Zahlen des Geräts
 * gelten. Trainingseffekt, EPOC, Erholung und Gefühl lassen sich nicht zusammenzählen und fehlen;
 * ebenso die Gesamtzeit, denn dazwischen liegen Nächte. Als berechnet gilt, was gemittelt ist,
 * was schon in einer Etappe berechnet war und was nicht jede Etappe gemeldet hat.
 */
fun tourStats(sessions: List<Session>): Pair<Map<Stat, Double>, Set<Stat>> {
    val stats = LinkedHashMap<Stat, Double>()
    val computed = LinkedHashSet<Stat>()
    fun take(list: List<Stat>, everyoneNeeded: Boolean, combine: (List<Double>) -> Double) {
        for (stat in list) {
            val having = sessions.filter { it.stats[stat] != null }
            if (having.isEmpty()) continue
            stats[stat] = combine(having.map { it.stats.getValue(stat) })
            if (having.any { stat in it.computed } || (everyoneNeeded && having.size < sessions.size && stat != Stat.PAUSE)) computed.add(stat)
        }
    }
    take(SUMMED, true) { it.sum() }
    take(HIGHEST, false) { it.max() }
    take(LOWEST, false) { it.min() }
    for (stat in AVERAGED) {
        val having = sessions.filter { it.stats[stat] != null && (it.stats[Stat.DURATION] ?: 0.0) > 0 }
        val weight = having.sumOf { it.stats.getValue(Stat.DURATION) }
        if (weight <= 0) continue
        stats[stat] = having.sumOf { it.stats.getValue(stat) * it.stats.getValue(Stat.DURATION) } / weight
        if (sessions.size > 1 || stat in sessions[0].computed) computed.add(stat)
    }
    val moving = sessions.filter { (it.stats[Stat.DISTANCE] ?: 0.0) > 0 && (it.stats[Stat.DURATION] ?: 0.0) > 0 }
    if (moving.isNotEmpty()) {
        stats[Stat.SPEED_AVG] = moving.sumOf { it.stats.getValue(Stat.DISTANCE) } / moving.sumOf { it.stats.getValue(Stat.DURATION) }
        computed.add(Stat.SPEED_AVG)
    }
    return stats to computed
}

private fun tourSport(sessions: List<Session>): Sport {
    val sports = sessions.map { it.sport }.distinct()
    if (sports.size == 1) return sports[0]
    val groups = sports.map { it.group }.distinct()
    return Sport("Tour", "Tour", if (groups.size == 1) groups[0] else SportGroup.OTHER)
}

/** Null, wenn keine der Aufzeichnungen eine GPS-Spur hat. */
fun joinTour(sessions: List<Session>): JoinedTour? {
    val (used, left) = sessions.sortedBy { it.startMs }.partition { it.fixes.size >= 2 }
    if (used.isEmpty()) return null
    val dates = used.map { Math.floorDiv(it.startMs + it.utcOffsetMin * 60_000L, 86_400_000L) }
    val dayOf = dates.distinct().withIndex().associate { it.value to it.index + 1 }

    val stages = ArrayList<JoinedStage>()
    val pauses = ArrayList<Span>()
    val distanceTimes = ArrayList<Long>()
    val distanceValues = ArrayList<Double>()
    val count = used.sumOf { it.fixes.size }
    val fixTimes = LongArray(count)
    val lat = DoubleArray(count)
    val lon = DoubleArray(count)
    val starts = ArrayList<Int>()
    var fix = 0
    var meters = 0.0
    var end = 0L
    for ((i, session) in used.withIndex()) {
        // Einzelne Reihen beginnen oder enden etwas neben den gemeldeten Zeiten: die äußersten gelten.
        val series = session.channels.values.filter { it.size > 0 }
        val first = (series.map { it.times.first() } + session.fixes.timeMs.first() + session.startMs).min()
        val last = (series.map { it.times.last() } + session.fixes.timeMs.last() + session.endMs).max()
        val shift = if (i == 0) 0L else end + STAGE_GAP_MS - first
        if (i > 0) pauses.add(Span(end + 1, first + shift))
        for (pause in session.pauses) pauses.add(Span(pause.startMs + shift, pause.endMs + shift))

        val own = session.distance?.takeIf { it.size > 0 }
        val times = own?.times ?: session.fixes.timeMs
        val values = own?.values ?: session.fixes.along
        distanceTimes.add(first + shift); distanceValues.add(meters)
        for (k in times.indices) {
            distanceTimes.add((times[k] + shift).coerceIn(first + shift, last + shift)); distanceValues.add(meters + values[k])
        }
        val until = meters + values.last()
        distanceTimes.add(last + shift); distanceValues.add(until)

        for (start in session.fixes.segmentStarts) if (start in 1 until session.fixes.size) starts.add(fix + start)
        starts.add(fix)
        stages.add(JoinedStage(session, dayOf.getValue(dates[i]), first + shift, last + shift, shift, meters, until, fix))
        for (k in 0 until session.fixes.size) {
            fixTimes[fix] = session.fixes.timeMs[k] + shift
            lat[fix] = session.fixes.lat[k]
            lon[fix] = session.fixes.lon[k]
            fix++
        }
        meters = until
        end = last + shift
    }

    val channels = LinkedHashMap<Metric, Series>()
    for (metric in Metric.entries) {
        val having = stages.filter { (it.session.channels[metric]?.size ?: 0) > 0 }
        if (having.isEmpty()) continue
        val times = LongArray(having.sumOf { it.session.channels.getValue(metric).size })
        val values = DoubleArray(times.size)
        var n = 0
        for (stage in having) {
            val series = stage.session.channels.getValue(metric)
            for (k in 0 until series.size) {
                times[n] = series.times[k] + stage.shiftMs
                values[n++] = series.values[k]
            }
        }
        channels[metric] = Series(times, values)
    }

    val (stats, computed) = tourStats(used)
    val zones = used.mapNotNull { it.hrZones }.filter { it.seconds.size == 5 }
    val joined = Session(
        id = "tour-" + used.joinToString("-") { it.id }, source = used[0].source, startMs = stages[0].fromMs, utcOffsetMin = used[0].utcOffsetMin,
        sport = tourSport(used), stats = stats, computed = computed,
        fixes = Fixes(fixTimes, lat, lon, starts.sorted().toIntArray()),
        channels = channels, distance = Series(distanceTimes.toLongArray(), distanceValues.toDoubleArray()),
        pauses = pauses.sortedBy { it.startMs }, laps = emptyList(),
        hrZones = if (zones.isEmpty()) null else HrZones(
            List(5) { z -> zones.sumOf { it.seconds[z] } },
            zones.map { it.lowerLimits }.distinct().singleOrNull() ?: emptyList(),
        ),
        details = emptyList(),
    )
    return JoinedTour(joined, stages, left)
}

/** Zeit und Höhe des höchsten Punkts; null ohne Höhenreihe. */
fun summitOf(session: Session): Pair<Long, Double>? {
    val altitude = session.channels[Metric.ALTITUDE]?.takeIf { it.size > 0 } ?: return null
    var best = 0
    for (i in 1 until altitude.size) if (altitude.values[i] > altitude.values[best]) best = i
    return altitude.times[best] to altitude.values[best]
}
