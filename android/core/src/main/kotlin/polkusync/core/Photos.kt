package polkusync.core

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.math.abs

/*
 * Fotos aus dem Konto-Export der Suunto-App. Sie tragen keine Aufnahmedaten und keinen Verweis auf
 * ein Workout; nur der Dateiname enthält eine Zeit (docs/protocol-notes.md, Abschnitt 14). Daraus
 * wird hier eine Zuordnung, wenn sie eindeutig ist, sonst ein Vorschlag, den der Nutzer bestätigt.
 */

private val PHOTO_NAME = Regex("""\+?(\d{4,6})-(\d\d)-(\d\d)[_T ](\d\d)[.:](\d\d)[.:](\d\d)(\.\d+)?\.[A-Za-z]+""")
private const val HOUR_MS = 3_600_000L

/** Früher gab es keine Uhr, deren Workouts in einem solchen Archiv liegen. */
private val EARLIEST_MS = LocalDate.of(2005, 1, 1).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()

/**
 * Die Zeit aus dem Dateinamen eines Archivfotos, als UTC gelesen (Annahme), oder null, wenn sie
 * nicht stimmen kann. Manche Namen stehen im Januar 1970, weil Sekunden als Millisekunden gelesen
 * wurden; das lässt sich auf rund eine Viertelstunde genau zurückrechnen.
 */
fun photoTime(name: String, nowMs: Long): Long? {
    val match = PHOTO_NAME.matchEntire(name.substringAfterLast('/')) ?: return null
    val (year, month, day, hour, minute, second) = match.destructured
    val seconds = try {
        LocalDateTime.of(year.toInt(), month.toInt(), day.toInt(), hour.toInt(), minute.toInt(), second.toInt()).toEpochSecond(ZoneOffset.UTC)
    } catch (error: DateTimeException) {
        return null
    }
    val plausible = EARLIEST_MS..nowMs + 24 * HOUR_MS
    val asWritten = seconds * 1000
    return listOf(asWritten, asWritten * 1000).firstOrNull { it in plausible }
}

/** Was für den Vorschlag von einem Workout gebraucht wird. */
class WorkoutTime(val id: String, val startMs: Long, val durationMs: Long, val utcOffsetMin: Int)

/** @param sure eindeutig genug, um ohne Rückfrage zuzuordnen */
class PhotoMatch(val workout: WorkoutTime, val sure: Boolean)

/**
 * Das Workout, zu dem ein Foto mit dieser Zeit am ehesten gehört, oder null. Die Zeit ist oft die
 * des Hochladens am selben Abend. Eindeutig ist ein Workout, das gerade lief, und das einzige
 * eines Tages, wenn das Foto danach kam. Nur ein Vorschlag sind: das letzte von mehreren am selben
 * Tag, ein späteres am selben Tag und eines aus den 36 Stunden davor.
 */
fun matchWorkout(photoMs: Long, workouts: List<WorkoutTime>): PhotoMatch? {
    val margin = HOUR_MS / 4
    workouts.filter { photoMs in it.startMs - margin..it.startMs + it.durationMs + margin }
        .minByOrNull { abs(it.startMs - photoMs) }?.let { return PhotoMatch(it, true) }
    val sameDay = workouts.filter { dayOf(it.startMs, it.utcOffsetMin) == dayOf(photoMs, it.utcOffsetMin) }
    sameDay.filter { it.startMs <= photoMs }.maxByOrNull { it.startMs }?.let { return PhotoMatch(it, sameDay.size == 1) }
    sameDay.minByOrNull { it.startMs }?.let { return PhotoMatch(it, false) }
    return workouts.filter { photoMs - it.startMs in 0..36 * HOUR_MS }.maxByOrNull { it.startMs }?.let { PhotoMatch(it, false) }
}

private fun dayOf(timeMs: Long, offsetMin: Int): LocalDate =
    Instant.ofEpochMilli(timeMs).atOffset(ZoneOffset.ofTotalSeconds(offsetMin * 60)).toLocalDate()
