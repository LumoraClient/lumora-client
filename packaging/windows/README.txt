Lumora Client - Kurzanleitung (Windows 10/11, 64 Bit)
=====================================================

1. LumoraLauncher-<version>-setup.exe ausführen. Adminrechte sind nicht nötig.
   Windows SmartScreen: Das Setup ist NICHT code-signiert. Beim ersten Start
   ggf. "Weitere Informationen" -> "Trotzdem ausführen" wählen. Prüfe vorher
   die SHA-256-Prüfsumme mit SHA256SUMS.txt:
       certutil -hashfile LumoraLauncher-<version>-setup.exe SHA256
   LumoraClient.exe ist dasselbe Setup für Spieler, deren alter Launcher
   (bis 0.3.107) sich selbst aktualisiert.
2. Im Launcher mit dem Microsoft-Konto anmelden, dem Minecraft: Java Edition
   gehört. Das Passwort wird nur bei Microsoft eingegeben.
3. Version wählen (1.8.9 bis 26.3) und auf "Spielen" klicken. Beim ersten Mal
   lädt der Launcher Minecraft und die Java-Laufzeit von Mojang (je nach
   Version einige hundert MB). Jede Datei wird per Prüfsumme kontrolliert.

Umstieg vom alten Launcher
- Konten, Instanzen, Welten, Spielzeit und Einstellungen werden beim ersten
  Start übernommen. Die alten Programmdateien entfernt der neue Launcher selbst.

Voraussetzungen
- Eine gekaufte Minecraft: Java Edition und Internet beim ersten Start.

Freunde, Gruppen und Chat (Lumora Social)
- Im Launcher unter "Freunde", im Spiel mit der Taste U oder "Freunde" im
  Haupt- und ESC-Menü. Anmeldung über das Minecraft-Konto, kein Passwort.
- Wer einen eigenen Server betreiben will: LumoraSocialServer-<version>.zip
  entpacken, start-server.bat ausführen (braucht Java 21 oder neuer), siehe
  SOCIAL.md. Nachrichten liegen im Klartext auf dem Server.

Daten & Logs
- Einstellungen, Logs, Konten: %APPDATA%\LumoraClient
- Zugangstoken werden nie in Logs geschrieben und unter Windows mit DPAPI
  verschlüsselt gespeichert.
- Eine Deinstallation über die Windows-Einstellungen lässt die Daten liegen.

Lizenzen: siehe Ordner "licenses". Dieses Projekt ist nicht von Mojang,
Microsoft oder LabyMedia autorisiert.
