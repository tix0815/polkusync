"""Ein Workout aus den Rohdateien in captures/: Kennzahlen, Track, GPX."""

from __future__ import annotations

import math
from bisect import bisect_right
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from pathlib import Path
from xml.sax.saxutils import escape

from . import activities, ble, heatshrink, sbem

PAUSE = "Sample.Events.Array.Pause.State"
ALTITUDE_OFFSET = "Sample.Events.Array.Altitude.AltitudeOffset"
MAX_AGE_MS = 10_000  # so alt darf ein HR-/Höhenwert für einen GPS-Punkt höchstens sein


@dataclass
class Point:
    time_ms: int
    lat: float  # Grad
    lon: float
    ele: float | None = None  # m, barometrisch; ersatzweise GPS-Höhe
    hr: int | None = None  # bpm
    temp: float | None = None  # °C
    cadence: int | None = None  # rpm


@dataclass
class Workout:
    id: int
    table: sbem.Table
    header: dict[str, object]
    utc_offset_min: int
    records: list[sbem.Record]
    segments: list[list[Point]] = field(default_factory=list)  # an Pausen getrennt
    windows: list[dict[str, object]] = field(default_factory=list)  # Zusammenfassungen der Uhr

    @property
    def totals(self) -> dict[str, object]:
        """Die Gesamt-Zusammenfassung der Uhr (Fenster vom Typ "Move"); leer, wenn sie fehlt.

        Ihre Werte sind die, die die Suunto-App anzeigt (an zwei Workouts geprüft:
        Puls Ø/min/max, Tempo Ø/max, Temperatur).
        """
        for window in self.windows:
            if window.get("Windows.Window.Type") == 0:
                return window
        return {}

    def total(self, name: str, scale: float = 1.0) -> float | None:
        value = self.totals.get(f"Windows.Window.{name}")
        return value * scale if isinstance(value, (int, float)) else None

    @property
    def start(self) -> datetime:
        """Startzeit in der Zeitzone, die die Uhr bei der Aufzeichnung hatte."""
        tz = timezone(timedelta(minutes=self.utc_offset_min))
        return datetime.fromtimestamp(self.header["Header.DateTime"] / 1000, tz)

    @property
    def activity(self) -> str:
        number = self.header.get("Header.ActivityType")
        return activities.NAMES.get(number, f"Sportart {number}")

    @property
    def duration(self) -> float:
        """Sekunden ohne Pausen – der Wert, den die Suunto-App als Dauer zeigt."""
        return self.header.get("Header.Duration", 0) - self.header.get("Header.PauseDuration", 0)

    def series(self, name: str) -> tuple[list[int], list[float]]:
        """Alle Werte eines Feldes, nach Zeit sortiert."""
        pairs = sorted((r.time_ms, r.values[name]) for r in self.records if name in r.values and r.time_ms)
        return [t for t, _ in pairs], [v for _, v in pairs]

    @property
    def altitude_corrections(self) -> list[tuple[int, float]]:
        """(Zeit in ms, Versatz in m) jeder Höhenkorrektur, die die Uhr unterwegs vornimmt.

        Mit FusedAlti gleicht die Uhr ihre barometrische Höhe einige Minuten nach
        dem Start mit GPS ab und springt um diesen Versatz (an zwei Workouts
        gesehen: -92 m und -22 m, jeweils nach etwa 15 Minuten).
        """
        return sorted(
            (r.time_ms, r.values[ALTITUDE_OFFSET]) for r in self.records if ALTITUDE_OFFSET in r.values and r.time_ms
        )

    def altitude(self) -> tuple[list[int], list[float]]:
        """Barometrische Höhe ohne den Sprung der Höhenkorrektur.

        Die Uhr schreibt die Werte vor einer Korrektur unkorrigiert. Hier wird der
        Versatz auch auf sie angewandt (Annahme: der Fehler bestand seit dem Start
        unverändert), damit das Profil durchgeht und der Sprung nicht als Ab- oder
        Aufstieg zählt. Danach ergibt die Höhenreihe den Abstieg der Uhr.
        """
        times, values = self.series("Sample.Altitude")
        for at, offset in self.altitude_corrections:
            for i, time in enumerate(times):
                if time >= at:
                    break
                values[i] += offset
        return times, values

    @property
    def points(self) -> list[Point]:
        return [p for segment in self.segments for p in segment]

    @property
    def pause_events(self) -> list[tuple[int, bool]]:
        """(Zeit in ms, pausiert?) in zeitlicher Reihenfolge. State 1 = pausiert."""
        return sorted((r.time_ms, bool(r.values[PAUSE])) for r in self.records if r.time_ms and PAUSE in r.values)

    def active(self, name: str) -> list[float]:
        """Werte eines Feldes ohne die, die in Pausen gemessen wurden.

        Die Uhr misst den Puls in Pausen weiter; ihre eigenen Kennzahlen
        (Dauer, HR-Zonen) zählen aber nur die aktive Zeit.
        """
        times = [t for t, _ in self.pause_events]
        states = [paused for _, paused in self.pause_events]
        out = []
        for time_ms, value in zip(*self.series(name)):
            i = bisect_right(times, time_ms) - 1
            if i < 0 or not states[i]:
                out.append(value)
        return out


def available_ids() -> list[int]:
    return sorted(int(p.name.split("-")[1].split(".")[0]) for p in ble.CAPTURES.glob("logbook-*.data.heatshrink"))


def load(entry_id: int, samples: bool = True) -> Workout:
    """samples=False liest nur die Zusammenfassung (schnell, für Dateinamen)."""
    base = ble.CAPTURES / f"logbook-{entry_id}"
    table = sbem.Table(Path(f"{base}.descriptors.sbem").read_bytes())
    header, utc_offset, windows = {}, 0, []
    for record in sbem.decode(sbem.read_chunks(Path(f"{base}.summary.sbem").read_bytes()), table):
        if "Header.Duration" in record.values:
            header, utc_offset = record.values, record.utc_offset_min or 0
        elif "Windows.Window.Type" in record.values:
            windows.append(record.values)
    if not samples:
        return Workout(entry_id, table, header, utc_offset, [], windows=windows)
    data = heatshrink.decode(Path(f"{base}.data.heatshrink").read_bytes())
    records = sbem.decode(sbem.read_chunks(data), table)
    workout = Workout(entry_id, table, header, utc_offset, records, windows=windows)
    _build_track(workout)
    return workout


def _build_track(workout: Workout) -> None:
    # Jeder Sensor schreibt seine eigenen Chunks mit eigenen Zeitstempeln; die
    # Reihenfolge im Container springt deshalb um bis zu ~1,5 s. Zugeordnet wird
    # über die Zeit, nicht über die Position im Strom.
    lookups = {name: workout.series(name) for name in ("Sample.HR", "Sample.Temperature", "Sample.Cadence")}
    lookups["Sample.Altitude"] = workout.altitude()

    def latest(name: str, time_ms: int) -> float | None:
        times, values = lookups[name]
        i = bisect_right(times, time_ms) - 1
        return values[i] if i >= 0 and time_ms - times[i] <= MAX_AGE_MS else None

    def upcoming(name: str, time_ms: int) -> float | None:
        """Der nächste Wert nach dieser Zeit, wenn er bald genug kommt."""
        times, values = lookups[name]
        i = bisect_right(times, time_ms)
        return values[i] if i < len(times) and times[i] - time_ms <= MAX_AGE_MS else None

    events = sorted(
        ((r.time_ms, r.values) for r in workout.records
         if r.time_ms and (PAUSE in r.values or "Sample.Latitude" in r.values)),
        key=lambda event: event[0],
    )  # fmt: skip
    segment: list[Point] = []
    for time_ms, values in events:
        if PAUSE in values:
            # State 1 = pausiert, 0 = fortgesetzt (Summe der Pausen stimmt mit
            # Header.PauseDuration überein). Nur der Beginn einer Pause beendet
            # das Segment: der erste Fix nach einer Pause trägt mitunter einen
            # Zeitstempel knapp vor dem Fortsetzen und gehört zum neuen Segment.
            if values[PAUSE] and segment:
                workout.segments.append(segment)
                segment = []
            continue
        hr = latest("Sample.HR", time_ms)
        temp = latest("Sample.Temperature", time_ms)
        cadence = latest("Sample.Cadence", time_ms)
        # Der erste Barometerwert kommt einige Sekunden nach dem ersten Fix; bis
        # dahin gilt er, statt die Quelle mitten in der Spur zu wechseln.
        ele = latest("Sample.Altitude", time_ms)
        if ele is None:
            ele = upcoming("Sample.Altitude", time_ms)
        segment.append(Point(
            time_ms,
            math.degrees(values["Sample.Latitude"]),
            math.degrees(values["Sample.Longitude"]),
            ele if ele is not None else values.get("Sample.GPSAltitude"),
            round(hr * 60) if hr is not None else None,  # Schema liefert Hz
            temp - 273.15 if temp is not None else None,  # Schema liefert Kelvin
            round(cadence * 60) if cadence is not None else None,
        ))  # fmt: skip
    if segment:
        workout.segments.append(segment)


def track_length(points: list[Point]) -> float:
    """Meter entlang der Punkte (Haversine), als Gegenprobe zur Distanz der Uhr."""
    total = 0.0
    for a, b in zip(points, points[1:]):
        p1, p2 = math.radians(a.lat), math.radians(b.lat)
        h = math.sin((p2 - p1) / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(math.radians(b.lon - a.lon) / 2) ** 2
        total += 2 * 6371008.8 * math.asin(math.sqrt(h))
    return total


def _iso(time_ms: int) -> str:
    return datetime.fromtimestamp(time_ms / 1000, timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"


def to_gpx(workout: Workout) -> str:
    """GPX 1.1 mit Garmin-TrackPointExtension (HR, Temperatur, Kadenz)."""
    name = f"{workout.activity} {workout.start:%Y-%m-%d %H:%M}"
    out = [
        '<?xml version="1.0" encoding="UTF-8"?>',
        '<gpx version="1.1" creator="suunto (BLE, ohne Cloud)"'
        ' xmlns="http://www.topografix.com/GPX/1/1"'
        ' xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v1">',
        f" <metadata><time>{_iso(int(workout.header['Header.DateTime']))}</time></metadata>",
        f" <trk><name>{escape(name)}</name><type>{escape(workout.activity)}</type>",
    ]
    for segment in workout.segments:
        out.append("  <trkseg>")
        for p in segment:
            line = f'   <trkpt lat="{p.lat:.7f}" lon="{p.lon:.7f}">'
            if p.ele is not None:
                line += f"<ele>{p.ele:.1f}</ele>"
            line += f"<time>{_iso(p.time_ms)}</time>"
            extension = ""
            if p.temp is not None:
                extension += f"<gpxtpx:atemp>{p.temp:.1f}</gpxtpx:atemp>"
            if p.hr is not None:
                extension += f"<gpxtpx:hr>{p.hr}</gpxtpx:hr>"
            if p.cadence is not None:
                extension += f"<gpxtpx:cad>{p.cadence}</gpxtpx:cad>"
            if extension:
                line += f"<extensions><gpxtpx:TrackPointExtension>{extension}</gpxtpx:TrackPointExtension></extensions>"
            out.append(line + "</trkpt>")
        out.append("  </trkseg>")
    out += [" </trk>", "</gpx>", ""]
    return "\n".join(out)
