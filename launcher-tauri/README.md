# Lumora Launcher (Tauri)

Neubau des Lumora Launchers in Rust mit Tauri 2. Die Oberfläche ist eine Web-Oberfläche
(Svelte + TypeScript + Vite), die Logik läuft vollständig in Rust. Im Launcher gibt es kein Java mehr.
Java wird nur noch zum Starten von Minecraft heruntergeladen.

Der bisherige Swing-Launcher (`launcher-app`, `launcher-core`) bleibt das ausgelieferte Produkt, bis
dieser Neubau gleichwertig ist. Der Umstieg erfolgt über einen neuen Installer: Nutzer laden ihn einmal neu herunter.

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
3. **Spielstart** (fertig). Lumora- und Vanilla-Profile aller Versionen: Mojang-Metadaten, Downloads nur von offiziellen Hosts mit Prüfsumme, Java-Laufzeiten von Mojang oder eigenes Java, Natives, Startbefehl wie im Java-Launcher, Lumora Client, Loader und LumoraVoice aus `bundled/` (SHA-512), Sperre pro Spielordner, Ausgabe-Log ohne Tokens, Beenden. Ressourcenpakete eigener Instanzen folgen mit Etappe 4.
4. **Instanzen und Mods.** Instanzen, Fabric/Quilt/Forge/NeoForge, Modrinth/CurseForge, Modpacks (mrpack, CurseForge), Backups.
5. **Restliche Seiten.** News, Server, Bibliothek, Absturzanalyse, Skins, Social, Discord, Leistung, Einstellungen.
6. **Auslieferung.** NSIS-Installer, signierte Updates (eigener Schlüssel), Release.

## Entwickeln

Voraussetzungen: Rust (rustup, MSVC-Toolchain), Node.js LTS, Microsoft C++ Build Tools und WebView2 (bei Windows 11 dabei).

```powershell
cd launcher-tauri
npm install
npm run tauri dev
```

Zum Testen mit einem eigenen Datenverzeichnis wird `LUMORA_HOME` gesetzt. Der Ordner `bundled` (Lumora Client, Loader, LumoraVoice mit `bundled-mods.json`) liegt im fertigen Launcher neben der exe; beim Entwickeln zeigt `LUMORA_BUNDLED_DIR` auf die Ausgabe des Gradle-Builds (`launcher-app/build/bundled`).
