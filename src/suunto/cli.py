"""Kommandozeile: suunto scan | raw-log"""

from __future__ import annotations

import argparse
import asyncio
from contextlib import asynccontextmanager
from datetime import datetime

from bleak import BleakClient

from pathlib import Path

from . import ble, fit, heatshrink, snoop, workout
from .whiteboard import Whiteboard, WhiteboardError


async def cmd_scan(args: argparse.Namespace) -> None:
    print(f"Scanne {args.timeout:.0f} s ...")
    devices = await ble.discover(args.timeout)
    watches = [(d, a) for d, a in devices if ble.looks_like_watch(d, a)]
    shown = devices if args.all else watches

    for device, adv in shown:
        mark = "*" if ble.looks_like_watch(device, adv) else " "
        print(f"{mark} {device.address}  rssi {adv.rssi:4d}  {adv.local_name or device.name or '?'}")
        for uuid in adv.service_uuids:
            print(f"      service  {uuid}")
        for company, data in adv.manufacturer_data.items():
            print(f"      hersteller 0x{company:04x}  {data.hex()}")
        for uuid, data in adv.service_data.items():
            print(f"      servicedata {uuid}  {data.hex()}")
    print(f"{len(devices)} Geräte gesehen, {len(watches)} sehen nach Suunto aus.")

    if not args.services:
        return
    if len(watches) != 1:
        raise SystemExit("--services braucht genau eine gefundene Uhr.")

    device = watches[0][0]
    print(f"\nVerbinde mit {device.name} ({device.address}) – nur Service-Liste, kein Lesen, kein Abo ...")
    async with BleakClient(device, timeout=30) as client:
        print(f"verbunden, MTU {client.mtu_size}")
        for service in client.services:
            known = "  <- Whiteboard" if service.uuid.lower() == ble.WHITEBOARD_SERVICE else ""
            print(f"service {service.uuid}  handle 0x{service.handle:04x}  {service.description}{known}")
            for char in service.characteristics:
                role = {ble.WRITE_CHAR: "  <- write", ble.NOTIFY_CHAR: "  <- notify"}.get(char.uuid.lower(), "")
                print(
                    f"   char {char.uuid}  handle 0x{char.handle:04x}  "
                    f"[{','.join(char.properties)}]  maxwrite {char.max_write_without_response_size}{role}"
                )
                for desc in char.descriptors:
                    print(f"      desc {desc.uuid}  handle 0x{desc.handle:04x}")


async def cmd_raw_log(args: argparse.Namespace) -> None:
    device = await ble.find_watch(args.timeout, args.address)
    log = ble.RawLog()
    print(f"Mitschnitt: {log.path}")
    try:
        async with BleakClient(device, timeout=30) as client:
            log.note(f"verbunden mit {device.name} {device.address}, MTU {client.mtu_size}")
            await client.start_notify(ble.NOTIFY_CHAR, lambda _c, data: log.record("rx", bytes(data)))
            log.note("Notify abonniert")
            if args.handshake:
                await ble.write_chunked(client, ble.HANDSHAKE, log)
                log.note("Handshake gesendet")
            await asyncio.sleep(args.seconds)
            log.note("Ende")
    finally:
        log.close()


@asynccontextmanager
async def session(args: argparse.Namespace, label: str):
    """Uhr finden, verbinden, Handshake. Jeder Lauf schreibt einen Rohmitschnitt."""
    device = await ble.find_watch(args.timeout, args.address)
    log = ble.RawLog(label, echo=args.verbose)
    try:
        async with BleakClient(device, timeout=30) as client:
            log.note(f"verbunden mit {device.name} {device.address}, MTU {client.mtu_size}")
            wb = Whiteboard(client, log)
            await wb.start()
            yield wb
    finally:
        log.close()
        print(f"Mitschnitt: {log.path}")


def local(ts: int) -> str:
    return datetime.fromtimestamp(ts).strftime("%Y-%m-%d %H:%M:%S")


async def cmd_list(args: argparse.Namespace) -> None:
    async with session(args, "list") as wb:
        entries = await wb.list_entries()
    print(f"{'ID':>10}  {'Start (lokal)':19}  {'geändert (lokal)':19}  Rest")
    for e in entries:
        print(f"{e.id:>10}  {local(e.id):19}  {local(e.modified):19}  {e.rest.hex()}")
    print(f"{len(entries)} Einträge")


def save(name: str, data: bytes) -> bool:
    """Rohdaten nie überschreiben. False, wenn die Datei schon existiert."""
    path = ble.CAPTURES / name
    try:
        with path.open("xb") as f:
            f.write(data)
    except FileExistsError:
        print(f"  {name}: existiert schon, nicht überschrieben")
        return False
    print(f"  {name}: {len(data)} Byte")
    return True


async def pull_entries(wb: Whiteboard, entries: list, ids: list[int]) -> tuple[list[int], list[int]]:
    """Fehlende Rohdateien der genannten Einträge holen.

    Liefert (neu vollständig geholt, unvollständig übertragen und deshalb
    nicht gespeichert).
    """
    sizes = {e.id: int.from_bytes(e.rest[8:12], "little") for e in entries}
    done, failed = [], []
    for entry_id in ids:
        base = f"/Logbook/byId/{entry_id}"
        names = {part: f"logbook-{entry_id}.{suffix}" for part, suffix in
                 (("Descriptors", "descriptors.sbem"), ("Summary", "summary.sbem"), ("Data", "data.heatshrink"))}  # fmt: skip
        if all((ble.CAPTURES / name).exists() for name in names.values()):
            continue
        print(f"{entry_id}  ({local(entry_id)})")
        for part in ("Descriptors", "Summary"):
            if not (ble.CAPTURES / names[part]).exists():
                save(names[part], await wb.read_paged(f"{base}/{part}"))
        if (ble.CAPTURES / names["Data"]).exists():
            continue
        data = await wb.read_bulk(f"{base}/Data", progress=lambda n: print(f"\r  Data: {n} Byte", end="", flush=True))
        print()
        # Die Uhr nennt in der Eintragsliste die Größe von Data + Summary
        # (Annahme aus zwei Workouts, protocol-notes.md Abschnitt 8). Ein
        # abgerissener Stream würde sonst als vollständig gespeichert und nie
        # wieder geholt.
        expected = sizes.get(entry_id, 0) - (ble.CAPTURES / names["Summary"]).stat().st_size
        if entry_id in sizes and len(data) != expected:
            print(f"  NICHT gespeichert: {len(data)} Byte empfangen, die Uhr nennt {expected}")
            failed.append(entry_id)
            continue
        if not heatshrink.decode(data).startswith(b"SBEM0103"):
            print("  NICHT gespeichert: Data lässt sich nicht entpacken")
            failed.append(entry_id)
            continue
        save(names["Data"], data)
        done.append(entry_id)
    return done, failed


def report_failed(failed: list[int]) -> None:
    if failed:
        raise SystemExit(f"Unvollständig übertragen und nicht gespeichert: {failed}. Bitte noch einmal versuchen.")


async def cmd_pull(args: argparse.Namespace) -> None:
    async with session(args, "pull") as wb:
        entries = await wb.list_entries()
        if not entries:
            raise SystemExit("Das Logbuch der Uhr ist leer.")
        ids = args.ids or ([e.id for e in entries] if args.all else [entries[-1].id])
        done, failed = await pull_entries(wb, entries, ids)
    print(f"{len(done)} neu geholt, {len(ids) - len(done) - len(failed)} waren schon da.")
    report_failed(failed)


def hms(seconds: float) -> str:
    seconds = int(seconds)
    return f"{seconds // 3600}:{seconds % 3600 // 60:02d}:{seconds % 60:02d}"


async def cmd_info(args: argparse.Namespace) -> None:
    """Kennzahlen aus den Rohdateien – zum Abgleich mit der Suunto-App."""
    for entry_id in args.ids or workout.available_ids():
        w = workout.load(entry_id)
        h = w.header
        points = w.points
        print(f"{entry_id}  {w.activity}  {w.start:%Y-%m-%d %H:%M:%S %z}")
        print(f"  Dauer {hms(w.duration)}  (Pause {hms(h.get('Header.PauseDuration', 0))})"
              f"   Distanz {h.get('Header.Distance', 0) / 1000:.2f} km")  # fmt: skip
        print(f"  Aufstieg {h.get('Header.Ascent', 0):.0f} m   Abstieg {h.get('Header.Descent', 0):.0f} m"
              f"   höchster Punkt {h.get('Header.Altitude.Max', 0):.0f} m   tiefster {h.get('Header.Altitude.Min', 0):.0f} m")  # fmt: skip
        print(f"  Energie {h.get('Header.Energy', 0) / 4184:.0f} kcal   EPOC {h.get('Header.EPOC', 0):.1f}"
              f"   PTE {h.get('Header.PeakTrainingEffect', 0):.1f}")  # fmt: skip
        if w.total("HR.Avg") is not None:
            print(f"  Puls laut Uhr: Ø {w.total('HR.Avg', 60):.0f}, min {w.total('HR.Min', 60):.0f}, "
                  f"max {w.total('HR.Max', 60):.0f} bpm")  # fmt: skip
        else:
            bpm = [v * 60 for v in w.active("Sample.HR")]
            if bpm:
                print(f"  Puls aus {len(bpm)} Messwerten (ohne Pausen): "
                      f"Ø {sum(bpm) / len(bpm):.0f}, min {min(bpm):.0f}, max {max(bpm):.0f} bpm")  # fmt: skip
        _, speed = w.series("Sample.Speed")
        _, temp = w.series("Sample.Temperature")
        if speed and temp:
            print(f"  Tempo max {max(speed) * 3.6:.1f} km/h   Temperatur Ø {sum(temp) / len(temp) - 273.15:.0f} °C")
        if points:
            print(f"  GPS: {len(points)} Punkte in {len(w.segments)} Segment(en), "
                  f"Länge entlang der Punkte {sum(workout.track_length(s) for s in w.segments) / 1000:.2f} km")  # fmt: skip
            print(f"       Breite {min(p.lat for p in points):.4f}–{max(p.lat for p in points):.4f}, "
                  f"Länge {min(p.lon for p in points):.4f}–{max(p.lon for p in points):.4f}")  # fmt: skip
        print(f"  Uhr: {w.table.enum_label('Header.Device.Name')}, Firmware {w.table.enum_label('Header.Device.Info.SW')}")
        if w.table.unknown_formats or w.table.unknown_mods:
            print(f"  WARNUNG unbekannte Formate {w.table.unknown_formats}, Skalierungen {w.table.unknown_mods}")


def export(entry_id: int, out_dir: Path, formats: list[str], skip_exported: bool = False) -> None:
    """skip_exported: nichts tun, wenn es zu diesem Workout schon eine Exportdatei gibt."""
    w = workout.load(entry_id, samples=False)
    stem = f"{w.start:%Y-%m-%d_%H%M}_{w.activity.lower().replace(' ', '-')}"
    if skip_exported and any((out_dir / f"{stem}.{kind}").exists() for kind in formats):
        return
    w = workout.load(entry_id)
    out_dir.mkdir(parents=True, exist_ok=True)
    for kind in formats:
        path = out_dir / f"{stem}.{kind}"
        if kind == "gpx":
            if not w.points:
                print(f"{entry_id}: keine GPS-Punkte, kein GPX")
                continue
            path.write_text(workout.to_gpx(w), encoding="utf-8")
        else:
            path.write_bytes(fit.encode(w))
        print(f"  {path}")


async def cmd_export(args: argparse.Namespace) -> None:
    for entry_id in args.ids or workout.available_ids():
        export(entry_id, Path(args.out), args.format)


async def cmd_sync(args: argparse.Namespace) -> None:
    """Alles holen, was die Uhr hat und hier fehlt; danach fehlende Exporte schreiben."""
    failed: list[int] = []
    try:
        async with session(args, "sync") as wb:
            entries = await wb.list_entries()
            done, failed = await pull_entries(wb, entries, [e.id for e in entries])
        print(f"Uhr: {len(entries)} Einträge, {len(done)} neu geholt.")
    finally:
        # Auch wenn die Uhr nicht erreichbar war: was schon hier liegt, wird exportiert.
        for entry_id in workout.available_ids():
            export(entry_id, Path(args.out), args.format, skip_exported=True)
    report_failed(failed)


def add_export_options(p: argparse.ArgumentParser) -> None:
    p.add_argument("--out", default="exports", help="Zielordner (Standard: exports/)")
    p.add_argument("--format", nargs="+", choices=["gpx", "fit"], default=["gpx", "fit"], help="Standard: beide")


async def cmd_snoop(args: argparse.Namespace) -> None:
    try:
        print(snoop.report(args.file, show_all=args.all, full=args.full, save=args.save))
    except snoop.SnoopError as error:
        raise SystemExit(f"{args.file[0]}: {error}")


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(prog="suunto", description="Suunto 9 Baro per BLE auslesen, ohne Cloud")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("scan", help="Uhr finden; mit --services auch Services/Characteristics ausgeben")
    p.add_argument("--timeout", type=float, default=8.0, help="Scan-Dauer in Sekunden")
    p.add_argument("--all", action="store_true", help="alle BLE-Geräte zeigen, nicht nur Suunto")
    p.add_argument("--services", action="store_true", help="verbinden und GATT-Tabelle ausgeben")
    p.set_defaults(func=cmd_scan)

    p = sub.add_parser("raw-log", help="verbinden, Notify abonnieren, alles nach captures/ mitschreiben")
    p.add_argument("--timeout", type=float, default=8.0, help="Scan-Dauer in Sekunden")
    p.add_argument("--address", help="CoreBluetooth-UUID der Uhr (aus `suunto scan`)")
    p.add_argument("--seconds", type=float, default=20.0, help="wie lange mitschreiben")
    p.add_argument("--handshake", action="store_true", help="Session-Handshake senden (einziger Write)")
    p.set_defaults(func=cmd_raw_log)

    for name, func, text in (
        ("list", cmd_list, "Logbuch-Einträge der Uhr auflisten"),
        ("pull", cmd_pull, "Rohdaten eines Eintrags nach captures/ sichern (Standard: der neueste)"),
        ("sync", cmd_sync, "alles Neue von der Uhr holen und als GPX/FIT exportieren"),
    ):
        p = sub.add_parser(name, help=text)
        p.add_argument("--timeout", type=float, default=15.0, help="Scan-Dauer in Sekunden")
        p.add_argument("--address", help="CoreBluetooth-UUID der Uhr (aus `suunto scan`)")
        p.add_argument("-v", "--verbose", action="store_true", help="BLE-Verkehr auch auf der Konsole zeigen")
        p.set_defaults(func=func)
        if name == "pull":
            p.add_argument("ids", nargs="*", type=int, help="Logbuch-IDs (aus `suunto list`)")
            p.add_argument("--all", action="store_true", help="alle Einträge der Uhr")
        if name == "sync":
            add_export_options(p)

    p = sub.add_parser("snoop", help="Whiteboard-Verkehr aus einem Android-Mitschnitt (btsnoop_hci.log) lesen (ohne Uhr)")
    p.add_argument("file", type=Path, nargs="+", help="btsnoop_hci.log aus einem Android-Fehlerbericht; mehrere Teile in zeitlicher Folge")
    p.add_argument("--all", action="store_true", help="auch jeden einzelnen Rahmen auflisten")
    p.add_argument("--full", action="store_true", help="Inhalte nicht kürzen")
    p.add_argument("--save", type=Path, metavar="ORDNER", help="in Stücken geschriebene Dateien dort ablegen (überschreibt nichts)")
    p.set_defaults(func=cmd_snoop)

    p = sub.add_parser("info", help="Kennzahlen der Workouts in captures/ (ohne Uhr)")
    p.add_argument("ids", nargs="*", type=int, help="Logbuch-IDs; Standard: alle in captures/")
    p.set_defaults(func=cmd_info)

    p = sub.add_parser("export", help="GPX und FIT aus den Rohdaten in captures/ schreiben (ohne Uhr)")
    p.add_argument("ids", nargs="*", type=int, help="Logbuch-IDs; Standard: alle in captures/")
    add_export_options(p)
    p.set_defaults(func=cmd_export)

    args = parser.parse_args(argv)
    try:
        asyncio.run(args.func(args))
    except KeyboardInterrupt:
        pass
    except WhiteboardError as error:
        raise SystemExit(f"Protokollfehler: {error}")
    except TimeoutError:
        raise SystemExit(
            "Timeout: Die Uhr ist sichtbar, nimmt die Verbindung aber nicht an "
            "(mit anderem Gerät verbunden oder nicht im Kopplungsmodus?)."
        )


if __name__ == "__main__":
    main()
