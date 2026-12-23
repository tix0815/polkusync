"""FIT-Aktivitätsdatei aus einem Workout.

Aufbau und Feldnummern nach ref/harbour-suuntosync (MIT): src/fit/
fitencoder.cpp, fitcrc.cpp, suuntosport.cpp. Ergänzt um Timer-Events (Pausen),
eine Runde über das ganze Workout und die Ortszeit im activity-Record.
Geprüft mit dem offiziellen Garmin-FIT-SDK-Decoder.
"""

from __future__ import annotations

import struct
from bisect import bisect_right

from .workout import MAX_AGE_MS, Workout

FIT_EPOCH = 631065600  # 1989-12-31T00:00:00Z in Unix-Sekunden

ENUM, SINT8, UINT8, UINT16, SINT32, UINT32, UINT32Z = 0x00, 0x01, 0x02, 0x84, 0x85, 0x86, 0x8C
# Basistyp -> (struct-Code, Wert für "nicht vorhanden", kleinster, größter gültiger Wert)
TYPES = {
    ENUM: ("B", 0xFF, 0, 0xFE),
    SINT8: ("b", 0x7F, -127, 126),
    UINT8: ("B", 0xFF, 0, 0xFE),
    UINT16: ("H", 0xFFFF, 0, 0xFFFE),
    SINT32: ("i", 0x7FFFFFFF, -0x7FFFFFFF, 0x7FFFFFFE),
    UINT32: ("I", 0xFFFFFFFF, 0, 0xFFFFFFFE),
    UINT32Z: ("I", 0, 1, 0xFFFFFFFF),
}

# Header.ActivityType der Uhr -> (FIT sport, sub_sport). Unbekanntes wird "generic".
SPORTS = {
    3: (1, 0), 82: (1, 3), 93: (1, 1),  # Laufen, Trail, Laufband
    4: (2, 0), 17: (2, 6), 5: (2, 8), 7: (2, 46), 107: (2, 11), 108: (2, 12), 105: (2, 28),  # Rad
    12: (11, 0), 96: (17, 0), 6: (5, 0), 15: (15, 0), 22: (12, 0), 20: (13, 0), 18: (10, 0),
}  # fmt: skip

CRC_TABLE = (0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
             0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400)  # fmt: skip


def crc16(data: bytes) -> int:
    crc = 0
    for byte in data:
        crc = ((crc >> 4) & 0x0FFF) ^ CRC_TABLE[crc & 0x0F] ^ CRC_TABLE[byte & 0x0F]
        crc = ((crc >> 4) & 0x0FFF) ^ CRC_TABLE[crc & 0x0F] ^ CRC_TABLE[(byte >> 4) & 0x0F]
    return crc


class _Message:
    """Eine Nachrichtenart mit fester Feldliste: (Feldnummer, Basistyp)."""

    def __init__(self, local: int, global_number: int, fields: list[tuple[int, int]]) -> None:
        self.local = local
        self.types = [base for _, base in fields]
        self._struct = struct.Struct("<B" + "".join(TYPES[base][0] for base in self.types))
        self.definition = bytes([0x40 | local, 0, 0]) + struct.pack("<HB", global_number, len(fields))
        for number, base in fields:
            self.definition += bytes([number, struct.calcsize(TYPES[base][0]), base])

    def data(self, *values: float | None) -> bytes:
        """Fehlende oder nicht darstellbare Werte werden zum Ungültig-Wert des Typs."""
        raw = [self.local]
        for base, value in zip(self.types, values, strict=True):
            _, invalid, low, high = TYPES[base]
            value = None if value is None else round(value)
            raw.append(value if value is not None and low <= value <= high else invalid)
        return self._struct.pack(*raw)


FILE_ID = _Message(0, 0, [(0, ENUM), (1, UINT16), (2, UINT16), (3, UINT32Z), (4, UINT32)])
EVENT = _Message(1, 21, [(253, UINT32), (0, ENUM), (1, ENUM)])
RECORD = _Message(2, 20, [
    (253, UINT32),  # timestamp
    (0, SINT32), (1, SINT32),  # position_lat, position_long (Halbkreise)
    (2, UINT16),  # altitude: (m + 500) * 5
    (5, UINT32),  # distance: m * 100
    (6, UINT16),  # speed: m/s * 1000
    (3, UINT8), (4, UINT8),  # heart_rate, cadence
    (7, UINT16),  # power
    (13, SINT8),  # temperature °C
])  # fmt: skip
LAP = _Message(3, 19, [
    (253, UINT32), (2, UINT32),  # timestamp (Ende), start_time
    (7, UINT32), (8, UINT32), (9, UINT32),  # elapsed*1000, timer*1000, distance*100
    (11, UINT16), (13, UINT16), (14, UINT16),  # calories, avg_speed*1000, max_speed*1000
    (15, UINT8), (16, UINT8), (17, UINT8),  # avg_hr, max_hr, avg_cadence
    (21, UINT16), (22, UINT16),  # total_ascent, total_descent
])  # fmt: skip
SESSION = _Message(4, 18, [
    (253, UINT32), (2, UINT32),  # timestamp (Ende), start_time
    (5, ENUM), (6, ENUM),  # sport, sub_sport
    (7, UINT32), (8, UINT32), (9, UINT32),  # elapsed*1000, timer*1000, distance*100
    (11, UINT16), (14, UINT16), (15, UINT16),  # calories, avg_speed*1000, max_speed*1000
    (16, UINT8), (17, UINT8), (18, UINT8), (19, UINT8),  # avg_hr, max_hr, avg_cad, max_cad
    (22, UINT16), (23, UINT16),  # total_ascent, total_descent (Lap zählt hier 21/22)
    (3, SINT32), (4, SINT32),  # start_position_lat/long
    (50, UINT16), (71, UINT16),  # max_altitude, min_altitude
    (57, SINT8),  # avg_temperature
    (25, UINT16), (26, UINT16),  # first_lap_index, num_laps
    (64, UINT8),  # min_heart_rate
    (24, UINT8),  # total_training_effect * 10
])  # fmt: skip
ACTIVITY = _Message(5, 34, [
    (253, UINT32), (0, UINT32), (1, UINT16),  # timestamp, total_timer_time*1000, num_sessions
    (2, ENUM), (3, ENUM), (4, ENUM),  # type, event, event_type
    (5, UINT32),  # local_timestamp
])  # fmt: skip

TIMER, START, STOP_ALL = 0, 0, 4  # event / event_type


def _time(unix_seconds: float) -> int:
    return int(unix_seconds) - FIT_EPOCH


def _semicircles(degrees: float | None) -> float | None:
    return None if degrees is None else degrees * (2**31 / 180)


def _scaled(value: float | None, scale: float, offset: float = 0) -> float | None:
    return None if value is None else (value + offset) * scale


def _mean(values: list[float]) -> float | None:
    return sum(values) / len(values) if values else None


def _first(value: float | None, fallback: float | None) -> float | None:
    return fallback if value is None else value


def encode(workout: Workout) -> bytes:
    h = workout.header
    start = h["Header.DateTime"] / 1000
    elapsed = h.get("Header.Duration", 0)
    timer = workout.duration
    distance = h.get("Header.Distance")

    # Ein Record je Sekunde: die Sensorwerte der Uhr kommen im Sekundentakt,
    # GPS seltener. Position steht nur in Sekunden mit echtem Fix.
    rows: dict[int, dict[str, float]] = {}
    for name in ("Distance", "Speed", "Altitude", "Temperature", "Cadence", "Power"):
        # Höhe mit durchgezogener Höhenkorrektur der Uhr, siehe Workout.altitude()
        series = workout.altitude() if name == "Altitude" else workout.series(f"Sample.{name}")
        for time_ms, value in zip(*series):
            rows.setdefault(time_ms // 1000, {})[name] = value
    for point in workout.points:
        rows.setdefault(point.time_ms // 1000, {}).update(lat=point.lat, lon=point.lon)
    # Der Puls läuft in Pausen weiter; diese Sekunden bleiben als Records
    # erhalten (nur Puls), die Timer-Events markieren die Pause.
    hr_times, hr_values = workout.series("Sample.HR")
    for time_ms in hr_times:
        rows.setdefault(time_ms // 1000, {})

    def heart_rate(second: int) -> float | None:
        at = second * 1000 + 999
        i = bisect_right(hr_times, at) - 1
        return hr_values[i] * 60 if i >= 0 and at - hr_times[i] <= MAX_AGE_MS else None

    items: list[tuple[int, int, bytes]] = [(int(start), 0, EVENT.data(_time(start), TIMER, START))]
    paused = False
    for time_ms, paused in workout.pause_events:
        second = time_ms // 1000
        items.append((second, 2 if paused else 0, EVENT.data(_time(second), TIMER, STOP_ALL if paused else START)))
    for second, row in rows.items():
        cadence, temp = row.get("Cadence"), row.get("Temperature")
        items.append((second, 1, RECORD.data(
            _time(second),
            _semicircles(row.get("lat")), _semicircles(row.get("lon")),
            _scaled(row.get("Altitude"), 5, 500),
            _scaled(row.get("Distance"), 100),
            _scaled(row.get("Speed"), 1000),
            heart_rate(second),
            None if cadence is None else cadence * 60,
            row.get("Power"),
            None if temp is None else temp - 273.15,
        )))  # fmt: skip
    items.sort(key=lambda item: item[:2])
    end = max(items[-1][0], int(start + elapsed))
    if not paused:
        items.append((end, 2, EVENT.data(_time(end), TIMER, STOP_ALL)))

    # Kennzahlen: die Zusammenfassung der Uhr (das zeigt auch die Suunto-App).
    # Fehlt dort ein Wert, wird er aus den Messreihen der aktiven Zeit berechnet.
    bpm = [v * 60 for v in workout.active("Sample.HR")]
    rpm = [v * 60 for v in workout.active("Sample.Cadence")]
    speeds = workout.series("Sample.Speed")[1]
    temps = workout.series("Sample.Temperature")[1]
    points = workout.points
    sport, sub_sport = SPORTS.get(h.get("Header.ActivityType"), (0, 0))
    calories = _scaled(h.get("Header.Energy"), 1 / 4184)
    avg_speed = _scaled(_first(workout.total("Speed.Avg"), distance / timer if distance and timer else None), 1000)
    max_speed = _scaled(_first(workout.total("Speed.Max"), max(speeds, default=None)), 1000)
    avg_hr = _first(workout.total("HR.Avg", 60), _mean(bpm))
    max_hr = _first(workout.total("HR.Max", 60), max(bpm, default=None))
    min_hr = _first(workout.total("HR.Min", 60), min(bpm, default=None))
    avg_cadence = _first(workout.total("Cadence.Avg", 60), _mean(rpm))
    max_cadence = _first(workout.total("Cadence.Max", 60), max(rpm, default=None))
    ascent, descent = h.get("Header.Ascent"), h.get("Header.Descent")
    avg_kelvin = _first(workout.total("Temperature.Avg"), _mean(temps))
    avg_temp = None if avg_kelvin is None else avg_kelvin - 273.15

    body = FILE_ID.definition + FILE_ID.data(4, 23, None, None, _time(start))  # activity, Suunto
    body += EVENT.definition + RECORD.definition + b"".join(data for _, _, data in items)
    body += LAP.definition + LAP.data(
        _time(end), _time(start), elapsed * 1000, timer * 1000, _scaled(distance, 100),
        calories, avg_speed, max_speed, avg_hr, max_hr, avg_cadence, ascent, descent,
    )  # fmt: skip
    body += SESSION.definition + SESSION.data(
        _time(end), _time(start), sport, sub_sport,
        elapsed * 1000, timer * 1000, _scaled(distance, 100),
        calories, avg_speed, max_speed, avg_hr, max_hr, avg_cadence, max_cadence,
        ascent, descent,
        _semicircles(points[0].lat if points else None), _semicircles(points[0].lon if points else None),
        _scaled(h.get("Header.Altitude.Max"), 5, 500), _scaled(h.get("Header.Altitude.Min"), 5, 500),
        avg_temp, 0, 1,
        min_hr, _scaled(h.get("Header.PeakTrainingEffect"), 10),
    )  # fmt: skip
    body += ACTIVITY.definition + ACTIVITY.data(
        _time(end), timer * 1000, 1, 0, 26, 1, _time(end) + workout.utc_offset_min * 60
    )  # manual, event activity/stop

    header = struct.pack("<BBHI4s", 14, 0x20, 2140, len(body), b".FIT")
    header += struct.pack("<H", crc16(header))
    out = header + body
    return out + struct.pack("<H", crc16(out))
