"""Whiteboard/MDS: Framing und Request/Response über BLE.

Portiert nach ref/harbour-suuntosync (MIT, Copyright (c) 2026 Jarno):
src/ble/mdswirecodec.cpp, mdswhiteboardclient.cpp, logentriesdecoder.cpp.
Beschreibung des Protokolls: docs/protocol-notes.md.

Nur lesend: gesendet werden Handshake, GET (Lese-Verb), Fetch, Stream-Start/
-Stop und Handle-Freigabe. Kein PUT (0x0E), keine Schreib-Registrierung.
"""

from __future__ import annotations

import asyncio
import struct
import zlib
from dataclasses import dataclass

from bleak import BleakClient

from . import ble

DELIM, ESC, SYNC = 0x7E, 0x7D, 0xA5

T_BULK = 0x01
T_GET = 0x0A
T_RELEASE = 0x0B
T_FETCH = 0x0D
T_PUT = 0x0E
T_STREAM_START = 0x10
T_STREAM_STOP = 0x11
T_HANDSHAKE = 0x12
T_HANDSHAKE_ACK = 0x13

# Frames dieser Typen sind Anfragen. Kommen sie von der Uhr, sind es ihre
# eigenen Fragen an das "Handy" (z. B. GET /Media/Notification/Action direkt
# nach dem Handshake) und nie die Antwort auf eine unserer Anfragen.
REQUEST_TYPES = {T_GET, T_RELEASE, T_FETCH, T_PUT, T_STREAM_START, T_STREAM_STOP, T_HANDSHAKE}

STATUS_CONTINUE = 100
PAGE_HEADER = 19
BULK_HEADER = 22
ENTRIES_HEADER = 26
ENTRY_SIZE = 24


class WhiteboardError(Exception):
    pass


@dataclass
class Frame:
    type: int
    request_id: int
    body: bytes

    @property
    def status(self) -> int:
        """Antworten tragen nach dem 6-Byte-Handle einen HTTP-artigen Status."""
        return int.from_bytes(self.body[6:8], "little") if len(self.body) >= 8 else 0


@dataclass
class LogEntry:
    id: int  # Unix-Sekunden des Starts
    modified: int  # Unix-Sekunden
    rest: bytes  # 16 ungedeutete Bytes


def encode_frame(ftype: int, request_id: int, body: bytes) -> bytes:
    inner = struct.pack("<BBHH", SYNC, ftype, len(body), request_id) + body
    inner += struct.pack("<I", zlib.crc32(inner))
    out = bytearray([DELIM])
    for b in inner:
        if b in (DELIM, ESC):
            out += bytes([ESC, b ^ 0x20])
        else:
            out.append(b)
    out.append(DELIM)
    return bytes(out)


class Decoder:
    """Setzt Frames aus beliebig gestückelten Notifications zusammen."""

    def __init__(self) -> None:
        self._buf = bytearray()
        self._in_frame = False
        self._escape = False
        self.dropped = 0  # Frames mit falscher Länge oder CRC

    def feed(self, data: bytes) -> list[Frame]:
        frames = []
        for b in data:
            if b == DELIM:
                if self._in_frame and self._buf:
                    frame = self._parse()
                    if frame:
                        frames.append(frame)
                    else:
                        self.dropped += 1
                self._buf.clear()
                self._in_frame = True  # ein Delimiter beendet und eröffnet
                self._escape = False
            elif not self._in_frame:
                continue
            elif self._escape:
                self._buf.append(b ^ 0x20)
                self._escape = False
            elif b == ESC:
                self._escape = True
            else:
                self._buf.append(b)
        return frames

    def _parse(self) -> Frame | None:
        buf = bytes(self._buf)
        if len(buf) < 10 or buf[0] != SYNC:
            return None
        ftype, length, request_id = struct.unpack_from("<BHH", buf, 1)
        if len(buf) != 6 + length + 4:
            return None
        if zlib.crc32(buf[:-4]) != int.from_bytes(buf[-4:], "little"):
            return None
        return Frame(ftype, request_id, buf[6:-4])


def parse_entries(body: bytes) -> list[LogEntry]:
    """Antwort auf den Entries-Fetch: 26 Byte Kopf, dann 24-Byte-Sätze."""
    if len(body) < ENTRIES_HEADER:
        return []
    count = int.from_bytes(body[14:16], "little")
    if len(body) < ENTRIES_HEADER + count * ENTRY_SIZE:
        return []
    entries = []
    for i in range(count):
        at = ENTRIES_HEADER + i * ENTRY_SIZE
        entry_id, modified = struct.unpack_from("<II", body, at)
        entries.append(LogEntry(entry_id, modified, body[at + 8 : at + ENTRY_SIZE]))
    return entries


class Whiteboard:
    """Eine Sitzung mit der Uhr. Strikt seriell: eine Anfrage, eine Antwort."""

    def __init__(self, client: BleakClient, log: ble.RawLog | None = None) -> None:
        self._client = client
        self._log = log
        self._decoder = Decoder()
        # Die Uhr zählt ihre eigenen Anfragen ab 1 aufwärts; wir starten weit
        # darüber, damit sich die Nummern nicht überschneiden.
        self._next_id = 0x0100
        self._pending: tuple[int, asyncio.Future[Frame]] | None = None
        self._handshake: asyncio.Future[Frame] | None = None
        self._bulk: asyncio.Queue[Frame] = asyncio.Queue()
        self._held: bytes | None = None

    def _note(self, text: str) -> None:
        if self._log:
            self._log.note(text)

    async def start(self) -> None:
        self._handshake = asyncio.get_running_loop().create_future()
        await self._client.start_notify(ble.NOTIFY_CHAR, self._on_notify)
        await ble.write_chunked(self._client, ble.HANDSHAKE, self._log)
        try:
            await asyncio.wait_for(self._handshake, 10)
        except TimeoutError:
            raise WhiteboardError("Die Uhr hat den Handshake nicht beantwortet.") from None

    def _on_notify(self, _char, data: bytearray) -> None:
        data = bytes(data)
        if self._log:
            self._log.record("rx", data)
        for frame in self._decoder.feed(data):
            if frame.type == T_HANDSHAKE_ACK and frame.request_id == 0:
                if self._handshake and not self._handshake.done():
                    self._handshake.set_result(frame)
            elif frame.type == T_BULK and frame.request_id == 0:
                self._bulk.put_nowait(frame)
            elif frame.type in REQUEST_TYPES:
                self._note(f"Uhr fragt selbst: Typ 0x{frame.type:02x} ReqID {frame.request_id} {frame.body.hex()}")
            elif self._pending and self._pending[0] == frame.request_id and not self._pending[1].done():
                self._pending[1].set_result(frame)
            else:
                self._note(f"unerwartet: Typ 0x{frame.type:02x} ReqID {frame.request_id} {frame.body.hex()}")

    async def request(self, ftype: int, body: bytes, timeout: float = 10.0) -> Frame:
        request_id = self._next_id
        self._next_id = self._next_id + 1 if self._next_id < 0xFFFF else 0x0100
        future: asyncio.Future[Frame] = asyncio.get_running_loop().create_future()
        self._pending = (request_id, future)
        try:
            await ble.write_chunked(self._client, encode_frame(ftype, request_id, body), self._log)
            return await asyncio.wait_for(future, timeout)
        except TimeoutError:
            raise WhiteboardError(f"keine Antwort auf Typ 0x{ftype:02x} (ReqID {request_id})") from None
        finally:
            self._pending = None

    async def get(self, path: str) -> bytes:
        """Registriert einen Pfad lesend und liefert den 6-Byte-Handle."""
        raw = path.encode("ascii")
        frame = await self.request(T_GET, bytes([0x01, 0x80, 0x00, len(raw)]) + raw)
        if frame.status != 200:
            raise WhiteboardError(f"GET {path}: Status {frame.status} ({frame.body.hex()})")
        self._note(f"GET {path} -> Handle {frame.body[:6].hex()}")
        return frame.body[:6]

    async def _get_logbook(self, path: str) -> bytes:
        """GET auf /Logbook/byId/...; gibt danach den vorherigen Handle frei.

        Jedes GET hält einen Handle, nach etwa 30 verweigert die Uhr. Regel der
        Original-App: nach jedem weiteren GET den Handle des vorherigen lösen.
        """
        handle = await self.get(path)
        held, self._held = self._held, handle
        if held and held != handle:
            try:
                reply = await self.request(T_RELEASE, held)
                if reply.status != 200:
                    self._note(f"Freigabe {held.hex()}: Status {reply.status}")
            except WhiteboardError as error:
                self._note(f"Freigabe {held.hex()} unbeantwortet: {error}")
        return handle

    async def list_entries(self) -> list[LogEntry]:
        handle = await self.get("/Logbook/Entries")
        entries: dict[int, LogEntry] = {}
        # Erste Seite wie in der Referenz: Handle mit f0 vorn, keine Parameter.
        fetch_handle, params = b"\xf0" + handle[1:3] + b"\x01\x80\x00", b"\x00"
        for page in range(16):
            frame = await self.request(T_FETCH, fetch_handle + params)
            new = [e for e in parse_entries(frame.body) if e.id not in entries]
            entries.update((e.id, e) for e in new)
            self._note(f"Entries Seite {page}: {len(new)} neu, {len(frame.body)} Byte, Status {frame.status}")
            if frame.status != STATUS_CONTINUE or not new:
                if not entries and frame.status != 200:
                    raise WhiteboardError(f"Entries: Status {frame.status} ({frame.body.hex()})")
                break
            # Folgeseite: Cursor ist die letzte gesehene ID, Typcode 0x0007.
            fetch_handle = handle
            params = b"\x01\x07\x00" + struct.pack("<I", new[-1].id)
        return sorted(entries.values(), key=lambda e: e.id)

    async def read_paged(self, path: str) -> bytes:
        """/Summary und /Descriptors: Seiten zu je 19 Byte Kopf + Nutzdaten."""
        handle = await self._get_logbook(path)
        out = bytearray()
        while True:
            frame = await self.request(T_FETCH, handle + b"\x01\x06\x00" + struct.pack("<I", len(out)))
            if len(frame.body) < PAGE_HEADER:
                if 200 <= frame.status < 300:
                    break
                raise WhiteboardError(f"{path} @ {len(out)}: Status {frame.status} ({frame.body.hex()})")
            payload = frame.body[PAGE_HEADER:]
            declared = int.from_bytes(frame.body[11:13], "little")
            if declared != len(payload):
                self._note(f"{path} @ {len(out)}: Kopf nennt {declared} Byte, Seite hat {len(payload)}")
            out += payload
            if frame.status != STATUS_CONTINUE or not payload:
                break
        return bytes(out)

    async def read_bulk(self, path: str, progress=None) -> bytes:
        """/Data: GET, Stream-Start, Chunk-Flut bis 2 s Stille, Stream-Stop."""
        handle = await self._get_logbook(path)
        while not self._bulk.empty():
            self._bulk.get_nowait()
        started = await self.request(T_STREAM_START, handle + b"\x00")
        self._note(f"Stream-Start {path}: Typ 0x{started.type:02x} Status {started.status} {started.body.hex()}")
        out = bytearray()
        problem = None
        wait = 6.0  # bis zum ersten Chunk großzügiger als zwischen Chunks
        try:
            while True:
                try:
                    frame = await asyncio.wait_for(self._bulk.get(), wait)
                except TimeoutError:
                    break
                wait = 2.0
                body = frame.body
                if len(body) < BULK_HEADER:
                    problem = f"Bulk-Chunk zu kurz: {body.hex()}"
                    break
                offset = int.from_bytes(body[10:14], "little")
                size = int.from_bytes(body[14:16], "little")
                if offset != len(out) or BULK_HEADER + size > len(body):
                    problem = f"Lücke im Bulk-Stream: erwartet Offset {len(out)}, bekommen {offset} (+{size})"
                    break
                out += body[BULK_HEADER : BULK_HEADER + size]
                if progress:
                    progress(len(out))
        finally:
            # Pflicht: ohne Stop liefert kein weiterer /Data-Abruf mehr Daten.
            try:
                stopped = await self.request(T_STREAM_STOP, handle + b"\x00")
                self._note(f"Stream-Stop: Typ 0x{stopped.type:02x} Status {stopped.status}")
            except Exception as error:  # Verbindung weg o. ä.; Ursache steht oben
                self._note(f"Stream-Stop unbeantwortet: {error}")
        if problem:
            raise WhiteboardError(problem)
        if not out:
            raise WhiteboardError(f"{path}: keine Bulk-Daten (Start-Status {started.status})")
        if self._decoder.dropped:
            self._note(f"{self._decoder.dropped} Frames mit CRC-/Längenfehler verworfen")
        return bytes(out)
