# /// script
# requires-python = ">=3.11"
# dependencies = ["cryptography"]
# ///
"""Reads a PolkuSync backup without the app (format: docs/backup-format.md).

    uv run tools/restore_backup.py <backup folder> <empty target folder> [--state NAME] [--list]

Works on a local copy of the folder or on a mounted share. Only reads there.
If the backup is encrypted, the password is asked for (or taken from the
environment variable POLKUSYNC_BACKUP_PASSWORD).
"""

import argparse
import getpass
import hashlib
import hmac
import os
import sys
import unicodedata
from pathlib import Path, PurePosixPath


def header(folder: Path) -> dict[str, str]:
    lines = (folder / "polkusync-backup.txt").read_text("utf-8").splitlines()
    fields = dict(line.split("\t") for line in lines if line.count("\t") == 1)
    if fields.get("polkusync-backup") != "1":
        sys.exit("Unknown version of the backup format.")
    return fields


class Reader:
    def __init__(self, folder: Path):
        self.folder = folder
        fields = header(folder)
        self.key = None
        if fields["encryption"] != "none":
            password = os.environ.get("POLKUSYNC_BACKUP_PASSWORD") or getpass.getpass("Backup password: ")
            secret = hashlib.pbkdf2_hmac(
                "sha256", unicodedata.normalize("NFC", password).encode(), bytes.fromhex(fields["salt"]), int(fields["rounds"])
            )
            keys = {use: hmac.new(secret, use.encode(), "sha256").digest() for use in ("files", "names")}
            if hmac.new(keys["names"], b"polkusync-backup", "sha256").hexdigest()[:32] != fields["check"]:
                sys.exit("Wrong password.")
            self.key = keys["files"]

    def read(self, place: str) -> bytes:
        data = (self.folder / place).read_bytes()
        if self.key is None:
            return data
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM

        if data[:4] != b"PSB1":
            raise ValueError(f"not a backup file: {place}")
        return AESGCM(self.key).decrypt(data[4:16], data[16:], place.encode())


def safe(path: str) -> bool:
    parts = PurePosixPath(path).parts
    return bool(parts) and not path.startswith("/") and ".." not in parts and "\\" not in path


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("backup", type=Path)
    parser.add_argument("target", type=Path, nargs="?")
    parser.add_argument("--state", help="name of a file in states/ (default: the newest)")
    parser.add_argument("--list", action="store_true", help="only list the states")
    args = parser.parse_args()

    reader = Reader(args.backup)
    names = sorted(p.name for p in (args.backup / "states").glob("*.txt"))
    if not names:
        sys.exit("The backup holds no state.")
    if args.list or args.target is None:
        for name in names:
            rows = reader.read(f"states/{name}").decode().splitlines()
            print(name, "|", " | ".join(row.replace("\t", " ") for row in rows[1:4]))
        return
    if args.target.exists() and any(args.target.iterdir()):
        sys.exit("The target folder is not empty.")

    rows = [row.split("\t") for row in reader.read(f"states/{args.state or names[-1]}").decode().splitlines()]
    files = [row for row in rows if row[0] == "file"]
    if rows[-1] != ["end", str(len(files))]:
        sys.exit("The state is incomplete.")
    damaged = 0
    for _, sha, size, path, parts in files:
        try:
            if not safe(path):
                raise ValueError("unsafe path")
            data = b"".join(reader.read(part.split(":", 1)[1]) for part in parts.split())
            if len(data) != int(size) or hashlib.sha256(data).hexdigest() != sha:
                raise ValueError("checksum does not match")
        except Exception as error:  # one damaged file must not stop the others
            damaged += 1
            print(f"NOT restored: {path}: {error!r}", file=sys.stderr)
            continue
        target = args.target / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
    print(f"{len(files) - damaged} of {len(files)} files restored to {args.target}")
    sys.exit(1 if damaged else 0)


if __name__ == "__main__":
    main()
