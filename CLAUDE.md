# PolkuSync — Tracks direkt von der Suunto 9 Baro, ohne Cloud

## Ziel
Eigenes Tool, das Workouts/Tracks per Bluetooth LE direkt von der Suunto 9 Baro
liest und lokal als FIT und GPX ablegt. Keine Suunto-Cloud, keine Suunto-API,
keine Suunto-App im Datenpfad.

Phase 1: Protokoll auf dem Mac (dieses Repo) zum Laufen bringen.
Phase 2: Android-App, die den fertigen Protokoll-Code portiert.

Umfang (vom Nutzer festgelegt, 2026-12-23, zuletzt am Abend erweitert):
- Daten: die eigenen Workouts von der Uhr holen und exportieren (GPX, FIT),
  dazu ältere Workouts als FIT-Dateien importieren.
- Android-App als Ersatz für die Ansicht der Suunto-App: Übersicht aller
  Workouts mit Kalender und Filter, Detailansicht mit Karte, Höhenprofil,
  wählbaren Messgrößen und allen Statistiken; Abruf läuft im Hintergrund weiter.
- Zielgruppe und Anspruch: Leute mit GPS-Wissen. Tracks punktgenau sehen,
  auswerten, teilen und später planen – solche Funktionen sind in
  Verbraucher-Apps rudimentär oder versteckt, hier sind sie der Kern.
  Bedienung modern und intuitiv; Vorbilder für Gewohntes: Suunto-App (und ihr
  Handbuch), Garmin, Fitbit.
- Karte: Online-Kacheln (OpenStreetMap) mit Zwischenspeicher. In jeder
  Kartenansicht ein Ebenen-Symbol: Grundkarte wählen, Überlagerungen ein- und
  ausschalten, Detailgrad per Schieberegler wie bei OsmAnd (Nutzer,
  2026-12-23 abends).
- Export und GPS-Werkzeuge (Nutzer, 2026-12-23 nachts): viele Formate (GPX, KML,
  KMZ, GeoJSON, TCX, CSV, JSON, FIT) mit Ausschnitt, Privatzone, Vereinfachen
  und Markern; mehrere Tagesetappen als eine Tour in einer Datei, mit Markern
  je Tag. Jede Etappe trägt die Ortsnamen von Start und Ziel und kann einen
  eigenen Namen bekommen.
- Netz: Die App darf nur für Kartenkacheln und für die Ortsnamen von Start und
  Ziel ins Netz (Rückwärtssuche bei Nominatim/OpenStreetMap, abschaltbar).
- Weiterhin nicht: Suunto-Cloud, Heatmaps, Firmware-Updates, Schreiben auf die
  Uhr. Einzige denkbare Ausnahme beim Schreiben: eine Abhol-Bestätigung, falls
  sie nötig wäre (nach heutigem Wissen nicht, docs/protocol-notes.md 5.5).
- Routenplanung ist gewünscht, aber laut Nutzer (2026-12-23) erst einmal nicht
  wichtig; nicht begonnen und nicht spezifiziert.
Was die Suunto-App sonst kann: docs/feature-inventory.md.

## Stand (2026-12-23)
- Alle Plan-Schritte 1–8 sind erledigt und an der Testuhr bestätigt:
  `suunto scan`, `raw-log`, `list`, `pull`, `sync` (brauchen die Uhr) sowie
  `info` und `export` (lesen nur captures/). `suunto sync` holt, was hier noch
  fehlt, und schreibt GPX und FIT nach exports/.
- Zwei Workouts liegen roh in captures/ (je Data, Summary, Descriptors); ihre
  Kennzahlen stimmen mit der Suunto-App überein.
- FIT ist mit dem Decoder des Garmin-FIT-SDK geprüft. Weder GPX noch FIT wurde
  bisher in einem Karten- oder Trainingsprogramm geöffnet.
- Phase 2 (Android) ist begonnen, siehe unten.

## Stand Phase 2 (Android, 2026-12-23)
- Projekt unter android/: Modul `core` (reines Kotlin: Framing, Whiteboard-
  Client, Heatshrink, SBEM, Workout, GPX, FIT, Abruf-Ablauf, FIT-Leser und das
  Anzeige-Modell `Session`) und Modul `app` (Bluetooth, Speichern, Oberfläche
  in Jetpack Compose).
- App-Version 0.2 (Abend des 2026-12-23): Übersicht mit Filter und Kalender,
  Detailansicht (Karte mit Spur, Diagramme je Messgröße mit gemeinsamem
  Cursor, alle Statistiken, GPS-Qualität, Rohwerte), FIT-/ZIP-Import über
  Dateiauswahl und "Öffnen mit"/"Teilen", Abruf als Vordergrunddienst.
  Dazu der Export-Dialog (acht Formate, Ausschnitt, Privatzone, Vereinfachen,
  Marker; Teilen oder Speichern), Tour-Export über Mehrfachauswahl in der
  Übersicht, Kilometermarken auf der Karte, Koordinaten kopieren (Dezimalgrad,
  Grad-Minuten, Grad-Minuten-Sekunden, UTM) und Namen je Etappe: Ortsnamen von
  Start und Ziel (Nominatim) und ein eigener Name, beides von Hand änderbar.
  Die Oberfläche ist im Emulator geprüft (AVD `uhrtest`, ohne Uhr). Seit dem
  Abend des 2026-12-23 läuft 0.2 auch auf dem Testhandy: Abruf an der Uhr und
  die festen Exporte stimmen (bytegleich mit dem Mac). Was geprüft ist und was
  nicht: docs/protocol-notes.md, Abschnitt 10, die letzten Teile.
- Prüfabruf (Einstellungen > Uhr): liest alle Workouts noch einmal von der Uhr
  und vergleicht sie Byte für Byte mit den gespeicherten Rohdaten; gespeichert
  wird nichts. Damit lässt sich der Abruf im Hintergrund testen, ohne dass ein
  neues Workout auf der Uhr liegt. Am Handy einmal gelaufen (App im
  Hintergrund, Bildschirm gesperrt, am Kabel): 2 Workouts, 451 kB in 107 s,
  beide bytegleich.
- Zweisprachig (Deutsch, Englisch; Nutzer, 2026-12-23): Die App folgt der
  Sprache des Geräts, sonst Englisch; je App umstellbar in den
  Android-Einstellungen (res/xml/locales_config.xml). Jeder Text steht im
  Quelltext als `tr("deutsch", "english")` (core/Texts.kt), auch die Texte, die
  der Kern in Exportdateien schreibt (Marker, Tagesnamen, Datum). Neue Texte
  immer als solches Paar; Aufzählungen bekommen beide Namen als Felder, weil
  ein `tr` in einem statischen Wert beim Sprachwechsel stehen bliebe. Nur im
  Emulator geprüft; der Stand ist auf dem Testhandy installiert, dort aber
  noch nicht durchgesehen. Nach dem Wechsel der applicationId war die App
  dort frisch und leer; der erste Abruf mit der neuen Kennung (Version 0.3,
  21:53) lief ohne neue Kopplung durch: Die Kopplung mit der Uhr gehört zum
  Handy, nicht zur App. Rohdaten, GPX und FIT wieder bytegleich mit dem Mac.
- App-Name: PolkuSync (vom Nutzer am 2026-12-23 gewählt; "polku" ist finnisch
  für Pfad; davor hieß die App "Uhr-Export"). Der Name steht nur in
  res/values/strings.xml (`app_name`), im Code `App.name`; dazu passen
  `Publisher.FOLDER` (Ordner `Download/PolkuSync`), das Log-Tag `PolkuSync` und
  die Kennung `polkusync-session` im JSON-Export. Seit dem Abend des
  2026-12-23 heißen auch die applicationId (`local.polkusync.export`) und die
  Kotlin-Pakete (`polkusync.app`, `polkusync.core`) so; die Testdaten der alten
  Kennung `local.suunto.export` hat der Nutzer dafür aufgegeben. Geblieben
  sind der Name des Python-Werkzeugs (`suunto`) und die Kennung
  `creator="suunto (BLE, ohne Cloud)"` im festen GPX-Export, weil der
  bytegleich mit Python und exports/ bleiben muss (Änderung zuerst dort).
- App-Symbol: gelb (ähnlich RAL 1028, vom Nutzer so gewünscht), weißer Pfad
  über Hügeln zur Sonne. Erzeugt von android/tools/make_icon.py; dort ändern,
  nicht die XML-Dateien von Hand.
- Die Export-Werkzeuge und die Namen gibt es nur in Kotlin (core/Export.kt,
  Coordinates.kt, Names.kt; app/Names.kt). Der feste Export nach dem Abruf
  (GPX und FIT nach exports/ bzw. Download/PolkuSync) bleibt unverändert und
  bytegleich mit Python.
- Die Zahlen der Uhr gelten vor eigenen Rechnungen: Puls, Tempo usw. kommen
  aus dem Fenster "Move" in /Summary (mit der Suunto-App abgeglichen). Die
  Höhenreihe wird um die FusedAlti-Korrektur der Uhr bereinigt (Annahme,
  Abschnitt 8 der Notizen); das gilt auch für GPX und FIT.
- `core` ist gegen den Python-Code geprüft (`./gradlew :core:test`): GPX und
  FIT bytegleich mit exports/, dekodierte Datensätze gleich, und beim
  Abspielen der Mac-Mitschnitte (captures/pull-*.jsonl) sendet der Kotlin-
  Client dieselben Bytes wie der Python-Client.
- `app` ist auf einem Pixel 10 Pro (Android 17) an der Uhr getestet: Suche,
  Kopplung per Code, Abruf beider Workouts (109 s) und die Kopie nach
  den Download-Ordner. Rohdaten, GPX und FIT vom Handy sind bytegleich mit
  denen vom Mac. Befunde: docs/protocol-notes.md, Abschnitt 10.
- Seitdem ist die Uhr mit dem Handy gekoppelt, nicht mehr mit dem Mac.
- Version 0.3 (2026-12-23 nachts, GitHub-Release `v0.3`).
  Neu sind die Kartenebenen (ui/MapLayers.kt, Settings.kt `MapLook`): drei
  Grundkarten oder keine, Routen-Überlagerungen für Wandern, Rad und MTB,
  Detailgrad -2 bis +1 (verschiebt die Kachelstufe; +1 gilt nur für die
  Grundkarte und lädt dort etwa viermal so viele Kacheln) und Schalter für
  Spur, Start/Ziel, Kilometermarken, GPS-Punkte und Maßstab. Gilt für alle
  Kartenansichten und bleibt gespeichert. Selbst geprüft nur im Emulator; die
  Debug-Fassung 0.3 ist auf dem Testhandy, und dort funktionieren
  Kartenebenen und Detailgrad laut Nutzer (2026-12-23 nachts, ohne
  Einzelheiten).
- Offen an der App: ein langer Abruf im Akkubetrieb (bisher nur am Kabel und
  mit zwei Workouts); die übrige Oberfläche am Handy durchsehen (Export,
  Tour, Import, englische Texte); die Release-Fassung 0.3 ist nur auf
  Signatur und Kennung geprüft, nie gestartet, und das Update von 0.2 auf 0.3
  ist ungetestet; noch keine echte FIT-Datei aus der Suunto-App importiert;
  keine exportierte Datei in einem fremden Programm geöffnet; Routenplanung
  fehlt.
- Python bleibt die Referenz: Änderungen am Format zuerst dort, dann
  `uv run --with garmin-fit-sdk python android/core/src/test/make_golden.py`
  und die Kotlin-Tests.
- Bauen: JDK aus Homebrew (`export JAVA_HOME=/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home`),
  Android-SDK unter ~/Library/Android/sdk (Plattform `android-37.2`, die
  Compose-Bibliotheken verlangen sie), dann in android/:
  `./gradlew :core:test :app:assembleDebug` und
  `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
  Sind Handy und Emulator zugleich da: `adb -s <Gerät>`.
- Release-Fassung: `./gradlew :app:assembleRelease` (nicht verkleinert, damit
  sie dieselben Klassen hat wie die an der Uhr geprüfte Debug-Fassung).
  Signiert wird mit dem Schlüssel `~/.android/polkusync-release.jks`; Pfad,
  Alias und Kennwort stehen in `~/.android/polkusync-release.properties`
  (beides außerhalb des Repositorys, am 2026-12-23 erzeugt). Den Schlüssel nie
  neu erzeugen oder überschreiben: ohne ihn lassen sich installierte Fassungen
  nicht mehr aktualisieren. Veröffentlicht als GitHub-Releases `v0.2` und
  `v0.3`, je mit `PolkuSync-<Version>.apk`. Auf dem Testhandy und im Emulator
  läuft weiter die Debug-Fassung (für `run-as`); beide Fassungen haben
  dieselbe Kennung und verschiedene Signaturen, lassen sich also nicht
  übereinander installieren.
- Emulator zum Ansehen ohne Handy: `~/Library/Android/sdk/emulator/emulator
  -avd uhrtest`. Er hat kein echtes Bluetooth, erreicht die Uhr also nie;
  Testdaten kommen per `run-as local.polkusync.export` nach files/captures.
- Entscheidung des Nutzers (2026-12-23): Android-App direkt, kein HCI-Snoop-
  Mitschnitt der Suunto-App vorab.
- Protokoll und alle Befunde: docs/protocol-notes.md (Abschnitt 8 = an dieser
  Uhr geprüft). Bei Widerspruch gilt Abschnitt 8 der Notizen vor der Referenz.

## Ausgangslage
- Der Export in der Suunto-App ist für den Nutzer unbrauchbar; deshalb dieses Projekt.
- Openambit/libambit ist KEIN Ausgangspunkt: deckt nur Ambit 1/2/3 ab.
  Spartan/Suunto 9 sprechen ein anderes Protokoll (Issue openambit #232 offen,
  ohne Ergebnis).
- Referenzprojekt: https://github.com/jarnose/harbour-suuntosync (MIT, C++/QML,
  Sailfish OS). Laut README:
  - liest das Logbuch der Uhr über BLE, holt Einträge, dekodiert Route, HR,
    Höhe, Kadenz, Runden, Summary
  - Protokoll = "Whiteboard" über BLE (aus HCI-Snoop-Logs und Dekompilierung
    von libmds.so der Suunto-App rekonstruiert), Nutzdaten in SBEM-Containern
  - Decoder sind Qt-freies C++ (nur STL), bauen mit g++ auf dem Desktop
  - eigener FIT-Encoder vorhanden
  - SBEM-Chunk-IDs unterscheiden sich je Uhrenmodell (docs/sbem-chunk-map.md)
  - relevante Doku dort: docs/logbook-data-format.md, docs/sbem-chunk-map.md,
    docs/sml-schema-descriptors.md, docs/activity-types.md, docs/secrets-vault.md
  - Die 9 Baro wird dort unterstützt (docs/sbem-chunk-map.md); die README-Stelle
    "Suunto 9 Baro: not yet" ist veraltet. Chunk-IDs sind modellabhängig und
    kommen aus der Descriptor-Tabelle der Uhr.
  - Geklont nach ref/harbour-suuntosync (Commit 7c9507b, nicht versioniert).
- Verwandt: libdivecomputer PR #73 (Suunto Nautic/Ocean): HDLC-gerahmtes RPC
  über BLE, pfadadressierte GETs, /Logbook/Entries. Nützlich zum Abgleich.

## Geklärt (Details in docs/protocol-notes.md)
- UUIDs: Service 61353090-8231-49cc-b57a-886370740041, Write 17816557-…,
  Notify 34802252-…; an der Uhr bestätigt.
- Pairing auf macOS: Passkey. Die Uhr zeigt beim ersten Zugriff einen Code,
  macOS fragt per Dialog danach. Kein manuelles Koppeln in den Einstellungen.
- Die Uhr hält nur EINE Kopplung. Solange sie mit dem Handy gekoppelt ist,
  weist sie den Mac ab; vor der Arbeit am Mac an der Uhr/in der App entkoppeln.
- Kein Session-Key auf Anwendungsebene, nur ein fester Handshake-Frame.
  (Der "session key vault" der Referenz betrifft deren Cloud-Login.)
- Laut Referenz löscht die Uhr alte Workouts selbst, wenn Platz fehlt (hier
  nicht beobachtet).

## Noch offen
- MTU ist 23 (20 Byte je Paket, ca. 3,5 kB/s); ob mehr geht, ist ungetestet.
- Entries-Paging (mehr als 18 Einträge) ist an dieser Uhr ungetestet.
- Ob die Uhr danach wieder problemlos mit der Suunto-App koppelt. (Mit dem
  Handy über die eigene App ging es nach dem Mac ohne Probleme; ob der Mac
  danach wieder koppelt, ist ungetestet.)
- USB als Alternative: nicht untersucht (SuuntoLink macht laut Nutzer nur
  Firmware-Updates).

## Plan Phase 1 (Mac)
Alle Schritte erledigt (2026-12-23). Aufruf: `uv run suunto <befehl>`.
1. Referenzrepo nach ref/harbour-suuntosync klonen, Protokoll-Doku lesen,
   Erkenntnisse in docs/protocol-notes.md zusammenfassen (UUIDs, Framing,
   Handshake, Logbuch-Pfade).
2. Python-Projekt (uv oder venv, Python >= 3.11) mit `bleak`:
   - `suunto scan`     -> Uhr finden, Services/Characteristics dumpen
   - `suunto raw-log`  -> alle Notifications/Writes mitschreiben (captures/)
3. Whiteboard-Framing + Request/Response in Python (src/suunto/whiteboard.py).
4. `suunto list`  -> Logbuch-Einträge der Uhr auflisten.
5. `suunto pull`  -> rohe SBEM-Blobs unverändert nach captures/ sichern.
   Das ist der Machbarkeitsbeweis; erst danach dekodieren.
6. SBEM-Decoder, Chunk-Tabelle für die 9 Baro, Prüfung gegen einen bekannten
   Track.
7. Export: GPX direkt, FIT (eigener Encoder oder Port aus dem Referenzprojekt).
8. Inkrementeller Sync in einen Zielordner (bereits geholte Einträge merken).

## Regeln
- Keine Cloud-Aufrufe, keine Suunto-Zugangsdaten im Projekt. Einzige
  Netzzugriffe der App: Kartenkacheln und die Ortsnamen von Start und Ziel
  (beides vom Nutzer am 2026-12-23 so entschieden).
- Kartenserver (Bedingungen am 2026-12-23 gelesen, vor jeder Änderung neu
  lesen): tile.openstreetmap.org
  (https://operations.osmfoundation.org/policies/tiles/: eigener User-Agent,
  kein Referer, Kacheln mindestens 7 Tage halten, nur der sichtbare
  Ausschnitt, kein Vorabladen und kein Offline-Paket, Vermerk sichtbar auf
  der Karte); tile.opentopomap.org (CC-BY-SA, kein Massen-Download);
  tile-cyclosm.openstreetmap.fr (laut CyclOSM dieselbe Regel wie OSM);
  tile.waymarkedtrails.org (Hilfeseite der Karte, "Nutzungsbedingungen":
  mäßige Zugriffsraten, so oft wie möglich zwischenspeichern, kein
  Massen-Download, CC BY-SA 3.0 DE). **[ANNAHME]** Die Bedingungen von
  Waymarked Trails nennen nur das Einbinden in Webseiten und einen korrekten
  Referer; eine App hat keinen, sie weist sich über den User-Agent aus. Die
  Routen-Ebenen sind deshalb von sich aus ausgeschaltet. Die App lädt je
  Server nur, was zu sehen ist, höchstens zwei Abrufe zugleich, und hält
  Kacheln 30 Tage. Daran nichts lockern.
- Ortsnamen: Der öffentliche Nominatim-Server hat Nutzungsregeln
  (https://operations.osmfoundation.org/policies/nominatim/): höchstens eine
  Abfrage je Sekunde über alle Nutzer, App per User-Agent kenntlich, Ergebnisse
  speichern, keine Massen- oder Rasterabfragen, kein Autocomplete, Dienst ohne
  neue App-Version wechselbar, keine persönlichen Daten. Die App fragt deshalb
  höchstens alle 2,5 s, jede Stelle nur einmal, und der Server steht in den
  Einstellungen. Daran nichts lockern, ohne die Regeln neu zu lesen.
- Rohdaten (captures/) nie überschreiben; sie sind die Testbasis.
- captures/ und exports/ enthalten Seriennummer bzw. GPS-Tracks: nicht
  veröffentlichen.
- Das Repository ist öffentlich (https://github.com/tix0815/polkusync,
  MIT-Lizenz, seit 2026-12-23). Deshalb
  nichts Persönliches in Code, Tests, Doku oder Commit-Texten: keine Namen,
  keine Orte, Zeiten, Kennungen oder Messwerte der eigenen Workouts, keine
  Geräte-Kennungen. Beispiele nur mit erfundenen Orten und Tagen. captures/,
  exports/ und android/core/src/test/resources/golden.properties (daraus
  erzeugte Vergleichswerte) bleiben lokal und stehen in .gitignore; die Tests,
  die sie brauchen, werden ohne sie übersprungen.
- Fremder Code und fremde Tabellen: Herkunft und Lizenz stehen in
  THIRD-PARTY-NOTICES.md; bei jeder Übernahme dort nachtragen.
- Nur lesend auf die Uhr zugreifen, bis das Protokoll verstanden ist. Keine
  Writes auf unbekannte Pfade (Firmware/Settings-Risiko). Konkret: nur
  Handshake, GET (Lese-Verb), Fetch, Stream-Start/-Stop und Handle-Freigabe
  auf /Logbook/...; kein PUT (Frame-Typ 0x0E).
- Annahmen in docs/protocol-notes.md klar als Annahme markieren.
- MIT-Lizenz des Referenzprojekts beachten, wenn Code übernommen wird.

## Hardware
- Uhr: Suunto 9 Baro
- Entwicklungsrechner: MacBook Pro M3 (arm64, macOS)
- Später: Android-Handy (auch für HCI-Snoop-Logs der Original-App als Referenz)
