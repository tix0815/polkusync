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
  Ziel ins Netz (Rückwärtssuche bei Nominatim/OpenStreetMap, abschaltbar),
  seit 2026-12-24 dazu für die GPS-Hilfsdaten und seit 2026-12-25 für das
  Backup auf den Server des Nutzers (siehe unten).
- Gesundheit (Nutzer, 2026-12-24): Die App soll auch die Gesundheitsfunktionen
  bekommen: Schlaf, Tagesaktivität, Puls und Erholung mit Historie, Diagrammen
  und Auswertungen; Vorbilder Garmin und Suunto-App. Schlaf ist ausdrücklich
  gewünscht. Der Weg ist seit dem Mitschnitt bekannt (Notizen 13.6): Die Uhr
  legt auf Anfrage eine Datei an, die gelesen und danach auf der Uhr gelöscht
  wird. Diesen Schreibzugriff hat der Nutzer am 2026-12-24 erlaubt. Gebaut am
  selben Tag und einmal an der Uhr gelaufen (siehe Stand).
- Uhrzeit (Nutzer, 2026-12-24): Die App soll die Uhr beim Abruf stellen, wie
  es die Suunto-App tut; nach leerem Akku bleibt die Uhr sonst auf der alten
  Zeit stehen. Das ist ein Schreibzugriff. Noch nicht gebaut, weil nicht
  bekannt ist, was die Suunto-App dafür schreibt (Abschnitt 12).
- GPS-Hilfsdaten (Nutzer, 2026-12-24): Die App soll der Uhr die
  Bahnvorhersagen der Satelliten bringen, wie es die Suunto-App im Schritt
  "Optimizing GPS performance" tut; ohne sie dauert der erste GPS-Fix
  deutlich länger. Dafür hat der Nutzer zweierlei ausdrücklich erlaubt und
  gewollt: einen weiteren Schreibzugriff auf die Uhr (laut Referenz rund
  60 kB in vielen Stücken) und einen weiteren Netzzugriff (laut Referenz eine
  Datei von einem Suunto-Server, ohne Konto und ohne Zugangsdaten). Noch
  nicht gebaut; was die Suunto-App an dieser Uhr dafür sendet, soll der
  Mitschnitt vom 2026-12-24 zeigen.
- Umzug von der Suunto-App (Nutzer, 2026-12-24): Die App soll die ganze
  Historie übernehmen können, die bei der Suunto-App liegt: automatisch, ohne
  Verlust und ohne Duplikate. Auf dem Handy legt die Suunto-App nichts
  Lesbares ab (Notizen, Abschnitt 10). Der Weg ist der Konto-Export der
  Suunto-App (ein ZIP mit FIT, GPX und NDJSON), den der Nutzer selbst
  anfordert und der App als Datei gibt; die App geht dafür nicht ins Netz.
  Am selben Tag an einem echten Archiv gebaut (siehe Stand; Notizen,
  Abschnitt 14).
- Bilder und Teilen (Nutzer, 2026-12-24): der Track als Bild zum Teilen mit
  Freunden ("nur hübscher als bei Suunto"), auch eine Reise aus mehreren
  Tagesetappen auf einem Bild. Der Nutzer hat acht Entwürfe gesehen und "alle
  entwürfe bauen" entschieden; gebaut am selben Tag (siehe Stand). Zahlen auf
  dem Bild: die zehn beliebtesten, frei an- und abwählbar, mit Vorauswahl.
  Fotos müssen auch als HEIC gehen, ausgegeben wird PNG oder JPEG. Die
  Entwürfe liegen lokal in `entwuerfe/teilen/` (echte Tracks und Ortsnamen,
  über `.git/info/exclude` ausgenommen): nie veröffentlichen. Bilder, die
  dauerhaft zu einer Aktivität gehören, sind seit dem Abend desselben Tages
  gebaut (siehe Stand).
- Backup (Nutzer, 2026-12-25): automatisch und regelmäßig, damit man unterwegs
  das Handy verlieren kann; wählbar in einen Ordner auf dem Gerät und/oder per
  SFTP auf einen eigenen Server (Anlass: Synology-NAS des Bekannten); nur WLAN
  oder auch mobil; nach jedem Import und bei jedem App-Start prüfen, ob das
  Backup aktuell ist. Google Drive ist angefragt, nicht entschieden. Gebaut am
  selben Tag (siehe Stand).
- Tour ansehen (Nutzer, 2026-12-25): eine Tour nicht nur exportieren, sondern
  wie eine einzelne Etappe ansehen und auswerten: Karte, Vollbild zum
  Nachverfolgen, Kilometermarken und höchster Punkt über die ganze Tour.
  Gebaut am selben Tag (siehe Stand).
- Andere Uhren (Nutzer, 2026-12-24): Ein Bekannter des Nutzers hat ebenfalls
  eine 9 Baro und soll die App bekommen. Ein neueres, kleineres
  Schwestermodell ist im Haushalt, aber noch nie probiert ("später"); die
  Schreibzugriffe sind nur an der 9 Baro mitgeschnitten.
- Weiterhin nicht: Suunto-Cloud (kein Konto, kein Hochladen; einzige Ausnahme
  ist das Laden der GPS-Hilfsdaten, siehe oben), Heatmaps, Firmware-Updates,
  Schreiben auf die Uhr. Ausnahmen beim Schreiben: das Stellen der Uhrzeit,
  die GPS-Hilfsdaten und das Anlegen und Löschen der Schlafdatei (alle drei
  gewünscht, siehe oben) und denkbar eine Abhol-Bestätigung, falls sie nötig
  wäre (nach heutigem Wissen nicht, docs/protocol-notes.md 5.5).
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
- Gesundheit (2026-12-24, Arbeitsstand nach 0.3, noch keine neue
  Versionsnummer): zweiter Reiter "Gesundheit" neben "Workouts" (untere
  Leiste). Der Abruf liest nach den Workouts die Tagesaktivität
  (`/Activity/TrendData`: Schritte, aktive Energie und Puls in
  10-Minuten-Blöcken, beim ersten Mal 30 Tage zurück) und die Ressourcen
  (`/Activity/Moments/Sync/Data`), abschaltbar in den Einstellungen. Ansicht:
  Tag mit Kennzahlen und Tagesverlauf (Schritte, Energie, Puls, Ressourcen
  untereinander, gemeinsamer Cursor, Workouts des Tages hinterlegt), Verlauf
  über 7 Tage, 4 Wochen, 6 Monate und 1 Jahr mit Ziel, üblichem Bereich und
  gleitendem Mittel, Wochentags-Vergleich, Tabelle, CSV-Export. Den Ruhepuls
  rechnet die App selbst (niedrigstes Mittel dreier Blöcke eines Tages); das
  Schrittziel gilt nur in der App. Code: core/Health.kt, HealthSync.kt,
  app/HealthStore.kt, ui/HealthScreen.kt, ui/HealthCharts.kt; nur in Kotlin,
  nicht in Python. Rohsätze liegen unverändert in files/health/. Der Abruf
  ist am 2026-12-24 einmal an der Uhr gelaufen (Debug-Fassung auf dem
  Testhandy): Tagesaktivität und Ressourcen kommen, der Aufbau stimmt mit
  der Referenz überein. **Die Ansicht ist nur mit Tests und im Emulator mit
  erfundenen Daten geprüft, am Handy nicht durchgesehen.** Einzelheiten,
  Annahmen und die Befunde des ersten Abrufs: Notizen, Abschnitt 11.
- Schlaf (2026-12-24, nachmittags; Arbeitsstand nach 0.3): gebaut nach dem
  Mitschnitt. core/SleepSync.kt lässt die Uhr die Datei `mdsSlp.sbm` anlegen,
  liest sie und löscht sie wieder (der dritte Schreibzugriff; Schalter
  "Schlaf lesen" unter Einstellungen > "Auf die Uhr schreiben", von sich aus
  an, nie im Prüfabruf); core/Sleep.kt liest die Datei. Die 9 Baro meldet je
  Schlafabschnitt Dauer, Tiefschlaf, Güte und Puls, keine Schlafphasen; die
  App fasst die Abschnitte zu Nächten zusammen (12 bis 12 Uhr, gezählt zum
  Tag des Aufwachens). Ansicht: Karte der Nacht in der Tagesansicht, Schlaf
  im Tagesverlauf hinterlegt, vier Messgrößen im Verlauf, Diagramm der
  Schlafzeiten mit Mittel und Streuung, Tabelle der Nächte, CSV; das
  Schlafziel gilt nur in der App. Bestand in files/health/sleep.sbm, im
  Format der Uhr. Geprüft mit Tests (die Rahmen sind bytegleich mit denen der
  Suunto-App im Mitschnitt, die mitgeschnittene Datei wird gleich gelesen wie
  von einem unabhängigen Python-Leser) und im Emulator mit der Datei aus dem
  Mitschnitt. Am 2026-12-24 einmal an der Uhr gelaufen (Debug-Fassung auf
  dem Testhandy): Die Datei kam vollständig und ist bytegleich mit der, die
  die Suunto-App am selben Tag gelesen hat; nach dem Löschen beantwortet die
  Uhr einen neuen Lesezugriff mit 404, die Datei ist also weg. **Keine Zahl
  ist mit der Anzeige der Uhr oder der Suunto-App verglichen.** Einzelheiten
  und Annahmen: Notizen 13.8.
- Uhrzeit der Uhr (Fehlerbericht des Nutzers zu 0.3, 2026-12-24): 0.3 stellt
  die Uhr nicht; nach leerem Akku blieb sie auf der alten Zeit. Behoben im
  Arbeitsstand nach 0.3 (nächster Punkt).
- Uhrzeit stellen und GPS-Hilfsdaten (2026-12-24, nachmittags; Arbeitsstand
  nach 0.3): gebaut nach dem Mitschnitt, in core/WatchClock.kt, core/Gnss.kt,
  app/GnssFile.kt, eingehängt in SyncRun (nach Workouts und Gesundheit, nie im
  Prüfabruf), zwei Schalter unter Einstellungen > "Auf die Uhr schreiben",
  beide von sich aus an. `Whiteboard.put` ist der einzige Weg, auf dem die App
  schreibt. Geprüft mit `./gradlew :core:test` (91 Tests mit denen zum
  Schlaf): Der Encoder erzeugt aus dem Mitschnitt bytegleich die
  Schreibzugriffe der Suunto-App (lokale Vergleichswerte aus make_golden.py).
  Das Stellen der Uhrzeit ist am 2026-12-24 einmal an der Uhr gelaufen
  (Normalzeit, die Uhr ging 1 s nach): Sie nahm den Wert an und meldete ihn
  zurück, ihr Versatz stimmte. Der Stand der GPS-Hilfsdaten wurde dabei
  gelesen (aktuell). **Geschrieben hat PolkuSync die GPS-Hilfsdaten
  einmal** (abends, von Hand; bytegleich und von der Uhr angenommen, beim
  nächsten Abruf nannte sie wieder das Datum; Notizen 13.7), und eine wirklich falsch gehende Uhr hat es noch nicht gestellt. Die
  Einstellungsseite ist im Emulator angesehen (englisch). Die
  Debug-Fassung mit diesem Stand ist auf dem Testhandy installiert. Die Uhr
  wird nur gestellt, wenn die Zone des Handys Sommerzeit kennt (mitgeschnitten
  ist die Normalzeit, die Sommerzeit hat der Nutzer freigegeben; danach liest
  die App den Versatz der Uhr zur Kontrolle); GPS-Hilfsdaten nur bei Format 2
  und einem Stand, der "N/A" oder älter als drei Tage ist (Annahme).
  Einzelheiten: Notizen 13.7.
- Nachmittag des 2026-12-24 (Arbeitsstand nach 0.3, 97 Tests):
  - Knopf "Jetzt erneuern" für die GPS-Hilfsdaten (Einstellungen > "Auf die
    Uhr schreiben"): schreibt die Datei auch dann, wenn der Stand der Uhr
    jünger als drei Tage ist. Eigener kurzer Lauf (`SyncMode.GNSS`), die
    Entscheidung trifft `gnssPlan` (core/Gnss.kt). An der Uhr einmal gelaufen.
  - Tempo-Diagramm bereinigt (core/SpeedCurve.kt, ui/Charts.kt;
    Fehlerbericht des Nutzers: senkrechte Sprünge). Die Uhr setzt das Tempo
    im Stand auf genau 0 und schießt danach über; über der Distanz hat ein
    Stand keine Breite, das gab Nadeln. Jetzt fällt der Stand aus der Linie
    (über der Zeit hinterlegt), und die Steilheit der Linie ist begrenzt
    (Flanke rund 6 dp breit, also abhängig vom Zoom). Das betrifft nur die
    Zeichnung: Kennzahlen und Exporte bleiben die Werte der Uhr. Schalter
    "Rohwerte des Tempos zeigen" unter den Diagrammen, von sich aus aus
    (Nutzer: bereinigt ist der Standard). Geprüft mit Tests und im Emulator;
    auf dem Testhandy installiert.
  - Puls der Tagesaktivität (Fehlerbericht des Nutzers: unsinnige Werte):
    Byte 16 des Blocks sagt, ob die Uhr gemessen hat; ohne Messung steht in
    Byte 17 ein alter Wert (Notizen, Abschnitt 11). Die App wertet den Puls
    nur noch mit Byte 16 = 1. Im Emulator mit dem Bestand der Uhr angesehen,
    auf dem Testhandy installiert.
  - Abruf mit einer neuen Aufzeichnung auf der Uhr: Rohdaten, GPX und FIT vom
    Handy sind bytegleich mit dem Python-Export. Die Uhr führt die beiden
    älteren Workouts seitdem nicht mehr im Logbuch (Notizen 5.5). Die
    Rohdaten der neuen liegen in captures/handy-20261224/, noch nicht in der
    Testbasis: Die Tests gehen von genau zwei Workouts aus, und die neue
    endet mit einer offenen Pause, die Kotlin zählt und der FIT-Rückweg
    nicht.
- Import des Konto-Exports der Suunto-App (2026-12-24, nachmittags;
  Arbeitsstand nach 0.3, 105 Tests): gebaut am echten Archiv des Nutzers
  (lokal in captures/suuntoapp-export-20261224/, nie veröffentlichen, auch
  der Dateiname nicht). Der Import nimmt ein solches ZIP wie jede andere
  Datei (Dateiauswahl, "Öffnen mit", "Teilen"; Einstellungen > Import > "Von
  der Suunto-App umziehen"). Workouts: jede FIT-Datei unverändert nach
  files/imports; FIT-Dateien, die nur die Zusammenfassung enthalten,
  bekommen ihren Track aus der GPX-Datei gleichen Namens (unverändert
  daneben abgelegt, core/GpxTrack.kt). Tagesaktivität, Ressourcen und Schlaf
  werden ohne Verlust in die Satzformate der Uhr geschrieben
  (core/SuuntoExport.kt) und getrennt vom Bestand der Uhr abgelegt
  (files/health/*-import.*); gezeigt wird beides zusammen, die Uhr geht vor,
  und der Abruf richtet sich nur nach dem Bestand der Uhr. Am Ende ein
  Bericht: was im Archiv lag, was neu war, was doppelt war, was nicht mitkam.
  Bilder und Routen: siehe nächster Punkt. Das Archiv trotzdem aufbewahren,
  eine neue Anfrage geht laut Nutzerberichten erst nach 30 Tagen. Geprüft mit Tests und im Emulator am echten Archiv
  (erster Import, zweiter Import ohne Neues, ein Workout mit Track aus GPX);
  der Abgleich mit dem Bestand der Uhr stimmt in allen gemeinsamen Werten.
  Am Handy am 2026-12-24 gelaufen: Alle 144 abgelegten Dateien sind bytegleich
  mit denen des Emulators, der Bestand der Uhr blieb unberührt. Mit der
  Anzeige der Suunto-App ist noch nichts verglichen. Einzelheiten
  und Annahmen: Notizen, Abschnitt 14.
- Fotos je Aktivität (2026-12-24, abends; Arbeitsstand nach 0.3, 121 Tests):
  Der Import übernimmt jetzt auch die Fotos des Archivs, jedes nur einmal
  (fast jedes liegt dort doppelt), und hebt die Routen unverändert auf
  (files/routes, noch ohne Anzeige). Zuordnung nach der Zeit im Dateinamen
  (core/Photos.kt): eindeutige Fälle sofort (Wunsch des Nutzers), Zweifelsfälle
  als Vorschlag, der Rest von Hand unter "Fotos zuordnen" (ui/Photos.kt).
  Ablage: app/PhotoStore.kt, Dateien unverändert in files/photos, Zuordnung
  über den Start des Workouts in files/photos.json. In der Detailansicht:
  Fotos ansehen, aus der Galerie hinzufügen, umhängen, löschen, als
  Hintergrund des Teilen-Bilds nehmen. In der Übersicht liegt das erste
  Foto hinter der kleinen Spur. Geprüft mit Tests und im Emulator am
  echten Archiv (zweiter Import über einen vorhandenen Bestand). Am Handy am
  2026-12-24 gelaufen: alle Fotos und Routen vollständig und bytegleich mit
  dem Archiv. Schwäche der Zuordnung: Gesammelt hochgeladene ältere Fotos
  landen beim Workout des Tages, an dem sie hochgeladen wurden.
  Der Nutzer gibt die App erst weiter (Release 0.4), wenn der Import samt
  Fotos fertig ist: Der Bekannte soll ihn nur einmal machen müssen.
- Teilen-Bild (2026-12-24, nachmittags; Arbeitsstand nach 0.3): Bild-Symbol in
  der Detailansicht, Knopf "Reise als Bild teilen" in der Tour-Ansicht. Sechs
  Entwürfe für ein Workout (Karte, Farbspur, Poster, Nacht, Story mit eigenem
  Foto, durchsichtiger Sticker), zwei für eine Reise (Reisekarte mit
  Lagekärtchen für weit abseits liegende Tage, Tageskacheln mit Höhenband).
  Titel, Zahlen (`ShareFigure`), große Zahl, Grundkarte, Privatzone (von sich
  aus aus) und Schriftzug sind wählbar. Rechnen: core/ShareGeometry.kt mit
  Tests; Zeichnen: ui/SharePicture.kt (die Vorschau ist das Bild selbst);
  Bedienung: ui/ShareScreen.kt; `TileStore.fetch` lädt nur die Kacheln des
  Bildes über dieselben zwei Abrufe. Fotos kommen über die Fotoauswahl von
  Android (keine Berechtigung), Angaben im Foto wie der Aufnahmeort gelangen
  nicht ins Bild. Geprüft im Emulator: alle Entwürfe, 0,4 km bis 40 Etappen,
  ein gedrehtes HEIC, Englisch, OpenTopoMap, ohne Karte. Am Abend erweitert (Wünsche des Nutzers): dritter Reise-Entwurf
  "Reise-Story"; eigenes Foto als Hintergrund auch bei Poster, Nacht und
  Reise-Story, Ausschnitt mit den Fingern in der Vorschau; acht Formate von
  9:16 bis 16:9 (nicht für den Sticker); die Spur füllt den freien Platz und
  lässt sich verkleinern, bei Foto-Entwürfen auch verschieben; Schriftzug und
  rechts davon das App-Symbol ganz unten rechts in der Ecke. Bei
  Story, Reise-Story, Nacht (mit Foto) und Sticker lässt sich der Datenblock
  tönen: Deckkraft und Farbe wählbar, auf heller Tönung wird die Schrift
  dunkel (beim Sticker gilt die gewählte Schriftfarbe). Geprüft im
  Emulator in 9:16, 1:1, 16:9 und den Standardformaten. Der Emulator hat ein
  großes HEIC vereinzelt falsch dekodiert (Kante im Bild); auf dem Handy
  waren zwölf Durchläufe fehlerfrei. **Am Handy installiert, dort nicht
  durchgesehen.**
- Version 0.4 (2026-12-24, abends, GitHub-Release `v0.4`, versionCode 4, 122
  Tests): alles seit 0.3. Zuletzt dazu gekommen: Durchsicht der automatisch
  zugeordneten Fotos nach dem Import (`Photo.unchecked`); das
  Synchronisieren-Fenster endet mit "Fertig" bzw. "Nochmal versuchen" und
  "Schließen"; Schreibsperre für andere Modelle (core/WatchModel.kt,
  `writesKnownFor`: nur Namen der Form "Suunto 9 <Nummer>"; an anderen Uhren
  entfallen Schlaf, Uhrzeit und GPS-Hilfsdaten mit Hinweis); GPS-Hilfsdaten
  in 0.4 von sich aus **aus**; nach dem gelungenen Schreiben am selben Abend
  ab 0.4.1 wieder von sich aus an. Die
  Release-Fassung ist im Emulator gelaufen: Update von 0.3 mit Bestand und
  der ganze Import des Konto-Archivs (33 s). An der Uhr lief sie nicht; die
  Debug-Fassung schon, und die Modellsperre erkennt die 9 Baro. Die Protokolle in files/logs werden nach Alter
  aufgeräumt (vorher nach Name, dabei flogen "gps-" zuerst).
- Version 0.4.1 (2026-12-24, abends, GitHub-Release `v0.4.1`, versionCode 5):
  wartet nach dem Schreiben der GPS-Hilfsdaten auf den Stand der Uhr, liest
  ihn bei jedem Abruf, Erneuern von sich aus an. Sonst wie 0.4.
- Version 0.5 (2026-12-25, nachts, GitHub-Release `v0.5`, versionCode 6, 137
  Tests): Backup mit Rotation und Tour-Ansicht (nächste zwei Punkte). Der
  Nutzer hat sie freigegeben, ohne auf den Test am NAS zu warten. Die
  Release-Fassung lief im Emulator: Update von 0.4.1 mit Bestand,
  verschlüsseltes SFTP-Backup, Wiederherstellen auf einer frischen
  Installation, Tour-Ansicht. An der Uhr lief sie nicht; die Debug-Fassung
  0.5 ist auf dem Testhandy installiert.
- Backup (2026-12-25, in 0.5): core/Backup.kt (Format,
  Beschreibung in docs/backup-format.md), core/Sftp.kt (JSch),
  app/FolderStore.kt (Ordner über die Dateiauswahl von Android),
  app/BackupStore.kt (je Ziel ein Objekt: `BackupKind.SERVER`, `FOLDER`),
  app/BackupWork.kt (WorkManager), ui/BackupScreen.kt. Gesichert werden
  Rohdaten, Exporte, Importe, Gesundheit, Fotos, Routen, Namen und
  Einstellungen. Im Backup wird nichts Gültiges überschrieben. Rotation
  (Nutzer, 2026-12-25: alles enthalten, aber nichts Überflüssiges):
  `Backup.tidy` behält je Tag einen Stand für 30 Tage, davor je Monat einen
  für ein Jahr, und löscht nur abgelöste Fassungen von Gesundheit, Namen und
  Einstellungen, nie ein Workout oder Foto; ist ein Stand unlesbar, löscht sie
  nichts. Geprüft mit Tests, gegen den Test-Server und im Emulator im Ordner
  mit künstlich gealterten Ständen; am Handy noch nicht vorgekommen.
  Verschlüsselung wählbar (AES-256-GCM). Der Server-Schlüssel wird beim
  Einrichten bestätigt; ändert er sich, sendet die App nichts.
  `tools/restore_backup.py` stellt ohne die App wieder her. Wer das Format
  ändert, ändert Kotlin, Skript und Beschreibung zusammen. Geprüft im
  Emulator gegen einen Test-Server auf dem Mac: 244 Dateien (61 MB) in beide
  Ziele, bytegleich zurück mit dem Skript und in der App nach dem Löschen aller
  App-Daten; Abbruch mitten im Hochladen, auf dem Ziel
  gelöschte Dateien, falsches Passwort, fremder Server-Schlüssel. Am Handy am
  2026-12-25 in einen Ordner gelaufen (unverschlüsselt): 241 Dateien
  (60 MB) in rund 40 s, mit dem Skript bytegleich zurück; nach einem Abruf
  der Uhr folgte von selbst ein zweiter Stand mit nur den drei geänderten
  Dateien, der erste blieb vollständig lesbar. **Nicht
  geprüft: ein echtes NAS, am Handy SFTP, Verschlüsselung und das
  Wiederherstellen in der App, der Wechsel WLAN/mobil, der tägliche
  Plan und die Warnung nach Tagen ohne Backup, eine SD-Karte.** Der Test
  gegen einen echten Server läuft mit `POLKUSYNC_SFTP=host:port:user:pw:ordner`.
- Tour-Ansicht (2026-12-25, in 0.5): core/TourSession.kt fügt
  die Etappen zu einer `Session` zusammen (Zeitachse zusammengeschoben,
  Distanz durchgezählt, Kennzahlen aus denen der Etappen); `TrackAnalysis` in
  ui/DetailScreen.kt zeigt damit Workout und Tour gleich. Dazu für beide:
  Vollbildkarte mit Diagramm zum Nachfahren und Mitlaufen, die Karte folgt dem
  Cursor, Gipfelmarke (Schalter in den Kartenebenen). Etappen ohne GPS-Spur
  fehlen in der Tour. Eine Tour wird nicht gespeichert, sie entsteht jedes Mal
  aus der Auswahl. 134 Tests; im Emulator mit 2 und gut 30 Etappen angesehen,
  nicht am Handy.
- Version 0.5.1 (2026-12-30, GitHub-Release `v0.5.1`, versionCode 7, 137
  Tests): nur Karte als Bild (Rückmeldung eines Nutzers: Karte für einen
  Vortrag, Tour einfarbig). Im
  Teilen-Bild der Entwurf "Nur Karte" für ein Workout (`PictureDesign.PLAIN`)
  und für eine Tour (`TRIP_PLAIN`): Karte bis an den Rand, ohne Titel, Zahlen
  und Schriftzug; der Vermerk der Karte bleibt. Ausschnitt mit den Fingern
  oder dem Regler (30 bis 300 %), Schalter für Start/Ziel, Kilometermarken
  (über die Tour durchgezählt, nichts in der Privatzone), Tagesnummern und
  Maßstab. Farbe der Spur wählbar (alle Reise-Entwürfe und "Nur Karte"):
  bunt je Etappe oder eine Farbe. Auflösung per Regler für alle Entwürfe mit
  Karte, längere Seite bis 4000 px (`MAX_LONG_SIDE`): Gezeichnet wird in den
  alten Maßen und im Ganzen vergrößert, Linien und Schrift wachsen also mit,
  die Kacheln kommen aus der feineren Stufe, höchstens 280 je Bild. Im
  Emulator angesehen: ein Workout in 1920 × 1080 und 4000 × 2250 mit
  Kilometermarken, eine Tour aus drei Etappen einfarbig. Die Release-Fassung
  lief im Emulator: Update von 0.5 mit Bestand, ein Bild in 4000 × 2250.
  **Nicht geprüft: das Schieben und Vergrößern mit den Fingern, andere
  Formate als 16:9, die anderen Entwürfe in hoher Auflösung, das Handy**
  (dort ist die Debug-Fassung 0.5.1 installiert).
- Suunto-App auf dem Testhandy: Seit dem Mitschnitt ist die Uhr dort wieder
  eingerichtet. Android startet die Suunto-App als Begleit-App der Uhr nach
  `am force-stop` sofort neu, und sie verbindet sich von selbst. Vor jedem
  Abruf mit PolkuSync muss sie die Uhr hergeben, sonst teilen sich beide Apps
  eine Verbindung (Notizen 13.7). Der Nutzer hat ihr dafür am 2026-12-24 in
  den Android-Einstellungen die Berechtigung "Geräte in der Nähe" genommen;
  danach kam PolkuSync ohne neue Kopplung an die Uhr. Bekommt die Suunto-App
  die Berechtigung zurück, gilt das Problem wieder.
- Offen an der App: die Schlafzahlen mit der Uhr vergleichen; ob der
  GPS-Fix mit den geschriebenen Hilfsdaten schneller kommt; der Import des
  Konto-Exports am Handy (Zahl der Workouts mit der Suunto-App vergleichen,
  Gesundheitsansicht über Jahre, Ortsnamen nach einem großen Import) und
  daraus noch eine Anzeige der Routen und die Zusatzfelder der FIT-Dateien
  (Beschreibung, Gefühl, Erholungszeit); das Teilen-Bild am Handy ansehen; die
  Tests für mehr als zwei Workouts; im Tempo-Diagramm der Cursor und der Zoom am
  Handy; eine absichtlich verstellte Uhr stellen; die
  Gesundheitsansicht am Handy durchsehen und die Zahlen
  mit der Uhr vergleichen; Blöcke, die die Uhr mit falschem Datum gestempelt
  hat (die Uhr hält rund 1150 Blöcke Tagesaktivität, mehr gibt sie auch der
  Suunto-App nicht);
  Uhrzeit in der Sommerzeit; die Schreibsperre an einem anderen Modell; ein langer Abruf im Akkubetrieb (bisher nur am Kabel und
  mit zwei Workouts); die übrige Oberfläche am Handy durchsehen (Export,
  Tour, Import, englische Texte); keine exportierte Datei in einem fremden Programm
  geöffnet; Routenplanung fehlt.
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
  nicht mehr aktualisieren. Veröffentlicht als GitHub-Releases `v0.2`,
  `v0.3`, `v0.4`, `v0.4.1`, `v0.5` und `v0.5.1`, je mit `PolkuSync-<Version>.apk`. Auf dem Testhandy und im Emulator
  läuft weiter die Debug-Fassung (für `run-as`); beide Fassungen haben
  dieselbe Kennung und verschiedene Signaturen, lassen sich also nicht
  übereinander installieren.
- Emulator zum Ansehen ohne Handy: `~/Library/Android/sdk/emulator/emulator
  -avd uhrtest`. Er hat kein echtes Bluetooth, erreicht die Uhr also nie;
  Testdaten kommen per `run-as local.polkusync.export` nach files/captures.
- Entscheidung des Nutzers (2026-12-23): Android-App direkt, kein HCI-Snoop-
  Mitschnitt der Suunto-App vorab.
- Mitschnitt der Suunto-App (2026-12-24, mittags): Für Uhrzeit, Schlaf und
  GPS-Hilfsdaten gibt es ihn jetzt doch: neu gekoppelt und ein voller Sync der
  Suunto-App an der Testuhr, als HCI-Snoop vom Handy. Er liegt lokal in
  captures/ (`btsnoop-suuntoapp-20261224-teil1.log`, `-teil2.log`, dazu die
  daraus gewonnene Schlafdatei und die GPS-Hilfsdatei) und wird nie
  veröffentlicht: Er enthält Kopplungsschlüssel, Benachrichtigungstexte und
  Routen. Auswertung mit `uv run suunto snoop <teil1> <teil2>`
  (src/suunto/snoop.py). Befunde: Notizen, Abschnitt 13. Kurz: Die Uhrzeit
  steht zusammen mit der Zeitzone in einem PUT auf
  `/Settings/General/TimeZoneInfo` (Aufbau bekannt, die Uhr nennt die
  Feldnamen selbst); die GPS-Hilfsdatei kommt unverändert von einem
  Suunto-Server und geht in 145 Stücken auf die Uhr; der Schlaf läuft über
  eine Datei, die die Uhr anlegt und die App danach löscht.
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
  - Geklont nach ref/harbour-suuntosync (nicht versioniert). Der Klon steht
    seit dem 2026-12-28 auf Commit e2e3250 (Release 1.7.1, mit unseren
    Befunden aus dem Issue); die Notizen und die übernommenen Tabellen
    beziehen sich auf Commit 7c9507b.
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
  (beides vom Nutzer am 2026-12-23 so entschieden) und, vom Nutzer am
  2026-12-24 erlaubt, das Laden der GPS-Hilfsdaten für die Uhr. Für diesen
  dritten Zugriff gilt: nur die eine Datei, die die Uhr braucht, ohne Konto,
  ohne Zugangsdaten und ohne irgendetwas über Nutzer, Uhr oder Workouts
  mitzuschicken; nur dann, wenn die Uhr veraltete Daten meldet oder der
  Nutzer es in den Einstellungen von Hand auslöst (Knopf "Jetzt erneuern",
  Nutzer, 2026-12-24), und abschaltbar. Der fest in die Suunto-App
  eingebaute Schlüssel der Referenz wird nicht übernommen.
- Vierter Netzzugriff (Nutzer, 2026-12-25: "ja"): das Backup per SFTP, nur zu
  dem Server, den der Nutzer selbst einträgt, von sich aus aus. Kein anderes
  Ziel ohne neue Zusage.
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
  Für das Teilen-Bild am 2026-12-24 neu gelesen: Keine der Seiten verbietet
  ein einzelnes Bild, keine nennt es ausdrücklich. OSM verlangt auf Bildern
  ohne Links die ausgeschriebene Adresse openstreetmap.org/copyright (steht
  auf dem Bild); ein Bild mit OpenTopoMap steht unter CC-BY-SA. Offen: Die
  Seite von CyclOSM nennt fürs Zwischenspeichern "up to a few hours", die App
  hält auch diese Kacheln 30 Tage; OSM will die Ablaufangaben des Servers
  beachtet haben, die App liest sie nicht.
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
  auf /Logbook/...; kein PUT (Frame-Typ 0x0E). Seit 2026-12-24 dazu, weil die
  Gesundheitsdaten sonst nicht zu holen sind: GET, Fetch und Freigabe auf
  `/Activity/TrendData` und `/Activity/Moments/Sync/Data` sowie ein einmaliges
  GET ohne Fetch auf `/Daily/Sleep/Timeline/Data` (der Fetch würde die Uhr
  eine Datei anlegen lassen, also nie senden).
- Der erste Schreibzugriff wird das Stellen der Uhrzeit (Wunsch des Nutzers,
  2026-12-24). Gesendet wird er erst, wenn Pfad und Inhalt aus einem
  Mitschnitt der Suunto-App an dieser Uhr bekannt sind; nie einen
  Schreibzugriff raten oder von einem anderen Modell übernehmen.
- Der zweite erlaubte Schreibzugriff sind die GPS-Hilfsdaten (Nutzer,
  2026-12-24). Für ihn gilt dasselbe: nur die Pfade und der Aufbau, die der
  Mitschnitt der Suunto-App an dieser Uhr zeigt, und nur die Datei, die auch
  die Suunto-App schreibt, unverändert.
- Der dritte erlaubte Schreibzugriff gehört zum Lesen des Schlafs (Nutzer,
  2026-12-24: "ja"): der Fetch auf `/Daily/Sleep/Timeline/Data`, der die Uhr
  die Datei `mdsSlp.sbm` anlegen lässt, das Lesen über
  `/Dev/FileSystem/Stream` und das PUT auf `/Dev/FileSystem/FileDelete` für
  genau diese Datei. Nur in der Form des Mitschnitts (Notizen 13.6); kein
  anderer Dateiname, kein anderer Pfad unter `/Dev/FileSystem`. Die frühere
  Regel "den Fetch nie senden" ist damit aufgehoben.
- Sommerzeit (Nutzer, 2026-12-24: "ja"): Die Uhr darf auch in der Sommerzeit
  gestellt werden, obwohl nur der Winter mitgeschnitten ist. Der Wert folgt
  dann den Feldnamen der Uhr (`dstActive` wahr, sonst gleich); die App prüft
  danach, mit welchem Versatz die Uhr rechnet. Zonen ohne Sommerzeit bleiben
  gesperrt: Dort wäre schon der Aufbau geraten.
- Jeder weitere Schreibzugriff braucht eine eigene Zusage des Nutzers.
- Neue Protokollerkenntnisse gehen auch an das Referenzprojekt (Nutzer,
  2026-12-24): als Issue bei jarnose/harbour-suuntosync, auf Englisch, mit
  Verweis auf unsere Notizen. Ohne persönliche Angaben und ohne Rohdaten;
  den Text sieht der Nutzer, bevor er unter seinem Konto veröffentlicht wird.
  Das erste Issue ist seit dem 2026-12-24 veröffentlicht
  (jarnose/harbour-suuntosync#1: Uhrzeit, Schlafdatei, GPS-Hilfsdaten,
  Byte 16 der Tagesaktivität, Aufräumen des Logbuchs); Späteres als
  Kommentar dort oder als neues Issue.
- Annahmen in docs/protocol-notes.md klar als Annahme markieren.
- MIT-Lizenz des Referenzprojekts beachten, wenn Code übernommen wird.

## Hardware
- Uhr: Suunto 9 Baro
- Entwicklungsrechner: MacBook Pro M3 (arm64, macOS)
- Später: Android-Handy (auch für HCI-Snoop-Logs der Original-App als Referenz)
