"""Liest einen Bluetooth-Mitschnitt von Android (btsnoop_hci.log) und holt die Whiteboard-Rahmen heraus.

Gedacht für Mitschnitte der Hersteller-App an der eigenen Uhr: Sie zeigen, welche Pfade die App
anspricht und was sie schreibt. Gelesen wird nur die Datei; mit der Uhr spricht dieses Modul nicht.

Der Mitschnitt enthält den gesamten Bluetooth-Verkehr des Handys aus der Zeit der Aufnahme, auch
den anderer Geräte: Er gehört wie captures/ nicht ins Repository.

Aufbau der Datei (btsnoop, Version 1, alles Big Endian): 16 Byte Kopf, dann Sätze mit 24 Byte Kopf
(Länge, enthaltene Länge, Flags, Verluste, Zeit in Mikrosekunden) und dem HCI-Paket. Android
schreibt den Typ H4 (1002): Das erste Byte nennt die Art des Pakets, 2 = ACL-Daten.
"""

from __future__ import annotations

import hashlib
import struct
from collections import Counter
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterator

from .whiteboard import Decoder, Frame

MAGIC = b"btsnoop\x00"
#: Mikrosekunden zwischen dem Nullpunkt des Formats und dem 1.1.1970
EPOCH_DELTA_US = 0x00DCDDB30F2F8000
H4 = 1002
HCI_ACL = 2
ATT_CID = 4

#: Whiteboard-Characteristics der Uhr (docs/protocol-notes.md)
WRITE_UUID = "17816557"
NOTIFY_UUID = "34802252"

FRAME_NAMES = {
    0x01: "BULK", 0x02: "GET-ACK", 0x03: "REL-ACK", 0x05: "FETCH-R", 0x07: "PUT-R", 0x08: "STREAM-R",
    0x09: "STOP-R",
    0x0A: "GET", 0x0B: "RELEASE", 0x0D: "FETCH", 0x0E: "PUT", 0x10: "STREAM+", 0x11: "STREAM-",
    0x12: "HELLO", 0x13: "HELLO-R",
}
#: Anfragen und die Art ihrer Antwort
REPLY_OF = {0x0A: 0x02, 0x0B: 0x03, 0x0D: 0x05, 0x0E: 0x07, 0x10: 0x08, 0x11: 0x08, 0x12: 0x13}


class SnoopError(Exception):
    pass


def records(data: bytes) -> Iterator[tuple[float, bool, bytes]]:
    """Liefert je Satz (Unix-Zeit in Sekunden, vom Controller empfangen?, HCI-Paket mit Typ-Byte)."""
    if data[:8] != MAGIC:
        raise SnoopError("keine btsnoop-Datei")
    version, link = struct.unpack_from(">II", data, 8)
    if version != 1:
        raise SnoopError(f"btsnoop-Version {version} ist unbekannt")
    pos = 16
    while pos + 24 <= len(data):
        _, included, flags, _, stamp = struct.unpack_from(">IIIIq", data, pos)
        pos += 24
        packet = data[pos : pos + included]
        pos += included
        if len(packet) < included:
            return  # abgeschnittener letzter Satz
        received = bool(flags & 1)
        if link != H4:
            # Ohne Typ-Byte: Bit 1 der Flags unterscheidet Kommando/Ereignis von Daten.
            if flags & 2:
                packet = bytes([4 if received else 1]) + packet
            else:
                packet = bytes([HCI_ACL]) + packet
        yield (stamp - EPOCH_DELTA_US) / 1e6, received, packet


@dataclass
class AttPdu:
    time: float
    received: bool
    conn: int
    pdu: bytes


def att_pdus(*parts: bytes) -> Iterator[AttPdu]:
    """Setzt L2CAP-Pakete aus den ACL-Stücken zusammen und liefert die des ATT-Kanals.

    Mehrere Dateien gelten als ein Mitschnitt in dieser Reihenfolge (Android beginnt nach 65535
    Sätzen eine neue Datei, mitten im Verkehr).
    """
    partial: dict[tuple[int, bool], tuple[int, int, bytearray]] = {}
    for time, received, packet in (record for data in parts for record in records(data)):
        if not packet or packet[0] != HCI_ACL or len(packet) < 5:
            continue
        head, length = struct.unpack_from("<HH", packet, 1)
        conn, boundary = head & 0x0FFF, (head >> 12) & 3
        payload = packet[5 : 5 + length]
        key = (conn, received)
        if boundary == 1:  # Fortsetzung
            if key not in partial:
                continue
            want, cid, buf = partial[key]
            buf += payload
        else:
            if len(payload) < 4:
                continue
            want, cid = struct.unpack_from("<HH", payload, 0)
            buf = bytearray(payload[4:])
            partial[key] = (want, cid, buf)
        if len(buf) >= want:
            del partial[key]
            if cid == ATT_CID and want:
                yield AttPdu(time, received, conn, bytes(buf[:want]))


@dataclass
class Seen:
    """Ein Whiteboard-Rahmen aus dem Mitschnitt."""

    time: float
    sent: bool  # vom Handy zur Uhr
    conn: int
    frame: Frame
    path: str | None = None  # Pfad, zu dem Handle oder Anfrage gehört, soweit bekannt


@dataclass
class Capture:
    frames: list[Seen] = field(default_factory=list)
    characteristics: dict[tuple[int, int], str] = field(default_factory=dict)  # (Verbindung, Handle) -> UUID
    mtu: list[tuple[float, bool, int]] = field(default_factory=list)
    att_opcodes: Counter = field(default_factory=Counter)
    dropped: int = 0


def read(*parts: bytes) -> Capture:
    """Liest den Mitschnitt (eine oder mehrere Dateien in zeitlicher Folge) und ordnet jedem Rahmen,
    soweit möglich, seinen Pfad zu."""
    out = Capture()
    decoders: dict[tuple[int, int, bool], Decoder] = {}
    for item in att_pdus(*parts):
        pdu, opcode = item.pdu, item.pdu[0]
        out.att_opcodes[opcode] += 1
        if opcode in (0x02, 0x03) and len(pdu) >= 3:
            out.mtu.append((item.time, item.received, struct.unpack_from("<H", pdu, 1)[0]))
        elif opcode == 0x09 and len(pdu) >= 2 and pdu[1] in (7, 21):
            # Antwort auf "Read By Type": Deklarationen der Characteristics
            size = pdu[1]
            for at in range(2, len(pdu) - size + 1, size):
                value_handle = struct.unpack_from("<H", pdu, at + 3)[0]
                uuid = pdu[at + 5 : at + size][::-1].hex()
                out.characteristics[(item.conn, value_handle)] = uuid
        elif opcode in (0x52, 0x12, 0x1B, 0x1D) and len(pdu) >= 3:
            handle = struct.unpack_from("<H", pdu, 1)[0]
            sent = opcode in (0x52, 0x12)
            if sent == item.received:
                continue  # Schreiben der Gegenseite an das Handy: nicht unser Kanal
            decoder = decoders.setdefault((item.conn, handle, sent), Decoder())
            for frame in decoder.feed(pdu[3:]):
                out.frames.append(Seen(item.time, sent, item.conn, frame))
    out.dropped = sum(d.dropped for d in decoders.values())
    _name_paths(out.frames)
    return out


def path_of_get(body: bytes) -> str | None:
    """Pfad aus dem Body einer GET-Anfrage: Verb, zwei Byte, Länge, Text."""
    if len(body) < 5:
        return None
    text = body[4 : 4 + body[3]]
    if len(text) != body[3] or not text.startswith(b"/"):
        return None
    return text.decode("ascii", "replace")


def _name_paths(frames: list[Seen]) -> None:
    """Merkt sich je Richtung, welches Handle zu welchem Pfad gehört, und trägt die Pfade ein."""
    asked: dict[tuple[int, bool, int], str] = {}  # (Verbindung, Richtung der Anfrage, ReqID) -> Pfad
    handles: dict[tuple[int, bool, bytes], str] = {}  # (Verbindung, Richtung der Anfrage, Handle) -> Pfad
    for seen in frames:
        frame = seen.frame
        if frame.type == 0x0A:
            path = path_of_get(frame.body)
            seen.path = path
            if path:
                asked[(seen.conn, seen.sent, frame.request_id)] = path
        elif frame.type == 0x02:
            path = asked.get((seen.conn, not seen.sent, frame.request_id))
            seen.path = path
            if path and len(frame.body) >= 8 and frame.status == 200:
                handles[(seen.conn, not seen.sent, frame.body[:6])] = path
        elif len(frame.body) >= 6 and frame.type not in (0x12, 0x13):
            # Anfragen tragen das Handle vorn, ihre Antworten auch.
            request_dir = seen.sent if frame.type in REPLY_OF else not seen.sent
            seen.path = handles.get((seen.conn, request_dir, frame.body[:6]))


def parameters(body: bytes) -> list[str] | None:
    """Parameter eines Fetch oder PUT lesbar machen; None, wenn der Aufbau nicht passt."""
    if len(body) < 7:
        return []
    count, at, out = body[6], 7, []
    for _ in range(count):
        if at + 2 > len(body):
            return None
        code = struct.unpack_from("<H", body, at)[0]
        at += 2
        if code == 0x0003 and at + 1 <= len(body):
            out.append(f"enum {body[at]}")
            at += 1
        elif code in (0x0006, 0x0007) and at + 4 <= len(body):
            out.append(f"{'int32' if code == 6 else 'index'} {struct.unpack_from('<i', body, at)[0]}")
            at += 4
        elif code == 0x0008 and at + 8 <= len(body):
            out.append(f"int64 {struct.unpack_from('<q', body, at)[0]}")
            at += 8
        elif code == 0x000C:
            end = body.find(b"\x00", at)
            if end < 0:
                return None
            out.append("text " + repr(body[at:end].decode("utf-8", "replace")))
            at = end + 1
        elif code == 0x000D:
            # Bytefeld: reicht bis zum Ende, eine eigene Länge trägt der Typ nicht.
            chunk = Chunk.parse(body[at:])
            if chunk:
                out.append(f"Stück {chunk.done - len(chunk.data)}..{chunk.done} von {chunk.total} (Kennung {chunk.tag})")
            else:
                out.append(f"bytes {_short(body[at:], 24)}")
            return out
        else:
            out.append(f"Typ 0x{code:04x}: {body[at:].hex()}")
            return out
    if at != len(body):
        out.append(f"Rest {body[at:].hex()}")
    return out


@dataclass
class Chunk:
    """Ein Stück einer Datei in einem Bytefeld: Kennung, Gesamtlänge, Stand danach, eigene Länge, Daten.

    Aufbau nach dem Referenzprojekt (dort an einer 9 Baro gesehen); gilt nur, wenn die eigene Länge
    zum Rest passt.
    """

    tag: int
    total: int
    done: int
    data: bytes

    @staticmethod
    def parse(value: bytes) -> "Chunk | None":
        if len(value) < 9:
            return None
        total = int.from_bytes(value[1:4], "little")
        done = int.from_bytes(value[4:7], "little")
        length = int.from_bytes(value[7:9], "little")
        if length != len(value) - 9 or done > total or length > done:
            return None
        return Chunk(value[0], total, done, value[9:])


@dataclass
class Upload:
    """Eine Datei, die das Handy in Stücken auf einen Pfad der Uhr geschrieben hat."""

    path: str | None
    start: float
    end: float
    chunks: int
    total: int
    data: bytes
    consistent: bool  # jede Zählung stimmt und das letzte Stück endet bei der Gesamtlänge


def uploads(frames: list[Seen]) -> list[Upload]:
    """Setzt gestückelte Schreibzugriffe (Bytefeld, Typ 0x000D) je Pfad wieder zusammen."""
    out: list[Upload] = []
    open_: dict[tuple[int, bytes], list] = {}
    for seen in frames:
        body = seen.frame.body
        if seen.frame.type != 0x0E or not seen.sent or len(body) < 9 or body[6] != 1 or body[7:9] != b"\x0d\x00":
            continue
        chunk = Chunk.parse(body[9:])
        if not chunk:
            continue
        key = (seen.conn, body[:6])
        if chunk.done == len(chunk.data) or key not in open_:  # ein neuer Anfang
            open_[key] = [seen.path, seen.time, seen.time, 0, chunk.total, bytearray(), chunk.done == len(chunk.data)]
            out.append(open_[key])
        item = open_[key]
        item[5] += chunk.data
        item[2], item[3] = seen.time, item[3] + 1
        item[6] = item[6] and chunk.total == item[4] and chunk.done == len(item[5])
    return [Upload(a, b, c, d, e, bytes(f), g and len(f) == e) for a, b, c, d, e, f, g in out]


def _write_lines(writes: list[Seen], start: float, full: bool) -> list[str]:
    """Schreibzugriffe auflisten; lange Folgen auf denselben Pfad werden zusammengefasst."""
    lines: list[str] = []
    run: list[Seen] = []

    def flush() -> None:
        if len(run) > 4 and not full:
            size = sum(len(s.frame.body) - 6 for s in run)
            lines.append(describe(run[0], start))
            lines.append(f"{'':9}     … {len(run) - 2} weitere PUT auf {run[0].path or '?'} (alle {len(run)} zusammen {size} Byte Inhalt)")
            lines.append(describe(run[-1], start))
        else:
            lines.extend(describe(s, start, full=full or len(s.frame.body) <= 150) for s in run)
        run.clear()

    for seen in writes:
        if run and (seen.path is None or seen.path != run[0].path):
            flush()
        run.append(seen)
    if run:
        flush()
    return lines


def _short(data: bytes, limit: int) -> str:
    return data.hex() if len(data) <= limit else f"{data[:limit].hex()}… ({len(data)} Byte)"


def describe(seen: Seen, start: float, full: bool = False) -> str:
    frame = seen.frame
    name = FRAME_NAMES.get(frame.type, f"0x{frame.type:02x}")
    line = f"{seen.time - start:9.3f}  {'->' if seen.sent else '<-'} {name:8} {frame.request_id:04x}  "
    body = frame.body
    limit = 4096 if full else 40
    if frame.type == 0x0A:
        line += f"{seen.path or _short(body, limit)}  (Verb {body[0] if body else '?'})"
    elif frame.type in (0x02, 0x03, 0x07, 0x08):
        line += f"{seen.path or '?'}  Status {frame.status}"
        if len(body) > 8:
            line += f"  {_short(body[8:], limit)}"
    elif frame.type in (0x0D, 0x0E):
        shown = parameters(body)
        line += f"{seen.path or body[:6].hex()}  "
        line += "; ".join(shown) if shown is not None else f"roh {_short(body[6:], limit)}"
        if frame.type == 0x0E:
            line += f"   [roh {body[6:].hex()}]" if full or len(body) <= 70 else f"   [roh {_short(body[6:], 64)}]"
    elif frame.type == 0x05:
        line += f"{seen.path or '?'}  Status {frame.status}, {len(body)} Byte  {_short(body[8:], limit)}"
    else:
        line += f"{seen.path or ''}  {_short(body, limit)}"
    return line


def report(paths: list[Path], show_all: bool = False, full: bool = False, save: Path | None = None) -> str:
    path = paths[0]
    capture = read(*(p.read_bytes() for p in paths))
    lines = []
    frames = capture.frames
    if not frames:
        ops = ", ".join(f"0x{code:02x}: {n}" for code, n in sorted(capture.att_opcodes.items()))
        return f"Keine Whiteboard-Rahmen gefunden. ATT-Pakete nach Opcode: {ops or 'keine'}"
    start = frames[0].time
    lines.append(f"{len(frames)} Rahmen über {frames[-1].time - start:.1f} s, {capture.dropped} verworfen (Länge oder CRC)")
    lines.append("Verbindungen: " + ", ".join(f"0x{c:03x}" for c in sorted({s.conn for s in frames})))
    if capture.mtu:
        lines.append("MTU ausgehandelt: " + ", ".join(str(m) for _, _, m in capture.mtu))
    for (conn, handle), uuid in sorted(capture.characteristics.items()):
        if uuid.startswith((WRITE_UUID, NOTIFY_UUID)):
            lines.append(f"Characteristic {uuid[:8]}… an Handle 0x{handle:04x} (Verbindung 0x{conn:03x})")
    kinds = Counter((s.sent, s.frame.type) for s in frames)
    lines.append("Rahmen: " + ", ".join(f"{'->' if sent else '<-'} {FRAME_NAMES.get(t, hex(t))} {n}" for (sent, t), n in sorted(kinds.items())))

    lines.append("")
    lines.append("Pfade, in der Reihenfolge des ersten Auftretens (-> fragt das Handy, <- fragt die Uhr):")
    order: dict[tuple[bool, str], list] = {}
    for seen in frames:
        if seen.path is None:
            continue
        request_dir = seen.sent if seen.frame.type in REPLY_OF else not seen.sent
        entry = order.setdefault((request_dir, seen.path), [seen.time, Counter(), Counter()])
        if seen.frame.type in REPLY_OF:
            entry[1][FRAME_NAMES.get(seen.frame.type, hex(seen.frame.type))] += 1
        elif len(seen.frame.body) >= 8:
            entry[2][seen.frame.status] += 1
    for (request_dir, name), (first, verbs, statuses) in order.items():
        what = ", ".join(f"{verb} {n}" for verb, n in verbs.items())
        answers = ", ".join(f"{status}: {n}" for status, n in sorted(statuses.items()))
        lines.append(f"{first - start:9.3f}  {'->' if request_dir else '<-'} {name:48} {what}   Status {answers}")

    writes = [s for s in frames if s.frame.type == 0x0E]
    lines.append("")
    lines.append(f"Schreibzugriffe (PUT): {len(writes)}")
    lines.extend(_write_lines(writes, start, full))

    files = uploads(frames)
    if files:
        lines.append("")
        lines.append("In Stücken geschriebene Dateien:")
    for number, item in enumerate(files):
        tail = len(item.data) - len(item.data.rstrip(b"\x00"))
        lines.append(
            f"{item.start - start:9.3f}  {item.path or '?'}: {item.chunks} Stücke, {len(item.data)} von {item.total} Byte "
            f"in {item.end - item.start:.1f} s, Zählung {'stimmt' if item.consistent else 'STIMMT NICHT'}, "
            f"{tail} Nullbytes am Ende, SHA-256 {hashlib.sha256(item.data).hexdigest()[:16]}…"
        )
        if save is not None:
            target = save / f"{path.stem}-upload{number}.bin"
            if target.exists():
                lines.append(f"{'':9}  nicht gespeichert, {target} gibt es schon")
            else:
                target.write_bytes(item.data)
                lines.append(f"{'':9}  gespeichert als {target}")

    if show_all:
        lines.append("")
        lines.append("Alle Rahmen:")
        lines.extend(describe(seen, start, full) for seen in frames)
    return "\n".join(lines)
