# Prüfung der Verschlüsselung und des Servers

Was in Phase 10 geprüft wurde, wie das Schlüsselverzeichnis bewertet ist und was eine externe Prüfung noch leisten muss.

**Stand: Eine externe Prüfung gab es nicht.** Alles hier ist eine eigene Durchsicht mit eigenen Tests. Bis eine unabhängige Stelle geprüft hat, wirbt Lumora nicht mit „Ende-zu-Ende-verschlüsselt“.

## Eigene Durchsicht (31.12.2026)

Gelesen wurde der Server aus Sicht eines Angreifers: Verbindungen, Anmeldung, REST, Dateien, Chat, Gruppen, Freunde, Status, Verwaltung, Meldungen, Betrieb. Alle Befunde sind behoben:

| Befund | Folge | Lösung | Test |
|---|---|---|---|
| Wartende Antworten wurden nur gezählt, nicht gemessen | Ein Konto, das viel abfragt und nichts liest, füllt den Speicher | höchstens 4 MB je Verbindung | `WsServerTest` |
| IPv6 zählte je Adresse | Ein Anschluss hat davon unbegrenzt viele, die Grenzen galten nicht | gezählt wird je `/64` | `WsServerTest`, `ReleaseServiceTest` |
| Anmeldung nahm bis zu 4 MB an | Speicher ohne Konto belegbar | 4 KB | `ReleaseServiceTest` |
| Übertragungen ohne Zeitgrenze | Wenige langsame Verbindungen sperren Dateien für alle | 8 je Konto, 128 insgesamt, Zeit nach Größe | `FileTest` |
| Anfragen über HTTP liefen in virtuellen Threads. Unter Java 21 (Live-Server) hält ein wartender Lesevorgang dabei einen Prozessor fest | So viele langsame Übertragungen, wie der Server Prozessoren hat, hielten auch Chat und Freunde an. Gefunden vom neuen Test, unter Java 25 nicht zu sehen | gewöhnliche Threads, höchstens 400 | `FileTest` unter Java 21 |
| Entfernte kamen mit einem alten Gruppenlink zurück | Entfernen wirkte nicht | Entfernen schließt alle Links | `GroupChatTest` |
| Anmeldungen standen für immer im Protokoll, Namen im Log | wer wann gespielt hat | 30 Tage, das Übrige 365, keine Namen im Log | `AccountTest` |
| nginx schrieb Adressen und Pfade ins Log | dasselbe | eigenes Format ohne beides | `server.yml` |
| Datenbanktreiber mit bekannten Lücken | nur mit einer bösartigen Datenbank ausnutzbar | 42.7.15, `audit.yml` prüft jetzt auch Java | `audit.yml` |
| Dumps wurden nie gelesen | Eine kaputte Sicherung fällt erst im Notfall auf | jeder Dump wird nach dem Schreiben gelesen | `server.yml` |

Bewusst so gelassen: Wer eine Nachricht meldet, die auf eine fremde Datei verweist, hält diese verschlüsselte Datei 180 Tage fest. Die Zahl der Meldungen am Tag ist begrenzt.

## Lasttest

1000 Spieler zugleich auf einer Maschine von GitHub, der Server mit 512 MB und Java 21 wie im Betrieb (`LoadTest` in `server.yml`, 31.12.2026):

| Gemessen | Ergebnis |
|---|---|
| alle Anfragen im Spielbetrieb | 99 % unter 48 ms |
| verschlüsselte Nachrichten senden | 99 % unter 74 ms |
| alle verlieren die Verbindung und kommen zugleich zurück | 900 Anmeldungen je Sekunde, nichts verloren |
| danach melden alle zugleich ihre Geräte und Schlüssel | bis 7 Sekunden |
| Speicher des Servers | 50 MB |

Die Geräte sind die erste Grenze: Jedes wird einzeln in der Datenbank gespeichert, und die Clients warten höchstens 15 Sekunden. Kommen deutlich mehr als 1000 Spieler im selben Moment zurück,
muss der Server das bündeln. `ManyFriendsTest` prüft dazu, dass eine Statusänderung 500 Freunde in weniger als 2 Sekunden erreicht.

## Schlüsselverzeichnis

**Heute:** Der Server gibt zu jedem Konto die Geräteliste heraus, unterschrieben mit der Identität des Kontos. Clients merken sich die erste Identität, warnen bei jeder anderen und bei älteren
Listen, und zwei Spieler können ihre Sicherheitsnummer vergleichen ([README.md](README.md), „Vertrauen“).

| Angriff eines gekaperten Servers | Wird er bemerkt? |
|---|---|
| Gerät in eine bekannte Liste schmuggeln | ja, die Unterschrift fehlt |
| andere Identität für einen bekannten Kontakt | ja, `Changed` |
| ältere Liste | ja, `Rollback` |
| falsche Identität beim **ersten** Kontakt | nur durch Vergleichen der Sicherheitsnummer |
| neue Liste **zurückhalten**, etwa nach dem Widerruf eines gestohlenen Geräts | nicht sofort. Beim Widerruf wird jede Gruppe neu verschlüsselt. Wer den Schritt nicht bekommt, kann danach nichts Neues vom anderen lesen |

Die letzte Zeile folgt aus dem Aufbau, einen eigenen Test dafür gibt es nicht.

**Ein öffentliches, nur wachsendes Verzeichnis** (Key Transparency) würde die beiden letzten Zeilen nachträglich sichtbar machen. Entscheidung: **jetzt nicht.**

- Es hilft nur, wenn jemand Unabhängiges mitliest. Ohne ihn kann derselbe gekaperte Server zwei Spielern zwei Verzeichnisse zeigen.
- Es verrät, wann ein Konto Geräte hinzufügt oder entfernt, sofern das nicht eigens verborgen wird.
- Der Vergleich der Sicherheitsnummer schützt schon heute vor demselben Angriff, wenn er benutzt wird.

Neu bewerten, sobald es eine unabhängige Stelle zum Mitlesen gibt. Ein kleinerer Schritt davor: Jede Nachricht nennt authentisch die Nummer der eigenen Geräteliste. Dann merkt ein Kontakt sofort,
wenn ihm eine neuere fehlt. Das ändert das Format der Nachrichten in Launcher und Spiel zugleich und ist nicht gebaut.

## Auftrag für eine externe Prüfung

| Teil | Wo | Fragen |
|---|---|---|
| Bibliothek | `launcher-tauri/src-tauri/crates/lumora-e2ee` | Gebrauch von OpenMLS, Vertrauen, Mitgliedschaft und Rechte, Speicher und Löschen, Umgang mit Fehlern |
| Anbindung ans Spiel | `crates/lumora-e2ee-jni`, `lumora-core/.../social/` | Übergabe der Schlüssel, Grenzen zwischen Java und Rust |
| Formate | `docs/social-e2ee/`, `cases.json` | Eindeutigkeit, Trennung der Zwecke, Franking, Links, Dateien |
| Server | `lumora-social-server` | Anmeldung, Rechte, was er über Beziehungen und Zeiten erfährt, Unsichtbar-Modus |
| Betrieb | `packaging/server` | Dienst, nginx, Sicherungen, Update |

Dazu ein Penetrationstest gegen eine eigene Testinstanz mit `install.sh`, nie gegen den laufenden Server. OpenMLS selbst wurde 2026 extern geprüft, unser Gebrauch davon nicht.
