# Build-Anleitung

## Voraussetzungen

| Werkzeug | Version | Hinweis |
|---|---|---|
| JDK | **25** (getestet: Amazon Corretto 25.0.3) | Minecraft 26.1 und Fabric Loom verlangen Java 25. Gradle sucht passende Toolchains automatisch. |
| Gradle | nicht nötig | Der Wrapper (`gradlew`/`gradlew.bat`) lädt Gradle 9.7.1 und prüft die SHA-256-Summe. |
| Rust | stable (rustup, MSVC-Toolchain) | für den Launcher, dazu die Microsoft C++ Build Tools |
| Node.js | LTS | für die Oberfläche des Launchers; einmal `npm ci` in `launcher-tauri` |
| Perl | nur für die Verschlüsselung | Windows: Strawberry Perl, dazu `OPENSSL_SRC_PERL=C:/Strawberry/perl/bin/perl.exe`. Baut OpenSSL für die Schlüsseldatenbanken (Feature `cipher`), siehe unten. |
| Internet | – | Beim ersten Build lädt Loom Minecraft 26.1.2 und Fabric (~200 MB in den Gradle-Cache) |

## Befehle (Windows, PowerShell oder cmd)

```bat
gradlew.bat build
```
Kompiliert alle Java-Module (Client je Version, API, Loader, Social-Server) und führt ihre Unit-Tests aus.

```bat
cd launcher-tauri\src-tauri
cargo test --workspace
```
Unit-Tests des Launchers. Die Oberfläche prüft `npm run check` in `launcher-tauri`.

```bat
gradlew.bat :launcher:stageBundled
cd launcher-tauri
npm run tauri dev
```
Baut die mitgelieferten Lumora-JARs nach `launcher-tauri\build\bundled` und startet den Launcher aus dem Quellcode,
siehe [launcher-tauri/README.md](../launcher-tauri/README.md).

```bat
gradlew.bat :launcher:releaseDist
```
Baut das Release nach `build\release\`: Setup, `LumoraClient.exe`, Social-Server, README, Lizenzen und die signierte
`SHA256SUMS.txt`. Nur das Setup: `gradlew.bat :launcher:setup`.

`LumoraClient.exe` ist dasselbe Setup unter dem Namen, den der frühere Java-Launcher (bis 0.3.107) bei seinem
Selbst-Update herunterlädt und startet. So kommen bestehende Spieler ohne eigenes Zutun auf den neuen Launcher.

Linux/macOS: dieselben Befehle mit `./gradlew`. Jedes Paket entsteht nur auf seinem System: das Setup unter Windows, das
Disk-Image unter macOS, AppImage und `.deb` unter Linux. Alle zusammen baut GitHub, `builds.mjs collect` holt sie
(siehe [RELEASE.md](RELEASE.md)).

### Ohne Perl

```bat
cd launcher-tauri\src-tauri
cargo check -p lumora-launcher -p lumora-builds --no-default-features
cd ..
npm run tauri dev -- -- --no-default-features
```
Ohne das Feature `cipher` läuft der Launcher, „Geräte und Schlüssel“ ist dann nicht verfügbar. Das geht nur im Entwicklungsprofil: Ein Release ohne `cipher`
bricht mit `compile_error!` ab. `releaseDist` und `:launcher:setup` brauchen deshalb Perl auf dem Rechner, der sie baut.

### Bibliothek für das Spiel

`lumora-e2ee-windows-x64.dll`, `lumora-e2ee-macos.dylib` und `lumora-e2ee-linux-x64.so` baut GitHub (`.github/workflows/e2ee.yml`, aufgerufen von `build.yml`, `macos.yml` und `linux.yml`). Für ein Setup oder
einen Build auf dem eigenen Rechner:

```bash
node launcher-tauri/scripts/builds.mjs natives   # lädt sie aus dem grünen Lauf genau dieses Commits (braucht gh)
gradlew :launcher:stageBundled
```
`natives` prüft die `SHA256SUMS.txt` und legt alle drei nach `launcher-tauri/build/native`. Fehlen sie, warnt `stageBundled` nur, Setup, `publish` und `promote`
brechen ab. Daneben steht in `COMMIT.txt`, von welchem Commit sie sind: `publish` nimmt nur die von `HEAD`, und nur, wenn `stageBundled` genau sie eingesammelt hat.

## Eigener Git-Server (Forgejo)

Auf dem eigenen Git-Server läuft `.forgejo/workflows/build.yml`: Build und alle Java-Tests, der Social-Server auf Java 21 mit PostgreSQL 12, die
Verschlüsselungsbibliothek und die Seite des Launchers. Alles für Windows und macOS, das Setup, Snapshots und Releases kommen weiter von
GitHub (`.github/workflows`). Solange es den Ordner `.forgejo/workflows` gibt, beachtet Forgejo die Abläufe in `.github` nicht, es wird
dort also nichts doppelt veröffentlicht. Zugangsdaten braucht der Ablauf keine.

- **Nötig:** ein Forgejo Runner unter Linux (x64) mit Docker und dem Label `docker`, mindestens 8 GB Arbeitsspeicher und 30 GB Platz.
- **Tests:** Hier laufen bei jedem Push alle Tests, die nur Linux brauchen. GitHub baut bei einem Push nur. Die Tests für Windows und macOS
  startet man dort von Hand: *Actions → build* oder *macos → Run workflow*, auf jeden Fall vor einem Release.
- **Nicht auf dem Rechner des Social-Servers:** Ein Build führt Code aus dem Repository aus und braucht viel Leistung.
- **Nur für eigene Repositories:** Pull Requests von Fremden erst nach einem Blick auf die Änderung freigeben.

## macOS (Beta)

> **Stand:** Die CI (`.github/workflows/macos.yml`) baut App und Disk-Image, testet den Launcher auf Apple Silicon und
> Intel, startet die App und bereitet Minecraft 26.3 und 1.8.9 vor. Ein Spielstart, die Anmeldung und das Mikrofon sind auf einem
> Mac noch nicht erprobt, deshalb steht das Disk-Image als Beta in den Releases (ab der Version nach 0.5.0). Findet GitHub keinen freien Mac, startet
> `retry.yml` die betroffenen Schritte von selbst neu.

```sh
rustup target add aarch64-apple-darwin x86_64-apple-darwin
cd launcher-tauri && npm ci && cd ..
./gradlew :launcher:setup
```
baut `launcher-tauri/build/LumoraLauncher-<version>.dmg` (nötig sind auch die Xcode Command Line Tools).

- **Eine App für Apple Silicon und Intel** (Universal Binary), ab macOS 13.1. Eine Intel-App würde auf Apple Silicon unbemerkt
  über Rosetta laufen und auch Java und Minecraft als Intel-Version laden. Mit nur einer Datei kann das nicht passieren.
- **Einstellungen:** `src-tauri/tauri.macos.conf.json`, `Info.plist`, `Entitlements.plist` und `infoplist/` (Texte der
  Nachfragen für Mikrofon und lokales Netzwerk auf Deutsch und Englisch). macOS fragt im Namen des Launchers, weil er
  das Spiel startet.
- **Mitgelieferte Dateien** liegen in `Lumora Launcher.app/Contents/Resources`. In die App wird nie geschrieben, alle Daten
  liegen in `~/Library/Application Support/LumoraClient`.
- **Signatur:** nur ad hoc. Es gibt kein Apple-Entwicklerzertifikat und keine Notarisierung. Deshalb blockiert macOS die
  App beim ersten Öffnen, und nach jeder neuen Version kann es erneut nach Mikrofon und Schlüsselbund fragen.
- **Kein Selbst-Update:** Der Launcher öffnet nur die Release-Seite, und das erst, wenn ein Release
  `LumoraLauncher-<version>.dmg` neben der signierten `SHA256SUMS.txt` enthält.

### Die App zum ersten Mal öffnen

1. Disk-Image öffnen und „Lumora Launcher“ in den Ordner **Programme** ziehen. Nicht direkt aus dem Image starten.
2. Den Launcher einmal öffnen. macOS meldet, dass es den Entwickler nicht prüfen kann. Den Hinweis schließen.
3. **Systemeinstellungen → Datenschutz & Sicherheit**, unter „Sicherheit“ beim Lumora Launcher **Dennoch öffnen** wählen und
   bestätigen. Der Knopf erscheint nur etwa eine Stunde lang nach dem Versuch aus Schritt 2.

Das erlaubt nur diese eine App. Gatekeeper sollte niemand dafür abschalten. Wer der Datei nicht traut, baut die App selbst.

## Linux (Beta)

> **Stand:** Die CI (`.github/workflows/linux.yml`) baut AppImage und `.deb`, installiert sie unter Ubuntu, Debian und Fedora,
> startet das Fenster, mit GNOME Keyring und ohne Schlüsselbund, und bereitet Minecraft 26.3 und 1.8.9 vor (`packaging/linux/check.sh`). Von Hand gestartet, spielt sie
> außerdem 1.8.9, 1.12.2 und 26.1.2 im Demo-Modus ohne Grafikkarte an (`--smoke-test`). Die Anmeldung, das Spielen mit
> Grafikkarte, das Mikrofon und KWallet sind auf einem echten PC noch nicht erprobt.

```sh
sudo apt install build-essential curl file libayatana-appindicator3-dev libgtk-3-dev librsvg2-dev libssl-dev \
  libwebkit2gtk-4.1-dev libxdo-dev patchelf pkg-config wget xdg-utils
cd launcher-tauri && npm ci && cd ..
node launcher-tauri/scripts/builds.mjs natives   # die Verschlüsselungsbibliothek, siehe oben
./gradlew :launcher:setup
```
baut `launcher-tauri/build/LumoraLauncher-<version>.AppImage` und `.deb`, nur für x64.

- **Auf einem alten System bauen:** Die Pakete laufen nur dort, wo die Bibliotheken mindestens so neu sind wie beim Bauen.
  Die CI nimmt deshalb einen Container mit Ubuntu 22.04.
- **Mitgelieferte Dateien** liegen in `/usr/lib/Lumora Launcher`, beim AppImage an derselben Stelle im Image. Alle Daten liegen in
  `~/.local/share/lumora-client`.
- **Umgebung:** Das AppImage setzt Variablen, die auf seine eigenen Bibliotheken zeigen. `src-tauri/src/child.rs` nimmt sie für
  Java, das Spiel, den Browser und den Dateimanager wieder heraus.
- **Minecraft bis 1.12.2:** LWJGL 2 verlangt eine Versionskennung in Javas `libjawt.so`, die Java 21 nicht mehr hat. Der
  Launcher nimmt diese Pflicht beim Entpacken heraus (`src-tauri/src/game/natives.rs`). LWJGL 2 braucht außerdem `xrandr`.
- **Schlüsselbund:** `src-tauri/src/secret.rs` legt je Dateiart einen Schlüssel über D-Bus in den Secret Service (Schema
  `dev.lumora.launcher.Key`). Anmeldungen von früher verschlüsselt der Launcher beim nächsten Start. Gibt es keinen Schlüsselbund,
  bleiben sie unverschlüsselt mit `0600`, und Schlüssel für den Chat nimmt er nicht an. Ist er gesperrt, gibt es einen Fehler und
  nie Klartext. Der Kontowechsel im Spiel liest denselben Schlüssel mit `libsecret` (`lumora-core/account/Keyring.java`).
- **Test mit echtem Schlüsselbund:** Die Tests mit `real_` im Namen laufen nur von Hand oder in `linux.yml`, siehe dort.
- **Verschlüsselungsbibliothek:** Sie entsteht unter Ubuntu 22.04 mit eigenem OpenSSL (Feature `vendored`) und braucht vom System
  nur die C-Bibliothek. In den Paketen liegt sie als `.so.gz`, weil das Werkzeug für das AppImage jede Bibliothek darin
  verändert und dann die Prüfsumme nicht mehr stimmt. Der Launcher entpackt sie.
- **Kein Selbst-Update:** wie unter macOS, maßgeblich ist das AppImage im Release.

## Smoke-Test des fertigen Clients

```bat
launcher-tauri\src-tauri\target\release\lumora-launcher.exe --smoke-test --profile 26.1.2
```
Installiert alles (oder prüft es), startet Minecraft im **offiziellen Demo-Modus** (keine Anmeldung nötig),
prüft Hauptmenü und Menüs, betritt eine Demo-Welt (Schlaganimationen, ESC-Menü, Hub), schreibt
`%APPDATA%\LumoraClient\diagnostics\smoke-26.1.2.json` und beendet das Spiel. Exit-Code 0 bedeutet bestanden.
Mit `--profile 1.21.11` bzw. `--profile 1.21.8` werden die anderen Versionen getestet.
Weitere Befehle ohne Fenster: `--install-only [--profile <Version>] [--repair]` und `--version`. Außerhalb einer Installation
zeigt `LUMORA_BUNDLED_DIR` auf `launcher-tauri\build\bundled`.

Mit `LUMORA_HOME=<Ordner>` lässt sich ein separates Datenverzeichnis nutzen, z. B. für CI.

## Microsoft-Anmeldung (Azure-App)

Seit 0.3.44 ist Lumoras eigene Anwendungs-ID fest eingebaut (`launcher-tauri/src-tauri/src/auth`, keine Einstellung mehr):
`54473e32-df8f-42e9-a649-9419b0dab9d3`. Sie ist eine öffentliche Client-ID ohne Secret (Browser-Anmeldung mit PKCE).
So wurde bzw. wird eine solche App eingerichtet, etwa für einen eigenen Build:

1. Im [Azure-Portal](https://portal.azure.com) unter **App-Registrierungen → Neue Registrierung** eine App anlegen.
   - Unterstützte Kontotypen: **Persönliche Microsoft-Konten** (Minecraft-Konten sind Consumer-Konten; der Launcher nutzt den `consumers`-Tenant).
   - Unter **Authentifizierung → Plattform hinzufügen → Mobile und Desktopanwendungen** die Umleitungs-URI
     **`http://localhost`** eintragen. Diese URI nutzt die Browser-Anmeldung des Launchers (Authorization Code + PKCE,
     zufälliger lokaler Port, den Microsoft bei `localhost` ignoriert).
   - Unter **Authentifizierung → Öffentliche Clientflows zulassen** auf **Ja** setzen (für die Alternative „Mit Code anmelden“).
2. Die **Anwendungs-ID (Client-ID)** notieren. Sie ist eine GUID und kein Geheimnis. Ein Client-Secret wird nicht verwendet.
3. **Freischaltung für die Minecraft-API:** Neu registrierte Apps erhalten von `api.minecraftservices.com`
   den Fehler *403 „Invalid app registration, see https://aka.ms/AppRegInfo“*, bis Mojang/Microsoft die App
   freigegeben hat. Den Antrag stellt man über den unter **https://aka.ms/AppRegInfo** beschriebenen Weg.
   Bearbeitungsdauer und Kriterien liegen bei Microsoft.
4. Für einen eigenen Build die Client-ID in `launcher-tauri/src-tauri/src/auth` eintragen.

Ist eine Client-ID (noch) nicht freigegeben, funktionieren Installation, Smoke-Test und alle Diagnosefunktionen. Nur der
Start mit einem Konto ist dann nicht möglich, und der Launcher meldet das verständlich.

## Discord Rich Presence

Auch die Discord-Anwendungs-ID ist fest eingebaut (`discord.rs`: `1568277782901948486`), Rich Presence ist immer
an. Ein Bild namens „lumora“ unter *Rich Presence → Art Assets* der Discord-Anwendung wird als Symbol angezeigt.

## Fehlermeldungen beim Build

| Meldung | Ursache / Lösung |
|---|---|
| `Unsupported class file major version 69` / Toolchain nicht gefunden | JDK 25 installieren oder `org.gradle.java.installations.paths` setzen |
| `Could not resolve com.mojang:minecraft:26.1.2` | keine Internetverbindung beim ersten Build |
| `The Lumora jars are missing` | zuerst `gradlew.bat :launcher:stageBundled` ausführen |
| `A release needs the feature cipher` | nicht mit `--no-default-features` bauen, Perl installieren |
| `every build needs the encryption library` | `builds.mjs natives`, dann `:launcher:stageBundled` |
| `companion mod jar was not built` | `:client-mc26.1.2:jar` fehlgeschlagen, Ausgabe davor prüfen |
