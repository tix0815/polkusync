"""Erzeugt das App-Symbol aus einer Beschreibung: Android-Vektoren, eine SVG-Vorschau und das Symbol für die README.

  python3 tools/make_icon.py app/src/main/res /tmp/vorschau.svg ../docs/icon.svg     (in android/)

Schreibt res/mipmap-anydpi/ic_launcher.xml, die drei Ebenen in res/drawable und ic_notification.xml.
Das dritte Argument ist freiwillig: dasselbe Symbol als einzelne SVG-Datei (abgerundetes Quadrat).
"""
import re, sys, pathlib

RES = pathlib.Path(sys.argv[1]); PREVIEW = pathlib.Path(sys.argv[2])
ICON = pathlib.Path(sys.argv[3]) if len(sys.argv) > 3 else None

# Zeichenfläche des adaptiven Symbols: 108 x 108, sicher sichtbar ist der Kreis mit Radius 33 um die Mitte.
# Grundfarbe: Gelb wie RAL 1028 (Melonengelb, etwa #F4A900). Hügel Ton in Ton dunkler, Pfad und Sonne weiß.
SKY_TOP, SKY_BOTTOM = "#FFC02A", "#F4A900"
HILL_BACK, HILL_FRONT = "#EB9400", "#DB7E00"
SUN, SUN_GLOW = "#FFFBEA", "#FFFFFF"
TRAIL = "#FFFFFF"
SHADOW = "#B25E00"
DOT_CORE = "#DB7E00"

HILL_BACK_PATH = "M0,66 C16,50 34,48 50,60 C64,70 84,58 108,50 L108,108 L0,108 Z"
HILL_FRONT_PATH = "M0,82 C22,66 44,68 62,78 C78,87 94,82 108,72 L108,108 L0,108 Z"
# Der Pfad: weiche Kehren vom Startpunkt unten links hinauf zur Sonne.
TRAIL_PATH = "M35,77 C50,78 67,74 67,64 C67,54 43,58 43,48 C43,40 55,38 66,37"
START = (35, 77)
SUN_AT = (72, 34)

def circle(cx, cy, r):
    return f"M{cx - r},{cy} a{r},{r} 0 1,0 {2 * r},0 a{r},{r} 0 1,0 {-2 * r},0"

HEAD = '<?xml version="1.0" encoding="utf-8"?>\n'

def vector(body, size=108, aapt=False):
    ns = ' xmlns:aapt="http://schemas.android.com/aapt"' if aapt else ''
    return (HEAD + f'<vector xmlns:android="http://schemas.android.com/apk/res/android"{ns}\n'
            f'    android:width="{size}dp"\n    android:height="{size}dp"\n'
            f'    android:viewportWidth="{size}"\n    android:viewportHeight="{size}">\n{body}</vector>\n')

def fill(path, color, alpha=None):
    a = f'\n        android:fillAlpha="{alpha}"' if alpha is not None else ''
    return f'    <path\n        android:fillColor="{color}"{a}\n        android:pathData="{path}" />\n'

def stroke(path, color, width):
    return (f'    <path\n        android:fillColor="#00000000"\n        android:pathData="{path}"\n'
            f'        android:strokeColor="{color}"\n        android:strokeLineCap="round"\n'
            f'        android:strokeLineJoin="round"\n        android:strokeWidth="{width}" />\n')

background = (
    '    <path android:pathData="M0,0h108v108h-108z">\n'
    '        <aapt:attr name="android:fillColor">\n'
    '            <gradient android:type="linear" android:startX="54" android:startY="0" android:endX="54" android:endY="108">\n'
    f'                <item android:offset="0" android:color="{SKY_TOP}" />\n'
    f'                <item android:offset="1" android:color="{SKY_BOTTOM}" />\n'
    '            </gradient>\n'
    '        </aapt:attr>\n'
    '    </path>\n'
    + fill(circle(*SUN_AT, 15), SUN_GLOW, 0.38)
    + fill(circle(*SUN_AT, 9.5), SUN)
    + fill(HILL_BACK_PATH, HILL_BACK)
    + fill(HILL_FRONT_PATH, HILL_FRONT)
)
# Ein weicher Schatten unter dem Pfad hebt ihn vom Gelb ab.
SHADOW_PATH = re.sub(r"(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)", lambda m: f"{float(m.group(1)) + 0.6:g},{float(m.group(2)) + 1.8:g}", TRAIL_PATH)

def soft(path, color, width, alpha):
    return stroke(path, color, width).replace('android:strokeColor', f'android:strokeAlpha="{alpha}"\n        android:strokeColor')

foreground = (
    soft(SHADOW_PATH, SHADOW, 7.5, 0.28)
    + fill(circle(START[0] + 0.6, START[1] + 1.8, 7), SHADOW, 0.28)
    + stroke(TRAIL_PATH, TRAIL, 6.5)
    + fill(circle(*START, 6.5), TRAIL)
    + fill(circle(*START, 3), DOT_CORE)
)
monochrome = (
    stroke(TRAIL_PATH, "#FFFFFF", 6.5)
    + fill(circle(*START, 6.5), "#FFFFFF")
    + fill(circle(*SUN_AT, 7), "#FFFFFF")
)
adaptive = (HEAD + '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
            '    <background android:drawable="@drawable/ic_launcher_background" />\n'
            '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
            '    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n'
            '</adaptive-icon>\n')

# Benachrichtigung: derselbe Pfad, auf 24 x 24 verkleinert (Ausschnitt 24..84 der großen Fläche).
def small(x, y):
    return (round((x - 24) * 24 / 60, 2), round((y - 26) * 24 / 60, 2))
pts = [(35, 77), (50, 78), (67, 74), (67, 64), (67, 54), (43, 58), (43, 48), (43, 40), (55, 38), (66, 37)]
p = [small(*q) for q in pts]
small_trail = (f"M{p[0][0]},{p[0][1]} C{p[1][0]},{p[1][1]} {p[2][0]},{p[2][1]} {p[3][0]},{p[3][1]} "
               f"C{p[4][0]},{p[4][1]} {p[5][0]},{p[5][1]} {p[6][0]},{p[6][1]} C{p[7][0]},{p[7][1]} {p[8][0]},{p[8][1]} {p[9][0]},{p[9][1]}")
sx, sy = small(*START)
notification = vector(stroke(small_trail, "#FFFFFF", 2.4) + fill(circle(sx, sy, 2.6), "#FFFFFF"), size=24)

(RES / "drawable").mkdir(parents=True, exist_ok=True)
(RES / "mipmap-anydpi").mkdir(parents=True, exist_ok=True)
(RES / "drawable/ic_launcher_background.xml").write_text(vector(background, aapt=True))
(RES / "drawable/ic_launcher_foreground.xml").write_text(vector(foreground))
(RES / "drawable/ic_launcher_monochrome.xml").write_text(vector(monochrome))
(RES / "drawable/ic_notification.xml").write_text(notification)
(RES / "mipmap-anydpi/ic_launcher.xml").write_text(adaptive)

def svg_layers():
    return (f'<defs><linearGradient id="sky" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="{SKY_TOP}"/>'
            f'<stop offset="1" stop-color="{SKY_BOTTOM}"/></linearGradient></defs>'
            f'<rect width="108" height="108" fill="url(#sky)"/>'
            f'<path d="{circle(*SUN_AT, 15)}" fill="{SUN_GLOW}" fill-opacity="0.38"/><path d="{circle(*SUN_AT, 9.5)}" fill="{SUN}"/>'
            f'<path d="{HILL_BACK_PATH}" fill="{HILL_BACK}"/><path d="{HILL_FRONT_PATH}" fill="{HILL_FRONT}"/>'
            f'<path d="{SHADOW_PATH}" fill="none" stroke="{SHADOW}" stroke-opacity="0.28" stroke-width="7.5" stroke-linecap="round" stroke-linejoin="round"/>'
            f'<path d="{circle(START[0] + 0.6, START[1] + 1.8, 7)}" fill="{SHADOW}" fill-opacity="0.28"/>'
            f'<path d="{TRAIL_PATH}" fill="none" stroke="{TRAIL}" stroke-width="6.5" stroke-linecap="round" stroke-linejoin="round"/>'
            f'<path d="{circle(*START, 6.5)}" fill="{TRAIL}"/><path d="{circle(*START, 3)}" fill="{DOT_CORE}"/>')

# Vorschau: so schneiden Startbildschirme das Symbol zu (Kreis, abgerundetes Quadrat), dazu klein, einfarbig und die Benachrichtigung.
tiles = []
def tile(x, y, clip, scale=1.0):
    tiles.append(f'<g transform="translate({x},{y}) scale({scale})"><g clip-path="url(#{clip})"><g transform="translate(-18,-18)">{svg_layers()}</g></g></g>')
tile(14, 14, "round"); tile(104, 14, "squircle"); tile(14, 104, "round", 0.5); tile(60, 104, "squircle", 0.5)
mono = (f'<g transform="translate(104,104) scale(0.5)"><g clip-path="url(#round)"><rect width="72" height="72" fill="#2B3A36"/><g transform="translate(-18,-18)">'
        f'<path d="{TRAIL_PATH}" fill="none" stroke="#CFE9E1" stroke-width="6.5" stroke-linecap="round" stroke-linejoin="round"/>'
        f'<path d="{circle(*START, 6.5)}" fill="#CFE9E1"/><path d="{circle(*SUN_AT, 7)}" fill="#CFE9E1"/></g></g></g>')
note = (f'<g transform="translate(150,104)"><rect width="36" height="36" rx="8" fill="#22302C"/><g transform="translate(0,0) scale(1.5)">'
        f'<path d="{small_trail}" fill="none" stroke="#fff" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"/>'
        f'<path d="{circle(sx, sy, 2.6)}" fill="#fff"/></g></g>')
preview = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 190 154" width="1235" height="1001">'
           f'<rect width="190" height="154" fill="#EEF1F0"/>'
           f'<defs><clipPath id="round"><circle cx="36" cy="36" r="36"/></clipPath>'
           f'<clipPath id="squircle"><rect width="72" height="72" rx="20"/></clipPath></defs>'
           + ''.join(tiles) + mono + note + '</svg>')
PREVIEW.write_text(preview)

# Einzelnes Symbol für Webseiten: die sichtbare Fläche 72 x 72 als abgerundetes Quadrat.
if ICON:
    ICON.write_text('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 72 72" width="512" height="512">'
                    '<title>PolkuSync</title><clipPath id="shape"><rect width="72" height="72" rx="17"/></clipPath>'
                    f'<g clip-path="url(#shape)"><g transform="translate(-18,-18)">{svg_layers()}</g></g></svg>\n')
print("geschrieben")
