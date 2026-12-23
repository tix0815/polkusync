"""BLE-Grundlagen: UUIDs, Uhr finden, Rohmitschnitt.

Herkunft der Konstanten: ref/harbour-suuntosync (MIT), siehe
docs/protocol-notes.md. Alles dort als [Ref-belegt] markierte ist an der
Testuhr erst bestätigt, wenn es hier im Kommentar steht.
"""

from __future__ import annotations

import json
import time
from datetime import datetime
from pathlib import Path

from bleak import BleakClient, BleakScanner
from bleak.backends.device import BLEDevice
from bleak.backends.scanner import AdvertisementData

WHITEBOARD_SERVICE = "61353090-8231-49cc-b57a-886370740041"
WRITE_CHAR = "17816557-5652-417f-909f-3aee61e5fa85"
NOTIFY_CHAR = "34802252-7185-4d5d-b431-630e7050e8f0"

# Wörtlicher Mitschnitt der Original-App (Suunto Race), TYPE=0x12, ReqID 0.
# Inhalt nicht verstanden; die Uhr antwortet mit TYPE=0x13.
HANDSHAKE = bytes.fromhex(
    "7ea5122000000009092016455641100441101000000004010200000000000300"
    "000000000000004204a8677e"
)

CAPTURES = Path(__file__).resolve().parents[2] / "captures"


def looks_like_watch(device: BLEDevice, adv: AdvertisementData) -> bool:
    name = (adv.local_name or device.name or "").lower()
    return "suunto" in name or WHITEBOARD_SERVICE in [u.lower() for u in adv.service_uuids]


async def discover(timeout: float) -> list[tuple[BLEDevice, AdvertisementData]]:
    found = await BleakScanner.discover(timeout=timeout, return_adv=True)
    return sorted(found.values(), key=lambda da: da[1].rssi, reverse=True)


async def find_watch(timeout: float, address: str | None = None) -> BLEDevice:
    """Erste passende Uhr. `address` ist auf macOS die CoreBluetooth-UUID."""

    def matches(device: BLEDevice, adv: AdvertisementData) -> bool:
        if address:
            return device.address.lower() == address.lower()
        return looks_like_watch(device, adv)

    device = await BleakScanner.find_device_by_filter(matches, timeout=timeout)
    if device is None:
        raise SystemExit("Keine Uhr gefunden. In Reichweite? Mit anderem Gerät verbunden?")
    return device


class RawLog:
    """Schreibt jeden Write (tx) und jede Notification (rx) als JSON-Zeile.

    Neue Datei pro Lauf, nie überschreiben: captures/ ist die Testbasis.
    """

    def __init__(self, label: str = "rawlog", echo: bool = True) -> None:
        self.echo = echo
        CAPTURES.mkdir(exist_ok=True)
        stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
        self.path = CAPTURES / f"{label}-{stamp}.jsonl"
        self._file = self.path.open("x")
        self._start = time.monotonic()

    def record(self, direction: str, data: bytes, **extra) -> None:
        entry = {
            "t": round(time.monotonic() - self._start, 4),
            "wall": datetime.now().isoformat(timespec="milliseconds"),
            "dir": direction,
            "len": len(data),
            "hex": data.hex(),
            **extra,
        }
        self._file.write(json.dumps(entry) + "\n")
        self._file.flush()
        if self.echo:
            print(f"{entry['t']:9.3f} {direction} {len(data):4d}  {data.hex()}")

    def note(self, text: str) -> None:
        self._file.write(json.dumps({"t": round(time.monotonic() - self._start, 4), "note": text}) + "\n")
        self._file.flush()
        if self.echo:
            print(f"# {text}")

    def close(self) -> None:
        self._file.close()


async def write_chunked(client: BleakClient, data: bytes, log: RawLog | None = None) -> None:
    """Write Without Response, gestückelt auf das, was die Verbindung trägt."""
    char = client.services.get_characteristic(WRITE_CHAR)
    size = char.max_write_without_response_size or 20
    for offset in range(0, len(data), size):
        chunk = data[offset : offset + size]
        await client.write_gatt_char(char, chunk, response=False)
        if log:
            log.record("tx", chunk)
