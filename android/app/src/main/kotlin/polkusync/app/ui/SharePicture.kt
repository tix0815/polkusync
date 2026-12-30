package polkusync.app.ui

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.ui.graphics.toArgb
import polkusync.app.App
import polkusync.app.MapStyle
import polkusync.app.R
import polkusync.app.TileKey
import polkusync.core.PictureView
import polkusync.core.Session
import polkusync.core.ShareFigure
import polkusync.core.ShareProfile
import polkusync.core.ShareTrack
import polkusync.core.SportGroup
import polkusync.core.Stat
import polkusync.core.WorldBox
import polkusync.core.Texts
import polkusync.core.badgeSpots
import polkusync.core.boxOf
import polkusync.core.farStages
import polkusync.core.fitView
import polkusync.core.haversine
import polkusync.core.mercatorX
import polkusync.core.mercatorY
import polkusync.core.scaleBarMeters
import polkusync.core.shareFigure
import polkusync.core.shareLevels
import polkusync.core.speedTop
import polkusync.core.tilesIn
import polkusync.core.tr
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Das Teilen-Bild: elf Gestaltungen, gezeichnet in festen Bildpunkten. Was die App in der
 * Vorschau zeigt, ist genau das Bild, das sie teilt.
 */

enum class PictureDesign(
    private val de: String, private val en: String, val trip: Boolean,
    /** Das Format, solange der Nutzer keines wählt; null: Die Größe ist fest. */
    val format: PictureFormat?, val map: Boolean = false,
) {
    MAP("Karte", "Map", false, PictureFormat.R4_5, map = true),
    SPEED("Farbspur", "Speed track", false, PictureFormat.R4_5, map = true),
    POSTER("Poster", "Poster", false, PictureFormat.R4_5),
    NIGHT("Nacht", "Night", false, PictureFormat.R4_5),
    STORY("Story", "Story", false, PictureFormat.R9_16),
    STICKER("Sticker", "Sticker", false, null),
    PLAIN("Nur Karte", "Map only", false, PictureFormat.R16_9, map = true),
    TRIP_MAP("Reisekarte", "Trip map", true, PictureFormat.R4_5, map = true),
    TRIP_DAYS("Tageskacheln", "Day tiles", true, PictureFormat.R4_5),
    TRIP_STORY("Reise-Story", "Trip story", true, PictureFormat.R9_16),
    TRIP_PLAIN("Nur Karte", "Map only", true, PictureFormat.R16_9, map = true),
    ;

    /** Nur Karte und Spur, ohne Titel und Zahlen: für Vorträge und eigene Dokumente. */
    val plain: Boolean get() = this == PLAIN || this == TRIP_PLAIN

    /** Schrift steht auf einem Foto oder auf durchsichtigem Grund: Eine Tönung dahinter hilft. */
    val takesTint: Boolean get() = this == NIGHT || this == STORY || this == STICKER || this == TRIP_STORY

    val label: String get() = tr(de, en)

    /** Eine Zahl steht groß; welche, ist wählbar. */
    val hasHero: Boolean get() = this == NIGHT || this == STICKER

    /** Ein eigenes Foto kann den Hintergrund bilden. */
    val takesPhoto: Boolean get() = this == POSTER || this == NIGHT || this == STORY || this == TRIP_STORY
}

/** Seitenverhältnisse des Bildes, von hoch nach breit. Die kürzere Seite hat immer 1080 Bildpunkte. */
enum class PictureFormat(val label: String, val width: Int, val height: Int) {
    R9_16("9:16", 1080, 1920), R2_3("2:3", 1080, 1620), R3_4("3:4", 1080, 1440), R4_5("4:5", 1080, 1350),
    R1_1("1:1", 1080, 1080), R4_3("4:3", 1440, 1080), R3_2("3:2", 1620, 1080), R16_9("16:9", 1920, 1080),
}

/** Eine Etappe auf dem Bild. [day] zählt die Kalendertage, die auf dem Bild sind. */
class PictureStage(val track: ShareTrack, val day: Int, val color: Int, val name: String)

/** Lage eines Fotos: [zoom] ab 1 (füllt das Bild gerade), [x] und [y] von -1 bis 1 (Rand zu Rand). */
data class PhotoPlace(val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f)

/** Größe der Spur (1 füllt den freien Platz) und ihre Verschiebung in Anteilen der Bildseiten. */
data class TrackPlace(val size: Float = 1f, val x: Float = 0f, val y: Float = 0f)

class PictureContent(
    val design: PictureDesign,
    /** Gilt nicht für Entwürfe mit fester Größe. */
    val format: PictureFormat,
    val stages: List<PictureStage>,
    val title: String,
    val figures: Set<ShareFigure>,
    val hero: ShareFigure?,
    val mapStyle: MapStyle,
    /** Sticker: helle oder dunkle Schrift. */
    val lightInk: Boolean,
    val mark: Boolean,
    val photo: Bitmap?,
    val photoPlace: PhotoPlace,
    val trackPlace: TrackPlace,
    /** Tönung hinter dem Datenblock: Farbe und Deckkraft (0 = keine). */
    val tintColor: Int,
    val tintAlpha: Float,
    /** Eine Farbe für alle Spuren; null: je Etappe bzw. je Sportart eine. */
    val trackColor: Int? = null,
    /** Nur Karte: Start und Ziel je Spur, Kilometermarken, Nummern der Tage. */
    val endMarks: Boolean = true,
    val kmMarks: Boolean = false,
    val dayMarks: Boolean = true,
    /** Nur Karte: der Maßstab. */
    val scaleBar: Boolean = true,
    /** Längere Seite des Bildes in Bildpunkten; 0: die des Formats. Nur für Entwürfe mit Karte. */
    val longSide: Int = 0,
) {
    /** Maße, in denen gezeichnet wird; das Bild hat das [pixels]-Fache, Linien und Schrift wachsen also mit. */
    val width: Int get() = if (design.format == null) 1080 else format.width
    val height: Int get() = if (design.format == null) 540 else format.height
    val pixels: Float get() = if (design.map && longSide > 0) longSide.coerceIn(max(width, height), MAX_LONG_SIDE).toFloat() / max(width, height) else 1f
}

/** Größer wird kein Bild (längere Seite). */
const val MAX_LONG_SIDE = 4000

/** Mehr Kacheln lädt ein Bild nicht; darüber nimmt es die gröbere Stufe. */
private const val MAX_TILES = 280

/** Ein gezeichnetes Bild und die Kacheln, die dabei fehlten. */
class DrawnPicture(
    val bitmap: Bitmap, val needed: Set<TileKey>, val missing: Set<TileKey>,
    /** Wo im Bild das Foto liegt; null ohne Foto. */
    val photoArea: RectF?,
)

private val INK = 0xFF171D1B.toInt()
private val INK2 = 0xFF4A5551.toInt()
private val INK3 = 0xFF6C7773.toInt()
private val WHITE = 0xFFFFFFFF.toInt()
private val YELLOW = 0xFFF4A900.toInt()
private val YELLOW2 = 0xFFFFC02A.toInt()
private val NIGHT_BG = 0xFF0B0F0E.toInt()
private val NIGHT_INK = 0xFF9AA5A0.toInt()

/** Je eine Farbe von hell nach dunkel (Tempo) bzw. dunkel nach hell (Höhe auf schwarzem Grund). */
private val BLUES = intArrayOf(0xFF9DC8F7.toInt(), 0xFF6AABF1.toInt(), 0xFF338CED.toInt(), 0xFF2370CD.toInt(), 0xFF1757AC.toInt(), 0xFF0E3D7E.toInt())
private val AMBER = intArrayOf(0xFF5C3A00.toInt(), 0xFF8A5A00.toInt(), 0xFFB87A00.toInt(), 0xFFE09A00.toInt(), 0xFFFFBE2E.toInt(), 0xFFFFE08A.toInt())

/** Feste Farbe je Sportgruppe, unabhängig vom Dunkelmodus der App. */
private fun sportColor(group: SportGroup): Int = when (group) {
    SportGroup.BIKE -> STAGE_COLORS[0]
    SportGroup.RUN -> STAGE_COLORS[1]
    SportGroup.SWIM -> STAGE_COLORS[2]
    SportGroup.GYM -> STAGE_COLORS[3]
    SportGroup.WATER -> STAGE_COLORS[4]
    SportGroup.HIKE -> STAGE_COLORS[5]
    SportGroup.WINTER, SportGroup.OTHER -> STAGE_COLORS[6]
}.toArgb()

fun figureLabel(figure: ShareFigure, pace: Boolean = false): String = when (figure) {
    ShareFigure.DISTANCE -> tr("Distanz", "Distance")
    ShareFigure.DURATION -> tr("Dauer", "Duration")
    ShareFigure.ASCENT -> tr("Aufstieg", "Ascent")
    ShareFigure.DESCENT -> tr("Abstieg", "Descent")
    ShareFigure.SPEED_AVG -> if (pace) tr("Ø min/km", "Avg min/km") else tr("Ø Tempo", "Avg speed")
    ShareFigure.SPEED_MAX -> tr("Max. Tempo", "Max speed")
    ShareFigure.HR_AVG -> tr("Ø Puls", "Avg HR")
    ShareFigure.HR_MAX -> tr("Max. Puls", "Max HR")
    ShareFigure.ENERGY -> tr("Energie", "Energy")
    ShareFigure.ALT_MAX -> tr("Max. Höhe", "Max altitude")
}

private class FigureText(val figure: ShareFigure, val number: String, val unit: String, val label: String) {
    val value: String get() = if (unit.isEmpty()) number else "$number $unit"
}

private fun figureText(figure: ShareFigure, sessions: List<Session>): FigureText? {
    val value = shareFigure(figure, sessions) ?: return null
    val pace = figure == ShareFigure.SPEED_AVG && sessions.all { it.sport.group == SportGroup.RUN } && value >= 0.2
    val (number, unit) = when (figure) {
        ShareFigure.DISTANCE -> km(value) to "km"
        ShareFigure.DURATION -> duration(value) to ""
        ShareFigure.ASCENT, ShareFigure.DESCENT, ShareFigure.ALT_MAX -> number(value) to "m"
        ShareFigure.SPEED_AVG -> if (pace) pace(value)!!.substringBefore(' ') to "" else number(value * 3.6, 1) to "km/h"
        ShareFigure.SPEED_MAX -> number(value * 3.6, 1) to "km/h"
        ShareFigure.HR_AVG, ShareFigure.HR_MAX -> number(value) to "bpm"
        ShareFigure.ENERGY -> number(value) to "kcal"
    }
    return FigureText(figure, number, unit, figureLabel(figure, pace))
}

/** Die Zahl, die von sich aus groß steht: der Aufstieg, wenn es bergig war, sonst die Distanz. */
fun defaultHero(session: Session): ShareFigure {
    val ascent = session.stats[Stat.ASCENT] ?: 0.0
    val meters = session.stats[Stat.DISTANCE] ?: 0.0
    return if (ascent >= 200 && ascent >= meters * 0.02) ShareFigure.ASCENT else ShareFigure.DISTANCE
}

/** „20.–26. April 2025“ */
fun dateRange(first: LocalDate, last: LocalDate): String {
    fun f(de: String, en: String, d: LocalDate) = DateTimeFormatter.ofPattern(tr(de, en), Texts.locale).format(d)
    return when {
        first == last -> f("d. MMMM yyyy", "d MMMM yyyy", first)
        first.year != last.year -> f("d. MMM yyyy", "d MMM yyyy", first) + " – " + f("d. MMM yyyy", "d MMM yyyy", last)
        first.month != last.month -> f("d. MMM", "d MMM", first) + " – " + f("d. MMM yyyy", "d MMM yyyy", last)
        else -> f("d.", "d", first) + "–" + f("d. MMMM yyyy", "d MMMM yyyy", last)
    }
}

private fun dateOf(session: Session): LocalDate = local(session.startMs, session.utcOffsetMin).toLocalDate()

private fun sportLine(session: Session): String =
    session.sport.label + " · " + DateTimeFormatter.ofPattern(tr("EE, d. MMMM yyyy", "EEE, d MMMM yyyy"), Texts.locale).format(dateOf(session))

/** Zeichnet das Bild; [tile] liefert, was an Kacheln da ist. */
fun drawPicture(content: PictureContent, tile: (TileKey) -> Bitmap?): DrawnPicture {
    val bitmap = Bitmap.createBitmap((content.width * content.pixels).roundToInt(), (content.height * content.pixels).roundToInt(), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.scale(content.pixels, content.pixels)
    val painter = Painter(canvas, content, tile)
    when (content.design) {
        PictureDesign.MAP -> painter.map()
        PictureDesign.SPEED -> painter.speed()
        PictureDesign.POSTER -> painter.poster()
        PictureDesign.NIGHT -> painter.night()
        PictureDesign.STORY -> painter.story()
        PictureDesign.STICKER -> painter.sticker()
        PictureDesign.TRIP_MAP -> painter.tripMap()
        PictureDesign.TRIP_DAYS -> painter.tripDays()
        PictureDesign.TRIP_STORY -> painter.tripStory()
        PictureDesign.PLAIN, PictureDesign.TRIP_PLAIN -> painter.plain()
    }
    return DrawnPicture(bitmap, painter.needed, painter.missing, painter.photoArea)
}

private enum class Look(saturation: Float, slope: Float, intercept: Float) {
    /** Die Karte tritt hinter die Spur zurück. */
    MUTED(0.55f, 0.86f, 0.12f), GREY(0f, 0.78f, 0.21f);

    val filter = ColorMatrixColorFilter(
        ColorMatrix().apply {
            setSaturation(saturation)
            postConcat(ColorMatrix(floatArrayOf(
                slope, 0f, 0f, 0f, intercept * 255, 0f, slope, 0f, 0f, intercept * 255,
                0f, 0f, slope, 0f, intercept * 255, 0f, 0f, 0f, 1f, 0f,
            )))
        }
    )
}

private class Painter(val canvas: Canvas, val content: PictureContent, val tile: (TileKey) -> Bitmap?) {
    val needed = LinkedHashSet<TileKey>()
    val missing = LinkedHashSet<TileKey>()
    var photoArea: RectF? = null
    val w = content.width.toFloat()
    val h = content.height.toFloat()
    val stages = content.trackColor?.let { color -> content.stages.map { PictureStage(it.track, it.day, color, it.name) } } ?: content.stages
    val sessions = stages.map { it.track.session }
    val figures = ShareFigure.entries.filter { it in content.figures }.mapNotNull { figureText(it, sessions) }
    val hero = content.hero?.let { figureText(it, sessions) }

    // ---------- Grundformen ----------

    fun fill(color: Int, alpha: Float = 1f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        this.alpha = ((color ushr 24) * alpha).roundToInt()
    }

    fun line(color: Int, width: Float, alpha: Float = 1f, blur: Float = 0f) = fill(color, alpha).apply {
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        if (blur > 0) maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
    }

    fun rect(x: Float, y: Float, width: Float, height: Float, color: Int, alpha: Float = 1f, radius: Float = 0f) =
        canvas.drawRoundRect(x, y, x + width, y + height, radius, radius, fill(color, alpha))

    fun font(size: Float, weight: Int, color: Int, spacing: Float = 0f) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        typeface = Typeface.create(Typeface.DEFAULT, weight, false)
        this.color = color
        letterSpacing = spacing / size
    }

    fun width(s: String, size: Float, weight: Int, spacing: Float = 0f) = font(size, weight, INK, spacing).measureText(s)

    /** Setzt eine Zeile. Was nicht in [room] passt, wird erst kleiner und dann gekürzt. */
    fun text(
        s: String, x: Float, y: Float, size: Float, color: Int = INK, weight: Int = 400,
        align: Paint.Align = Paint.Align.LEFT, spacing: Float = 0f, room: Float = Float.MAX_VALUE, smallest: Float = 0.6f,
    ) {
        val paint = font(size, weight, color, spacing)
        val natural = paint.measureText(s)
        if (natural > room) paint.textSize = size * max(smallest, room / natural * 0.98f)
        val shown = if (paint.measureText(s) > room) TextUtils.ellipsize(s, paint, room, TextUtils.TruncateAt.END).toString() else s
        paint.textAlign = align
        canvas.drawText(shown, x, y, paint)
    }

    /** Name und Symbol der App in der Ecke unten rechts, [inset] vom Rand. */
    fun mark(color: Int, inset: Float = 28f) {
        if (!content.mark) return
        val icon = 40f
        val left = w - inset - icon
        val top = h - inset - icon
        text(App.name, left - 10, top + icon / 2 + 8, 22f, color, 650, Paint.Align.RIGHT, 0.5f)
        val drawable = App.instance.getDrawable(R.mipmap.ic_launcher) as? AdaptiveIconDrawable ?: return
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(left, top, left + icon, top + icon, 9f, 9f, Path.Direction.CW) })
        // Die Ebenen eines solchen Symbols ragen ringsum um ein Viertel über das Sichtbare hinaus.
        val over = icon * AdaptiveIconDrawable.getExtraInsetFraction()
        for (layer in listOfNotNull(drawable.background, drawable.foreground)) {
            layer.setBounds((left - over).roundToInt(), (top - over).roundToInt(), (left + icon + over).roundToInt(), (top + icon + over).roundToInt())
            layer.draw(canvas)
        }
        canvas.restore()
    }

    val markRoom: Float get() = if (content.mark) 215f else 0f

    /** Legt das gewählte Foto formatfüllend in [area]; falsch, wenn keines gewählt ist. */
    fun photo(area: RectF): Boolean {
        val photo = content.photo ?: return false
        photoArea = area
        val place = content.photoPlace
        val scale = max(area.width() / photo.width, area.height() / photo.height) * place.zoom
        val pw = photo.width * scale
        val ph = photo.height * scale
        val left = area.centerX() - pw / 2 + place.x * (pw - area.width()) / 2
        val top = area.centerY() - ph / 2 + place.y * (ph - area.height()) / 2
        canvas.save()
        canvas.clipRect(area)
        canvas.drawBitmap(photo, null, RectF(left, top, left + pw, top + ph), Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.restore()
        return true
    }

    /** Dunkelt nach unten hin ab, damit helle Schrift auf jedem Foto lesbar ist. */
    fun shade(from: Float, to: Float, start: Int, end: Int) =
        canvas.drawRect(0f, from, w, to, Paint().apply { shader = LinearGradient(0f, from, 0f, to, start, end, Shader.TileMode.CLAMP) })

    fun columns(count: Int, least: Int, most: Int): Int = if (count <= most) max(count, least) else (count + 1) / 2
    fun rows(count: Int, least: Int, most: Int): Int = if (count == 0) 0 else (count + columns(count, least, most) - 1) / columns(count, least, most)

    /** Kennzahlen in Spalten; alle Werte gleich groß, höchstens zwei Zeilen. [y] ist die Grundlinie der ersten. */
    fun figures(
        list: List<FigureText>, x: Float, y: Float, width: Float, size: Float, least: Int, most: Int, rowHeight: Float,
        ink: Int = INK, sub: Int = INK3, capitals: Boolean = false,
    ) {
        if (list.isEmpty()) return
        val n = columns(list.size, least, most)
        val column = width / n
        val room = column - 30
        val widest = list.maxOf { width(it.value, size, 650) }
        val fitted = if (widest > room) size * room / widest else size
        for ((i, f) in list.withIndex()) {
            val cx = x + i % n * column
            val cy = y + i / n * rowHeight
            text(f.value, cx, cy, fitted, ink, 650)
            if (capitals) text(f.label.uppercase(Texts.locale), cx, cy + 30, 17f, sub, 600, spacing = 2f, room = room)
            else text(f.label, cx, cy + 32, 21f, sub, 500, room = room)
        }
    }

    // ---------- Karte und Spur ----------

    fun trackPath(track: ShareTrack, view: PictureView): Path {
        val path = Path()
        var lastX = 0f
        var lastY = 0f
        for (i in track.x.indices) {
            val x = view.x(track.x[i])
            val y = view.y(track.y[i])
            if (i == 0 || track.breaks[i]) path.moveTo(x, y)
            else if (abs(x - lastX) + abs(y - lastY) >= 1f || i == track.x.size - 1) path.lineTo(x, y)
            else continue
            lastX = x
            lastY = y
        }
        return path
    }

    fun levelTrack(track: ShareTrack, view: PictureView, levels: IntArray, colors: IntArray, width: Float) {
        val paths = Array(colors.size) { Path() }
        val current = IntArray(colors.size) { -1 }
        for (i in 1 until track.x.size) {
            if (track.breaks[i]) continue
            val c = levels[i]
            if (current[c] != i - 1) paths[c].moveTo(view.x(track.x[i - 1]), view.y(track.y[i - 1]))
            paths[c].lineTo(view.x(track.x[i]), view.y(track.y[i]))
            current[c] = i
        }
        for (c in colors.indices) canvas.drawPath(paths[c], line(colors[c], width))
    }

    fun dot(x: Float, y: Float, radius: Float, inside: Int, ring: Int, ringWidth: Float) {
        canvas.drawCircle(x, y, radius, fill(inside))
        canvas.drawCircle(x, y, radius, line(ring, ringWidth))
    }

    fun ends(track: ShareTrack, view: PictureView, color: Int) {
        dot(view.x(track.x.last()), view.y(track.y.last()), 13f, color, WHITE, 5f)
        dot(view.x(track.x.first()), view.y(track.y.first()), 13f, WHITE, color, 6f)
    }

    fun badge(x: Float, y: Float, label: String, color: Int, radius: Float) {
        dot(x, y, radius, color, WHITE, radius * 0.19f)
        text(label, x, y + radius * 0.37f, radius * 1.05f, WHITE, 750, Paint.Align.CENTER, room = radius * 1.7f, smallest = 0.4f)
    }

    fun tiles(view: PictureView, area: RectF, look: Look, prefer: Double) {
        canvas.save()
        canvas.clipRect(area)
        canvas.drawRect(area, fill(0xFFE8ECE8.toInt()))
        val style = content.mapStyle
        if (style.url != null) {
            // Im größeren Bild feinere Kacheln, sonst würde es nur größer und nicht schärfer.
            var z = view.tileZoom(prefer / content.pixels, style.maxZoom)
            fun list() = tilesIn(view, z, area.left.toDouble(), area.top.toDouble(), area.width().toDouble(), area.height().toDouble())
            var list = list()
            while (list.size > MAX_TILES && z > 0) {
                z--
                list = list()
            }
            val size = view.scale / (1 shl z)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = look.filter }
            // Kanten auf ganze Bildpunkte des fertigen Bildes.
            val k = content.pixels
            fun edge(v: Double) = (v * k).roundToInt() / k
            for ((tx, ty) in list) {
                val key = TileKey(style, z, tx, ty)
                needed += key
                val image = tile(key)
                if (image == null) {
                    missing += key
                    continue
                }
                // Auf ganze Bildpunkte, damit zwischen den Kacheln keine Fugen stehen.
                val l = edge(view.offsetX + tx * size)
                val t = edge(view.offsetY + ty * size)
                val r = edge(view.offsetX + (tx + 1) * size)
                val b = edge(view.offsetY + (ty + 1) * size)
                canvas.drawBitmap(image, null, RectF(l, t, r, b), paint)
            }
        }
        canvas.restore()
    }

    /** Maßstab links und der vorgeschriebene Vermerk rechts unten; ein Bild hat keine Links, deshalb steht die Adresse da. */
    fun mapNotes(view: PictureView, centerY: Double, bottom: Float, bar: Boolean = true) {
        var noteWidth = 0f
        if (content.mapStyle.url != null) {
            val note = content.mapStyle.attribution + " · openstreetmap.org/copyright"
            noteWidth = min(width(note, 18f, 400), w - 60)
            rect(w - 20 - noteWidth - 20, bottom - 42, noteWidth + 20, 32f, WHITE, 0.82f, 6f)
            text(note, w - 30 - noteWidth, bottom - 20, 18f, 0xFF333333.toInt(), room = noteWidth + 1)
        }
        if (!bar) return
        val mpp = view.metersPerPixel(centerY)
        val meters = scaleBarMeters(mpp, 240.0)
        val length = (meters / mpp).toFloat()
        val y = bottom - 26 - if (length + noteWidth > w - 150) 46 else 0
        rect(30f, y - 34, length + 20, 48f, WHITE, 0.82f, 8f)
        val bar = Path().apply { moveTo(40f, y - 6); rLineTo(0f, 10f); rLineTo(length, 0f); rLineTo(0f, -10f) }
        canvas.drawPath(bar, line(INK, 3f))
        text(if (meters < 1000) "$meters m" else "${meters / 1000} km", 42f, y - 12, 20f, INK, 600)
    }

    // ---------- Profile ----------

    fun profilePath(profile: ShareProfile, x: Float, y: Float, width: Float, height: Float, low: Double = profile.low, high: Double = profile.high, closed: Boolean): Path {
        val path = Path()
        val span = max(high - low, 10.0) // flaches Gelände soll flach aussehen
        val n = profile.values.size
        for (i in 0 until n) {
            val px = x + width * i / (n - 1)
            val py = (y + height - (profile.values[i] - low) / span * height).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        if (closed) {
            path.lineTo(x + width, y + height)
            path.lineTo(x, y + height)
            path.close()
        }
        return path
    }

    /** „638 bis 1.454 m“; bei gekürzter Spur nur, was zu sehen ist. */
    fun altitudeRange(track: ShareTrack): String {
        val profile = track.altitudeProfile ?: return ""
        val whole = track.x.size == track.session.fixes.size
        val low = track.session.stats[Stat.ALT_MIN]?.takeIf { whole } ?: profile.low
        val high = track.session.stats[Stat.ALT_MAX]?.takeIf { whole } ?: profile.high
        return tr("${number(low)} bis ${number(high)} m", "${number(low)} to ${number(high)} m")
    }

    fun shownKm(track: ShareTrack): String {
        val whole = track.x.size == track.session.fixes.size
        return km(track.session.stats[Stat.DISTANCE]?.takeIf { whole } ?: track.meters) + " km"
    }

    // ---------- Einzelne Aufzeichnung ----------

    val track get() = stages.first().track
    val session get() = track.session

    /** Der Platz für die Spur, nach Wunsch des Nutzers verkleinert und verschoben. */
    fun placed(left: Float, top: Float, width: Float, height: Float): RectF {
        val place = content.trackPlace
        val cx = left + width / 2 + place.x * w
        val cy = top + height / 2 + place.y * h
        val rw = max(width, 40f) * place.size / 2
        val rh = max(height, 40f) * place.size / 2
        return RectF(cx - rw, cy - rh, cx + rw, cy + rh)
    }

    fun fit(box: WorldBox, area: RectF) =
        fitView(box, area.left.toDouble(), area.top.toDouble(), area.width().toDouble(), area.height().toDouble())

    fun area(left: Float, top: Float, width: Float, height: Float) = fit(track.box, placed(left, top, width, height))

    fun map() {
        val rows = rows(figures.size, 4, 5)
        val profile = track.altitudeProfile
        val mapHeight = h - 450 - rows * 100 + if (profile == null) 170 else 0
        val color = content.trackColor ?: sportColor(session.sport.group)
        canvas.drawColor(WHITE)
        val view = area(60f, 60f, w - 120, mapHeight - 145)
        tiles(view, RectF(0f, 0f, w, mapHeight), Look.MUTED, 1.15)
        val path = trackPath(track, view)
        canvas.drawPath(path, line(WHITE, 15f, 0.95f))
        canvas.drawPath(path, line(color, 8f))
        ends(track, view, color)
        mapNotes(view, track.box.centerY, mapHeight)
        var y = mapHeight + 76
        text(sportLine(session).uppercase(Texts.locale), 60f, y, 24f, INK3, 600, spacing = 1.6f, room = w - 120)
        text(content.title, 60f, y + 78, 72f, INK, 700, spacing = -1f, room = w - 120)
        y += 172
        figures(figures, 60f, y, w - 120, 46f, 4, 5, 100f)
        if (profile != null) {
            val top = h - 236
            canvas.drawPath(profilePath(profile, 60f, top, w - 120, 140f, closed = true), fill(color, 0.13f))
            canvas.drawPath(profilePath(profile, 60f, top, w - 120, 140f, closed = false), line(color, 3.5f))
            text(tr("Höhe ", "Altitude ") + altitudeRange(track), 60f, h - 38, 22f, INK3, 500)
        }
        mark(INK3)
    }

    /** Nur die Karte mit der Spur oder den Spuren, bis an den Rand; ohne Titel, Zahlen und Schriftzug. */
    fun plain() {
        canvas.drawColor(WHITE)
        val box = boxOf(stages.map { it.track.box })
        val view = fit(box, placed(70f, 70f, w - 140, h - 140))
        tiles(view, RectF(0f, 0f, w, h), Look.MUTED, 1.15)
        val single = stages.size == 1
        val colors = stages.map { if (single) content.trackColor ?: sportColor(it.track.session.sport.group) else it.color }
        val paths = stages.map { trackPath(it.track, view) }
        for (p in paths) canvas.drawPath(p, line(WHITE, 15f, 0.95f))
        for ((i, p) in paths.withIndex()) canvas.drawPath(p, line(colors[i], 8f))
        if (content.kmMarks) kilometers(view, colors)
        if (content.endMarks) for ((i, stage) in stages.withIndex()) ends(stage.track, view, colors[i])
        if (content.dayMarks && !single) {
            val spots = badgeSpots(stages.map { it.track }.map { t -> FloatArray(t.x.size * 2) { if (it % 2 == 0) view.x(t.x[it / 2]) else view.y(t.y[it / 2]) } })
            for ((i, stage) in stages.withIndex()) badge(spots[i].first, spots[i].second, "${stage.day}", colors[i], 21f)
        }
        mapNotes(view, box.centerY, h, content.scaleBar)
    }

    /** Marken bei vollen Kilometern, über alle Etappen durchgezählt; höchstens etwa 40. Nichts in der Privatzone. */
    fun kilometers(view: PictureView, colors: List<Int>) {
        fun length(session: Session) = session.stats[Stat.DISTANCE] ?: session.distance?.values?.lastOrNull() ?: session.fixes.along.lastOrNull() ?: 0.0
        val total = stages.sumOf { length(it.track.session) }
        val step = listOf(1, 2, 5, 10, 20, 50, 100).firstOrNull { total / 1000 / it <= 40 } ?: 200
        var before = 0.0
        var km = step
        for ((i, stage) in stages.withIndex()) {
            val session = stage.track.session
            val end = before + length(session)
            while (km * 1000.0 <= end) {
                val time = session.timeAtDistance(km * 1000.0 - before)
                val position = time?.takeIf { it in stage.track.fromMs..stage.track.toMs }?.let { session.positionAt(it) }
                if (position != null) {
                    val x = view.x(mercatorX(position.second))
                    val y = view.y(mercatorY(position.first))
                    dot(x, y, 15f, WHITE, colors[i], 3f)
                    text("$km", x, y + 6, 16f, INK, 700, Paint.Align.CENTER, room = 24f, smallest = 0.5f)
                }
                km += step
            }
            before = end
        }
    }

    fun speed() {
        val top = speedTop(track.speed) ?: 1.0
        val rows = rows(figures.size, 4, 5)
        val mapHeight = h - 330 - rows * 84
        canvas.drawColor(WHITE)
        val view = area(60f, 125f, w - 120, mapHeight - 210)
        tiles(view, RectF(0f, 0f, w, mapHeight), Look.GREY, 1.15)
        canvas.drawPath(trackPath(track, view), line(WHITE, 16f))
        levelTrack(track, view, shareLevels(track.speed, 0.0, top, BLUES.size), BLUES, 9f)
        ends(track, view, BLUES.last())
        mapNotes(view, track.box.centerY, mapHeight)
        // Nordpfeil
        canvas.drawCircle(w - 74, 70f, 34f, fill(WHITE, 0.85f))
        canvas.drawPath(Path().apply { moveTo(w - 74, 44f); rLineTo(10f, 32f); rLineTo(-10f, -6f); rLineTo(-10f, 6f); close() }, fill(INK))
        text("N", w - 74, 96f, 17f, INK, 700, Paint.Align.CENTER)
        // Legende
        rect(26f, 14f, 388f, 92f, WHITE, 0.88f, 12f)
        text(tr("Tempo in km/h", "Speed in km/h"), 40f, 44f, 20f, INK2, 600)
        for (i in BLUES.indices) {
            rect(40f + i * 60, 56f, 58f, 12f, BLUES[i], radius = 3f)
            text(number(top * i / BLUES.size) + if (i == BLUES.size - 1) "+" else "", 40f + i * 60, 90f, 17f, INK2, 500)
        }
        text(sportLine(session).uppercase(Texts.locale), 60f, mapHeight + 40, 20f, INK3, 600, spacing = 1.4f, room = w - 120)
        text(content.title, 60f, mapHeight + 88, 46f, INK, 700, spacing = -0.5f, room = w - 120)
        mark(INK3)
        val base = mapHeight + 218
        track.speedProfile?.let { profile ->
            val n = profile.values.size
            val bar = (w - 120) / n
            val levels = shareLevels(profile.values, 0.0, top, BLUES.size)
            for (k in 0 until n) {
                val height = (min(profile.values[k], top) / top * 104).toFloat()
                canvas.drawRect(60 + k * bar, base - height, 60 + (k + 1) * bar + 0.3f, base, fill(BLUES[levels[k]]))
            }
        }
        canvas.drawLine(60f, base, w - 60, base, line(INK3, 1.5f))
        text("0 km", 60f, base + 26, 18f, INK3)
        text(tr("Tempo über der Strecke", "Speed along the route"), w / 2, base + 26, 18f, INK3, align = Paint.Align.CENTER)
        text(shownKm(track), w - 60, base + 26, 18f, INK3, align = Paint.Align.RIGHT)
        figures(figures, 60f, base + 86, w - 120, 38f, 4, 5, 84f)
    }

    fun poster() {
        val paper = 0xFFF5F0E6.toInt()
        val ink = 0xFF1C1B19.toInt()
        val rows = rows(figures.size, 3, 5)
        // Unten rechts im Rahmen steht der Schriftzug; dafür rückt alles etwas nach oben.
        val lift = (rows - 1).coerceAtLeast(0) * 90f + (if (content.mark) 36 else 0) + (1350 - h) - if (rows == 0) 90 else 0
        canvas.drawColor(paper)
        val profile = track.altitudeProfile
        val hasPhoto = photo(RectF(40f, 40f, w - 40, (if (profile != null) 858f else 1018f) - lift))
        canvas.drawRect(40f, 40f, w - 40, h - 40, line(ink, 2f).apply { strokeJoin = Paint.Join.MITER })
        val trackHeight = 690f - lift + if (profile == null) 160 else 0
        val view = area(85f, 90f, w - 170, trackHeight + 60)
        val path = trackPath(track, view)
        if (hasPhoto) canvas.drawPath(path, line(0xFF000000.toInt(), 15f, 0.45f, blur = 8f))
        canvas.drawPath(path, line(if (hasPhoto) WHITE else ink, if (hasPhoto) 7f else 6f))
        dot(view.x(track.x[0]), view.y(track.y[0]), 13f, YELLOW, ink, 4f)
        if (profile != null) {
            canvas.drawPath(profilePath(profile, 110f, 880 - lift, w - 220, 106f, closed = true), fill(ink, 0.9f))
            text(tr("Höhenprofil · ", "Elevation · ") + altitudeRange(track), 110f, 1014 - lift, 18f, ink, 500)
            text(shownKm(track), w - 110, 1014 - lift, 18f, ink, 500, Paint.Align.RIGHT)
        }
        text(content.title.uppercase(Texts.locale), 110f, 1122 - lift, 84f, ink, 800, spacing = 4f, room = w - 220, smallest = 0.45f)
        fun degrees(v: Double, plus: String, minus: String) = String.format(Texts.locale, "%.4f° %s", abs(v), if (v >= 0) plus else minus)
        val place = degrees(track.startLat, "N", "S") + "   " + degrees(track.startLon, tr("O", "E"), "W")
        text("$place   ·   ${sportLine(session)}", 110f, 1166 - lift, 22f, ink, 500, spacing = 1f, room = w - 220)
        figures(figures, 110f, 1250 - lift, w - 220, 52f, 3, 5, 90f, ink, ink, capitals = true)
        mark(ink, inset = 54f)
    }

    fun heroUnit(it: FigureText) =
        listOf(it.unit, if (it.figure == ShareFigure.ASCENT) tr("bergauf", "uphill") else it.label).filter(String::isNotEmpty).joinToString(" ")

    fun night() {
        val rest = figures.filter { it.figure != hero?.figure }
        val rows = rows(rest.size, 4, 5)
        val lift = (rows - 1).coerceAtLeast(0) * 96f + (1350 - h) - if (rows == 0) 96 else 0
        canvas.drawColor(NIGHT_BG)
        val hasPhoto = photo(RectF(0f, 0f, w, h))
        val tinted = hasPhoto && tinted
        if (tinted) shade(0f, h, 0x400B0F0E, 0x400B0F0E) else if (hasPhoto) shade(0f, h, 0x8C0B0F0E.toInt(), 0xE00B0F0E.toInt())
        val strong = if (tinted) blockInk else WHITE
        val soft = if (tinted) blockSoft else if (hasPhoto) 0xFFD5DBD8.toInt() else NIGHT_INK
        if (tinted) {
            val head = hero?.let { min(width(it.number, 150f, 750), w - 140 - width(heroUnit(it), 44f, 500)) + 18 + width(heroUnit(it), 44f, 500) } ?: 0f
            val line = width(sportLine(session).uppercase(Texts.locale), 24f, 600, 1.6f)
            tint(14f, 62f, min(w - 14, 90 + max(head, line)), if (hero == null) 140f else 286f)
            tint(14f, (if (track.altitudeProfile == null) 1160f else 905f) - lift, w - 14, h - 14)
        }
        text(sportLine(session).uppercase(Texts.locale), 60f, 110f, 24f, soft, 600, spacing = 1.6f, room = w - 120)
        var heroWidth = 0f
        hero?.let {
            val unit = heroUnit(it)
            val unitWidth = width(unit, 44f, 500)
            val numberWidth = min(width(it.number, 150f, 750), w - 140 - unitWidth)
            text(it.number, 60f, 248f, 150f, strong, 750, room = numberWidth + 1, smallest = 0.3f)
            text(unit, 60 + numberWidth + 18, 248f, 44f, strong, 500)
            heroWidth = numberWidth + 18 + unitWidth
        }
        val profile = track.altitudeProfile
        // Unter der großen Zahl oder neben ihr, je nachdem, wo die Spur größer wird.
        val bottom = (if (profile == null) 1140f else 890f) - lift
        val beside = 60 + heroWidth + 60
        val below = area(75f, 315f, w - 150, bottom - 315)
        val aside = area(beside, 90f, w - 75 - beside, bottom - 90)
        val view = if (w - 75 - beside > 200 && aside.scale > below.scale || bottom < 400) aside else below
        val path = trackPath(track, view)
        canvas.drawPath(path, line(YELLOW2, 16f, 0.35f, blur = 14f))
        canvas.drawPath(path, line(NIGHT_BG, 15f))
        if (profile != null) {
            val top = 920 - lift
            val low = profile.low
            val high = max(profile.high, low + 10)
            levelTrack(track, view, shareLevels(track.altitude, low, high, AMBER.size), AMBER, 8f)
            val levels = shareLevels(profile.values, low, high, AMBER.size)
            val bar = (w - 120) / levels.size
            for (k in levels.indices) {
                // Ein Sockel, damit auch der tiefste Punkt zu sehen ist.
                val height = (8 + (profile.values[k] - low) / (high - low) * 162).toFloat()
                canvas.drawRect(60 + k * bar, top + 170 - height, 60 + (k + 1) * bar + 0.4f, top + 170, fill(AMBER[levels[k]]))
            }
            text(altitudeRange(track) + tr(" · je heller, desto höher", " · the brighter, the higher"), 60f, top + 204, 20f, soft, 500)
            text(shownKm(track), w - 60, top + 204, 20f, soft, 500, Paint.Align.RIGHT)
        } else {
            canvas.drawPath(path, line(AMBER[4], 8f))
        }
        dot(view.x(track.x.last()), view.y(track.y.last()), 11f, WHITE, WHITE, 1f)
        dot(view.x(track.x[0]), view.y(track.y[0]), 11f, NIGHT_BG, WHITE, 5f)
        figures(rest, 60f, 1226 - lift, w - 120, 44f, 4, 5, 96f, strong, soft)
        text(content.title, 60f, h - 34, 24f, soft, 600, room = w - 120 - markRoom)
        mark(soft)
    }

    fun story() {
        if (!photo(RectF(0f, 0f, w, h))) drawRidges()
        // Mit Tönung braucht nur noch der Schriftzug in der Ecke einen dunkleren Grund.
        if (tinted) shade(h - 260, h, 0x00000000, 0x73000000) else shade(h - 1000, h, 0x00000000, 0xB8000000.toInt())
        // Oben und unten bleiben 250 px frei: Dort liegen in Story-Ansichten Profilzeile und Antwortfeld.
        val rows = rows(figures.size, 3, 4)
        val lift = (rows - 1).coerceAtLeast(0) * 98f + storyShift - if (rows == 0) 98 else 0
        val view = area(90f, storyTop, w - 180, 1330 - lift - storyTop)
        val path = trackPath(track, view)
        canvas.drawPath(path, line(0xFF000000.toInt(), 14f, 0.35f, blur = 8f))
        canvas.drawPath(path, line(WHITE, 7f))
        dot(view.x(track.x[0]), view.y(track.y[0]), 11f, YELLOW2, WHITE, 4f)
        storyBlock(sportLine(session).uppercase(Texts.locale), rows, lift)
    }

    val tinted: Boolean get() = content.tintAlpha > 0

    /** Auf heller Tönung steht dunkle Schrift. Was unter der Tönung liegt, ist unbekannt; gerechnet wird mit einem eher dunklen Foto. */
    val blockInk: Int
        get() = if (tinted && content.tintAlpha * Color.luminance(content.tintColor) + (1 - content.tintAlpha) * 0.15f > 0.35f) INK else WHITE
    val blockSoft: Int get() = if (tinted) blockInk else 0xD0FFFFFF.toInt()

    /** Die Tönung hinter dem Datenblock. */
    fun tint(left: Float, top: Float, right: Float, bottom: Float) {
        if (tinted) rect(left, top, right - left, bottom - top, content.tintColor, content.tintAlpha, 28f)
    }

    /** Datenblock der beiden Story-Entwürfe: Zeile, Titel, Zahlen. */
    fun storyBlock(line: String, rows: Int, lift: Float) {
        val last = if (rows == 0) 1494 - lift + 36 else 1580 - lift + (rows - 1) * 98 + 58
        tint(50f, 1356 - lift, w - 50, last)
        text(line, 90f, 1410 - lift, 24f, blockSoft, 600, spacing = 1.6f, room = w - 180)
        text(content.title, 90f, 1494 - lift, 84f, blockInk, 750, spacing = -1f, room = w - 180)
        figures(figures, 90f, 1580 - lift, w - 180, 50f, 3, 4, 98f, blockInk, blockSoft)
        mark(0xD0FFFFFF.toInt())
    }

    /** Die Maße der Story gelten für 9:16 mit freiem Rand unten; andere Formate brauchen diesen Rand nicht. */
    val storyShift: Float get() = if (h >= 1900) 0f else 1720 - h

    val storyTop: Float get() = if (h >= 1900) 270f else 80f

    /** Hintergrund, solange kein Foto gewählt ist: Himmel und Bergrücken. */
    fun drawRidges() {
        val sky = LinearGradient(
            0f, 0f, 0f, h, intArrayOf(0xFF27506B.toInt(), 0xFFD98A5A.toInt(), 0xFFF3C98B.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, Paint().apply { shader = sky })
        val ridges = listOf(Triple(1060 * h / 1920, 150, 0xFF6D6A80), Triple(1210 * h / 1920, 190, 0xFF4D5266), Triple(1400 * h / 1920, 220, 0xFF2F3A48), Triple(1620 * h / 1920, 160, 0xFF1B2530))
        for ((k, ridge) in ridges.withIndex()) {
            val path = Path().apply { moveTo(0f, h) }
            for (x in 0..w.toInt() step 12) {
                val wave = 0.55 * sin(x / (190.0 + 40 * k) + k * 1.7) + 0.45 * sin(x / (71.0 + 13 * k) + k)
                path.lineTo(x.toFloat(), (ridge.first - ridge.second * wave).toFloat())
            }
            path.lineTo(w, h)
            path.close()
            canvas.drawPath(path, fill(ridge.third.toInt()))
        }
    }

    /** Ohne Hintergrund (durchsichtig), zum Auflegen auf ein eigenes Bild. */
    fun sticker() {
        val ink = if (content.lightInk) WHITE else INK
        val halo = if (content.lightInk) 0xFF000000.toInt() else WHITE
        val view = area(40f, 40f, 460f, 460f)
        val path = trackPath(track, view)
        canvas.drawPath(path, line(halo, 13f, 0.3f, blur = 7f))
        canvas.drawPath(path, line(ink, 7f))
        val x = 540f
        val room = w - x - 40
        val rest = figures.filter { it.figure != hero?.figure }
        val lines = (rest.size + 2) / 3
        var y = 246f - lines * 45 // Block senkrecht etwa mittig
        val end = y + (if (hero != null) 106 else 0) + (if (rest.isEmpty()) 0 else 62 + (lines - 1) * 76 + 27) + 24
        tint(x - 26, y - 66, w - 14, min(end, h - 74))
        text(content.title, x, y, 56f, ink, 750, spacing = -0.5f, room = room)
        hero?.let {
            y += 106
            val unitWidth = if (it.unit.isEmpty()) 0f else width(it.unit, 40f, 500) + 12
            val numberWidth = min(width(it.number, 96f, 750), room - unitWidth)
            text(it.number, x, y, 96f, ink, 750, room = numberWidth + 1, smallest = 0.4f)
            if (it.unit.isNotEmpty()) text(it.unit, x + numberWidth + 12, y, 40f, ink, 500)
        }
        if (rest.isNotEmpty()) {
            y += 62
            val column = room / min(3, rest.size)
            val widest = rest.maxOf { width(it.value, 34f, 650) }
            val size = min(34f, 34f * (column - 14) / widest)
            for ((i, f) in rest.withIndex()) {
                val cx = x + i % 3 * column
                val cy = y + i / 3 * 76
                text(f.value, cx, cy, size, ink, 650)
                text(f.label, cx, cy + 27, 19f, ink, 500, room = column - 12)
            }
        }
        mark(ink)
    }

    // ---------- Reise ----------

    fun tripLine(): String {
        val dates = sessions.map { dateOf(it) }
        val days = dates.distinct().size
        return "${dateRange(dates.min(), dates.max())} · ${if (days == 1) tr("1 Tag", "1 day") else tr("$days Tage", "$days days")}".uppercase(Texts.locale)
    }

    fun stageLine(stage: PictureStage): String = listOfNotNull(
        dayBrief(dateOf(stage.track.session)), stage.track.session.sport.label.takeIf { it != stage.name },
        stage.track.session.stats[Stat.DURATION]?.let { durationShort(it) },
    ).joinToString(" · ")

    fun tileLine(stage: PictureStage): String = listOfNotNull(
        dayMonth(dateOf(stage.track.session)), stage.track.session.sport.label.takeIf { it != stage.name },
        stage.track.session.stats[Stat.DURATION]?.let { durationShort(it) },
    ).joinToString(" · ")

    fun stageNumbers(stage: PictureStage): String {
        val stats = stage.track.session.stats
        return listOfNotNull(km(stats[Stat.DISTANCE] ?: stage.track.meters) + " km", stats[Stat.ASCENT]?.let { "↑ ${number(it)} m" }).joinToString(" · ")
    }

    val tripLow = stages.mapNotNull { it.track.altitudeProfile?.low }.minOrNull()
    val tripHigh = stages.mapNotNull { it.track.altitudeProfile?.high }.maxOrNull()

    fun tripMap() {
        val rows = rows(figures.size, 4, 5)
        val listRows = (stages.size + listColumns - 1) / listColumns
        // Die Karte bekommt, was die Liste nicht braucht, mindestens aber gut zwei Fünftel.
        val mapHeight = max(h - 80 - (178 + rows * 84) - listRows * 132, h * 0.42f)
        canvas.drawColor(WHITE)
        val far = farStages(stages.map { it.track.box }, (w / mapHeight).toDouble())
        val near = stages.indices.filter { it !in far }
        val box = boxOf(near.map { stages[it].track.box })
        // Ist etwas abseits, bleibt rechts Platz für das Lagekärtchen.
        val right = if (far.isEmpty()) 55f else 345f
        val view = fit(box, placed(55f, 55f, w - 55 - right, mapHeight - 140))
        tiles(view, RectF(0f, 0f, w, mapHeight), Look.MUTED, 1.0)
        val paths = near.map { trackPath(stages[it].track, view) }
        for (p in paths) canvas.drawPath(p, line(WHITE, 13f))
        for ((k, i) in near.withIndex()) canvas.drawPath(paths[k], line(stages[i].color, 7f))
        val spots = badgeSpots(near.map { i -> stages[i].track.let { t -> FloatArray(t.x.size * 2) { if (it % 2 == 0) view.x(t.x[it / 2]) else view.y(t.y[it / 2]) } } })
        for ((k, i) in near.withIndex()) badge(spots[k].first, spots[k].second, "${stages[i].day}", stages[i].color, 21f)
        mapNotes(view, box.centerY, mapHeight)
        if (far.isNotEmpty()) inset(far, near, view, mapHeight)

        text(tripLine(), 60f, mapHeight + 54, 22f, INK3, 600, spacing = 1.6f, room = w - 120)
        text(content.title, 60f, mapHeight + 122, 64f, INK, 750, spacing = -1f, room = w - 120)
        figures(figures, 60f, mapHeight + 186, w - 120, 40f, 4, 5, 84f)
        val top = mapHeight + 156 + rows * 84
        rect(60f, top, w - 120, 2f, 0xFFDDE3DF.toInt())
        val profiles = stageList(top + 22, h - 80)
        if (tripLow != null && tripHigh != null && profiles) {
            text(
                tr("Höhenprofile im selben Maßstab, ${number(tripLow)} bis ${number(tripHigh)} m", "Elevation at the same scale, ${number(tripLow)} to ${number(tripHigh)} m"),
                60f, h - 38, 20f, INK3, 500,
            )
        }
        mark(INK3)
    }

    /** Lagekärtchen: die ganze Reise klein, der Ausschnitt der großen Karte als Rahmen. */
    fun inset(far: Set<Int>, near: List<Int>, main: PictureView, mapHeight: Float) {
        val iw = 266f
        val ih = min(372f, mapHeight - 110)
        val ix = w - iw - 30
        val iy = 30f
        val area = RectF(ix, iy, ix + iw, iy + ih)
        canvas.drawRoundRect(ix - 7, iy - 7, ix + iw + 7, iy + ih + 7, 14f, 14f, fill(0xFF000000.toInt(), 0.25f).apply { maskFilter = BlurMaskFilter(6f, BlurMaskFilter.Blur.NORMAL) })
        rect(ix - 6, iy - 6, iw + 12, ih + 12, WHITE, radius = 10f)
        val view = fitView(boxOf(stages.map { it.track.box }), ix + 45.0, iy + 45.0, iw - 90.0, ih - 130.0)
        tiles(view, area, Look.MUTED, 0.55)
        fun x(pixel: Float) = view.x((pixel - main.offsetX) / main.scale)
        fun y(pixel: Float) = view.y((pixel - main.offsetY) / main.scale)
        canvas.save()
        canvas.clipRect(area)
        canvas.drawRect(x(0f), y(0f), x(w), y(mapHeight), fill(INK, 0.10f))
        canvas.drawRect(x(0f), y(0f), x(w), y(mapHeight), line(INK, 2.5f))
        for (i in far) badge(view.x(stages[i].track.box.centerX), view.y(stages[i].track.box.centerY), "${stages[i].day}", stages[i].color, 17f)
        canvas.restore()
        val gap = far.minOf { i ->
            near.minOf { j -> haversine(stages[i].track.startLat, stages[i].track.startLon, stages[j].track.startLat, stages[j].track.startLon) }
        } / 1000
        val rounded = if (gap >= 20) (gap / 5).roundToInt() * 5 else gap.roundToInt()
        rect(ix, iy + ih - 40, iw, 40f, WHITE, 0.88f)
        val days = far.map { stages[it].day }.distinct().sorted().joinToString(", ")
        text(tr("Tag $days · rund $rounded km entfernt", "Day $days · about $rounded km away"), ix + 10, iy + ih - 13, 17f, INK2, 600, room = iw - 20)
    }

    val listColumns: Int get() = ((w - 80) / 480).toInt()

    /** Wahr, wenn Platz für die kleinen Höhenprofile war. Alle Etappen in Spalten; je mehr es sind, desto knapper. */
    fun stageList(top: Float, bottom: Float): Boolean {
        val most = listColumns * ((bottom - top) / 48).toInt()
        val hidden = if (stages.size > most) stages.size - most + 1 else 0
        val shown = stages.dropLast(hidden)
        val rows = ceil((shown.size + if (hidden > 0) 1 else 0) / listColumns.toFloat())
        val row = min(132f, (bottom - top) / rows)
        fun place(i: Int) = (60 + i % listColumns * (w - 80) / listColumns) to (top + i / listColumns * row)
        for ((i, stage) in shown.withIndex()) {
            val (x, y) = place(i)
            if (row >= 104) {
                badge(x + 22, y + 26, "${stage.day}", stage.color, 22f)
                text(stage.name, x + 62, y + 24, 27f, INK, 650, room = 380f, smallest = 0.8f)
                text(stageLine(stage), x + 62, y + 56, 20f, INK3, 500, room = 380f)
                text(stageNumbers(stage), x + 62, y + 92, 22f, INK2, 550, room = 252f)
                val profile = stage.track.altitudeProfile ?: continue
                canvas.drawPath(profilePath(profile, x + 322, y + 68, 128f, 30f, tripLow!!, tripHigh!!, closed = true), fill(stage.color, 0.22f))
                canvas.drawPath(profilePath(profile, x + 322, y + 68, 128f, 30f, tripLow, tripHigh, closed = false), line(stage.color, 2.5f))
            } else if (row >= 62) {
                badge(x + 20, y + 26, "${stage.day}", stage.color, 19f)
                text(stage.name, x + 54, y + 22, 23f, INK, 650, room = 396f, smallest = 0.8f)
                text("${dayBrief(dateOf(stage.track.session))} · ${stageNumbers(stage)}", x + 54, y + 49, 19f, INK3, 500, room = 396f)
            } else {
                badge(x + 18, y + 22, "${stage.day}", stage.color, 16f)
                text(stage.name, x + 46, y + 29, 21f, INK, 600, room = 280f, smallest = 0.85f)
                text(km(stage.track.session.stats[Stat.DISTANCE] ?: stage.track.meters) + " km", x + 450, y + 29, 20f, INK2, 500, Paint.Align.RIGHT)
            }
        }
        if (hidden > 0) {
            val (x, y) = place(shown.size)
            text(tr("und $hidden weitere", "and $hidden more"), x + 46, y + 29, 21f, INK3, 500)
        }
        return row >= 104
    }

    fun tripDays() {
        canvas.drawColor(0xFFF4F7F5.toInt())
        text(tripLine(), 60f, 92f, 22f, INK3, 600, spacing = 1.6f, room = w - 120)
        text(content.title, 60f, 164f, 68f, INK, 750, spacing = -1f, room = w - 120)
        val rows = rows(figures.size, 4, 5)
        figures(figures, 60f, 232f, w - 120, 42f, 4, 5, 84f)
        val top = 196f + rows * 84
        val hasBand = tripLow != null && tripHigh != null
        val bottom = if (hasBand) h - 280 else h - 80

        val most = 24
        val hidden = if (stages.size > most) stages.size - most + 1 else 0
        val shown = stages.dropLast(hidden)
        val cells = shown.size + if (hidden > 0) 1 else 0
        // So viele Spalten, dass die Kacheln möglichst groß werden (Seitenverhältnis wie im Entwurf).
        val gap = 18f
        fun cell(columns: Int): Pair<Float, Float> {
            val lines = (cells + columns - 1) / columns
            return (w - 120 - gap * (columns - 1)) / columns to (bottom - top - gap * (lines - 1)) / lines
        }
        val columns = (1..12).maxBy { val (a, b) = cell(it); min(a / 306, b / 372) }
        val (cw, ch) = cell(columns)
        val f = min(cw / 306, ch / 372).coerceIn(0.45f, 1.3f)
        // Eine Schriftgröße für alle Kacheln, sonst wirkt die Reihe unruhig.
        val lineSize = max(18 * f, 15f)
        val fitted = lineSize * min(1f, 0.98f * (cw - 48 * f) / shown.maxOf { width(tileLine(it), lineSize, 500) })
        for ((i, stage) in shown.withIndex()) {
            dayTile(stage, 60 + i % columns * (cw + gap), top + i / columns * (ch + gap), cw, ch, f, fitted)
        }
        if (hidden > 0) {
            val i = shown.size
            text(tr("und $hidden weitere", "and $hidden more"), 60 + i % columns * (cw + gap) + cw / 2, top + i / columns * (ch + gap) + ch / 2, 20f, INK3, 500, Paint.Align.CENTER, room = cw - 10)
        }
        if (hasBand) altitudeBand(h - 232, 130f, tripLow!!, tripHigh!!)
        mark(INK3)
    }

    fun dayTile(stage: PictureStage, x: Float, y: Float, cw: Float, ch: Float, f: Float, lineSize: Float) {
        val track = stage.track
        val small = f < 0.62f || lineSize < 13f
        rect(x, y, cw, ch, WHITE, radius = 26 * f)
        val pad = 24 * f
        // Schrift nie kleiner als lesbar; dafür fallen in kleinen Kacheln Zeilen weg.
        val nameSize = max(25 * f, 17f)
        val numberSize = max(22 * f, 15f)
        val numbersY = y + ch - 22 * f
        val lineY = numbersY - numberSize - 11 * f
        val nameY = (if (small) numbersY - numberSize else lineY - lineSize) - 9 * f
        val trackTop = y + 58 * f
        val view = fitView(track.box, x + 40.0 * f, trackTop.toDouble(), cw - 80.0 * f, (nameY - nameSize - 16 * f - trackTop).toDouble().coerceAtLeast(20.0))
        canvas.drawPath(trackPath(track, view), line(stage.color, max(5 * f, 3f)))
        dot(view.x(track.x[0]), view.y(track.y[0]), 7 * f, WHITE, stage.color, 4 * f)
        badge(x + 40 * f, y + 40 * f, "${stage.day}", stage.color, 20 * f)
        // Jede Etappe füllt ihre Kachel; der Balken sagt, wie groß sie ist.
        val mpp = view.metersPerPixel(track.box.centerY)
        val meters = scaleBarMeters(mpp, 86.0 * f)
        val length = (meters / mpp).toFloat()
        canvas.drawPath(Path().apply { moveTo(x + cw - pad - length, y + 36 * f); rLineTo(0f, 8 * f); rLineTo(length, 0f); rLineTo(0f, -8 * f) }, line(INK3, 2f))
        text(if (meters < 1000) "$meters m" else "${meters / 1000} km", x + cw - pad, y + 30 * f, max(16 * f, 12f), INK3, 600, Paint.Align.RIGHT)
        text(stage.name, x + pad, nameY, nameSize, INK, 650, room = cw - 2 * pad, smallest = 0.8f)
        if (!small) text(tileLine(stage), x + pad, lineY, lineSize, INK3, 500, room = cw - 2 * pad)
        text(stageNumbers(stage), x + pad, numbersY, numberSize, INK2, 550, room = cw - 2 * pad)
    }

    /** Höhe über die ganze Reise; jede Etappe so breit wie ihre Strecke. */
    fun altitudeBand(top: Float, height: Float, low: Double, high: Double) {
        text(tr("Höhe über die ganze Reise · jede Etappe so breit wie ihre Strecke", "Elevation over the whole trip · each stage as wide as its distance"), 60f, top - 14, 20f, INK3, 500, room = w - 120)
        val gap = if (stages.size <= 12) 6f else 2f
        val total = stages.sumOf { max(it.track.meters, 1.0) }
        val room = w - 120 - gap * (stages.size - 1)
        var x = 60f
        var labelEnd = 0f
        for (stage in stages) {
            val width = (room * max(stage.track.meters, 1.0) / total).toFloat()
            stage.track.altitudeProfile?.let { canvas.drawPath(profilePath(it, x, top, width, height, low, high, closed = true), fill(stage.color, 0.85f)) }
            // Nummern sehr kurzer Etappen lägen aufeinander.
            if (x + width / 2 - 12 > labelEnd) {
                text("${stage.day}", x + width / 2, top + height + 28, 20f, INK2, 700, Paint.Align.CENTER)
                labelEnd = x + width / 2 + 12
            }
            x += width + gap
        }
        text(tr("${number(low)} bis ${number(high)} m", "${number(low)} to ${number(high)} m"), 60f, h - 34, 20f, INK3, 500)
    }

    /** Alle Etappen über einem Foto. Liegen Tage weit auseinander, bekommt jede Etappe ihre eigene Zeichnung. */
    fun tripStory() {
        if (!photo(RectF(0f, 0f, w, h))) drawRidges()
        if (tinted) shade(h - 260, h, 0x00000000, 0x73000000) else shade(400f, h, 0x00000000, 0xD0000000.toInt())
        val rows = rows(figures.size, 3, 4)
        val hasBand = tripLow != null && tripHigh != null
        val lift = (rows - 1).coerceAtLeast(0) * 98f + storyShift - if (rows == 0) 98 else 0
        val area = placed(90f, storyTop, w - 180, (if (hasBand) 1205f else 1330f) - lift - storyTop)
        val top = area.top
        val bottom = area.bottom
        fun stroke(path: Path, color: Int, width: Float) {
            canvas.drawPath(path, line(0xFF000000.toInt(), width * 2, 0.4f, blur = 8f))
            canvas.drawPath(path, line(WHITE, width + 5))
            canvas.drawPath(path, line(color, width))
        }
        if (farStages(stages.map { it.track.box }, (area.width() / area.height()).toDouble()).isEmpty()) {
            val view = fit(boxOf(stages.map { it.track.box }), RectF(area.left + 20, top + 20, area.right - 20, bottom - 20))
            for (stage in stages) stroke(trackPath(stage.track, view), stage.color, 7f)
            val spots = badgeSpots(stages.map { it.track }.map { t -> FloatArray(t.x.size * 2) { if (it % 2 == 0) view.x(t.x[it / 2]) else view.y(t.y[it / 2]) } })
            for ((i, stage) in stages.withIndex()) badge(spots[i].first, spots[i].second, "${stage.day}", stage.color, 20f)
        } else {
            val most = 20
            val hidden = if (stages.size > most) stages.size - most + 1 else 0
            val shown = stages.dropLast(hidden)
            val cells = shown.size + if (hidden > 0) 1 else 0
            fun cell(columns: Int): Pair<Float, Float> = area.width() / columns to (bottom - top) / ((cells + columns - 1) / columns)
            val columns = (1..10).maxBy { val (a, b) = cell(it); min(a, b) }
            val (cw, ch) = cell(columns)
            val f = (min(cw, ch) / 280).coerceIn(0.45f, 1.3f)
            for ((i, stage) in shown.withIndex()) {
                val x = area.left + i % columns * cw
                val y = top + i / columns * ch
                val view = fitView(stage.track.box, x + 56.0 * f, y + 30.0 * f, cw - 96.0 * f, ch - 60.0 * f)
                stroke(trackPath(stage.track, view), stage.color, 6 * f)
                badge(x + 22 * f, y + 30 * f, "${stage.day}", stage.color, 20 * f)
            }
            if (hidden > 0) {
                val i = shown.size
                text(tr("und $hidden weitere", "and $hidden more"), area.left + (i % columns + 0.5f) * cw, top + (i / columns + 0.5f) * ch, 22f, WHITE, 600, Paint.Align.CENTER, room = cw - 10)
            }
        }
        if (hasBand) {
            val gap = if (stages.size <= 12) 6f else 2f
            val total = stages.sumOf { max(it.track.meters, 1.0) }
            var x = 90f
            for (stage in stages) {
                val width = ((w - 180 - gap * (stages.size - 1)) * max(stage.track.meters, 1.0) / total).toFloat()
                stage.track.altitudeProfile?.let { canvas.drawPath(profilePath(it, x, 1240 - lift, width, 100f, tripLow!!, tripHigh!!, closed = true), fill(stage.color, 0.95f)) }
                x += width + gap
            }
        }
        storyBlock(tripLine(), rows, lift)
    }
}
