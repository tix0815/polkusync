"""Vergleichswerte für die Kotlin-Tests aus dem Python-Code erzeugen.

Aufruf im Repo-Wurzelverzeichnis:
    uv run --with garmin-fit-sdk python android/core/src/test/make_golden.py
Schreibt Prüfsummen (SHA-256) nach resources/golden.properties, keine Rohdaten der Workouts.
Liegt ein Mitschnitt der Original-App in captures/ (btsnoop-suuntoapp-*), kommen die Bytes ihrer
Schreibzugriffe auf die Zeitangabe dazu, die Prüfsumme ihrer GPS-Hilfsdaten und die Rahmen, mit
denen sie den Schlaf liest. Die Datei bleibt lokal (.gitignore).
"""

import hashlib
import struct
from pathlib import Path

from garmin_fit_sdk import Decoder, Stream

from suunto import ble, fit, heatshrink, sbem, snoop, workout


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

# Mitschnitt der Original-App: was sie auf die Uhr schreibt (docs/protocol-notes.md, Abschnitt 13)
parts = sorted(ble.CAPTURES.glob("btsnoop-suuntoapp-*-teil*.log"))
if parts:
    frames = snoop.read(*(part.read_bytes() for part in parts)).frames
    clock = "/Settings/General/TimeZoneInfo"
    puts = [seen.frame.body[6:] for seen in frames if seen.sent and seen.frame.type == 0x0E and seen.path == clock]
    replies = [seen.frame.body[8:] for seen in frames if not seen.sent and seen.frame.type == 0x05 and seen.path == clock]
    lines += [f"snoop.time.put.{number}={body.hex()}" for number, body in enumerate(puts)]
    lines += [f"snoop.time.reply.{number}={body.hex()}" for number, body in enumerate(replies)]
    upload = "/Device/GNSS/ExtendedEphemerisData/Upload/0"
    chunks = [seen.frame.body[6:] for seen in frames if seen.sent and seen.frame.type == 0x0E and seen.path == upload]
    files = sorted(ble.CAPTURES.glob("suuntoapp-*-gpsorbit-sony.bin"))
    if chunks and files:
        lines += [
            f"snoop.gnss.file={files[-1].name}",
            f"snoop.gnss.puts={len(chunks)}",
            f"snoop.gnss.digest={hashlib.sha256(b''.join(chunks)).hexdigest()}",
        ]


def sleep_segments(data: bytes):
    """Die Schlafdatei der Uhr, unabhängig vom Kotlin-Code gelesen: je Abschnitt ein Tupel."""
    assert data[:8] == b"SBEM0102"
    pos, entries = 8, []
    while pos + 2 <= len(data):
        chunk_id, length = data[pos], data[pos + 1]
        pos += 2
        if length == 0xFF:
            length = struct.unpack_from("<I", data, pos)[0]
            pos += 4
        if chunk_id == 14:
            entries.append({})
        if entries:
            entries[-1][chunk_id] = data[pos : pos + length]
        pos += length
    out, end = [], None
    for entry in entries:
        time = struct.unpack("<Q", entry[14])[0] // 1000
        if 1 in entry:
            if entry[1][0] == 1:
                end = time
            continue
        if 2 not in entry:
            continue
        start = struct.unpack("<Q", entry[2])[0] // 1000
        duration = int(struct.unpack("<f", entry[3])[0] + 0.5)
        deep = min(int(struct.unpack("<f", entry[6])[0] + 0.5), duration)
        quality = entry[5][0] if entry[5][0] <= 100 else None
        low = struct.unpack("<f", entry[7])[0]
        mean = struct.unpack("<f", entry[8])[0] if 8 in entry else 0.0
        out.append((
            start, end if end and end > start else start + duration * 1000, duration, deep, quality,
            low * 60.0 if low > 0 else None, mean * 60.0 if mean > 0 else None,
        ))
        end = None
    return sorted(out)


def sleep_digest(segments) -> str:
    def bits(value):
        return "" if value is None else struct.pack(">d", value).hex()

    h = hashlib.sha256()
    for start, end, duration, deep, quality, low, mean in segments:
        h.update(f"{start}|{end}|{duration}|{deep}|{'' if quality is None else quality}|{bits(low)}|{bits(mean)}\n".encode())
    return h.hexdigest()


# Schlaf: die Rahmen der Original-App und die Datei, die sie dabei gelesen hat (Abschnitt 13.6)
sleep_files = sorted(ble.CAPTURES.glob("suuntoapp-*-sleep-mdsSlp.sbm"))
if parts and sleep_files:
    name = b"mdsSlp.sbm"
    stream, delete, timeline = "/Dev/FileSystem/Stream", "/Dev/FileSystem/FileDelete", "/Daily/Sleep/Timeline/Data"
    sent = [seen for seen in frames if seen.sent]
    render = [seen.frame.body[6:] for seen in sent if seen.frame.type == 0x0D and seen.path == timeline and name in seen.frame.body]
    reads = [seen.frame.body[6:] for seen in sent if seen.frame.type == 0x0D and seen.path == stream and name in seen.frame.body]
    stream_get = [seen.frame.body for seen in sent if seen.frame.type == 0x0A and seen.path == stream]
    delete_get = [seen.frame.body for seen in sent if seen.frame.type == 0x0A and seen.path == delete]
    delete_put = [seen.frame.body[6:] for seen in sent if seen.frame.type == 0x0E and seen.path == delete and name in seen.frame.body]
    segments = sleep_segments(sleep_files[-1].read_bytes())
    lines += [
        f"snoop.sleep.file={sleep_files[-1].name}",
        f"snoop.sleep.render={render[0].hex()}",
        f"snoop.sleep.stream.get={stream_get[0].hex()}",
        f"snoop.sleep.reads={len(reads)}",
        f"snoop.sleep.reads.digest={hashlib.sha256(b''.join(reads)).hexdigest()}",
        f"snoop.sleep.delete.get={delete_get[0].hex()}",
        f"snoop.sleep.delete.put={delete_put[0].hex()}",
        f"sleep.segments={len(segments)}",
        f"sleep.digest={sleep_digest(segments)}",
    ]

target = Path(__file__).parent / "resources" / "golden.properties"
target.write_text("\n".join(lines) + "\n")
print(target, len(lines) - 1, "Werte")
