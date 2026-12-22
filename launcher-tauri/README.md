# Lumora Launcher (Tauri)

Neubau des Lumora Launchers in Rust mit Tauri 2. Die Oberfläche ist eine Web-Oberfläche
(Svelte + TypeScript + Vite), die Logik läuft vollständig in Rust. Im Launcher gibt es kein Java mehr.
Java wird nur noch zum Starten von Minecraft heruntergeladen.

Der bisherige Swing-Launcher (`launcher-app`, `launcher-core`) bleibt das ausgelieferte Produkt, bis
das erste Release mit dem neuen Setup erscheint. Der Umstieg erfolgt über dieses Setup: Nutzer laden es einmal herunter,
danach aktualisiert sich der Launcher selbst.

## Kompatibilität mit dem Java-Launcher

Beide Launcher teilen sich das Datenverzeichnis. Konten, Instanzen und Einstellungen bleiben beim Umstieg erhalten.

| Daten | Ort | Format |
|---|---|---|
| Datenverzeichnis | `%APPDATA%\LumoraClient`, Override `LUMORA_HOME` | wie `LauncherPaths` |
| Konten | `auth/accounts.json` und `auth/accounts/<uuid>.bin` | Index-JSON plus DPAPI-Hülle `LMD1`, Entropy `dev.lumora.launcher.session` |
| Eigene Geheimnisse | z. B. CurseForge-Schlüssel | DPAPI-Hülle `LMS1`, Entropy `dev.lumora.launcher.<zweck>` |
| Sprachtexte | `../launcher-core/src/main/resources/lumora/lang/*.json` | dieselben Schlüssel, Platzhalter `{0}` |

Die Microsoft-Anmeldung nutzt dieselbe öffentliche Client-ID wie `AppIds`: PKCE, kein Client-Secret.
Tokens werden nie geloggt.

## Etappen

1. **Gerüst** (fertig). Tauri 2 mit Svelte, Lumora-Design und Sprachdateien, Datenverzeichnis, DPAPI-Speicher und Kontenliste (lesend).
2. **Anmeldung** (fertig). Microsoft → Xbox → Minecraft im Browser (PKCE, Loopback nur mit passendem `state`) oder mit Code, mehrere Konten, Abmelden, Erneuerung abgelaufener Sitzungen beim Start.
3. **Spielstart** (fertig). Lumora- und Vanilla-Profile aller Versionen: Mojang-Metadaten, Downloads nur von offiziellen Hosts mit Prüfsumme, Java-Laufzeiten von Mojang oder eigenes Java, Natives, Startbefehl wie im Java-Launcher, Lumora Client, Loader und LumoraVoice aus `bundled/` (SHA-512), Sperre pro Spielordner, Ausgabe-Log ohne Tokens, Beenden. Ressourcenpakete aus `profiles.json` in eigenen Spielordnern, mit Update-Prüfung über Modrinth.
4. **Instanzen und Mods** (fertig). Instanzen, Fabric/Quilt/Forge/NeoForge, Modrinth/CurseForge, Modpacks (mrpack, CurseForge), Backups.
5. **Restliche Seiten** (fertig). News, Server, Bibliothek, Absturzanalyse, Skins, Social, Discord, Leistung, Einstellungen.
6. **Auslieferung** (fertig bis auf das erste Release). NSIS-Setup, Selbst-Update mit dem vorhandenen Release-Schlüssel, eine Sperre pro Datenverzeichnis gemeinsam mit dem Java-Launcher.

## Entwickeln

Voraussetzungen: Rust (rustup, MSVC-Toolchain), Node.js LTS, Microsoft C++ Build Tools und WebView2 (bei Windows 11 dabei).

```powershell
cd launcher-tauri
npm install
npm run tauri dev
```

Zum Testen mit einem eigenen Datenverzeichnis wird `LUMORA_HOME` gesetzt. Der Ordner `bundled` (Lumora Client, Loader, LumoraVoice mit `bundled-mods.json`) liegt im fertigen Launcher neben der exe; beim Entwickeln zeigt `LUMORA_BUNDLED_DIR` auf die Ausgabe des Gradle-Builds (`launcher-app/build/bundled`).


## Setup und Selbst-Update

```powershell
..\gradlew.bat :launcher-app:tauriSetup
```

baut `build/LumoraLauncher-<version>-setup.exe` (Node.js, Rust und einmal `npm ci` nötig). Die Versionsnummer kommt für
Launcher, Client und Release aus `lumora.version` in `gradle.properties`. Ohne Gradle: `npm run setup`, wenn
`launcher-app/build/bundled` schon gebaut ist. Tauri lädt beim ersten Mal NSIS herunter und prüft dessen Prüfsumme.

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
- **Eine Sperre pro Datenverzeichnis** (`src-tauri/src/instance_lock.rs`), dieselbe wie im Java-Launcher: Beide laufen nie
  gleichzeitig, ein zweiter Start holt das vorhandene Fenster nach vorn.

Ein Update lässt sich mit einem Debug-Build gegen einen lokalen Server testen: `LUMORA_UPDATE_DEV=<adresse>|<öffentlicher
Schlüssel>` und `LUMORA_UPDATE_DEV_DIR=<installierter Ordner>`. Release-Builds kennen diese Variablen nicht.
