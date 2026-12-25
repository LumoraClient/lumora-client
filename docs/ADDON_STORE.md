# Addon-Store

Addons, die Lumora veröffentlicht, liegen auf dem Lumora-Server. Im Spiel erscheinen sie im Lumora-Hub unter
**Addon-Store** (links, direkt unter „Addons“): ansehen, installieren, aktualisieren, entfernen. Ein Addon läuft nach dem nächsten Start des Spiels.
Die Bibliothek (eigene JARs aus dem Ordner `addons/`) bleibt daneben bestehen.

## Ein Addon veröffentlichen

```bash
node launcher-tauri/scripts/addons.mjs publish mein-addon-1.0.0.jar --icon icon.png --notes "Erste Version"
```

- Alles über das Addon steht in seiner `lumora-addon.json` ([CREATE_ADDON.md](CREATE_ADDON.md)): Id, Name, Version, Beschreibung,
  Autoren, nötige Lumora-API, Minecraft-Versionen, Berechtigungen, Abhängigkeiten. Der Server liest sie selbst aus der JAR.
- Die Version ist **sofort für alle da**, es gibt keinen Entwurf. Vorher also im eigenen Spiel testen (JAR in `addons/` legen).
- **Update:** Version in der `lumora-addon.json` erhöhen, neu bauen, derselbe Befehl.
- Eine veröffentlichte Version ändert ihre Datei nie. Dieselbe JAR noch einmal zu veröffentlichen erneuert nur Bild und Neuerungen.
- Das Bild ist ein PNG bis 512 × 512 Pixel und 256 KB. Ohne `--icon` bleibt das bisherige.
- Ids, die `lumora` sind oder mit `lumora-` beginnen, gehören zum Client und werden abgelehnt.
- Steht ein Addon unter der GPL, muss sein Quellcode für alle erreichbar sein, die es herunterladen.

| Befehl | Wirkung |
|---|---|
| `addons.mjs list` | alle Addons mit Versionen, Status und Downloads |
| `addons.mjs withdraw <id> [version]` | nimmt eine Version oder das ganze Addon aus dem Store |
| `addons.mjs restore <id> <version>` | stellt eine Version wieder hinein |

Zurückziehen entfernt das Addon nicht bei Spielern, die es schon haben. Einen Fehler behebt deshalb eine neue, höhere Version.

Das Werkzeug liest den Verwaltungs-Token aus `~/.lumora-signing/release-admin.token` und den Release-Schlüssel aus
`~/.lumora-signing/release-ed25519.key`. Beide bleiben auf dem Rechner. Der Token der Build-Pipeline darf keine Addons
veröffentlichen.

## LumoraVoice

Der Sprachchat ist ein Addon aus dem Store (Id `lumoravoice`). Launcher und Client bringen ihn nicht mehr mit; sein Quellcode
bleibt hier in `lumora-voice/`. Für eine neue Version `voiceVersion` in `lumora-voice/build.gradle.kts` erhöhen, dann:

```bash
./gradlew :lumora-voice:build
node launcher-tauri/scripts/addons.mjs publish lumora-voice/build/libs/lumora-voice-1.1.0.jar --notes "…"
```

- Die Einstellungen liegen weiter in `config/lumoravoice.json` der Instanz. Wer den eingebauten Sprachchat hatte, behält sie,
  sobald er das Addon installiert.
- Client 0.3.106 bis 0.3.107 und Snapshots aus dieser Zeit haben den Sprachchat eingebaut. Der Store zeigt dort „Fest eingebaut“,
  und der Launcher übergibt ihn diesen Builds weiterhin.

## Sicherheit

Ein Addon ist Code, der im Spiel jedes Nutzers läuft. Deshalb zählt nicht, was der Server sagt, sondern eine Erklärung, die auf
dem eigenen Rechner mit dem Release-Schlüssel unterschrieben wurde (Ed25519):

```json
{"type":"lumora-addon","id":"spotify","version":"1.2.0","sha256":"…","size":107639}
```

Der Client installiert eine JAR nur, wenn die Unterschrift zu seinem eingebauten Schlüssel passt, Größe und SHA-256 stimmen und
die `lumora-addon.json` in der JAR dieselbe Id und Version nennt. Wer nur den Server oder nur den Token hat, kann also keinen
fremden Code verteilen. Der Client sendet beim Abfragen nichts über den Spieler.

## Schnittstelle

Teil des HTTP-Dienstes aus [BUILD_UPDATES.md](BUILD_UPDATES.md), Abschnitt 4 (`https://lumora.jardateien.de/api/v1`).

| Methode und Pfad | Zugriff |
|---|---|
| `GET /addons` | alle; mit `ETag`, ohne Änderung nur `304`. Zurückgezogene Versionen sieht nur die Verwaltung |
| `GET /addons/{id}/icon` | alle |
| `GET /addons/{id}/{version}/file` | alle; `Range` erlaubt, ein Download ohne `Range` wird gezählt |
| `PUT /admin/files/{sha256}` | Berechtigung zum Hochladen |
| `POST /admin/addons` (`statement`, `signature`, `notes`, `icon`) | Berechtigung zum Verwalten |
| `POST /admin/addons/{id}/{version}/status` (`active`, `withdrawn`) | Berechtigung zum Verwalten |

Tabellen (Migration `V4`): `addons`, `addon_versions`; die Dateien liegen wie die Builds in `release_files` und im selben Ordner,
sind also in der nächtlichen Sicherung. Das Aufräumen alter Snapshots lässt sie unberührt. Veröffentlichen und Statuswechsel stehen
in `audit_logs`.
