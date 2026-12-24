package polkusync.core

/*
 * Die Tempo-Kurve für die Anzeige.
 *
 * Die Uhr setzt ihr Tempo im Stand schlagartig auf 0 und meldet beim Losgehen für einige
 * Sekunden zu viel (beobachtet an einer Suunto 9 Baro, docs/protocol-notes.md, Abschnitt 10).
 * Über eine ganze Strecke gezeichnet sind das senkrechte Zacken, über der Distanz Nadeln ohne
 * Breite. Die Werte der Uhr bleiben, wie sie sind: Bereinigt wird nur die gezeichnete Linie.
 *
 *  - Stand (Tempo genau 0) gehört nicht zur Linie; über der Zeit wird er als Band hinterlegt.
 *  - Die Steigung der Linie ist begrenzt, gemessen im Bild: Je weiter hineingezoomt ist, desto
 *    weniger greift die Grenze, und die Werte der Uhr kommen wieder zum Vorschein.
 */

/**
 * Begrenzt die Steigung einer Reihe: Zwischen zwei Punkten ändert sich der Wert höchstens um
 * [maxPerX] je Einheit von [x]. Gerechnet wird einmal vorwärts und einmal rückwärts, das Ergebnis
 * ist das Mittel; so verschiebt sich eine Flanke nicht, sie wird nur flacher. [x] muss aufsteigend
 * sein; Punkte mit gleichem x gelten als ein Ort und bekommen denselben Spielraum null.
 */
fun limitSlope(x: FloatArray, y: FloatArray, maxPerX: Float): FloatArray {
    require(x.size == y.size)
    val n = y.size
    if (n < 2 || !(maxPerX > 0f) || maxPerX.isInfinite()) return y.copyOf()
    val forward = FloatArray(n)
    forward[0] = y[0]
    for (i in 1 until n) {
        val room = maxPerX * maxOf(x[i] - x[i - 1], 0f)
        forward[i] = y[i].coerceIn(forward[i - 1] - room, forward[i - 1] + room)
    }
    val out = FloatArray(n)
    var back = y[n - 1]
    out[n - 1] = (forward[n - 1] + back) / 2
    for (i in n - 2 downTo 0) {
        val room = maxPerX * maxOf(x[i + 1] - x[i], 0f)
        back = y[i].coerceIn(back - room, back + room)
        out[i] = (forward[i] + back) / 2
    }
    return out
}

/** Die Zeiten, in denen das Gerät Tempo 0 meldet: vom ersten bis zum letzten solchen Wert. */
fun standstills(speed: Series): List<Span> {
    val out = ArrayList<Span>()
    var start = -1
    for (i in 0 until speed.size) {
        val still = speed.values[i] == 0.0
        if (still && start < 0) start = i
        if (!still && start >= 0) {
            out.add(Span(speed.times[start], speed.times[i - 1]))
            start = -1
        }
    }
    if (start >= 0) out.add(Span(speed.times[start], speed.times[speed.size - 1]))
    return out
}

/**
 * Der Wert, an dem sich die Steigungsgrenze bemisst: das 90. Perzentil der Werte über null, also
 * etwa das zügige Tempo dieser Aktivität. 0, wenn es keine solchen Werte gibt.
 */
fun speedReference(values: FloatArray): Float {
    val moving = values.filter { it > 0f }.sorted()
    return if (moving.isEmpty()) 0f else moving[minOf(moving.size - 1, (moving.size * 0.9).toInt())]
}
