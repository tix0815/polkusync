package polkusync.core

import java.time.Instant
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Zeiten der Archivfotos und Vorschläge. Alle Tage sind erfunden. */
class PhotosTest {
    private val now = ms("2031-01-01T00:00:00Z")

    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun workout(id: String, start: String, hours: Int = 2, offset: Int = 60) = WorkoutTime(id, ms(start), hours * 3_600_000L, offset)

    @Test
    fun plainNamesAndNumberedOnes() {
        assertEquals(ms("2030-03-04T18:20:05Z"), photoTime("images/2030-03-04_18.20.05.jpg", now))
        assertEquals(ms("2030-03-04T18:20:05Z"), photoTime("2030-03-04_18.20.05.12.jpg", now))
    }

    @Test
    fun secondsReadAsMillisecondsComeBack() {
        val real = ms("2030-03-04T18:20:05Z")
        val wrong = Instant.ofEpochMilli(real / 1000) // Januar 1970
        val name = wrong.toString().substring(0, 19).replace('T', '_').replace(':', '.') + ".jpg"
        assertTrue(name.startsWith("1970-01-"))
        assertTrue(abs(photoTime(name, now)!! - real) <= 1_000_000)
    }

    @Test
    fun impossibleTimesAreNoTimes() {
        for (name in listOf("2777-05-06_07.08.09.jpg", "+23456-05-06_07.08.09.jpg", "2030-13-04_18.20.05.jpg", "IMG_1234.jpg", "2030-03-04.jpg")) {
            assertNull(photoTime(name, now), name)
        }
    }

    @Test
    fun runningWorkoutBeatsTheRest() {
        val list = listOf(workout("früh", "2030-03-04T07:00:00Z"), workout("mittag", "2030-03-04T12:00:00Z"), workout("abend", "2030-03-04T19:00:00Z"))
        assertEquals("mittag", matchWorkout(ms("2030-03-04T13:00:00Z"), list)?.workout?.id)
        assertEquals("mittag", matchWorkout(ms("2030-03-04T17:00:00Z"), list)?.workout?.id) // danach hochgeladen
        assertEquals("abend", matchWorkout(ms("2030-03-04T18:50:00Z"), list)?.workout?.id) // kurz vor dem Start
    }

    @Test
    fun sameDayThenTheDayBeforeThenNothing() {
        val list = listOf(workout("a", "2030-03-04T12:00:00Z"), workout("b", "2030-03-09T12:00:00Z"))
        assertEquals("b", matchWorkout(ms("2030-03-09T06:00:00Z"), list)?.workout?.id)
        assertEquals("a", matchWorkout(ms("2030-03-05T20:00:00Z"), list)?.workout?.id) // am Tag danach
        assertNull(matchWorkout(ms("2030-03-06T12:00:00Z"), list))
        assertNull(matchWorkout(ms("2030-03-08T12:00:00Z"), list)) // ein Tag vor dem nächsten ist kein Hinweis
        assertNull(matchWorkout(ms("2030-03-04T13:00:00Z"), emptyList()))
    }

    @Test
    fun theDayIsTheOneOfTheWorkout() {
        // 23:30 UTC am 3. ist mit +1 h schon der 4.
        val list = listOf(workout("a", "2030-03-04T12:00:00Z", offset = 60))
        assertEquals("a", matchWorkout(ms("2030-03-03T23:30:00Z"), list)?.workout?.id)
        assertNull(matchWorkout(ms("2030-03-03T22:30:00Z"), list))
    }

    @Test
    fun onlyClearCasesAreSure() {
        val one = listOf(workout("a", "2030-03-04T12:00:00Z"))
        val two = one + workout("b", "2030-03-04T16:00:00Z")
        assertEquals(true, matchWorkout(ms("2030-03-04T13:00:00Z"), two)?.sure) // lief gerade
        assertEquals(true, matchWorkout(ms("2030-03-04T21:00:00Z"), one)?.sure) // das einzige des Tages
        assertEquals(false, matchWorkout(ms("2030-03-04T21:00:00Z"), two)?.sure) // welches von beiden?
        assertEquals(false, matchWorkout(ms("2030-03-04T08:00:00Z"), one)?.sure) // vor dem Start
        assertEquals(false, matchWorkout(ms("2030-03-05T08:00:00Z"), one)?.sure) // am Tag danach
    }
}
