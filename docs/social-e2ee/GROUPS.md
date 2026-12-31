# Verschlüsselte Gruppen: Formate und Regeln

Phase 5 des [Plans](../SOCIAL_SYSTEM_PLAN.md). Eine Gruppe funktioniert wie ein [Direktchat](CHAT.md) mit mehr Spielern. Hier steht nur, was anders ist.

## Wer dazugehört, entscheidet nie der Server

Im Direktchat stehen die beiden Spieler fest. In einer Gruppe ändern sie sich, und der Server könnte jemanden dazuerfinden. Deshalb steht die **Mitgliederliste in der
MLS-Gruppe selbst**, als Erweiterung `0xF1A0` im GroupContext: Alle Geräte haben garantiert dieselbe, neue Geräte bekommen sie mit dem Welcome, und der Server sieht sie nicht.

```
u8  1            Version
16  Gruppe       ID, Zufall; damit gilt ein Welcome nur für diese Gruppe
u8  n · UTF-8    Name, 1 bis 32 Zeichen
u16 n · UTF-8    Beschreibung, bis 300 Zeichen
u8  n · ASCII    Bild (Name des Symbols), bis 24
u32              Farbe
u8  n Rollen     je: u8 ID · u8 Rechte · u8 n · Name · u8 n · Bild · u32 Farbe      nach ID aufsteigend, 4 bis 12
u8  n Spieler    je: 16 UUID · u8 Rolle · u8 dabei (0/1) · u8 (0/1) · 64 Beitritt    in der Reihenfolge der Aufnahme, 1 bis 100
u8  n Links      je: 16 ID · 32 öffentlicher Schlüssel                              höchstens 10
```

Jedes Gerät prüft jeden Commit gegen die Liste davor. Passt eine Änderung nicht zu den Rechten des Absenders, wird der ganze Commit abgelehnt.

| Änderung | Wer |
|---|---|
| Spieler dazu, „dabei“ = 0 | Recht *einladen*; immer mit der Rolle Mitglied |
| Spieler dazu, mit Beitritt | jeder, wenn die Unterschrift zu einem Link der Liste passt |
| „dabei“ wird 1 | jeder, zusammen mit den Geräten des Spielers |
| Spieler weg | jeder. Das nimmt nur Zugriff; wer es war, steht im Verlauf |
| Rolle eines Spielers | Recht *Rollen*, und beide Rollen unter der eigenen |
| Rolle anlegen, ändern, löschen | Recht *Rollen*, alte und neue Rechte unter den eigenen |
| Name, Beschreibung, Bild, Farbe | Recht *Infos* |
| Link dazu | Recht *Links* |
| Link weg | jeder |
| Besitzer | der Besitzer gibt ab. Ist er weg: der erste Spieler mit den meisten Rechten |

**Unter** heißt: eine echte Teilmenge der eigenen Rechte. Niemand vergibt also mehr, als er hat, und zwei Administratoren können einander nichts tun. Der Besitzer steht über allen.

Rechte (Bits): 1 einladen · 2 entfernen · 4 Rollen · 8 Infos · 16 Links · 32 anheften · 64 Nachrichten anderer löschen.
Rollen: 0 Besitzer (alle Rechte) · 1 Administrator (alle) · 2 Moderator (1, 2, 32, 64) · 3 Mitglied (keine) · ab 4 eigene. 0 bis 3 bleiben immer, ihre Namen kommen aus den Sprachdateien,
solange niemand sie umbenennt.

Der Server kennt dieselben Rollen als Zahlen mit Rechten und setzt sie ebenfalls durch. Namen und Aussehen kennt er nicht.

## Gruppe

- Höchstens 100 Spieler und 800 Geräte. Commit und Welcome bis 256 KB. Ein Commit nimmt deshalb höchstens 400 Geräte auf, warten mehr, folgt der nächste.
- Erlaubt sind `Add`, `Remove` und `GroupContextExtensions`. Im GroupContext stehen immer genau zwei Erweiterungen: `required_capabilities` mit `0xF1A0` und die Liste.
- Jedes Blatt gehört zu einem Spieler der Liste, der dabei ist. Für seine Geräte gilt dasselbe wie im Direktchat.
- Hat ein Mitglied eine neue Identität, die der Spieler noch nicht angenommen hat, kann er nicht senden, bis er sie annimmt oder der andere nicht mehr dabei ist. Die Oberfläche nennt den Namen.
- Wer keine Gruppe mehr hat, aber noch Mitglied ist, wird von einem anderen Gerät wieder hineingelassen. Nur wenn der Server **kein** Gerät mehr als Mitglied führt, macht der Nächste, der die Liste
  kennt, eine neue Gruppe mit derselben Liste. Wer die Liste noch kennt, nimmt eine neue Gruppe nur von einem ihrer Spieler an.

## Ablauf

**Entfernen, Verlassen, Gerät gesperrt, Konto gelöscht:** Der Server stellt sofort nichts mehr zu und nimmt keine Nachricht mehr an (`chat.rekey`), bis ein Commit die Geräte entfernt hat. Danach
hat die Gruppe neue Schlüssel.

**Einladen:** Der Commit setzt den Spieler auf die Liste, und der Server legt die Einladung an (7 Tage gültig). Der Name der Gruppe geht verschlüsselt über den Direktchat mit. Erst wenn der Spieler
annimmt, kommen seine Geräte dazu. **Früheres kann er nicht lesen.**

**Aufräumen (`mls.tidy`):** Nach einer Änderung bittet der Server ein Gerät, sie sofort umzusetzen, damit niemand auf die nächste Nachricht warten muss. Er fragt nur Geräte, deren Spieler gerade nicht
unsichtbar ist, eines nach dem anderen mit je 15 Sekunden Zeit, höchstens drei. Geht eines davon offline, ist sofort das nächste dran. Tut es keines, erledigt es der Nächste, der schreibt. War niemand da, fragt er das nächste Gerät, das sich verbindet.

**Links:** Ein Link ist ein Code aus 16 Zufallsbytes (`lumi1…`, bech32). Daraus leitet HKDF drei Werte ab:

| Wert | Wofür | Wer kennt ihn |
|---|---|---|
| Kennung | damit fragt man den Server nach dem Link | der Server, aber nur als SHA-256; die ersten 16 Bytes davon sind die ID in der Liste |
| Schlüssel für die Vorschau | Name und Aussehen der Gruppe, XChaCha20-Poly1305 | niemand sonst |
| Ed25519-Schlüssel | unterschreibt `GroupJoin(Gruppe, UUID)` | die Mitglieder nur den öffentlichen Teil |

So kann der Server weder den Namen lesen noch jemanden über den Link hereinlassen. Ablauf (höchstens 30 Tage) und Höchstzahl setzt der Server durch. Den Code hat nur das Gerät, das ihn gemacht hat.

## Nachrichten

Wie im Direktchat, dazu:

- Art 1 (Text) hat nach dem Zitat `u8 n · n × 16 UUID`: die erwähnten Spieler, höchstens 20. Eine Erwähnung meldet sich auch in stummen Gruppen.
- Art 3 (Löschen) gilt auch für Nachrichten anderer, wenn der Absender das Recht hat. Art 5 (Anheften) braucht in Gruppen das Recht.
- Art 7 (nur im Direktchat): `16 Gruppe · u8 n · Name`, eine Einladung.
- **Keine Lesebestätigungen.** Sie wären in einer großen Gruppe mehr Verkehr als die Nachrichten.
- Der Absender kommt aus dem geprüften Blatt. Änderungen an der Liste stehen als Ereignis im Verlauf.

## Protokoll

Fähigkeit `e2ee.groups`. Die Befehle aus `CHAT.md` haben statt `uuid` das Feld `chat` (ID der Gruppe). Einträge und `mls.changed` ebenso.

| Befehl | Felder | Besonderheit |
|---|---|---|
| `mls.state` | `chat` | dazu `players` (`uuid`, `generation`, `number` seiner Geräteliste), `invited`, `joins` (`uuid`, `sig`), `owner`, `links` (gültige und noch gebrauchte; andere fallen beim Aufräumen aus der Liste) |
| `mls.create` | `chat, …` | Gibt es die Gruppe nicht, entsteht sie. Sonst nur, wenn kein Gerät mehr Mitglied ist |
| `mls.commit` | `chat, …, act?, owner?` | `act` ist die Änderung, die der Server wissen muss. Er prüft das Recht und wendet beides zusammen an. `owner`: wer einem Besitzer folgt, der nicht mehr da ist; der Server nimmt nur ein Mitglied mit den meisten Rechten |
| `keys.claim` | `chat, devices` | höchstens 100 Geräte je Anfrage |
| `group.accept`, `group.decline` | `id` | |
| `group.uninvite` | `id, uuid` | Recht *einladen* |
| `group.kick`, `group.leave`, `group.delete` | wie bisher | |
| `group.link.open` | `lookup` | `id`, `data` (Vorschau), `members` |
| `group.link.join` | `lookup, sig` | |

`act`: `{invite: uuid}` · `{role: {uuid, role}}` · `{roles: [[id, rechte], …]}` · `{info: true}` · `{link: {id, data, uses, until}}` · `{unlink: id}` · `{owner: uuid}`.

Vom Server: `group` (Mitglieder, Rollen, Einladungen, Links, ohne Namen), `group.removed {id, why}` (`kicked`, `left`, `deleted`), `group.invite`, `group.invite.gone {id}`, `mls.tidy {chat}`.

Im `welcome` stehen `encryptedGroups` und `groupInvites`. Eine neue Gruppe meldet der Server vor der Antwort auf `mls.create`.

Wer eine Gruppe mit jemandem teilt, darf dessen Identität und Pakete abrufen, auch ohne Freundschaft.

## Alte Gruppen

Clients bis 0.4.6 sehen verschlüsselte Gruppen nicht und behalten ihre eigenen. Neue Clients zeigen diese nur zum Lesen, gekennzeichnet als „Nicht verschlüsselt“. Die Einstellung `chat.plain.group`
(Standard 1) schaltet das Schreiben dort für alle ab.

## Launcher und Spiel

Beide benutzen dieselbe Bibliothek und dasselbe Protokoll. Verlauf und Schlüssel hat jeder für sich.

| | Launcher | Spiel |
|---|---|---|
| Schreiben, antworten, reagieren, bearbeiten, löschen, anheften, weiterleiten, suchen, melden | ja | ja |
| Erwähnen | `@` und Auswahl | `@` und Tab |
| Gruppe erstellen | mit Beschreibung, Symbol und Farbe | nur mit Namen |
| Einladen, annehmen, zurückziehen, Rolle geben, entfernen, übergeben, verlassen, löschen | ja | ja |
| Links erstellen, kopieren, schließen, mit Code beitreten | ja | ja |
| Name, Symbol, Beschreibung ändern, eigene Rollen anlegen | ja | nein, mit Hinweis auf den Launcher |

Eine Meldung ans Team geht immer nur über einen Spieler und enthält nur die ausgewählten Nachrichten. Dateien, Link-Vorschau und der Nachweis einer Meldung sind wie im Direktchat ([CHAT.md](CHAT.md)); die Meldung nennt dazu die Gruppe.

## Prüfungen

| Wo | Was |
|---|---|
| `roster.rs`, `groups.rs` (Crate) | wer was ändern darf, gefälschte Änderungen, ein Server, der jemanden dazuerfindet, Links, ein Besitzer, der verschwindet, abgerissene Verbindungen an jeder Stelle |
| `GroupChatTest` | dieselben Rechte am Server; wer neu ist, bekommt nichts Altes, wer weg ist, nichts Neues; 100 Spieler schreiben gleichzeitig |
| `E2eeTalkTest` | eine Gruppe aus echten Geräten über den echten Server, danach die Suche nach Klartext, auch nach dem Gruppennamen |
| `ChatsTest`, `SocialClientStateTest`, `DirectChatTest` | die Seite des Spiels, ohne die native Bibliothek |
| `crowd.rs` | 100 Spieler mit echten Schlüsseln und je 1, 3 und 8 Geräten |

Gemessen mit `crowd.rs` auf dem Linux-Rechner von GitHub (31.12.2026):

| Geräte je Spieler | 98 Spieler auf einmal aufnehmen | größter Commit | größtes Welcome | Nachricht verschlüsseln | jemanden entfernen |
|---|---|---|---|---|---|
| 1 | 0,4 s | 38 KB | 43 KB | 2 ms | 8 KB |
| 3 | 1,3 s | 97 KB | 111 KB | 4 ms | 16 KB |
| 8 (785 Geräte) | 1,1 s für die erste Hälfte | 153 KB | 219 KB | 8 ms | 45 KB |

Damit bleiben 800 Geräte in einer Gruppe möglich, die Gerätezahl je Konto muss nicht sinken.

## Grenzen

- Der Server sieht, wer in welcher Gruppe ist, welche Rolle er hat und wer wann wie viel schreibt. Er kann jemanden aussperren, aber niemanden hineinlassen.
- Ein Mitglied mit verändertem Client kann eine Gruppe stören: Seine ungültigen Commits lehnt jedes Gerät ab, danach braucht es eine neue Gruppe. Wer es war, lässt sich entfernen.
- Ein neues Gerät kennt die alte Liste nicht und kann eine erfundene Gruppe nicht erkennen. Es zeigt die Mitglieder an.
- Annahme, Ablauf und Höchstzahl eines Links prüft nur der Server.
- Wird jemand entfernt, schließt der Server alle Links der Gruppe. Einen neuen Link kann der Entfernte wieder benutzen, wenn ihn jemand weitergibt.
- Jedes Gerät merkt sich selbst, was gelesen ist.
