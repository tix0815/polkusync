# Backup format

What the Android app writes to your own server (`core/Backup.kt`), so that the
data stays usable without the app. `tools/restore_backup.py` reads it too.

## Principles

- Nothing valid is ever overwritten, and only superseded versions are deleted
  (see "Old states"). Every file carries a checksum
  of its content in its name; a new content gets a new name.
- A *state* is a list of such files. It is written last, after the app has
  listed the server's folders and found every file there with the right size.
  An aborted run leaves files that no state mentions yet, nothing worse.
- Files are first written as `<name>.part` and then renamed.
- Several phones can share a folder; each writes its own states.

## Folder

```
polkusync-backup.txt        header
states/<time>-<id>.txt      one state each; time in UTC, id of the installation
files/<path>.<hash>.<ext>   the files, not encrypted
objects/<name>              the files, encrypted (instead of files/)
```

The header is text with tab-separated fields: `polkusync-backup` (version, 1),
`encryption` (`none` or `aes-256-gcm pbkdf2-hmac-sha256`) and, if encrypted,
`salt` (hex), `rounds` and `check`.

A state is text, tab-separated:

```
polkusync-state  1
created          2031-05-17T07:30:00Z
device           Example Phone
workouts         42
file             <sha256>  <size>  <path in the app>  <size>:<place> <size>:<place> ...
end              <number of file lines>
```

A file usually has one place. Files under `health/` above 64 KiB are split
into parts of 64 KiB: they grow at the end, so only the last part changes.
Joined in order, the parts give the file; size and SHA-256 must match.

## Old states

With the first new state of a day (UTC) the app thins out the states of its own
installation: the last one of each day stays for 30 days, before that the last
one of each month for a year, counted from the newest state. Files that no
remaining state of any installation mentions are deleted first, then the
states that needed them.

- Only `health/*` and the `.json` files are ever rewritten by the app, so only
  they have superseded versions. A state that is the last one to contain
  anything else, such as a workout deleted on the phone, stays.
- If any state in the folder cannot be read, nothing is deleted.

## Content

| path | content |
|---|---|
| `imports/*.fit`, `*.gpx` | imported workouts, unchanged |
| `exports/*.fit`, `*.gpx` | workouts from the watch, converted |
| `captures/*` | their raw data as sent by the watch |
| `health/*` | activity and resources as records of the watch, sleep as `.sbm` |
| `photos/*`, `photos.json` | photos, unchanged, and which workout they belong to |
| `routes/*` | planned routes from an account export |
| `names.json`, `settings.json` | names and places, settings (no passwords) |

Not included because they can be recreated: the overview index, map tiles and
sync logs.

## Encryption

- `master` = PBKDF2-HMAC-SHA256(password as UTF-8 in Unicode form NFC, salt,
  rounds), 32 bytes
- file key = HMAC-SHA256(master, `files`), name key = HMAC-SHA256(master, `names`)
- `check` = first 32 hex digits of HMAC-SHA256(name key, `polkusync-backup`)
- object name = first 40 hex digits of HMAC-SHA256(name key, `object:` + SHA-256
  of the content in hex)
- file = `PSB1`, 12 bytes nonce, AES-256-GCM ciphertext with 16 bytes tag; the
  additional data is the place, for example `objects/3f…` or `states/….txt`

States are encrypted the same way. Whoever sees the folder still learns the
number, sizes and times of the files, and the names of the states.
