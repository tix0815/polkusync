"""SBEM0103: Container, Descriptor-Tabelle der Uhr, tabellengetriebener Decoder.

Format nach ref/harbour-suuntosync (MIT): sbemcontainer.cpp, sbemtable.cpp,
smldecoder.cpp; siehe docs/protocol-notes.md, Abschnitt 6. Die Chunk-IDs sind
modell- und firmwareabhängig und kommen deshalb immer aus /Descriptors der Uhr,
nie aus einer festen Tabelle.
"""

from __future__ import annotations

import ast
import math
import struct
from dataclasses import dataclass, field

MAGIC = b"SBEM0103"

# Format -> (struct-Code, Bytes). d0 = "unverändert" (0 Byte), utf8 = bis NUL.
FORMATS = {
    "uint8": ("B", 1), "int8": ("b", 1), "bool": ("B", 1), "enum": ("B", 1),
    "uint16": ("<H", 2), "int16": ("<h", 2), "uint32": ("<I", 4), "int32": ("<i", 4),
    "float32": ("<f", 4), "float64": ("<d", 8), "local64": ("<Q", 8),
    "dint8": ("b", 1), "duint8": ("B", 1), "dint16": ("<h", 2),
    "d0": (None, 0), "utf8": (None, -1),
}  # fmt: skip

PREFIXES = (
    "Samples.TimelineSample.Attributes.suunto/sml.",
    "Samples+TimelineSample.",
    "Samples.TimelineSample.",
)


def read_chunks(buf: bytes) -> list[tuple[int, bytes]]:
    """TLV-Folge nach der Magic: [id:u8][len:u8, 0xFF -> u32 LE][value]."""
    if buf[:8] != MAGIC:
        raise ValueError(f"kein SBEM0103-Container (beginnt mit {buf[:8]!r})")
    chunks = []
    pos = 8
    while pos < len(buf):
        if pos + 2 > len(buf):
            raise ValueError(f"Container endet mitten im Chunk-Kopf (Offset {pos})")
        chunk_id, length = buf[pos], buf[pos + 1]
        pos += 2
        if chunk_id == 0xFF:
            # Die Referenz liest hier an zwei Stellen verschieden breite IDs;
            # in unseren Daten kommt der Fall nicht vor. Lieber abbrechen als raten.
            raise ValueError(f"erweiterte Chunk-ID bei Offset {pos - 2} wird nicht unterstützt")
        if length == 0xFF:
            (length,) = struct.unpack_from("<I", buf, pos)
            pos += 4
        if pos + length > len(buf):
            raise ValueError(f"Chunk 0x{chunk_id:02x} ragt über das Ende hinaus (Offset {pos})")
        chunks.append((chunk_id, buf[pos : pos + length]))
        pos += length
    return chunks


def decode_local64(raw: int) -> int:
    """local64 -> UTC-Millisekunden.

    Untere 56 Bit: ms seit Epoche in Ortszeit. Obere 8 Bit: UTC-Offset in
    Viertelstunden, vorzeichenbehaftet.
    """
    quarter_hours = struct.unpack("b", bytes([raw >> 56]))[0]
    return (raw & 0x00FFFFFFFFFFFFFF) - quarter_hours * 15 * 60 * 1000


def _linear(expression: str) -> tuple[float, float] | None:
    """<MOD>-Ausdruck über x als (Faktor, Offset); None, wenn nicht auswertbar.

    Erlaubt sind nur Zahlen, x, PI und + - * / ^ – alles andere wird abgelehnt,
    der Ausdruck kommt schließlich vom Gerät.
    """
    try:
        tree = ast.parse(expression.replace("^", "**"), mode="eval")
    except SyntaxError:
        return None
    for node in ast.walk(tree):
        ok = isinstance(node, (ast.Expression, ast.BinOp, ast.UnaryOp, ast.Add, ast.Sub, ast.Mult,
                               ast.Div, ast.Pow, ast.USub, ast.Load))  # fmt: skip
        ok = ok or (isinstance(node, ast.Constant) and isinstance(node.value, (int, float)))
        ok = ok or (isinstance(node, ast.Name) and node.id in ("x", "PI"))
        if not ok:
            return None
    code = compile(tree, "<MOD>", "eval")

    def f(x: float) -> float:
        return eval(code, {"__builtins__": {}}, {"x": x, "PI": math.pi})

    try:
        offset, scale = f(0.0), f(1.0) - f(0.0)
        if not math.isclose(f(1000.0), offset + 1000.0 * scale, rel_tol=1e-9):
            return None  # nicht linear: lieber keinen Wert als einen falschen
    except (ArithmeticError, TypeError):
        return None
    return scale, offset


@dataclass
class Descriptor:
    id: int
    name: str = ""  # Pfad ohne die gemeinsamen Präfixe, "+" als "."
    format: str = ""
    size: int | None = 0  # None = unbekanntes Format
    nil: float | None = None  # Rohwert, der "kein Messwert" bedeutet
    scale: float = 1.0
    offset: float = 0.0
    mod: str = ""  # <MOD>-Ausdruck; gesetzt, aber nicht auswertbar -> scaled False
    scaled: bool = True
    delta_of: int = 0
    enum: dict[int, str] = field(default_factory=dict)
    children: list[int] = field(default_factory=list)  # nicht leer = Gruppe


class Table:
    """Die Feldtabelle einer Uhr, aus dem rohen /Descriptors-Abruf."""

    def __init__(self, raw: bytes) -> None:
        self.by_id: dict[int, Descriptor] = {}
        self.unknown_formats: list[str] = []
        self.unknown_mods: list[str] = []
        for chunk_id, value in read_chunks(raw):
            if chunk_id != 0 or len(value) < 3:
                continue
            (desc_id,) = struct.unpack_from("<H", value)
            text = value[2:].split(b"\0", 1)[0].decode("utf-8", "replace")
            self.by_id[desc_id] = self._parse(desc_id, text)

    def _parse(self, desc_id: int, text: str) -> Descriptor:
        tags = {}
        for line in text.split("\n"):
            if line.startswith("<") and ">" in line:
                tag, value = line[1:].split(">", 1)
                tags[tag] = value
        d = Descriptor(desc_id)
        if "GRP" in tags:
            d.children = [int(c) for c in tags["GRP"].split(",") if c]
            return d
        path = tags.get("PTH", "")
        for prefix in PREFIXES:
            if path.startswith(prefix):
                path = path[len(prefix) :]
                break
        d.name = path.replace("+", ".")
        d.delta_of = int(tags.get("DELTAREF", 0))
        frm = tags.get("FRM", "")
        if frm.startswith("enum:"):
            d.format = "enum"
            for item in frm[5:].split(","):
                number, _, label = item.partition("=")
                if number.strip().lstrip("-").isdigit():
                    d.enum[int(number)] = label
        elif frm:
            parts = frm.split(",")
            d.format = parts[0]
            for flag in parts[1:]:
                if flag.startswith("nillable="):
                    d.nil = float(flag[9:])
        if d.format in FORMATS:
            d.size = FORMATS[d.format][1]
        elif frm:
            d.size = None
            self.unknown_formats.append(f"{desc_id}: {frm}")
        if "MOD" in tags:
            d.mod = tags["MOD"].split(",")[0].strip()
            linear = _linear(d.mod)
            if linear:
                d.scale, d.offset = linear
            else:
                d.scaled = False
                self.unknown_mods.append(f"{desc_id}: {d.mod}")
        return d

    def enum_label(self, name: str) -> str | None:
        """Für einwertige Enums (Gerätename, Firmware, ...): der Text selbst."""
        for d in self.by_id.values():
            if d.name == name and len(d.enum) == 1:
                return next(iter(d.enum.values()))
        return None


@dataclass
class Record:
    """Ein dekodierter Chunk: Zeitstempel der Timeline plus Felder nach Name."""

    chunk_id: int
    time_ms: int | None  # UTC
    values: dict[str, object]
    utc_offset_min: int | None = None  # Zeitzone der Uhr, aus dem ersten local64-Feld


TIME = "TimeISO8601"


def decode(chunks: list[tuple[int, bytes]], table: Table) -> list[Record]:
    """Jeden Gruppen-Chunk in seine Felder zerlegen.

    Werte kommen in der Einheit des Schemas (<MOD> angewandt): Hz für HR und
    Kadenz, Kelvin, Radiant für Breite/Länge, m, m/s. local64 wird zu UTC-ms.
    Delta-Felder werden auf ihr Bezugsfeld aufaddiert und unter dessen Namen
    gemeldet. Felder ohne Messwert (nillable) fehlen im Ergebnis.
    """
    running: dict[int, float] = {}  # laufender Rohwert je Descriptor
    records = []
    for chunk_id, value in chunks:
        group = table.by_id.get(chunk_id)
        if group is None or not group.children:
            continue
        values: dict[str, object] = {}
        utc_offset = None
        pos = 0
        for child_id in group.children:
            d = table.by_id.get(child_id)
            if d is None or d.size is None:
                break  # ab hier ist die Aufteilung des Chunks unbekannt
            if d.size == 0:
                continue
            if d.format == "utf8":
                end = value.find(b"\0", pos)
                end = len(value) if end < 0 else end
                _put(values, d.name, value[pos:end].decode("utf-8", "replace"))
                pos = end + 1
                continue
            if pos + d.size > len(value):
                break  # Gruppen können kürzer sein als die Kinderliste
            (raw,) = struct.unpack_from(FORMATS[d.format][0], value, pos)
            pos += d.size
            if d.format == "local64":
                if utc_offset is None:
                    utc_offset = struct.unpack("b", bytes([raw >> 56]))[0] * 15
                raw = decode_local64(raw)

            target = d
            if d.delta_of:
                target = table.by_id.get(d.delta_of)
                if target is None or target.id not in running:
                    continue  # noch kein absoluter Wert, auf den das Delta aufsetzt
                raw = running[target.id] + raw
                running[target.id] = raw
            else:
                if d.nil is not None and raw == d.nil:
                    continue  # darf nicht Basis späterer Deltas werden
                running[d.id] = raw
            if target.nil is not None and raw == target.nil:
                continue
            if not target.scaled:
                continue
            if target.mod:
                raw = raw * target.scale + target.offset
            _put(values, target.name, raw)
        time_ms = values.get(TIME)
        time_ms = int(time_ms) if isinstance(time_ms, (int, float)) else None
        records.append(Record(chunk_id, time_ms, values, utc_offset))
    return records


def _put(values: dict[str, object], name: str, value: object) -> None:
    """Wiederholte Felder einer Gruppe (z. B. R-R-Intervalle) werden zur Liste."""
    if name not in values:
        values[name] = value
    elif isinstance(values[name], list):
        values[name].append(value)
    else:
        values[name] = [values[name], value]
