# Funktionsumfang: Suunto-App vs. eigenes Tool (Suunto 9 Baro)

Stand 2026-12-23. Anlass war die Überlegung, die Suunto-App ganz zu
ersetzen.

**Entscheidung (2026-12-23):** Im Umfang sind nur Exporte der eigenen
Daten von der Uhr. Nicht im Umfang: alles aus Teil B (Schreiben auf die Uhr),
Teil D (Cloud/Partner, Heatmaps) und Firmware-Updates. Einzige denkbare
Ausnahme beim Schreiben wäre eine Abhol-Bestätigung gegen einen volllaufenden
Uhrenspeicher; nach heutigem Wissen ist sie nicht nötig (protocol-notes.md,
Abschnitt 5.5). Die Tabellen unten bleiben als Nachschlagewerk stehen.

Quellen:
- Suunto-App-FAQ und Suunto-9-Handbuch (suunto.com, gelesen 2026-12-23; der
  mittlere Teil des Handbuchs lag nur als Zusammenfassung vor)
- Referenzprojekt `ref/harbour-suuntosync` (README, docs/)
- eigene Befunde (docs/protocol-notes.md, Abschnitt 8)

Status:
- **läuft** = bei uns gebaut und an der Testuhr geprüft
- **Ref-9Baro** = im Referenzprojekt an einer 9 Baro bestätigt, bei uns nicht gebaut
- **Ref** = im Referenzprojekt gelöst, aber nur an anderer Uhr (Race) belegt
- **offen** = Protokoll unbekannt; braucht Mitschnitt der Original-App (HCI-Snoop)
- **lokal** = braucht die Uhr nicht, reine App-Funktion

"Schreibt" = braucht Writes auf die Uhr (PUT). Das ist nach heutiger Regel in
CLAUDE.md nicht erlaubt und muss pro Funktion bewusst freigegeben werden.

## A. Uhr → App (lesen)

| Funktion | Status | Bemerkung |
|---|---|---|
| Workouts holen (Logbuch, Rohdaten) | **läuft** | `suunto list`, `suunto pull` |
| Workout dekodieren (Track, Puls, Höhe, Temperatur, Kennzahlen) | **läuft** | `suunto info`; Kennzahlen stimmen mit der App überein |
| GPX-Export | **läuft** | `suunto export`, `suunto sync` |
| FIT-Export | **läuft** | `suunto export`, `suunto sync`; mit dem Garmin-FIT-SDK-Decoder geprüft |
| Inkrementeller Abruf | **läuft** | `suunto sync` holt nur, was in captures/ fehlt |
| Runden, Pausen, Intervalle | teilweise | Pausen dekodiert; Runden/Intervalle liegen als Ereignisse vor, nicht ausgewertet. Die 1-km-Runden der App sind von der App berechnet, nicht von der Uhr |
| Tagesaktivität (Schritte, Kalorien, Puls in 10-min-Blöcken) | **läuft** | `/Activity/TrendData`; Android-App, erster Abruf an der Uhr am 2026-12-24. Zahlen noch nicht mit der Uhr verglichen |
| Schlaf | **gebaut, an der Uhr ungetestet** | Die Uhr rendert auf Anfrage eine Datei, die gelesen und wieder gelöscht wird (das Löschen ist ein Write; vom Nutzer am 2026-12-24 erlaubt). Ablauf und Aufbau der Datei aus dem Mitschnitt der Suunto-App an der Testuhr (Notizen 13.6, 13.8). Die 9 Baro meldet Dauer, Tiefschlaf, Güte und Puls je Schlafabschnitt, keine Schlafphasen |
| Erholung (Ressourcen) | **läuft** | `/Activity/Moments/Sync/Data`; die Testuhr liefert Werte (2026-12-24), die 9 Baro der Referenz lieferte keine |
| Akkustand | offen | Standard-Battery-Service ist in der GATT-Tabelle sichtbar, nicht gelesen |
| Uhr-Infos (Firmware, Seriennummer, Modell) | **läuft** | stehen in der Descriptor-Tabelle |

## B. App → Uhr (schreibt)

| Funktion | Status | Bemerkung |
|---|---|---|
| Benachrichtigungen (Anrufe, Nachrichten) | Ref-9Baro | Schreibt. Die 9 Baro braucht ein eigenes Profil und `/Settings/Ble/AncsEnabled = 1`. Auf Android zusätzlich ein Notification-Listener |
| GPS-Assistenzdaten (schneller Fix) | **gebaut, an der Uhr ungetestet** | Vom Nutzer am 2026-12-24 gewünscht, samt Schreibzugriff und Netzzugriff. Die App fragt die Uhr nach dem Stand, lädt bei veralteten Daten die Datei vom Suunto-Server (ohne Konto) und schreibt sie in 453-Byte-Stücken auf die Uhr, wie die Suunto-App im Mitschnitt (Notizen 13.5, 13.7) |
| Einzelne Einstellungen lesen/schreiben | Ref-9Baro | Schreibt. Nur einzelne Pfade bekannt (z. B. AncsEnabled, Wochenbeginn) |
| Uhrzeit, Datum, Zeitzone | **gebaut, an der Uhr einmal gelaufen** | Vom Nutzer am 2026-12-24 gewünscht. Ein PUT auf `/Settings/General/TimeZoneInfo`, bytegleich mit dem der Suunto-App im Mitschnitt (Notizen 13.4, 13.7). Nur für Zonen mit Sommerzeit; gelaufen ist die Normalzeit, die Sommerzeit ist freigegeben und ungetestet |
| Routen auf die Uhr | offen | Kein Pfad, kein Mitschnitt in der Referenz |
| POIs auf die Uhr (max. 250) | offen | wie Routen |
| Sportmodi anpassen (Datenfelder, Layout) | offen | Pfade `/SportMode2/...` stehen in der App, Protokoll nicht entschlüsselt |
| SuuntoPlus-Sport-Apps | Ref | An der Race gelöst; der Katalog kommt aus der Suunto-Cloud. Ob die 9 Baro (Firmware 2.26.8) das so unterstützt: ungeprüft |
| Mediensteuerung (Uhr steuert Handy-Musik) | offen | Die Uhr fragt das Handy direkt nach dem Handshake (`/Media/...`); in keinem Projekt umgesetzt. Umgekehrte Richtung des Protokolls |
| Schnellantworten auf Nachrichten (Android) | offen | |
| Firmware-Update | bewusst nicht | Läuft offiziell über SuuntoLink am Rechner per Kabel, nicht über die App. Höchstes Risiko, Empfehlung: nie selbst bauen |

## C. Reine App-Funktionen (ohne Uhr)

| Funktion | Status | Bemerkung |
|---|---|---|
| Trainingstagebuch, Statistik, Verlauf | lokal | Daten haben wir vollständig; ist "nur" App-Arbeit |
| Diagramme (Puls, Tempo, Höhe über Zeit) | lokal | Messreihen sind dekodiert |
| Karte mit Track | lokal | braucht Kartenquelle (z. B. OpenStreetMap-basiert) – Kartenkacheln kommen aus dem Netz oder aus Offline-Paketen |
| Routenplanung, GPX-Import | lokal | Planung braucht Routing-Daten; Import ist einfach. Nützt erst, wenn "Routen auf die Uhr" gelöst ist |
| Export GPX/FIT | **läuft** | siehe A |
| Trainingsbelastung (CTL/ATL/TSB), Bestleistungen | lokal | Die Referenz rechnet das selbst aus den Workouts |

## D. Cloud- und Partnerfunktionen

Diese Funktionen bestehen aus fremden Daten oder fremden Diensten und lassen
sich ohne Cloud nicht nachbauen, höchstens ersetzen oder weglassen:

- Heatmaps, beliebte Routen und Startpunkte (Daten der Suunto-Community)
- Feed, Follower, Teilen per Link
- Partner-Sync (Strava, komoot, TrainingPeaks). Ersatz: GPX/FIT-Datei selbst
  hochladen oder direkt an die Partner-API (wäre wieder ein Cloud-Aufruf)
- SuuntoPlus-Store (Katalog liegt in der Suunto-Cloud)
- Konto, Movescount-Import

## E. Nur an der Uhr einstellbar (laut Handbuch)

Maximal-/Ruhepuls, Pulszonen, Kompass, Sensoren/PODs, Schlafeinstellungen,
Höhenreferenz, Sturmalarm, Logbuch ansehen/löschen. Dafür braucht es keine App.

## Einordnung

1. **Der Lesepfad ist gelöst.** Workouts kommen vollständig und korrekt von der
   Uhr. Das war das ursprüngliche Ziel.
2. **Fast alles Weitere schreibt auf die Uhr.** Für Benachrichtigungen,
   GPS-Assistenzdaten und Einstellungen gibt es an der 9 Baro belegte Vorlagen
   in der Referenz. Für Routen, POIs, Sportmodi und Zeit gibt es nichts; dort
   hilft nur ein HCI-Snoop-Mitschnitt der Original-App auf dem Android-Handy,
   während man genau diese Funktion einmal benutzt.
3. **"Alles, was die App kann" ist ohne Cloud nicht ganz erreichbar** (Teil D).
   Realistisch ist: alles, was zwischen Uhr und Handy passiert, plus lokale
   Auswertung.
4. **Die eigentliche App ist Phase 2 (Android).** Benachrichtigungen,
   Mediensteuerung und Hintergrund-Sync gehen nur dort. Der Mac bleibt das
   Labor für das Protokoll.

Nach der Entscheidung oben ist der Mac-Teil fertig (FIT-Export und
inkrementeller Abruf laufen seit 2026-12-23). Die Android-App (`android/`) ist mit dem Abruf an der Uhr getestet. Seit dem
Abend des 2026-12-23 zeigt sie die Workouts auch an (Übersicht, Karte,
Diagramme, Statistiken), importiert FIT-Dateien und holt im Hintergrund ab.
Dazu kommen Exporte in acht Formaten mit Ausschnitt, Privatzone, Vereinfachen
und Markern, der Tour-Export über mehrere Tage und Namen je Etappe (Ortsnamen
von Start und Ziel, eigener Name). Routenplanung ist zurückgestellt.
Dieser Teil ist erst im Emulator geprüft. Seit 2026-12-24 zählen Tagesaktivität,
Erholung und Schlaf zum Umfang (Reiter "Gesundheit" der App). Schlaf lesen
braucht einen Schreibzugriff (die Datei, die die Uhr dafür anlegt, wird danach
gelöscht); der Weg ist seit dem Mitschnitt bekannt und gebaut.
