<h1 align="center">
  <img src="docs/icon.svg" width="128" height="128" alt="PolkuSync app icon"><br>
  PolkuSync
</h1>

Workouts from a Suunto 9 Baro straight to your own devices over Bluetooth LE.
No cloud, no account, no vendor app in between. *Polku* is Finnish for
"path".

PolkuSync is for people who know their way around GPS data: it shows tracks
point by point, lets you analyse them, and exports them the way mapping and
training tools expect.

Not affiliated with or endorsed by Suunto. "Suunto" is a trademark of its
owner and is used here only to say which watch this works with.

## What is in here

| Path | What |
|---|---|
| `android/` | The Android app (Kotlin, Jetpack Compose). Module `core` is plain Kotlin (protocol, decoders, export); module `app` adds Bluetooth, storage and the interface. |
| `src/suunto/` | The same protocol as a command-line tool for macOS (Python, `bleak`). It is the reference: format changes go here first. |
| `docs/protocol-notes.md` | Everything known about the protocol and what was verified on a real watch (German). |
| `docs/backup-format.md` | The backup format, so that the data stays readable without the app. |
| `tools/restore_backup.py` | Restores a backup on a computer, encrypted or not, without the app. |
| `docs/feature-inventory.md` | What the vendor app can do, and what is in scope here (German). |

## The app

- Fetches every workout that is on the watch and not yet on the phone, as a
  foreground service that keeps going with the screen off. The watch is only
  ever read.
- Overview with filters and a calendar; detail view with map, charts for
  every recorded metric on a shared cursor, all statistics, GPS quality and
  the raw values.
- Map layers behind the layers button on every map: three base maps
  (OpenStreetMap, OpenTopoMap, CyclOSM) or none, route overlays for hiking,
  cycling and mountain biking, a slider for the level of detail (which tile
  level is shown at a given scale), and switches for what the app draws
  itself (track, start and finish, kilometre marks, single fixes, scale bar).
- Export as GPX, KML, KMZ, GeoJSON, TCX, CSV, JSON or FIT: a section only,
  a privacy zone around start and finish, simplification (Douglas-Peucker),
  markers (start, finish, kilometres, highest point, pauses).
- Full-screen map that you can trace with a chart below it, or play along the
  track.
- Several days as one tour, viewed and analysed like a single workout: one map
  and one set of charts, kilometres counted through all stages, highest point,
  totals, and each stage on its own with a tap. Export in a single file, with a
  marker per day.
- Automatic backup of everything in the app (workouts, health, photos, names,
  settings) to a folder on the device, to your own server or NAS over SFTP, or
  both: after every sync and import, when the app is opened, and daily or
  weekly; over Wi-Fi only or mobile data too. Every run compares what is really
  there and sends only what is missing. Older states are thinned out (one per
  day for 30 days, then one per month for a year); workouts and photos are
  never deleted from the backup. Optional encryption (AES-256-GCM); restores on an empty phone.
- Every stage carries the place names of its start and finish and can be
  given a name of its own.
- Import of FIT files (single, several, or a ZIP).
- Moving over from the vendor app: the app
  reads the account data export you can request there (a ZIP) as a file,
  without going online. It takes over every workout, the daily activity,
  resources and sleep, adds nothing twice, lets data read from the watch take
  precedence, and reports what the archive held and what was new. Photos
  are assigned to their workout by time, unclear ones after asking; routes
  are stored but not shown yet.
- Photos per workout: from the import or from your gallery, also as the
  background of a shared picture.
- Health tab: steps, active energy and heart
  rate from the watch's ten-minute blocks, and sleep (duration, deep sleep,
  quality, heart rate, time awake, sleep times and how regular they are), per
  day and as trends over a week, four weeks, six months and a year. Reading
  the activity and reading sleep have each run against the watch once; the
  views have only been checked in the emulator. A Suunto 9 Baro records
  no sleep stages, so there are none to show.
- Sets the watch's time and time zone on every sync and renews its GPS
  assistance data (predicted satellite orbits for a faster fix), both the way
  the vendor app does it. Setting the time has
  run against the watch repeatedly, the upload of the GPS data once (in 0.4 it
  is off until you switch it on).
- Writes to the watch in three places only, each exactly as recorded from the
  vendor app and each with its own switch: the time, the GPS assistance data,
  and deleting the temporary file the watch creates when asked for sleep.
  Only the Suunto 9 Baro is written to; on other models all three are skipped.
- Share as picture: six designs for a workout
  (map, track coloured by speed, poster, night, story, transparent sticker) and
  three for a trip of several days in one picture. Eight aspect ratios from
  9:16 to 16:9, your own photo as background (HEIC works) with a free crop,
  adjustable track size, optional tint behind the text. Title, up to ten
  figures, base map and a privacy zone are selectable.
- Map only: the map with the track or a whole tour and nothing else, for a
  talk or a document. Free section, resolution up to 4000 pixels on the longer
  side, optional markers (start and finish, kilometres, days, scale bar), and
  one colour for all stages instead of one per stage.
- Coordinates in decimal degrees, degrees-minutes, degrees-minutes-seconds
  and UTM.
- German and English. The app follows the device language and can be switched
  per app in the Android settings.

### Network access

The app goes online for four things only, all optional:

- map tiles (cached on the device for 30 days, only for the area on screen,
  two requests at a time): the base maps from tile.openstreetmap.org,
  tile.opentopomap.org or tile-cyclosm.openstreetmap.fr, and, only if you
  switch them on, the route overlays from tile.waymarkedtrails.org. Each
  operator sees which map sections are loaded. "No map" loads nothing;
- place names for start and finish, by reverse geocoding with Nominatim. This
  sends the two coordinates, rounded to about 10 m, once per place. If a
  workout starts at home, that is where you live. The public server has a
  [usage policy](https://operations.osmfoundation.org/policies/nominatim/);
  the app asks at most every 2.5 seconds and never twice for the same place,
  and the server can be changed in the settings;
- the GPS assistance data for the watch: one file from a Suunto server
  (devices.suunto-operations.com), the same one the vendor app fetches, only
  when the watch reports that its data is older than three days. The request
  carries no account, no key and nothing about you, the watch or your
  workouts; the server sees your IP address like any other;
- the backup, off until you set it up: only to the SFTP server you enter. The
  app shows the server's key fingerprint before it sends the password and
  refuses to continue if the key changes later.

### Status

Version 0.5.1. New since 0.5 is the plain map as a picture, in up to 4000
pixels, so far only checked in the emulator. New in 0.5 were the backup and
the tour view. The backup into a folder has
run on a phone; the one over SFTP only in the emulator against a test server,
not yet against a real NAS. Fetching is tested against a Suunto 9 Baro on a Pixel 10 Pro
(Android 17), including in the background with the screen locked; the files
written on the phone are byte-identical to those of the Mac tool. Most of the
interface has so far only been checked in the emulator, and none of the
exported files has been opened in third-party software yet. Other watch
models are untested. Details and open questions: `docs/protocol-notes.md`.

Setting the clock is limited to time zones with daylight saving time. Recorded
from the vendor app, and run at the watch, is standard time only; in summer the
value follows the watch's own field names and the app checks the result. In
other time zones it leaves the clock alone and says so in the sync result.

The watch keeps a single pairing. While it is paired with the vendor app it
refuses this one, and the other way round.

### Installing

Signed APKs are attached to the
[releases](https://github.com/tix0815/polkusync/releases). They need
Android 13 or later and are installed by hand (sideloading); there is no
store listing.

### Building

    export JAVA_HOME=/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home
    cd android
    ./gradlew :core:test :app:assembleDebug     # needs SDK platform android-37.2
    adb install -r app/build/outputs/apk/debug/app-debug.apk

`./gradlew :app:assembleRelease` builds the release variant. It is signed if
a file with `storeFile`, `storePassword`, `keyAlias` and `keyPassword` is
found via the environment variable `POLKUSYNC_SIGNING` or at
`~/.android/polkusync-release.properties`; otherwise it stays unsigned.

Most tests in `android/core` compare the Kotlin code with the Python code on
real recordings. Those recordings contain GPS tracks and a serial number and
are not part of this repository; without them the tests that need them are
skipped.

## The command-line tool

    uv run suunto scan      # find the watch, list services
    uv run suunto list      # logbook entries on the watch
    uv run suunto sync      # fetch what is missing, write GPX and FIT to exports/
    uv run suunto info      # decode a fetched workout
    uv run suunto export    # write GPX and FIT again from captures/

Raw data lands in `captures/` and is never overwritten.

## Credits

The protocol knowledge comes from
[harbour-suuntosync](https://github.com/jarnose/harbour-suuntosync) (MIT).
See `THIRD-PARTY-NOTICES.md`.

## License

MIT, see `LICENSE`.
