# Cosmetics & Emotes

Eingebautes Modul `lumora-cosmetics`: Cosmetics am Spielermodell (Flügel, Umhänge, Hüte, Accessoires, Effekte,
Begleiter) und Emotes (Animationen des ganzen Körpers, ohne Item in der Hand), mit Menü, Emote-Menü, Emote-Rad,
Tasten und einer Live-Vorschau. Alle 16 Versionen von 1.8.9 bis 26.3.

**Andere Spieler (seit 0.3.96):** Andere Lumora-Spieler sehen deine Cosmetics und Emotes, wenn ihr mit demselben
Lumora-Social-Server verbunden seid (Adresse im Launcher unter „Freunde“, siehe [SOCIAL.md](SOCIAL.md)). Einstellung
„Sichtbar für“: Alle (Standard), Freunde, Niemand. „Cosmetics anderer Spieler zeigen“ schaltet die Anzeige der anderen
ab. Spieler ohne Lumora oder auf einem anderen Social-Server haben keine Daten und werden genau so gezeichnet wie von
Minecraft. Die Vorschau im Menü ist immer nur lokal.

## Bedienung

| Was | Wo |
|---|---|
| Cosmetics-Menü | Taste **J** oder Reiter „Cosmetics“ im Lumora Hub |
| Emote-Rad | Taste **R** (nur in einer Welt) **halten**, auf ein Emote zeigen und loslassen. Kurz tippen lässt das Rad offen: dann Segment anklicken oder Ziffern 1–6. Mausrad, Pfeiltasten oder die Knöpfe blättern die Seiten. Die Mitte beendet ein laufendes Emote, Rechtsklick oder Esc schließt |
| Emote-Menü | Reiter „Emotes“ im Lumora Hub |
| Synced-Emote mitmachen | Taste **B** (frei wählbar links unten im Emote-Menü), wenn jemand in der Nähe wartet |
| Emote beenden | Mitte des Rads, „Emote beenden“ im Emote-Menü, Laufen bei Stationary- und Synced-Emotes |

Cosmetics und Emotes sind zwei getrennte Menüs.

Im Cosmetics-Menü: Kategorien, Seasons, Suche, Filter nach Seltenheit, Favoriten (Stern oder Rechtsklick), „Angelegt“. Jede
Karte zeigt ein 3D-Bild des Cosmetics mit deiner Variante und Farbe, links unten den Namen und rechts unten einen Schalter: Er
legt das Cosmetic sofort an oder ab. Ein Klick auf die Karte öffnet das Cosmetic in einem eigenen Fenster: oben die große
Vorschau, darunter die Einstellungen (in niedrigen Fenstern daneben). „Meine Cosmetics“ zeigt es zusammen mit allem, was du
trägst, oder allein. Zurück geht es mit dem Pfeil, Escape oder einem Klick daneben. Die Vorschau dreht sich beim Ziehen um 360°
und zoomt mit dem Mausrad. Sie zeigt den eigenen Spieler und gibt es daher nur in einer Welt.

Das Emote-Menü hat die gleichen Karten: eine Figur in der Pose des Emotes (bei Synced-Emotes beide Spieler), links unten der Name und
rechts unten ein Knopf, der das Emote abspielt und beendet. Ein Klick auf die Karte spielt es in der Vorschau in einer Schleife.
Darunter liegen die Plätze des Emote-Rads: immer 6 pro Seite und so viele Seiten, wie deine Emotes brauchen. Jedes
eigene Emote steht genau einmal im Rad, neue kommen von selbst dazu. Zum Umsortieren erst ein Emote wählen, dann einen
Platz anklicken: die beiden Emotes tauschen. „Bearbeiten“ öffnet das Rad mit allen Seiten: ein Platz
öffnet ein Fenster mit kleinem Rad und einer durchsuchbaren Liste aller Emotes zum Tauschen.

**Kategorien:** Sie folgen aus dem Platz am Spieler. Unter „Alle“ und in den Seasons steht jede mit eigener Überschrift.

| Kategorie | Inhalt |
|---|---|
| Headwear | alles am Kopf: Hüte, Brillen, Masken, Ohren, Heiligenscheine |
| Bodywear | vom Hals bis zu den Füßen, auch Umhänge und Rucksäcke |
| Wings | Flügel |
| Auras | um den Spieler, auf dem Boden und Spuren |
| Pets | laufende und fliegende Haustiere, Schultertiere |
| NameTags | Effekte und Styles für den Namen, eigene Symbole und Titel |
| Other | eigene Cosmetics, die sonst nirgends passen; nur zu sehen, wenn es welche gibt |

**Seasons:** Darunter stehen Silvester, Valentinstag, Ostern, Sommer, Halloween und Weihnachten und danach die Themen Minecraft und
Agenten, im Emote-Menü die, für die es Emotes gibt. Was zu einer Season gehört, steht dort und zusätzlich in seiner normalen Kategorie. Im Code: `Season`, in der
`index.json` das Feld `"season"`.

**Einstellungen je Cosmetic:** Jedes Cosmetic hat eigene Einstellungen, ein Klick auf seine Karte öffnet sie.
Das Menü zeigt nur, was beim gewählten Cosmetic etwas bewirkt:

| Einstellung | Bereich |
|---|---|
| Variante | Ausklappliste, das Mausrad blättert weiter |
| Höhe, zur Seite, nach vorn | ±8 Pixel in halben Pixeln |
| Größe | 50–150 % |
| Drehung, Neigung nach vorn und zur Seite | ±180°, ±45° |
| Farbe | frei: Farbfeld, Farbton, Hex-Wert, Vorgaben, „Original“. Ersetzt die Variante. Graue, weiße und schwarze Stellen bleiben |
| Deckkraft | 30–100 %, nur bei durchscheinenden |
| Leuchten | an oder aus |
| Tempo | 25–200 %, nur bei animierten |

Haustiere haben Höhe, Größe, Farbe, Leuchten und Tempo, animierte Namen Farbe, Tempo und Stärke, eigene Symbole und Titel nichts. Ziehen oder Mausrad ändert einen Wert, ein Rechtsklick setzt ihn zurück. Alles gilt sofort für Vorschau und
angelegtes Cosmetic, für andere Spieler kurz nach der letzten Änderung.

Einstellungen: eigene Cosmetics zeigen, Cosmetics anderer Spieler zeigen, Sichtbar für, animierte Cosmetics, Haustiere in der Ego-Ansicht, animierte Namen in der Tab-Liste und im Chat, Emote beim Laufen beenden, Kamera beim Emote nach
hinten (dritte Person, danach zurück). Gespeichert in `config/lumora/cosmetics.json`.

## Plätze

Jeder Platz trägt ein Cosmetic, alle 26 lassen sich gleichzeitig belegen. Das Menü zeigt die Plätze nicht, es sortiert nach
Kategorien; die Suche findet aber auch ihre Namen. Was du trägst, steht unter „Angelegt“.

| Bereich | `slot` |
|---|---|
| Kopf | `head` (früher `head_top`), `face`, `eyes`, `ears`, `forehead`, `above_head`, `behind_head` |
| Oberkörper | `neck`, `shoulders`, `chest`, `back`, `wings`, `cape`, `waist` (Taille und Hüfte, auch `hip`) |
| Arme und Beine | `arms`, `hands`, `legs`, `feet` (Füße und Schuhe, auch `shoes`) |
| Umgebung | `around` (um den Spieler und Aura, auch `aura`), `ground` (auch `underglow`), `particles` (früher `trail`) |
| Begleiter | `pet` (läuft hinterher), `shoulder_pet` (früher `shoulder`), `companion` (fliegt hinterher) |
| NameTag-Effekt, NameTag-Style | `name_effect` (Farben und Licht des Namens), `name_style` (Bewegung und Partikel) |

**Symbole und Titel** gibt es nur noch als eigene Dateien (siehe „Eigene Cosmetics“), im Menü unter der Kategorie
„NameTags“. Sie laufen über das Namensschild-Register des Kerns, in allen Versionen ohne eigenen Code. Symbole
von Addons gehen vor, ihre Zeilen stehen neben dem Titel. Das eigene Namensschild zeigt Minecraft nur mit dem Modul
„Name Tags“ (F5), in der Tabliste steht der Titel immer. Dafür fragt der Client auch die Spieler der Tabliste ab (mit denen in der Nähe
höchstens 128).

**Eingebaute Flügel, Hüte und Tiere** (fast alle mit Farbvarianten):

| Art | Ids |
| --- | --- |
| Flügel | `angel_wings`, `dragon_wings`, `butterfly_wings`, `fairy_wings`, `crystal_wings`, `phoenix_wings`, `thorn_wings`, `mech_wings`, `shadow_wings`, `firework_wings`, `bat_wings`, `spirit_wings`, `galaxy_wings` |
| Neue Kopfbedeckungen | `straw_hat`, `propeller_cap`, `bucket_hat`, `safari_hat`, `flower_crown`, `pumpkin_head`, `mushroom_cap`, `panda_hat`, `fox_hat`, `frog_hat`, `sand_castle`, `miner_helmet`, `steampunk_goggles_hat`, `pirate_hat`, `viking_helmet`, `santa_hat`, `snow_beanie`, `turkey_hat`, `chef_hat`, `hat_2027`, `spy_hat`, `commander_beret`, `wiggly_2027` (Platz `ears`), `firework_halo` (Platz `above_head`) |
| Augen und Taille | `cyber_visor`, `beach_sunglasses`, `glasses_2027`, `swim_ring`, `healing_crystal` |
| Arme | `robot_arms` |
| Rücken | `backpack`, `firework_backpack`, `countdown_backpack` |
| Haustiere am Boden | `puppy`, `kitten`, `bunny`, `baby_penguin`, `panda`, `baby_elephant`, `husky`, `firework_peacock`, `mini_me`, `king_mini_me`, `slime`, `axolotl`, `scamp`, `mini_turret`, `boom_bot` |
| Boden, Aura und Effekte | `underglow`, `flame_aura` („Flammen-Underglow“, Platz `ground`), `rune_circle`, `enchanted_aura` („Verzauberter Effekt“, Platz `particles`), `sparkle_trail`, `firework_underglow`, `firework_aura`, `rocket_aura`, `firework_trail`, `gust_aura`, `ember_aura`, `wind_blades`, `sound_aura`, `lightning_aura` (Platz `particles`), `toxic_underglow` |
| Schwebende Begleiter | `spirit_orb`, `mini_dragon`, `ghost`, `bee`, `tiny_ufo`, `angel_mini_me`, `devil_mini_me`, `rocket_mini_me`, `parrot`, `lantern_sprite` |
| Auf der Schulter | `shoulder_fox`, `shoulder_mini_me`, `spy_drone`, `blinky` |

**Mini-Mes (`mini_me`, `king_mini_me`, `angel_mini_me`, `devil_mini_me`, `rocket_mini_me`, `shoulder_mini_me`):** Mit `"skin": true` im Index zeichnet der Client das Modell mit dem Skin des Trägers statt mit der
eigenen Textur (`PlayerInput.skin`). Die eigene Textur springt ein, solange der Skin nicht bekannt ist. Knochen, deren Name auf
`_wide` oder `_slim` endet, erscheinen nur bei Skins mit breiten oder schmalen Armen. Eine eigene Farbe gibt es hier nicht.
Was die Figur selbst trägt (Flügel, Krone, Dreizack), liegt in Knochen, deren Name auf `_part` endet. Sie nehmen die Textur aus
`"parts"`, und auch die Varianten gelten für diese Textur.

**Schritte:** Bei Haustieren am Boden zählt `query.limb_swing` die Schritte in Grad: 360 sind ein Schritt mit jedem Bein, und es geht
nur weiter, solange das Tier läuft. `mini_me` und `king_mini_me` nutzen das zusammen mit Knien und Ellbogen (`shin_*`, `fore_*`), damit
die Füße nicht rutschen.

**Skin eines anderen Spielers:** Die Einstellung „Skin von Spieler“ (`CosmeticOption.SKIN`) nimmt einen Spielernamen. `PlayerSkins`
fragt Mojang einmal nach dem Skin (gesendet wird nur der Name); bis er da ist oder wenn es keinen gibt, trägt die Figur den eigenen.
An andere Lumora-Spieler geht der Name im Feld der Variante mit (`skin-<name>[-<variante>]`). So braucht der Server keine Änderung,
und ältere Versionen zeigen einfach den Skin des Trägers.

**Spirit Orb (`spirit_orb`):** Nach 8 Sekunden zerfällt die Kugel in 27 kleine Blöcke (`block0` bis `block26`), die nacheinander drei Dinge
bauen: Block, Baum, Herz und in der Runde danach Haus, Kristall, Burg. Das läuft als `overlay` neben `idle`, `walk` und `run`, darum
unterbricht Weiterfliegen es nicht. Danach ist sie wieder 8 Sekunden lang Kugel. Die Farbe kommt aus der Textur und bleibt die der Variante.

**Feuerwerk (`"sparks"`, nur eingebaute Cosmetics):** `Fireworks` rechnet aus der Zeit aus, wo jeder Funke ist, und zeichnet ihn in ein `SparkMesh`.
Ohne `model` besteht das Cosmetic nur aus Funken (`wings`, `halo`, `aura`, `ground`, `trail`, `rockets`), mit `model` kommen sie
aus dessen Knochen `spark_0`, `spark_1` … (`backpack`, `fan` für den Pfau, `jet` für die Rakete). Alle teilen sich eine Textur je Stil,
`firework.png` (Gold) und `firework_<stil>.png`: 16 Spalten sind die Farben, die Zeilen Stern, Licht von hell bis erloschen, Schein und
feste Farbe. Die 14 Stile heißen `gold`, `silver`, `red`, `sunset`, `green`, `ocean`, `cyan`, `purple`, `pink`, `candy`, `toxic`, `galaxy`,
`lumora` und `confetti`. Einige haben eigene Formen, zum Beispiel Goldregen oder Herzen. Bei `rgb` wandern die Farben durch den Regenbogen,
bei Cosmetics mit Modell wird dafür die erste Textur eingefärbt. Die Spur merkt sich, wo der Spieler war. Die Zahl der Funken ist begrenzt
(`FireworksTest`). Das Jahr steht in `Fireworks.YEAR`; Brille, Hut und Haarreif haben es im Modell.

**Wind, Glut, Blitze, Schall und Gift** zeichnet `Auras` mit demselben `SparkMesh` und denselben Texturen: `wind`, `gust`, `embers`,
`lightning`, `sound`, `toxic` und `pop` (Zündschnur des Knall-Bots). Dafür gibt es zusätzlich die Stile `fire` und `mint`. `embers` und `pop`
brauchen Knochen `spark_0` …; `pop` geht alle 7 Sekunden los, die Animation von `boom_bot` zittert im selben Takt.

**Themen-Seasons:** Alle Modelle, Texturen und Animationen der Seasons „Minecraft“ und „Agenten“ sind eigene Entwürfe für Lumora.

**Leuchtende Cosmetics (`"render": "emissive"`):** Sie mischen sich in allen Versionen gleich mit dem Hintergrund und sind überall
gleich hell. Der Kern richtet dafür ihre Normalen nach oben (`CosmeticMesh.glow`) und zeichnet sie zuletzt.

## NameTags (animierte Namen)

Im Menü stehen sie in zwei Abschnitten: „Effekt“ (nur Farben und Licht, `NameFx.Effect.colorsOnly`) und „Style“ (alles andere).
Jeder Abschnitt hat einen eigenen Platz, `name_effect` und `name_style`: **Ein Effekt und ein Style gehen zusammen.** Dann kommen
Farbe, Leuchten, Umriss und Schatten der Buchstaben vom Effekt, Bewegung, ausgetauschte Zeichen und Partikel vom Style
(`NameFx.Style.under`). Die Farbe des Styles gilt dann nur noch für seine Partikel. Welcher Platz es ist, entscheidet `effect`,
auch bei eigenen Dateien mit `"slot": "name_style"`. Beide animieren den Spielernamen, Buchstabe für Buchstabe und mit frei
gemischten Farben, und lassen sich mit Symbol und Titel kombinieren. Ein solches Cosmetic hat kein Modell, sondern das Feld `effect`:

| Art | `effect` |
|---|---|
| Neu nach 0.4.6 | Effekte: `aurora`, `heartbeat`, `stripes`, `lava`, `opal`, `disco`, `midnight`, `firework_glow`. Styles: `hearts`, `notes`, `bubbles`, `rain`, `confetti`, `orbit`, `pendulum`, `breathing`, `assemble`, `decode`, `fireworks`, `sparkler`, `countdown`, `champagne`, `new_year` |
| Farben | `gradient` (Verlauf, steht still), `scrolling`, `rainbow`, `shimmer`, `metallic`, `golden_shine`, `glowing`, `neon`, `fade`, `blinking`, `outline`, `shadow` |
| Bewegung | `wave`, `bounce`, `shaking`, `iterating`, `flipping` |
| Technik | `typewriter`, `glitch`, `chromatic`, `hologram`, `radar`, `binary`, `matrix`, `electric` |
| Natur und Magie | `fire`, `ice`, `dragon`, `magic`, `galaxy`, `sakura`, `snowfall` |

- **Serverfarbe:** Ab Werk behält der Name die Farbe, die der Server ihm gibt (Rang, Team), in der Welt, in Tabliste und Chat.
  Nur was von Farben lebt, färbt ihn (`NameFx.Effect.recolors`): `gradient`, `scrolling`, `rainbow`, `stripes`, `aurora`,
  `lava`, `opal`, `disco`, `midnight`, `golden_shine`, `fire`, `ice` und `dragon`. Bei allen anderen ist die erste Variante
  `server`. Wer eine Palette oder eine eigene Farbe wählt, bekommt sie weiterhin. Trägt man einen Effekt ohne eigene Farben
  (z. B. `blinking`) zu einem Style mit Farben (z. B. `fire`), bleiben die des Styles.
- **Farben:** Die Variante ist eine Palette: `server`, `lumora`, `mint`, `crimson`, `forest`, `sunrise`, `aqua`, `sunset`, `galaxy`,
  `candy`, `ocean`, `toxic`, `silver`, `gold`. Eigene feste Farben haben `rainbow`, `golden_shine`, `fire`, `ice`,
  `dragon`, `sakura`, `aurora`, `lava`, `opal`, `disco`, `hearts`, `midnight` und `champagne`.
- **Tempo und Stärke:** 25–400 % und 10–100 %, Standard 100 % und 50 %. Sie stehen in den ersten beiden Zahlen des
  Versatzes (±8).
- **Eigene Farbe:** Aus der gewählten Farbe entsteht eine Palette (nicht bei `rainbow`, `dragon`, `opal` und `disco`).
- **Was animiert wird:** nur der Spielername. Rang und Clan-Tag vom Server behalten Aussehen und Platz. Steht der Name nicht im
  Namensschild (Nickname), wird die ganze Zeile animiert.
- **Wo:** am Namensschild in der Welt, in der Tabliste und im Chat (beides einzeln abschaltbar), in allen Versionen gleich und in
  echten Farben. In Zeilen bewegen sich die Buchstaben nur etwa einen Pixel, damit nichts in die Nachbarzeile ragt. Im Menü
  zeigen die Karten und die Vorschau den Effekt.
- **Chat:** Animiert wird jeder Name aus der Tabliste, der als ganzes Wort in der Zeile steht, erst beim Zeichnen (`NameFinder`,
  `NameRow`): Kopieren, Klicken, Suche und Verlauf behalten den Text. Ohne Effekt bleiben Namen, die über zwei Zeilen
  umbrechen, Nicknames und Spieler, die den Server verlassen haben.
- Ohne „animierte Cosmetics“ steht der Effekt still.

Gerechnet wird in `NameFx` (Kern), nur aus Zeit, Name und Auswahl. Pro Version zeichnet `render/NameFxText` die einzelnen
Buchstaben.

## Haustiere mit eigener Bewegung

Mit `"follow": "ground"`, `"air"` oder `"perch"` hängt ein Cosmetic nicht am Spieler, sondern hat einen eigenen Platz in der
Welt (`Follower` im Kern):

- **Am Boden (`ground`):** läuft hinterher, beschleunigt, bremst und dreht in Kurven, springt Blöcke hoch, fällt herunter und
  bleibt vor Wänden stehen. Steht der Spieler, streift es umher, schaut ihn an oder setzt sich.
- **In der Luft (`air`):** schwebt neben dem Kopf und schwingt weich nach.
- **Mit Landung (`perch`, Papagei):** fliegt wie `air`. Steht der Spieler eine halbe Sekunde am Boden, landet es auf der rechten
  Schulter und dreht und duckt sich mit. Beim Laufen und Springen, während eines Emotes und in der Ich-Ansicht fliegt es. Auf der
  Schulter gilt der Zustand `sit`, auch im Menü.
- **Weg und wieder da:** Es verschwindet kurz und erscheint wieder neben dem Spieler, wenn es weiter als 12 Blöcke weg ist oder
  nicht vorbeikommt. Solange der Spieler schwimmt (außer mit `"swims": true`), mit Elytra fliegt, reitet oder schläft, ist es nicht da, ein Bodentier auch
  nicht ohne Boden in der Nähe.
- **Zustände:** `idle`, `walk`, `run`, `jump`, `fall`, `sit` nach der Bewegung des Tiers, nicht des Spielers (`air`: nur
  `idle`, `walk`, `run`, `perch`: dazu `sit`). Fehlt `sit`, gilt `idle`. Auch die Abfragen `ground_speed`, `vertical_speed`, `is_on_ground`
  und `is_moving` meinen das Tier, `head_y_rotation` ist die Drehung zum Spieler (±60°). Andere Abfragen zum Spieler
  sind 0, außer `life_time` und `anim_time`.
- **Modell:** Vorderseite nach `-z`, an `root`. Am Boden Füße bei `[0, 0, 0]`, in der Luft die Körpermitte dort, bei `perch` auch die Füße.
- **Im Menü und im Inventar** steht es fest neben dem Spieler.
- **Andere Spieler:** Jeder Client rechnet die Bewegung selbst, gesendet wird nichts. Zwei Spieler sehen dasselbe Tier daher an
  leicht verschiedenen Stellen.
- **Hinter Wänden:** „Entity Culling“ lässt Spieler und Tier erst weg, wenn beide verdeckt sind: Geprüft wird bei Spielern mit
  Tier auch der Bereich 3,5 Blöcke um sie herum, und solange das Tier weiter weg ist, bleibt der Spieler gezeichnet
  (`OcclusionCuller.hiddenPlayer`).
- **Erste Person:** Das eigene Tier wird dort allein gezeichnet (`Cosmetics.pets`, `PetFrame`, Mixin `OwnPetsMixin`; abschaltbar).
  Begleiter in der Luft fliegen dann schräg links vor dem Spieler am Bildrand. Nicht als Zuschauer, unsichtbar oder schlafend.
- **Grenzen:** Tiere anderer Spieler werden zusammen mit ihrem Spieler gezeichnet. Ist er nicht im Bild, sieht man sie nicht.

## Technik

- **GeckoLib:** GeckoLib ist eine Fabric-, NeoForge- und Forge-Mod mit Minecraft-Klassen im Kern und eigenen Branches
  pro Version, aber ohne 1.8.9. Der Lumora Loader lädt keine Fabric-Mods. Lumora nutzt deshalb GeckoLibs
  **Dateiformat** (`.geo.json`, `.animation.json` aus Blockbench „GeckoLib Animated Model“ bzw. „Bedrock“) und
  übernimmt die Minecraft-freien Teile unter MIT mit Quellenangabe: Easing-Kurven, Keyframe-Interpolation (Pre/Post,
  Catmull-Rom) und das Backen von Modellen (Bone-Reihenfolge, Box- und Face-UVs). Siehe `THIRD_PARTY_NOTICES.md`.
- **Kern** (`lumora-core`, `dev.lumora.core.cosmetics`), versionsunabhängig und mit Unit-Tests:
  - `anim/`: Molang, `Track`, `Animation`, `AnimationParser`, `AnimationController` (Übergänge, mehrere Controller
    gleichzeitig, additive Overlays, Events), `PoseBuffer`;
  - `model/`: `GeoModel`, `MeshBuilder`, `CosmeticMesh`, `SparkMesh` (Funken statt Modell);
  - `CosmeticRegistry` (eingebaute und eigene Inhalte), `CosmeticsState` (Speicherstand), `Cosmetics` (Laufzeit pro
    gezeichnetem Spieler), `NameFx` (animierte Namen), `Follower` (Haustiere), `Fireworks` (Feuerwerk), `EmotePose`, `PlayerFrame`, `CosmeticsModule`;
  - `CosmeticPicture`: rechnet die Bilder der Karten ohne Minecraft aus Modell und Textur, auf dem passenden Teil einer Figur; bei Emotes
    die Figur in dem Moment, in dem ihre Haltung am deutlichsten ist.
    `ui/CardPictures` lädt sie als Textur hoch (`Platform.uploadTexture`) und erneuert sie, wenn sich etwas am Aussehen ändert;
  - `ui/`: Menü, Emote-Menü, Rad, Vorschau.
- **Pro Version** nur ein kleiner Adapter (`render/CosmeticsRender`, `render/CosmeticsLayer`, Mixins `Cosmetics*`,
  `McExtras.drawPlayerPreview`/`playSoundEvent`):
  - 26.x und 1.21.11 über den Render-State und `submitCustomGeometry`;
  - 1.21.4 und 1.21.8 über den Render-State und `MultiBufferSource`;
  - 1.16.5 bis 1.21 direkt in `PlayerRenderer.render`;
  - 1.8.9 und 1.12.2 als GL-Feature mit Tessellator.

  Generatoren: `.t/cosmetics-port.pl` (26.2, 26.1.2, 1.21.11) und `.t/cosmetics-port-b.pl` (1.16.5–1.21).
- **Animationen und Minecraft:** Ein Emote überschreibt nur die Teile, die es animiert, und blendet weich ein und aus.
  Alle anderen Teile behalten die Bewegung von Minecraft: Beim Winken laufen die Beine weiter. `root` bewegt den
  ganzen Spieler (sitzen, liegen, drehen), nur im Bild. Hitbox, Bewegung und Server bleiben unberührt. Cosmetics
  hängen an den Modellteilen und folgen damit auch Emotes. In der ersten Person werden sie nicht gezeichnet (wie das
  Spielermodell), außer Haustieren und Begleitern.
- **Leistung:** Gerechnet wird nur für Spieler, die gerade gezeichnet werden, und nur im Frame, in dem sie gezeichnet
  werden. Puffer werden wiederverwendet. Zustände von Spielern, die 10 s nicht gezeichnet wurden, fallen weg, ebenso
  alle beim Verlassen der Welt. Ohne Daten kostet ein Spieler einen Map-Zugriff.
- **Werkzeuge:** `.t/cosmetics/CosmeticArt.java` erzeugt das Start-Set (Modelle mit Box-UV, Pixel-Texturen,
  Animationen, `index.json`). Jede Fläche bekommt ein Muster (Strick, Leder, Metall, Flammen …) oder einen
  eigenen Maler, leichtes Licht und einen dunkleren Rand. Platten mit Silhouette (Federn, Membranen, Ohren) haben
  Löcher, die der Cutout-Render weglässt. Varianten färben die Hauptfarbe um. `.t/cosmetics/MeshRender.java` und `EmoteRender.java` zeichnen Cosmetics und
  Emote-Posen mit dem echten Kern-Code als PNG, zum Prüfen ohne Spiel.

## Eigene Cosmetics

Ordner `config/lumora/cosmetics/<name>/` (Minecraft-Ordner der Instanz):

| Datei | Inhalt |
|---|---|
| `*.geo.json` | Modell aus Blockbench (Format „Bedrock Entity“ oder „GeckoLib Animated Model“, 1.12.0 oder alt 1.8.0) |
| `*.png` | Textur, höchstens 512 × 512 |
| `*.animation.json` | optional: Animationen (leer `{}` = bewegt sich nicht) |
| `cosmetic.json` | optional: Angaben (alle Felder optional) |

```json
{
  "name": "Bommelmütze",
  "description": "Warm und weich",
  "category": "headwear",
  "slot": "head",
  "rarity": "rare",
  "attach": "head",
  "render": "cutout",
  "previewYaw": 20,
  "animations": {"idle": "animation.muetze.wackeln", "walk": "animation.muetze.laufen"},
  "overlay": "animation.muetze.glitzern"
}
```

- **Modell:** im normalen Spieler-Rig bauen (Kopf-Pivot `[0, 24, 0]`, Arme `[±5, 22, 0]`, Beine `[±1.9, 12, 0]`).
  Oberste Bones mit dem Namen eines Körperteils (`head`, `body`, `right_arm`, `left_arm`, `right_leg`, `left_leg`,
  auch `bipedHead`, `armorBody` …) hängen an diesem Teil. Alle anderen hängen an `attach` (Standard: der Körperteil
  des Platzes, sonst `root`: dreht nur mit dem Körper). Für Arme und Beine beide Seiten als eigene Bones anlegen.
- **category:** `headwear`, `bodywear`, `wings`, `auras`, `pets`, `nametags`, `other`; ohne Angabe oder mit einem älteren Namen (`hats`, `accessories` …) entscheidet der Platz. **season:** `new_year`, `valentine`, `easter`,
  `summer`, `halloween`, `christmas`, `minecraft`, `agents` (auch bei eigenen Emotes in der `.emotes.json`). **slot:** ein Cosmetic pro Platz
  (Tabelle oben; ein anderes Wort ist ein eigener Platz). **rarity:** `common` … `legendary`. **render:** `cutout`,
  `translucent`, `emissive` (leuchtet).
- **Animationen je Zustand:** `idle`, `walk`, `run`, `sneak`, `jump`, `fall`, `air`, `fly` (Elytra), `swim`, `emote`
  (während der eigene Spieler ein Emote spielt). Fehlt einer, gilt die Kette `run → walk → idle`,
  `jump/fall/fly → air → idle`. `overlay` läuft immer zusätzlich (additiv). Ohne `cosmetic.json` und mit nur einer
  Animationsdatei spielt deren erste Animation immer.

- **Eigener Titel oder eigenes Symbol:** nur eine `cosmetic.json`, ohne Modell und Textur, z. B.
  `{"title": "Chef", "color": "red"}` oder `{"symbol": "★", "color": "gold"}`. Titel bis 24 Zeichen, Symbol bis 2.
  Farben: `white`, `gold`, `yellow`, `red`, `green`, `cyan`, `blue`, `purple`, `pink`. Nur du siehst sie.
- **Eigener animierter Name:** ebenso, z. B. `{"name": "Meine Welle", "effect": "wave"}`, auch zusammen mit `symbol` oder
  `title`. Er nutzt die Palette `lumora`, eine im Menü gewählte Farbe oder die festen Farben des Effekts.
- **Modelle mit anderem Ursprung:** `"offset": [x, y, z]` verschiebt das Modell in Pixeln. Manche Hüte zählen ab dem
  Hals statt ab den Füßen (Unterkante bei y = 8 statt 32) und sitzen mit `"offset": [0, 24, 0]` richtig.
- **Eigene Einstellungen:** `"options"` in der `cosmetic.json` nimmt Einstellungen weg, fügt sie hinzu oder begrenzt sie, z. B.
  `"options": {"turn": true, "color": false, "size": {"min": 80, "max": 120}}`. Namen: `height`, `side`, `depth`, `size`,
  `turn`, `lean`, `tilt`, `color`, `opacity`, `glow`, `speed` (`CosmeticOption`).
- **Eigenes Haustier:** `"follow": "ground"`, `"air"` oder `"perch"` in der `cosmetic.json`, dazu `"slot": "pet"` oder `"companion"`
  (Modell und Zustände siehe „Haustiere mit eigener Bewegung“).

## Eigene Emotes

Jede Animation in `config/lumora/emotes/*.animation.json` wird ein Emote. Bones:

| Bone | bewegt |
|---|---|
| `head`, `right_arm`, `left_arm`, `right_leg`, `left_leg` | den Körperteil (auch `rightArm`, `bipedHead` …) |
| `body` (auch `torso`, `waist`) | den Oberkörper: knickt in der Hüfte ab und nimmt Kopf und Arme mit, wie die Taille im Bedrock-Rig |
| `root` | den ganzen Spieler, Drehpunkt an den Füßen. Auch `scale`: größer, kleiner, bei `0` ist er verschwunden (Haustiere, Name und Schatten bleiben) |
| `flash` | keinen Körperteil: `position` x von 0 bis 1 färbt den Spieler weiß wie einen Creeper vor dem Knall (Rüstung nicht, auf 1.8.9 und 1.12.2 auch Cosmetics nicht) |

Drehungen in Grad wie in Blockbench, Positionen in Pixeln. `loop`: `true`, `false` (spielt einmal) oder
`"hold_on_last_frame"` (bleibt stehen, z. B. Sitzen).

**Typ und Dauer:** Jedes Emote hat genau einen Typ und eine Dauer. Danach ist das Emote-Menü aufgeteilt und sortiert.

| Typ (`type`) | Bedeutung |
|---|---|
| `stationary` | Der Spieler bleibt stehen, Laufen oder Springen beendet das Emote |
| `travel` | Der Spieler kann sich weiter bewegen |
| `synced` | Zwei Spieler führen zusammen eine Animation aus: Umarmung, Faustcheck, High Five, Schere-Stein-Papier |

| Dauer (`duration`) | Bedeutung |
|---|---|
| `infinity` | wiederholt sich oder bleibt in der letzten Pose, bis es beendet wird |
| `one_take` | wird genau einmal abgespielt |

**Eigenschaften:** Für eigene Emotes stehen sie in
`config/lumora/emotes/<name>.emotes.json` neben `<name>.animation.json`, unter dem Namen der Animation. Eingebaute
haben dieselben Felder in der `index.json`. Alle Felder sind optional:

```json
{
  "animation.tanz.kreis": {
    "name": "Kreistanz", "description": "Alle zusammen", "rarity": "rare",
    "type": "travel", "duration": "infinity", "body": "full_body",
    "together": true, "beats": 4, "sound": true, "particles": false
  },
  "animation.abklatschen": {
    "type": "synced", "duration": "one_take", "distance": 1.1,
    "partner": "animation.abklatschen_zwei", "waiting": "animation.abklatschen_warten"
  }
}
```

| Feld | Werte | Ohne Angabe |
|---|---|---|
| `type` | `stationary`, `travel`, `synced` | `stationary`, wenn Beine oder `root` bewegt werden, sonst `travel` |
| `duration` | `infinity`, `one_take` | `loop` der Animation |
| `body` | `full_body`, `upper_body` (Beine und `root` der Animation zählen nicht, die Beine laufen normal) | `full_body` |
| `together` | `true`: Wer dasselbe Emote im Umkreis von 10 Blöcken startet, bewegt sich im Gleichtakt (Tänze). Nicht bei `synced` | `false` |
| `distance` | nur bei `type: synced`: Abstand in Blöcken, in dem die beiden gezeichnet werden, einander zugewandt. `0` = jeder bleibt, wie er steht | `0` |
| `partner`, `waiting` | nur bei `type: synced`: Animation dessen, der mitmacht, und Animation beim Warten | ohne `waiting` steht der Erste in der ersten Pose |
| `beats` | so viele Schläge dauert ein Durchlauf, `0` = folgt keinem Beat | `0` |
| `sound`, `particles` | `true`, `false`: Keyframes der Animation abspielen | `true` |

Im Code ist das `EmoteDefinition.builder()` mit `EmoteType`, `EmoteDuration` und `BodyType`:

```java
EmoteDefinition.builder().id("lumora:dance_01").keyframes(animation)
        .type(EmoteType.TRAVEL).duration(EmoteDuration.INFINITY).body(BodyType.FULL_BODY)
        .together(true).beats(4).sound(true).particles(false).build();
```

**Synced:** Übertragen wird weiter nur, wer welches Emote spielt. Wer zu wem gehört, rechnet jeder Client selbst aus
Emote, Startzeit und Abstand aus (`EmoteGroups`), der Server braucht dafür nichts Neues. Mitmachen geht mit
der Synced-Taste (ab Werk B, frei wählbar links unten im Emote-Menü oder in den Einstellungen): Spielt jemand in Reichweite (3 Blöcke) ein Synced-Emote, steht unter dem Fadenkreuz ein Hinweis
wie „[B] High Five mitmachen · Anna“ (abschaltbar; ist keine Taste belegt, sagt er, wo man sie festlegt). Bei mehreren zählt der nächste Spieler
(`Cosmetics.invitation`). Daneben gehen das Spieler-Menü („Emote mitmachen“) und das Starten desselben Emotes in der Nähe. Andere Spieler sehen nur eingebaute Emotes.

Sobald zwei zusammengefunden haben, drehen sich beide zueinander und werden im Abstand `distance` gezeichnet. Das ist nur das Bild:
Position, Hitbox, Name und Schatten bleiben, wo der Spieler steht.

**Spiele (nur eingebaute Emotes):** Mit `choices` wird ein Synced-Emote zum Spiel wie Schere-Stein-Papier. Beim Start wählt der eigene Client per Zufall
und schickt die Wahl in der ID mit (`rock_paper_scissors/paper`). So kennen alle Clients beide Hände und zeigen denselben Sieger.
Jede Wahl schlägt die davor, die erste die letzte. `win` und `lose` sind die Animationen danach, bei Gleichstand läuft `animation`.
Der Bone `choice` (`position` x von 0 bis 1) lässt das Modell `<id>_<wahl>` in der rechten Hand erscheinen.

**Lichtmalerei (`light_painting`):** Der Bone `paint` schreibt die Jahreszahl vor den Spieler (`Fireworks.paint`): `position` x ist, wie viel davon
steht, y die Helligkeit, beides von 0 bis 1. Solange geschrieben wird, zeigt der rechte Arm auf die Stelle (`EmotePose.aim`). Jeder Client
schreibt so herum, dass sein Spieler es von seinem Platz aus lesen kann.

**Beat:** Lumora spielt selbst keine Musik ab und kennt daher das Tempo nicht. Man tippt es mit: Taste „Beat mittippen“
(ab Werk nicht belegt) oder der Knopf im Emote-Menü, viermal im Takt, ab dann läuft die Uhr weiter (40 bis 240 BPM). Ein Rechtsklick auf
den Knopf schaltet sie aus. Ohne Beat läuft ein Emote in seinem eigenen Tempo. Ein Musik-Player kann die Uhr mit `BeatClock.play(bpm, ersterSchlag)`
direkt stellen. Jeder Client folgt seiner eigenen Uhr.

## Molang

Zahlen, `+ - * / %`, Vergleiche, `&& || !`, `?:`, `??`, Klammern, `math.*` (`sin`/`cos` in Grad, `abs`, `clamp`,
`lerp`, `lerprotate`, `min`, `max`, `pow`, `sqrt`, `floor`, `ceil`, `round`, `mod`, `random` …), Variablen
`v.name = …;` und diese Abfragen: `query.anim_time`, `life_time`, `delta_time`, `ground_speed` (Blöcke/s),
`vertical_speed`, `is_on_ground`, `is_sneaking`, `is_sprinting`, `is_swimming`, `is_gliding`, `is_moving`,
`head_x_rotation`, `head_y_rotation`, `body_y_rotation`, `limb_swing`, `limb_swing_amount`, `is_first_person`,
`is_in_water` (Augen unter Wasser).
Unbekannte Abfragen und Funktionen sind 0 (wie bei GeckoLib).

Sound-Keyframes (`sound_effects`) spielen beim eigenen Emote einen Minecraft-Sound (`minecraft:…` oder `clap`,
`pop`, `whoosh`), nur für dich und nicht auf 1.8.9 und 1.12.2. Partikel-Keyframes (`particle_effects`) erscheinen bei Emotes am
Spieler, auch bei anderen. Es gehen Minecraft-Partikel ohne weitere Angaben (`minecraft:heart`, `minecraft:note` …), auf 1.8.9 und
1.12.2 nur `heart`, `note`, `crit`, `flame`, `firework`, `happy_villager`, `angry_villager`, `cloud`, `portal`, `explosion`, `poof` und `smoke`.

## Synchronisierung

Über die WebSocket-Verbindung von Lumora Social (Anmeldung über Mojang, siehe [SOCIAL.md](SOCIAL.md)):

| Nachricht | Inhalt |
|---|---|
| `cosmetics.set` | eigene Ausrüstung: bis zu 32 Einträge (Server vor diesem Stand: 16) `{id, variant?, offset?: [x, y, z], scale?, rot?: [vor, drehen, seite], color?: "#RRGGBB", opacity?, glow?, speed?}` und `scope` (`all`, `friends`, `none`). Nur eingebaute Cosmetics, eigene Dateien bleiben lokal. Nach jeder Anmeldung erneut gesendet. Der Server hält sie nur, solange die Verbindung steht. |
| `cosmetics.watch` | die Spieler in der Nähe (bis zu 128 UUIDs, nur wenn sich die Liste ändert, höchstens alle 2 s). Antwort: deren sichtbare Ausrüstung. Spätere Änderungen schiebt der Server als `cosmetics` `{uuid, loadout}`. |
| `emote.play` / `emote.stop` | Start oder Ende des eigenen Emotes an die Spieler im Umkreis von 48 Blöcken (bis zu 64). Der Server leitet als `emote` `{uuid, id}` an deren Spielsitzungen weiter, die es sehen dürfen, und speichert nichts. |

Der Server prüft und kürzt alles (`Rules.cosmetics`: gültige IDs, Varianten, Versatz ±8 in halben Pixeln, die übrigen
Einstellungen in ihren Grenzen; ein älterer Server lässt sie weg, andere sehen dann die Vorgabe) und
begrenzt die Rate (30 Änderungen, 60 Abfragen und 40 Emotes pro Minute). Unbekannte IDs zeichnet der Empfänger
einfach nicht. Ältere Clients ignorieren die neuen Nachrichten.
