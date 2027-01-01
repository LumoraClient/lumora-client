# Lumora Client

Eigenständige Minecraft-Client-Distribution für **Minecraft: Java Edition 1.8.9 bis 26.3** (18 Versionen) mit
eigenem Windows-Launcher, eigenem **Lumora Loader** (Minecraft ohne Mod-Loader, nur Vanilla
plus Lumora-Addons), der Lumora-Oberfläche (Hauptmenü, Hub, HUD-Editor, Widgets,
Zoom, Schlaganimation) und **Lumora Social** (Freunde, Gruppen mit Rollen, Chat) in jeder Version.
Java und Minecraft muss niemand selbst installieren: Launcher öffnen, anmelden, „Spielen“.

![Logo](docs/images/logo.png)

![Launcher](docs/images/launcher-home.png)

## Was steckt drin

| Bereich | Umsetzung |
|---|---|
| Launcher | Native Windows-Anwendung (Rust, Tauri 2) mit eigenem Setup, ohne Java. Übernimmt beim ersten Start alle Daten des früheren Java-Launchers. **Selbst-Update** über GitHub Releases (nur mit gültiger Ed25519-Signatur und SHA-256). **Startseite** mit großem Logo, Funktionsleiste und „Spiel starten“; der Pfeil daneben öffnet die **Versionsauswahl** (Startart und eine Kachel je Hauptversion mit eigener Pixel-Art oder deinem neuesten Screenshot, Unterversionen als Chips, Spielzeit, Dateien prüfen), Seitenleiste mit Zählern für Freunde und News, **Blaues Design** mit fließenden Effekten (Polarlicht im Startbanner, fließender Start-Knopf mit Lichtstreifen, gleitende Auswahl in der Seitenleiste, leuchtende Karten unter der Maus, weiche Seitenübergänge; „Weniger Bewegung“ schaltet alles ab), Akzentfarbe wählbar. **Startarten** Lumora Client und Vanilla (eigener Spielordner). Wählbare Mod-Loader sind vorerst entfernt. Updates, Diagnose, Logs |
| Performance | Grafik-Profile (Maximale FPS, Ausgewogen, Beste Grafik) für die `options.txt` der Version mit Sicherung und Wiederherstellen, Performance-Mods der Version, optimierter Garbage Collector, empfohlener Arbeitsspeicher, letzter Benchmark |
| Neuigkeiten | News und Changelog, Filter Alle/Lumora/Minecraft: Lumora-News (mitgeliefert) und Minecraft: Java Edition News und Patch Notes aus Mojangs Launcher-Inhalten (`launchercontent.mojang.com`, wie im offiziellen Launcher), offline aus dem Cache |
| Server | Beliebte Server und eigene Server, sortiert nach Spielern online: Spielerzahl, Server-Icon und Version **live vom Server** (Server List Ping), Verlauf (24 Std.) und Wochentrend aus eigenen Messungen, eigene Sterne-Bewertung, Suche, Filter nach Modus und Sprache, Beitreten per Quick Play |
| Einstellungen | Kategorien (Allgemein, Erscheinungsbild, Spiel, Speicher, Freunde & Chat, Integrationen, Fehlersuche), Suche, erweiterter Modus, sofortiges Speichern; u. a. Datenordner, **Standard-Spielordner** (.minecraft), Update-Kanal (Stabil/Vorab), Ingame-Erlebnis anpassen, **Quick Play** (erste fünf Server unter „Spiel starten“), **Grafik-Backend** (Vulkan/OpenGL ab 26.2), Patch merken, Grenze des Download-Caches, Spiel-Logs aufbewahren, Thread-Dump bei Hänger, Lumora-Client-Einstellungen zurücksetzen, Instanzen wiederherstellen, **Mit Windows starten**, **Im Tray bleiben**, gleichzeitige Downloads, Startseite, Akzentfarbe, **Lumora-Pixel-Design** (Standard: Pixelschrift und Pixelkanten wie im Spiel, abschaltbar), Reduziere Bewegungen, Hardwarebeschleunigung, Mehrere Instanzen, Aktion nach dem Start, Arbeitsspeicher, Fensterauflösung, Vollbild erzwingen, JVM-Argumente, Umgebungsvariablen, eigene JRE, **Speicherübersicht** (Belegung je Kategorie, Leeren, „Ungenutzte Daten löschen“), Lumora-Social-Server, Ungelesen-Zähler, Benachrichtigungen, **Discord Rich Presence** (immer an, Lumoras eigene Anwendung; „Server in Discord zeigen“ abschaltbar), Heap-Dump, Debug-Modus |
| Bibliothek | Je Version: Welten (Name, Icon, Spielmodus, zuletzt gespielt) mit „Spielen“ (startet direkt in die Welt) und „Backup“ (ZIP), Server aus der Mehrspielerliste mit Live-Status (Spieler, Ping, Version, Server-Icon) und „Beitreten“ (Minecraft Quick Play), Screenshot-Galerie, Ressourcenpakete |
| Abstürze | Crash-Reports aller Versionen mit Beschreibung, Ausnahme, **wahrscheinlicher Ursache** (Stacktrace, Mixin-Konfigurationen, Addons), Lösungshinweisen und Aktionen: Reparieren, neu starten, anonymisiert kopieren, Diagnosepaket (ZIP). Nach einem Absturz öffnet sich automatisch eine Zusammenfassung |
| Installation | Offizielle Quellen: Mojang (Spiel, Assets, Java, Namensliste `client_mappings`), Modrinth (Ressourcenpakete). Gestartet wird über den eigenen Lumora Loader, kein Fabric. **Jede Datei per SHA-1/SHA-512 geprüft**, Retry, Reparaturmodus |
| Anmeldung | Offizieller Microsoft-Device-Code-Flow → Xbox Live → XSTS → Minecraft Services, Lizenzprüfung. Sitzung DPAPI-verschlüsselt, Tokens nie in Logs |
| Versionen | Ein Profil pro Minecraft-Version: **26.3, 26.2, 26.1.2** (Standard), **26.1.1, 26.1, 1.21.11, 1.21.8, 1.21.4, 1.21, 1.20.6, 1.20.4, 1.20.1, 1.19.4, 1.18.2, 1.17.1, 1.16.5, 1.12.2, 1.8.9** – jeweils mit eigenem Spielordner und eigener Lumora-Client-Portierung, siehe [COMPATIBILITY.md](docs/COMPATIBILITY.md) |
| Vor dem Start | Prüfung aller Mods auf `depends`/`breaks`, auch in Jar-in-Jar, mit verständlicher Fehlermeldung statt Absturz |
| Im Spiel | Alles im **blauen Design des Launchers** (Akzentfarbe wählbar, Lila weiter dabei) (Hub, Hauptmenü mit Schloss-Hintergrund, Lumora Theme für die Minecraft-Menüs, HUD-Editor, Ladebildschirm). **Lumora-Module** (je eigene Karte im Hub): Fadenkreuz-Editor, Toggle Sprint/Sneak, Fullbright, Chat mit Zeitstempeln, zusammengefassten Nachrichten, gespeichertem Verlauf, Link-Vorschau und Emojis, Tab-Liste mit Ping in ms, Scoreboard verschieben/skalieren/ausblenden, Info-Widgets (Effekte, Pfeile & Items, Kompass, Speicher, Tag, Ressourcenpakete, Combo), Block-Overlay nach FDPClient und BThack (Box, nur Füllung oder nur Umrandung mit eigenen Farben, Regenbogen, Dicke, nur die angesehene Seite, Gleiten zwischen Blöcken mit Linear/Quad/Expo, Einblenden, Blockinfo), Button-Designs (Blackout, Hyperium, Liquid, Lunar, PvPClient, Rounded), **eigene Server- und Weltliste** (Kontokarte mit Kontowechsel im Spiel, Suche, „Nur online“, Versionsfilter, Serverkarten mit Favicon, MOTD, Spielern, Version und Ping, Hinzufügen/Bearbeiten/Sortieren/Direkt verbinden, Weltkarten mit Modus und Version; „Klassisch“ öffnet das Vanilla-Menü). **Verbindungssystem** nach dem Vorbild von LiquidBounce (eigene Umsetzung): Verbindungsbildschirm mit allen Phasen und ihrer Dauer (Verbinden, Login, Kontoprüfung bei Mojang, Verschlüsselung, Konfiguration, Welt laden), Live-Ping mit Spielern, Version und MOTD, Weg „Du ⟷ aufgelöste Adresse ⟷ Server“; Trennungsbildschirm mit erkanntem Grund (Zeitüberschreitung, nicht erreichbar, gesperrt, Whitelist, voll, falsche Version, Kontoproblem …) und Tipp, „Erneut verbinden“, **automatisches Neuverbinden** mit wachsenden Pausen (nie bei Sperren, Whitelist, Versions- oder Kontofehlern), Abbruch hängender Phasen, Stream-Modus ohne Adressen. Login, Verschlüsselung und Sitzung macht weiterhin Minecraft selbst. **Mod-Hub** (Rechte Umschalttaste, Hauptmenü, ESC-Menü): Seitenleiste mit Modul-Kategorien und „Allgemein“ (Themes, HUD-Editor, Profile, System), Modul-Karten mit eigenen Pixel-Icons (Klick auf die Karte öffnet die Einstellungen, die Leiste unten schaltet an und aus), Suche (Strg + F). **Themes:** Lumora mit wählbarer Akzentfarbe oder Vanilla (Minecrafts eigene Menüs, Knöpfe und Schrift). **Zoom** (Taste C, 2–10×, Mausrad bis 50×, Halten/Umschalten, weich, langsamere Maus, filmische Kamera, dunkler Rand). **HUD** mit FPS, CPS, Koordinaten + Blickrichtung, Tastenanzeige, Ping, Uhrzeit, Tempo, Rüstung, Server und **HUD-Editor** für alle Widgets, auch aus Addons (Auswahl, Ziehen mit Einrasten und Raster, Eckgriffe, Ebenen, Ein-/Ausblenden, Optionen je Widget, Rückgängig, Profile Standard/PvP/Survival/Minimal/eigene). Einstellbare **Menü-Übergänge** (Überblenden/Gleiten, Dauer, auch Spiel ↔ Menü), **Lumora-Ladebildschirm**, optionale **Lumora-Schrift** (Inter), Schlaganimation (Vanilla/Smooth/Spin/Slap, aus LiquidBounce), F9-Benchmark, Diagnose |
| Freunde & Chat | **Lumora Social** im Launcher (Seite „Freunde“) und im Spiel (Taste U, „☻ Freunde“ im Haupt- und ESC-Menü): Freunde mit Live-Status (Launcher, Hauptmenü, Einzelspieler, „Auf mc.server.de“), Anfragen, Gruppen mit Banner, Beschreibung und eigenen Rollen (Symbol, Farbe, Verwalten-Recht), Direkt- und Gruppenchat mit Ungelesen-Zählern und ✓✓-Lesebestätigung, Benachrichtigungen im Spiel, „Server beitreten“. Anmeldung über den offiziellen Mojang-Sitzungsdienst (kein Passwort, kein Token an den Server). Eigener, selbst gehosteter Server (`lumora-social-server.jar`), siehe [SOCIAL.md](docs/SOCIAL.md) |
| Addon-API | **Lumora-API 1.2** für eigene Erweiterungen (neu: Verbindungs-Events): Addons mit **eigenem Addon-Loader**: eine JAR mit `lumora-addon.json` in den Ordner `addons` der Instanz legen. Kein Mod-Loader nötig, jede JAR hat einen eigenen Class-Loader, Fehler stehen mit Grund in der Addon-Liste, im Hub gibt es den Knopf „Addon-Ordner“. Dazu Abhängigkeiten, Berechtigungen, Lebenszyklus mit automatischem Aufräumen), HUD-Widgets, Event-Bus, typisierte Einstellungen mit erzeugten Menüs, Laufzeit-Tastenbelegungen, Benachrichtigungen, Aufgaben, Spielinfos. Beispiel-Addon „Session Timer“ (eine JAR für alle Versionen), LabyVoice als erstes echtes Addon. Siehe [API_REFERENCE.md](docs/API_REFERENCE.md) |
| Ressourcenpakete | Better Leaves, Dramatic Skys, Enhanced Audio, Even Better Enchants, Fresh Animations, Fresh Food, Icons, Enhanced Boss Bars – je Version passend von Modrinth, SHA-512 geprüft, im Spiel aktiviert. Pakete, die eine Mod bräuchten, sind entfernt |
| Entdecken | Ressourcenpakete der gewählten Version auf Modrinth suchen und installieren (SHA-512), Filter für Kategorien |
| Konto | **Skin hochladen** (Vorschau, Steve/Alex), Standard-Skin, **Umhang wählen**, Skin-Bibliothek. Account-Manager (mehrere Microsoft-Konten, wechseln, entfernen; jedes einzeln DPAPI-verschlüsselt) und **3D-Skin-Vorschau** (drehbar, zweite Skin-Ebene, Skins anderer Spieler per Name) |
| Leistung | Verlauf der F9-Benchmarks je Version als Diagramm (Ø-FPS, 1 %-Lows) in der Bibliothek |
| Qualität | 341 automatisierte Tests (davon 43 für die Lumora-API und 9 für Lumora Social mit echtem Server), Integrationstest mit den echten Mod-JARs aller Versionen, Smoke-Test aller 18 Versionen auf echter GPU inklusive Demo-Welt (Nachweise in `docs/test-evidence/`) |

## Schnellstart (Nutzer)

1. Die Datei für dein System aus den [Releases](https://github.com/LumoraClient/lumora-client/releases) laden und installieren:

   | System | Datei | So geht es |
   |---|---|---|
   | Windows 10/11 (64 Bit) | `LumoraLauncher-<version>-setup.exe` | ausführen (pro Benutzer, ohne Adminrechte, Deinstallation über die Windows-Einstellungen) |
   | macOS ab 13.1 (**Beta**) | `LumoraLauncher-<version>.dmg` | siehe [macOS](#macos-beta) |
   | Linux (x64, **Beta**) | `LumoraLauncher-<version>.deb` oder `.AppImage` | siehe [Linux](#linux-beta) |
2. Im Launcher auf **Spielen** klicken.
3. Beim ersten Mal: Downloads abwarten, Code auf microsoft.com/link eingeben.

Voraussetzung: gekaufte Minecraft: Java Edition. Für die Anmeldung muss der Verteiler eine
**von Mojang freigeschaltete Azure-Client-ID** hinterlegen ([BUILD.md](docs/BUILD.md#microsoft-anmeldung-einrichten-einmalig-für-verteiler)).

### macOS (Beta)

Eine App für Apple Silicon und Intel. Sie hat kein Zertifikat von Apple, deshalb musst du sie einmal selbst freigeben:

1. Disk-Image öffnen und „Lumora Launcher“ in den Ordner **Programme** ziehen. Nicht direkt aus dem Image starten.
2. Den Launcher einmal öffnen. macOS meldet, dass es den Entwickler nicht prüfen kann. Den Hinweis schließen.
3. **Systemeinstellungen → Datenschutz & Sicherheit** öffnen, beim Lumora Launcher **Dennoch öffnen** wählen und bestätigen.
   Der Knopf erscheint nur etwa eine Stunde lang nach Schritt 2.

Nach jeder neuen Version kann macOS das und die Erlaubnis für Mikrofon und Schlüsselbund erneut verlangen. Versionen vor 1.19
brauchen auf Apple Silicon Rosetta 2.

### Linux (Beta)

**Ubuntu ab 22.04, Debian ab 12, Linux Mint ab 21:** das Paket installieren, danach steht der Launcher im Startmenü.

```bash
sudo apt install ./LumoraLauncher-<version>.deb     # entfernen: sudo apt remove lumora-launcher
```

**Andere Distributionen:** das AppImage läuft ohne Installation.

```bash
chmod +x LumoraLauncher-<version>.AppImage
./LumoraLauncher-<version>.AppImage
```

**Schlüsselbund:** Der Launcher verschlüsselt die Anmeldung und die Schlüssel der verschlüsselten Chats. Den Schlüssel dafür
legt er in den Schlüsselbund des Desktops (GNOME Keyring, KWallet oder ein anderer mit „Secret Service“). GNOME und KDE bringen
ihn mit. Ohne Schlüsselbund läuft der Launcher auch, aber **ohne verschlüsselten Chat**, und die Anmeldung ist nur durch
Dateirechte geschützt. Getestet ist bisher GNOME Keyring.

Das geht unter Linux noch nicht: **Benachrichtigungen** auf dem Desktop, Start mit dem System und PCs mit ARM-Prozessor.

Unter macOS und Linux aktualisiert sich der Launcher nicht selbst. Er meldet eine neue Version und öffnet die Release-Seite. Die
Lumora-Builds für das Spiel lädt er wie unter Windows von allein. Beide Fassungen wurden bisher nur automatisch getestet,
noch nicht auf echten Geräten gespielt.

## Schnellstart (Entwickler)

```bat
gradlew.bat build
gradlew.bat :launcher:stageBundled
gradlew.bat :launcher:releaseDist
```

## Projektstruktur

```
lumora-client/
├── launcher-tauri/       Launcher: Rust-Logik (src-tauri), Oberfläche (src), Texte, News und Profile (resources), Setup
├── lumora-api/           öffentliche Client-API für Addons und Widgets (Java 21, ohne Minecraft-Klassen)
├── lumora-core/          Implementierung: Addon-Manager, Event-Bus, Widget-Registry, HUD-Layouts, Editor-Logik, Social-Ansicht im Spiel
├── lumora-social/        Lumora Social: Protokoll, Datenmodell, Client (Launcher und Mod), Mojang-Sitzungsnachweis
├── lumora-social-server/ selbst hostbarer Server für Freunde, Gruppen und Chat (eine JAR)
├── lumora-loader/        Lumora Loader: startet Minecraft ohne Mod-Loader (Klassenlader, Mixin, Umbenennen der Spiel-JAR)
├── client/mc<version>/   Lumora-Client je Version (26.3 … 1.8.9, eigene Plattform-Hooks per Mixin) inkl. Minecraft-Adapter der API
├── examples/             Beispiel-Addon session-timer-addon
├── packaging/            Icons + Generatoren, Server-Vorlagen, Windows-README, Lizenztexte
├── docs/                 Dokumentation, Screenshots, Testnachweise
├── .github/workflows/    CI (Linux + Windows, Release-Artefakte; Pakete für macOS und Linux getrennt)
└── gradle/               Wrapper (SHA-256-gepinnt) + Versionskatalog
```

## Dokumentation

- [BUILD.md](docs/BUILD.md): bauen, testen, Azure-App einrichten
- [ARCHITECTURE.md](docs/ARCHITECTURE.md): Aufbau, Datenfluss, Sicherheit
- [BUILD_UPDATES.md](docs/BUILD_UPDATES.md): Plan und Stand des Build-Update-Systems (Production, Snapshot)
- [COMPATIBILITY.md](docs/COMPATIBILITY.md): Versionsmatrix aller Profile (Java, Namensliste, Client je Version)
- [THIRD_PARTY_NOTICES.md](docs/THIRD_PARTY_NOTICES.md): Lizenzen und Distributionsform
- [TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md): typische Fehler
- [RELEASE.md](docs/RELEASE.md): Release-Prozess, Checkliste, **Teststatus**
- [CONTRIBUTING.md](docs/CONTRIBUTING.md): Richtlinien
- [API_REFERENCE.md](docs/API_REFERENCE.md): Lumora-API (Klassen, Events, Dateien)
- [CREATE_ADDON.md](docs/CREATE_ADDON.md) und [CREATE_WIDGET.md](docs/CREATE_WIDGET.md): erstes Addon und Widget Schritt für Schritt
- [HUD_EDITOR.md](docs/HUD_EDITOR.md): Bedienung, Profile, Speicherung
- [ADDON_STORE.md](docs/ADDON_STORE.md): Addons für alle veröffentlichen, aktualisieren, zurückziehen
- [SOCIAL.md](docs/SOCIAL.md): Freunde, Gruppen, Chat; Server betreiben, Sicherheit, Protokoll
- [LABYVOICE_MIGRATION.md](docs/LABYVOICE_MIGRATION.md): LabyVoice auf der Lumora-API
- [LABYCONNECT.md](docs/LABYCONNECT.md): Analyse der LabyMod-4-API. Ergebnis: keine zulässige Schnittstelle für externe Clients

## Grenzen (Kurzfassung)

- Menü-Shader (Aurora, Glas, Glow) nur ab 1.21.5 und nicht auf 26.3; ältere Versionen zeichnen die Menüs flach. Lumora-Schrift (Inter) ab 1.16.5. 1.8.9–1.20.4 starten mit Java 21 (die Lumora-API braucht Java 21).
- Kein Vulkan-Renderer mehr (VulkanMod-Profil entfernt). Keine Shader-Packs (Iris nicht integriert).
- Keine LabyConnect-Integration, weil es keine offizielle Schnittstelle für externe Clients gibt. Freunde und Chat laufen
  stattdessen über Lumora Social; das braucht einen eigenen Server (keiner voreingestellt). Nachrichten liegen dort im
  Klartext, wer den Server betreibt, kann sie lesen.
- Lumora-Keybinds von Addons stehen in den Lumora-Einstellungen (Hub → Klick auf die Karte des Addons), nicht unter Optionen → Steuerung. Addons sind keine Sandbox.
- EXE nicht code-signiert.
- macOS und Linux sind Beta: automatisch getestet, aber noch nicht auf echten Geräten gespielt ([BUILD.md](docs/BUILD.md#macos-beta)).
- Keine belegten FPS-Vergleiche. Das Messwerkzeug ist eingebaut, eine In-World-Messreihe steht aus.

## Lizenz

GPL-3.0-or-later. Fremdkomponenten siehe [THIRD_PARTY_NOTICES.md](docs/THIRD_PARTY_NOTICES.md).
Inoffizielles Projekt, nicht verbunden mit Mojang, Microsoft, CaffeineMC, xCollateral, ViaVersion oder LabyMedia.
