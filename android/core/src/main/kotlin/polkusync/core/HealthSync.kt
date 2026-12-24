package polkusync.core

/*
 * Abruf der Gesundheitsdaten. Ablauf und Pfade nach ref/harbour-suuntosync (MIT,
 * Copyright (c) 2026 Jarno): src/ble/mdswhiteboardclient.cpp (fetchActivityTrend,
 * fetchRecoveryMoments) und docs/watch-push-resources.md. Dort an einer Suunto Race
 * gegen den Mitschnitt der Original-App geprüft; an der eigenen Uhr noch nicht.
 *
 * Nur lesend: GET (Lese-Verb), Fetch mit einem Zeitstempel als Parameter, Handle-Freigabe.
 */

/** Schritte, Energie und Puls in 10-Minuten-Blöcken. Cursor: Unix-Millisekunden. */
const val ACTIVITY_PATH = "/Activity/TrendData"

/** Ressourcen und Stresszustand alle 30 Minuten. Cursor: Unix-Sekunden. */
const val RECOVERY_PATH = "/Activity/Moments/Sync/Data"

/**
 * Die Schlaf-Zeitleiste. Gelesen wird sie über eine Datei, die die Uhr dafür anlegt und die
 * danach gelöscht wird: SleepSync.kt. Die 9 Baro der Referenz kennt diesen Pfad nicht (404),
 * die eigene schon.
 */
const val SLEEP_PATH = "/Daily/Sleep/Timeline/Data"

/** "Es folgt mehr" bei /Activity/TrendData; überall sonst im Protokoll ist das 100. */
private const val STATUS_MORE = 202
private const val STATUS_CONTINUE = 100

class ActivityPull(
    val records: List<ActivityRecord>,
    /** Zahl der Abrufe an die Uhr. */
    val fragments: Int,
    /** false: an der Obergrenze aufgehört; der nächste Abruf holt den Rest. */
    val complete: Boolean,
)

private fun head(body: ByteArray) = body.copyOfRange(0, minOf(body.size, 64)).hex()

/**
 * Holt alle 10-Minuten-Blöcke, die neuer sind als [sinceMs].
 *
 * Die Uhr liefert etwa zehn Sätze je Antwort und sagt mit Status 202, dass mehr folgt. Der
 * nächste Cursor ist der Zeitstempel des letzten Satzes, wie ihn die Uhr gesendet hat; so
 * macht es die Original-App. Ist der erste Cursor keiner der Zeitstempel der Uhr, beginnt die
 * Antwort laut Referenz schon davor: Doppelt Gelesenes ist harmlos, weil je Block ein Satz gilt.
 */
suspend fun pullActivity(
    wb: Whiteboard,
    sinceMs: Long,
    maxFragments: Int = 600,
    progress: (records: Int, newestMs: Long) -> Unit = { _, _ -> },
): ActivityPull {
    val handle = wb.get(ACTIVITY_PATH)
    try {
        val out = ArrayList<ActivityRecord>()
        var cursor = sinceMs
        var previous: Long? = null
        var fragments = 0
        while (true) {
            val frame = wb.fetchSince(handle, cursor)
            fragments++
            if (frame.status !in 200..299) {
                throw WhiteboardException(tr("$ACTIVITY_PATH: Status ${frame.status} (${head(frame.body)})", "$ACTIVITY_PATH: status ${frame.status} (${head(frame.body)})"))
            }
            val page = decodeActivity(frame.body)
            // Zehn Byte sind die Antwort "nichts Neues". Kommt mehr und nichts davon ist lesbar,
            // gehört der Anfang ins Protokoll: Nur so lässt sich ein anderes Satzformat erkennen.
            if (page.records.isEmpty() && frame.body.size > 10) {
                wb.remark(tr("$ACTIVITY_PATH: ${frame.body.size} Byte, kein lesbarer Satz; Anfang ${head(frame.body)}", "$ACTIVITY_PATH: ${frame.body.size} bytes, no readable record; head ${head(frame.body)}"))
            }
            out.addAll(page.records)
            val newest = page.records.lastOrNull()?.rawTimeMs
            if (newest != null) progress(out.size, newest)
            val more = frame.status == STATUS_MORE || page.cutShort
            if (!more || newest == null || (previous != null && newest <= previous)) return ActivityPull(out, fragments, true)
            if (fragments >= maxFragments) return ActivityPull(out, fragments, false)
            previous = newest
            cursor = newest
        }
    } finally {
        wb.release(handle)
    }
}

class RecoveryPull(val records: List<RecoveryRecord>, val fragments: Int)

/**
 * Holt die Ressourcen-Werte, die neuer sind als [sinceS] (Unix-Sekunden).
 *
 * Laut Referenz kommt die Antwort im Seitenformat von /Summary. Dort wiederholt der Client bei
 * Status 100 dieselbe Anfrage; hier rückt der Cursor auf den letzten gelesenen Zeitstempel vor,
 * und ohne Fortschritt ist Schluss. [ANNAHME] Mehr als eine Seite hat noch niemand belegt.
 */
suspend fun pullRecovery(wb: Whiteboard, sinceS: Long, maxFragments: Int = 60): RecoveryPull {
    val handle = wb.get(RECOVERY_PATH)
    try {
        val out = ArrayList<RecoveryRecord>()
        var cursor = sinceS
        var previous: Long? = null
        var fragments = 0
        while (true) {
            val frame = wb.fetchSince(handle, cursor)
            fragments++
            val more = frame.status == STATUS_CONTINUE || frame.status == STATUS_MORE
            if (!more && frame.status !in 200..299) {
                throw WhiteboardException(tr("$RECOVERY_PATH: Status ${frame.status} (${head(frame.body)})", "$RECOVERY_PATH: status ${frame.status} (${head(frame.body)})"))
            }
            val records = decodeRecovery(frame.body)
            if (records.isEmpty() && frame.body.size > 10) {
                wb.remark(tr("$RECOVERY_PATH: ${frame.body.size} Byte, kein lesbarer Satz; Anfang ${head(frame.body)}", "$RECOVERY_PATH: ${frame.body.size} bytes, no readable record; head ${head(frame.body)}"))
            }
            out.addAll(records)
            val newest = records.lastOrNull()?.timeS
            if (!more || newest == null || (previous != null && newest <= previous) || fragments >= maxFragments) {
                return RecoveryPull(out, fragments)
            }
            previous = newest
            cursor = newest
        }
    } finally {
        wb.release(handle)
    }
}

/**
 * Fragt, ob die Uhr einen Pfad kennt, ohne ihn zu lesen: GET, Status merken, Handle wieder
 * freigeben. 0 heißt: Die Antwort war zu kurz für einen Status (die Ablehnung f5 01 00 80 00 00).
 */
suspend fun probe(wb: Whiteboard, path: String): Int {
    val frame = wb.register(path)
    wb.remark(tr("GET $path -> Status ${frame.status} (${head(frame.body)})", "GET $path -> status ${frame.status} (${head(frame.body)})"))
    if (frame.status == 200 && frame.body.size >= 6) wb.release(frame.body.copyOfRange(0, 6))
    return frame.status
}
