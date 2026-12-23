# Protokoll-Notizen: Suunto 9 Baro über BLE ("Whiteboard"/MDS)

Quelle: `ref/harbour-suuntosync` (MIT), Commit `7c9507b` vom 2026-12-04.
Gelesen am 2026-12-22. Die Abschnitte 1–7 stammen aus dessen Code und Doku.
Was an der Testuhr geprüft ist, steht in Abschnitt 8 (Stand 2026-12-23:
Verbindung, Handshake, Entries, Descriptors, Summary und Data funktionieren).

Kennzeichnung:
- **[Ref-belegt]** im Referenzprojekt gegen HCI-Mitschnitte/echte Hardware geprüft
- **[Ref-9Baro]** dort ausdrücklich an einer Suunto 9 Baro geprüft
- **[ANNAHME]** von mir abgeleitet oder im Referenzprojekt selbst unbestätigt
- **[selbst geprüft]** von mir lokal nachgerechnet

## 1. Wichtigstes Ergebnis

Der Widerspruch aus `CLAUDE.md` ist aufgelöst: **Workout-Download von der
9 Baro funktioniert im Referenzprojekt** (README-Stelle "not yet" ist veraltet).
`docs/sbem-chunk-map.md` (2026-09-25): Whiteboard-Link, `/Logbook/Entries`,
Bulk-Transfer, Heatshrink und SBEM-Container liefen an einer 9 Baro
unverändert; nur die Chunk-IDs sind modellabhängig und werden aus der
Descriptor-Tabelle der Uhr selbst gelesen. Ein echter 9-Baro-Workout ergab
einen GPS-Track mit 553 Punkten. **[Ref-9Baro]**

Es gibt **keinen Session-Key auf Anwendungsebene**. Der "session key vault"
(`docs/secrets-vault.md`) betrifft nur das Suunto-Cloud-Login der Sailfish-App
und ist für uns irrelevant. Nötig ist nur BLE-Bonding plus ein fester
Handshake-Frame (Abschnitt 4). **[Ref-belegt]**

## 2. GATT

| Rolle | UUID |
|---|---|
| Service | `61353090-8231-49cc-b57a-886370740041` |
| Write (Write Without Response) | `17816557-5652-417f-909f-3aee61e5fa85` |
| Notify | `34802252-7185-4d5d-b431-630e7050e8f0` |

- UUIDs am Race per HCI-Snoop bestätigt, unabhängig durch `wylandplex/zappctl`.
  **[Ref-belegt]** Dass die 9 Baro dieselben UUIDs hat, folgt daraus, dass
  derselbe Client-Code an ihr läuft; die ATT-Handles sind andere (Baro: Write
  `0x000e`, Notify `0x0010`; Race `0x0012`/`0x0015`). **[Ref-9Baro]**
- Werbename der 9 Baro im Log des Referenzprojekts: `Suunto 9 <Seriennummer>`.
  **[Ref-9Baro]**
- Schreib-Stückelung: Referenz schreibt in 20-Byte-Stücken (BlueZ-bedingt).
  Fragmentgrenzen sind beliebig, die Uhr setzt am Frame-Delimiter zusammen.
  **[ANNAHME]** Auf macOS reicht `max_write_without_response_size` von bleak.

### Pairing/Bonding
- Die Referenz-App koppelt nicht selbst, sondern setzt ein OS-Bonding voraus.
  Ob die Uhr einen Passkey zeigt, steht dort nirgends. An der Testuhr geklärt:
  ja, Passkey-Kopplung, siehe Abschnitt 8.
- **Eine Uhr hält nur EIN Bonding**: Koppeln mit einem anderen Gerät löscht das
  vorherige (`docs/notifications.md` Z. 1227). **[Ref-9Baro]**
  Folge: Für den Mac muss die Uhr vom Handy/der Suunto-App entkoppelt werden,
  danach muss sie dort neu gekoppelt werden.
- Symptom eines verlorenen Bondings: Verbindung flattert, Verschlüsselung
  schlägt fehl, OS zeigt weiter "gekoppelt" (`src/ble/linkhealth.h`).

## 3. Framing

```
0x7E [ 0xA5 TYPE LEN_LO LEN_HI REQID_LO REQID_HI BODY(LEN) CRC32_LE(4) ] 0x7E
```

- Zwischen den Delimitern Byte-Stuffing: `7E -> 7D 5E`, `7D -> 7D 5D`.
- `LEN` = nur BODY. `CRC32` = zlib/IEEE über `A5 .. Ende BODY`, little-endian.
- Ein Frame kann über mehrere Notifications/Writes verteilt sein: erst
  zusammensetzen, dann unescapen, dann CRC prüfen. Frames mit falscher CRC
  verwerfen.
- `REQID` (u16 LE) wird in der Antwort gespiegelt. Eigene IDs ab 1 zählen;
  `REQID 0` ist unaufgeforderter Verkehr der Uhr (Handshake-Antwort,
  Bulk-Chunks, eigene Fragen der Uhr beim Verbindungsaufbau, die die Referenz
  ignoriert).
- **Strikt seriell**: ein Request, auf genau eine Antwort warten, dann der
  nächste. Timeout in der Referenz 10 s.

Alles **[Ref-belegt]**. **[selbst geprüft]**: Handshake-CRC und der GET-Frame
für `/Logbook/Entries` (ReqID `0x04AF`) mit `zlib.crc32` byte-genau
nachgerechnet:
`7ea50a1400af04018000102f4c6f67626f6f6b2f456e7472696573eecbb1ed7e`

### Frame-Typen

| TYPE | Richtung | Bedeutung |
|---|---|---|
| `0x12` / `0x13` | → / ← | Session-Handshake / Antwort (ReqID 0) |
| `0x0A` / `0x02` | → / ← | GET (Pfad registrieren) / Ack mit Handle |
| `0x0D` / `0x05` | → / ← | Fetch über Handle (optional mit Parametern) / Daten |
| `0x10` / `0x08` | → / ← | Bulk-Stream starten / Ack |
| `0x01` | ← | Bulk-Chunk (ReqID 0) |
| `0x11` / `0x09` | → / ← | Bulk-Stream stoppen / Ack |
| `0x0B` / `0x03` | → / ← | Handle freigeben / Ack |
| `0x0E` | → | **PUT (schreibt auf die Uhr) – benutzen wir nicht** |

### Bodies

- GET: `01 80 00 <pathlen:u8> <path ASCII>`
  (`01` = Lese-Verb; `03 80 01` wäre Schreib-Registrierung – nicht verwenden.)
- Ack (`0x02`): `<handle:6> <status:u16 LE>`, z. B. `f0 24 00 01 80 00 c8 00`.
  Handle = `<f0|00|01> <resource-id:2> 01 80 00`. Status 200 = ok.
  Der Handle gehört zur Ressource, nicht zum Request; die Werte sind pro
  Uhr/Firmware verschieden, also **immer aus dem Ack nehmen, nie fest kodieren**.
- Fetch (`0x0D`): `<handle:6> <nparams:u8> { <typecode:u16 LE> <bytes> }*`
  Typcodes: `0x0006` int32 (Byte-Offset), `0x0007` int32 (Index/ID-Cursor),
  `0x0008` int64, `0x000C` NUL-terminierter String, `0x0003` 1-Byte-Enum.
- Antwort (`0x05`): `<handle:6> <status:u16 LE> ...`; Status 100 = weitere
  Seite folgt, 200 = fertig. Fehler: 400 falscher Parametertyp, 404 nicht
  vorhanden.
- Stream-Start/-Stop (`0x10`/`0x11`): `<handle:6> 00`
- Release (`0x0B`): `<handle:6>`

## 4. Verbindungsaufbau

1. Verbinden, Notify abonnieren.
2. Handshake **wörtlich** senden (Mitschnitt der Original-App am Race, Inhalt
   nicht verstanden, vermutlich feste Versions-/Capability-Ansage):
   `7ea5122000000009092016455641100441101000000004010200000000000300000000000000004204a8677e`
3. Auf `TYPE=0x13, ReqID 0` warten. Ohne Handshake beantwortet die Uhr kein GET.

**[Ref-belegt]** am Race. Dass derselbe wörtliche Handshake an der 9 Baro
funktioniert, folgt nur indirekt daraus, dass die Referenz sie synchronisiert.
**[ANNAHME]**

## 5. Logbuch lesen

IDs der Einträge sind der **Unix-Startzeitpunkt in Sekunden**.

### 5.1 `/Logbook/Entries`
1. `GET /Logbook/Entries` → Ack.
2. Fetch `0x0D` mit Body `f0 <ack[1]> <ack[2]> 01 80 00 00` (0 Parameter).
3. Antwort `0x05`: 8 Byte Präfix (Handle + Status), 2 Byte Struktur-Header,
   16 Byte Array-Meta (Anzahl = u16 LE bei Body-Offset 14), ab Offset 26
   Datensätze zu je 24 Byte: `id:u32 LE`, `modificationTimestamp:u32 LE`,
   16 Byte ungedeutet. Aufsteigend sortiert, max. 18 pro Seite.
4. Status 100 → nächste Seite: Fetch mit einem Parameter
   `01 07 00 <letzte id:u32 LE>` (Typcode `0x0007`). Bis Status ≠ 100.

**[Ref-belegt]**, Paging nur am Race/Suunto 5 gesehen. Die festen Offsets sind
laut Referenz nur für eine Struktur-Ausrichtung beobachtet.

Hinweis: Die 9 Baro **löscht alte Workouts selbst**, wenn Platz fehlt; was
nicht geholt wurde, ist weg. **[Ref-9Baro]** `/Logbook/UnsynchronisedLogs`
liefert nichts Brauchbares.

### 5.2 `/Logbook/byId/<id>/Descriptors` und `/Summary` (seitenweise)
1. `GET <pfad>` → Ack.
2. Fetch `0x0D`: `<handle:6> 01 06 00 <offset:u32 LE>`, beginnend bei 0.
3. Antwort: 19 Byte Header (Status bei Offset 6, Nutzlänge u16 bei Offset 11),
   danach bis zu 451 Byte Nutzdaten. Offset um die Nutzlänge erhöhen, bis
   Status ≠ 100. Eine 10-Byte-Antwort ist "nur Status".
4. Nutzdaten aneinandergehängt = `SBEM0103`-Strom (unkomprimiert).

`/Descriptors` der 9 Baro war 25884 Byte, 265 Deskriptoren. **[Ref-9Baro]**
Die Tabelle ist pro Uhr gleich; einmal holen und cachen.
**Achtung Datenschutz:** sie enthält die Seriennummer der Uhr.

### 5.3 `/Logbook/byId/<id>/Data` (Bulk-Stream)
1. `GET <pfad>` → Ack.
2. `0x10` Stream-Start → Ack `0x08`.
3. Flut von `0x01`-Frames (ReqID 0). Body: Byte 10–13 laufender Offset (u32 LE),
   Byte 14–15 Chunk-Länge (u16 LE, typ. 278), Nutzdaten ab Byte 22.
   Die ersten 10 Byte enthalten den modellabhängigen Handle – nur nach Offsets
   parsen.
4. Ende = 2 s Stille (Wert aus libdivecomputer, nicht nachgemessen).
   **[ANNAHME]** Besser zusätzlich die Offsets auf Lückenlosigkeit prüfen.
5. **Pflicht:** `0x11` Stream-Stop senden, sonst liefert jeder weitere
   `/Data`-Abruf der Verbindung nichts.
6. Nutzdaten aneinandergehängt = Heatshrink-komprimiert.

Das Vorgehen überspringt einen "Handle-Walk" der Original-App; laut Referenz
ist der nicht nötig. **[Ref-belegt]**, an der 9 Baro funktionierend.

### 5.4 Handles freigeben
Jedes GET hält einen Handle; nach ca. 30 offenen verweigert die Uhr (404,
"15 Workouts, dann Schluss"). Regel der Original-App: nach jedem weiteren
`/Data`- oder `/Summary`-GET den Handle des **vorherigen** GET mit `0x0B`
freigeben (nicht, wenn er gleich dem neuen ist). **[Ref-belegt]** an Race.

### 5.5 "Synchronisiert"-Markierung und Speicher der Uhr
- Die Original-App markiert geholte Workouts über
  `/Logbook/byId/<id>/Flags` als synchronisiert (in einem Mitschnitt der
  Referenz gesehen, `docs/watch-push-resources.md`). Das ist ein Write; die
  Referenz benutzt ihn nicht, wir auch nicht. **[Ref-belegt]**
- Laut Handbuch bleibt ein Eintrag im Logbuch der Uhr grau, bis er
  synchronisiert ist. Ohne die Markierung bleiben unsere Abrufe für die Uhr
  also "nicht synchronisiert". **[ANNAHME]** rein kosmetisch.
- Die Uhr räumt ihr Logbuch selbst auf: An der 9 Baro der Referenz waren drei
  ältere Workouts verschwunden, nachdem neue aufgezeichnet wurden, obwohl die
  Referenz nie etwas bestätigt hat. **[Ref-9Baro]** Der Speicher läuft demnach
  nicht voll; das Risiko ist umgekehrt, dass ein Workout weg ist, bevor es
  geholt wurde. Wie viele Workouts passen und ob die Uhr synchronisierte
  zuerst löscht, ist unbekannt.

## 6. Nutzdatenformat

Pipeline für `/Data`:
`Bulk-Chunks → Heatshrink → SBEM0103`

- **Heatshrink**: Parameter wie libdivecomputer
  `heatshrink_decoder_alloc(256, 7, 5)` → window_sz2 = 7, lookahead_sz2 = 5.
  Ausgabe beginnt mit ASCII `SBEM0103`. In Python: Paket `heatshrink2`
  oder eigener kleiner Decoder. **[Ref-belegt]**
- **SBEM-Container**: nach der 8-Byte-Magic eine flache TLV-Folge
  `[id:u8][len:u8][value]`; `len == 0xFF` → echte Länge folgt als u32 LE.
- **Descriptor-Tabelle** (`/Descriptors`): Chunks mit id 0, Wert =
  `[descriptor-id:u16 LE][Text, NUL-terminiert]`. Der Text enthält u. a.
  `<GRP>` (Kinderliste), `<FRM>` (Format: `uint8`, `int16`, `dint8`, `local64`,
  `enum:...`, `nillable=N`), `<MOD>` (Skalierung, z. B. `x/5-1000`),
  `<DELTAREF>`. **Descriptor-ID = Chunk-ID in `/Data`.** Ein Gruppen-Chunk ist
  die Verkettung der Kinderwerte ohne Zwischenheader.
- **Zeit**: Chunk-ID des Deskriptors `TimeISO8601` (`local64,baseonly`) setzt
  die Zeitbasis; jede Sample-Gruppe beginnt mit einem `dint16`-Delta dazu.
  `local64`: untere 56 Bit = ms seit Epoche in Ortszeit, obere 8 Bit = UTC-
  Offset in Viertelstunden (signed). `UTC = low56 − offset·15 min`.
- **Skalierung**: Lat/Lon int32 = Grad·1e7; Höhe uint16 `x/5−1000` m;
  HR/Kadenz uint8 = bpm/rpm; Speed `x/50` m/s. `precision` ist nur
  Ausgabeformat, kein Faktor.

### Chunk-IDs der 9 Baro **[Ref-9Baro]** (trotzdem aus eigener Tabelle lesen!)

| Gruppe | 9 Baro | Race |
|---|---|---|
| GPS (UTC, Lat, Lon, GPSAltitude), 20 Byte | `0x0d` | `0x0c` |
| GPS ohne Höhe | `0x13` | – |
| Herzfrequenz, 3 Byte | `0x15` | `0x12` |
| absolute Samples (u. a. Altitude @18) | `0x18` | `0x15` |
| Delta-Samples (u. a. Cadence @10) | `0x19` | `0x16` |
| Header (`/Summary`) | `0x1e` | `0x1b` |

Feld-Offsets in der GPS-Gruppe: UTC 2, Lat 10, Lon 14, GPSAltitude 18.
Gruppengrößen als Untergrenze behandeln, nie auf Gleichheit prüfen.
Die Firmware der Testuhr kann andere IDs haben – die Tabelle der Uhr gilt.

## 7. Konsequenzen für den Plan

- Schritt 2–5 können sich eng an `mdswirecodec.cpp` und
  `mdswhiteboardclient.cpp` halten; der Codec ist klein (CRC, SLIP, 6 Encoder).
- `suunto pull` sollte pro Eintrag **drei Rohdateien** sichern: `/Data`
  (komprimiert, wie empfangen), `/Summary`, und einmal pro Uhr `/Descriptors`.
  Ohne Descriptors sind die Daten nicht dekodierbar.
- Für GPX/FIT genügt ein generischer, tabellengetriebener SBEM-Decoder.
  Vorlagen: `sbemtable.cpp`, `sbemlayout.cpp`, `logbookdecoder.cpp`,
  `fit/fitencoder.cpp`.
- "Nur lesend" heißt hier: GATT-Writes sind unvermeidlich (Requests), aber wir
  senden ausschließlich `0x12`, `0x0A` (Verb `01`), `0x0D`, `0x10`, `0x11`,
  `0x0B` auf `/Logbook/...`. Kein `0x0E`, keine Schreib-Registrierung.

## 8. Befunde an der Testuhr

2026-12-23, Mac (bleak 3.1, CoreBluetooth), `suunto scan`:

- Die Uhr wirbt mit der Whiteboard-Service-UUID
  `61353090-8231-49cc-b57a-886370740041` – **UUID an der 9 Baro bestätigt.**
- Herstellerdaten: Company-ID `0x009f`, Daten `02 04 14 01` (Bedeutung offen).
- Kein Name im Werbepaket; Erkennung also über die Service-UUID.
- Werbung ist als verbindbar markiert (`kCBAdvDataIsConnectable = 1`).
- CoreBluetooth vergibt je Mac eine eigene Kennung für die Uhr (keine
  MAC-Adresse); sie steht hier nicht.
- **Solange die Uhr mit dem Handy gekoppelt ist, nimmt sie keine Verbindung
  vom Mac an** (zweimal 30-s-Timeout, obwohl sichtbar und als verbindbar
  markiert). Nach dem Entkoppeln vom Handy klappt die Verbindung sofort.
- Nach dem Entkoppeln steht der Name im Werbepaket (`Suunto 9 <Seriennummer>`)
  und das letzte Byte der Herstellerdaten wechselt von `01` auf `00`.
  **[ANNAHME]** Das Byte zeigt an, ob eine Kopplung besteht.

### GATT-Tabelle (wie in der Referenz für die 9 Baro)

| | UUID | Handle |
|---|---|---|
| Service Whiteboard | `61353090-…` | `0x000c` |
| Write (write-without-response) | `17816557-…` | `0x000d` (Wert `0x000e`) |
| Notify | `34802252-…` | `0x000f` (Wert `0x0010`, CCCD `0x0011`) |
| Battery Service `0x180f` | Char `0x2a19` read/notify | `0x0012`/`0x0013` |

- MTU 23, also 20 Byte je Write und je Notification. Durchsatz beim
  Bulk-Stream rund 3,5 kB/s.

### Kopplung und Handshake

- **Kopplung mit Passkey:** Beim ersten Zugriff (`suunto raw-log`) zeigte die
  Uhr einen Code, macOS fragte in einem Dialog danach, der Nutzer gab ihn ein, die
  Uhr meldete "paired". In den macOS-Bluetooth-Einstellungen war vorher nichts
  zu tun.
- Im selben Lauf kam die Handshake-Antwort schon 0,2 s nach dem Verbinden, also
  bevor der Code eingegeben sein konnte. **[ANNAHME]** Die Whiteboard-
  Characteristics verlangen selbst keine Verschlüsselung; die Uhr fordert die
  Kopplung von sich aus an, und der Datenverkehr läuft schon vorher. Ob er
  ohne abgeschlossene Kopplung dauerhaft liefe, ist ungetestet.
- Der wörtliche Handshake aus der Referenz wird akzeptiert. Antwort der Uhr
  (TYPE `0x13`, ReqID 0, 32 Byte Body):
  `0909048212084210048270080000000401020000000000010000000000000000`
- Direkt danach fragt die Uhr selbst: TYPE `0x0a`, Body
  `00 80 3e 1a "/Media/Notification/Action"`. Ihre ReqID zählt über die
  Verbindungen hoch (2, 3, 4, 5). Ignorieren schadet nicht. Unsere eigenen
  ReqIDs starten deshalb bei `0x0100`.

### Logbuch (zwei Einträge geholt)

- `GET /Logbook/Entries` → Ack `f0 24 00 01 80 00 c8 00`. Antwort 74 Byte =
  26 + 2 × 24; die Offsets aus Abschnitt 5.1 stimmen.
- **Neu:** In den 16 "ungedeuteten" Bytes eines Eintrags steht bei Offset 8
  (u32 LE) die Größe = Länge von `/Data` (komprimiert) + Länge von `/Summary`.
  Zweimal bestätigt: 139555 + 709 = 140264 und 258473 + 709 = 259182.
  **[ANNAHME]**, dass das für alle Einträge gilt. `suunto pull`/`sync`
  speichern `/Data` nur, wenn die empfangene Länge dazu passt (Schutz gegen
  einen abgerissenen Stream, dessen Ende wir nur an 2 s Stille erkennen).
  Sollte die Annahme bei einem Eintrag nicht stimmen, meldet der Abruf ihn als
  unvollständig und holt die übrigen trotzdem.
- Wiederholbarkeit: Ein zweiter vollständiger Abruf beider Einträge (über
  `suunto sync` in einen leeren Ordner, 137 s) lieferte alle sechs Dateien
  byte-identisch zum ersten.
- Handles dieser Uhr: Descriptors `00 24 0e`, Summary `00 24 10`,
  Data `00 24 0d` (jeweils + `01 80 00`). Freigabe nach Abschnitt 5.4 wird
  mit Status 200 beantwortet.
- `/Descriptors`: 25884 Byte, 265 Definitionen, für beide Einträge
  byte-identisch. `/Summary`: 709 Byte (Chunks `0x20`, `0x20`, `0x1e`).
- `/Data`: Stream-Start-Ack TYPE `0x08`, Body `<handle> c8 00 00 00`; Chunks
  zu 278 Byte, lückenlose Offsets; Ende nach 2 s Stille; Stop-Ack TYPE `0x09`.
  Dauer 41 s für 140 kB, 71 s für 258 kB. Kein Frame mit CRC-Fehler.
- Heatshrink (window 7, lookahead 5) mit dem eigenen Python-Decoder:
  139555 → 269353 Byte und 258473 → 491537 Byte, beide beginnen mit
  `SBEM0103` und lassen sich als TLV bis zum letzten Byte lesen (49403 Chunks
  im größeren).
- Chunk-IDs in `/Data` wie in der Tabelle in Abschnitt 6: GPS `0x0d`
  (20 Byte), HR `0x15` (3), `0x18` (23), `0x19` (11); dazu `0x10`, `0x1a`,
  `0x1b`.

### Dekodierung (`suunto info`, `suunto export`), geprüft gegen die Suunto-App

Geprüft an zwei eigenen Workouts (eine Mountainbike-Tour, eine Wanderung;
die Messwerte selbst stehen hier nicht): Dauer, Distanz, Auf- und Abstieg,
höchster und tiefster Punkt, Energie, PTE, EPOC (die App zeigt den Rohwert
gerundet), Puls (Ø/min/max), Maximaltempo und Temperatur aus den Rohdaten
sind gleich der Anzeige der App. Die Tracks liegen dort, wo die App sie
zeigt; die Länge entlang der GPS-Punkte passt zur Distanz der Uhr (auf
0,1 % bei der Radtour, rund 2 % kürzer bei der Wanderung).

Was dabei über das Format klar wurde (gilt für Firmware 2.26.8, Gerät "Ibiza"):

- Zeitbasis: Descriptor 36 (`TimeISO8601`, `local64,baseonly`) in Chunk
  `0x01`; jede Gruppe beginnt mit Descriptor 37 (`dint16`, Delta in ms auf
  36). Die IDs 33/34 aus der Referenz gelten für die Race, nicht hier. Die
  Zeitbasis wird während langer Pausen wiederholt neu gesetzt.
- Jeder Sensor schreibt eigene Chunks mit eigenen Zeitstempeln. Innerhalb
  eines Chunk-Typs ist die Zeit monoton, über alle Typen springt sie um bis zu
  ~1,5 s zurück. Werte also über die Zeit zuordnen, nicht über die Reihenfolge.
- `Sample.UTC` im GPS-Chunk ist identisch mit der Timeline-Zeit.
- GPS kommt hier nur absolut (`0x0d`); die Delta-Gruppen `0x0e`/`0x14` kamen
  nicht vor. Abstand der Fixe, nachgezählt: Mountainbike 87 % genau 1 s, 8 %
  2 s, gegen Ende einzelne Abstände von 60 s; Wanderung 20 % 1 s, 33 % 2 s,
  27 % 3 s, 9 % 4 s, Rest länger (Median 2 s). Ob das am Empfang oder an einer
  Einstellung der Uhr liegt, ist offen.
- `Pause.State` 1 = pausiert, 0 = fortgesetzt; direkt vor dem Stopp kommt immer
  noch einmal 1. Summe der Pausen = `Header.PauseDuration`.
- `Header.Duration` enthält die Pausen. Die App zeigt Duration − PauseDuration
  (gleich `Windows.Window.Duration` des Fensters "Move").
- `Header.ActivityType`: 5 = Mountain biking, 96 = Hiking (Uhr-IDs, nicht die
  Cloud-IDs; Tabelle aus der Referenz in `src/suunto/activities.py`).
- `Header.Energy` in Joule (÷ 4184 = kcal).
- Alle `<MOD>`-Ausdrücke dieser Tabelle sind linear und werden generisch
  ausgewertet; Einheiten danach wie im Schema (HR/Kadenz in Hz, Temperatur in
  Kelvin, Breite/Länge in Radiant).
- Chunk-IDs ≥ 255 (0xFF-Escape) kommen nicht vor. Die Referenz liest sie an
  zwei Stellen verschieden breit (2 bzw. 4 Byte); unser Parser bricht dort ab.
- In Pausen schreibt die Uhr weiter Puls (`0x15`), aber keine anderen
  Messwerte und kein GPS: bei der Wanderung 4353 von 9483 Pulswerten. Die
  HR-Zonen im Header summieren sich auf die aktive Zeit (7416 s bei 7418 s
  Dauer).
- Puls, Tempo, Kadenz und Temperatur des ganzen Workouts stehen fertig
  gerechnet in `/Summary`, im Fenster "Move" (siehe "Fenster" unten). Geprüft
  an der Wanderung: Die Suunto-App zeigt für Ø, min und max genau die Werte
  dieses Fensters (abgelesen am 2026-12-23). Aus den Messreihen ohne Pausen
  gerechnet läge der Durchschnitt 1 bpm höher, mit Pausen 8 bpm niedriger;
  beides ist nicht der Wert der App. `info`, FIT und die Android-App nehmen deshalb die Werte der Uhr
  und rechnen nur, wenn das Fenster fehlt.
- Der erste GPS-Fix nach einer Pause kann einen Zeitstempel wenige ms vor dem
  Fortsetzen tragen. GPX-Segmente enden deshalb nur am Beginn einer Pause.
- Der Header selbst enthält keinen Durchschnitts-/Maximalpuls und kein
  Maximaltempo; sie stehen im Fenster "Move".

### Fenster in `/Summary` (`Windows.Window.*`)

Neben dem Header enthält `/Summary` Datensätze je "Fenster". `Window.Type`
laut Schema der Uhr: 0 Move, 1 Activity, 2 Lap, 3 Autolap, 4 PoolLength,
5 Interval, 6 IntervalSet, 7 Rest, 8 Downhill, 9 DownhillTotal, 10 Dive.
Beide Workouts haben genau ein Fenster vom Typ 0 über das ganze Workout mit
`HR.Avg/Min/Max` (Hz, ×60 = bpm), `Speed.Avg/Max` (m/s), `Cadence` (Hz),
`Temperature` (K), Höhe und Auf-/Abstieg.
**[ANNAHME]** Runden kämen als Fenster vom Typ 2, 3 oder 5; an dieser Uhr
kam noch keines vor, die Android-App liest sie ungeprüft so.

### Höhenkorrektur der Uhr (FusedAlti)

Etwa 15 Minuten nach dem Start schreibt die Uhr ein Ereignis
`Sample.Events.Array.Altitude.AltitudeOffset` (dazu `PressureOffset` und
`Source`): Wanderung −92 m nach 979 s, Mountainbike −22 m nach 901 s. Die
Höhenwerte davor sind unkorrigiert, die danach korrigiert; in der Rohreihe
steht an der Stelle ein Sprung.
**[ANNAHME]** Der Fehler bestand seit dem Start in gleicher Höhe; wir ziehen
den Versatz deshalb von allen Werten vor dem Ereignis ab
(`Workout.altitude()`, in GPX, FIT und der App). Dafür spricht: Das Maximum
der korrigierten Reihe ist gleich `Header.Altitude.Max` (geprüft an der
Radtour), und der daraus gerechnete Abstieg der Wanderung passt zur Uhr
(unkorrigiert wäre er rund 40 % größer). Die Rohreihe bleibt in `captures/` unverändert.

Der erste Barometerwert kommt einige Sekunden nach dem ersten GPS-Fix. Für
Fixe davor nimmt der Export den ersten Barometerwert danach (bis 10 s), erst
sonst die GPS-Höhe; vorher standen dort GPS- und Barometerhöhe gemischt.

### FIT-Export (`src/suunto/fit.py`)

- Aufbau und Feldnummern nach dem Encoder der Referenz (`src/fit/`), ergänzt
  um Timer-Events für Pausen, eine Runde über das ganze Workout und die
  Ortszeit. Nachrichten: file_id, event, record, lap, session, activity.
- Ein Record je Sekunde mit allem, was in dieser Sekunde gemessen wurde;
  Position nur bei echtem GPS-Fix. Die Referenz schreibt einen Record je Chunk
  und warnt vor dem Zusammenlegen, weil dabei bei ihr Werte verloren gingen.
  Hier nachgezählt: in beiden Workouts gibt es genau eine Sekunde mit zwei
  verschiedenen Werten desselben Feldes (Puls).
- Pulswerte aus Pausen bleiben als Records erhalten (nur Puls).
- Kennzahlen in session/lap (Puls Ø/min/max, Tempo, Kadenz, Temperatur) sind
  die Werte der Uhr aus dem Fenster "Move"; dazu `min_heart_rate` (Feld 64)
  und `total_training_effect` (Feld 24, ×10). Höhe mit der Korrektur oben.
- Sportart: Tabelle aus der Referenz (17 Uhr-IDs); alles andere wird
  "generic". Runden der Uhr werden noch nicht ausgewertet.
- Geprüft mit dem Decoder des Garmin-FIT-SDK (`garmin-fit-sdk`, nur zur
  Prüfung, keine Abhängigkeit): CRC in Ordnung, keine Fehler, Sportart, Dauer,
  Distanz, Höhenmeter, Puls und Maximaltempo wie in `suunto info`. In einem
  Trainings- oder Kartenprogramm wurde die Datei noch nicht geöffnet.

## 9. Offen

1. Fragt die Uhr bei jeder neuen Verbindung nach dem Code oder nur beim ersten
   Mal? (Bei den Läufen nach dem Koppeln kam keine Rückfrage.)
2. Lässt sich eine größere MTU aushandeln? 20 Byte je Paket funktionieren,
   sind aber langsam.
3. Entries-Paging (mehr als 18 Einträge) ist an dieser Uhr ungetestet.
4. Ob die Uhr nach dem Koppeln mit dem Mac wieder problemlos mit der
   Suunto-App koppelt, ist ungetestet.
5. USB: nicht untersucht. SuuntoLink (Mac, nur USB) macht laut Nutzer nur
   Firmware-Updates; ob über USB auch Logbuchdaten erreichbar sind, ist offen.
   Billiger erster Test, rein lesend: Uhr anstecken und nachsehen, als was sie
   sich anmeldet (`system_profiler SPUSBDataType`, `ioreg -p IOUSB -l`) –
   HID, serielle Schnittstelle (CDC) oder nur Laden. **[ANNAHME]** Falls
   seriell/HID, könnte dasselbe Whiteboard-Framing darüber laufen.
6. Erledigt (2026-12-23): Die Suunto-App zeigt für die Wanderung als Ø Puls
   den Wert der Uhr aus dem Fenster "Move" (Abschnitt 8).
7. "Synchronisiert"-Markierung (Abschnitt 5.5): Body und Verb des Writes auf
   `/Logbook/byId/<id>/Flags` sind unbekannt. Klären ließe sich das mit einem
   HCI-Snoop-Mitschnitt der Suunto-App vom Android-Handy, während sie ein
   neues Workout abholt. Gesendet wird so ein Write von uns erst, wenn der Nutzer
   es ausdrücklich will.

## 10. Android (Phase 2)

Stand 2026-12-23: Der Protokoll-Code ist nach Kotlin übertragen
(`android/core`) und gegen Python geprüft. Die App ist am Pixel 10 Pro an der
Uhr gelaufen (Ergebnisse unten). So ist der Bluetooth-Teil
(`android/app/.../WatchLink.kt`) gebaut; was davon nur Annahme ist, steht dabei:

- Die App sucht ohne Filter und nimmt das erste Gerät, das den
  Whiteboard-Service anzeigt oder "Suunto" im Namen trägt (wie `suunto scan`).
- Kopplung: Am Mac hat die Uhr die Kopplung nach dem Verbinden selbst
  angefordert; der Handshake wurde schon vorher beantwortet. Die App macht es
  deshalb so: verbinden, Notify abonnieren, Handshake, dann warten, bis Android
  "gekoppelt" meldet (Code-Dialog), erst danach Logbuch-Anfragen. (Nach dem
  ersten Lauf geändert, siehe unten: erst koppeln, dann abonnieren.) Fordert
  die Uhr binnen 8 s keine Kopplung an, startet die App sie selbst
  (`createBond`). **[ANNAHME]**, der Fall trat nicht auf.
- Verweigert die Uhr das Notify-Abo mit "Kopplung nötig", wartet die App die
  Kopplung ab und wiederholt das Abo einmal. **[ANNAHME]**, trat nicht auf.
- MTU: Die App handelt keine größere MTU aus und schreibt in 20-Byte-Stücken
  wie am Mac. Auch die Verbindungspriorität bleibt beim Standard; ob eine
  höhere den Abruf beschleunigt, ist offen.
- Solange die Uhr noch mit dem Mac gekoppelt ist, wird sie das Handy
  vermutlich abweisen (umgekehrt war es so). Vorher an der Uhr entkoppeln.
  **[ANNAHME]**; ob der Nutzer vor dem Lauf an der Uhr entkoppelt hat, ist nicht
  festgehalten.
- Der Abruf läuft seit Version 0.2 in einem Vordergrunddienst
  (`SyncService`, Typ `connectedDevice`, mit Wake-Lock und Benachrichtigung)
  und damit weiter, wenn die App verlassen wird. An der Uhr ist das noch
  nicht getestet, nur im Emulator ohne Uhr (Dienst startet, endet nach 25 s
  mit "Keine Uhr gefunden").

Gesendet wird dasselbe wie am Mac: Handshake, GET, Fetch, Stream-Start/-Stop,
Handle-Freigabe, dazu auf GATT-Ebene das Notify-Abo. Kein PUT.

### Erster Lauf am Pixel 10 Pro (2026-12-23, 16:47) – beobachtet

- Suche: Uhr nach 0,3 s gefunden.
- Verbindung nach 2,6 s; 0,3 s später meldet Android `BOND_NONE -> BOND_BONDING`:
  Die Uhr fordert die Kopplung selbst an, wie am Mac.
- Android fragt in zwei Schritten: erst Zustimmung zum Koppeln, dann den Code
  der Uhr. Verfahren laut Bluetooth-Protokoll des Handys: LE Legacy Pairing
  mit Passkey.
- Solange die Kopplung läuft, bestätigt Android den Schreibzugriff auf den
  Notify-Descriptor nicht (10 s ohne Rückmeldung). Anders als am Mac, wo der
  Handshake schon vor der Code-Eingabe beantwortet wurde. Die App koppelt
  deshalb jetzt zuerst und abonniert danach.
- Die Kopplung lief zu Ende (`BONDED`), obwohl die App ihre Verbindung
  inzwischen geschlossen hatte.

### Zweiter Lauf (16:49), schon gekoppelt – vollständiger Abruf

Mitschnitt: `captures/android-sync-20261223-164905.jsonl` (gleiches Format wie
am Mac; ein Kotlin-Test spielt ihn ab).

- Verbindung nach 1,7 s, keine Rückfrage mehr; Notify-Abo und Handshake sofort.
  Die Uhr stellt wieder ihre eigene Frage (`GET /Media/Notification/Action`).
- Gleiche Handles wie am Mac (Descriptors `00 24 0e`, Summary `00 24 10`,
  Data `00 24 0d`), alle Stream-Starts/-Stops mit Status 200.
- Beide Workouts in 109 s (am Mac 137 s). `/Data` läuft mit etwa 4,7 kB/s
  gegenüber 3,5 kB/s am Mac, bei MTU 23 und Standard-Verbindungspriorität.
- Alle sechs Rohdateien und die vier Exporte vom Handy sind bytegleich mit
  denen vom Mac, ebenso die Kopien unter `Download/Uhr-Export` (SHA-256).
- Die Größenangabe aus der Eintragsliste (Abschnitt 8) passte wieder für beide
  Einträge.

### Suunto-App auf dem Handy: was von außen lesbar ist

Nachgesehen am Pixel (Suunto-App 6.16.7, nur gelesen): Von außen sichtbar sind
allein `Android/data/com.stt.android.suunto/cache/Workouts/workout_*` (zwei
Dateien in unbekanntem Binärformat, offenbar zuletzt geöffnete Workouts) und
`cache/map_snapshots`. Die eigentliche Datenbank liegt im privaten Speicher
der App und ist für andere Apps nicht erreichbar. Ältere Workouts kommen
deshalb als FIT-Dateien in die eigene App (Import), nicht aus dem Speicher
der Suunto-App.

### Version 0.2 der App (2026-12-23): Ansicht, Import, Hintergrund

Neu in `android/core`: ein neutrales Anzeige-Modell (`Session`) aus Uhr-Daten
(`SessionFromWorkout.kt`) und aus FIT-Dateien (`FitReader.kt`,
`SessionFromFit.kt`). Der FIT-Leser ist gegen die eigenen Exporte und die
Werte des Garmin-Decoders geprüft (`SessionTest`), dazu gegen eine
handgebaute Datei mit Big-Endian-Definition, Entwicklerfeld, komprimierten
Zeitstempeln und abgeschnittenem Ende. Eine echte FIT-Datei aus der
Suunto-App oder von einem anderen Hersteller wurde noch nicht eingelesen.

Im Emulator (Android 16, ohne Uhr) geprüft: Übersicht mit Filter und
Kalender, Detailansicht mit Karte, Diagrammen und Statistiken für Uhr- und
FIT-Workouts, Cursor in Diagramm und Karte, Einfärben der Spur, Import über
Dateiauswahl (FIT, ZIP, Duplikat) und über "Öffnen mit", Löschen eines
Imports, Teilen als GPX, Dunkelmodus. Nicht geprüft: Zoomen der Diagramme mit
zwei Fingern, OpenTopoMap, Teilen als FIT, alles am echten Gerät.

### Export-Werkzeuge, Tour, Namen (2026-12-23, nachts) – nur im Emulator geprüft

Nur in Kotlin, nicht in Python: `core/Export.kt` (Formate, Ausschnitt,
Privatzone, Vereinfachen nach Douglas-Peucker, Marker, Tour aus mehreren
Aufzeichnungen), `core/Coordinates.kt` (Dezimalgrad, Grad-Minuten,
Grad-Minuten-Sekunden, UTM) und `core/Names.kt` (Titel einer Etappe, Auswahl
des Ortsnamens). Der feste Export nach dem Abruf ist davon unberührt und
bleibt bytegleich mit Python.

Geprüft:
- `ExportTest` (33 Kern-Tests insgesamt grün): jeder Fix bleibt im GPX,
  Vereinfachung hält die Toleranz ein, Privatzone und Ausschnitt schneiden
  richtig, Marker liegen auf der Spur, alle Formate sind wohlgeformt, Tour in
  Tagesreihenfolge, Namen in Tracks und Markern, UTM gegen Vergleichswerte aus
  pyproj.
- Aus dem Emulator geteilte Dateien des Mountainbike-Workouts: GPX gegen das
  Schema von Topografix, KML und KMZ gegen das OGC-Schema 2.2, TCX gegen das
  Garmin-Schema v2 (jeweils gültig); GeoJSON, JSON und CSV mit Parsern
  gelesen; FIT bytegleich mit `exports/`. Tour aus zwei Tagen als GPX und als
  KML (ein Track, vier Abschnitte) gültig, mit Etappen- und Ortsnamen.
- "Speichern …" (Systemdialog) schreibt die Datei; Kilometermarken auf der
  Karte; Koordinaten-Menü; Mehrfachauswahl; Dialog "Name und Orte" aus
  Detailansicht und Tour.

Nicht geprüft: Export eines Ausschnitts über die Oberfläche (der Zoom der
Diagramme braucht zwei Finger), "Koordinaten kopieren" bis in die
Zwischenablage, "In anderer Karten-App öffnen", und keine der Dateien wurde
bisher in einem fremden Programm geöffnet (Google Earth, Garmin, Komoot …).

Entscheidungen dabei (ohne Rückfrage getroffen, änderbar):
- Privatzone schneidet nur am Anfang und am Ende, im Umkreis (Luftlinie) um
  den ersten und den letzten Punkt.
- CSV mit Komma als Trenner und Punkt als Dezimalzeichen, eine Zeile je
  Sekunde mit mindestens einem Messwert.
- KML trägt keine Zeit je Punkt, nur die Zeitspanne der Spur.
- TCX: ein Lap; bei einem Ausschnitt sind die Kalorien 0.

Ortsnamen (vom Nutzer am 2026-12-23 so entschieden): Rückwärtssuche bei
Nominatim (`/reverse`, `format=jsonv2`, `zoom=18`, `layer=address,poi,natural`,
Sprache zuerst Deutsch). Der Name ist der kleinste Ort der Adresse (Weiler vor
Dorf vor Stadt vor Gemeinde); eine Hütte, ein Gipfel, ein Pass oder ein
Bahnhof gibt den Namen nur, wenn sie das gefundene Objekt selbst sind und
höchstens 250 m entfernt liegen. Liegen Start und Ziel keine 500 m
auseinander, gilt es als Runde mit einem Namen. Eine Stelle im Umkreis von
150 m um eine schon gefragte wird nicht noch einmal gefragt. Beobachtet: fünf
Workouts im Emulator brauchten zwei Abfragen. Koordinaten gehen mit vier
Nachkommastellen hinaus. Beobachtet an Testpunkten: Am Gipfel und an der
Passhöhe ist das nächste Objekt oft ein Weg oder ein Gebäude, dann kommt der
Name der Gemeinde statt des Gipfels oder Passes; dafür gibt es das Feld von
Hand. Nutzungsregeln des öffentlichen Servers: CLAUDE.md, Abschnitt Regeln.


### Version 0.2 am Handy, Prüfabruf im Hintergrund (2026-12-23, 19:25–19:34) – beobachtet

- 0.2 über 0.1 installiert (Pixel 10 Pro, Android 17), die Daten blieben: zwei
  Workouts, sechs Rohdateien. Kein Absturz. Der Index wurde neu gebaut, die
  Ortsnamen kamen mit zwei Abfragen.
- Zwei normale Abrufe (je 3–4 s): Die Uhr hat 2 Einträge, 0 fehlen. Die festen
  Exporte wurden neu geschrieben; alle vier Dateien (GPX, FIT) sind bytegleich
  mit exports/ vom Mac, in der App und im Download-Ordner der App (damals `Download/Uhr-Export`,
  seit der Umbenennung `Download/PolkuSync`).
- Prüfabruf (liest alles noch einmal in einen Ordner im Cache, vergleicht mit
  files/captures, speichert nichts): gestartet 19:32:25, App 19:32:27 im
  Hintergrund, Bildschirm 19:32:33 gesperrt, fertig 19:34:12. 451 kB in 107 s,
  beide Workouts bytegleich mit den gespeicherten Rohdaten, die gespeicherten
  Dateien unverändert, der Cache-Ordner danach wieder weg. Der Start des
  Vordergrunddienstes war erlaubt (App im Vordergrund beim Antippen).
- Nicht geprüft: ein langer Abruf ohne Kabel (Akkubetrieb, Doze) und mit mehr
  als zwei Workouts. Das Handy hing am Rechner, der Bildschirm war rund
  100 s gesperrt.
- Die Uhr schickt weiterhin von sich aus eine Anfrage an
  `/Media/Notification/Action`; sie bleibt unbeantwortet (wie in Abschnitt 8).

### Deutsch und Englisch (2026-12-23, spät) – nur im Emulator geprüft

- Aufbau: `Texts` im Kern hält Sprache und Schreibweise, `tr("de", "en")`
  wählt den Text. Die App setzt beides beim Start und bei jedem Wechsel
  (`App.onConfigurationChanged`); Android führt die Wahl je App
  (`localeConfig`, Sprachen `en` und `de`). Andere Gerätesprachen bekommen
  englische Texte mit englischer Zahlenschreibweise.
- Geprüft im Emulator: Übersicht, Kalender, Detailansicht, Einstellungen und
  Export-Dialog auf Englisch; Wechsel auf Deutsch über die Android-Seite
  "App-Sprache" (Knopf in den Einstellungen) und zurück, bei offener
  Detailansicht, ohne Absturz; deutsche Fassung danach unverändert (Dezimalkomma,
  Tausenderpunkt, deutsches Datum).
- Geprüft per Test (`TextsTest`): jede Sportart hat beide Namen; Marker,
  Tagesnamen und Tournamen in Exportdateien folgen der Sprache ("Day 1 ·
  2025-05-17 · …", "Finish day 1 · …"); die Sprache ändert nur Texte, nicht
  die Punkte. Der feste Export nach dem Abruf (GPX, FIT) enthält keine dieser
  Texte und bleibt bytegleich mit Python.
- Nicht geprüft: englische Exportdateien über die Oberfläche erzeugt und
  gegen die Schemata geprüft (nur die deutschen); Tour-Bildschirm, Namensdialog
  und Abruf-Meldungen auf Englisch angesehen; Benachrichtigungen auf Englisch.
- Entscheidungen dabei (ohne Rückfrage, änderbar): Uhrzeit überall 24 Stunden;
  Datum in englischen Exportnamen als 2025-05-17; die Woche beginnt in beiden
  Sprachen am Montag; Ortsnamen werden zuerst in der Sprache der App erfragt;
  die englischen Sportnamen sind eigene Übersetzungen, nicht die der
  Suunto-App.

### Umbenennung in PolkuSync, neues Symbol (2026-12-23, 20 Uhr)

- Im Emulator geprüft: Die App heißt PolkuSync und trägt das gelbe Symbol
  (Android-Seite "App-Info"); Bau, 37 Kern-Tests und Lint ohne neue Meldung.
- Ohne die privaten Vergleichswerte (wie in einem fremden Klon) laufen die
  Kern-Tests durch: 37 Tests, 17 davon übersprungen, keiner fehlgeschlagen.
- Auf dem Testhandy über die alte Fassung installiert, die Daten blieben
  (sechs Rohdateien). Dort noch nicht geöffnet und nicht durchgesehen.
- Folge der Umbenennung: Kopien nach dem Abruf landen jetzt in
  `Download/PolkuSync`; der alte Ordner `Download/Uhr-Export` bleibt liegen
  und kann von Hand gelöscht werden. Das Log-Tag heißt `PolkuSync`
  (`adb logcat -s PolkuSync`).

### Neue App-Kennung und Release-Fassung (2026-12-23, 20:10)

- applicationId `local.polkusync.export`, Kotlin-Pakete `polkusync.app` und
  `polkusync.core`. Bau, 37 Kern-Tests und Lint wie zuvor.
- Release-Fassung (signiert, nicht verkleinert, 26 MB) im Emulator frisch
  installiert und geprüft: Start, Einstellungen, FIT-Import über die
  Dateiauswahl, Detailansicht mit Karte und nachgeschlagenem Ortsnamen, kein
  Absturz; `run-as` wird abgewiesen (nicht debuggable). `apksigner verify`:
  Signaturschema v2 gültig.
- Nicht geprüft: die Release-Fassung an einem echten Gerät und an der Uhr.
  Sie hat dieselben Klassen wie die Debug-Fassung, an der Uhr gelaufen ist
  aber nur diese (und unter der alten Kennung).
- Testhandy: Debug-Fassung mit der neuen Kennung installiert, die alte App
  samt Testdaten entfernt (vom Nutzer so gewollt). Ihre Abruf-Mitschnitte
  liegen vorher gesichert in `captures/android-*.jsonl`. Die neue App ist dort
  noch nicht geöffnet; ob die bestehende Kopplung mit der Uhr für sie gilt,
  ist ungetestet (**[ANNAHME]**: ja, die Kopplung gehört zum Handy).
- Beobachtet beim englischen Test: Der Ortsname kommt in englischer Fassung
  der App zweisprachig, wenn es vor Ort zwei Namen und keinen englischen
  gibt (Form "Name A - Name B"); in der deutschen Fassung kommt der deutsche.

### Kartenebenen und Detailgrad (2026-12-23, 21 Uhr) – nur im Emulator geprüft

- Ebenen-Symbol auf der Karte der Detailansicht und der Tour-Ansicht öffnet
  ein Blatt in der unteren Bildschirmhälfte; die Karte darüber bleibt sichtbar
  und folgt jeder Änderung sofort.
- Geprüft (englisch, Texte auch deutsch): Grundkarten OpenStreetMap,
  OpenTopoMap und CyclOSM laden; "Ohne Karte" schaltet auch Überlagerungen
  und Regler ab. Überlagerungen Wanderwege und Mountainbike-Routen liegen
  richtig über der Karte, der Urhebervermerk nennt beide Quellen.
  Detailgrad: Stufe +1 zeigt Kachelstufe 14 statt 13, Stufe -2 Stufe 11;
  Ziehen und Antippen des Reglers gehen. Schalter Spur, Kilometermarken und
  Maßstab wirken. Kein Absturz.
- Befund am Regler: Am rechten Anschlag liegt der Griff im Randstreifen der
  Zurück-Geste (im Emulator 78 px). Ohne Ausnahme schloss ein Zug von dort
  das Blatt; die Ausnahme (`systemGestureExclusion`) reicht jetzt bis zum
  Bildschirmrand.
- Server, wie am 2026-12-23 beobachtet: tile.waymarkedtrails.org liefert
  hiking, cycling und mtb bis Stufe 18 (Stufe 19: HTTP 404), leere Kacheln
  als 116 Byte großes PNG mit HTTP 200, `Cache-Control: max-age=86400`;
  tile-cyclosm.openstreetmap.fr liefert bis Stufe 20.
- Schonung von Speicher und Servern: Der Detailgrad über der Regel gilt nur
  für die Grundkarte, die Routen-Ebenen bleiben auf der Regelstufe. Eine
  Karte zeigt höchstens 320 Kacheln auf einmal (sonst eine Stufe gröber), der
  Arbeitsspeicher hält bis 480 (etwa 125 MB); ganz durchsichtige Kacheln der
  Überlagerungen belegen keinen.
- Nicht geprüft: am Handy; die Ebene Radrouten; die Grenze von 320 Kacheln
  (im Emulator nie erreicht); Verhalten ohne Netz mit eingeschalteten
  Überlagerungen.

### Version 0.3 am Handy, erster Abruf mit der neuen Kennung (2026-12-23, 21:53) – beobachtet

- Debug-Fassung 0.3 über 0.2 installiert; die App war seit dem Wechsel der
  Kennung leer, die Berechtigungen neu zu erteilen.
- Abruf ohne neue Kopplung: Uhr gefunden, Handshake nach 2 s beantwortet,
  keine Code-Abfrage. Damit ist die Annahme bestätigt, dass die Kopplung am
  Handy hängt und nicht an der App.
- 2 Workouts in 107 s (140 kB in 40 s, 258 kB in 64 s). Alle sechs Rohdateien
  und die vier festen Exporte sind bytegleich mit denen am Mac; die Kopien
  liegen in `Download/PolkuSync`.
- Release-Fassung 0.3 gebaut (gleicher Schlüssel wie 0.2, versionCode 3) und
  nur auf Signatur und Kennung geprüft, nicht gestartet. Das Update von 0.2
  auf 0.3 über eine bestehende Installation ist ungetestet.
- Kartenebenen und Detailgrad am Handy: laut Nutzer funktionieren sie
  (Rückmeldung am selben Abend, ohne Einzelheiten). Welche Grundkarten und
  Überlagerungen dabei an waren, ist nicht festgehalten; selbst gesehen sind
  sie nur im Emulator.
