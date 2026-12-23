"""Vergleichswerte für die Kotlin-Tests aus dem Python-Code erzeugen.

Aufruf im Repo-Wurzelverzeichnis:
    uv run --with garmin-fit-sdk python android/core/src/test/make_golden.py
Schreibt nur Prüfsummen (SHA-256), keine Rohdaten, nach resources/golden.properties.
"""

import hashlib
import struct
from pathlib import Path

from garmin_fit_sdk import Decoder, Stream

from suunto import ble, fit, heatshrink, sbem, workout


def digest(records) -> str:
    h = hashlib.sha256()
    for r in records:
        time = "" if r.time_ms is None else r.time_ms
        offset = "" if r.utc_offset_min is None else r.utc_offset_min
        h.update(f"{r.chunk_id}|{time}|{offset}".encode())
        for name in sorted(r.values):
            value = r.values[name]
            h.update(f"|{name}=".encode())
            for item in value if isinstance(value, list) else [value]:
                if isinstance(item, str):
                    h.update(b"s" + item.encode() + b";")
                else:
                    h.update(b"n" + struct.pack(">d", float(item)).hex().encode() + b";")
        h.update(b"\n")
    return h.hexdigest()


def fit_values(entry_id, w) -> list[str]:
    """Was der Decoder des Garmin-FIT-SDK aus der von fit.py erzeugten Datei liest."""
    decoder = Decoder(Stream.from_byte_array(bytearray(fit.encode(w))))
    messages, errors = decoder.read(convert_datetimes_to_dates=False, convert_types_to_strings=False)
    assert not errors, errors
    session, activity = messages["session_mesgs"][0], messages["activity_mesgs"][0]
    records = messages["record_mesgs"]
    positions = [r for r in records if "position_lat" in r]
    pauses, stopped = 0, False
    for event in messages["event_mesgs"]:
        if event["event_type"] == 4:
            stopped = True
        elif event["event_type"] == 0 and stopped:
            pauses, stopped = pauses + 1, False
    values = {
        "records": len(records),
        "positions": len(positions),
        "hr_sum": sum(r.get("heart_rate", 0) for r in records),
        "timer": session["total_timer_time"],
        "elapsed": session["total_elapsed_time"],
        "distance": session["total_distance"],
        "hr_avg": session["avg_heart_rate"],
        "hr_min": session["min_heart_rate"],
        "hr_max": session["max_heart_rate"],
        "ascent": session["total_ascent"],
        "speed_max": session["max_speed"],
        "alt_first": next(r["altitude"] for r in records if "altitude" in r),
        # keine Koordinate ablegen, nur die Ausdehnung der Spur
        "lat_span": (max(r["position_lat"] for r in positions) - min(r["position_lat"] for r in positions)) * 180 / 2**31,
        "offset_min": (activity["local_timestamp"] - activity["timestamp"]) // 60,
        "start_ms": (session["start_time"] + 631065600) * 1000,
    }
    return [f"fit.{name}.{entry_id}={value!r}" for name, value in values.items()] + [f"pauses.{entry_id}={pauses}"]


lines = ["# erzeugt von make_golden.py aus dem Python-Code; nicht von Hand ändern"]
for entry_id in workout.available_ids():
    base = ble.CAPTURES / f"logbook-{entry_id}"
    table = sbem.Table(Path(f"{base}.descriptors.sbem").read_bytes())
    plain = heatshrink.decode(Path(f"{base}.data.heatshrink").read_bytes())
    summary = sbem.decode(sbem.read_chunks(Path(f"{base}.summary.sbem").read_bytes()), table)
    w = workout.load(entry_id)
    lines += [
        f"heatshrink.{entry_id}={hashlib.sha256(plain).hexdigest()}",
        f"records.{entry_id}={digest(w.records)}",
        f"summary.{entry_id}={digest(summary)}",
        f"stem.{entry_id}={w.start:%Y-%m-%d_%H%M}_{w.activity.lower().replace(' ', '-')}",
        f"points.{entry_id}={len(w.points)}",
        f"segments.{entry_id}={len(w.segments)}",
    ]
    lines += fit_values(entry_id, w)
target = Path(__file__).parent / "resources" / "golden.properties"
target.write_text("\n".join(lines) + "\n")
print(target, len(lines) - 1, "Werte")
