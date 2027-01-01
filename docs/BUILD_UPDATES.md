# Build-Updates: Umsetzungsplan

Der Launcher wird einmal installiert. Neue Lumora-Builds lädt, prüft und installiert er danach selbst, mehrere
nebeneinander und mit Rückweg auf ältere. Dieses Dokument ist der Plan dafür. Was davon fertig ist, steht im
Abschnitt „Stand“.

## Ausgangslage

| Vorgabe | Im Projekt vorhanden | Folge |
|---|---|---|
| Launcher in Rust/Tauri | `launcher-tauri`, seit dem Entfernen des Java-Launchers der einzige | Die Engine wird eine eigene Rust-Bibliothek daneben |
| Client „Java und LabyMod 4“ | eigener Client mit eigenem Lumora Loader, kein LabyMod-Code | Ein Build besteht aus den Lumora-JARs |
| MySQL, sofern verwendet | PostgreSQL im Lumora-Backend | neue Tabellen als Migration `V2` in PostgreSQL |
| vorhandenes Rollensystem | Spalte `users.role` mit `user`, `moderator`, `admin`, von keinem Code ausgewertet | wird auf die fünf Lumora-Rollen umgestellt |
| Client-Update | steckt im Launcher-Setup (`bundled/`, 40 JARs, 152 MB) | wird vom Launcher-Update getrennt |

Der mitgelieferte Ordner `bundled/` bleibt. Er ist der erste Production-Build und macht den ersten Start ohne
Build-Server möglich. Dateien daraus werden nie noch einmal geladen.

## 1. Architektur und Komponenten

Neue Bibliothek `launcher-tauri/src-tauri/crates/lumora-builds`, ohne Abhängigkeit von Tauri oder der Oberfläche:

| Komponente | Aufgabe |
|---|---|
| `ManifestManager` | Manifest lesen, Signatur, Schema, Pfade und Hashes prüfen |
| `ReleaseApiClient` | Release-API, Anmeldung für Snapshot |
| `DownloadManager` | parallele, fortsetzbare Downloads mit SHA-256 |
| `FileStore` | unveränderlicher Speicher nach SHA-256, von allen Builds geteilt |
| `BuildManager` | installieren, prüfen, reparieren, löschen, Zustand |
| `ReleaseChannelManager` | Production/Snapshot, automatisch oder festgelegt, neuester Build |
| `RollbackManager` | Status (zurückgezogen, gesperrt), vorherigen Build anbieten |
| `PlayerDataManager` | getrennte Lumora-Einstellungen, Datenformat, Sicherungen |
| `StorageManager` | nur die angebotenen Builds behalten, dazu den benutzten |
| `RecoveryManager` | letzter funktionierender Build, Fehlstarts, Reste abgebrochener Installationen |

`game/install.rs` bekommt statt des festen Ordners `bundled/` den Ordner des gewählten Builds. Der Rest des Spielstarts
bleibt, wie er ist. Das Selbst-Update des Launchers (`updater.rs`) bleibt ein eigenes System mit eigenem Setup
(Abschnitt „Den Launcher selbst veröffentlichen“). Ein Lumora-Build braucht kein neues Setup: Der Launcher meldet die Version, mit der er gebaut wurde, und ein Build
kann mit `minLauncherVersion` eine neuere verlangen.

## 2. Ordner auf dem Rechner des Spielers

Unter dem vorhandenen Datenverzeichnis:

```
builds/{production,snapshot}/<build-id>/   manifest.json, manifest.sig, files/…
cache/files/sha256/<ab>/<hash>             geteilter Speicher; builds/ verweist per Hardlink darauf (sonst Kopie)
cache/downloads/<hash>.part                angefangene Downloads
state/builds.json                          installiert, gewählt, zuletzt funktioniert, Fehlstarts
data/shared/                               Lumora-Einstellungen für Production (wie bisher)
data/snapshot/                             eigene Lumora-Einstellungen für Snapshot (Instanzen mit eigenem Ordner: snapshot/ darin)
data/backups/                              Sicherungen vor einer Umstellung des Datenformats
```

Instanzen, Welten und Screenshots bleiben an ihrem Ort. Kein Teil des Update-Systems schreibt dort hinein.

## 3. Manifest

Je Build ein unveränderliches Dokument, Schema-Version `1`:

```json
{
  "manifestVersion": 1, "channel": "production", "buildId": "0.3.4", "buildNumber": 412, "version": "0.3.4",
  "commit": "…", "created": "2027-01-10T12:00:00Z", "dataSchemaVersion": 1, "minLauncherVersion": "0.4.0",
  "minecraftVersions": ["26.3", "26.1.2"],
  "files": [
    { "path": "lumora-loader.jar", "sha256": "…", "size": 123, "type": "loader" },
    { "path": "lumora-client-mc26.3.jar", "sha256": "…", "size": 123, "type": "client", "minecraft": ["26.3"] },
    { "path": "lumora-client-mc26.3-fabric.jar", "sha256": "…", "size": 123, "type": "client", "minecraft": ["26.3"], "loader": "fabric" },
    { "path": "lumora-e2ee-windows-x64.dll", "sha256": "…", "size": 123, "type": "native", "platform": "windows-x64" }
  ]
}
```

- **Nur Nötiges laden:** `minecraft` und `loader` sagen, wofür eine Datei gebraucht wird. Statt 152 MB lädt ein Spieler
  den Loader und die JARs seiner Versionen. Fehlt später eine Version, lädt der Launcher sie vor dem Start nach.
- **`platform`** (`windows-x64`, `macos`): Die Datei ist nur für dieses System, andere laden sie nicht. Es steht im signierten Manifest. Ältere Launcher
  überlesen das Feld.
- **Signatur:** Ed25519 über die exakten Bytes. Zwei Schlüssel: Production nimmt nur den vorhandenen Release-Schlüssel an, der
  nie in die CI kommt. Snapshot hat einen eigenen. Wer die CI übernimmt, kann damit keinen Production-Build ausgeben.
- **Prüfungen:** Kanal und Build-ID müssen zur Anfrage passen, Pfade bestehen nur aus einfachen Namen, doppelte Pfade, falsche
  Hashes und übergroße Angaben werden abgelehnt. Downloadadressen bestimmt nicht das Manifest, sondern die feste API-Adresse
  und der Hash.
- **Snapshot-ID:** 5 bis 8 zufällige Zeichen (`a-z0-9`). Sie bleibt, bis die Version veröffentlicht ist; welcher Inhalt neuer ist, sagt
  die `buildNumber`.

Status, Beschreibung, bekannte Fehler und Release Notes gehören nicht ins Manifest, weil sie sich ändern dürfen. Sie kommen von
der API.

## 4. Backend

Im vorhandenen Lumora-Backend ein eigener HTTP-Dienst auf `127.0.0.1:25601`, von nginx unter `/api/v1/` nach außen gegeben (TLS
wie bisher). Kein neuer offener Port.

| Methode und Pfad | Zugriff |
|---|---|
| `GET /api/v1/channels` | alle; Snapshot erscheint nur mit Berechtigung |
| `GET /api/v1/channels/{channel}/latest` | Production alle, Snapshot mit Berechtigung |
| `GET /api/v1/builds?channel=…`, `/builds/{channel}/{id}`, `/builds/{channel}/{id}/manifest` | ebenso |
| `GET /api/v1/files/{sha256}` | Dateien veröffentlichter Production-Builds alle, sonst mit Berechtigung; `Range` erlaubt |
| `POST /api/v1/session/challenge`, `POST /api/v1/session` | Anmeldung über den Mojang-Sitzungsdienst wie bei Lumora Social |
| `PUT /api/v1/admin/files/{sha256}`, `POST /api/v1/admin/builds` | Berechtigung zum Hochladen |
| `GET /api/v1/admin/snapshot` | Berechtigung zum Hochladen; nur die ID des offenen Snapshots |
| `POST /api/v1/admin/builds/{channel}/{id}/{status,recommend,texts}` | Berechtigung zum Verwalten |
| `GET /api/v1/launcher`, `/launcher/{version}/{datei}` | alle; Entwürfe nur mit Berechtigung zum Verwalten |
| `POST /api/v1/admin/launcher` | Berechtigung zum Hochladen (legt einen Entwurf an) |
| `POST /api/v1/admin/launcher/{version}/status` | Berechtigung zum Verwalten |
| `GET /api/v1/addons …`, `POST /api/v1/admin/addons …` | der Addon-Store, siehe [ADDON_STORE.md](ADDON_STORE.md) |

Tabellen (Migration `V2`): `builds`, `build_files`, `release_files`, `role_permissions`, `release_tokens` (nur als Hash). Jede
Verwaltungsaktion steht in `audit_logs`. Manifest und Dateien eines veröffentlichten Builds lassen sich nicht ändern, nur Status
und Texte.

Snapshot: Es gibt höchstens **einen**, und er bleibt offen, bis seine Version veröffentlicht ist. Jedes Hochladen ersetzt seinen Inhalt
unter derselben ID, eine andere ID lehnt der Server ab (`snapshot_open`). Wird der Production-Build mit derselben oder einer
höheren `buildNumber` freigegeben, löscht der Server den Snapshot, und erst das nächste Hochladen öffnet einen neuen. Ein älterer
Build, der später fertig wird, und ein schon veröffentlichter Stand kommen nicht mehr hinein (`superseded`).

Aufräumen: Der Server vergisst Dateien, die kein Build, kein Addon und keine Launcher-Version mehr braucht. Dateien, die
jünger als 24 Stunden sind, bleiben immer, weil ihr Build noch angemeldet werden kann. Production-Builds, Launcher-Versionen
und Addons löscht der Server nie. Auf den Rechnern der Spieler ändert sich dadurch nichts.

Status: `draft`, `active`, `deprecated`, `withdrawn` (keine automatische Installation), `blocked` (startet nicht), `archived`.

## 5. Rollen und Berechtigungen

| Rolle | `lumora.channel.snapshot.access` | `lumora.release.manage` |
|---|---|---|
| User, LAC+ | – | – |
| Gremium, Team | ja | – |
| Founder | ja | ja |

Gespeichert wird nur die Rolle je Konto. Welche Rechte sie hat, steht einmal zentral in `role_permissions`. Der Server prüft bei
jedem Manifest und jeder Datei selbst. Der Launcher blendet Snapshot nur nach der Antwort des Servers ein, eine geänderte lokale
Datei bringt nichts. Verliert jemand das Recht, bleiben seine Snapshot-Builds liegen, starten aber nicht mehr, sobald der
Launcher das vom Server erfahren hat. Rollen vergibt ein Befehl auf dem Server (`--set-role`), nicht der Launcher.

## 6. Download und Installation

1. Neuesten Build des Kanals erfragen, Manifest laden und prüfen.
2. Mit dem Speicher vergleichen; auch Dateien aus `bundled/` und aus anderen Builds zählen als vorhanden.
3. Fehlende Dateien nach `cache/downloads` laden (fortsetzbar), SHA-256 prüfen, in den Speicher verschieben.
4. Build in einem Zwischenordner zusammensetzen, prüfen und in einem Schritt umbenennen.
5. Erst dann `state/builds.json` atomar umstellen. Der vorherige Build bleibt installiert.

Bricht etwas ab, ist der bisherige Build unverändert startbar. Ein laufendes Spiel behält seinen Build.

## 7. Oberfläche

Neue Seite **Builds**: Kanäle (Snapshot nur mit Berechtigung), Liste mit Status, Datum, Release Notes, Commit und bekannten
Fehlern, Knöpfe Installieren, Starten, Als Standard, Löschen, dazu Automatisch/Manuell (nur
Production). Den Release Channel wählt man
auch unter Einstellungen → Allgemein (nur mit Berechtigung sichtbar; eine neu vergebene Rolle gilt nach einem Neustart des Launchers). Auf der Startseite steht der
gewählte Build und ein Hinweis, wenn ein Update bereitliegt. Alle Texte stehen in den Sprachdateien.

Seit 0.4.6 zeigt und behält der Launcher feste Mengen, ohne Einstellung: bei **Production die neueste Version und die davor**, bei
**Snapshot genau einen, immer den neuesten**. Ältere löscht er nach einem Update und beim Aktualisieren der Liste. Eine ältere
Production-Version bleibt nur, solange sie Standard ist oder ein Spiel damit läuft.

Ein Snapshot darf unter derselben ID neuen Inhalt bekommen, erkennbar an der höheren `buildNumber`. Der Launcher ersetzt ihn
dann in einem Schritt (nie zurück auf eine niedrigere Nummer) und wartet damit, solange ein Spiel damit läuft. Launcher bis 0.4.5 können das nicht.

## 8. Rollback und Spielerdaten

- Zurück geht jederzeit auf einen installierten Build ohne Download, sonst werden fehlende Dateien geladen.
- `blocked` verhindert den Start und bietet den letzten funktionierenden Build an, `withdrawn` nur die automatische Installation.
- Vor dem ersten Start mit höherem `dataSchemaVersion` wird der Ordner der Lumora-Einstellungen gesichert. Beim Zurückgehen
  bietet der Launcher die passende Sicherung oder ein getrenntes Profil an.
- Nach drei Fehlstarts in Folge schlägt der Launcher den letzten funktionierenden Build vor. Ein vom Spieler beendetes Spiel
  zählt nicht. Welten setzt oder löscht der Launcher nie von selbst.

## 9. Build-Pipeline

`launcher-tauri/scripts/builds.mjs` sammelt `bundled/`, bildet die Hashes, signiert das Manifest, lädt nur fehlende Dateien
hoch und meldet den Build an.

- **Snapshot:** GitHub Actions nach jedem Push auf `main`, sobald das Setup gebaut, installiert und eine Version vorbereitet ist. Die Tests laufen dort nur von Hand (*Actions → build → Run workflow*), vor einem Release gehören sie dazu.
- **Production:** von Hand auf dem Rechner mit dem Release-Schlüssel, als `draft`, danach Freigabe. Ein getesteter Snapshot
  lässt sich übernehmen: gleiche Dateien, neues signiertes Manifest, kein erneuter Upload.

## 10. Tests

- Bibliothek: Manifest (Signatur, Pfade, Schema), Speicher, abgebrochene und fortgesetzte Downloads, falsche Hashes, Update,
  Rollback, Aufräumen, Fehlstarts, jeweils gegen einen lokalen HTTP-Server.
- Backend: Berechtigung je Rolle, Unveränderlichkeit, Status, Range, gegen ein echtes PostgreSQL wie die vorhandenen Tests.
- Abnahme: Spieler mit 0.3.3 aktualisiert auf 0.3.4. Geprüft wird, dass nur geänderte Dateien geladen werden, 0.3.3 wählbar
  bleibt, die Einstellungen erhalten sind und kein Launcher-Setup läuft.

## Reihenfolge und Stand

| Schritt | Inhalt | Stand |
|---|---|---|
| 1 | Alter Launcher entfernt, Übernahme seiner Daten, neuer Launcher ist die einzige Basis | fertig |
| 2 | Bibliothek `lumora-builds`: Manifest, Speicher, Downloads, Builds, Kanäle, Rollback von Hand | fertig |
| 3 | Backend: Migration, Rollen, Release-API | fertig, seit 23.12.2026 auf dem Server |
| 4 | Launcher: „Builds“ (Reiter in den Einstellungen), Spielstart mit gewähltem Build, getrennte Snapshot-Einstellungen | fertig |
| 5 | Veröffentlichungsskript und Abnahmetest gegen einen lokalen Server | fertig |
| 6 | Aufräumen, Wiederherstellung, Fehlstarts, Datenformat und Sicherungen | fertig |
| 7 | GitHub Actions (Job `snapshot`), Einrichtung auf dem Server | eingerichtet und eingeschaltet am 23.12.2026 |

Abnahme am 23.12.2026 gegen ein lokales Backend mit echtem PostgreSQL: 0.3.107 → 0.3.108 beim Start des Launchers, geladen
wurde nur die eine geänderte Datei (8 von 151 MB), 0.3.107 blieb wählbar. Sperren von 0.3.108 führte zurück auf 0.3.107. Snapshot
nur mit Rolle sichtbar, Übernahme nach Production ohne Upload, Smoke-Test 26.1.2 mit dem Snapshot-Build bestanden.

## Einrichtung auf dem Server (einmalig, erledigt am 23.12.2026)

1. Datenbank sichern (`docs/SOCIAL.md`, Abschnitt 4), dann das neue `lumora-social-server.jar` einspielen. Die Migration `V2` läuft
   beim Start. Sie macht aus `moderator` die Rolle `team` und aus `admin` die Rolle `founder`.
2. In die vorhandene Umgebungsdatei des Dienstes `LUMORA_RELEASE_KEY_PRODUCTION` (Inhalt von `update-key.pub`) und
   `LUMORA_RELEASE_KEY_SNAPSHOT` eintragen, in den Dienst `--releases-port 25601`.
3. Die beiden Blöcke `/api/v1/` aus `packaging/server/nginx-lumora.conf` in die nginx-Seite übernehmen, `nginx -t`, neu laden.
4. Als Dienstbenutzer mit derselben Umgebung: `--release-token ci upload <datei>`, `--release-token admin manage <datei>` und
   `--set-role <uuid> founder`. Eine Rolle bekommt nur ein Konto, das schon einmal bei Lumora Social angemeldet war.
5. Snapshot-Schlüssel erzeugen (`java packaging/SignRelease.java keygen …`), den öffentlichen Teil in
   `launcher-tauri/resources/snapshot-keys.pub` eintragen. Er gilt für Launcher, die danach gebaut werden.
6. In GitHub die Secrets `LUMORA_RELEASE_TOKEN` und `LUMORA_SNAPSHOT_KEY` anlegen, dann die Variable `LUMORA_SNAPSHOTS` auf `true`.

Die Tokens gelten ein Jahr (bis 23.12.2027); danach neue erzeugen (Schritt 4) und das GitHub-Secret ersetzen. Der Verwaltungs-Token
liegt neben den Signaturschlüsseln in `~/.lumora-signing/release-admin.token`.

## Einen Build veröffentlichen

```bash
node launcher-tauri/scripts/builds.mjs natives
gradlew :launcher:stageBundled
node launcher-tauri/scripts/builds.mjs publish --channel production --notes notes.md --token-file <admin-token>
node launcher-tauri/scripts/builds.mjs status production/0.3.4 active --token-file <admin-token>
```

`natives` holt die Bibliothek für die Verschlüsselung aus dem grünen Lauf dieses Commits auf GitHub. Ohne sie für jedes System gibt es keinen Build.

Aus einem getesteten Snapshot: `builds.mjs promote <build-id> --notes notes.md`. Fehlerhafter Build: `builds.mjs texts
production/0.3.4 --bug "…"`, dann `status production/0.3.4 withdrawn` oder `blocked`. Ein Setup und ein GitHub-Release braucht es nur,
wenn sich der Launcher selbst geändert hat.

## Den Launcher selbst veröffentlichen

Der Launcher fragt zuerst den eigenen Server nach einer neuen Version. Antwortet der nicht oder hat er keine Datei für dieses
System, fragt er GitHub. Auch beim Herunterladen ist GitHub der Ersatz, wenn eine Datei auf dem Server fehlt oder beschädigt ist. An beiden Orten
liegen dieselben Dateien, und der Launcher nimmt sie nur mit der Signatur des Release-Schlüssels über `SHA256SUMS.txt` an. Der
Server prüft sie beim Anmelden ebenfalls.

Nach dem GitHub-Release (`docs/RELEASE.md`), aus demselben Ordner. `builds.mjs launcher` nimmt Setup, Disk-Image, AppImage und
`.deb`, mit `--release-dir build/release-<v>` aus dem Ordner von `collect`. AppImage und `.deb` bietet ein Server erst an, wenn er
den Stand nach 0.5.0 hat, bis dahin laden Linux-Spieler von GitHub:

```bash
node launcher-tauri/scripts/builds.mjs launcher --notes notes.md --token-file <admin-token>
node launcher-tauri/scripts/builds.mjs launcher-status 0.4.0 active --token-file <admin-token>
```

**Vorabversion zum Testen:** `lumora.version` mit Zusatz, zum Beispiel `0.4.4-beta.1`, `gradlew :launcher:releaseDist` und dann `builds.mjs launcher
--prerelease`. Sie bekommt nur, wer in den Einstellungen den Update-Kanal „Vorabversion“ gewählt hat. Ein GitHub-Release ist dafür
nicht nötig.

Den GitHub-Release braucht es für offizielle Versionen weiterhin: Launcher bis 0.3.107 kennen nur ihn, und die Release-Seite ist der Weg von Hand. Eine
fehlerhafte Version an beiden Orten zurückziehen: `launcher-status 0.4.0 withdrawn` und den GitHub-Release als Entwurf setzen.
Solange der Server noch eine andere Version kennt, entscheidet er allein.
