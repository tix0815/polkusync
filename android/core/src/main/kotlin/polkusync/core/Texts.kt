package polkusync.core

import java.util.Locale

/** Sprachen der Oberfläche. Eine weitere Sprache braucht hier einen Eintrag und an jedem [tr] einen Text. */
enum class Lang { DE, EN }

/**
 * Sprache und Schreibweise aller Texte, auch derer, die der Kern erzeugt
 * (Beschriftungen, Namen in Exportdateien). Die App setzt beides beim Start und
 * bei einem Sprachwechsel; ohne das gilt Deutsch.
 */
object Texts {
    @Volatile
    var lang: Lang = Lang.DE
        private set

    /** Für Zahlen und Datumsangaben. */
    @Volatile
    var locale: Locale = Locale.GERMANY
        private set

    fun use(lang: Lang, locale: Locale) {
        this.lang = lang
        this.locale = locale
    }

    /** Sprache und Schreibweise passend zur Einstellung des Geräts: Deutsch für deutsche Geräte, sonst Englisch. */
    fun use(device: Locale) {
        when (device.language) {
            "de" -> use(Lang.DE, device)
            "en" -> use(Lang.EN, device)
            else -> use(Lang.EN, Locale.UK)
        }
    }
}

/** Der Text in der eingestellten Sprache. Beide Fassungen stehen an Ort und Stelle, damit keine fehlen kann. */
fun tr(de: String, en: String): String = if (Texts.lang == Lang.DE) de else en

/** Zahl mit fester Stellenzahl in der Schreibweise der Sprache (Komma oder Punkt), ohne Tausendertrenner. */
fun decimal(value: Double, digits: Int): String = String.format(Texts.locale, "%.${digits}f", value)
