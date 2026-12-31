# Social-API: eigenes Konto und Moderation

Neben der Echtzeit-Verbindung ([SOCIAL.md](SOCIAL.md)) beantwortet der Lumora-Server einzelne Anfragen über HTTPS: das eigene
Konto ansehen, mitnehmen und löschen, dazu Moderation und Limits. Die Adressen beginnen mit
`https://lumora.jardateien.de/api/v1`. Es ist derselbe Dienst wie für Builds ([BUILD_UPDATES.md](BUILD_UPDATES.md)) mit derselben
Anmeldung. Er braucht eine Datenbank und `--releases-port`.

## Anmeldung

1. `POST /session/challenge` mit `{"name":"Spieler"}` liefert `{"serverId":"0…"}`.
2. Der Launcher meldet diese ID mit dem Minecraft-Konto bei Mojang an, wie beim Betreten eines Servers. Zugangsdaten gehen nur an Mojang.
3. `POST /session` mit `{"serverId":"0…"}` liefert `{"token","expiresIn","role","permissions"}`.

Das Token gilt eine Stunde und kommt in jede Anfrage: `Authorization: Bearer <token>`. `permissions` sagt der Oberfläche, was sie
anbieten kann. Es zählt aber immer, was bei der Anfrage in der Datenbank steht: Eine entzogene Rolle, eine Sperre und die Löschung des
Kontos wirken sofort. Tokens der Build-Pipeline haben hier keinen Zugang.

## Routen

| Route | Recht | Höchstens je Konto | `data` |
|---|---|---|---|
| `GET /me` | eigenes Konto | 60 je Minute | Übersicht |
| `GET /me/export` | eigenes Konto | 5 je Stunde | alles, was über das Konto gespeichert ist |
| `DELETE /me` | eigenes Konto | 10 je Stunde, zusammen mit `restore` | `{"due"}`: wann gelöscht wird |
| `POST /me/restore` | eigenes Konto | siehe `DELETE /me` | `{"restored"}`: `false`, wenn keine Löschung lief |
| `GET /me/devices` | eigenes Konto | 60 je Minute, zusammen mit `GET /me` | `{"pcs":[…]}` |
| `DELETE /me/devices/{pc}` | eigenes Konto | 30 je Stunde | `{"revoked":true}`: sofort gesperrt, seine Verbindungen enden |
| `GET /me/sessions` | eigenes Konto | siehe `GET /me/devices` | `{"sessions":[…]}`: die offenen Verbindungen |
| `DELETE /me/sessions/{id}` | eigenes Konto | siehe `DELETE /me/devices` | `{"ended":true}`; das Gerät bleibt freigegeben |
| `GET /admin/social/users/{uuid}/sanctions` | `lumora.social.moderate` | 60 je Minute, alle `admin/social` zusammen | `{"sanctions":[…]}`, neueste zuerst |
| `POST /admin/social/users/{uuid}/sanctions` | `lumora.social.moderate` | ebenso | die neue Strafe |
| `GET /admin/social/users/{uuid}/profile` | `lumora.social.moderate` | ebenso | `{"profile":{…}}`: was der Spieler geschrieben hat |
| `DELETE /admin/social/users/{uuid}/profile` | `lumora.social.moderate` | ebenso | `{"cleared":true}`: Text, Links und Lieblingsserver sind weg, der Spieler bekommt einen Hinweis |
| `DELETE /admin/social/sanctions/{id}` | `lumora.social.moderate` | ebenso | `{"lifted":true}` |
| `GET /admin/social/reports?status=open` | `lumora.social.moderate` | ebenso | `{"reports":[…],"more"}`, neueste zuerst, höchstens 50 |
| `PATCH /admin/social/reports/{id}` | `lumora.social.moderate` | ebenso | die geschlossene Meldung |
| `POST /admin/social/reports/{id}/files/{file}` | `lumora.social.moderate` | ebenso | `{"size","ticket"}`: damit einmal `GET /social/files/{file}` |
| `GET /admin/social/settings` | `lumora.social.settings` | ebenso | `{"settings":[…]}` |
| `PATCH /admin/social/settings` | `lumora.social.settings` | ebenso | danach geltende `{"settings":[…]}` |

`lumora.social.moderate` haben Team und Founder, `lumora.social.settings` nur der Founder. Das eigene Konto bleibt auch mit einer
Sperre erreichbar. Eine zweite Löschung ändert den Termin der ersten nicht.

## Felder

Alle Zeiten sind Millisekunden seit 1970. UUIDs gehen mit und ohne Bindestriche.

- **Übersicht:** `uuid`, `name`, `rank`, `firstSeen`, `deletion` (`{"requested","due"}` oder `null`), `sanctions` (nur geltende: `kind`,
  `reason`, `issued`, `expires`)
- **PC** ([SOCIAL.md](SOCIAL.md), Abschnitt 6): `pc`, `name`, `state` (`active`, `blocked`, `pending`), `since`, `devices` (`id`, `kind`:
  `launcher` oder `game`, `lastActive`: nur der Tag, `0` = noch nie)
- **Verbindung:** `id` (zufällig, dieselbe wie `welcome.e2ee.session`), `kind` (`launcher`, `game`), `since`, `device` (ID oder `null`). Ohne
  IP-Adresse.
- **Strafe:** `id`, `kind`, `reason`, `by`, `issued`, `expires`, `lifted`, `liftedBy`
- **Neue Strafe:** genau `kind` (`warning`, `mute`, `ban`), `reason` (1 bis 500 Zeichen) und `expires` (Ende in der Zukunft, `0` = dauerhaft)
- **Meldung:** `id`, `reporter` (`{"uuid","name"}` oder `null`, wenn das Konto gelöscht ist), `target` (`{"uuid","name"}`), `reason`
  (`spam`, `insult`, `cheating`, `name`, `skin`, `profile`, `other`), `text` (kann leer sein), `messages` (vom
  Meldenden ausgewählt, höchstens 20: `mine` = von ihm selbst geschrieben, `at`, `text`, dazu `edited`, `files` und `link`, wenn es sie gibt; vom Server geprüft, siehe [social-e2ee/CHAT.md](social-e2ee/CHAT.md)), `created`, `status` (`open`, `closed`), `closed`
  (`0`, solange sie offen ist), `closedBy` (`{"uuid","name"}` oder `null`), `note`
- **Meldungen abfragen:** `status` (`open` oder `closed`) ist Pflicht, danach auf Wunsch `&before=<id>` für die Seite mit älteren. `more`
  sagt, ob es noch welche gibt.
- **Meldung schließen:** genau `status` (`closed`) und `note` (höchstens 500 Zeichen, kann leer sein). Eine geschlossene bleibt geschlossen.
- **Profil:** `about`, `color`, `banner`, `links` (`service`, `name`), `servers`. Farbe, Muster, Interessen und Spielzeit bleiben beim Leeren. Es gelten
  dieselben Ränge wie bei Strafen; `not_found`, wenn es nichts zu entfernen gibt.
- **Limit:** `key`, `value`, `default`, `min`, `max`
- **Limit ändern:** genau `key` und `value` (ganze Zahl)

Ein Körper ist JSON mit höchstens 16 KB. Fehlende und unbekannte Felder werden abgelehnt.

## Antworten

`{"data":…}` bei Erfolg, sonst `{"error":{"code":"…","args":[…]}}`. Die Texte dazu stehen in den Sprachdateien der Clients.

| Status | Code | Bedeutung |
|---|---|---|
| 400 | `invalid_request` | Pfad, Zahl oder Körper stimmt nicht |
| 400 | andere | der Lumora-Server lehnt ab, z. B. weil ein Limit außerhalb seiner Grenzen liegt; `args` gehören zum Text |
| 401 | `invalid_token` | nicht angemeldet oder Sitzung abgelaufen: neu anmelden |
| 403 | `not_allowed` | das Recht fehlt |
| 404 | `not_found` | Route, Konto, PC, Verbindung, Strafe oder offene Meldung gibt es nicht (oder die Strafe gilt nicht mehr) |
| 413 | `too_large` | Körper über 16 KB, bei der Anmeldung über 4 KB |
| 429 | `rate_limited` | zu viele Anfragen; `args[0]` und `Retry-After` sagen, in wie vielen Sekunden es wieder geht |
| 500 | `internal` | Fehler im Server |
| 503 | `store_unavailable` | Datenbank nicht erreichbar, später noch einmal |

Die Anmeldung und alle anderen Bereiche antworten wie bisher ohne `data` und mit `{"error":"code"}`.

## Beispiel

```http
POST /api/v1/admin/social/users/00000000000000000000000000000002/sanctions
Authorization: Bearer <token>

{"kind":"mute","reason":"Werbung im Chat","expires":1798761600000}
```

```json
{"data":{"id":12,"kind":"mute","reason":"Werbung im Chat","by":"00000000000000000000000000000001","issued":1798675200000,"expires":1798761600000,"lifted":null,"liftedBy":null}}
```

```json
{"error":{"code":"rate_limited","args":["42"]}}
```

## Sicherheit

- Antworten werden nie zwischengespeichert (`Cache-Control: no-store`). Kein CORS: Webseiten können die API nicht benutzen.
- Limits zählen je Konto über alle Sitzungen, nicht je IP-Adresse. Der Dienst protokolliert keine Tokens, Inhalte oder IP-Adressen.
- Ein unbekanntes Konto und eine fremde ID bekommen dieselbe Antwort, ohne Hinweis auf den Grund.
- Moderatoren sehen keine Meldungen über sich selbst und keine über Konten mit gleichem oder höherem Rang. Solche sieht nur der Founder.
  Das Recht wird beim Ausführen noch einmal geprüft.
- Wer meldet, sieht im eigenen Export die Meldung und ob sie geschlossen ist, aber nicht, wer sie bearbeitet hat, und keine Notiz. Der
  Gemeldete erfährt nichts, auch nicht im Export. Geschlossene Meldungen löscht der Server nach 180 Tagen.
