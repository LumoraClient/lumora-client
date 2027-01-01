# Lumora Launcher (Tauri)

Der Lumora Launcher, geschrieben in Rust mit Tauri 2. Die Oberfläche ist eine Web-Oberfläche
(Svelte + TypeScript + Vite), die Logik läuft vollständig in Rust. Im Launcher gibt es kein Java mehr.
Java wird nur noch zum Starten von Minecraft heruntergeladen.

## Daten und Umstieg vom Java-Launcher

Der frühere Java-Launcher (bis 0.3.107) nutzte dasselbe Datenverzeichnis. Konten, Instanzen, Welten, Spielzeit und
Einstellungen sind deshalb sofort da. `src-tauri/src/legacy.rs` holt beim ersten Start einmalig nach, was der alte Launcher
selbst umgestellt hätte: ältere Einstellungsformate, die einzelne Anmeldung `auth/session.bin`, die Profile „vulkan“ und
„opengl“, bestehende Instanzordner und die Auswahl seines Installers (`setup.json`). Danach entfernt der installierte
Launcher die alten Programmdateien (`%LOCALAPPDATA%\LumoraClient\portable`, alte Installation, alte Update-Downloads).
Spielerdaten löscht er nie, und was noch läuft, bleibt bis zu einem späteren Start liegen.

| Daten | Ort | Format |
|---|---|---|
| Datenverzeichnis | `%APPDATA%\LumoraClient`, Override `LUMORA_HOME` | `src-tauri/src/paths.rs` |
| Konten | `auth/accounts.json` und `auth/accounts/<uuid>.bin` | Index-JSON plus DPAPI-Hülle `LMD1` |
| Eigene Geheimnisse | z. B. CurseForge-Schlüssel | DPAPI-Hülle `LMS1` |
| Schlüssel für die Verschlüsselung | `e2ee/<uuid>/` | [docs/SOCIAL_LAUNCHER.md](../docs/SOCIAL_LAUNCHER.md) |
| Sprachtexte | `resources/lang/*.json` | Schlüssel mit Platzhaltern `{0}` |

Die Microsoft-Anmeldung nutzt eine öffentliche Client-ID mit PKCE, ohne Client-Secret. Tokens werden nie geloggt.

## Entwickeln

Voraussetzungen: Rust (rustup, MSVC-Toolchain), Node.js LTS, Microsoft C++ Build Tools und WebView2 (bei Windows 11 dabei).

```powershell
cd launcher-tauri
npm install
npm run tauri dev
```

Ohne Perl: `npm run tauri dev -- -- --no-default-features`, siehe [docs/BUILD.md](../docs/BUILD.md).

Zum Testen mit einem eigenen Datenverzeichnis wird `LUMORA_HOME` gesetzt. Der Ordner `bundled` (Lumora Client und Loader mit `bundled-mods.json`) liegt im fertigen Launcher neben der exe; beim Entwickeln zeigt `LUMORA_BUNDLED_DIR` auf die Ausgabe des Gradle-Builds (`launcher-tauri/build/bundled`).


## Setup und Selbst-Update

```powershell
..\gradlew.bat :launcher:setup
```

baut `build/LumoraLauncher-<version>-setup.exe`, auf einem Mac das `.dmg`, unter Linux `.AppImage` und `.deb` (Node.js, Rust und einmal `npm ci` nötig). Die Versionsnummer kommt für
Launcher, Client und Release aus `lumora.version` in `gradle.properties`. Ohne Gradle: `npm run setup`, wenn
`launcher-tauri/build/bundled` schon gebaut ist. Tauri lädt beim ersten Mal NSIS herunter und prüft dessen Prüfsumme.

- **Installation** pro Benutzer nach `%LOCALAPPDATA%\Lumora Launcher`, ohne Adminrechte. Welten, Konten und Einstellungen
  liegen getrennt davon im Datenverzeichnis und bleiben auch bei einer Deinstallation erhalten.
- **`src-tauri/tauri.setup.conf.json`**: was nur das Setup braucht (mitgelieferte Lumora-JARs, Lizenzen, Bilder, Hooks).
  `src-tauri/nsis/hooks.nsh` wartet auf ein laufendes Spiel und entfernt den Autostart bei der Deinstallation. Die Bilder
  erzeugt `packaging/InstallerArt.java`.
- **`scripts/licenses.mjs`** sammelt die Lizenztexte aller enthaltenen Rust- und npm-Pakete.
- **Selbst-Update** (`src-tauri/src/updater.rs`): neuestes GitHub-Release mit `LumoraLauncher-<version>-setup.exe`,
  `SHA256SUMS.txt` und `SHA256SUMS.txt.sig`. Gestartet wird das Setup nur, wenn die Ed25519-Signatur zum eingebauten
  Schlüssel (`update-key.pub`) und der SHA-256 zur signierten Liste passen. Der Dateiname enthält die Version, deshalb lässt
  sich kein älteres signiertes Setup als neue Version ausgeben. Releases ohne dieses Setup werden nicht angeboten.
- **Eine Sperre pro Datenverzeichnis** (`src-tauri/src/instance_lock.rs`), dieselbe wie im früheren Java-Launcher: Beide laufen
  nie gleichzeitig, ein zweiter Start holt das vorhandene Fenster nach vorn.

Ein Update lässt sich mit einem Debug-Build gegen einen lokalen Server testen: `LUMORA_UPDATE_DEV=<adresse>|<öffentlicher
Schlüssel>` und `LUMORA_UPDATE_DEV_DIR=<installierter Ordner>`. Für Lumora-Builds gibt es ebenso
`LUMORA_RELEASES_DEV=<adresse>|<Production-Schlüssel>|<Snapshot-Schlüssel>`. Release-Builds kennen diese Variablen nicht.
