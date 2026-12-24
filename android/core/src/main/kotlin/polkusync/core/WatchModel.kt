package polkusync.core

/**
 * Ob die Uhr mit diesem Bluetooth-Namen das Modell ist, an dem die Schreibzugriffe mitgeschnitten
 * sind. Die 9 Baro meldet sich als "Suunto 9" mit einer Nummer; andere Modelle tragen einen Zusatz
 * im Namen (Annahme: nur an einer 9 Baro gesehen). Im Zweifel wird nicht geschrieben.
 */
fun writesKnownFor(name: String?): Boolean = name != null && Regex("""Suunto 9( Baro)? [0-9A-Z]*\d[0-9A-Z]*""").matches(name.trim())
