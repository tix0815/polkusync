package polkusync.core

/* Sportarten für die Anzeige: Name (deutsch und englisch) und Gruppe (für Symbol, Farbe und Filter). */

enum class SportGroup(private val de: String, private val en: String) {
    RUN("Laufen", "Running"),
    HIKE("Berg & Wandern", "Hiking & mountain"),
    BIKE("Rad", "Cycling"),
    SWIM("Schwimmen", "Swimming"),
    WINTER("Winter", "Winter"),
    WATER("Wasser", "Water"),
    GYM("Training", "Training"),
    OTHER("Sonstiges", "Other"),
    ;

    val label: String get() = tr(de, en)
}

data class Sport(val de: String, val en: String, val group: SportGroup) {
    /** Der Name in der eingestellten Sprache. */
    val label: String get() = tr(de, en)

    /** Zu Fuß: Tempo wird zusätzlich als min/km gezeigt. */
    val onFoot: Boolean get() = group == SportGroup.RUN || group == SportGroup.HIKE
}

/** Englische Namen zu den deutschen der Tabellen unten; was fehlt, heißt in beiden Sprachen gleich. */
internal val SPORT_ENGLISH: Map<String, String> = mapOf(
    "Aerobic" to "Aerobics", "Angeln" to "Fishing", "Backcountry-Ski" to "Backcountry skiing", "Bahnlauf" to "Track running",
    "Bergsteigen" to "Mountaineering", "Boxen" to "Boxing", "Crosstrainer" to "Elliptical", "Dehnen" to "Stretching",
    "Eishockey" to "Ice hockey", "Eislaufen" to "Ice skating", "Feldhockey" to "Field hockey", "Fitnessgerät" to "Fitness equipment",
    "Freitauchen" to "Freediving", "Freiwasserschwimmen" to "Open water swimming", "Fußball" to "Football (soccer)", "Gehen" to "Walking",
    "Gerätetauchen" to "Scuba diving", "Gleitschirmfliegen" to "Paragliding", "Gravelbiken" to "Gravel cycling", "Handbike" to "Handcycling",
    "Hausarbeit" to "Chores", "Hindernislauf" to "Obstacle racing", "Indoor-Radfahren" to "Indoor cycling", "Indoor-Rudern" to "Indoor rowing",
    "Indoor-Training" to "Indoor training", "Inlineskaten" to "Inline skating", "Jagd" to "Hunting", "Kajak" to "Kayaking",
    "Kampfsport" to "Martial arts", "Kanu" to "Canoeing", "Kitesurfen" to "Kitesurfing", "Klettern" to "Climbing",
    "Krafttraining" to "Strength training", "Langlauf" to "Cross-country skiing", "Langlauf Skating" to "Skate skiing",
    "Langlauf klassisch" to "Classic cross-country skiing", "Laufband" to "Treadmill", "Laufen" to "Running",
    "Leichtathletik" to "Track and field", "Mountainbiken" to "Mountain biking", "Orientierungslauf" to "Orienteering",
    "Paddeln" to "Paddling", "Radfahren" to "Cycling", "Reiten" to "Horse riding", "Rollski" to "Roller skiing",
    "Rollstuhl" to "Wheelchair", "Rudern" to "Rowing", "Schneeschuhwandern" to "Snowshoeing", "Schnorcheln" to "Snorkelling",
    "Schwimmen" to "Swimming", "Segeln" to "Sailing", "Seilspringen" to "Rope skipping", "Skateboarden" to "Skateboarding",
    "Ski alpin" to "Alpine skiing", "Skibergsteigen" to "Ski mountaineering", "Skitour" to "Ski touring", "Snowboarden" to "Snowboarding",
    "Sonstiges" to "Other", "Splitboard" to "Splitboarding", "Stand-up-Paddling" to "Stand-up paddling", "Surfen" to "Surfing",
    "Tanzen" to "Dancing", "Tauchen" to "Diving", "Telemark" to "Telemark skiing", "Tischtennis" to "Table tennis",
    "Trailrunning" to "Trail running", "Turnen" to "Gymnastics", "Vertikallauf" to "Vertical running", "Wandern" to "Hiking",
    "Wechselzone" to "Transition", "Windsurfen" to "Windsurfing", "Zirkeltraining" to "Circuit training",
)

/** Namen, die absichtlich in beiden Sprachen gleich sind (Eigennamen und Lehnwörter); für den Test, der Lücken findet. */
internal val SPORT_SAME: Set<String> = setOf(
    "Adventure Racing", "American Football", "Aquathlon", "Badminton", "Baseball", "Basketball", "Biathlon", "Bowling",
    "Calisthenics", "Cheerleading", "Cricket", "CrossFit", "Cyclocross", "Duathlon", "E-Bike", "E-MTB", "Floorball", "Frisbee",
    "Futsal", "Golf", "HIIT", "Handball", "Kettlebell", "Meditation", "Mermaiding", "Motorsport", "Multisport", "Nordic Walking",
    "Padel", "Parkour", "Pilates", "Racquetball", "Rugby", "Softball", "Squash", "Swimrun", "Tennis", "Training", "Trekking",
    "Triathlon", "Volleyball", "Yoga",
)

private fun sport(label: String, group: SportGroup) = Sport(label, SPORT_ENGLISH[label] ?: label, group)

/** Alle Sportarten der Uhr, für Tests. */
internal fun watchSports(): Collection<Sport> = WATCH_SPORTS.values

/** Header.ActivityType der Uhr -> Sportart. IDs wie in [ACTIVITY_NAMES]. */
private val WATCH_SPORTS: Map<Int, Sport> = mapOf(
    1 to sport("Sonstiges", SportGroup.OTHER),
    2 to sport("Multisport", SportGroup.OTHER),
    3 to sport("Laufen", SportGroup.RUN),
    4 to sport("Radfahren", SportGroup.BIKE),
    5 to sport("Mountainbiken", SportGroup.BIKE),
    6 to sport("Schwimmen", SportGroup.SWIM),
    7 to sport("Gravelbiken", SportGroup.BIKE),
    8 to sport("Inlineskaten", SportGroup.OTHER),
    9 to sport("Aerobic", SportGroup.GYM),
    10 to sport("Yoga", SportGroup.GYM),
    11 to sport("Trekking", SportGroup.HIKE),
    12 to sport("Gehen", SportGroup.HIKE),
    13 to sport("Segeln", SportGroup.WATER),
    14 to sport("Kajak", SportGroup.WATER),
    15 to sport("Rudern", SportGroup.WATER),
    16 to sport("Klettern", SportGroup.HIKE),
    17 to sport("Indoor-Radfahren", SportGroup.BIKE),
    18 to sport("Zirkeltraining", SportGroup.GYM),
    19 to sport("Triathlon", SportGroup.OTHER),
    20 to sport("Ski alpin", SportGroup.WINTER),
    21 to sport("Snowboarden", SportGroup.WINTER),
    22 to sport("Langlauf", SportGroup.WINTER),
    23 to sport("Krafttraining", SportGroup.GYM),
    24 to sport("Basketball", SportGroup.OTHER),
    25 to sport("Fußball", SportGroup.OTHER),
    26 to sport("Eishockey", SportGroup.WINTER),
    27 to sport("Volleyball", SportGroup.OTHER),
    28 to sport("American Football", SportGroup.OTHER),
    29 to sport("Softball", SportGroup.OTHER),
    30 to sport("Cheerleading", SportGroup.OTHER),
    31 to sport("Baseball", SportGroup.OTHER),
    32 to sport("Padel", SportGroup.OTHER),
    33 to sport("Tennis", SportGroup.OTHER),
    34 to sport("Badminton", SportGroup.OTHER),
    35 to sport("Tischtennis", SportGroup.OTHER),
    36 to sport("Racquetball", SportGroup.OTHER),
    37 to sport("Squash", SportGroup.OTHER),
    38 to sport("Kampfsport", SportGroup.GYM),
    39 to sport("Boxen", SportGroup.GYM),
    40 to sport("Floorball", SportGroup.OTHER),
    41 to sport("Mermaiding", SportGroup.SWIM),
    42 to sport("Seilspringen", SportGroup.GYM),
    43 to sport("Bahnlauf", SportGroup.RUN),
    44 to sport("Vertikallauf", SportGroup.RUN),
    45 to sport("Parkour", SportGroup.OTHER),
    46 to sport("Skateboarden", SportGroup.OTHER),
    47 to sport("Futsal", SportGroup.OTHER),
    48 to sport("Feldhockey", SportGroup.OTHER),
    51 to sport("Gerätetauchen", SportGroup.SWIM),
    52 to sport("Freitauchen", SportGroup.SWIM),
    53 to sport("Schnorcheln", SportGroup.SWIM),
    54 to sport("Surfen", SportGroup.WATER),
    55 to sport("Swimrun", SportGroup.OTHER),
    56 to sport("Duathlon", SportGroup.OTHER),
    57 to sport("Aquathlon", SportGroup.OTHER),
    58 to sport("Hindernislauf", SportGroup.RUN),
    59 to sport("Langlauf klassisch", SportGroup.WINTER),
    60 to sport("Langlauf Skating", SportGroup.WINTER),
    61 to sport("Adventure Racing", SportGroup.OTHER),
    62 to sport("Bowling", SportGroup.OTHER),
    63 to sport("Cricket", SportGroup.OTHER),
    64 to sport("Crosstrainer", SportGroup.GYM),
    65 to sport("Tanzen", SportGroup.GYM),
    66 to sport("Golf", SportGroup.OTHER),
    67 to sport("Turnen", SportGroup.GYM),
    68 to sport("Handball", SportGroup.OTHER),
    69 to sport("Reiten", SportGroup.OTHER),
    70 to sport("Eislaufen", SportGroup.WINTER),
    71 to sport("Indoor-Rudern", SportGroup.GYM),
    72 to sport("Kanu", SportGroup.WATER),
    73 to sport("Motorsport", SportGroup.OTHER),
    74 to sport("Bergsteigen", SportGroup.HIKE),
    75 to sport("Orientierungslauf", SportGroup.RUN),
    76 to sport("Rugby", SportGroup.OTHER),
    77 to sport("Skibergsteigen", SportGroup.WINTER),
    78 to sport("Skitour", SportGroup.WINTER),
    79 to sport("Dehnen", SportGroup.GYM),
    80 to sport("Telemark", SportGroup.WINTER),
    81 to sport("Leichtathletik", SportGroup.RUN),
    82 to sport("Trailrunning", SportGroup.RUN),
    83 to sport("Freiwasserschwimmen", SportGroup.SWIM),
    84 to sport("Nordic Walking", SportGroup.HIKE),
    85 to sport("Schneeschuhwandern", SportGroup.WINTER),
    86 to sport("Windsurfen", SportGroup.WATER),
    87 to sport("Kettlebell", SportGroup.GYM),
    88 to sport("Rollski", SportGroup.OTHER),
    89 to sport("Stand-up-Paddling", SportGroup.WATER),
    90 to sport("CrossFit", SportGroup.GYM),
    91 to sport("Kitesurfen", SportGroup.WATER),
    92 to sport("Gleitschirmfliegen", SportGroup.OTHER),
    93 to sport("Laufband", SportGroup.RUN),
    94 to sport("Frisbee", SportGroup.OTHER),
    95 to sport("Indoor-Training", SportGroup.GYM),
    96 to sport("Wandern", SportGroup.HIKE),
    97 to sport("Angeln", SportGroup.OTHER),
    98 to sport("Jagd", SportGroup.OTHER),
    99 to sport("Wechselzone", SportGroup.OTHER),
    100 to sport("Hausarbeit", SportGroup.OTHER),
    101 to sport("Rollstuhl", SportGroup.OTHER),
    102 to sport("Pilates", SportGroup.GYM),
    103 to sport("Yoga", SportGroup.GYM),
    104 to sport("Calisthenics", SportGroup.GYM),
    105 to sport("E-Bike", SportGroup.BIKE),
    106 to sport("E-MTB", SportGroup.BIKE),
    107 to sport("Cyclocross", SportGroup.BIKE),
    108 to sport("Handbike", SportGroup.BIKE),
    109 to sport("Backcountry-Ski", SportGroup.WINTER),
    110 to sport("Splitboard", SportGroup.WINTER),
    111 to sport("Biathlon", SportGroup.WINTER),
    112 to sport("Meditation", SportGroup.GYM),
)

fun watchSport(activityType: Int?): Sport =
    WATCH_SPORTS[activityType]
        ?: if (activityType == null) sport("Sonstiges", SportGroup.OTHER)
        else Sport("Sportart $activityType", "Sport $activityType", SportGroup.OTHER)

/** FIT: Felder sport und sub_sport der session-Nachricht (Nummern laut FIT-Profil). */
fun fitSport(sport: Int?, subSport: Int?): Sport = when (sport) {
    1 -> when (subSport) {
        1, 45 -> sport("Laufband", SportGroup.RUN)
        3 -> sport("Trailrunning", SportGroup.RUN)
        4 -> sport("Bahnlauf", SportGroup.RUN)
        59 -> sport("Hindernislauf", SportGroup.RUN)
        else -> sport("Laufen", SportGroup.RUN)
    }
    2 -> when (subSport) {
        5, 6 -> sport("Indoor-Radfahren", SportGroup.BIKE)
        8, 9 -> sport("Mountainbiken", SportGroup.BIKE)
        11 -> sport("Cyclocross", SportGroup.BIKE)
        12 -> sport("Handbike", SportGroup.BIKE)
        28 -> sport("E-Bike", SportGroup.BIKE)
        46 -> sport("Gravelbiken", SportGroup.BIKE)
        47 -> sport("E-MTB", SportGroup.BIKE)
        else -> sport("Radfahren", SportGroup.BIKE)
    }
    21 -> sport(if (subSport == 47) "E-MTB" else "E-Bike", SportGroup.BIKE)
    5 -> sport(if (subSport == 18) "Freiwasserschwimmen" else "Schwimmen", SportGroup.SWIM)
    4 -> when (subSport) {
        14 -> sport("Indoor-Rudern", SportGroup.GYM)
        15 -> sport("Crosstrainer", SportGroup.GYM)
        else -> sport("Fitnessgerät", SportGroup.GYM)
    }
    10 -> when (subSport) {
        19 -> sport("Dehnen", SportGroup.GYM)
        20 -> sport("Krafttraining", SportGroup.GYM)
        43 -> sport("Yoga", SportGroup.GYM)
        44 -> sport("Pilates", SportGroup.GYM)
        else -> sport("Training", SportGroup.GYM)
    }
    11 -> sport(if (subSport == 27) "Laufband" else "Gehen", SportGroup.HIKE)
    12 -> sport(if (subSport == 42) "Langlauf Skating" else "Langlauf", SportGroup.WINTER)
    13 -> sport(if (subSport == 37) "Skitour" else "Ski alpin", SportGroup.WINTER)
    14 -> sport(if (subSport == 37) "Splitboard" else "Snowboarden", SportGroup.WINTER)
    15 -> sport(if (subSport == 14) "Indoor-Rudern" else "Rudern", SportGroup.WATER)
    16 -> sport("Bergsteigen", SportGroup.HIKE)
    17 -> sport("Wandern", SportGroup.HIKE)
    18 -> sport("Multisport", SportGroup.OTHER)
    19 -> sport("Paddeln", SportGroup.WATER)
    25 -> sport("Golf", SportGroup.OTHER)
    27 -> sport("Reiten", SportGroup.OTHER)
    30 -> sport("Inlineskaten", SportGroup.OTHER)
    31 -> sport("Klettern", SportGroup.HIKE)
    32 -> sport("Segeln", SportGroup.WATER)
    33 -> sport("Eislaufen", SportGroup.WINTER)
    35 -> sport("Schneeschuhwandern", SportGroup.WINTER)
    37 -> sport("Stand-up-Paddling", SportGroup.WATER)
    38 -> sport("Surfen", SportGroup.WATER)
    41 -> sport("Kajak", SportGroup.WATER)
    43 -> sport("Windsurfen", SportGroup.WATER)
    44 -> sport("Kitesurfen", SportGroup.WATER)
    47 -> sport("Boxen", SportGroup.GYM)
    53 -> sport("Tauchen", SportGroup.SWIM)
    62 -> sport("HIIT", SportGroup.GYM)
    88 -> sport("Kanu", SportGroup.WATER)
    null, 0 -> sport("Sonstiges", SportGroup.OTHER)
    else -> Sport("Sportart $sport (FIT)", "Sport $sport (FIT)", SportGroup.OTHER)
}
