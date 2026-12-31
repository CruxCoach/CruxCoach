# Grundbegriffe und Architektur

[English](../en/CORE_CONCEPTS.md) · [Dokumentationsübersicht](../README.md)

**Geltungsbereich:** implementierter Code bei `4fc067e87`, Vorbereitung von
0.2.3. Veröffentlicht ist weiterhin 0.2.2. Die unten beschriebenen Korrekturen
an Ergebnisstatistik und Trefferzahlen gehören zur Vorbereitungslinie.
Der Abschnitt „Training und Ernährung“ beschreibt `feat/0.2.5-training-nutrition` (Ziel 0.2.5).

## Board, Layout, Winkel und Problem

Die **Board-Familie** bestimmt Fähigkeiten und Controller-Protokoll. MoonBoard
und Quantum sind beispielsweise nicht mit Aurora-kompatiblen Boards
austauschbar. Das **Layout** beschreibt die Griffanordnung. Eine konkrete
Installation hat außerdem eine Größe, montierte Griffsets und unterstützte
Winkel. Die Gym-Auswahl hilft bei dieser Konfiguration; der Board-Fit-Filter
schließt Probleme aus, die darauf nicht passen. Die Bluetooth-Verbindung
bestimmt, welchen Controller das Handy tatsächlich ansteuern kann.

Die App merkt sich die **einzelnen Boards**, mit denen sie verbunden war, bis zu
zehn je Board-Familie. Viele Controller einer Familie melden sich mit demselben
Bluetooth-Namen. Darum kann jedes gemerkte Board einen eigenen Namen und eine
eigene Art, also Layout und Größe, tragen (Stift im Verbindungsblatt). Woher die
App die Art kennt, in dieser Reihenfolge: aus der eigenen Wahl für dieses Board,
aus Kilters Hallenliste über die Seriennummer, aus der Variante im
Bluetooth-Namen einer Shiny Wall. Ein Quantum-Controller meldet sein Modell nach
dem Verbinden; das zählt vor allem anderen und wird gemerkt. Nur ein Belay Board
ist schon vorher am Namen erkennbar. Was in der App gerade eingestellt ist, sagt
nichts über ein Board; ist nichts davon bekannt, zeigt die Liste nur die Marke.
Ist etwas anderes eingestellt als bekannt, markiert die Liste das Board, das
Blatt fragt und eine Leiste warnt; von selbst stellt sich nichts um. Wer das Layout bei bestehender Verbindung
ändert, trennt wie bisher die Verbindung; verbindet sich danach dasselbe Board,
gilt die Änderung für dieses Board. Den eigenen Namen zeigt nur dieses Handy:
Board-Erkennung, Board-Teilen und Warteschlange benutzen weiter den
Bluetooth-Namen, und Code, der sendet oder protokolliert, darf `customName` nie
lesen.

**Quantum ist experimentell.** Es ist noch nicht an einem echten Quantum-Board
getestet, und die App sagt das dort, wo du ein Quantum-Board wählst oder
verbindest. Ein Climb leuchtet als gewöhnliche Spieler-Route: eine Route in einer
Farbe, so lange wie die Abschaltzeit des Boards (31 Minuten, wenn das Board keine
nennt). Eine Route gilt als gesendet, wenn das Board sie ohne Fehler annimmt; eine
Ablehnung zeigt ihren Grund. Nennt die Routenliste des Boards eine angenommene
Route nicht, zeigt das Layer-Regal den Climb als „gesendet; das Board listet ihn nicht“
und behält ihn bis zum Ende seiner Zeit, damit du ihn weiter ausschalten kannst.
Bekannte Grenzen: Ein S Fitness wird wie die anderen Modelle behandelt (vier
Layer, eine Farbe je Route), und Routen mit mehr als 92 Griffen werden nicht
gesendet.

Ein **Problem** (im Code `climb`) hat eine Identität und Griff-Frames. Der
**Winkel** ist die Neigung beim Suchen, Beleuchten oder Loggen. Der Setter-Winkel
ist Kontext; Community-Bewertungen können je nach Winkel abweichen. Fehlende
Statistik bei einem Winkel bedeutet nicht automatisch, dass das Problem dort
unbenutzbar ist. Maßgeblich sind die Winkel des ausgewählten Boards.

## Katalog, eigene und Community-Probleme

Diese Begriffe beschreiben Herkunft und Veröffentlichungszustand, nicht drei
unabhängige Kopien jedes Problems.

- **Katalog:** importierte Board-Inhalte, lokal zum Browsen gespeichert.
  Quellen und Verfügbarkeit unterscheiden sich je nach Board; nicht jeder
  Katalogeintrag stammt aus einer offiziellen Herstellerveröffentlichung.
- **Eigene Probleme:** unter der aktiven Identität erstellte Probleme,
  einschließlich lokaler Entwürfe. Speichern und Veröffentlichen sind getrennt.
- **Community-Probleme:** über signierte Nostr-Events und die Katalog-Pipeline
  verbreitet. Die Problemidentität kann gleich bleiben, während sich
  Veröffentlichungsziele und Sync-Status ändern.

Das Schema trennt `origin` (wo erstellt), `source` (aktuelle Datenquelle),
Autor und Veröffentlichungszustand. Ein einzelnes Feld beweist weder Besitz
noch Veröffentlichung. Eine Signatur identifiziert den Autor; sie bestätigt
nicht die Richtigkeit des Inhalts oder Schwierigkeitsgrads.

## Logbuch: Versuche, Begehungen und eindeutige Ergebnisse

Das Board-Logbuch speichert **Ascents** (erfolgreiche Begehungen) und **Bids**
(Versuche ohne Erfolg). Ein Eintrag kann mehrere körperliche Versuche in
`bid_count` zusammenfassen. Zwei Fehlversuche und eine anschließende Begehung
können deshalb drei Versuche, aber nur ein erfolgreiches Problem sein.

| Kennzahl | Aktuelle Berechnung |
|---|---|
| Versuchsvolumen | Summe von `bid_count`, mindestens eins je Eintrag, einschließlich erfolgreicher Einträge |
| Begehungen insgesamt | Erfolgreiche Logeinträge; Wiederholungen können erneut zählen |
| Ergebnisverteilung / Ergebnisse je Grad | Ein bestes Ergebnis pro Board-Familie + Problem-UUID + Winkel im Zeitraum, mit dem Grad bei diesem Winkel: Flash vor Rotpunkt vor versucht |
| Boulder (Statistik, Pyramide, Session-Zusammenfassung, Rückblick) | Verschiedene Board-Familie + Problem-UUID + Winkel |
| Flash-Erkennung | Erster Eintrag der gesamten Historie für Board-Familie + Problem-UUID + Winkel muss erfolgreich sein und höchstens einen Versuch enthalten |

Ergebnisse, Boulderzahlen und Flash-Erkennung verwenden denselben
Schlüssel, Board-Familie + Problem-UUID + Winkel (`BoardStatsComputer.problemKey`),
so wie die Apps der Board-Hersteller zählen: Derselbe Boulder bei einem anderen
Winkel ist ein eigenes Problem mit eigenem Grad. Eine MoonBoard-Problem-UUID
enthält ihren Winkel bereits. Nur die Grifftypen-Karte zählt einen Boulder
einmal über alle Winkel, weil seine Griffe bei jedem Winkel dieselben sind. Ein
späterer Erfolg entfernt das versuchte Ergebnis eines früheren Zeitraums nicht.
Fehlende Importhistorie begrenzt außerdem, wie zuverlässig ein Flash erkannt
werden kann.

**Verlauf** ist etwas anderes: Er protokolliert an ein Board gesendete
Projektionen. Ein beleuchtetes Problem belegt weder einen Versuch noch Erfolg.

## Filter und Trefferzahlen

Die Board-Konfiguration begrenzt, was physisch passt. Browser-Filter grenzen
weiter nach Grad, Herkunft, Griffen, Status und anderen Eigenschaften ein.
Die Statusgruppen überschneiden sich nicht und gelten je Problem **und
Winkel**, wie in den Apps der Board-Hersteller: Beim angezeigten Winkel bedeutet
**Neu** ohne Bid und Begehung, **Versucht** Bid ohne Begehung, **Geschafft**
mindestens eine Begehung. Eine Begehung bei 40° lässt das Problem bei 25° neu
(oder versucht). Mehrere gewählte Gruppen werden vereinigt; keine Auswahl
bedeutet alle Status. Eine MoonBoard-Problem-UUID enthält ihren Winkel bereits.
Der Playlist-Generator liest Status und offene Projekte genauso beim Winkel der
Session.

„Nur unbewertete“ wählt fehlende Grade aus und bedeutet nicht „versucht“.
Ignorierte Probleme, Board-Fit und Quantum-Überlappung können die Auswahl
weiter einschränken. Auf diesem Branch zählt der Browser die passenden
Ergebnisse einschließlich der nach der SQL-Abfrage angewandten Filter.
Eigene Entwürfe bleiben absichtlich winkelübergreifend auffindbar; vor einer
Änderung muss dieser eigene Abfragepfad berücksichtigt werden.

**Geschaffte ausschließen** verändert dieselbe Statusauswahl wie die Chips.
Ausgehend von Alle oder nur Geschafft werden Neu + Versucht ausgewählt. Eine
engere Auswahl wie nur Neu bleibt beim Umschalten entsprechend eingeschränkt.
Es gibt keine zusätzliche versteckte Statusregel.

MoonBoard-Markierungen behalten ihre grünen, blauen und roten Rollenfarben;
helle und dunkle Konturen verbessern die Sichtbarkeit auf den Griffen. Diese
Konturen betreffen die Anzeige. Der MoonBoard-Encoder überträgt weiterhin
Rollenkennungen statt frei wählbarer RGB-Farben.

## Listen und abspielbare Playlists

Eine Liste enthält jedes Problem höchstens einmal. Favoriten sind eine
integrierte Liste. Jede Liste hat Wiedergabe-Voreinstellungen; ein optionaler
Ablaufplan ergänzt wiederholte Probleme, feste Winkel und Pausen. Vier
Wiederholungen gehören in den Ablaufplan, nicht als vier Mitgliedschaften in
die Liste. Das Löschen des Plans lässt die Liste bestehen. Der Player
koordiniert Schritte, Pausen und Logging; sein Start belegt keine Begehungen.

```mermaid
flowchart LR
    Config[Board-Konfiguration] --> Browser[Gefilterte Probleme]
    Data[Lokaler Katalog und Entwürfe] --> Browser
    Browser --> List[Eindeutige Listenmitgliedschaft]
    List --> Plan[Wiederholungen und Pausen]
    Plan --> Player[Playlist-Player]
    Browser --> BLE[Manuell oder konfiguriert an Board senden]
    Player --> BLE
    BLE --> History[Verlauf]
    Player --> Log[Versuch oder Erfolg loggen]
    Browser --> Log
    Log --> Stats[Volumen und eindeutige Ergebnisse]
```

## Lokale Daten und Synchronisation

Heruntergeladene Kataloge, lokales Logging und Listenverwaltung arbeiten mit
lokalem Speicher. Erstdownload und entfernte Funktionen benötigen weiterhin
ein Netzwerk. „Local-first“ bedeutet nicht, dass die App nie Server kontaktiert.

SQLDelight definiert beide Datenbankschemata. **BoardDB ist unverschlüsselt**
und enthält auch lokale Problementwürfe. Sie ist deshalb kein vollständig
öffentlicher Export. **SecureDB nutzt SQLCipher** für Logbuch und weitere
persönliche Datensätze; Android Keystore schützt das Schlüsselmaterial.
Einstellungen und Dateien existieren zusätzlich außerhalb der Datenbanken.
„Alle persönlichen Daten sind verschlüsselt“ wäre daher zu weitgehend.

Das optionale Backup ist standardmäßig aus. Es exportiert strukturierte Daten,
komprimiert und verschlüsselt sie mit einem AES-GCM-Datenschlüssel und legt
den verschlüsselten Blob auf Blossom ab. Schlüssel und Verweis werden per
Nostr an die eigene Identität verschlüsselt. Es ist kein Upload der rohen
SQLCipher-Datei; der Datenschlüssel ist auch nicht einfach der private
Nostr-Schlüssel. Wiederherstellung benötigt die Entschlüsselungsfähigkeit
derselben Identität und erreichbare Backup-Daten. Das Veröffentlichen von
Community-Problemen ist eine getrennte öffentliche Aktion.

Nearby-BLE-Sessions und LAN-Übertragung von App/Katalog sind ebenfalls
getrennte Funktionen. Der LAN-Sender bereinigt einen Snapshot vor der
Übertragung. Eine unverschlüsselte BoardDB darf nicht ungeprüft geteilt werden.
Diese Funktionen implementieren nicht die separaten Entwürfe für persönliches
Teilen oder BoardCell/FIPS-Mesh.

```mermaid
flowchart TB
    UI[Compose und ViewModels] --> Repo[Repositories und Fachlogik]
    Repo --> BoardDB[BoardDB: Katalog und lokale Entwürfe]
    Repo --> SecureDB[SQLCipher: persönliche Datensätze]
    Repo --> BLE[BLE-Controller-Adapter]
    BoardDB --> Scrub[Bereinigter LAN-Snapshot]
    Repo --> Export[Strukturierter Backup-Export]
    Export --> Encrypt[Verschlüsselung auf dem Gerät]
    Encrypt --> Blossom[Blossom: verschlüsselter Blob]
    Encrypt --> Nostr[Nostr: verschlüsselter Schlüssel und Verweis]
```

## Einstellungen und Erklärungen

Die Einstellungsübersicht führt zu zwölf Aufgabenseiten. Titel, aktuelle Werte
und Bedienelemente geben die Orientierung; zusätzliche Erklärungen öffnen sich
über das benachbarte Info-Symbol. Das Lesen der Hilfe verändert keine Einstellung
und löst keine Aktion aus. Die Dialoge sind gut lesbar, scrollbar und führen beim
Schließen zur gleichen Seite zurück. Aktuelle Fehler, fehlende Voraussetzungen,
Backup-Status und Warnungen vor Löschaktionen bleiben am passenden Ort sichtbar.

„Board & Bluetooth“ zeigt zuerst „Aktives Board“, dann „Alle Boards“ und danach
„Einstellungen je Board“. Die Markenkarten wählen nur die angezeigten Einstellungen.
Die Auswahl für das aktive Board startet immer beim aktiven Board, auch wenn du
gerade eine andere Marke ansiehst. Diese andere Marke zu aktivieren bleibt eine
separate ausdrückliche Aktion.

Hilfen erklären die Wirkung der Auswahl, ihren Auslöser und relevante
Voraussetzungen. Optionales Verhalten darf nicht als immer aktiv beschrieben
werden. Prüfe beim Aktualisieren beider Sprachen den Aufrufort und den Code:
Automatisches Senden kann etwa dem Stöbern und Neuverbinden folgen, während
manuelles Senden auf die Lampe wartet. Gemeinsame Sessions, laufende Playlists
und die Quantum-Ebenenauswahl haben zusätzliche Senderegeln. Erkläre den
Datenschutz getrennt für öffentliche Profile/Boulder, verschlüsselte Nachrichten
und verschlüsselte Backups.

Gemeinsame Bausteine sind `SettingsDestinationRow`, `SettingsToggleRow` und
`SettingsInfoHeading` in `ui/settings/SettingsLayout.kt` sowie
`ui/common/InfoButton.kt` für die Hilfe.

Im Profileditor bilden Titelbild und Profilbild einen gemeinsamen Kopfbereich mit
Bearbeiten-Buttons an den Bildern. Die feste Leiste unten hebt „Lokal speichern“ als
Hauptaktion hervor. „Auf Nostr veröffentlichen“ verlangt zusätzlich einen Dialog,
der öffentliche Bildspeicherung und dauerhafte Kopien erklärt. Lokales Speichern
bleibt auch danach der Standard. Optionale Adressen und Community-Optionen lassen
sich ohne Verlust der Eingaben zuklappen. Die Kontoverwaltung beginnt mit dem aktiven Profil und seiner öffentlichen Konto-ID
zum Kopieren oder als QR-Code. Zwei dauerhaft sichtbare Cards erklären, wer den
privaten Schlüssel verwaltet: CruxCoach auf diesem Gerät oder die separate App Amber.
Bei genügend Platz stehen sie nebeneinander. Die lokale Schlüsselsicherung führt
von der Erklärung über Geräteauthentifizierung und Kopieren zur ausdrücklichen
Bestätigung der sicheren Aufbewahrung. Kopieren allein bestätigt keine Sicherung;
Boulder und Listen benötigen zusätzlich ein Daten-Backup. Bei Amber erfolgt die
Schlüsselsicherung in Amber. Vorhandene lokale Kopien bleiben erhalten; ihr Entfernen
verlangt eine zweite Bestätigung.
Import und Methodenwechsel zeigen vorab die öffentliche Ziel-Konto-ID. Ein
Methodenwechsel beim selben Konto erhält dessen Sync-Metadaten; für ein anderes
Konto bleibt die bestehende Trennung der Daten erhalten. Ohne lokale Schlüsselkopie
wird ein Import angeboten, statt beim Trennen eine neue Identität zu erzeugen.
Private Schlüssel bleiben beim Import zunächst verdeckt; der Screenshot-Schutz bleibt aktiv.

## LED-Effekte

*Einstellungen → Board & Bluetooth → LED-Effekte* (und das Menü eines Boulders,
solange ein Board mit Effekten verbunden ist) bringen den leuchtenden Boulder in
Bewegung. Standard ist **Keine**: Der Boulder behält seine normalen Farben.
Bei **Puls** wird jeder Griff in seiner Farbe heller und dunkler, **Regenbogen**
lässt alle Farben langsam durch den Farbkreis wandern, **Wechselblitz**
wechselt blinkend zwischen den CruxCoach- und den Kilter-Farben, und beim
**Chaosblitz** springen die Farben, wobei Startgriffe, Zwischengriffe,
Topgriffe und Tritte unterscheidbar bleiben. Die sanften Effekte stehen vorn, die
blinkenden hinten mit Blitz-Symbol; was jeder Effekt tut, erklärt das Info-Symbol
der Karte. Eine Auswahl wirkt sofort an der Wand, die Wand ist also die Vorschau.
Eine Statuszeile sagt, was der Effekt gerade tut (läuft, wartet auf einen Boulder,
pausiert, beendet, kein Board – dann mit „Board verbinden“). Die Effekte
sehen aus und laufen genau wie beigetragen; einen Tempo-Regler gibt es nicht.

Effekte zeigt ein verbundenes Kilter Board, bei Bouldern mit bis zu 120
leuchtenden LEDs; andere Boards behalten ihre normalen Farben (eine Liste,
`LedEffectSupport`, legt die Boards fest). Die übrigen Aurora-Boards würden über
dieselben Pakete funktionieren und warten auf einen Gerätetest.

Blinken: Die beiden Stroboskope beginnen höchstens alle 333 ms einen neuen Frame
und wechseln die Farbe damit höchstens dreimal pro Sekunde (WCAG 2.3.1 erlaubt
drei Blitze, also sechs Wechsel, pro Sekunde). Vor dem ersten Einschalten fragen
sie einmal nach, und solange in Android „Animationen entfernen“ an ist, jedes Mal –
ein Hinweis, keine Sperre. Puls und Regenbogen ändern sich allmählich.

Andere zuerst: Was du sendest, die Routenwiedergabe, die Oster-Animation,
Wand-Spiele und Griffe putzen haben immer Vorrang; der Effekt wartet oder
pausiert. Effekt-Frames zählen nicht als Aktivität: Das automatische Trennen gibt
ein Board, das nur ein Handy zulässt, weiterhin pünktlich frei, und vorher werden
die normalen Farben des Boulders zurückgeschrieben. Nach 15 Minuten auf demselben
Boulder endet ein Effekt (erneut senden startet ihn neu). Beim Verlassen der App
endet er mit den normalen Farben, außer *Auch in anderen Apps* ist an
(Standard: aus): Dann hält eine Benachrichtigung mit **Stopp** ihn für diese
15 Minuten am Laufen, nur solange Benachrichtigungen sichtbar sind. Das Handy
bleibt so lange mit dem Board verbunden, und es gibt keinen Wake Lock – hält
Android die App an, endet der Effekt. Idee und erste Fassung stammen von dapeebb
(PR #21); Spec `docs/specs/0.2.5/FEAT-074-led-animations.md`.

## Boardkarte

Die Karte zeigt je Standort einen Marker in Farbe und Buchstabe seiner Board-Familie (Kilter rot „K“, MoonBoard gelb „M“, Tension schiefergrau „T“, …); ein Standort mit mehreren Familien bekommt je Familie ein Tortenstück. Nahe Standorte werden zu neutralen Zahlenblasen zusammengefasst, die die Farbe einer Familie annehmen, wenn die Board-Auswahl genau eine übrig lässt. Ab Stadtzoom stehen die Hallennamen unter den Markern. Der Board-Chip oben listet jede Familie mit Marker und Anzahl und ist damit zugleich die Legende; der Filter-Chip nennt die Zahl weiterer aktiver Filter.

Das Sheet unten listet die Orte im sichtbaren Kartenausschnitt, die nächsten zur Kartenmitte zuerst (höchstens 50, mit der echten Gesamtzahl), und zeigt einen angetippten Ort: Name, Ort, Boards, Route, Website und Telefon im eingeklappten Sheet; je Board Größe, Winkelbereich, Aufbau und LEDs, die Öffnungszeiten und die Kontaktzeilen beim Hochziehen. Angezeigt wird nur, was die Daten enthalten. Öffnungszeiten erscheinen genau so, wie die Halle sie veröffentlicht hat (kuratiert von cruxcoach.org); ob gerade geöffnet ist, berechnet die App nicht, weil Zeitzone und Feiertage des Ortes nicht in den Daten stehen.

Die Karte öffnet dort, wo sie verlassen wurde; beim ersten Öffnen zeigt sie die Boards des eigenen Landes, abgeleitet aus der Zeitzone („Europe/Vienna“ → Wien im mitgelieferten Ortsindex → Österreich) oder sonst aus der Spracheinstellung – ohne Berechtigung. „Mein Standort“ fragt die Standortberechtigung erst beim Antippen ab (genau oder ungefähr, nach Wahl), zeigt dann einen blauen Punkt mit Genauigkeit, rahmt den Standort mit den drei nächsten Boards ein, die zu den Filtern passen, und sortiert die Liste nach Entfernung mit Angabe je Zeile. Für die Position zeigt die App sofort die neueste Position, die das Telefon schon kennt (auch von anderen Apps), und fragt alle Standortquellen, die das Telefon erlaubt, gleichzeitig ab (auch GPS, auch bei „ungefähr“), bis die erste Antwort kommt – so wie eine Karten-App weiter zuhört: Eine Position aus den letzten zwei Minuten ist die Antwort, eine aus der letzten halben Stunde wird bis zu 45 s verfeinert, sonst sucht sie ohne Zeitgrenze, bis eine Position kommt, nach 10 s mit dem Hinweis „wird noch gesucht“ und „Abbrechen“. Die Suche endet mit „Abbrechen“ oder beim Verlassen des Bildschirms und pausiert, solange die App im Hintergrund ist; dort ortet sie also nie. Ein Problem meldet sie nur aus einem Grund, gegen den man etwas tun kann: keine Berechtigung, Standort ausgeschaltet (auch während der Suche) oder keine Standortquelle auf dem Telefon. „Abgebrochen“ und „keine Standortquelle“ haben eine zweite Zeile, was versucht wurde (genau oder ungefähr, aktive und gefragte Quellen, gesehene und genutzte GPS-Satelliten, Wartezeit; nie eine Position). Beim Öffnen der Hallensuche mit schon erteilter Berechtigung sucht sie nur kurz und still. Der Standort bleibt im Speicher des Geräts und wird weder gespeichert noch gesendet. Drehen und Kippen sind aus; im dunklen Design kommt ein dunkler Kartenstil.

## Halle in der Nähe finden

Die Hallensuche hinter dem Board-Picker („Weiß nicht?“) hat „Hallen in meiner Nähe“: die zehn nächsten Hallen im Umkreis von 100 km mit einem Board, das CruxCoach unterstützt, die nächste zuerst, jeweils mit Boards und Entfernung; ein Tipp bietet wie gewohnt die Boards der Halle an. Der Board-Dialog selbst hat „Halle in deiner Nähe finden“, das die Suche direkt so öffnet. Beides fragt die Standortberechtigung erst bei diesem Tipp ab; ist sie erteilt, zeigt die Suche die Hallen in der Nähe gleich beim Öffnen (ohne Getipptes zu überschreiben). Solange die synchronisierten Hallendaten noch nicht auf dem Gerät sind (erster Start im Onboarding), nutzen Suche und „In meiner Nähe“ den mitgelieferten Snapshot der Board-Karte und funktionieren damit von Anfang an offline.

Auf der Karte öffnet ein Board mit bekanntem Layout seine Climbs direkt („Climbs für dieses Board ansehen“). Ein Board, das CruxCoach steuern kann, dessen Layout oder Größe die Daten aber nicht nennen (Tension, Grasshopper, Decoy, So iLL, Touchstone, Quantum, ein MoonBoard unbekannter Variante), bietet stattdessen „Dieses Board wählen“: dieselbe Hallensuche mit diesem Ort schon geöffnet; das gewählte Board geht weiter in den Board-Browser.

## Statistik der Boardkarte

Die Kartenstatistik zählt alle erfassten Boards im geladenen Kartendatensatz, unabhängig von den Kartenfiltern. Ein Standort kann mehrere Boards enthalten. Marken- und Layout-Verteilung berücksichtigen alle Board-Familien; Layouts werden je Marke gruppiert und fehlende Angaben als unbekannt angezeigt. Zugang, Verstellbarkeit, Länder und bekannte Größen verwenden denselben Datensatz.

## Training und Ernährung (0.2.5)

Der Trainingsbereich („Training & Ernährung“ im Hauptmenü) hat vier Tabs:
Heute, Training (Workouts und Übungsbibliothek), Ernährung und Fortschritt.
**Heute** schlägt ein Training vor – aus Wochenplan, Klettertagen, Check-in,
Fingerlast der letzten Tage, Ausrüstung des gewählten Orts und dem, was der
Coach gelernt hat; jede Übung auf der Karte lässt sich tauschen, weglassen oder
nie mehr vorschlagen, die Gründe stehen hinter „Warum?“. Vorschläge sind nie ein
Zwang: Der Nutzer kann immer selbst anpassen, und Sicherheitsregeln
(Verletzungen, Schutz für junge Kletternde und Einsteiger, Fingerlast) gehen
vor Vorlieben. Der Coach lernt mit Maß aus Tausch und Änderungen – abgelehnte
Übungen ruhen Tage bis Wochen und kommen nicht ständig wieder –, und „Was der
Coach gelernt hat“ zeigt jeden Punkt und vergisst ihn auf Wunsch.

**Ernährung** folgt dem Trainingstag mit offenen Zielen und warnt mit Zahlen,
statt etwas zu sperren („warnen statt sperren“). Lebensmittel kommen aus den
mitgelieferten Daten von BLS 4.0, USDA und Open Food Facts, per Barcode,
Beschreibung oder einem optionalen Fotomodell auf dem Gerät (nur auf Anfrage
geladen).

**Comeback-Plan** nach einer Verletzung ist eine Trainingshilfe, kein
Medizinprodukt: Der Nutzer trägt ein, was Ärztin, Arzt oder Physio gesagt haben,
und wählt die Stufe; die App stellt keine Diagnose, wählt oder wechselt nie
selbst eine Stufe und sagt auf jeder Comeback-Fläche, dass sie kein Ersatz für
den Arztbesuch ist. Heil- und Behandlungswörter kommen nicht vor
(`HealthWordingTest`).

**Daten:** alles in einer eigenen SQLCipher-Datenbank je Konto
(`cruxcoach_athlete_<Pubkey-Präfix>.db`, Schema in `sqldelight/athlete`), erst
bei Bedarf geöffnet, nie beim App-Start. Sicherungen tragen sie als zusätzlichen
Teil `athlete` (Umschlag Version 3, vorwärtskompatibel gelesen); Training, Körper
und Ernährung sind standardmäßig dabei, Verletzungen und Comeback-Tagebuch
(`HEALTH`) nur mit Schalter. Health Connect ist optional, ein Schalter je
Richtung.

## Orientierung im Quellcode

Die [Quellcode-Tabelle der englischen Fassung](../en/CORE_CONCEPTS.md#source-map)
verlinkt Board-Fähigkeiten, Repository-Modelle, SQL-Schemata, Filter,
Statistik samt Tests, Player, Community-Publishing, Backup, Update-Prüfung sowie
Training, Coach, Comeback-Plan, Ernährung, Health Connect und LED-Effekte.
Sie ist die gemeinsame Pfadreferenz für beide Fassungen.

Android-UI, BLE, Hintergrundarbeit und Dependency Injection liegen unter
`androidApp/src/main/java/com/cruxcoach/android/`; gemeinsame Kotlin-Fachlogik
und SQLDelight unter `shared/src/commonMain/`. Gemeinsamer Code allein ist
noch kein veröffentlichter iOS-Client.

APK-Signierung, vertrauenswürdige Katalog-Publisher und persönliche
Nostr-Identität sind getrennte Vertrauensbereiche. Ein Hash prüft Bytes,
nicht deren Autorisierung. Updates prüfen zusätzlich Signaturidentität bzw.
Signaturhistorie. Feature-Veröffentlichung hat eigene Publisher- und
Receipt-Anforderungen. Vor Änderungen an diesen Grenzen gelten
[SECURITY](../../SECURITY.md) und der [Release-Status](../RELEASE_GITHUB.md).
