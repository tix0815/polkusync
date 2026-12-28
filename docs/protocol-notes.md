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
  Referenz gesehen, `docs/watch-push-resources.md`). Das ist ein Write; wir
  benutzen ihn nicht. Die Referenz schreibt ihn seit Version 1.7.1 auf Wunsch
  (von sich aus aus): ein PUT mit einem Parameter vom Typcode `0x0005`
  (uint16) und dem Wert 3, also `Handle + 01 + 05 00 + 03 00`, aus ihrem
  Mitschnitt an ihrer Uhr. An der Testuhr ist kein solcher Zugriff
  mitgeschnitten (13.2). **[Ref-belegt]**
- Laut Handbuch bleibt ein Eintrag im Logbuch der Uhr grau, bis er
  synchronisiert ist. Ohne die Markierung bleiben unsere Abrufe für die Uhr
  also "nicht synchronisiert". **[ANNAHME]** rein kosmetisch.
- Die Uhr räumt ihr Logbuch selbst auf: An der 9 Baro der Referenz waren drei
  ältere Workouts verschwunden, nachdem neue aufgezeichnet wurden, obwohl die
  Referenz nie etwas bestätigt hat. **[Ref-9Baro]** Der Speicher läuft demnach
  nicht voll; das Risiko ist umgekehrt, dass ein Workout weg ist, bevor es
  geholt wurde. Wie viele Workouts passen und ob die Uhr synchronisierte
  zuerst löscht, ist unbekannt.
- An der Testuhr beobachtet (2026-12-24): Nach einer neuen Aufzeichnung
  nannte `/Logbook/Entries` nur noch diese eine; die beiden älteren, die am
  selben Vormittag noch in der Liste standen, fehlten. Beide waren geholt,
  und die Suunto-App hatte am selben Tag synchronisiert. **[ANNAHME]** Die
  Uhr streicht synchronisierte Einträge aus der Liste, sobald ein neuer
  dazukommt; ob sie auch nie geholte streicht, zeigt das nicht.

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
   sind aber langsam. Beobachtet (Abschnitt 13): Auch der Suunto-App
   antwortet die Uhr auf das Angebot 517 mit 23; mehr gibt sie nicht her.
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
8. Gesundheitsdaten (Abschnitt 11): Tagesaktivität und Ressourcen sind
   gelesen. Der Weg zum Schlaf ist seit dem Mitschnitt bekannt (13.6); die
   Datei ist noch nicht dekodiert, und der Abruf braucht einen Schreibzugriff,
   für den es noch keine Zusage des Nutzers gibt.
9. Uhrzeit stellen: Pfad und Inhalt sind seit dem Mitschnitt bekannt (13.4).
   Offen ist, was die Suunto-App in der Sommerzeit und in einer Zone ohne
   Sommerzeit schreibt.
10. GPS-Hilfsdaten: Ablauf und Quelle sind bekannt (13.5). Offen ist, ab
    welchem Alter die Suunto-App neu lädt.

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

Am 2026-12-24 noch einmal nachgesehen, mit Blick auf einen Umzug der ganzen
Historie: unverändert (jetzt drei Cache-Dateien, `files/` leer). Die Ordner
`files/smlzip` und `files/stt-dump`, die ältere Forenbeiträge nennen, gibt es
bei dieser Fassung nicht; die App erlaubt kein Backup über adb. Für die
ganze Historie bleibt damit der Konto-Export der Suunto-App: laut
Nutzerberichten im Suunto-Forum ein Menüpunkt in den Kontoeinstellungen, der
einen Link auf ein ZIP mit FIT-, GPX- und JSON-Dateien schickt (Link sieben
Tage gültig, neue Anfrage erst nach 30 Tagen). Suunto selbst nennt in seinem
Hinweis zum EU Data Act nur die Formate und die Wege "Suunto App, Sports
Tracker oder Kundendienst". **Der Aufbau des Archivs ist nirgends belegt**
(ein Drittanbieter nennt einen Ordner `workouts/` mit FIT-Dateien und
JSON-Dateien für Schlaf); geprüft wird er an einem echten Archiv.
Seit dem Nachmittag des 2026-12-24 liegt eines vor: Abschnitt 14.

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

### „Notify-Abo: keine Bestätigung“ an einer zweiten 9 Baro (2026-12-25) – von einem Nutzer berichtet

- Version 0.4.1 an einer anderen Suunto 9 Baro mit einem anderen Handy: Die
  Uhr wurde gefunden und galt als gekoppelt, bestätigte das Abonnieren der
  Benachrichtigungen aber nicht. Nach neuem Koppeln lief alles.
- **[ANNAHME]** Uhr und Handy hatten verschiedene Kopplungsschlüssel. Ein
  Protokoll davon gibt es nicht. Die App rät in diesem Fall jetzt zuerst zum
  neuen Koppeln, danach dazu, der Suunto-App die Berechtigung „Geräte in der
  Nähe“ zu nehmen.

## 11. Gesundheitsdaten (2026-12-24)

Der Nutzer will die Gesundheitsfunktionen in der App (Schlaf, Tagesaktivität,
Puls, Erholung). Alles Folgende zum Protokoll stammt aus der Referenz
(`docs/watch-push-resources.md`, `src/ble/activitydecoder.*`,
`recoverydecoder.*`, `sleepdecoder.*`, Commit 7c9507b) und ist dort an einer
Suunto Race belegt. Der erste Abruf an der Testuhr lief am 2026-12-24; was er
gezeigt hat, steht am Ende dieses Abschnitts. Die Ansicht selbst ist nur mit
Tests und im Emulator mit erfundenen Daten geprüft.

### Tagesaktivität: `/Activity/TrendData` **[Ref-belegt]**

- GET auf den Pfad, dann Fetch mit einem Parameter: `<handle:6> 01 08 00
  <cursor:int64 LE>`, der Cursor in **Millisekunden** seit 1970 (UTC).
- Antwort: Kopf (Handle, Status, Zahl der Sätze als u16 bei Offset 14), dann
  Sätze zu je 40 Byte, etwa zehn je Antwort. Status 202 = es folgt mehr,
  200 = letzte Antwort. Nächster Cursor = Zeitstempel des letzten Satzes,
  so wie er auf der Uhr steht (die Uhr liefert danach nur Jüngeres).
- Ein Cursor, der kein Zeitstempel der Uhr ist, liefert auch Sätze von davor:
  In den zwei Proben der Referenz begann die Antwort jeweils zur vollen Stunde
  vor dem Cursor. Doppelt Gelesenes schadet nicht.
- Satz: Byte 0–3 float32 Energie in **Joule** (durch 4184 = kcal), 4–5 uint16
  Schritte, 8–15 uint64 Zeit in ms (um einige hundert ms neben dem
  10-Minuten-Raster), 16 = `0x01`, 17 = Puls in bpm (0 = keiner), 18–39
  unbekannt.
- Von einer 9 Baro kennt die Referenz genau eine Antwort mit einem einzigen
  Satz, dessen Zeit nicht im Raster liegt. Mehr ist über diese Uhr nicht
  belegt.
- Eine Antwort von 10 Byte trägt nur den Status ("nichts Neues");
  `f5 01 00 80 00 00` ist eine Ablehnung.

Was die App daraus macht (`core/Health.kt`, `HealthSync.kt`):

- Erster Abruf: Cursor = jetzt minus 30 Tage (Uhrzeit des Handys). Danach:
  Zeit des jüngsten gespeicherten Satzes minus 20 Minuten, damit der letzte,
  beim vorigen Abruf vielleicht noch unfertige Block neu gelesen wird. Je
  10-Minuten-Block bleibt ein Satz, der zuletzt gelesene gewinnt.
- Der Decoder sucht den ersten Satz über den 10-Minuten-Abstand zweier Sätze
  und liest, bis ein Zeitstempel nicht mehr plausibel ist. Bricht er vor dem
  Ende einer Antwort ab, fragt der Abruf von dort weiter.
- Gespeichert werden die 40 Byte je Satz unverändert (`files/health/
  activity.rec`), damit sich die unbekannten Bytes später noch auswerten
  lassen.
- **[ANNAHME]** Die Energie ist die aktive Energie ohne Grundumsatz. Die
  Referenz hat sie an der Race mit der Aktiv-Anzeige der Uhr abgeglichen; für
  die 9 Baro ist das ungeprüft.
- **[ANNAHME]** Der Zeitstempel ist der Beginn des Blocks. Die App ordnet
  jeden Satz dem 10-Minuten-Raster zu, auf das er gerundet fällt; ob die Uhr
  Anfang oder Ende stempelt, ist nicht belegt. Betroffen sind nur die Ränder
  (ein Block um Mitternacht).
- **[ANNAHME]** 30 Tage beim ersten Abruf. Wie weit die Uhr zurückreicht und
  was sie bei einem Cursor vor ihrem ältesten Satz antwortet, ist unbekannt;
  erwartet wird, dass sie beim ältesten beginnt.
- Der Ruhepuls ist eine Rechnung der App (niedrigstes Mittel dreier
  aufeinanderfolgender Blöcke eines Tages), kein Wert der Uhr. Der "übliche
  Bereich" ist Mittel ± Standardabweichung der 28 Tage davor, ab 7 Tagen mit
  Wert.
- Die Zeit jedes Satzes kommt von der Uhr. Geht deren Uhr falsch (Abschnitt
  12), liegen die Sätze dieser Zeit an der falschen Stelle. Wird die Uhr
  später zurückgestellt, können neue Sätze vor dem Cursor liegen und beim
  Abruf fehlen, bis die Uhrzeit den Cursor überholt hat. Nicht behandelt.

### Erholung/Ressourcen: `/Activity/Moments/Sync/Data` **[Ref-belegt]**

- Wie oben, aber der Cursor zählt **Sekunden**. Sätze zu 8 Byte, alle
  30 Minuten: u32 Zeit in s, u8 Ressourcen in %, u8 Zustand (Bedeutung der
  Werte unbekannt), 2 Byte unbekannt; rund 11 Byte vor dem ersten Satz.
- Die 9 Baro der Referenz lieferte hier keine Werte. Die App fragt trotzdem
  und zeigt die Ressourcen nur, wenn etwas kommt.
- **[ANNAHME]** Weiterblättern wie bei der Tagesaktivität (Status 100 oder
  202, Cursor = letzter Zeitstempel). Die Referenz beschreibt nur eine
  einzelne Antwort.

### Schlaf: an dieser Uhr ohne bekannten Weg

- An der Race **[Ref-belegt]**: `GET /Daily/Sleep/Timeline/Data`, ein Fetch
  mit einem Dateinamen lässt die Uhr eine Datei schreiben (`SBEM0102`), die
  über `/Dev/FileSystem/Stream` gelesen und danach mit einem PUT auf
  `/Dev/FileSystem/FileDelete` gelöscht wird. Lesen heißt dort also: die Uhr
  eine Datei anlegen lassen und einen Schreibzugriff senden.
- Die 9 Baro der Referenz antwortete auf diesen Pfad mit **404**. Wie die
  Suunto-App den Schlaf von einer 9 Baro holt, steht nirgends.
- Die App fragt den Pfad beim ersten Gesundheitsabruf einmal ab: nur das GET,
  das den Pfad auflöst, kein Fetch (der die Datei anlegen ließe). Der Status
  steht danach im Abruf-Protokoll.
- Geklärt mit dem Mitschnitt der Suunto-App: Die Testuhr geht denselben Weg
  wie die Race. Ablauf in 13.6. (Die Referenz schreibt den Dateinamen an zwei
  Stellen `mdsSlp.sbem`, sonst `mdsSlp.sbm`; im Mitschnitt hier heißt die
  Datei durchgehend `mdsSlp.sbm`.)

### Erster Abruf an der Testuhr (2026-12-24, 11:24) – beobachtet

Debug-Fassung auf dem Pixel 10 Pro, Uhr schon gekoppelt, keine neuen Workouts.
Mitschnitt und Rohsätze liegen lokal in captures/ (`android-sync-…`,
`health-activity-…`, `health-recovery-…`).

- **Tagesaktivität läuft wie in der Referenz beschrieben.** GET liefert ein
  Handle, der Fetch mit int64-Cursor in Millisekunden wird angenommen. 116
  Abrufe in 16 s: 115 Antworten zu 426 Byte mit je 10 Sätzen und Status 202,
  die letzte mit einem Satz und Status 200. Jeder Folge-Cursor war der
  Zeitstempel des letzten Satzes; die nächste Antwort begann 10 Minuten
  danach. Der erste Satz lag 26 Minuten nach dem ersten Cursor (30 Tage
  zurück): Die Uhr hält also auch Älteres, wie viel, ist offen.
- Zeitstempel liegen 0 bis 1,6 s hinter dem 10-Minuten-Raster. Der jüngste
  Satz war beim Abruf 14 Minuten alt. **[ANNAHME]** Das passt zu "Zeitstempel =
  Blockbeginn, geliefert werden nur fertige Blöcke"; belegt ist es nicht.
- Byte 16 ist an dieser Uhr nicht fest `0x01`, sondern 0 oder 1. Die erste
  Deutung ("Merker für Bewegung") war falsch: 1 steht auch in ganzen Nächten
  ohne einen Schritt. **[ANNAHME]** Byte 16 sagt, ob die Uhr in diesem Block
  den Puls gemessen hat. Beleg aus dem Bestand der Testuhr (rund 1150
  Blöcke): In jedem Block mit Byte 16 = 0, der einen Vorgänger zehn Blöcke
  davor hat (mehrere hundert), steht in Byte 17 genau der Wert dieses
  Vorgängers, auch die 0; mit Byte 16 = 1 trifft das nur zufällig zu (wenige
  Prozent). Ohne Messung läuft also ein Ringspeicher von zehn Werten weiter
  im Kreis. Fast alle Schritte liegen in Blöcken mit Byte 16 = 1. Die App
  wertet Byte 17 deshalb nur mit Byte 16 = 1 als Puls
  (`ActivityRecord.heartRate`); der Rohsatz bleibt unverändert gespeichert.
- Energie steht nur in Blöcken mit Schritten und beträgt dort im Median rund
  170 J je Schritt; Blöcke mit wenigen Schritten haben 0. Sie ist also aus
  den Schritten gerechnet, nicht aus dem Puls. Byte 6–7 immer 0. Byte 18–39
  wiederholen sich in zehn festen Mustern über alle Antworten (je Platz in
  der Antwort eines): kein Inhalt, vermutlich Speicherreste.
- Liegt die Uhr nicht am Arm, stehen in Byte 17 trotzdem Werte: dieselben
  zehn in fester Folge, tagelang. Das sind keine Messungen (Byte 16 = 0,
  siehe oben); die App zeigt sie seit dem 2026-12-24 nicht mehr als Puls.
  Davor gingen sie in Tagesverlauf, Mittel und Ruhepuls ein.
- **Ressourcen kommen an dieser 9 Baro**, anders als an der der Referenz.
  Drei Abrufe; Status 100 = es folgt mehr, 200 = fertig (die Annahme oben
  stimmt also). Aufbau einer Antwort: Handle und Status, 10 Byte, dann bei
  Offset 18 ein Unterkopf von 12 Byte (u32 Zeit = Ende der Seite, u16 Zahl
  der Sätze, 6 Byte unbekannt), ab Offset 30 die Sätze zu 8 Byte, bis zu 48
  je Antwort (ein Tag). Der Cursor ist hier einschließend: Der Satz zum
  Cursor kommt noch einmal. Zeiten genau im 30-Minuten-Raster. Die Reihe
  reichte knapp vier Tage zurück.
- Zustand in den Ressourcen: Werte 1 bis 4. In Zustand 1 steigen die
  Ressourcen (im Mittel +3 Punkte je halbe Stunde, nie fallend) bei wenig
  Schritten und niedrigem Puls; in 2 und 4 fallen sie; in 3 bleiben sie
  gleich. **[ANNAHME]** 1 = erholend, 3 = inaktiv, 2 und 4 = aktiv und
  gestresst in unbekannter Zuordnung. Die App zeigt den Zustand nicht.
- **Zeitsprung:** Die Blöcke bildeten zwei Strecken mit genau 22 Tagen
  Abstand, die zweite begann im selben 10-Minuten-Platz, in dem die erste
  endete, etwa einen Tag vor dem Abruf. Die Ressourcen dagegen liefen bis zu
  diesem Zeitpunkt durch, mit Zeiten nach der neuen Uhrzeit. **[ANNAHME]**
  Bis dahin stand das Datum der Uhr 22 Tage zurück und wurde dann berichtigt;
  die Blöcke behalten ihren alten Stempel, die Ressourcen werden zur
  aktuellen Uhrzeit geliefert. Dafür spricht auch, dass Schritte und
  Ressourcen am besten zusammenpassen, wenn man die ältere Strecke um 22 Tage
  verschiebt (r = −0,40; bei 23 Tagen −0,23, bei 24 Tagen −0,03). Die App
  zeigt die ältere Strecke unverschoben, also drei Wochen zu früh.
- **Schlaf:** `GET /Daily/Sleep/Timeline/Data` antwortet an dieser Uhr mit
  **Status 200** und einem Handle (die 9 Baro der Referenz: 404). Der Weg der
  neueren Uhren ist hier also wahrscheinlich vorhanden. Gelesen wurde nichts;
  das Handle ist wieder freigegeben.

### Nicht messbar

Kortisol misst keine Sportuhr. Am nächsten kommen Stresszustand und
Ressourcen, die die Uhr aus der Pulsvariabilität schätzt (siehe oben).
SpO2 hat die 9 Baro nicht.

## 12. Uhrzeit der Uhr (2026-12-24)

**Beobachtet (Fehlerbericht des Nutzers zu 0.3):** Nach leerem Akku steht die
Uhr auf der Zeit von vor dem Ausfall. Die Suunto-App hat sie beim nächsten Sync
von selbst richtig gestellt; mit PolkuSync bleibt sie falsch.

- PolkuSync sendet nichts, was die Zeit ändert: den festen Handshake (ohne
  Zeit), GET, Fetch, Stream-Start/-Stop und Freigaben. **[selbst geprüft]** am
  Quelltext und an den Mitschnitten.
- Die Uhr fragt die Zeit auch nicht ab: In allen zwölf eigenen Mitschnitten
  (Mac und Handy) stellt sie genau eine eigene Anfrage,
  `/Media/Notification/Action`. Die Zeit muss ihr also geschrieben werden.
- Laut Handbuch der Suunto 9 bekommt die Uhr nach dem Koppeln Uhrzeit, Datum,
  Zeitzone und Sommerzeit vom Handy; außerdem gleiche sie Abweichungen über
  die GPS-Zeit aus (dort "Auto time update", Einstellungen > Allgemein >
  Zeit/Datum). Ob ein GPS-Fix eine große Abweichung nach leerem Akku behebt,
  ist ungetestet.
- Referenz: PUT (`0x0e`) hat denselben Aufbau wie ein Fetch mit Parametern.
  Unter den Schreibzugriffen der Suunto-App nennt sie "the timezone", und in
  der Liste der Pfade aus echtem Verkehr an einer Race steht
  `/Settings/General/TimeZoneInfo`. Inhalt und Typ des Werts stehen nirgends,
  und einen Pfad für die Uhrzeit selbst gibt es weder in der Doku noch in der
  Pfadliste (durchsucht am 2026-12-24). **[Ref-belegt]** ist also nur, dass
  geschrieben wird, nicht was.
- **[ANNAHME, ungeprüft]** Die Movesense-Sensoren desselben Herstellers haben
  im selben Whiteboard-Rahmenwerk eine Ressource `/Time` (int64, Mikrosekunden
  UTC). Ob die Uhr sie hat und ob die Suunto-App sie benutzt, ist offen. Kein
  Grund, dorthin zu schreiben.

**Folge:** Der Schreibzugriff wird nicht geraten. Nötig ist ein
HCI-Snoop-Mitschnitt der Suunto-App an dieser Uhr, am besten solange die Uhr
noch falsch geht: Entwickleroptionen > "Bluetooth-HCI-Snoop-Protokoll"
einschalten, Bluetooth aus und wieder an, in der Suunto-App einmal vollständig
synchronisieren, dann `adb bugreport`; die Datei `btsnoop_hci.log` liegt im
Archiv unter `FS/data/misc/bluetooth/logs/`. Sie enthält den gesamten
Bluetooth-Verkehr des Handys aus dieser Zeit samt Schlüsseln: bleibt lokal wie
captures/. Derselbe Mitschnitt zeigt auch, wie die App den Schlaf holt
(Abschnitt 11) und, falls ein neues Workout dabei ist, die Markierung aus
Abschnitt 5.5.

Bis dahin: die Uhr von Hand stellen (Einstellungen > Allgemein > Zeit/Datum).

**Nachtrag (2026-12-24, mittags):** Der Mitschnitt ist gemacht. Die Suunto-App
schreibt Uhrzeit und Zeitzone in einem Zug auf `/Settings/General/TimeZoneInfo`;
einen eigenen Pfad für die Uhrzeit gibt es nicht, `/Time` kommt im ganzen
Mitschnitt nicht vor. Aufbau und Ablauf: 13.4.

## 13. Mitschnitt der Suunto-App an der Testuhr (2026-12-24)

Alles in diesem Abschnitt ist **beobachtet**, soweit nicht anders markiert:
ein HCI-Snoop-Mitschnitt des Testhandys, während die Suunto-App (6.16.7) die
Uhr neu koppelt und vollständig synchronisiert. PolkuSync hat dabei nichts
gesendet.

### 13.1 Aufnahme und Werkzeug

- Am Handy: Entwickleroptionen > "Bluetooth-HCI-Snoop-Protokoll aktivieren" auf
  "Aktiviert", danach Bluetooth aus und wieder an; erst der Neustart schaltet
  die Aufzeichnung ein. Über adb ist der Schalter nicht lesbar (Zugriff
  verweigert). Erkennbar ist der Zustand an den Meldungen des Bluetooth-Dienstes
  in logcat: ohne Aufzeichnung "Dumping btsnooz log data", mit ihr "btsnoop log
  is enabled".
- Dann die Kopplung an der Uhr gelöscht, in der Suunto-App neu gekoppelt, den
  Sync durchlaufen lassen und `adb bugreport` geholt. Im Archiv liegen unter
  `FS/data/misc/bluetooth/logs/` zwei Dateien: Android beginnt nach 65535
  Sätzen eine neue; `btsnoop_hci.log.last` ist der ältere Teil,
  `btsnoop_hci.log` die Fortsetzung. Beide zusammen sind lückenlos.
- Die Dateien liegen lokal in captures/ (`btsnoop-suuntoapp-20261224-teil1.log`
  und `-teil2.log`) und werden nicht veröffentlicht: Sie enthalten den gesamten
  Bluetooth-Verkehr samt Kopplungsschlüsseln, Benachrichtigungstexten und Routen.
- Auswertung: `uv run suunto snoop <teil1> <teil2>` (src/suunto/snoop.py) holt
  die ATT-Pakete heraus, setzt die Whiteboard-Rahmen zusammen (CRC geprüft),
  ordnet jedem Handle seinen Pfad zu und listet Pfade und Schreibzugriffe.
  `--all` zeigt jeden Rahmen, `--full` ungekürzt, `--save ORDNER` legt in
  Stücken geschriebene Dateien ab.
- Umfang: 6836 Rahmen in knapp neun Minuten, keiner verworfen; zwei
  Verbindungen (der Sync von gut sechseinhalb Minuten und knapp zwei Minuten
  danach eine kurze zweite Sitzung). Die Uhr hat hier die Write-Characteristic
  an Handle 0x000e und Notify an 0x0010. MTU: Das Handy bietet 517, die Uhr
  antwortet 23.

### 13.2 Was die Suunto-App in einem Sync tut

In dieser Reihenfolge (Lesen, wenn nichts anderes dasteht):

1. Handshake, `/System/Mode` (404), `/Device/System/Mode`, `/Meta/Hash`,
   `/Info`, `/Dev/Capabilities`.
2. Einstellungen: `/Settings/User/...` (Geschlecht, Geburtsjahr, Größe,
   Gewicht, Puls, Zonen, Ziele für Schritte, Energie, Schlaf),
   `/Settings/Unit/...`, `/Settings/Ui/BedtimeStart` und `.../BedtimeEnd`.
3. Abonnements (Stream-Start): `/Device/Power/Batterylevel`,
   `/Logbook/UnsynchronisedLogs`, `/Sync/BusyState`, später
   `/Device/Power/VBUSDetected`.
4. **Schreibt** Uhrzeit und Zeitzone (13.4), die Antwortvorlagen für
   Nachrichten, den Wochenbeginn, die Routen der App
   (`/Settings/Navigation/Route/Data` in Stücken, dann
   `/Settings/Navigation/Route`) und laufend Benachrichtigungen
   (`/Device/Connectivity/Ble/Ancs/Notification/Add` und `.../Del`).
5. Logbuch: `/Logbook/Entries`, dann je Workout Data (Stream) und Summary,
   die Descriptors einmal. Das ist der Weg, den auch wir gehen. Auf
   `/Logbook/...` schreibt die App in diesem Mitschnitt **nichts**; ein Pfad
   `.../Flags` (Abschnitt 5.5) kommt nicht vor. Beide Workouts kannte die
   Suunto-App allerdings von früher, ein Schluss auf neue Workouts ist das
   nicht.
6. GPS-Hilfsdaten (13.5), `/Analytics/Data` (die Uhr schreibt `sysevt.sbm`,
   74 kB, die App liest und löscht die Datei wie beim Schlaf).
7. Gesundheit: `/Activity/TrendData`, `/Activity/Moments/Sync/Data`,
   `/Daily/Sleep/Timeline/Data` (13.6), dazwischen
   `/Settings/General/AutomaticTimeZoneSync` und
   `/Settings/User/Time/LocalTime/Offset`.
8. **Schreibt** SuuntoPlus-Erweiterungen: `/Plugin/Uninstall`, dann je
   Erweiterung `/Dev/FileSystem/DirectoryCreate`, die Datei über
   `/Dev/FileSystem/Stream` und `/Plugin/Install`.

Die Uhr fragt ihrerseits `/Media/Notification/Action`,
`/Media/Player/Control`, `/Media/Player/State` und `/Media/Track/Info`; die
Suunto-App beantwortet alle vier mit 200.

Zu den Gesundheitsdaten: Die Suunto-App fragt `/Activity/TrendData` und
`/Activity/Moments/Sync/Data` genauso ab wie wir (GET, dann Fetch mit einem
int64-Zeiger), nur beginnt sie mit dem Zeiger 0 und gibt die Handles nicht
frei. Mit Zeiger 0 kamen 1157 Blöcke der Tagesaktivität; unser Abruf eine
gute halbe Stunde vorher bekam mit dem Zeiger "30 Tage zurück" 1150. Die Uhr
hält also nicht mehr als das, was wir schon holen. In der zweiten Sitzung
fragt die App mit dem Zeitstempel des letzten Blocks weiter.

### 13.3 Anfragen und Werte

- **Verb.** Auch Pfade, auf die ein PUT folgt (`TimeZoneInfo`,
  `.../Upload/0`, `.../Load`), meldet die App mit dem Lese-Verb 1 an. Verb 3
  (mit eigener Zählung der Request-IDs ab 1) benutzt sie nur für
  `/Dev/FileSystem/...`.
- **PUT** (`0x0e`): Body wie ein Fetch, `Handle(6) + Anzahl(1) + je Parameter
  Typcode(2) + Wert`; ohne Parameter ist der Body `Handle + 00`. Die Antwort
  (`0x07`) trägt Handle, Status und `00 00`.
- **Bytefeld** (Typcode `0x000D`), für Dateien in Stücken: `Kennung(1) = 2`,
  Gesamtlänge (3 Byte LE), Stand nach diesem Stück (3 Byte LE), Länge des
  Stücks (2 Byte LE), Daten. In allen 631 Schreibzugriffen und allen
  Datei-Antworten des Mitschnitts stimmen die drei Zählungen.
- **Die Uhr beschreibt ihre Typen selbst.** Vor einem Zugriff fragt die App
  über feste Handles (`f0 00 03 ...` bis `f0 00 0c ...`, Fetch mit Typcode
  `0x0005`) den Typ der Ressource ab und bekommt Feld für Feld Namen und
  Grundtyp. Daher stammen die Feldnamen in 13.4.
- **Struktur als Wert.** Im PUT der App: `Typcode(2) + Länge(1) + 14 +
  34 00 00 + Struktur`, Länge = Struktur + 3. In Antworten der Uhr:
  `Typcode(2) + Länge(1) + 24 + 2 Byte + Struktur`, Länge = Struktur + 2. Die
  Struktur beginnt mit den festen Feldern; Felder variabler Länge (Texte,
  Listen) stehen dahinter und werden über 32-Bit-Offsets ab Strukturbeginn
  erreicht, eine Liste über Anzahl und Offset. Füllbytes sind nicht
  bereinigt: In anderen Rahmen der App stehen dort Reste früherer Rahmen.
  **[ANNAHME]** Die Bedeutung von `14`/`24` und der Bytes danach ist nicht
  sicher geklärt (nächster Punkt); wir senden sie so, wie die App sie sendet.
- **Die Bytes zwischen Länge und Struktur sind Füllbytes** (Durchsicht aller
  strukturierten Werte des Mitschnitts, 2026-12-28). Beobachtet: Nach `14`
  (PUT) und nach `24` (Antwort) beginnt die Struktur immer bei Offset 14 des
  Bodys, im PUT nach drei, in der Antwort nach zwei Bytes. Die App sendet
  dieselben `34 00 00` auch im PUT auf `/Message/History/Replies` (Typcode
  `0x4b05`, eine andere Struktur); in den Antworten der Uhr wechseln die zwei
  Bytes bei derselben Ressource von Antwort zu Antwort (`00 00`, `03 00`,
  `90 e4`, ...). Mit `24` ist die Länge auch jenseits von 127 ein einzelnes
  Byte (bis `0xfe` gesehen). **[ANNAHME]** `14`/`24` ist eine Marke für die
  Ausrichtung, die Bytes danach füllen bis zur Struktur auf und werden nicht
  geputzt; die Länge zählt Füllbytes und Struktur. Die vier Bytes im PUT
  hängen demnach nicht von der Länge der Struktur ab (für `TimeZoneInfo` hat
  der Mitschnitt nur eine Länge). Weitere Marken kommen vor und sind nicht
  untersucht: `16` (PUT auf `/Settings/Navigation/Route`), `20` und `25` in
  Antworten; mit `25` passt die Länge nicht in ein Byte.

### 13.4 Uhrzeit und Zeitzone: `/Settings/General/TimeZoneInfo`

Ablauf der App, in jeder der beiden Sitzungen etwa 15 s nach dem Handshake:
GET (Verb 1), Typ-Abfrage, **PUT** mit einem Parameter vom Typcode `0x3510`,
Antwort 200. Kein Release. Die beiden PUTs sind bis auf die Zeit bytegleich.

Die Struktur, mit den Feldnamen der Uhr:

| Offset | Feld | Typ | im Mitschnitt |
|---|---|---|---|
| 0 | `utcTime` | uint32 | Unix-Sekunden, UTC; 2 s vor dem Zeitstempel des Pakets |
| 4 | `utcOffset` | int16 | Versatz der Normalzeit in Minuten |
| 6 | `dstOffset` | int16 | 60 Minuten mehr als `utcOffset` |
| 8 | `dstActive` | bool, 3 Füllbytes (0) | 0 (Mitschnitt im Winter) |
| 12 | Anzahl `dstChangeTimes` | uint16, 2 Füllbytes (0) | 3 |
| 16 | Offset der Liste | uint32 | 32 |
| 20 | Offset `tzName` | uint32 | hinter der Liste |
| 24 | Offset `tzShort` | uint32 | hinter `tzName` |
| 28 | Offset `locationName` | uint32 | hinter `tzShort` |
| 32 | `dstChangeTimes` | uint32 je Eintrag | die letzte Umstellung vor dem Mitschnitt und die beiden nächsten, UTC |
| danach | `tzName` | Text mit NUL | Name der Zone des Handys in der Form `Europe/Helsinki` |
| danach | `tzShort` | Text mit NUL | leer |
| danach | `locationName` | Text mit NUL | leer |

- Später im Sync liest die App denselben Pfad zurück (Fetch auf dem alten
  Handle): Die Uhr antwortet mit derselben Struktur, `utcTime` läuft und
  stimmt auf die Sekunde mit dem Handy überein. In den Füllbytes hinter
  `dstActive` stehen bei der Uhr drei feste Bytes ungleich null.
- `/Settings/General/AutomaticTimeZoneSync` liefert einen Wahrheitswert
  (hier wahr), `/Settings/User/Time/LocalTime/Offset` ein int16 mit dem
  Versatz der Ortszeit in Minuten (hier gleich `utcOffset`).
- **[ANNAHME]** `utcOffset` ist der Versatz der Normalzeit und `dstOffset`
  der in der Sommerzeit, `dstActive` schaltet zwischen beiden. Dazu passen
  die Namen und die Werte im Winter; was die App in der Sommerzeit oder in
  einer Zone ohne Sommerzeit schreibt, ist nicht mitgeschnitten.
- Wie falsch die Uhr vor dem Stellen ging, zeigt der Mitschnitt nicht: Die
  App liest die Zeit vorher nicht.

### 13.5 GPS-Hilfsdaten: `/Device/GNSS/ExtendedEphemerisData/...`

Der Schritt heißt in der Suunto-App "Optimizing GPS performance". Der Ablauf
deckt sich mit dem, was die Referenz an ihrer 9 Baro gesehen hat:

```
GET .../Date, Fetch       -> Text "N/A" (veraltet oder leer)
GET /Device/GNSS/NavigationSystem, Fetch
GET .../Format, Fetch     -> Aufzählung, Wert 2
GET .../Upload/0          -> 200
PUT ohne Parameter        -> 100
PUT x 145, je ein Stück   -> 100, das letzte 200
GET .../Load              -> 200
PUT ohne Parameter        -> 202
```

- Die Stücke sind Bytefelder wie in 13.3, 453 Byte je Stück, das letzte 304;
  zusammen 65536 Byte in 35 s. Die letzten 1621 Byte sind null.
- In der zweiten Sitzung meldet `.../Date` das Datum des Tages in der Form
  `JJJJ-MM-TTT00:00:00Z`, und die App schreibt nichts mehr.
- **Quelle [Ref-belegt, selbst geprüft]:** Laut Referenz lädt die App die
  Datei für Format 2 von
  `https://devices.suunto-operations.com/devices/gpsorbit/sony`; der Server
  verlangt weder Konto noch Schlüssel. Am selben Tag ohne Schlüssel geladen,
  ist die Datei **bytegleich** mit dem, was die App auf die Uhr geschrieben
  hat (65536 Byte, `Last-Modified` kurz nach Mitternacht UTC). Die App reicht
  sie also unverändert weiter.
- Die Referenz sah im September 61440 Byte: Die Länge ist nicht fest und
  steht in jedem Stück.
- Offen: ab welchem Alter die App neu lädt. Gesehen sind nur "N/A" (lädt) und
  das Datum von heute (lädt nicht).

### 13.6 Schlaf: `/Daily/Sleep/Timeline/Data`

```
GET /Daily/Sleep/Timeline/Data (Verb 1)       -> 200
Fetch: int64 1514764800000, Text "mdsSlp.sbm" -> 201 nach 1,5 s
GET /Dev/FileSystem/Stream (Verb 3)           -> 200
Fetch: Text "mdsSlp.sbm", int32 Offset        -> 100, je 451 Byte als Bytefeld
  ... Offset jeweils um 451 weiter ...        -> 200 beim letzten Stück
GET /Dev/FileSystem/FileDelete (Verb 3)       -> 200
PUT: Text "mdsSlp.sbm"                        -> 200
```

- Der int64 ist ein Zeitpunkt in Millisekunden (Anfang 2018): "alles, was
  neuer ist". Die Uhr schreibt daraufhin eine Datei in ihren Speicher, die App
  liest sie in 94 Antworten (42 kB in 14 s) und löscht sie wieder. Jede
  Antwort zählt nur ihr eigenes Stück; die Gesamtlänge erfährt die App erst
  durch den Status 200.
- Die Datei beginnt mit `SBEM0102`. Sie liegt lokal in captures/; ihr Aufbau
  steht in 13.8.
- Kein Handle wird freigegeben, weder der der Schlaf-Ressource noch die beiden
  unter `/Dev/FileSystem`. Vor dem ersten Lesen und vor dem PUT fragt die
  Suunto-App `/Meta/Hash` und die Typbeschreibungen ab (Verb 3, eigene
  Anfragenummern ab 1).
- Für uns heißt das: Schlaf lesen geht nur mit einem Fetch, der die Uhr eine
  Datei anlegen lässt, und einem PUT, der sie löscht. Beides ist ein
  Schreibzugriff im Sinn der Projektregeln; der Nutzer hat ihn am 2026-12-24
  erlaubt. Was PolkuSync daraus macht: 13.8.


### 13.7 Was PolkuSync daraus macht (2026-12-24) – Uhrzeit und GPS-Upload an der Uhr gelaufen

Beides nur in Kotlin (core/WatchClock.kt, core/Gnss.kt, app/GnssFile.kt), beides
nach allem Lesen am Ende des Abrufs, beides abschaltbar (Einstellungen > "Auf
die Uhr schreiben") und nie im Prüfabruf.

**Uhrzeit.** GET (Verb 1) auf `/Settings/General/TimeZoneInfo`, Wert lesen, PUT,
Wert noch einmal lesen; kein Release, wie bei der Suunto-App.

- Das Lesen davor ist eine eigene Sicherung: Geschrieben wird nur, wenn die Uhr
  ihren Wert mit dem Typcode `0x3510` und im Aufbau von 13.4 meldet. Nebenbei
  sagt es, wie falsch die Uhr ging; das steht im Ergebnis des Abrufs.
- Der Encoder ist gegen den Mitschnitt geprüft (lokaler Test,
  `WatchWriteTest`): Aus Zeitpunkt und Zone der beiden PUTs der Suunto-App
  entstehen dieselben Bytes, die Umstellzeitpunkte eingeschlossen.
- Gestellt wird nur in Zonen mit Sommerzeit. Mitgeschnitten ist die
  Normalzeit. **[ANNAHME, vom Nutzer am 2026-12-24 freigegeben]** In der
  Sommerzeit schreibt die App denselben Aufbau mit `dstActive` wahr und sonst
  gleichen Feldern. Zur Kontrolle liest sie nach jedem Stellen
  `/Settings/User/Time/LocalTime/Offset` (nur GET, Fetch, Release) und meldet,
  wenn die Uhr mit einem anderen Versatz rechnet als das Handy.
- In Zonen ohne Sommerzeit oder mit anderem Rhythmus schreibt die App nicht
  und sagt es: Dort wäre schon der Aufbau (leere Liste) geraten.

**GPS-Hilfsdaten.** `.../Date` und `.../Format` lesen (mit Release); nur bei
Format 2 und veraltetem Stand die Datei laden und schreiben, Ablauf wie in 13.5;
danach `.../Date` noch einmal lesen.

- **[ANNAHME]** "Veraltet" heißt hier "N/A" oder älter als drei Tage. Die
  Schwelle der Suunto-App ist nicht bekannt.
- Die Datei geht nur auf die Uhr, wenn sie so beginnt wie die mitgeschnittene
  und zwischen 16 und 256 kB groß ist. Eine geladene Datei wird sechs Stunden
  wiederverwendet.
- Der Encoder ist gegen den Mitschnitt geprüft: Alle 146 PUTs der Suunto-App
  entstehen bytegleich aus der Datei.
- Jede unerwartete Antwort bricht ab. Was die Uhr mit einem halben Upload
  macht, ist nicht bekannt.

**Suunto-App und PolkuSync zugleich.** Solange die Uhr in der Suunto-App
eingerichtet ist, verbindet sich die Suunto-App von selbst mit ihr, auch nach
`am force-stop`: Android führt sie als Begleit-App der Uhr und startet sie
binnen Sekunden neu. Beide Apps teilten sich dann dieselbe Verbindung, und
jede sähe die Antworten der anderen. Vor einem Abruf mit PolkuSync muss die
Suunto-App die Uhr deshalb hergeben (Uhr in der Suunto-App entfernen oder der
Suunto-App die Berechtigung "Geräte in der Nähe" nehmen). Am 2026-12-24 hat
der Nutzer ihr die Berechtigung genommen: PolkuSync kam danach ohne neue
Kopplung an die Uhr, und im Protokoll des Abrufs steht kein fremder Rahmen.

**Erster GPS-Upload mit PolkuSync (2026-12-24, abends, von Hand ausgelöst).**
Vorher nannte `.../Date` den laufenden Tag. Alle 146 PUTs auf `Upload/0`
wurden beantwortet wie im Mitschnitt (145-mal 100, dann 200), `Load` mit 202;
die gesendeten Nutzdaten sind bytegleich mit der Datei, 65536 Byte in 34 s.
0,3 s nach dem 202 meldete `.../Date` "N/A". **[ANNAHME]** 202 heißt
"angenommen", und die Uhr nennt das Datum erst, wenn sie die Datei verarbeitet
hat; die Suunto-App fragt im Mitschnitt direkt danach nicht nach. Beim
nächsten Abruf, 28 Minuten später, stand wieder das Datum des Tages da, ohne
weiteres Schreiben: Die Uhr hat die Datei also übernommen. Wie lange sie dafür
braucht, ist nicht gemessen, ebenso wenig, ob der GPS-Fix schneller kommt.
PolkuSync fragt seitdem bis zu 60 s lang alle 5 s
nach und liest den Stand auch dann, wenn das Erneuern ausgeschaltet ist.

**Erster Lauf an der Uhr (2026-12-24, Debug-Fassung auf dem Testhandy).**
Ein Abruf ohne neue Workouts, 4,4 s vom Verbinden bis zum Ende:

- Uhrzeit: GET -> 200, der Wert kommt im Aufbau von 13.4 (Typcode `0x3510`,
  `0x24`, zwei Byte, Struktur). Die Uhr ging 1 s nach. PUT -> Antwort vom Typ
  `0x07` mit Status 200 nach 0,8 s. Das zweite Lesen liefert Zeit, Versätze,
  Umstellzeiten und Zonennamen wie geschrieben. Die Füllbytes hinter
  `dstActive` sind bei jedem Lesen andere; die Uhr putzt sie nicht.
  **Das Schreiben wirkt also auch ohne die Typ-Abfragen, die die Suunto-App
  davor sendet.**
- Über sechs Abrufe liegt die gemeldete Zeit 1 bis 2,5 s hinter dem Handy,
  gleich nach dem Stellen genauso wie Minuten bis Stunden später. Das ist also
  kein Nachgehen, sondern Übertragung und ganze Sekunden (Annahme).
- `/Settings/User/Time/LocalTime/Offset`: Typcode `0x0004`, dann der Versatz
  als int16 in Minuten; gleich dem des Handys.
- GPS-Hilfsdaten: `.../Date` nannte den laufenden Tag, `.../Format` 2. Nichts
  geladen, nichts geschrieben. Der Upload selbst lief erst am
  Abend (nächster Absatz).
- Gleich nach dem Handshake schickt die Uhr von sich aus ein GET (Typ `0x0a`)
  auf einen Pfad unter `/Media/Notification/...`, seit sie wieder in der
  Suunto-App eingerichtet ist. PolkuSync vermerkt es und antwortet nicht; eine
  Folge war nicht zu sehen.
- Noch nicht geprüft: das Stellen einer Uhr, die wirklich falsch geht, die
  Sommerzeit, und eine Zone ohne Sommerzeit (dort schreibt die App nicht).

### 13.8 Die Schlafdatei der 9 Baro und was PolkuSync damit macht (2026-12-24) – einmal an der Uhr gelaufen

**Aufbau.** `SBEM0102`, danach Chunks `[id:u8][Länge:u8][Wert]` wie im Workout,
aber ohne Descriptor-Tabelle: Die ids stehen fest. Die Referenz hat sie an
einer Race bestimmt (`src/ble/sleepdecoder.*`, dort gegen die Suunto-Cloud
geprüft). Die Datei der 9 Baro enthält nur einen Teil davon und dazu einen
Chunk, den die Referenz nicht nennt (id 1):

| id | Typ | Bedeutung |
|---|---|---|
| 14 | uint64 | Zeit des Eintrags, Mikrosekunden seit 1970; jeder Eintrag beginnt damit |
| 13 | Text | `suunto-247-sleep-<Seriennummer>` |
| 1 | uint8 | Marke: 0 = ein Schlafabschnitt beginnt, 1 = er endet **[ANNAHME]** |
| 2 | uint64 | Beginn des Abschnitts, gleich der Zeit des Eintrags |
| 3 | float32 | Dauer in Sekunden, ganzzahlig |
| 4 | float32 | laut Referenz die Einschlafzeit; hier immer 0 |
| 5 | uint8 | Güte in Prozent, 255 = kein Wert |
| 6 | float32 | Tiefschlaf in Sekunden |
| 7 | float32 | niedrigster Puls in Hertz, 0 = kein Wert |
| 8 | float32 | mittlerer Puls in Hertz; der Chunk fehlt, wenn kein Puls gemessen wurde |

- Je Schlafabschnitt drei Einträge, in dieser Reihenfolge und zeitlich
  aufsteigend: `14, 13, 1=0` (Beginn), `14, 13, 1=1` (Ende),
  `14, 13, 2, 3, 4, 5, 6, 7[, 8]` (Zusammenfassung mit der Zeit des Beginns).
  Die Dauer ist die Spanne der beiden Marken, auf ganze Sekunden aufgerundet.
- Eine Nacht besteht oft aus mehreren Abschnitten mit Lücken von Minuten bis
  Stunden dazwischen. **[ANNAHME]** Die Uhr beginnt nach einer Wachphase einen
  neuen Abschnitt.
- Schlafphasen (die ids 25 bis 27 der Race), Leicht- und REM-Schlaf, HRV und
  SpO2 kommen nicht vor.
- **[ANNAHME]** Die Zeiten sind Weltzeit, wie in der Referenz. Dafür spricht
  die eigene Datei: Einschlafen und Aufwachen sind in den Sommermonaten beide
  um rund eine Stunde früher gestempelt als im Winter.
- Fehlt der Puls (id 8), fehlt immer auch die Güte; umgekehrt nicht.
- Die Uhr hält den Schlaf weit länger als die Tagesaktivität: Die Datei der
  Testuhr reichte mehr als ein Jahr zurück.
- Mit der Anzeige der Uhr oder der Suunto-App ist noch keine dieser Zahlen
  verglichen.

**Abruf** (core/SleepSync.kt). Der Ablauf von 13.6, Rahmen für Rahmen; nur die
Abfragen von `/Meta/Hash` und der Typbeschreibungen fehlen. Geprüft gegen den
Mitschnitt (lokaler Test, `SleepTest`): die Parameter der Anfrage, die beiden
Anmeldungen mit Verb 3, alle 94 Leseanfragen und das PUT sind bytegleich.

- Der Zeitstempel ist immer der der Suunto-App (Anfang 2018): Die Uhr liefert
  jedes Mal alles. **[ANNAHME]** Ein späterer Wert würde die Datei kürzen
  (laut Referenz "neuer als"); nicht probiert, und gegen falsch gestempelte
  Nächte wäre er anfällig.
- Dateiname und die beiden Pfade unter `/Dev/FileSystem` stehen im Code fest.
- Sobald die Uhr das Anlegen mit 201 bestätigt hat, wird am Ende gelöscht,
  auch wenn das Lesen scheitert oder der Abruf abgebrochen wird. Kennt die Uhr
  den Pfad nicht oder antwortet sie nicht mit 201, wird nichts gelesen und
  nichts gelöscht.
- Ob das PUT ohne die Typ-Abfragen wirkt, war offen: Für die Uhrzeit tut es
  das (13.7); die Referenz berichtet aber von Schreibzugriffen auf
  `/Dev/FileSystem/Stream`, die ohne sie mit 200 beantwortet wurden und nichts
  bewirkten. Deshalb sendet die App beim ersten gelungenen Abruf nach dem
  Löschen einmal dieselbe Leseanfrage wie zuvor (Offset 0) und hält den Status
  fest: 100 oder 200 hieße, die Datei ist noch da. Das ist die einzige
  Anfrage, die die Suunto-App so nicht sendet; sie liest nur.
- **Erster Lauf an der Testuhr (2026-12-24, nachmittags) – beobachtet.** Die
  Uhr bestätigte das Anlegen nach rund 4 s mit 201; die Datei kam in 94
  Stücken in rund 20 s und ist bytegleich mit der, die die Suunto-App am
  selben Tag gelesen hat. Das PUT auf `/Dev/FileSystem/FileDelete` wurde mit
  200 beantwortet, die Leseanfrage danach mit 404: **Das Löschen wirkt ohne
  die Typ-Abfragen.** Kein Rahmen ging verloren.
- Im Ablauf steht der Schlaf nach Tagesaktivität und Ressourcen und vor
  Uhrzeit und GPS-Hilfsdaten; nie im Prüfabruf; abschaltbar.

**Auswertung** (core/Sleep.kt, nur Kotlin). Gespeichert werden die Einträge der
Uhr unverändert, je Beginn ein Abschnitt, als Datei im Format der Uhr
(files/health/sleep.sbm). Eigene Rechnungen der App, nicht Zahlen der Uhr:

- Eine Nacht sind alle Abschnitte, die zwischen 12 Uhr mittags und 12 Uhr des
  Folgetags beginnen (Zeitzone des Handys); sie zählt zu dem Tag, an dem sie
  endet.
- Schlaf und Tiefschlaf der Nacht sind die Summen der Abschnitte, "wach
  dazwischen" sind die Lücken, Güte und mittlerer Puls sind nach Dauer
  gewichtet. Was die Uhr selbst für eine Nacht mit mehreren Abschnitten
  anzeigt, ist nicht bekannt.
- Regelmäßigkeit: Mittel und Streuung von Einschlafen und Aufwachen über die
  gezeigten Nächte.
- In der Datei der Testuhr beginnt kein Abschnitt zwischen 12 und 21 Uhr, und
  keine Nacht spannt mehr als 12 Stunden. **[ANNAHME]** Die Uhr erfasst Schlaf
  nur um die an ihr eingestellte Schlafenszeit herum; ein Nickerchen am
  Nachmittag käme sonst zur folgenden Nacht und zählte bis zum Abend als
  "wach dazwischen".

## 14. Konto-Export der Suunto-App (2026-12-24)

Der Weg, auf dem die ganze Historie aus der Suunto-App kommt (Abschnitt 10,
"was von außen lesbar ist"). Der Nutzer fordert den Export in der Suunto-App
selbst an und bekommt per E-Mail einen Link auf ein ZIP; PolkuSync liest
dieses Archiv als Datei und geht dafür nicht ins Netz. Alles hier ist an
**einem** echten Archiv gelesen (ein Konto, eine Uhr: Suunto 9 Baro, mehrere
Jahre). Das Archiv bleibt lokal in captures/ und wird nie veröffentlicht.
**[ANNAHME]** Andere Konten, andere Uhren und ältere oder neuere Fassungen
des Exports sehen gleich aus; belegt ist das nicht. Der Import zählt deshalb
alles, was er nicht kennt, und meldet es.

### 14.1 Aufbau des Archivs – beobachtet

| Ordner | Inhalt |
|---|---|
| `workouts/` | je Workout eine FIT- und eine GPX-Datei gleichen Namens: `JJJJ-MM-TT_HH.MM.SS-<sportart>`, die Zeit ist der Start in UTC |
| `activity/` | Tagesaktivität, je Monat eine `.ndjson`-Datei |
| `recovery/` | Ressourcen, ebenso |
| `sleep/` | Schlaf, ebenso |
| `routes/` | geplante Routen als GPX (creator "Sports Tracker") |
| `images/` | Bilder als JPG, ohne EXIF |
| `user/`, `comments/`, `reactions/` | Kontodaten und Soziales als JSON |

Ältere Monate der Zeitreihen tragen den Namenszusatz `-legacy`; ihr Aufbau
ist derselbe. Jede Zeile einer `.ndjson`-Datei ist ein JSON-Objekt:

    {"timestamp": "<ISO-Zeit mit Versatz>", "entryData": {<Name>: <Zahl>, ...}}

| Reihe | Felder in `entryData` | entspricht an der Uhr (Abschnitte 11 und 13.8) |
|---|---|---|
| activity | `stepCount`, `energyConsumption` (Joule), `hr` (Hz) | 10-Minuten-Block: Schritte, Energie, Puls |
| recovery | `balance` (0 bis 1), `stressState` | Ressourcen-Satz: Stand in Prozent, Zustand |
| sleep | `duration`, `deepSleepDuration` (Sekunden), `quality`, `hrAvg`, `hrMin` (Hz) | Schlafabschnitt; `timestamp` ist der Beginn |

### 14.2 Abgleich mit dem Bestand der Uhr – beobachtet

Verglichen mit dem, was PolkuSync am selben Tag von der Uhr gelesen hatte
(der Zeitraum, den beide abdecken):

- **Tagesaktivität:** In jedem gemeinsamen Block sind Schritte, Energie
  (als float32 in Joule) und Zeit (auf 1 s) gleich. `hr` steht genau dann in
  der Zeile, wenn Byte 16 des Blocks 1 ist, und fehlt sonst; `hr` mal 60 ist
  Byte 17. Das bestätigt die Deutung von Byte 16 aus Abschnitt 11 von einer
  zweiten Seite. Blöcke ohne Schritte und ohne Pulsmessung lässt der Export
  weg.
- **Ressourcen:** alle gemeinsamen Werte gleich (`balance` mal 100 ist das
  Byte der Uhr).
- **Schlaf:** Jeder Abschnitt der Uhr steht im Export, der Beginn auf die
  Millisekunde gleich; Dauer, Tiefschlaf, Güte und mittlerer Puls gleich.
  `hrMin` 0 im Export heißt "kein Wert".
- **Workouts:** Für die beiden Workouts, die roh von der Uhr vorliegen,
  enthält die FIT-Datei des Exports dieselben Positionen, Punkt für Punkt;
  der Start weicht höchstens 1 s ab. Die FIT-Dateien nennen das Uhrenmodell,
  aber keine Seriennummer.

Der Export ist also dieselbe Messung wie die der Uhr, nicht eine
nachbearbeitete. Deshalb lässt er sich in die Satzformate der Uhr
zurückschreiben (14.4).

### 14.3 Eigenheiten – beobachtet

- **Doppelte Zeilen.** Schlafabschnitte stehen teils mehrfach im Archiv
  (gleicher Beginn, gleicher Inhalt), bei der Tagesaktivität kam eine
  genau doppelte Zeile vor.
- **Teilblöcke.** Wenige Zeilen der Tagesaktivität liegen mehr als eine
  Minute neben dem 10-Minuten-Raster; dann fallen zwei Zeilen in dieselbe
  Zelle. **[ANNAHME]** Es sind zwei Teile desselben Blocks (etwa um einen
  Neustart oder eine Zeitkorrektur der Uhr herum), ihre Schritte und ihre
  Energie gehören addiert.
- **FIT ohne Messreihen.** Bei einigen der ältesten Workouts enthält die
  FIT-Datei nur die Zusammenfassung (Session, keine Records). Der Track
  dieser Workouts steht nur in der GPX-Datei daneben: Position, Zeit, Höhe
  und Puls.
- **GPX-Zwillinge.** Sonst wiederholt die GPX-Datei die FIT-Datei, aber
  umgerechnet: ein Punkt je Sekunde, Positionen dazwischen gehalten, einzelne
  Punkte nicht in zeitlicher Folge. Bei Workouts ohne GPS stehen dort nur
  Punkte auf (0, 0). Die FIT-Datei ist die bessere Quelle, wo sie Messreihen
  hat.
- **Bilder.** Ohne EXIF und ohne Verweis auf ein Workout; nur der Dateiname
  trägt eine Zeit. Fast jedes Bild liegt doppelt im Archiv (Inhalt gleich,
  Name mit angehängter Nummer). Die meisten Zeiten sind plausibel, oft
  Stunden nach dem Workout, also eher die des Hochladens. Namen im Januar
  1970 sind Sekunden, die als Millisekunden gelesen wurden: mal 1000 ergibt
  die echte Zeit auf rund eine Viertelstunde genau. Einzelne Zeiten weit in
  der Zukunft lassen sich nicht zurückrechnen. **[ANNAHME]** Die Zeit ist
  UTC.
- **Entwicklerfelder.** Die FIT-Dateien tragen Zusatzfelder der Suunto-App
  (Beschreibung, Gefühl, Erholungszeit, EPOC, VO2max, Zonengrenzen). Sie
  bleiben in der gespeicherten Datei erhalten, werden aber noch nicht
  gezeigt.

### 14.4 Was PolkuSync daraus macht (2026-12-24) – im Emulator am echten Archiv gelaufen

Code: core/SuuntoExport.kt (Zeitreihen), core/GpxTrack.kt (GPX-Leser),
app/Importer.kt (Archiv), app/HealthStore.kt und app/Library.kt (Ablage).
Aufruf wie jeder Import: Dateiauswahl, "Öffnen mit" oder "Teilen".

- **Workouts:** Jede FIT-Datei wird unverändert unter files/imports
  abgelegt, wie bei jedem FIT-Import. Duplikate erkennt die App am Inhalt
  (Prüfsumme) und am Start (auf 2 s); ein Workout, das auch roh von der Uhr
  da ist, wird nicht doppelt gezeigt.
- **Track aus GPX:** Hat eine FIT-Datei keine Messreihen und liegt im Archiv
  eine GPX-Datei gleichen Namens, wird diese unverändert daneben abgelegt
  (`<Kennung>.gpx`) und beim Öffnen dazugelesen: Punkte nach Zeit sortiert,
  nie (0, 0), eine Position nur dort, wo sie sich ändert. Die Kennzahlen
  bleiben die der FIT-Datei; eine fehlende Distanz wird aus dem Track
  gerechnet und als gerechnet gekennzeichnet. GPX-Dateien zu FIT-Dateien mit
  Messreihen werden nicht gebraucht.
- **Zeitreihen:** Jede Zeile wird in den Satz geschrieben, in dem auch die
  Uhr sie liefert (40-Byte-Block, 8-Byte-Satz, Eintrag der Schlafdatei), und
  zwar nur, wenn das ohne Verlust geht: Zahlen, die im Satz nicht genau
  Platz hätten, werden abgelehnt und gezählt, nicht gerundet. Genau doppelte
  Zeilen fallen weg; Teilblöcke einer Zelle werden addiert (Zeit und Puls
  von der Zeile, die dem Raster am nächsten liegt). Unbekannte Felder werden
  genannt. Am echten Archiv: keine Zeile abgelehnt, keine unlesbar, kein
  unbekanntes Feld.
- **Ablage getrennt:** Importierte Sätze liegen neben denen der Uhr, in
  denselben Formaten (files/health/activity-import.rec, recovery-import.rec,
  sleep-import.sbm). Gezeigt wird beides zusammen; wo es zu einem Block,
  einem Wert oder einem Schlafbeginn beides gibt, gilt der Satz der Uhr. Der
  Abruf richtet sich nur nach dem Bestand der Uhr: Importierte Daten
  verschieben nicht, ab wann gelesen wird.
- **Bericht:** Am Ende steht, was im Archiv lag und was davon neu war, was
  doppelt war, was addiert wurde und was nicht mitkam.
- **Fotos (seit dem Abend des 2026-12-24):** Jedes Bild einmal, unverändert.
  Ein Foto wird sofort zugeordnet, wenn es während eines Workouts entstand
  (eine Viertelstunde Spielraum) oder danach am selben Tag und es dort nur
  dieses eine Workout gab. Nur vorgeschlagen werden: das letzte von mehreren
  am selben Tag, ein späteres am selben Tag, eines aus den 36 Stunden davor.
  Alles andere ordnet der Nutzer zu (core/Photos.kt, app/PhotoStore.kt).
- **Routen:** unverändert aufgehoben (files/routes), noch nicht gezeigt.
- **Noch nicht übernommen:** Kontodaten, Kommentare und Reaktionen. Die
  Entwicklerfelder bleiben in den FIT-Dateien und werden noch nicht gezeigt.
  Ein weiterer Import desselben Archivs verdoppelt nichts.

**Geprüft:** Tests mit erfundenen Daten (core/SuuntoExportTest.kt) und ein
Test, der das lokale Archiv ganz umwandelt (ohne Archiv übersprungen). Im
Emulator mit dem Bestand der Uhr und dem echten Archiv: Der erste Import
nahm alle Workouts auf, erkannte die beiden auch roh vorhandenen als schon
da und meldete bei den Zeitreihen genau die Überschneidung mit dem Bestand
der Uhr als "nicht neu"; derselbe Import ein zweites Mal brachte nichts
Neues. Eines der Workouts mit Track aus GPX in der Detailansicht angesehen
(Karte, Höhe, Puls). **Am Handy noch nicht gelaufen.** Nicht geprüft: ob die
Zahl der Workouts im Archiv mit der in der Suunto-App übereinstimmt; die
Gesundheitsansicht über Jahre (nur der Tag und die Wochentage angesehen);
wie lange das Nachschlagen der Ortsnamen nach einem so großen Import dauert
(je Stelle eine Anfrage, höchstens alle 2,5 s).
