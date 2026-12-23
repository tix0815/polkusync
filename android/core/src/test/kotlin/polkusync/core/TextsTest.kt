package polkusync.core

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Zweisprachigkeit: Deutsch und Englisch aus denselben Daten, ohne Lücken. */
class TextsTest {
    private fun <T> inEnglish(block: () -> T): T {
        Texts.use(Lang.EN, Locale.UK)
        try {
            return block()
        } finally {
            Texts.use(Lang.DE, Locale.GERMANY)
        }
    }

    @Test
    fun languageFollowsTheDevice() {
        try {
            Texts.use(Locale.forLanguageTag("de-AT"))
            assertEquals(Lang.DE, Texts.lang)
            assertEquals("5,06", decimal(5.06, 2))
            Texts.use(Locale.US)
            assertEquals(Lang.EN, Texts.lang)
            assertEquals("5.06", decimal(5.06, 2))
            // Jede andere Sprache: englische Texte mit englischer Schreibweise der Zahlen.
            Texts.use(Locale.FRANCE)
            assertEquals(Lang.EN, Texts.lang)
            assertEquals("5.06", decimal(5.06, 2))
        } finally {
            Texts.use(Lang.DE, Locale.GERMANY)
        }
        assertEquals("Ziel", tr("Ziel", "Finish"))
    }

    @Test
    fun everySportHasBothNames() {
        val fromFit = (0..100).flatMap { sport -> listOf(null, 0, 1, 3, 4, 5, 6, 8, 9, 11, 12, 14, 15, 18, 19, 20, 27, 28, 37, 42, 43, 44, 45, 46, 47, 59).map { fitSport(sport, it) } }
        val all = (watchSports() + fromFit + watchSport(null)).distinct()
        assertTrue(all.size > 100)
        for (sport in all) {
            if (sport.de.startsWith("Sportart ")) {
                assertTrue(sport.en.startsWith("Sport "), sport.de)
                continue
            }
            val translated = sport.de in SPORT_ENGLISH
            val same = sport.de in SPORT_SAME
            assertTrue(translated != same, "${sport.de}: braucht genau einen Eintrag (englischer Name oder „gleich“)")
            assertEquals(SPORT_ENGLISH[sport.de] ?: sport.de, sport.en)
        }
        // Keine vergessenen Einträge, die es als Sportart gar nicht gibt.
        val known = all.map { it.de }.toSet()
        assertEquals(emptySet(), (SPORT_ENGLISH.keys + SPORT_SAME) - known)
        assertEquals("Mountainbiken", watchSport(5).label)
        assertEquals("Mountain biking", inEnglish { watchSport(5).label })
        assertEquals("Sport 999", inEnglish { watchSport(999).label })
    }

    @Test
    fun labelsSwitchWithTheLanguage() {
        assertEquals("Puls", Metric.HEART_RATE.label)
        assertEquals("Ziel", MarkerKind.END.label)
        assertEquals("Dezimalgrad", CoordinateFormat.DD.label)
        assertEquals("Rad", SportGroup.BIKE.label)
        assertTrue(ExportFormat.GPX.about.startsWith("Spur mit Zeit"))
        inEnglish {
            assertEquals("Heart rate", Metric.HEART_RATE.label)
            assertEquals("Finish", MarkerKind.END.label)
            assertEquals("Decimal degrees", CoordinateFormat.DD.label)
            assertEquals("Cycling", SportGroup.BIKE.label)
            assertTrue(ExportFormat.GPX.about.startsWith("Track with time"))
            for (format in ExportFormat.entries) assertFalse(Regex("[äöüßÄÖÜ„]").containsMatchIn(format.about), format.name)
            for (metric in Metric.entries) assertFalse(Regex("[äöüßÄÖÜ]").containsMatchIn(metric.label), metric.name)
            assertEquals("Hiking from Almdorf", StageNames(start = "Almdorf").title("Hiking"))
            assertEquals("Hiking to Talstadt", StageNames(end = "Talstadt").title("Hiking"))
            assertEquals("Almdorf – Talstadt", StageNames(start = "Almdorf", end = "Talstadt").title("Hiking"))
        }
        assertEquals("Wandern ab Almdorf", StageNames(start = "Almdorf").title("Wandern"))
    }

    @Test
    fun exportedNamesFollowTheLanguage() {
        Fixtures.requireCaptures()
        val all = Fixtures.ids.map { sessionOf(Workout.load(Fixtures.captures, it)) }
        if (all.size < 2) return
        val names = mapOf(
            all[0].id to StageNames(start = "Almdorf", end = "Seehütte"),
            all[1].id to StageNames(start = "Seehütte", end = "Talstadt"),
        )
        val german = tourOf(all, "T", TourOptions(markDayEnd = true), names)
        val english = inEnglish { tourOf(all, "T", TourOptions(markDayEnd = true), names) }
        assertTrue(Regex("""Tag 1 · \d\d\.\d\d\.\d{4} · Almdorf – Seehütte""").matches(german.tracks[0].name), german.tracks[0].name)
        assertTrue(Regex("""Day 1 · \d{4}-\d\d-\d\d · Almdorf – Seehütte""").matches(english.tracks[0].name), english.tracks[0].name)
        assertEquals(
            listOf("Finish day 1 · Seehütte", "Finish day 2 · Talstadt"),
            english.waypoints.filter { it.kind == MarkerKind.END }.map { it.name },
        )
        // Zahlen in Beschreibungen: Komma auf Deutsch, Punkt auf Englisch; sonst derselbe Inhalt.
        val de = stageSummary(all[0])
        val en = inEnglish { stageSummary(all[0]) }
        assertTrue(Regex("""\d+,\d\d km .*""").matches(de), de)
        assertEquals(de.replaceFirst(',', '.'), en)
        assertTrue(Regex("""Almdorf – Talstadt · \d{4}-\d\d-\d\d – \d{4}-\d\d-\d\d""").matches(inEnglish { tourName(all, names) }))
        assertTrue(inEnglish { tourName(all) }.startsWith("Tour 20"))
        val marked = ExportOptions(markStartEnd = true, markSummit = true)
        assertEquals(
            listOf("Start · Almdorf", "Highest point", "Finish · Seehütte"),
            inEnglish { markersOf(all[0], marked, names.getValue(all[0].id)) }.map { it.name },
        )
        // Die Sprache ändert nur Texte: dieselben Punkte, dieselbe Spur.
        val a = exportTour(german, ExportFormat.GPX)
        val b = inEnglish { exportTour(english, ExportFormat.GPX) }
        assertEquals(a.points, b.points)
        assertEquals(a.lengthMeters, b.lengthMeters)
        assertTrue("<type>Finish</type>" in String(b.bytes) && "<type>Ziel</type>" in String(a.bytes))
    }
}
