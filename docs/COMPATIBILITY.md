# Kompatibilitätsmatrix

Stand: **2026-11-03**. Alle Versionen, Dateinamen, Größen und Hashes stammen aus den Metadaten von Mojang
(`piston-meta.mojang.com`) und der offiziellen Modrinth-API (`api.modrinth.com/v2`, nur Ressourcenpakete). Nichts
davon ist geschätzt. Die vollständige Liste steht in `launcher-tauri/resources/profiles.json`.

## 1. Profile: eine Minecraft-Version pro Profil

Jedes Profil spielt im Standard-Ordner (`.minecraft`) oder in einer eigenen Instanz (`instances/<version>`, siehe
ARCHITECTURE.md › Spielordner und Instanzen) und startet über den **Lumora Loader**, ohne
Mod-Loader: Minecraft, der Lumora Client und die Lumora-Addons. Alle 18 Profile bringen die Lumora-Oberfläche mit
(Hauptmenü, Lumora-Hub, HUD-Editor, Widgets, Zoom, Schlaganimationen, Addon-API).

| Profil | Loader | Java | Namen im Spiel | Lumora-Client |
|---|---|---|---|---|
| `26.3` | lumora | 25 (`java-runtime-epsilon`) | unverschleiert | `lumora-client-mc26.3.jar` |
| `26.2` | lumora | 25 (`java-runtime-epsilon`) | unverschleiert | `lumora-client-mc26.2.jar` |
| `26.1.2` (Standard) | lumora | 25 (`java-runtime-epsilon`) | unverschleiert | `lumora-client-mc26.1.2.jar` |
| `26.1.1` | lumora | 25 (`java-runtime-epsilon`) | unverschleiert | `lumora-client-mc26.1.2.jar` |
| `26.1` | lumora | 25 (`java-runtime-epsilon`) | unverschleiert | `lumora-client-mc26.1.2.jar` |
| `1.21.11` | lumora | 21 (`java-runtime-delta`) | Mojang `client_mappings` | `lumora-client-mc1.21.11.jar` |
| `1.21.8` | lumora | 21 (`java-runtime-delta`) | Mojang `client_mappings` | `lumora-client-mc1.21.8.jar` |
| `1.21.4` | lumora | 21 (`java-runtime-delta`) | Mojang `client_mappings` | `lumora-client-mc1.21.4.jar` |
| `1.21` | lumora | 21 (`java-runtime-delta`) | Mojang `client_mappings` | `lumora-client-mc1.21.jar` |
| `1.20.6` | lumora | 21 (`java-runtime-delta`) | Mojang `client_mappings` | `lumora-client-mc1.20.6.jar` |
| `1.20.4` | lumora | **21** (statt 17) | Mojang `client_mappings` | `lumora-client-mc1.20.4.jar` |
| `1.20.1` | lumora | **21** (statt 17) | Mojang `client_mappings` | `lumora-client-mc1.20.1.jar` |
| `1.19.4` | lumora | **21** (statt 17) | Mojang `client_mappings` | `lumora-client-mc1.19.4.jar` |
| `1.18.2` | lumora | **21** (statt 17) | Mojang `client_mappings` | `lumora-client-mc1.18.2.jar` |
| `1.17.1` | lumora | **21** (statt 16) | Mojang `client_mappings` | `lumora-client-mc1.17.1.jar` |
| `1.16.5` | lumora | **21** (statt 8) | Mojang `client_mappings` | `lumora-client-mc1.16.5.jar` |
| `1.12.2` | lumora | **21** (statt 8) | Yarn (in der Lumora-JAR) | `lumora-client-mc1.12.2.jar` |
| `1.8.9` | lumora | **21** (statt 8) | Yarn (in der Lumora-JAR) | `lumora-client-mc1.8.9.jar` |

**Java 21 für ältere Versionen:** Die Lumora-API (und damit jeder Lumora-Client) ist für Java 21 gebaut. Versionen,
für die Mojang ein älteres Java vorsieht, startet das Profil deshalb mit der Mojang-Runtime `java-runtime-delta`
(Feld `javaComponent`). Der Katalog-Test erzwingt die Einstellung für alle betroffenen Profile.

**Keine Fremd-Mods:** Sodium, Lithium, FerriteCore, ViaFabricPlus/ViaFabric, Simple Voice Chat und Mod Menu sind
Fabric-Mods und gibt es seit dem Lumora Loader nicht mehr. Ressourcenpakete bleiben (je Version passend von
Modrinth, SHA-512 geprüft); Pakete, die eine Mod brauchten, sind entfernt.

## 2. Der Lumora-Client je Version

Der Code liegt pro Version unter `client/mc<version>`; jede ältere Version ist aus der nächstneueren portiert.
Was sich zwischen den Versionsfamilien unterscheidet:

| Versionen | Grundlage | Oberfläche | Menü-Effekte | Design der Vanilla-Menüs |
|---|---|---|---|---|
| 26.1–26.3, 1.21.8, 1.21.11 | Mojang-Namen | `GuiGraphics` (26.x: `GuiGraphicsExtractor`) | GLSL-Shader (Aurora, Glas, Glow); auf 26.3 vorerst aus | Ressourcenpaket „Lumora Theme“ |
| 1.21.4, 1.21, 1.20.x | Mojang-Namen | `GuiGraphics` | ohne Shader (flache Karten) | Ressourcenpaket; 1.20.1 per Skin-Mixin |
| 1.16.5–1.19.4 | Mojang-Namen | eigene `GuiGraphics`-Schicht über `PoseStack` | ohne Shader | Skin-Mixins auf Buttons/Slider |
| 1.8.9, 1.12.2 | Yarn-Namen | eigene Schicht für Screen, Widgets, Text, Grafik (`compat`) | ohne Shader | Skin-Mixins; Schalter `"vanillaSkin"` |

Weitere Unterschiede, die bei der Portierung wichtig waren:

- **Shader:** Die Menü-Shader sind RenderPipelines (ab 1.21.5). Davor laufen alle Menüs mit flachen Karten statt
  Glas; Layout und Funktionen sind gleich. Auf 26.3 findet Minecraft die Mod-Pipelines nicht, dort ebenso.
- **Überblendung zwischen Menüs:** ab 1.21.5 über GPU-Texturen, bis 1.21.4 über eine Framebuffer-Kopie
  (`glBlitFramebuffer`); auf 1.8.9/1.12.2 ohne FBO-Unterstützung entfällt sie.
- **Schlaganimation:** bis 1.21.1 steht der Schwung direkt in `renderArmWithItem` (Ordinals aus dem Bytecode
  geprüft), ab 1.21.2 in `swingArm`; 1.8.9/1.12.2 über `HeldItemRenderer`.
- **Zoom:** `getFov` liefert bis 1.21.1 `double`, danach `float`; die Mausempfindlichkeit ist bis 1.18.2 ein Feld.
- **Gson:** Minecraft 1.8.9/1.12.2 bringt Gson 2.2.4 mit. `lumora-core` wird gegen diese Version kompiliert,
  damit keine neuere Gson-API in den Kern gerät; die Tests laufen mit dem aktuellen Gson.
- **Lumora-Schrift (Inter):** ab 1.16.5 (TTF-Schriften); auf 1.8.9/1.12.2 nicht verfügbar.
- **Ressourcenpakete:** Die eingebauten Pakete (Lumora, Theme, Schrift) meldet der Client selbst an: ab 1.19 über
  die eingebaute Paketquelle, bis 1.18.2 über `Pack.create` (Theme-Pakete werden nach `.lumora/packs` entpackt),
  auf 1.8.9/1.12.2 direkt in der Paketliste. Auf manchen Versionen schaltet der Launcher das Theme beim ersten Start
  einmal ein (`themePackApplied`); späteres Ausschalten bleibt erhalten.

- **Welten mit Freunden:** in allen 16 Versionen. Schließen ohne die Welt zu verlassen kann Minecraft erst ab 26.2. Den Spielmodus der Gäste wählt man bis 26.2, in 26.3 gilt der Modus der Welt.

Vor jedem Spieltest prüft `.t/check-mixins.pl` alle Mixin-Ziele gegen das echte Minecraft-JAR der Version
(Methoden, Aufrufe, Ordinals, Parametertypen).

### Lumora-API 1.1 je Version

Stand 2026-10-27. Die Lumora-API 1.1 ([API_REFERENCE.md](API_REFERENCE.md)) ist in allen 16 Modulen umgesetzt; ein
Addon nutzt dieselben Schnittstellen auf allen 18 Profilen. Unterschiede gibt es nur darin, wie die Version sie
abbildet:

| Bereich | 26.1–26.3, 1.21.11 | 1.20.6 – 1.21.8 | 1.16.5 – 1.20.4 | 1.8.9, 1.12.2 |
|---|---|---|---|---|
| Plugin-Kanäle (`network`) | Payload-Typen (ein Rohbyte-`CustomPacketPayload` je Kanal) | Payload-Typen | Rohpuffer über einen eigenen Hook am Custom-Payload-Paket | String-Kanäle mit Rohpuffern (`REGISTER`); **Kanalnamen höchstens 20 Zeichen** |
| Namensschild-Symbol (`nametags`) | Zeichen der Addon-Schrift | Zeichen der Addon-Schrift | Zeichen der Addon-Schrift | keine eigenen Schriften: Text `fallback` in der nächstliegenden Chatfarbe |
| Zeile unter dem Namen (`Icon.subtitle`) | ✅ | – | – | – |
| Zeilen über und unter dem Namen (`NameTags.Lines`, API 1.7) | ✅ | ✅ | ✅ | ✅ ohne Kasten; nur Zeichen, die die Schrift der Version kennt |
| Kurzer Text in Tab-Liste und Freundesliste (`NameTags.Decorator.note`, API 1.15) | ✅ | ✅ | ✅ | ✅ nur Zeichen, die die Schrift der Version kennt |
| Tooltip-Zeilen (`ItemTooltipEvent`, API 1.7) | ✅ | ✅ | ✅ | ✅ |
| Menüs (`screens`) | generischer `AddonViewScreen` | `AddonViewScreen` | `AddonViewScreen` | `AddonViewScreen`; Tastencodes aus `Keys` auch mit LWJGL 2 |

- **Plugin-Kanäle:** Payload-Typen gibt es ab 1.20.5; unter den Profilen sind das 1.20.6 und neuer. Auf 1.8.9 und
  1.12.2 lässt sich ein Kanal mit längerem Namen nicht anlegen: `register` wirft dann nicht, `serverSupports()` bleibt
  `false`, das Log meldet „Plugin channel … is not available in this Minecraft version“. Beispiel: Simple Voice Chat
  braucht `voicechat:request_secret` (24 Zeichen), deshalb nutzt LumoraVoice auf diesen Versionen nur Laby Voice.
- **Zeile unter dem Namen:** Nur auf 26.x (Module `mc26.1.2`, `mc26.2`, `mc26.3`, also auch die Profile 26.1 und
  26.1.1) und 1.21.11 gezeichnet. Auf den übrigen Versionen erscheint nur das Symbol, ohne Fehler.
- **Menüs:** Minecraft meldet `removed()` auch, wenn ein Dialog über dem Menü geöffnet wird. Der `AddonViewScreen`
  gibt `removed()` erst weiter, wenn die `AddonView` wirklich verschwindet (geschlossen oder vom Spiel ersetzt), damit
  der Menü-Stapel im Kern stimmt.

## 3. Teststatus

Siehe [RELEASE.md](RELEASE.md#teststatus-dieses-standes).

## 4. Bekannte Einschränkungen

- Menü-Shader (Aurora, Glas, Glow) nur ab 1.21.5 und nicht auf 26.3.
- Shader-Packs (Iris) und andere Mods laufen nicht: Lumora startet ohne Mod-Loader.
- Server anderer Protokollversionen gehen nicht mehr über ViaFabricPlus/ViaFabric; jede Version verbindet nur mit
  Servern, die ihr Protokoll sprechen (viele Server übersetzen selbst, z. B. mit ViaVersion).
- Lumora-API 1.1: Plugin-Kanäle auf 1.8.9/1.12.2 nur mit Namen bis 20 Zeichen; Namensschild-Symbole dort nur als Text;
  die Zeile unter dem Namensschild nur auf 26.x und 1.21.11.
- Welten mit Freunden gehen nur zwischen gleichen Minecraft-Versionen.
- Welten werden pro Version getrennt gespeichert. Eine Welt aus einer neueren Version in einer älteren zu
  öffnen (Downgrade) unterstützt Minecraft nicht.
