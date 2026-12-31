# Verschlüsselter Direktchat: Formate und Regeln

Phase 4 des [Plans](../SOCIAL_SYSTEM_PLAN.md). Baut auf den Schlüsseln und Geräten aus [README.md](README.md) auf, dieselbe Schreibweise gilt hier.

**Eine Umsetzung für beide Clients:** Alles auf dieser Seite, was ein Client tun muss, steht einmal in der Crate `lumora-e2ee`: `Courier` (was als Nächstes gesendet,
bestätigt oder gefragt wird) und `commands::run` (JSON hinein, JSON heraus). Launcher (`src/social/chats.rs`) und Spiel (`dev.lumora.social.e2ee.Chats`) schicken nur die Anfragen
weiter, die dabei herauskommen, und zeigen an. Jeder tut das in einem eigenen Thread, nie im Render-Thread oder in dem der Verbindung.

## Gruppe

Ein Direktchat ist eine MLS-Gruppe (RFC 9420, Suite `0x0001`) aus allen Geräten beider Spieler, höchstens 16. Die Gruppen-ID sind 32 Zufallsbytes.

- Nur `PrivateMessage` und `Welcome`. Alles andere wird vor dem Verarbeiten abgelehnt, damit auch externe Commits.
- Ein Commit enthält nur `Add` und `Remove` seines Absenders und immer einen neuen Schlüssel für ihn. Andere Vorschläge und solche als Verweis (auch `SelfRemove`)
  machen die Gruppe unbrauchbar. Die Gruppe hat keine Erweiterungen.
- Keine Schlüssel alter Epochen (`max_past_epochs` 0) und keine übersprungener Nachrichten (`out_of_order_tolerance` 0). Das geht, weil jedes Gerät alles in genau
  der Reihenfolge des Servers verarbeitet.
- Nachrichten sind auf Vielfache von 512 Bytes aufgefüllt.

**Wer dazugehört, entscheidet nie der Server.** Jedes Blatt im Baum muss zu einem Gerät aus der angenommenen Geräteliste eines der beiden Spieler passen (Schlüssel und
Credential). Steht ein Gerät im Baum, für das das nicht gilt, wird es vor der nächsten eigenen Nachricht entfernt. Von ihm Gesendetes zeigt der Client nicht, bis es in einer
angenommenen Liste steht. Der Name des Absenders kommt aus dem geprüften Blatt.

Einen Commit gibt es **nur, wenn der Spieler gerade etwas senden will**. Kein Client ändert von selbst etwas an einer Gruppe: Das würde bei „Unsichtbar“ verraten, dass er da ist.

Vor dem Senden:

| Lage | Schritt |
|---|---|
| keine Gruppe, der Server hat eine andere, oder das Gerät ist nicht (mehr) darin | neue Gruppe |
| ein Gerät im Baum ist nicht angenommen, gesperrt oder für den Server nicht mehr Mitglied | entfernen |
| ein angenommenes Gerät fehlt und der Server hat Pakete von ihm | Paket holen, prüfen, hinzufügen |
| 100 eigene Nachrichten oder 7 Tage seit dem letzten eigenen Schlüssel | leerer Commit |

Entfernen, Hinzufügen und Erneuern sind ein Commit. Eine neue Gruppe ist immer möglich, sie braucht mindestens ein Gerät des Partners. Der alte Verlauf bleibt auf den Geräten.

## Inhalt einer Nachricht

```
u8  1           Version
u8  Art
16  ID          Zufall; damit beziehen sich spätere Nachrichten auf diese
32  Zufall      Schlüssel für den Nachweis, siehe „Nachweis einer Meldung“
```

| Art | Danach | Bedeutung |
|---|---|---|
| 1 Text | `u8 weitergeleitet (0/1) · 16 Zitat (Nullen: keins) · u8 n · n × 16 Erwähnte · u8 Dateien · je Datei wie unten · u8 Link (0/1) · dann Adresse, Titel, Beschreibung · u16 Länge · UTF-8` | leer nur mit Dateien |
| 2 Bearbeiten | `16 Ziel · u16 Länge · UTF-8` | nur der Absender des Ziels |
| 3 Löschen | `16 Ziel` | nur der Absender des Ziels |
| 4 Reaktion | `16 Ziel · u8 Code` | je Spieler eine, `0` nimmt sie zurück, `1` bis `8` |
| 5 Anheften | `16 Ziel · u8 an (0/1)` | beide Spieler, höchstens 20 |
| 6 Gelesen | `16 Ziel` | bis einschließlich dieser Nachricht |

- Die Reaktionen 1 bis 8 sind `+1`, `heart`, `joy`, `open_mouth`, `cry`, `angry`, `fire`, `tada` (gemoji-Namen), im Spiel und im Launcher dieselben.
- Bearbeiten, löschen, anheften, zitieren und mit einer Reaktion versehen lässt sich nur eine Nachricht, die beim Server angekommen ist.
- Eine Datei: `16 ID · 32 Schlüssel · 32 SHA-256 des Geheimtexts · u32 Größe · u8 Art (Datei, PNG, JPEG, GIF, WebP) · u16 Breite · u16 Höhe · u16 Länge · Name`. Höchstens 10, der Name bis 255 Zeichen.
- Texte in der Nachricht stehen immer als `u16 Länge · UTF-8`. Adresse eines Links bis 1000 Byte, Titel 120, Beschreibung 200 Zeichen. Wer den Text ändert, entfernt damit den Link-Teil.
- `:name:` im Text ist ein Emote oder Emoji (gemoji-Namen, dazu die von Lumora). Einen unbekannten Namen zeigt der Client als Text.
- Text hat 1 bis 500 Zeichen (Codepoints). Steuer- und Formatzeichen außer Zeilenumbruch und `§` werden beim Senden **und** beim Empfangen entfernt.
- Unbekannte Version oder Art unter 128: Der Client zeigt „Nachricht aus einer neueren Version“. Arten ab 128 werden still übergangen.
- Reaktionen, Lesebestätigungen und kurze Texte sind außen gleich groß. Der Server sieht nur: Konto, Gerät, Uhrzeit, Größe.
- Lesebestätigungen verschickt der Client nur, wenn der Spieler sie erlaubt, der andere den Online-Status sehen darf und der Spieler nicht unsichtbar ist. Der Server kann
  das nicht erzwingen, weil er sie nicht erkennt; gesendet wird sie erst gar nicht.
- Die Uhrzeit einer Nachricht ist die, zu der sie beim Server ankam.

## Protokoll

Fähigkeit `e2ee.chat`. Alle Befehle brauchen eine Verbindung, die ihr Gerät mit `device.hello` bewiesen hat, sonst `device.not_signed_in`. Bytes in Base64.

Der Server führt je Gespräch eine Reihe aus **Einträgen**. Ihre Nummer `n` wächst über den ganzen Server. Ein Eintrag wartet für jedes Zielgerät, bis es ihn bestätigt, höchstens
30 Tage. Hat ihn jedes Gerät bestätigt, wird er gelöscht.

```
{n, uuid, group, epoch, kind: "message"|"commit"|"welcome", id, at, data?}
```

`uuid` ist der andere Spieler, aus Sicht des Empfängers. **Das sendende Gerät bekommt seinen eigenen Eintrag auch, ohne `data`**: Erst dadurch zählt eine Nachricht als gesendet und ein
Commit als angenommen. Damit übersteht jeder Vorgang einen Verbindungsabbruch ohne Doppelungen.

| Befehl | Felder | Antwort |
|---|---|---|
| `mls.state` | `uuid` | `group` (null: keine), `epoch`, `members`, `missing` (gültige Geräte mit Paketen, die nicht Mitglied sind) |
| `mls.create` | `uuid, id, group, replaces, welcome, members` | `n` |
| `mls.commit` | `uuid, id, group, epoch, commit, welcome?, add, remove` | `n` |
| `mls.send` | `uuid, id, group, epoch, data, proof` (32 Byte) | `n` |
| `file.new` | `size, hash` | `id, ticket` |
| `file.open` | `id` | `size, ticket` |
| `file.drop` | `ids` | – |
| `mls.sync` | – | `entries`, `more` |
| `mls.ack` | `n` | keine; bestätigt alles bis einschließlich `n` |
| `mls.lost` | `uuid, group` | das Gerät kann die Gruppe nicht mehr lesen und ist kein Mitglied mehr |
| `typing` | `uuid` | keine |
| `conv.archive` | `conv, on` | – |

`welcome.archived` nennt die archivierten Unterhaltungen des Kontos. `keys.claim` kennt `devices`: Pakete nur für diese Geräte.

Vom Server: `mls.entry` (ein Eintrag), `mls.changed {uuid}` (Mitglieder oder fehlende Geräte sind andere, neu fragen), `typing {uuid}`, `conv.archived {conv, on}`.

Regeln des Servers:
- `mls.create` nur, wenn `replaces` die jetzige Gruppe ist (null, wenn es keine gibt). `mls.commit` und `mls.send` nur mit jetziger Gruppe und Epoche. Sonst `chat.stale_epoch`, und zwar
  **nach** allen Einträgen, die dem Client noch fehlen.
- Genau ein Commit je Epoche. Er erhöht sie um 1.
- `mls.send` und `mls.commit` nur von Mitgliedern, sonst `chat.not_member`. Mitglieder sind nur gültige Geräte beider Spieler.
- Ist ein Mitglied nicht mehr gültig, bekommt es sofort nichts mehr, und `mls.send` wird mit `chat.rekey` abgelehnt, bis ein Commit es entfernt hat.
- Senden darf nur, wer nach den Regeln des alten Chats schreiben darf: befreundet, nicht blockiert, nicht stumm, Privatsphäre.
- Ein Gerät hat nur eine Verbindung, über die der Chat läuft: die, die zuletzt `mls.sync` geschickt hat. Auf jeder anderen gibt es `chat.sync_first`. Was über eine alte Verbindung noch
  unterwegs war, ist damit beim Abgleich entweder dabei oder kommt nie an.
- `mls.sync` macht die Verbindung zur einzigen des Geräts, liefert ältere Einträge seitenweise und danach neue von selbst.
- Holt ein Gerät 30 Tage nichts ab oder warten mehr als 5000 Einträge eines Gesprächs, verfallen sie, und es ist kein Mitglied mehr.
- `typing` wird nur weitergegeben, wenn der andere den Online-Status sehen darf, höchstens alle 3 Sekunden, und nie gespeichert.
- Größen: Nachricht 4 KB, Commit und Welcome je 32 KB. Eine Seite von `mls.sync` hat höchstens 200 Einträge und 256 KB.
- Limits (ab Werk, änderbar): 30 Nachrichten in 10 Sekunden, 120 neue Gruppen und Commits je Stunde und Konto, davon 20 je Partner, 600 Abfragen je Minute.
- Ein Gerät ohne passende Gruppe meldet `mls.lost` für jede Nachricht wieder, die es nicht zuordnen kann. Der Server zählt nur die erste.

**Pakete:** Wem ein Spieler seinen Online-Status nicht zeigt, der bekommt immer das Notfall-Paket. Ein unsichtbarer Spieler darf sich nicht von einem unterscheiden, der offline ist: Seine
neuen Pakete nimmt der Server nicht an, er fragt auch nicht danach, und das Notfall-Paket ersetzt er nur, wenn es älter als 21 Tage ist (sonst wäre es bald abgelaufen). In jedem Paket steht der
Tag, an dem es entstand. `mls.lost` zählt erst, wenn der Spieler wieder sichtbar ist. Von einem Gerät gibt es höchstens 25 normale Pakete in 24 Stunden, danach das Notfall-Paket: So bleiben die privaten Teile unter der Grenze
von 1000.

## Auf dem Gerät

Verlauf, Gruppen und Ausgang liegen in `launcher.db` und `game.db` (`user_version` 2), verschlüsselt. **Ein neues Gerät beginnt leer.** Entschlüsseln, in den Verlauf schreiben und den Schlüssel löschen ist
eine Transaktion; bestätigt wird erst danach.

Ausgang: Eine Nachricht steht zuerst im Verlauf und im Ausgang. Verschlüsselt wird sie erst direkt vor dem Senden und mit der Epoche zusammen abgelegt. Nach einem Abbruch wird erst abgeglichen; was dann noch im
Ausgang ist, war nie angekommen. Stimmen Gruppe und Epoche, gehen dieselben Bytes noch einmal hinaus, sonst wird neu verschlüsselt.

Lässt sich eine Nachricht nicht lesen, steht an ihrer Stelle ein Hinweis. Lässt sich ein Commit oder ein Welcome nicht verarbeiten, meldet das Gerät `mls.lost`.

Archivierte Unterhaltungen erscheinen wieder oben, solange etwas darin ungelesen ist. „Löschen“ des Verlaufs und „Nur hier entfernen“ gelten für das eine Gerät.

**Hinweise von Windows und macOS** nennen nur den Namen des Freundes und „Neue Nachricht“, nie den Text: Das System hebt Hinweise unverschlüsselt auf der Platte auf. Die Hinweise im Spiel
zeichnet Lumora selbst, sie zeigen den Text.

**Lange liegende Einladungen:** Ist der private Teil des Pakets abgelaufen, bis ein Gerät sein Welcome abholt, meldet es ebenfalls `mls.lost`. Wer als Nächstes schreibt, lädt es neu ein, oder es macht
selbst eine neue Gruppe. Die Nachrichten dazwischen kann es nicht lesen.

## Alter Chat

Unterhaltungen ohne Verschlüsselung bleiben für Clients bis 0.4.6 wie sie sind. Neue Clients zeigen sie nur zum Lesen, gekennzeichnet als „Nicht verschlüsselt“, und schreiben dort nie.
Hat der andere noch kein Gerät mit Schlüsseln, wird nicht gesendet, und die Oberfläche sagt warum. Die Einstellung `chat.plain.dm` (Standard 1) schaltet das Schreiben im alten Direktchat für
alle ab: Der Server antwortet dann `chat.plain_off` mit einem Text, der zum Aktualisieren auffordert. Alte Nachrichten löscht niemand ohne ausdrückliche Freigabe.

## Dateien

Fähigkeit `files`. Der Server erfährt weder Namen noch Art noch Chat einer Datei, nur wer sie wann hochlädt und ihre gerundete Größe.

- **Verschlüsselung:** Jede Datei bekommt einen eigenen zufälligen Schlüssel für XChaCha20-Poly1305 (mit Nonce null, weil jeder Schlüssel nur einmal benutzt wird). Verschlüsselt wird die ganze Datei auf einmal, bei 25 MB
  braucht es keine Blöcke. Vorher wird sie auf eine Padmé-Größe aufgefüllt (mindestens 512 Byte, höchstens 12 % mehr). Schlüssel und Hash stehen nur in der Nachricht.
- **Bilder** verlieren vor dem Senden alles außer dem Bild: Standort, Kamera, Kommentare, Anhängsel. Beschädigte Bilder und solche mit mehr als 16384 Pixeln je Seite oder 50 Millionen Pixeln werden abgelehnt. Der Empfänger zeigt
  ein Bild nur, wenn es wirklich eines dieser Formate ist, und räumt es vorher noch einmal auf.
- **Übertragung:** Über die Verbindung holt sich der Client ein Ticket. Damit geht genau eine Übertragung einer Datei: `PUT` oder `GET /api/v1/social/files/{id}` mit `Authorization: Bearer <Ticket>`, innerhalb von 10 Minuten.
  Der Server prüft Größe und Hash, bevor er eine Datei annimmt. Erst wenn alle Dateien dort sind, wird die Nachricht geschrieben. Geht etwas schief, nimmt `file.drop` sie wieder weg.
- **Laden** darf, wer angemeldet ist und die ID kennt. Sie ist 128 Bit Zufall und steht nur in der Nachricht; ohne deren Schlüssel nützt die Datei nichts.
- **Kontingente** (ab Werk, änderbar): 25 MB je Datei, 250 MB Hochladen und 2000 MB Laden je Konto und Tag, 20 GB auf dem ganzen Server, 30 Tage Aufbewahrung, 60 neue Dateien in 10 Minuten, 300 Abrufe je Minute. Unter 3 GB freiem
  Platz nimmt der Server nichts mehr an.
- **Nicht auf Viren geprüft:** Das kann der Server nicht, weil er nichts lesen kann. Beim Speichern steht das dabei, und Windows und macOS bekommen die Markierung „aus dem Internet“. Lumora öffnet nie etwas von selbst.
- **Auf dem Gerät:** Der Launcher hebt höchstens 200 MB Dateien auf, nur verschlüsselt. Das Spiel hebt nichts auf der Platte auf.

**Link-Vorschau:** Nur auf Klick des Absenders. Sein Gerät ruft die Seite auf, nur über `https`, nie Adressen im Heimnetz, und schickt Titel und Beschreibung mit. Empfänger laden nichts nach und sehen immer die echte Adresse.

## Melden

Der Spieler wählt bis zu 20 Nachrichten aus und sieht vorher genau, was die Moderation bekommt, auch Dateien. Eine Meldung löst nie von selbst eine Strafe aus. Das ist die einzige Stelle, an der der Server den
Text einer Nachricht erfährt.

### Nachweis einer Meldung (Message Franking)

Niemand kann eine Meldung erfinden oder ändern, und der Server erfährt trotzdem nichts über nicht gemeldete Nachrichten.

1. Der Absender bildet `Wert = HMAC-SHA256(Schlüssel aus der Nachricht, "Frank" · Inhalt ohne den Schlüssel)` und schickt ihn als `proof` neben dem Geheimtext.
2. Der Server bestätigt ihn: `Stempel = HMAC-SHA256(Serverschlüssel, "Stamp" · Wert · Absender · Zeit · Unterhaltung)`. Er speichert keinen Stempel, jeder Empfänger bekommt `Wert · Stempel` mit der Nachricht.
3. Das Gerät des Empfängers rechnet den Wert nach. Passt er nicht, zeigt es die Nachricht nicht: Nichts ist lesbar, was sich nicht melden lässt.
4. Eine Meldung enthält je Nachricht `{content, at, stamp}`, bei Gruppen dazu `chat`. Der Server rechnet beide Schritte nach. Stimmt ein Byte, die Zeit, der Absender oder die Unterhaltung nicht, lehnt er die ganze Meldung mit
   `report.not_proven` ab.

Gemeldete Dateien bleiben 180 Tage. Das Team lädt sie mit dem Schlüssel aus der gemeldeten Nachricht. Nachrichten aus der Zeit vor dem Nachweis lassen sich nicht melden. Den Serverschlüssel gibt es nur in der Datenbank: Geht er verloren,
sind ältere Nachrichten nicht mehr nachweisbar, lesbar bleiben sie. `FrankingTest` (Java) und `the_value_of_a_proof` (Rust) prüfen beide Seiten am selben Wert.

## Nachweis: kein Klartext beim Server

`E2eeTalkTest` und `E2eeTalkPgTest` (in `e2ee.yml`): Zwei Geräte mit der echten Bibliothek, jedes in einem eigenen Prozess, schreiben sich über den echten Server, auch während das andere offline ist.
Danach wird nach dem Geschriebenen gesucht, als Text, UTF-16, Base64 und Hex:

- in allen Dateien des Servers, bei PostgreSQL in **allen Dateien der Datenbank** samt Änderungsprotokoll (WAL), in dem auch Gelöschtes noch steht
- im Log des Servers
- in jeder Anfrage, die ein Gerät abschickt
- in den Dateien der Geräte

Gefunden werden darf nur ein Text, der absichtlich gemeldet wurde: Er zeigt, dass die Suche etwas findet, wenn es da ist. Ein Backup ist ein Dump derselben Tabellen; `ChatPgTest` durchsucht zusätzlich
jede Spalte. Im Launcher prüft `a_message_leaves_this_pc_only_encrypted` dasselbe für den ganzen Weg von der Eingabe bis zur Verbindung.

## Grenzen

- Dateien stehen nicht im Backup des Servers. Nach einem Plattenausfall sind sie weg, die Nachrichten auf den Geräten bleiben.
- Wer eine Datei löscht, während er offline ist: Beim Server läuft sie erst nach 30 Tagen ab.
- Große Dateien werden nach einem Abbruch von vorne übertragen.
- Der Server sieht am Zeitpunkt ungefähr, welche Datei zu welcher Nachricht gehört.
- Der Server sieht, wer wem wann wie viel schreibt, und kann Einträge zurückhalten, verwerfen oder umordnen. Fälschen oder lesen kann er sie nicht.
- Wer die Sicherheitsnummer nicht vergleicht, vertraut darauf, dass der Server beim ersten Mal die richtige Identität gezeigt hat.
- Der andere Spieler kann alles weitergeben, was er lesen kann. „Gelöscht“ ist eine Bitte an seinen Client.
- Spiel und Launcher auf einem PC sind zwei Geräte mit eigenem Verlauf. Sind Lesebestätigungen aus, weiß das eine nicht, was auf dem anderen gelesen wurde.
- Wer unsichtbar ist und trotzdem regelmäßig da ist, dessen Notfall-Paket ist nie älter als 21 Tage, und seine Geräte fallen nach 30 Tagen nicht aus den Gruppen. Wer genau hinsieht, erkennt
  daran nach Wochen, dass das Konto noch benutzt wird.
- Bei „Unsichtbar“ verrät eine eigene Nachricht natürlich, dass man da ist.
