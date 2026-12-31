# Lumora Social System: technischer Entwicklungsplan

Stand 2026-12-26, Grundlage Commit `9d295f04`. Der Plan beschreibt den Ausbau des vorhandenen Lumora Social
([SOCIAL.md](SOCIAL.md)) zur vollständigen Social-Plattform. Reihenfolge der Ziele: Sicherheit und Datenschutz, korrekte
Funktion, Stabilität, Performance, Bedienung, weitere Funktionen.

Kennzeichnung: **[vorhanden]** läuft heute, **[Ausbau]** wird erweitert, **[neu]** fehlt.

## 0. Ergebnis der Analyse

### Was es gibt

| Teil | Stand heute |
|---|---|
| Server `lumora-social-server` | Java 21, ein Prozess, eigener WebSocket-Server, PostgreSQL. Freunde, Anfragen, Blockieren, Status, DM, Gruppen mit Rollen, Partys (nur im Speicher), Ränge, Badge, Cosmetics, Emotes |
| REST | nur für Builds, Launcher und Addons (`/api/v1`, eigene Anmeldung über Mojang, Sitzung 1 h) |
| Client-Bibliotheken | Java (`lumora-social`, im Spiel) und Rust (`launcher-tauri/src-tauri/src/social`). Dem Launcher fehlen Partys, Bearbeiten, Löschen und Suchen |
| Oberfläche | Launcher-Seite „Freunde“, im Spiel `SocialView` (Taste U) in allen 16 Versionen |
| Anmeldung | Nachweis über den Mojang-Sitzungsdienst. Keine Passwörter, keine eigenen Konten |
| Daten auf dem Server | 10 Spieler, 7 Freundschaften, 6 Unterhaltungen, 19 Nachrichten, 0 Gruppen. Eine Umstellung ist jetzt noch einfach |

### Fehler, die vor dem Ausbau weg müssen

Alle sind im Code nachvollzogen und mit Phase 0 behoben, jeweils mit Test. Was sich dadurch geändert hat, steht in
[SOCIAL.md](SOCIAL.md). Die Liste aktiver Sitzungen aus F9 kam mit der Geräteverwaltung in Phase 3.

| Nr. | Fehler |
|---|---|
| F1 | `conv.mute` nimmt beliebige Zeichen als Unterhaltung an. Eine manipulierte Kennung lässt jedes weitere Speichern scheitern, für alle Spieler, bis zum Neustart |
| F2 | Endet die Verbindung während der Mojang-Prüfung, bleibt der Spieler dauerhaft online. Sechs davon sperren das Konto aus |
| F3 | `msg.edit` prüft weder Freundschaft noch Blockierung: Blockierte können weiter Text schicken |
| F4 | „Unsichtbar“ gilt nicht für Badge (`lumora.who`, `cosmetics.watch`), Statuszeilen und `party.invite` |
| F5 | Die Anmelde-Kennung (40 Hex-Zeichen) hat die Form eines Minecraft-Server-Hashes. Ein gekaperter Lumora-Server könnte sich damit anderswo als der Spieler anmelden |
| F6 | `ok` geht vor dem Schreiben raus: Bei einem Absturz fehlt bestätigter Inhalt, Nachrichten-IDs werden neu vergeben |
| F7 | Launcher und Spiel verbinden nach kurzen Mojang-Störungen nicht selbst neu |
| F8 | „Erneut senden“ erzeugt eine neue Nonce und kann eine Nachricht verdoppeln |
| F9 | `users.status = 'banned'` und die Tabelle `sessions` wertet niemand aus: Sperren wirken nicht, und eine Liste aktiver Sitzungen gibt es nicht |
| F10 | Blockieren beendet gemeinsame Partys und fremde Einladungen nicht, Annehmen umgeht das Freundeslimit, neue Gruppenmitglieder lesen alte Nachrichten |
| F11 | Social-Texte im Spiel und Fehlertexte des Servers stehen fest im Code statt in den Sprachdateien |
| F12 | Emojis außerhalb des Grundbereichs gehen bei der Eingabe in 1.21.11 und 26.x kaputt |
| F13 | Das Server-Log schreibt IP-Adressen im Klartext |

### Abweichungen vom Auftrag

| Auftrag | Plan | Grund |
|---|---|---|
| MySQL | **PostgreSQL bleibt** | Läuft bereits mit Migrationen, Backups und Tests. Der Auftrag verlangt, Vorhandenes zu nutzen und keine parallelen Systeme zu bauen |
| Redis | **vorerst nicht**, aber eine Schnittstelle dafür | Bei einem Prozess ist gemeinsamer Zustand im Speicher schneller und hat eine Fehlerquelle weniger. Redis kommt, sobald ein zweiter Serverprozess nötig wird |
| Signal für DM, MLS für Gruppen | **MLS für alles** | Ein geprüftes Protokoll statt zwei, siehe Abschnitt 6 |
| GIF-Suche | GIFs als Datei, keine eingebaute Suche | Ein Suchdienst sähe Suchbegriffe und IP-Adressen der Spieler |
| Freunde importieren | nur aus einem eigenen Lumora-Export | Es gibt keine offizielle Schnittstelle anderer Clients |
| Refresh-Tokens | keine langlebigen Tokens | Jede Verbindung weist das Konto neu bei Mojang nach, dazu kommt der Geräteschlüssel. Was es nicht gibt, kann niemand stehlen |

## 1. Architekturübersicht

```
 Launcher (Rust/Tauri)                      Spiel (Java 21/25, 16 Versionen)
 ┌──────────────────────────┐               ┌──────────────────────────────┐
 │ Svelte-Oberfläche        │               │ SocialView, HUD, Tab-Liste   │
 │ social/ (Protokoll)      │               │ lumora-social (Protokoll)    │
 │ lumora-e2ee (Rust-Crate) │  gleiche      │ lumora-e2ee über JNI         │
 │  MLS, Schlüssel, Verlauf │◄─Crate───────►│  eigener MLS-Client          │
 └───────────┬──────────────┘               └──────────────┬───────────────┘
             │  wss:// (Echtzeit)  ·  https:// /api/v1 (Verwaltung, Dateien)
             └─────────────────────┬───────────────────────┘
                          nginx (TLS, unverändert 443)
                                   │ nur 127.0.0.1
                  ┌────────────────┴─────────────────┐
                  │ lumora-social-server             │
                  │  Transport: WebSocket, REST      │
                  │  Services (Abschnitt 2)          │
                  │  PostgreSQL · Dateiablage        │
                  │  (nur Geheimtext)                │
                  └──────────────────────────────────┘
```

Grundsätze:

1. **Ein Backend, ein Prozess, klare Module.** Die Services sind Java-Pakete mit Schnittstellen, keine eigenen Prozesse.
2. **Eine Logik, zwei Zugänge.** WebSocket und REST rufen dieselben Services auf. Rechte prüft der Service, nie nur der Zugang.
3. **Erst speichern, dann bestätigen.** `ok` geht erst nach dem Commit raus (behebt F6).
4. **Verschlüsselung nur in `lumora-e2ee`.** Weder Server noch Oberfläche rechnen selbst mit Schlüsseln.
5. **Niemals Rückfall auf Klartext.** Kann ein Partner nicht verschlüsseln, wird nicht gesendet, und die Oberfläche sagt warum.

## 2. Service-Struktur

Paket `dev.lumora.social.server.<bereich>`. `Hub` behält nur Verbindungen und Verteilung.

| Service | Aufgabe | Heute |
|---|---|---|
| `AccountService` | Konto, Namen, Sperren, Export, Löschung | Teile in `Hub`, `PgStore` |
| `DeviceService` | Geräte, Schlüsselverzeichnis, KeyPackages, aktive Sitzungen | neu |
| `FriendService` | Freunde, Anfragen, Favoriten, Gruppen, Tags, Notizen | Ausbau |
| `BlockService` | Blockieren und alle Folgen an einer Stelle (behebt F3, F10) | Ausbau |
| `PrivacyService` | **einzige** Stelle für „wer darf was sehen oder tun“ | neu |
| `PresenceService` | Status, AFK, Aktivität, zuletzt online | Ausbau |
| `ConversationService` | Unterhaltungen, Mitglieder, Reihenfolge, Zustellung | Ausbau |
| `EncryptionService` | MLS-Zustellung: Epochen, Commits, Welcomes. Kennt keine Schlüssel | neu |
| `AttachmentService` | verschlüsselte Dateien, Kontingente, Löschung | neu |
| `GroupService` | Gruppen, Rollen, Einladungen, Links | Ausbau |
| `PartyService` | Partys, Leader, Einladungen, Serverwechsel | Ausbau |
| `ProfileService` | Profile, Statistik, Verknüpfungen | neu |
| `NotificationService` | Verlauf, Kategorien, Ruhezeiten | neu |
| `PlayerSearchService` | Suche, Empfehlungen | neu |
| `ModerationService` | Meldungen, Maßnahmen, Historie | neu |
| `LimitService` | alle Limits und Rate-Limits aus der Konfiguration | Ausbau |

**Sperren:** Statt einer globalen Sperre im `Hub` je eine pro Konto und Unterhaltung. Datenbankzugriffe laufen über einen
kleinen Verbindungspool und nie unter einer globalen Sperre. Nachrichten liegen nicht mehr im Arbeitsspeicher.

## 3. Datenbankmodell

PostgreSQL, neue Migrationen `V6` bis `V12` (`V5` kam schon mit Phase 0: laufende Nachrichten-IDs, Nonce je Nachricht). Vorhandene Tabellen bleiben, `messages` läuft aus. Zeiten sind Millisekunden, UUIDs
`CHAR(32)`, alle Fremdschlüssel auf `users` löschen mit.

| Migration | Tabellen | Inhalt |
|---|---|---|
| `V6` Fundament | `settings_global` | Schlüssel, Wert, geändert von, geändert am |
| | `account_sanctions` | Konto, Art (Verwarnung, Stumm, Sperre), Grund, von, bis |
| | `deletion_jobs` | Konto, beantragt, fällig |
| `V7` Freunde | `friend_requests` | neu: `expires`, `state` |
| | `friend_request_cooldowns` | von, an, bis |
| | `friend_meta` | Besitzer, Freund, Favorit, angeheftet, Position, Farbe, **Notiz und Tags verschlüsselt** |
| | `friend_groups`, `friend_group_members` | eigene Ordner, Name verschlüsselt |
| | `user_privacy` | Konto, Einstellung, Stufe |
| | `user_privacy_exceptions` | Konto, Spieler, Einstellung, erlaubt oder verboten |
| | `user_status` | Text, Emoji, gültig bis |
| `V8` Geräte | `user_identities` | Konto, öffentlicher Identitätsschlüssel, Version, seit |
| | `user_devices` | Gerät, Name, öffentlicher Schlüssel, Signatur der Identität, Art, zuletzt aktiv, widerrufen am |
| | `key_packages` | Gerät, KeyPackage, Notfall-Paket ja/nein, gültig bis |
| | `recovery_blobs` | Konto, Geheimtext, Version |
| `V9` Nachrichten | `mls_groups` | Unterhaltung, aktuelle Epoche, Neuverschlüsselung nötig |
| | `mls_commits` | Unterhaltung, Epoche (**eindeutig**), Commit, Absendergerät, Zeit |
| | `mls_welcomes` | Zielgerät, Unterhaltung, Welcome, gültig bis |
| | `encrypted_messages` | ID, Unterhaltung, Epoche, Absendergerät, Geheimtext, Größe, Zeit, gültig bis |
| | `message_deliveries` | Nachricht, Zielgerät, zugestellt am |
| | `conversation_members` | neu: `archived`, `joined`, `left`, `role` |
| `V10` Gruppen, Party | `group_invites`, `group_links` | Einladungen; Links nur als Hash, mit Ablauf und Höchstzahl |
| | `role_permissions_group` | Rolle, einzelnes Recht |
| | `parties`, `party_members`, `party_invites` | überstehen einen Neustart, laufen bei Inaktivität ab |
| `V11` Dateien | `attachments` | ID, Größe, Hash des Geheimtexts, gültig bis |
| | `upload_quota` | Konto, Tag, Bytes |
| `V12` Profile, Moderation | `user_profiles`, `profile_links` | Beschreibung, Gestaltung, Verknüpfungen |
| | `notifications` | Konto, Art, Bezug, gelesen, Zeit; **nie Nachrichtentext** |
| | `user_reports`, `report_evidence` | Meldung, Status, freiwillig übergebene Inhalte mit Löschfrist |
| | `moderation_actions` | Moderator, Maßnahme, Grund, Zeit |
| | `follows`, `activity_events` | Folgen, Aktivitäten (nur mit Zustimmung) |

Reaktionen, Zitate, Bearbeitungen, Anheften und Lesebestätigungen bekommen **keine** Tabellen. Sie sind verschlüsselte
Nachrichten, der Server kann sie nicht unterscheiden.

## 4. API-Endpunkte (REST)

Basis `/api/v1`, Anmeldung wie beim Release-Dienst. Antwort immer `{"data": …, "next": "<cursor>"}` oder
`{"error": {"code": "…", "args": […]}}`. Seiten über Cursor, höchstens 100 Einträge. Texte zu Codes stehen in den Sprachdateien.

| Bereich | Endpunkte |
|---|---|
| Konto | `GET /me`, `GET /me/export`, `DELETE /me`, `GET /me/reports` |
| Geräte | `GET /me/devices`, `DELETE /me/devices/{id}`, `GET /me/sessions`, `DELETE /me/sessions/{id}` |
| Privatsphäre | `GET·PATCH /me/privacy`, `POST /me/privacy/reset`, `GET·PUT·DELETE /me/privacy/exceptions/{uuid}` |
| Freunde | `GET /me/friends`, `PATCH /me/friends/{uuid}`, `GET·POST·PATCH·DELETE /me/friend-groups`, `GET /users/{uuid}/mutual` |
| Spieler | `GET /users/search`, `GET /users/{uuid}/profile`, `PATCH /me/profile`, `GET /me/suggestions` |
| Gruppen | `GET /groups/{id}`, `GET·POST·DELETE /groups/{id}/links`, `POST /invites/{code}` |
| Dateien | `POST /attachments`, `PUT /attachments/{id}`, `GET /attachments/{id}` (mit `Range`) |
| Hinweise | `GET /me/notifications`, `POST /me/notifications/read`, `DELETE /me/notifications/{id}` |
| Meldungen | `POST /reports` |
| Moderation | `GET /admin/reports`, `PATCH /admin/reports/{id}`, `POST /admin/users/{uuid}/sanctions`, `GET·PATCH /admin/settings` |

Fehlercodes: `not_allowed`, `not_found`, `invalid_request`, `rate_limited` (mit Wartezeit), `limit_reached`, `cooldown`, `expired`,
`conflict`, `blocked_by_policy`, `update_required`, `encryption_unavailable`, `stale_epoch`, `device_revoked`.

Gründe, die etwas über andere verraten (blockiert, unsichtbar, gibt es nicht), ergeben **immer dieselbe Antwort**.

## 5. WebSocket-Ereignisse

Das Protokoll bleibt Version 1. Neue Clients melden im `hello` ihre Fähigkeiten (`caps`), alte ignorieren unbekannte Felder. So bleibt
kein alter Client ausgesperrt. Vorhandene Nachrichten stehen in [SOCIAL.md](SOCIAL.md), neu sind:

| Bereich | Client → Server | Server → Client |
|---|---|---|
| Verbindung | `ping`, `resume` (letzte Ereignisnummer) | `pong`, `resumed`, `resync` |
| Geräte | `device.register`, `device.approve`, `device.revoke`, `keys.publish`, `keys.claim`, `identity.get` | `device.pending`, `device.changed`, `identity.changed`, `keys.low` |
| Verschlüsselung | `mls.commit`, `mls.send`, `mls.ack`, `mls.sync` | `mls.commit`, `mls.welcome`, `mls.message`, `mls.rekey` |
| Freunde | `friend.meta`, `friend.group.*` | `friend.meta` |
| Status | `status.text.set`, `presence.afk` | `presence` (neue Felder, je Empfänger gefiltert) |
| Schreiben | `typing` (nur im Speicher, höchstens alle 3 s) | `typing` |
| Gruppen | `group.invite`, `group.invite.answer`, `group.transfer` | `group.invite` |
| Party | `party.create`, `party.join`, `party.transfer`, `party.settings`, `party.server` | `party.server`, `party.request` |
| Hinweise | `notify.read` | `notify` |

Alles mit Wirkung trägt eine vom Client erzeugte Kennung. Dieselbe Kennung wirkt nur einmal, auch nach einem Neustart (behebt F8).

## 6. Verschlüsselungskonzept

### Entscheidung

**MLS (RFC 9420) mit OpenMLS für Direkt-, Gruppen- und Party-Chats.** Ein Direktchat ist eine MLS-Gruppe mit allen Geräten beider
Spieler. Kryptografie wird nicht selbst entwickelt.

| Möglichkeit | Bewertung |
|---|---|
| **OpenMLS** (Rust, MIT, 0.10.0 vom 2026-12-22) | gewählt. Unabhängig geprüft (SRLabs, Mai 2026), aktiv gepflegt, dieselbe Crate für Launcher und Spiel |
| libsignal (AGPL-3.0) | „Use outside of Signal is unsupported“, Schnittstellen ändern sich ohne Ankündigung, strengere Lizenz, für Gruppen bräuchte es ein zweites Verfahren |
| BouncyCastle MLS (reines Java) | spart native Dateien, hatte zuletzt aber grundlegende Fehler. Dient als Gegenprobe in Tests |
| Spiel nutzt den Launcher zum Verschlüsseln | Chat im Spiel ginge nur bei offenem Launcher |

Suite `MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519`. Die Suiten gegen Quantencomputer sind noch kein fertiger Standard. Der Wechsel
ist vorgesehen: Jede Gruppe kennt ihre Suite und kann neu angelegt werden.

**Alte Schlüssel in der Datenbank:** Laut Changelog von OpenMLS wird erst nach 0.10.0 behoben, dass welche stehen bleiben. Phase 3 sucht deshalb nach jedem Verbrauch in
allen Seiten der entsperrten Datenbank (`leftovers.rs`): private Teile abgelaufener und benutzter KeyPackages und die Schlüssel, die ein Commit ersetzt. Phase 4 sucht genauso
nach den Geheimnissen alter Epochen. Erst wenn auch das besteht, wird Forward Secrecy auf der Festplatte versprochen.

### Schlüssel

```
Identitätsschlüssel des Kontos (Ed25519, entsteht auf dem ersten Gerät)
 └─ signiert ► Geräteschlüssel je Installation: Launcher und Spiel haben je einen eigenen
                └─ signiert ► KeyPackages (einmalig) + ein Notfall-Paket ► MLS-Gruppen
Wiederherstellungsschlüssel (zufällig, 256 Bit, nur beim Spieler) ► verschlüsselt die Sicherung der Identität
```

- Private Schlüssel verlassen das Gerät nie. Einzige Ausnahme ist die Sicherung der Identität, und die ist mit dem
  Wiederherstellungsschlüssel verschlüsselt, den der Server nicht kennt.
- **Speicher:** `lumora-e2ee` legt je Konto eine Datenbank an. Der Datenbankschlüssel liegt unter Windows in DPAPI, unter macOS im
  Schlüsselbund. **Linux bekommt erst verschlüsselten Chat, wenn dort ein Schlüsselbund angebunden ist.**
- Launcher und Spiel teilen sich auf demselben PC die Identität, **nie** aber den MLS-Zustand.
- Spieler sehen einen PC als ein Gerät, auch wenn Launcher und Spiel darauf zwei Schlüssel haben.

### Ablauf

| Vorgang | Umsetzung |
|---|---|
| Neues Gerät | Zeigt einen Code, ein vorhandenes Gerät bestätigt ihn. Oder: Wiederherstellungsschlüssel eingeben |
| Erste Nachricht | KeyPackages aller Geräte des Partners holen, Signaturkette prüfen, Gruppe anlegen, Welcome senden |
| Gleichzeitige Änderungen | Der Server nimmt je Epoche genau einen Commit an (eindeutiger Schlüssel in der Datenbank). Der andere Client holt auf und wiederholt |
| Offline | Geheimtext, Commits und Welcomes warten bis zu 30 Tage. Nach Bestätigung durch alle Zielgeräte wird gelöscht |
| Gerät oder Mitglied entfernt | Der Server stellt sofort nichts mehr zu und nimmt erst nach dem entfernenden Commit wieder Nachrichten an |
| Neues Mitglied | kann frühere Nachrichten technisch nicht lesen |
| Schlüsselerneuerung | nach 100 eigenen Nachrichten oder 7 Tagen |
| Verlauf | nur lokal und verschlüsselt. Ein neues Gerät beginnt leer |
| Alles verloren | neue Identität, Verlauf weg, Kontakte werden gewarnt |

Clients zeigen jede Änderung an Mitgliedern und Geräten an. Ein Gerät ohne gültige Signatur der Identität kommt nie in eine Gruppe.

### Schutz vor untergeschobenen Schlüsseln

Der Server verteilt die Schlüssel. Ein gekaperter Server könnte deshalb versuchen, ein fremdes Gerät einzuschmuggeln.

1. Der Client merkt sich die Identität eines Kontakts beim ersten Mal und warnt sichtbar bei jeder Änderung.
2. Kontakte vergleichen eine **Sicherheitsnummer** außerhalb von Lumora. Danach stoppt eine Änderung das Senden, bis der Spieler sie bestätigt.
3. Später möglich: ein öffentlich prüfbares Schlüsselverzeichnis. Ohne unabhängigen Prüfer nützt es wenig.

**Das sagt die Oberfläche ehrlich:** „Unser Server kann deine Nachrichten nicht lesen. Ganz sicher, dass kein fremdes Gerät mitliest, bist du
erst, wenn ihr die Sicherheitsnummer verglichen habt.“ Gegen Schadsoftware auf dem PC hilft die Verschlüsselung nicht.

### Was der Server weiterhin sieht

Wer mit wem schreibt, wann, ungefähr wie viel, welche Geräte es gibt, Gruppenmitglieder und Online-Zeiten. Nachrichten werden auf feste
Stufen aufgefüllt, damit die Länge wenig verrät. Gruppenname, Beschreibung und Bild werden verschlüsselt.

### Native Bibliothek im Spiel

- Eine Datei je Plattform (Windows x64, macOS x64 und ARM). Sie liegt **einmal** im Lumora-Build statt in allen 38 Client-Dateien. Der
  Launcher prüft Signatur und Hash wie bei jeder Build-Datei und übergibt nur den Pfad, das Spiel prüft den Hash erneut.
- macOS x64 wird auch auf Apple Silicon gebraucht, weil Versionen vor 1.19 dort unter Rosetta laufen.
- Lässt sie sich nicht laden, ist der Chat im Spiel sichtbar aus. Freunde, Status und Partys laufen weiter.
- Unsignierte Dateien kann Windows (Smart App Control) sperren. Ein Zertifikat zum Signieren wäre die saubere Lösung.

### Anhänge

Zufälliger Schlüssel je Datei, Verschlüsselung mit einer gepflegten Bibliothek (als Ganzes, siehe [social-e2ee/CHAT.md](social-e2ee/CHAT.md)), Hochladen nur als Geheimtext. Schlüssel und Hash stehen
in der verschlüsselten Nachricht. Standortdaten in Bildern werden vorher entfernt. Bilder werden nur nach Prüfung des tatsächlichen Formats angezeigt,
Programme nie automatisch geöffnet. Der Server kann Dateien **nicht auf Viren prüfen**, darauf weist die Oberfläche hin.

Link-Vorschauen erzeugt der Absender, abschaltbar, weil die Seite seine IP-Adresse sieht. Empfänger laden nie automatisch etwas nach.

### Umstellung der alten Nachrichten

Die 19 vorhandenen Nachrichten liegen im Klartext. Vorschlag: Mit Phase 4 werden alte Unterhaltungen nur noch lesbar und als „nicht verschlüsselt“
gekennzeichnet. 30 Tage später löscht der Server sie, nach ausdrücklicher Freigabe. Backups laufen nach weiteren 14 Tagen aus.

## 7. Sicherheitskonzept

| Bedrohung | Maßnahme |
|---|---|
| Fremde Nachrichten lesen | Rechteprüfung je Unterhaltung und Gerät, dazu Verschlüsselung |
| Gefälschte UUID | UUID kommt nur aus der Mojang-Prüfung, nie aus einer Anfrage |
| Missbrauch der Anmeldung (F5) | Kennung beginnt immer mit `0`, ein Minecraft-Hash nie (längere Kennungen lehnt Mojang ab). Alte Clients nehmen sie an, neue verlangen sie |
| Replay | eindeutige Kennung je Aktion, MLS lehnt wiederholte Nachrichten ab, Epochen sind eindeutig |
| Gestohlenes Gerät | Gerät widerrufen: Verbindungen enden sofort, alle Gruppen werden neu verschlüsselt |
| Neues Gerät ohne Wissen des Spielers | Hinweis auf allen Geräten, Freigabe nötig |
| Spam und Flooding | Limits je Konto, Verbindung und Netz; Cooldowns; gleiche Nachricht an viele wird gebremst |
| Umgehen der Limits | gezählt wird je Konto über alle Verbindungen und auch über REST |
| Aufbrauchen fremder KeyPackages | Abruf nur, wenn man dem Spieler schreiben darf, begrenzt, dazu das Notfall-Paket |
| Riesige oder kaputte Daten | Größen vor dem Lesen prüfen, strenge Kennungen, Fuzz-Tests, ein fehlerhafter Datensatz blockiert keinen anderen (F1) |
| SQL-Injection | ausschließlich vorbereitete Anweisungen (schon heute) |
| XSS | Texte werden nie als HTML ausgegeben, CSP bleibt streng |
| CSRF | keine Cookies, nur `Authorization` |
| Pfade in Dateinamen | Der Server kennt nur zufällige IDs, der Client bereinigt den Namen beim Speichern |
| Logs | keine Inhalte, Tokens oder IP-Adressen (F13), Rotation, 14 Tage |
| Gekaperter Server | kennt keine Schlüssel und Inhalte; siehe Sicherheitsnummer |

**Datenschutz:** IP-Adressen nur im Speicher. Zugestellte Nachrichten werden gelöscht, nicht zugestellte nach 30 Tagen, Hinweise nach 90, erledigte
Meldebeweise nach 180. Kontolöschung mit 7 Tagen Bedenkzeit löscht danach alles; Gruppen gehen vorher an ein anderes Mitglied. Der Export enthält
alles, was der Server über das Konto hat. Datenschutzerklärung und rechtliche Pflichten (DSGVO, Melde- und Löschpflichten, Jugendschutz) brauchen
**Prüfung durch eine Fachperson**, das kann Code nicht ersetzen.

**Meldungen:** Der Spieler wählt Nachrichten aus und sieht vor dem Absenden genau, was die Moderation bekommt. Der Server prüft, dass sie genau so
geschrieben wurden (Message Franking), und lehnt gefälschte ab. Eine Meldung führt nie automatisch zu einer Strafe.

## 8. Berechtigungsmodell

Jede Sicht- und Aktionsfrage läuft über `PrivacyService.may(wer, wen, was)`. Reihenfolge: eigenes Konto → gesperrt → blockiert (beide Richtungen) →
Unsichtbar → Ausnahme für diesen Spieler → Stufe → Standard. Unbekannte Werte bedeuten immer **Nein**.

| Einstellung | Standard |
|---|---|
| Freundschaftsanfragen | Jeder (dazu weiterhin „Freunde von Freunden“) |
| Private Nachrichten | Freunde |
| Online-Status | Freunde |
| Zuletzt online | Freunde |
| Spielaktivität | Freunde |
| Minecraft-Server | Freunde (wie heute). Die bisherige Launcher-Einstellung wird übernommen |
| Party-Einladungen | Freunde |
| Zu Gruppen hinzufügen | Freunde, immer mit Annahme |
| Profil | Jeder |
| Freundesliste | Niemand |
| Statusnachricht | Freunde |
| „Über mich“, Links, Lieblingsserver, „Bei Lumora seit“ | Freunde |
| Spielzeit, Statistik | Niemand |
| In der Suche gefunden werden | Jeder, nur mit vollständigem Namen oder UUID |

**Unsichtbar** gewinnt gegen alles: Badge, Cosmetics-Abfragen, Statuszeilen, Party, Lesebestätigung, Schreibanzeige, „zuletzt online“ und Hinweise verhalten sich,
als wäre der Spieler offline. Folge: Cosmetics sind für andere dann nicht zu sehen. Ein gemeinsamer Test ruft jeden Weg als Fremder ab und
vergleicht die Antwort mit der für einen Spieler, der wirklich offline ist.

**Gruppen:** Besitzer, Administrator, Moderator, Mitglied, dazu die vorhandenen eigenen Rollen. Einzelne Rechte: einladen, entfernen, Rollen vergeben, Infos ändern,
Links verwalten, anheften, Nachrichten für alle entfernen. Niemand vergibt mehr Rechte, als er selbst hat.

**Systemrollen:** Moderation für `team` und `founder`, Limits ändern nur `founder`. Jede Aktion steht im Protokoll.

## 9. Client-Integration

**Launcher:** Die Seite „Freunde“ wird zum Bereich mit Freunde, Nachrichten, Party, Entdecken und Einstellungen. Wiederverwendet werden `SocialRow`, `ChatView`,
`SocialDialog`, `ContextMenu` und `TabBar`. Neu sind eine gemeinsame Suche, eine Liste, die nur sichtbare Einträge zeichnet, und Hinweise außerhalb des
Chats. Partys, Bearbeiten, Löschen und Suchen kommen auf den Stand des Spiels.

**Im Spiel:** `SocialView` zieht auf `AddonView`/`ViewManager` um. Damit gibt es Rechtsklick, Ziehen und Tastatur in allen 16 Versionen ohne eigene Adapter.
Vorhanden und nutzbar sind Farbwähler, Kontextmenü, Emoji-Auswahl, Link-Vorschau und Texteingabe.

| Funktion | Weg |
|---|---|
| Friends HUD | neues Widget im vorhandenen HUD-System |
| Spielermenü (Mittelklick) | dazu: Party-Einladung, Profil, Blockieren, Melden, Entfernen |
| Tab-Liste | Freundesfarbe und Symbol über das vorhandene Register, Sortierung als eigener Schalter |
| Namen über Spielern | Freundesmarkierung im vorhandenen Register neben dem Lumora-Badge |
| Freunde auf dem Server | Abgleich mit der Tab-Liste auf dem PC, ohne Anfrage an den Server |
| Tasten | Freunde (U, vorhanden), Chat öffnen, schnelle Party-Einladung; bei Konflikten unbelegt |
| Hinweise | vorhandene Anzeige plus Töne, Ruhezeiten, Kategorien und Verlauf. „Beschäftigt“ schaltet stumm |

Jedes Modul ist einzeln abschaltbar. **Alle Texte stehen in den Sprachdateien.**

**Performance (feste Regel):** keine Speicheranforderung und keine Suche je Bild in HUD, Tab-Liste und Namen. Markierungen kommen aus einer fertigen Liste, die
nur bei Änderungen neu entsteht. Köpfe werden als Textur gezeichnet statt als 64 Rechtecke. Verschlüsselung und Datenbank laufen nie im
Spiel- oder Zeichen-Thread. Ziele, jeweils gemessen: 500 Freunde und 10.000 Nachrichten ohne Ruckeln, Friends HUD unter 0,1 ms je Bild.

## 10. Entwicklungsphasen und Abhängigkeiten

```
0 Reparaturen ► 1 Fundament ► 2 Freunde & Privatsphäre ─┬────────► 7 Profile & Hinweise ► 8 Entdecken
                      └────► 3 Schlüssel & Geräte ► 4 Direktchat ► 5 Gruppen ► 6 Party
                                                         └► 9 Anhänge & Nachweis (nach 5) ► 10 Härtung
```

| Phase | Inhalt | Fertig, wenn |
|---|---|---|
| **0 Reparaturen** | F1 bis F13, je mit Test. Kein neues Verhalten außer strengerem Unsichtbar | alle Tests zeigen den Fehler vorher und nachher nicht mehr |
| **1 Fundament** | Services trennen, direkt speichern, Limits in die Datenbank, Fehlercodes, `caps`, `resume`, REST-Grundlage, wirksame Sperren, Export, Löschung | 0.4.6-Clients arbeiten unverändert weiter; Absturztest ohne Verlust; Lasttest mit 1.000 Verbindungen |
| **2 Freunde, Status, Privatsphäre** | Favoriten, Anheften, Ordner, Tags, Notizen, Sortierung, Ablauf und Cooldown von Anfragen, AFK, Statustext, alle 12 Einstellungen, neue Navigation, Friends HUD, Markierungen, Spieler melden | Unsichtbar-Test über alle Wege besteht |
| **3 Schlüssel und Geräte** | `lumora-e2ee`, Bibliothek fürs Spiel, Geräteverwaltung, Wiederherstellung, Sicherheitsnummer. Noch kein Chat | offizielle Testvektoren, Gegenprobe mit BouncyCastle, Abbruchtests, Laden auf Windows und macOS |
| **4 Direktchat** | verschlüsselt, offline, Bearbeiten, Löschen, Zitieren, Weiterleiten, Reaktionen, Anheften, Suche auf dem Gerät, Schreibanzeige, Lesebestätigung, Archiv, Nachricht melden | Datenbank, Logs und Backup enthalten nachweislich keinen Klartext |
| **5 Gruppen** | verschlüsselt, Rollen, Einladungen, Links, Übergabe, Erwähnungen | entferntes Mitglied kann nichts Neues lesen, neues nichts Altes; Lasttest mit 100 Mitgliedern |
| **6 Party** (übersprungen) | Leader-Wechsel, öffentlich/privat, Party-Chat, gemeinsamer Serverwechsel, Verlauf | Party übersteht Trennung und Neustart |
| **7 Profile und Hinweise** | Profil, Verknüpfungen, Statistik, Spielzeit, Verlauf, Töne, Ruhezeiten | Hinweise verraten nichts, was die Privatsphäre verbietet |
| **8 Entdecken** | Suche, Empfehlungen, Folgen, Aktivitäten, Freundschaftslevel, Vergleich | alles einzeln abschaltbar, standardmäßig sparsam |
| **9 Anhänge und Nachweis** | Dateien, Bilder, GIFs, Emotes, Link-Vorschau, Message Franking | Kontingente halten, gefälschte Meldung wird erkannt |
| **10 Härtung** | externe Prüfung, Lasttests, Penetrationstest, Bewertung des Schlüsselverzeichnisses | offene Befunde behoben |

**Stand 31.12.2026:** Phase 0 bis 5, 7 und 8 sind umgesetzt, Phase 6 ist übersprungen. Phase 0 und 1: Tests grün (Linux und Windows, mit Last-, Absturz- und Fuzz-Test), Phase 1 unabhängig geprüft und die Befunde
behoben. Für Phase 2 gilt dasselbe, dazu grün auf macOS (Intel und Apple Silicon). Noch nicht geprüft: die neue Ansicht im laufenden Spiel und die Zeit des Freunde-HUDs je Bild.

**Phase 3:** Tests grün auf Windows, Linux und macOS (Intel und Apple Silicon), der Server auch mit Java 21. Die Bibliothek lädt in Java 21 und 25 auf Windows und beiden Arten von Mac. Offizielle
Testvektoren und Gegenprobe mit BouncyCastle bestanden, ebenso Abbruchtests an jeder Schreibstelle. Zwei Sicherheitsprüfungen durch getrennte KI-Agenten und eine Gegenprüfung, alle Befunde
behoben oder als Grenze dokumentiert ([social-e2ee/README.md](social-e2ee/README.md), [SOCIAL_LAUNCHER.md](SOCIAL_LAUNCHER.md)). Die externe Prüfung aus Phase 10 ersetzt das nicht. Noch nicht
geprüft: das Zusammenspiel von Launcher, Spiel und Server von Hand, Drucken und Zwischenablage, das Aussehen im laufenden Spiel.

**Phase 4:** Direktnachrichten verlassen Spiel und Launcher nur noch verschlüsselt, alles aus der Tabelle ist umgesetzt ([social-e2ee/CHAT.md](social-e2ee/CHAT.md)). Der Nachweis läuft bei jedem Push:
Zwei echte Geräte schreiben sich über den echten Server, danach wird in Datenbank, Änderungsprotokoll, Log und Anfragen nach dem Text gesucht. Die Sicherheitsprüfung war eine eigene Durchsicht ohne
zweiten Prüfer. Noch nicht geprüft: Launcher, Spiel und Server zusammen von Hand und das Aussehen im laufenden Spiel.

**Phase 5:** Gruppen sind samt Name, Beschreibung und Rollen verschlüsselt, alles aus der Tabelle ist in Launcher und Spiel umgesetzt ([social-e2ee/GROUPS.md](social-e2ee/GROUPS.md)). Bei jedem Push
geprüft: Entfernte lesen nichts Neues, Neue nichts Altes, 100 Spieler schreiben gleichzeitig, und eine Gruppe aus echten Geräten hinterlässt auf dem Server keinen Klartext. 800 Geräte in einer Gruppe
sind gemessen, die Gerätezahl je Konto bleibt. Die Sicherheitsprüfung war wieder eine eigene Durchsicht ohne zweiten Prüfer. Noch nicht geprüft: Launcher, Spiel und Server zusammen von Hand und das
Aussehen im laufenden Spiel.

**Phase 6** ist übersprungen (Entscheidung des Betreibers vom 31.12.2026). Partys bleiben, wie sie sind: nur im Speicher des Servers, ohne eigenen Chat, und nur im Spiel. Die Tabellen dafür gibt es nicht.

**Phase 7:** Profile mit Text, Aussehen, Namen bei anderen Diensten, Lieblingsservern und Spielzeit, dazu Hinweise mit Verlauf, Tönen und Ruhezeiten, in Launcher und Spiel
([SOCIAL.md](SOCIAL.md), „Profile“ und „Hinweise“). Geprüft wird bei jedem Push, dass Hinweise und Profile nicht mehr sagen, als die Privatsphäre erlaubt, auch bei Spielern, die unsichtbar sind.
Anders als geplant: Die Tabellen stehen in `V11`, Profile und Hinweise laufen über die Echtzeit-Verbindung statt über REST, und was Freunde gerade tun, steht nicht auf dem Server, sondern nur im
Speicher von Launcher und Spiel. Ein Profil hat keine Adresse im Web, der Link dazu wirkt nur in Lumora. Noch nicht geprüft: Launcher, Spiel und Server zusammen von Hand und das Aussehen im
laufenden Spiel.

**Phase 8:** Suchen, Vorschläge, Folgen, Aktivitäten, Interessen, Freundschaftslevel, gemeinsame Server und Vergleich in Launcher und Spiel ([SOCIAL.md](SOCIAL.md), „Entdecken“). Alles hat einen
eigenen Schalter und ist ab Werk aus. Bei jedem Push wird geprüft, dass keiner dieser Wege mehr sagt, als die Privatsphäre erlaubt, auch nicht über Unsichtbare und Blockierte. Anders als geplant:
Die Tabellen stehen in `V12` (`user_discover`, `follows`, `discover_hidden`, `activities`, `worn_cosmetics`, `friend_servers`), alles läuft über die Echtzeit-Verbindung statt über REST, und die Suche
findet nur vollständige Namen. Nicht gebaut: Freunde einlesen und Verabredungen ([SOCIAL.md](SOCIAL.md), „Grenzen“). Noch nicht geprüft: Launcher, Spiel und Server zusammen von Hand und das
Aussehen im laufenden Spiel.

**Phase 9:** Dateien, Bilder, GIFs, eigene Emotes, Link-Vorschau und der Nachweis von Meldungen in Server, Launcher und Spiel ([social-e2ee/CHAT.md](social-e2ee/CHAT.md), „Dateien“ und „Melden“). Bei jedem Push
wird geprüft, dass die Kontingente halten, ein Ticket nur für eine Übertragung gilt und eine gefälschte Meldung abgelehnt wird, auch mit der echten Bibliothek. Anders als geplant: Dateien werden als Ganzes verschlüsselt statt in
Blöcken, eine abgebrochene Übertragung beginnt von vorne, und Dateien liegen nicht im Backup. Im Spiel lassen sich nur Screenshots anhängen, GIFs stehen dort still, und WebP gibt es nur als Datei: Java kann das Format nicht lesen. Der
Text bleibt bei 500 Zeichen. Noch nicht geprüft: Launcher, Spiel und Server zusammen von Hand und das Aussehen im laufenden Spiel.

**Phase 10** (begonnen am 31.12.2026): eigene Durchsicht des Servers aus Sicht eines Angreifers, alle Befunde behoben, Lasttests mit 1000 Spielern und 500 Freunden, Tests mit der Datenbank des
offiziellen Servers, ein geübtes Update mit automatischem Rückweg und die Bewertung des Schlüsselverzeichnisses ([social-e2ee/PRUEFUNG.md](social-e2ee/PRUEFUNG.md)). **Offen bleibt die externe
Prüfung samt Penetrationstest (E5):** Die kann nur eine unabhängige Stelle leisten, der Auftrag dafür steht im selben Dokument.

Jede Phase wird einzeln auf GitHub getestet und dokumentiert, bevor die nächste beginnt. Der Server bekommt **ein** Update nach Phase 10, mit Backup
(Entscheidung des Betreibers vom 26.12.2026). Bis dahin bleibt alles auf dem Branch `social-system`; Snapshot und Production folgen danach, jeweils nach Freigabe. **Öffentlich mit
„Ende-zu-Ende-verschlüsselt“ geworben wird erst nach der externen Prüfung.**

### Standard-Limits

Wie im Auftrag, zentral in `settings_global`, geprüft auf gültige Bereiche: 500 Freunde, 20 ausgehende und 50 eingehende Anfragen, 24 h Cooldown, 7 Tage
Gültigkeit, 50 Ordner, 10 Tags, 500 Zeichen Notiz, 4.000/8.000 Zeichen Nachricht, 10 Anhänge zu 25 MB, 20 angeheftete Nachrichten, 100
Gruppenmitglieder, 100 Gruppen, 10 Links, 30 Tage Aufbewahrung.

Nachrichtenlänge, Anhangzahl, Notizen und angeheftete Nachrichten kann der Server bei Verschlüsselung nur über die **Größe** begrenzen, den Rest prüfen die Clients. Ergänzt
werden: 4 Geräte je Konto (je Launcher und Spiel) und 250 MB Uploads am Tag. Der Lasttest aus Phase 5 bestätigt 800 Schlüssel in einer Gruppe.

## 11. Teststrategie

| Art | Inhalt |
|---|---|
| Unit | jeder Service ohne Netz, `PrivacyService` mit jeder Kombination aus Stufe, Beziehung und Ausnahme |
| Integration | echter Server, echtes PostgreSQL, echte Clients (vorhandenes Muster `SocialServerPgTest`), dazu der Rust-Client |
| Kompatibilität | aufgezeichnete Sitzungen eines 0.4.6-Clients gegen den neuen Server |
| Verschlüsselung | RFC-Testvektoren, Rust gegen Java, vertauschte, verlorene und doppelte Nachrichten, zwei Commits gleichzeitig |
| Abbruch | Prozessende an jeder Stelle zwischen Verschlüsseln, Speichern und Senden |
| Sicherheit | jeder Punkt aus Abschnitt 7 als Test, Fuzzing für Protokoll und Kennungen, Klartextsuche in Datenbank, Logs und Dump |
| Last | 1.000 Verbindungen, 500 Freunde, 100er-Gruppen, Wiederverbindung aller Clients gleichzeitig |
| Oberfläche | `FakeGraphics`-Tests für das Spiel, Typprüfung für den Launcher |
| Spiel | Freigabe durch den Nutzer; automatische Spielstarts nur auf Wunsch |

Gebaut und getestet wird auf GitHub unter Linux, Windows und macOS. Ohne bestandene Tests kein Snapshot.

## 12. Deployment und Migration

1. **Reihenfolge:** immer erst der Server, dann die Clients. Der Server unterstützt mindestens die letzten zwei Launcher-Versionen.
2. **Server-Update:** Dump und alte Server-Datei sichern, tauschen, Zustand prüfen, bei Fehler automatisch zurück. Jedes Update nur nach Freigabe. Das erste war am 31.12.2026 nach Phase 10 mit `packaging/server/update.sh`, Schema 5 auf 13, ohne Fehler. Vorher laufen die Servertests auch mit der Java-Version des Live-Servers (`install.sh` richtet Java 21 ein, GitHub testet mit 25).
3. **Migrationen** fügen nur hinzu. Alte Spalten entfernt erst eine spätere Version, damit ein Zurück möglich bleibt.
4. **Schalter:** Jeder neue Bereich lässt sich auf dem Server abschalten, ohne neues Release.
5. **Verschlüsselter Chat** startet im Snapshot, dann für alle. Danach lehnt der Server Klartext ab (`update_required`).
6. **Vor Phase 4 auf dem Server nötig:**
   - PostgreSQL 12 bekommt keine Updates mehr und muss erneuert werden. Ubuntu 22.04 wird noch bis 2027 versorgt, 24.04 ist sinnvoll.
   - Backups liegen nur auf derselben Platte. Eine verschlüsselte Kopie muss woanders hin.
   - Dateianhänge brauchen Platz: Bei 84 GB frei ist die Ablage zunächst auf 40 GB begrenzt.
7. **Vor dem ersten verschlüsselten Chat im Code nötig**, seit Phase 4 erledigt (Einzelheiten: [social-e2ee/README.md](social-e2ee/README.md#in-phase-4-gelöst)):
   - Pakete, die während „Unsichtbar“ nachgefüllt werden, dürfen niemandem ohne Recht auf den Online-Status auffallen.
   - Einladungen, die länger liegen als ein KeyPackage gilt, brauchen einen Weg.
   - Die Grenze von 1000 privaten Teilen je Gerät darf ein Freund nicht durch dauerndes Abholen erreichen.
   - Jeder Beitritt und jeder Commit wird gegen die unterschriebene Geräteliste geprüft.

## 13. Größte Risiken

| Risiko | Umgang |
|---|---|
| Fehler im MLS-Zustand (Absturz, zwei Geräte gleichzeitig) | alles in einer Transaktion, Abbruchtests, sauberer Neubeitritt |
| Windows blockiert die unsignierte Bibliothek | Zertifikat, sonst Chat im Spiel sichtbar aus |
| Sicherheitslücken in OpenMLS | feste Version, monatliche Prüfung, schnelles Update über den Launcher |
| Spieler verlieren den Wiederherstellungsschlüssel | deutlicher Hinweis; eine Hintertür gibt es bewusst nicht |
| Umfang | jede Phase ist für sich nützlich und kann das Ende sein |

## 14. Offene Entscheidungen

| Nr. | Frage | Vorschlag | Spätestens vor |
|---|---|---|---|
| E1 | PostgreSQL behalten statt MySQL | ja | Phase 1 |
| E2 | Alte Klartext-Nachrichten 30 Tage nach der Umstellung löschen | ja | Phase 4 |
| E3 | Zertifikat zum Signieren (kostenpflichtig, auf den Betreiber ausgestellt) | empfohlen | Phase 4 |
| E4 | PostgreSQL auf eine aktuelle Version bringen, Backup außerhalb | nötig | Phase 4 |
| E5 | Externe Sicherheitsprüfung | nötig, bevor damit geworben wird | Phase 10 |
| E6 | Datenschutzerklärung und Rechtliches durch Fachperson | nötig | Phase 4 |

## Quellen

OpenMLS [Repository](https://github.com/openmls/openmls), [Sicherheitshinweise](https://github.com/openmls/openmls/security/advisories),
[Prüfbericht](https://blog.openmls.tech/posts/2026-05-27-independent-audit/) · [RFC 9420](https://www.rfc-editor.org/rfc/rfc9420.html),
[RFC 9750](https://www.rfc-editor.org/rfc/rfc9750.html) · [libsignal](https://github.com/signalapp/libsignal) ·
[Smart App Control](https://support.microsoft.com/en-us/topic/what-is-smart-app-control-285ea03d-fa88-4d56-882e-6698afdb7003) ·
[JEP 472](https://openjdk.org/jeps/472) · [MIMI, Message Franking](https://www.ietf.org/archive/id/draft-ietf-mimi-protocol-07.txt)
