# Lumora Social: Freunde, Gruppen, Chat und das Lumora-Backend

Lumora Social verbindet Spieler, die Lumora nutzen: Freundesliste mit Live-Status, Freundschaftsanfragen, Gruppen mit
eigenen Rollen, Direkt- und Gruppenchat, Cosmetics und Emotes anderer Spieler und das Lumora-Badge. Es gibt die
Funktion im **Launcher** (Seite „Freunde“) und **im Spiel** (Taste **U**, „☻ Freunde“ im Hauptmenü und im ESC-Menü) in
allen 18 Versionen von 1.8.9 bis 26.3.

![Launcher](images/social-launcher-group.png)

## 1. Der offizielle Lumora-Server

LabyMod hat für Freunde und Chat „LabyConnect“. Dafür gibt es keine offizielle Schnittstelle für andere Clients
(siehe [LABYCONNECT.md](LABYCONNECT.md)), und die Projektregeln verbieten Reverse Engineering und fremde Zugangsdaten.
Lumora hat deshalb ein **eigenes Backend** (`lumora-social-server`). Launcher und Spiel verbinden sich immer mit dem
**offiziellen Server** `wss://lumora.jardateien.de/` (`dev.lumora.social.Endpoint.OFFICIAL`). Eigene Server lassen
sich nicht mehr eintragen. Nur Tests und die Entwicklung setzen mit `-Dlumora.social.server=<adresse>` eine andere
Adresse.

## 2. Funktionen

| Bereich | Launcher | Im Spiel |
|---|---|---|
| Freunde | Liste mit Status (Online, Beschäftigt, Abwesend, Im Hauptmenü, Einzelspieler, „Auf mc.server.de“ mit Version, Offline), hinzufügen per Minecraft-Name, Anfragen annehmen/ablehnen/zurückziehen, entfernen, blockieren, „Server beitreten“ (Quick Play) | Liste mit Status, hinzufügen (+), Anfragen ✔/✖, entfernen |
| Gruppen | verschlüsselt; erstellen mit Name, Beschreibung, Symbol und Farbe; Freunde einladen, Links mit Ablauf und Höchstzahl, mit Code beitreten; Tabs Übersicht / Mitglieder / Einstellungen | gleich, außer dass Beschreibung, Symbol und Farbe nur der Launcher ändert |
| Rollen | Besitzer, Admin, Moderator, Mitglied und eigene Rollen (Name, Symbol, Farbe, 7 einzelne Rechte), Rolle zuweisen, Gruppe übergeben | zuweisen und übergeben |
| Chat | Direkt- und Gruppenchat, Tagestrenner, Rollen-Tags, Uhrzeit, ✓ zugestellt / ✓✓ gelesen, ältere Nachrichten beim Hochscrollen, fehlgeschlagene Nachrichten erneut senden; eigene Nachrichten bearbeiten und löschen, Suche (Protokoll) | gleich, Eingabefeld mit Einfügen (Strg+V) |
| Privatsphäre | Statuspunkt oben links: Status (Online, Abwesend, Nicht stören, Unsichtbar), wer Anfragen schicken darf (alle, Freunde von Freunden, niemand), blockierte Spieler, Server-Adresse für Freunde | Modul „Lumora Badge“: ob andere dein Badge sehen |
| Lumora-Ränge | hinter dem Namen (Konto, Freunde, Gruppenmitglieder) | hinter dem Lumora-Stern, in der Freundesliste und im Spielermenü: Blitz (LAC+), Edelstein (Gremium), Schild (Team), Krone (Founder) |
| Lumora-Badge | – | ein Lumora-Stern vor dem Namen anderer Lumora-Spieler, über dem Kopf und in der Tab-Liste (Modul „Lumora Badge“) |
| Profile | ansehen und bearbeiten: Text, Farbe, Muster, Namen bei anderen Diensten, Lieblingsserver, Spielzeit; Link zum Profil | gleich |
| Entdecken | Spieler suchen, Vorschläge, folgen, Aktivitäten, Interessen, Freundschaftslevel, Profile vergleichen | gleich |
| Welten mit Freunden | offene Welten in der Freundesliste, „Welt beitreten“ startet Minecraft in der passenden Version | eigene Welt teilen, einladen, Gäste entfernen; offene Welten in der Freundesliste und über der Serverliste |
| Hinweise | Desktop-Hinweise mit Ton, Verlauf mit Filter, Ruhezeiten, je Art einstellbar; Ungelesen-Zähler je Freund und Gruppe, stummschalten | Einblendungen mit Ton, sonst gleich |

Name, Symbol, Beschreibung und eigene Rollen einer Gruppe bearbeitet man im Launcher. Im Spiel gibt es dafür einen Hinweis. Gruppen aus der Zeit vor der
Verschlüsselung kann man in beiden nur noch lesen. Einzelheiten: [social-e2ee/GROUPS.md](social-e2ee/GROUPS.md).

### Im Spiel

Die Ansicht (Taste **U**) hat sechs Bereiche: Freunde, Nachrichten, Party, Entdecken, Hinweise und Einstellungen (Status, Profil, Hinweise, Privatsphäre). **Tab** wechselt, **Strg+F** sucht.

- **Freunde:** eine Liste mit den Teilen Anfragen, „Auf diesem Server“, Angepinnt, Favoriten, deinen Ordnern und allen anderen.
  Ein Klick auf eine Überschrift klappt den Teil zu. In jedem Teil stehen Freunde, die online sind, oben, dann gilt deine Reihenfolge.
  Zum Sortieren einen Freund ziehen oder mit Strg+↑/↓ verschieben, zum Einordnen auf einen Ordner ziehen,
  auf die anderen Freunde ziehen nimmt ihn aus seinem Teil heraus. Die Suche findet auch Notizen und Tags.
  Ein Rechtsklick öffnet das Menü: Nachricht, Party, Favorit, Anpinnen, Farbe, Ordner, Privatsphäre für diesen Spieler, Melden, Entfernen, Blockieren.
- **Notizen, Tags und Ordnernamen** liegen nur auf diesem PC in einer Datei, die Launcher und Spiel gemeinsam nutzen
  ([social-notes](social-notes/README.md)). Ohne den Namen heißt ein Ordner „Ordner“ mit seiner Nummer.
  In einer Notiz beginnt Umschalt+Enter eine neue Zeile, Enter speichert. Ist die Datei voll (1 MB), wird die Änderung mit einem Hinweis abgelehnt.
- **Status:** Online, Abwesend, Beschäftigt oder Unsichtbar, dazu ein Statustext mit Emoji und Ablaufzeit; wer ihn ändert, behält das
  bisherige Ende, solange er kein anderes wählt. Unter „Privatsphäre“ stehen die
  Stufen, die Ausnahmen und die blockierten Spieler.
- **„Auf diesem Server“** vergleicht nur die Tab-Liste mit deinen Freunden. Ob ein Freund dort gerade Lumora nutzt, steht nirgends.
- **Modul „Friend Marks“** (an): ein Herz vor dem Namen von Freunden, über dem Kopf und in der Tab-Liste, in der Farbe des Freundes.
  Stern, Rang und Herz stehen in dieser Reihenfolge.
- **Modul „Friends HUD“** (an, das Widget fügt man im HUD-Editor hinzu): wer online ist und was er macht. Ein Klick bei offenem Chat öffnet
  die Unterhaltung.
- **Modul „AFK“** (an, 5 Minuten, einstellbar von 1 bis 30): Ohne Eingabe steht bei Freunden „AFK“. Es zählen Tasten, die gedrückt oder
  losgelassen werden, Maus, Blickrichtung und Menüs. Eine gedrückt gehaltene Taste und Bewegung ohne Eingabe zählen nicht. Übertragen wird nur,
  ob du da bist.
- **Spielermenü** (mittlere Maustaste), Kategorie „Lumora“: Profil, Lumora-Party, Blockieren, Melden, Freund entfernen. Blockieren und Entfernen
  fragen nach. NPCs haben die Kategorie nicht.
- **Sicherheitsnummer:** Wer im Launcher Schlüssel eingerichtet hat, sieht sie in den Einzelheiten eines Freundes und kann sie als verglichen merken.
  Ändert sich die Identität eines Freundes, steht dort eine Warnung, und es kommt ein Hinweis. Unter „Status“ steht, wie es um die
  Schlüssel auf diesem PC steht.
- **Direktchat, verschlüsselt:** Schreiben geht, sobald beide im Launcher „Geräte und Schlüssel“ eingerichtet haben; sonst steht dort, was fehlt, und es wird nichts gesendet. Ein Klick auf eine
  Nachricht zeigt acht Reaktionen und das Menü: antworten, bearbeiten, anheften, weiterleiten, löschen (für beide oder nur hier). Über „⋯“ oben: Suche, Angeheftetes, archivieren, Nachrichten melden,
  Verlauf löschen. Ein neues Gerät beginnt mit leerem Verlauf. Alte, unverschlüsselte Nachrichten bleiben lesbar und sind so gekennzeichnet.
- **Dateien, Links und Emotes im Chat:** „+“ neben dem Eingabefeld hängt Screenshots an, andere Dateien sendet der Launcher. Bilder stehen im Chat, ein Klick zeigt sie groß. Alles lässt sich speichern, es landet in
  `lumora/downloads` im Spielordner. Von GIFs zeigt das Spiel das erste Bild, WebP nur als Datei. Für Links gibt es auf Klick eine Vorschau, „☺“ öffnet die Emotes.
- **Profil, Entdecken und Hinweise:** siehe die drei Abschnitte unten. Das Profil eines Freundes steht in seinen Einzelheiten.
- **Tasten** (ab Werk ohne Belegung): Lumora-Chat öffnen, Spieler im Fadenkreuz in die Lumora-Party einladen.

### Welten mit Freunden

- **Teilen:** Im Pausemenü einer Einzelspieler-Welt „Mit Freunden spielen“, oder in der Weltliste „Mit Freunden“. Du wählst alle Freunde oder nur Eingeladene, höchstens 7 Gäste
  (Minecraft lässt acht Spieler in eine geöffnete Welt), den Spielmodus der Gäste und ob sie Cheats nutzen dürfen. Ab Werk spielen sie im Überlebensmodus ohne Cheats. In 26.3 bekommen Gäste den Spielmodus der Welt.
- **Beitreten:** Freunde mit derselben Minecraft-Version sehen „Welt beitreten“ in der Freundesliste und über der Serverliste. Aus dem Launcher startet Lumora die passende Version und tritt dann bei.
  Läuft Minecraft schon, sagt der Launcher, dass du im Spiel beitrittst.
- **Beenden:** „Nicht mehr teilen“ oder die Welt verlassen, dann sind alle Gäste draußen. In 26.2 und 26.3 schließt Minecraft die Welt ganz. Ältere Versionen können das erst beim Verlassen: Bis dahin ist sie nur noch
  auf deinem PC offen, und Lumora lässt niemanden hinein.
- **Minecrafts eigenes „Im LAN öffnen“** bleibt, wie es ist. Teilst du eine Welt, die schon im LAN offen ist, bleibt sie dort auch offen.

### Profile

- **Inhalt:** bis zu 300 Zeichen über dich, eine Farbe, eines von sechs Mustern, bis zu 3 Lieblingsserver und je ein Name bei Discord, YouTube, Twitch, TikTok, Instagram, X und GitHub.
  Alles ist freiwillig. Es sind nur Namen möglich, keine Adressen: Die Seite dazu setzen Launcher und Spiel selbst zusammen, zeigen sie vor dem Öffnen und sagen, dass
  niemand den Namen geprüft hat. Bei Discord wird der Name kopiert.
- **Spielzeit:** Der Server zählt Minuten in Welten und auf Servern, Sitzungen und die längste Sitzung, aber nie, auf welchem Server. Ausschalten löscht die Zeit. Minuten, in denen du
  unsichtbar bist, stehen nur in deiner eigenen Ansicht. Andere sehen Zeiten nur, wenn sie auch deinen Online-Status und deine Aktivität sehen dürfen.
  „Zusammen gespielt“ zählt nur, solange zwei Freunde voneinander sehen, dass sie auf demselben Server sind.
- **Unsichtbar:** Änderungen am Profil sehen andere erst, wenn du wieder sichtbar bist.
- **Blockierte Spieler** sehen dein Profil wie jeder Fremde, auch wenn du es änderst: ab Werk nur Farbe und Muster. Ein anderes Profil würde ihnen die Blockierung verraten.
- **Link:** „Profil-Link kopieren“ ergibt `Name (lumora:player/<UUID>)`. Im Direkt- und Gruppenchat öffnet er das Profil, ebenso in der Suche der Freunde. Außerhalb von Lumora
  wirkt er nicht: Es gibt keine Webseite dazu und kein eigenes Adressschema im Betriebssystem.
- **Melden:** Der Grund „Unangemessenes Profil“ geht an das Team. Moderatoren können Text, Links und Lieblingsserver entfernen; der Spieler bekommt einen Hinweis. Wer stummgeschaltet ist, kann
  nur noch etwas herausnehmen.

### Entdecken

Ab Werk ist alles aus: Niemand wird vorgeschlagen, niemandem kann man folgen, und keine Aktivität wird festgehalten. Jeder Teil hat seinen eigenen Schalter unter „Teilen“.

- **Suchen:** mit dem vollständigen Namen, der UUID oder dem Profil-Link. Teile eines Namens finden niemanden. Wer nicht gefunden werden will (`search`), wer sein Profil verbirgt und wen es nicht
  gibt, ergibt dieselbe Antwort. Höchstens 20 Suchen je Minute.
- **Vorschläge:** nur Spieler, die das für dich erlauben (`discover`), höchstens 30. Oben steht, mit wem du Freunde, Interessen oder Lieblingsserver teilst, und nur, soweit du das ohnehin sehen darfst.
  Der Server sieht je Liste höchstens 2.000 Spieler an und am nächsten Tag andere. Wen du ausblendest, der kommt nicht wieder, bis du alle zurückholst.
- **Folgen:** geht nur, wenn der andere es erlaubt (`follow`). Er bekommt einen Hinweis, sieht dich in seiner Liste und kann dich entfernen. Folgen gibt keine Rechte: Du siehst nur, was seine
  Privatsphäre dir ohnehin zeigt. Wird aus dem Folgen eine Freundschaft oder blockiert einer den anderen, endet es. Höchstens 200 Spieler.
- **Aktivitäten:** neuer Lumora-Rang, neues Cosmetic, Server, Meilensteine der Spielzeit (10 bis 5.000 Stunden), jede Art einzeln. Festgehalten wird erst nach dem Einschalten, höchstens 30 je Spieler und
  14 Tage lang. Ausschalten löscht. Wer sie sieht, sagt `feed`, dazu gilt für Server und Spielzeit auch deren eigene Einstellung. Solange du unsichtbar bist, entsteht keine, auch nicht nachträglich.
  Eine nackte IP-Adresse wird nie zur Aktivität, denn dahinter steht meist der PC von jemandem.
- **Interessen:** bis zu 5 aus einer festen Liste im Profil, sichtbar wie der Text über dich (`about`).
- **Freundschaftslevel:** 1 bis 10 aus der Dauer der Freundschaft (ein Punkt je Tag) und der gemeinsamen Spielzeit (zwei je Stunde), dazu Abzeichen für 30, 180, 365 und 730 Tage und für 10, 50, 100 und
  500 Stunden. Es steht nur bei dem, der es eingeschaltet hat, und sagt nichts, was beide nicht schon wissen.
- **Gemeinsame Server:** bis zu 10 je Freund mit Zeit und erstem Treffen, nur solange beide es wollen und beide sehen, dass sie auf demselben Server sind. Schaltet einer es aus, ist die Liste weg.
- **Vergleich:** dein Profil neben dem anderen: Spielzeit, Zeit auf Servern, Sitzungen, längste Sitzung, „Bei Lumora seit“. Es entsteht nur auf deinem PC und enthält nur, was du beim anderen sehen darfst.

### Hinweise

- **Arten:** Nachricht, Erwähnung, Freundschaftsanfrage, angenommene Anfrage, beendete Freundschaft, Einladung in eine Welt, Party-Einladung, Einladung in eine Gruppe, Änderung in einer Gruppe, neue Follower, dazu Freunde, die
  online kommen. Freunde, die offline gehen, den Server wechseln oder ihren Status ändern, sind ab Werk aus. Je Art stellst du Desktop, Spiel und Ton ein.
- **Ruhezeiten und „Alles stumm“:** Dann erscheint und tönt nichts, der Verlauf läuft weiter. „Beschäftigt“ wirkt genauso.
- **Privatsphäre:** Hinweise entstehen nur aus dem, was der Server über einen Freund ohnehin schickt. Auf dem Desktop steht nie die Adresse eines Servers, der Text eines Status oder der Inhalt einer
  verschlüsselten Nachricht, denn Windows bewahrt solche Hinweise auf.
- **Verlauf:** Anfragen, Einladungen und Freundschaften bewahrt der Server 90 Tage auf, höchstens 100. Eine zurückgezogene Anfrage und alles von einem blockierten Spieler verschwinden daraus.
  Was Freunde gerade tun und wer geschrieben hat, wissen nur Launcher und Spiel, jeder für sich, bis sie beendet werden.
- **Töne** sind Töne des Systems (Launcher) und von Minecraft (Spiel), es gibt keine eigenen Dateien.
- **Die Einstellungen** liegen in `<Launcher-Ordner>/social/notifications.json`, für Launcher und Spiel gemeinsam, und gehen nie an den Server:

  ```json
  {"schema": 1, "mute": false, "quiet": {"on": true, "from": 1320, "to": 420},
   "kinds": {"online": {"desktop": true, "game": true, "sound": "none"}}}
  ```

  `from` und `to` sind Minuten des Tages; ist `from` größer, geht es über Mitternacht, sind beide gleich, gilt es nie. Töne: `none`, `soft`, `bright`, `short`. Was fehlt oder unsinnig ist, gilt wie ab
  Werk. Unbekannte Felder bleiben stehen. Die Datei wird als Ganzes ersetzt, die letzte Änderung zählt. Mit `schema` über 1 wird sie nur gelesen.

## 3. Anmeldung, Sicherheit und Privatsphäre

- **Keine Passwörter, keine eigenen Konten.** Lumora Social erkennt dich an deinem Minecraft-Konto, genau wie ein
  Minecraft-Server im Online-Modus: Der Server schickt eine zufällige Server-ID, dein Client meldet sie beim
  offiziellen Mojang-Sitzungsdienst an (`sessionserver.mojang.com/session/minecraft/join`), und der Server fragt bei
  Mojang nach (`hasJoined`). Dein Zugriffstoken geht **nur an Mojang**, nie an den Lumora-Server, und steht in keinem
  Log. Der Launcher erneuert ein abgelaufenes Token still über die gespeicherte (DPAPI-verschlüsselte) Sitzung. Das
  Spiel nutzt seine eigene Sitzung. Im Client steckt kein Geheimnis. Die Server-ID hat 40 Zeichen und beginnt
  immer mit `0`. Der Hash eines Minecraft-Servers beginnt nie mit einer Null, und andere IDs lehnen Launcher und Spiel
  ab: Eine Anmeldung bei Lumora lässt sich so nie für einen Minecraft-Server missbrauchen. Längere IDs nimmt Mojang
  nicht an.
- **Verschlüsselung:** Der offizielle Server ist nur über `wss://` (TLS, Let's Encrypt) erreichbar. `ws://` ohne TLS
  akzeptieren Launcher und Spiel nur für diesen PC und das lokale Netz (Tests).
- **Was der Server speichert** (PostgreSQL): UUID und Name der Spieler, erstes und letztes Erscheinen, wann andere den Spieler zuletzt
  online sehen konnten, Freundschaften und Anfragen, nach einer Ablehnung die Wartezeit, Blockierungen, Einstellungen (Status, Anfragen,
  Badge), die Privatsphäre mit Ausnahmen, den Statustext, wie jemand seine Freunde sortiert (Favorit, angeheftet, Position, Farbe, Ordner
  ohne Namen), das Profil, die Spielzeit mit den gemeinsamen Minuten je Freund,
  wer wem folgt, wen jemand aus den Vorschlägen ausgeblendet hat, eingeschaltete Aktivitäten (14 Tage), gemeinsame Server zweier Freunde, wenn beide es wollen, den Verlauf der Hinweise (Art, Spieler, Zeit), Meldungen an das Team, Gruppen mit Rollen, Lesepositionen, Nachrichten
  (bearbeitete mit Zeitpunkt, gelöschte ohne Text), Schlüssel und Geräte (Abschnitt 6) und ein Protokoll sicherheitsrelevanter Aktionen (Anmeldung,
  Blockieren, Meldungen, Strafen; keine Änderungen an Einstellungen und Privatsphäre).
  IP-Adressen speichert und protokolliert der Server nicht. Nachrichten aus der Zeit vor der Verschlüsselung und die von Clients bis 0.4.6 liegen **im Klartext** in der Datenbank. Neue
  Nachrichten, auch in Gruppen, verlassen den PC nur verschlüsselt, der Server hält sie, bis jedes Gerät sie abgeholt hat, höchstens 30 Tage
  ([social-e2ee/CHAT.md](social-e2ee/CHAT.md)). Namen, Beschreibungen und Rollennamen neuer Gruppen kennt er nicht. Dateien liegen ebenfalls nur verschlüsselt dort, höchstens 30 Tage; gemeldete 180 Tage. Er sieht, wer in welcher Gruppe ist und wer wem wann wie viel schreibt. Unabhängig geprüft ist das noch nicht. Cosmetics, Emotes und Statuszeilen hält der Server nur, solange die
  Verbindung besteht.
- **Status:** Freunde sehen, ob du im Launcher, im Hauptmenü, im Einzelspieler oder auf einem Server bist, dazu
  „Beschäftigt“ oder „Abwesend“, wenn du das wählst. „Unsichtbar“ wendet der Server selbst an: Freunde sehen dich
  offline, dein echter Status verlässt den Server nicht. Solange du unsichtbar bist, sieht auch sonst niemand etwas, das
  dich verrät: kein Badge, keine Cosmetics, Emotes oder Statuszeilen, keine neuen Lesebestätigungen, und eine
  Party-Einladung an dich wird genauso abgelehnt wie bei jemandem, der offline ist. „Beschäftigt“ schaltet bei dir selbst
  die eingeblendeten Benachrichtigungen aus, die Zähler laufen weiter. Die Server-Adresse sehen Freunde nur, solange „Server-Adresse
  für Freunde sichtbar“ an ist. Wer kein Freund ist, sieht ab Werk keinen Status.
- **Privatsphäre:** Für einundzwanzig Dinge legst du fest, wer sie darf oder sieht, dazu bis zu 200 Ausnahmen für einzelne Spieler.
  Blockieren und „Unsichtbar“ gehen immer vor, danach zählt die Ausnahme und dann die Stufe.

  | Schlüssel | Bedeutung | Stufen | ab Werk |
  |---|---|---|---|
  | `requests` | Freundschaftsanfragen schicken | alle, Freunde von Freunden, niemand | alle |
  | `messages`, `groups` | dir schreiben, dich in Gruppen holen | Freunde, niemand | Freunde |
  | `online` | dass du online bist | alle vier | Freunde |
  | `last_seen` | wann du zuletzt online warst; nur zusammen mit `online` | alle vier | Freunde |
  | `activity` | was du machst und ob du AFK bist | alle vier | Freunde |
  | `server` | auf welchem Server | alle vier | Freunde |
  | `status_text` | dein Statustext | alle vier | Freunde |
  | `party` | dich in eine Party einladen | alle vier | Freunde |
  | `profile` | deine Spielerkarte; sonst sieht sie aus, als hättest du Lumora nie benutzt | alle vier | alle |
  | `friend_list` | gemeinsame Freunde; nur wenn beide es erlauben, höchstens 100 | alle vier | niemand |
  | `about`, `links`, `favorite_servers`, `joined` | Text, Links, Lieblingsserver und „Bei Lumora seit“ im Profil; nur zusammen mit `profile` | alle vier | Freunde |
  | `playtime`, `stats` | Spielzeit; Zeit auf Servern und Sitzungen; nur zusammen mit `profile`, `online` und `activity` | alle vier | niemand |
  | `discover` | dass Lumora dich vorschlägt | alle, Freunde von Freunden, niemand | niemand |
  | `follow` | dir folgen | alle vier | niemand |
  | `feed` | die Aktivitäten sehen, die du teilst | alle vier | Freunde |
  | `search` | dich über deinen Namen finden; sonst wie ein unbekannter Name | alle, Freunde von Freunden, niemand | alle |

  „Alle vier“ sind alle, Freunde von Freunden, Freunde, niemand. Konten aus der Zeit davor behalten „alle“ bei `party`, weil sie bis dahin
  jeder einladen konnte. Nicht erlaubt, blockiert, unsichtbar und offline ergeben dieselbe Antwort. Steht `online` auf „niemand“,
  fehlen auch Badge, Cosmetics, Emotes und Statuszeilen. Lesebestätigungen in
  Direktunterhaltungen bekommt nur, wer dich online sehen darf. In Gruppen bekommen sie alle, außer du bist unsichtbar, einer hat den anderen
  blockiert, `online` steht auf „niemand“ oder eine Ausnahme verbietet es dem Mitglied. Was du in der Zeit gelesen hast, erscheint danach.
  Was du unsichtbar an deinen Einstellungen änderst, gilt sofort, aber niemand bekommt in dem Moment eine Nachricht davon.
- **Was sich nicht verbergen lässt:** Blockieren und Melden gehen bei jedem Konto, das es gibt. Wer eine UUID kennt, erfährt so, ob sie
  Lumora Social schon benutzt hat, auch wenn `profile` es verbietet, und dazu
  den Minecraft-Namen, sonst nichts. Sonst könnte man genau diese Spieler nicht blockieren.
- **Bekannte Grenzen:** `online` auf „niemand“ ist schwächer als „Unsichtbar“: Einen neuen Minecraft-Namen und einen neuen Statustext
  bekommen Freunde sofort und merken daran, dass du da bist. Solange das Lumora-Badge an ist, kann jeder, der deine UUID kennt, darüber
  abfragen, ob du gerade spielst. Steht `party` auf „alle“ (so ist es bei Konten aus der Zeit davor, neue stehen auf „Freunde“), erfahren
  Fremde auch über eine Party-Einladung, ob du online bist: Sie kommt nur dann an. Wer beides nicht möchte, schaltet das Badge aus und
  stellt `party` auf „Freunde“, oder stellt „Unsichtbar“ ein. Lädt ein Dritter zwei Spieler
  ein, von denen einer den anderen blockiert hat, sehen sie sich in derselben Party.
- **Statustext:** höchstens 80 Zeichen, ein Emoji und auf Wunsch ein Ende. Während du unsichtbar bist, sehen andere den alten. Eine
  Stummschaltung löscht ihn.
- **Zuletzt online:** zählt nur Zeiten, in denen andere dich sehen konnten. Unsichtbar bewegt die Angabe nie. Auch einen neuen
  Minecraft-Namen erfahren andere erst, wenn du wieder sichtbar bist.
- **Notizen, Tags und Ordnernamen** bleiben auf deinem PC. Der Server kennt nur die Nummer eines Ordners und vergibt keine zweimal.
- **Melden:** höchstens 5 Meldungen am Tag, je Spieler eine offene. Der Gemeldete erfährt nichts. Gemeldete Nachrichten prüft der Server: Erfundene und veränderte lehnt er ab. Meldungen sieht nur das Team
  ([SOCIAL_API.md](SOCIAL_API.md)).
- **Anfragen und Blockieren:** Wer dir Anfragen schicken darf, stellst du ein (alle, Freunde von Freunden, niemand).
  Eine Anfrage gilt 7 Tage und
  verschwindet dann ohne Hinweis. Wer abgelehnt wurde, kann denselben Spieler 24 Stunden lang nicht wieder fragen. Blockieren beendet
  eine Freundschaft und offene Anfragen in beide Richtungen. Der Blockierte sieht nur „nimmt keine
  Freundschaftsanfragen an“, aber keinen Hinweis auf die Blockierung. Zwischen blockierten Spielern gibt es keine
  Cosmetics, keine Emotes, keine Statuszeilen, keine Party-Einladungen und kein Badge. Offene Einladungen und eine
  gemeinsame Party enden: Wer sie leitet, bleibt, sonst verlässt sie, wer blockiert. Alte Nachrichten lassen sich danach
  noch löschen, aber nicht mehr bearbeiten.
- **Strafen:** Moderatoren (Team, Founder) verwarnen, stellen stumm oder sperren, jeweils mit Grund und auf Wunsch mit Ende
  ([SOCIAL_API.md](SOCIAL_API.md)). Das geht nur bei Konten mit niedrigerem Rang und nie beim eigenen, auch beim Aufheben. Eine
  Strafe wirkt sofort auf allen Verbindungen und endet von selbst. Stummgeschaltet darf man lesen, löschen, verlassen und
  blockieren, aber nichts Neues an andere richten: Nachrichten senden und bearbeiten, Statuszeilen, Gruppen erstellen und
  ändern, Mitglieder und Rollen hinzufügen, Party-Einladungen, Freundschaftsanfragen, einen neuen Statustext. Melden
  geht weiter. Eine Verwarnung sieht man als Hinweis,
  wenn man verbunden ist, und immer in der Kontoübersicht.
- **Sperren durch den Administrator:** `--ban` sperrt ein Konto dauerhaft. Verbindungen enden dann innerhalb von 30 s, eine
  neue Anmeldung wird abgelehnt.
- **Konto mitnehmen und löschen:** Der Export enthält alles, was zum eigenen Konto gespeichert ist, von anderen nur UUID und
  Name. Eine Löschung wird nach 7 Tagen ausgeführt. Anmelden bricht sie nicht ab, nur „Behalten“. Danach sind Freunde, Anfragen,
  Blockierungen und Ausnahmen in beide Richtungen, Einstellungen, Privatsphäre, Statustext, Sortierung, Meldungen über das Konto,
  Lesestände, Namen und alle eigenen Nachrichten weg, Direktunterhaltungen
  ganz. Eigene Gruppen gehen an das nächste Mitglied wie beim Verlassen. Anmeldungen stehen 30 Tage im Protokoll, alles andere 365 Tage. Es bleiben Protokolleinträge ohne Bezug zum Konto, eigene
  offene Meldungen ohne den Absender und
  Strafen, bis sie enden: Eine Sperre lässt sich durch Löschen nicht umgehen. Sicherungen der Datenbank enthalten das Konto noch bis zu
  14 Tage.
- **Gruppen:** Neue Mitglieder lesen und finden nur, was seit ihrem Beitritt geschrieben wurde.
- **Welten mit Freunden:** Alles läuft über den Lumora-Server. Weder Gast noch Gastgeber erfahren die Adresse des anderen. Der Server gibt die Daten nur weiter: Er speichert nichts davon und schreibt weder Namen noch
  Adressen ins Log. Die Verbindung verschlüsselt Minecraft selbst, wie auf jedem Server mit Anmeldung bei Mojang.
  - **Wer sie sieht:** Bei „Alle Freunde“ nur Freunde, die nach deiner Privatsphäre deinen Online-Status und deinen Server sehen dürfen, sonst nur Eingeladene. „Unsichtbar“ verbirgt die Welt vor allen. Freunde sehen Version und
    Spielerzahl, den Weltnamen nur, wenn du ihn einschaltest.
  - **Wer hineinkommt:** Der Server prüft bei jedem Beitritt Freundschaft, Blockierung, Sperre, Einladung und Platz. Jede Verbindung braucht ein eigenes Ticket (256 Bit, 30 Sekunden, einmal gültig, beim Server nur als SHA-256). Zusätzlich
    lässt das Spiel des Gastgebers nur Konten hinein, die der Server gerade angekündigt hat.
  - **Wann es endet:** sofort, wenn du jemanden entfernst oder blockierst, die Freundschaft beendest, oder wenn ein Konto gesperrt wird.
  - **Dein Heimnetz:** Eine über Lumora geteilte Welt ist nur auf deinem eigenen PC offen und wird im LAN nicht angekündigt.
  - **Bei Gästen** steht für andere Freunde nur „Mehrspieler“, nicht bei wem. Auch Discord und der Launcher erfahren es nicht.
- **Lumora-Badge:** Das Spiel fragt den Server, welche Spieler in der Tab-Liste und in der Nähe gerade mit Lumora
  spielen. Der Server antwortet nur mit Ja oder Nein und dem Lumora-Rang und lässt Spieler aus, die ihr Badge ausgeschaltet haben oder die
  mit dem Fragenden blockiert sind. Nur Spieler, die gerade im Spiel sind, zählen (der Launcher allein nicht).
- **Eingaben** werden auf beiden Seiten bereinigt (Steuer- und Bidi-Zeichen, Minecraft-Formatcodes). Längen: Nachricht
  500 Zeichen, Gruppenname 32, Beschreibung 300, Rolle 20.
- **Grenzen gegen Missbrauch** (Standardwerte, siehe Abschnitt 5): 12 Nachrichten in 10 Sekunden, 10 Freundschaftsanfragen pro Minute, 5 neue Gruppen in
  10 Minuten, 500 Freunde, 20 offene Anfragen von und 50 an einen Spieler,
  50 Ordner, 200 Ausnahmen, 5 Meldungen am Tag, 30 Gruppen pro Spieler, 100 Mitglieder und 12 Rollen pro Gruppe, 6 gleichzeitige
  Verbindungen pro Konto, 60 Änderungen an Gruppen pro Minute, 16 Verbindungen pro IP-Adresse (bei IPv6 pro `/64`; hinter dem Proxy aus `X-Real-IP`, nur von Loopback übernommen), 20
  Nachrichten pro Sekunde je Verbindung, 20 Badge-Abfragen und 60 Party-Aktionen pro Minute, 60 Aktionen zu geteilten Welten, davon 20 Einladungen und 20 Beitritte, 32 Statuszeilen je Verbindung. Frames über 64 KiB werden abgelehnt.
  Warten mehr als 4 MB auf einen Client, der nicht liest, endet die Verbindung. Dateien: 8 Übertragungen zugleich pro Konto, je 30 Sekunden und dazu eine Sekunde pro 32 KB.
  Der Handshake hat insgesamt 10 Sekunden, nach 90 Sekunden ohne vollständigen Frame endet die Verbindung, und 5 Sekunden nach dem Schließen ist der
  Socket zu, auch wenn der Client nicht liest. Bis dahin zählt die Verbindung für ihre IP-Adresse.
- **Rechte in verschlüsselten Gruppen** prüfen der Server und jedes Gerät, siehe [social-e2ee/GROUPS.md](social-e2ee/GROUPS.md).
- **Rechte in alten Gruppen:** Der Owner darf alles. Rollen mit „darf verwalten“ dürfen Mitglieder hinzufügen und entfernen
  (keine anderen verwaltenden) sowie Name und Beschreibung ändern. Hinzufügen kann man nur eigene Freunde. Verlässt
  der Owner die Gruppe, geht sie an das dienstälteste verwaltende Mitglied, sonst an das dienstälteste Mitglied.
- Direktnachrichten gehen nur an Freunde. Nach dem Entfernen bleibt der Verlauf lesbar.

## 4. Betrieb des offiziellen Servers

Der Server läuft auf Ubuntu (22.04 oder 24.04) hinter nginx. Die Vorlagen liegen in [`packaging/server/`](../packaging/server):

| Datei | Zweck |
|---|---|
| `lumora-backend.service` | systemd-Dienst als Benutzer `lumora` (ohne Root), lauscht nur auf `127.0.0.1` (25600 WebSocket, 25601 REST, 25602 Welten), `--behind-proxy`, Härtung (`ProtectSystem=strict` u. a.) |
| `install.sh` | erste Einrichtung |
| `update.sh` | jedes spätere Update, siehe unten |
| `nginx-lumora.conf` | die Seite `lumora.jardateien.de`, wird nur einmal angelegt. certbot ergänzt darin TLS |
| `nginx-lumora-locations.conf`, `-http.conf`, `-main.conf` | was die Seite tut: WebSocket, Welten mit Freunden (`/api/v1/relay`, ungepuffert), `/health`, Anmeldung (mit Grenze), Dateien von Nachrichten (`/api/v1/social/files/`, 30 MB), Log ohne Adressen und Pfade |
| `lumora-logrotate` | 14 Tage Log |
| `lumora-backup.sh`, `.service`, `.timer` | tägliches `pg_dump` um 04:00, 14 Tage aufbewahrt in `/opt/lumora/backups`. Ein Dump zählt erst, wenn er sich ganz lesen ließ |
| `lumora-backup-releases.sh`, `.service` | danach eine Kopie der Build-Dateien in `/opt/lumora/backup-releases`; Gelöschtes bleibt dort 14 Tage in `removed/`. Liegt auf derselben Platte: schützt vor versehentlichem Löschen, nicht vor einem Plattenausfall |

Datenbankzugang nur über Umgebungsvariablen aus `/opt/lumora/config/backend.env` (Rechte 600, Besitzer root):
`LUMORA_DB_URL` (`jdbc:postgresql://127.0.0.1:5432/lumora`), `LUMORA_DB_USER`, `LUMORA_DB_PASSWORD`. Das Passwort
wird auf dem Server erzeugt und steht nirgends im Quellcode. PostgreSQL lauscht nur lokal. Offene Ports: 22, 80
(Let's-Encrypt-Erneuerung, Weiterleitung auf HTTPS) und 443.

```
java -jar lumora-social-server.jar [--port 25600] [--bind 0.0.0.0] [--data ./lumora-social-data]
                                   [--tls-keystore server.p12] [--behind-proxy] [--import <ordner>]
```

| Option | Bedeutung |
|---|---|
| `--port` | TCP-Port, Standard 25600 |
| `--bind` | Adresse, auf der der Server lauscht. Hinter dem Reverse-Proxy: `127.0.0.1` |
| `--behind-proxy` | Client-Adresse aus `X-Real-IP`, nur bei Verbindungen von Loopback (für die Grenze pro IP) |
| `--data` | Datenordner, nur ohne Datenbank (Dateispeicher für Tests und Entwicklung) |
| `--import` | kopiert einen alten Datenordner einmalig in eine leere Datenbank |
| `--tls-keystore` | PKCS12-Keystore für `wss://` direkt im Server; Passwort in `LUMORA_SOCIAL_TLS_PASSWORD` |
| `--releases-port` | zusätzlich der Dienst für Lumora-Builds, nur auf `127.0.0.1` ([BUILD_UPDATES.md](BUILD_UPDATES.md)); braucht die Datenbank. Über denselben Port laufen die Dateien von Nachrichten, sie liegen in `files` im Datenordner und nicht im Backup |
| `--set-role <uuid> <rolle>` | setzt die Rolle eines Kontos (`user`, `lac_plus`, `gremium`, `team`, `founder`) und beendet sich. Der laufende Server übernimmt sie innerhalb von 30 s |
| `--ban <uuid>`, `--unban <uuid>` | sperrt ein Konto für Lumora Social oder hebt die Sperre auf und beendet sich. Der laufende Server übernimmt es innerhalb von 30 s |
| `--release-token <name> <upload\|manage> <datei>` | schreibt einen Zugriffstoken für Builds in eine neue Datei und beendet sich |
| `--dev-auth` | **Nur zum Testen**: keine Mojang-Prüfung. Startet nur zusammen mit `--bind 127.0.0.1` |

Das Datenbankschema entsteht beim Start aus `db/V*.sql` (Tabelle `schema_version`), spätere Änderungen kommen als neue
Migrationsdateien dazu. `GET /health` antwortet mit `ok`.

**Update:** alle Dateien aus `packaging/server` und die neue `lumora-social-server.jar` in einen Ordner auf dem Server legen, dort als root `sh update.sh <SHA-256 der jar>`. Das Skript prüft die
Datei, hält den Dienst an, sichert Datenbank und alle betroffenen Dateien nach `/opt/lumora/before/<Zeit>`, tauscht, startet und fragt den Server ab, auch über nginx. Geht etwas schief, stellt es
Dateien und Datenbank wieder her; die Datenbank des Versuchs bleibt als `lumora_failed_<Zeit>` liegen. Bei jeder Änderung am Server übt `server.yml` das auf GitHub, vom Stand des 26.12.2026 aus: ein
gelungenes Update, eine kaputte Datei, ein Fehler nach der Umstellung der Datenbank und das Einspielen einer Sicherung. Dort laufen auch die Tests mit PostgreSQL 12 und mit 1000 Spielern.

An einer Datenbank arbeitet immer nur ein Server: Er hält auf einer eigenen Verbindung eine Sperre (Advisory Lock). Ein zweiter
wartet 30 s auf das Ende des ersten und startet sonst nicht. Zusätzlich prüft jeder Schreibvorgang, dass seit dem eigenen Start
kein anderer Server gestartet ist. `--set-role`, `--ban` und `--release-token` gehen weiter neben dem laufenden Server.

## 5. Technik

- Client (`lumora-social`, im Launcher und gebündelt in jeder Lumora-Mod): WebSocket über `java.net.http`, keine
  zusätzliche Bibliothek. Automatisches Neuverbinden (2 s bis 60 s), Nachrichten bleiben während einer Trennung
  „ausstehend“ und werden danach gesendet. Der Server erkennt Doppelungen an einer Nonce, auch nach einem Neustart (7 Tage,
  die letzten 200 je Spieler). „Erneut senden“ benutzt dieselbe Nonce. Ist Mojang kurz nicht erreichbar, gilt das als
  getrennte Verbindung und nicht als abgelehnte Anmeldung.
- Server (`lumora-social-server`): eigener schlanker WebSocket-Server (RFC 6455, nur Text), ein virtueller Thread pro
  Verbindung, Zustand im Speicher. Eine Anfrage, die etwas ändert, bekommt ihr `ok` erst, wenn die Änderung gespeichert
  ist, und eine Nachricht geht erst dann an die anderen. Ein eigener Thread schreibt, nie unter der Sperre des Servers, und
  Anfragen in derselben Zeit teilen sich einen Schreibvorgang. Der Rest (letztes Erscheinen, Lesestand) wird einmal pro
  Sekunde geschrieben. Lehnt die Datenbank eine Zeile ab, fehlt nur diese, und das Log nennt nur Tabelle und Fehlernummer.
  `State` merkt sich, welche Konten und Gruppen sich geändert haben. `PgStore` vergleicht nur diese mit dem zuletzt
  geschriebenen Stand und schreibt die geänderten Zeilen in einer Transaktion (Treiber `org.postgresql:postgresql`). Damit eine
  vergessene Notiz nichts verliert, wird alle 10 s ein Sechzigstel des ganzen Zustands verglichen und beim Beenden alles; das Log
  meldet einen Fund. Ohne Datenbank schreibt `FileStore` atomar in Dateien.
- Aufbau: `Hub` hält Verbindungen, Anmeldung, Senden und Speichern. Jede Operation steht in seiner Tabelle, mit ihrem Limit und
  ob sie mit einer Stummschaltung erlaubt ist, und gehört einem Dienst: `FriendService`, `ConversationService`,
  `GroupService`, `PartyService`, `WorldService`, `PresenceService`, `CosmeticsService`, `AccountService` (Namen, Einstellungen, Ränge,
  Strafen), `PrivacySettingsService`, `SortingService` (Reihenfolge und Ordner der
  Freunde), `ReportService`, `ProfileService`, `DiscoverService`, `NotificationService`, `DeletionService`, `DeviceService` (Abschnitt 6). Alle teilen eine Sperre. Wer was sehen und tun darf, steht nur in `PrivacyService`. Die
  HTTPS-Anfragen kommen über `SocialAdmin` (Schnittstelle `SocialApi`): erst speichern, dann wirken lassen.
- Was andere sehen, ändert sich nur über `PresenceService.change`: Es vergleicht je Empfänger das Bild davor und danach und schickt nur,
  was für ihn anders ist. Unsichtbar werden und die Verbindung trennen laufen durch denselben Code und ergeben dieselben Nachrichten in
  derselben Reihenfolge. Neue Operationen, die etwas über einen Spieler sagen, müssen in den Unsichtbar-Test eingeordnet werden, er zählt
  alle auf. Ein neuer Name oder Rang kommt bei vielen Freunden nacheinander an, höchstens 5000 Listeneinträge je Sekunde.
- Ränge, Strafen und Limits liest ein eigener Thread nach. Hängt die Datenbank, laufen Anmeldefrist, Speichern und Löschungen weiter.
- Eine Nachricht gehört erst zu ihrer Unterhaltung, wenn sie gespeichert ist. Vorher sieht sie niemand, auch nicht im Verlauf
  oder als letzte Nachricht. So kann ihre ID nach einem Absturz nie eine andere Nachricht bezeichnen, die schon jemand kennt.
- Limits (`LimitService`): Der Founder ändert sie im laufenden Betrieb, jedes nur in einem festen Bereich. In
  `settings_global` steht nur, was vom Standard abweicht; Werte außerhalb des Bereichs zählen als nicht gesetzt. Gezählt wird je
  Konto über alle Verbindungen. Ein abgelehntes `error` sagt mit `retryAfter` (ms), wann es wieder geht.
- Löschung (`DeletionService`): Ist sie fällig, enden die Verbindungen, das Konto verschwindet aus dem Speicher und mit dem
  nächsten Schreibvorgang in einer Transaktion samt Auftrag aus der Datenbank. Nach einem Absturz läuft der Auftrag noch einmal.
  Bis alles gespeichert ist, wird eine Anmeldung mit `account.deleting` abgelehnt.
- Die Spielansicht ist versionsunabhängig (`lumora-core`, `dev.lumora.core.social.SocialView`), eine Ansicht wie die der Addons
  (`AddonView`). `SocialView` verteilt auf `FriendsPane`, `ChatPane`, `PartyPane`, `DiscoverPane`, `HistoryPane` und `SettingsPane`; `SocialUi` hat das Gemeinsame.
  Die Freundesliste ist ein Zeilenmodell (`FriendRows`), das nur nach einer Änderung neu entsteht. Gezeichnet
  werden nur sichtbare Zeilen, Texte werden einmal zugeschnitten. Woran ein Bereich eine Änderung erkennt, sagt `SocialUi.state`.
  Was über der Ansicht liegt (Meldung, Emojis, Menüs), ist ein `SocialUi.Window` oder `PopupMenu`: Solange es offen ist, bekommt
  nichts darunter Maus oder Tastatur.
- Friends HUD (`HudFriends`, `extras/FriendsHudModule`): baut seine Zeilen höchstens zweimal pro Sekunde und nur nach einer Änderung,
  misst sie einmal und zeichnet dann nur noch.
- Symbole vor Namen (`LeadingMarks`): ein Besitzer für Stern, Rang und Herz mit einer fertigen Tabelle je Spieler. `ServerPlayers` liest die
  Tab-Liste einmal pro Sekunde für alle, die sie brauchen.
- AFK (`input/ActivityTracker`): vergleicht je Tick Tasten und Mauszeiger (`GameExtras.pointer`), die Blickrichtung einmal pro Sekunde.
- Lumora-Badge (`dev.lumora.core.social.LumoraBadgeModule`): eigener Platz vor dem Namen im Namensschild-Register des Kerns (`NameTagRegistry.registerLeading`, Addon-Symbole bleiben hinter dem Namen) mit der Bitmap-Schrift
  `lumora:badge` (auf 1.8.9 und 1.12.2 das Zeichen ✦). Eine Abfrage `lumora.who` für bis zu 256 Spieler (die nahen zuerst),
  höchstens alle 5 s bei Änderungen der Liste, sonst alle 30 s; nahe Spieler kommen zusätzlich als `recognized`-Push über
  `cosmetics.watch`. Beim Zeichnen nur ein Nachschlagen in einer Menge.
- Lumora-Ränge (`dev.lumora.social.model.Rank`): Quelle ist nur `users.role` in der Datenbank. `AccountService` liest sie
  mit den Sperren alle 30 s und meldet Änderungen. Der Rang steht als `rank` im Profil (`self`, Freunde, Gruppenmitglieder), in `player.card`
  und in `recognized`, als `ranks` in den Antworten auf `lumora.who` und `cosmetics.watch`. Fremde bekommen ihn nur zusammen
  mit dem Badge. Im Spiel zeichnet ihn `Ranks` als weiteres Zeichen der Schrift `lumora:badge` (Textur aus
  `packaging/RankArt.java`, wie die Herzen der Freunde). Ohne Datenbank liest der Server zum Testen `ranks.json` und `banned.json` aus dem Datenordner.
- Geteilte Statuszeilen (seit Lumora-API 1.13, z. B. der Song des Spotify-Addons unter dem Namen): `status.set` legt je
  Addon eine Zeile mit Sichtbarkeit `all`, `friends` oder `none` ab, nur solange die Verbindung besteht (nichts wird
  gespeichert); `status.get` fragt bis zu 100 Spieler auf einmal ab und bekommt nur die Zeilen, die der Fragende sehen
  darf. Höchstens 96 Zeichen, Formatierungscodes werden entfernt, 30 Änderungen und 120 Abfragen pro Minute.
- Skins: Die Köpfe kommen aus dem offiziellen Mojang-Profil (`sessionserver.mojang.com` → `textures.minecraft.net`),
  dabei wird nur die öffentliche UUID gesendet. Im Spiel werden die 8×8 Pixel als
  Textur gezeichnet (256 bleiben, höchstens 2 neue je Bild), ersatzweise als Rechtecke.

Protokoll (JSON-Textnachrichten, Feld `op`; Anfragen mit `rid` werden mit `ok`/`error` beantwortet).
`error`, `rejected` und `notice` tragen einen `code` mit `args`, den Launcher und Spiel aus ihren Sprachdateien anzeigen
(`social.server.<code>`, `lumora.social.server.<code>`). Der deutsche Text daneben kommt aus
`lumora-social-server/src/main/resources/lang/de_de.json` und ist nur für ältere Clients und unbekannte Codes da.
`rejected` mit `retry` heißt: nur gerade nicht möglich, später selbst neu verbinden.
**Tunnel:** Gast und Gastgeber öffnen je eine zweite WebSocket zu `/api/v1/relay` mit ihrem Ticket im Kopf `Authorization`. `RelayServer` gibt nur binäre Nachrichten weiter und puffert nicht: Liest eine Seite langsam, wartet die andere.
Grenzen, im Betrieb änderbar: `worlds.guests.max` (Gäste je Welt), `worlds.tunnels.max` (Gäste insgesamt, 50; 0 schaltet Beitreten ab), `worlds.speed.max` (2048 KB/s je Gast), `worlds.data.day.max` (20 000 MB je Konto und Tag).
`caps` nennt, was eine Seite über die erste Fassung des Protokolls hinaus kann (`account`, `privacy`, `friend.meta`, `status`,
`report`, `profile`, `notify`, `discover`, `worlds`, `e2ee.keys`, `e2ee.chat`, `e2ee.groups`); Unbekanntes überlesen beide.
`privacy` und `friend.meta` bekommen nur Clients, die es genannt haben. Ändern sich nur Statustext, AFK oder „zuletzt online“, geht
`presence` nur an Clients mit `status`.
Welten mit Freunden gibt es nur, wenn beide `worlds` nennen.
`presence`, `presence.afk`, `msg.read` und `status.set` ohne `rid` lehnt der Server still ab, wenn es zu viele sind.

| Richtung | Nachrichten |
|---|---|
| Anmeldung | `hello` (Protokoll, Profil, `caps`) → `challenge` (Server-ID) → `login` → `welcome` (Freunde, Anfragen, Gruppen, Unterhaltungen, Einstellungen, Blockierte, `caps`, `limits`) oder `rejected`; danach `account`, `privacy` und `friend.meta` (vollständig) |
| Client → Server | `presence`, `presence.afk`, `status.text.set`, `privacy.set`, `privacy.exception`, `privacy.reset`, `friend.meta`, `friend.order`, `friend.folder.save/delete`, `report`, `status.set`, `status.get`, `cosmetics.set`, `cosmetics.watch` (Antwort auch mit `lumora`), `lumora.who`, `emote.play`, `emote.stop`, `friend.request/accept/decline/remove`, `block`, `unblock`, `settings.set`, `group.create/update/delete/add/kick/leave`, `group.role.save/delete`, `group.member.role`, `conv.mute`, `msg.send/history/read/edit/delete/search` |
| Server → Client | `privacy`, `friend.meta`, `self` (eigener Rang geändert), `account` (`deletion` mit `requested` und `due` oder `null`, `mutedUntil`: 0 = nicht, -1 = dauerhaft), `friends`, `requests`, `presence`, `settings`, `cosmetics`, `emote`, `recognized`, `group`, `group.removed`, `conv` (Ungelesen, Lesestand), `msg`, `msg.update`, `history`, `notice` |

Operationen und Felder der zweiten Fassung (alles Weitere ist unverändert):

| Nachricht | Inhalt |
|---|---|
| `presence.afk` | `afk`: ob niemand das Spiel bedient. Zählt nur vom Spiel und nur, wenn es für alle Spiele des Kontos gilt |
| `status.text.set` | `text`, `emoji` (gemoji-Name oder leer), `until` (ms, 0 = bleibt). Ohne Text und Emoji ist er weg |
| `privacy.set` | `key`, `level` (`everyone`, `friends_of_friends`, `friends`, `nobody`) |
| `privacy.exception` | `uuid`, `key`, `allow`: `true`, `false` oder `null` (weg damit) |
| `privacy.reset` | alles auf den Standard, auch die Ausnahmen |
| `friend.meta` | `uuid` und was sich ändert: `favorite`, `pinned`, `position`, `color`, `folders` (IDs) |
| `friend.order` | `uuids` in der neuen Reihenfolge; die Positionen haben Abstand 1024. Höchstens 10-mal je Minute: nur nötig, wenn zwischen zwei Freunden kein Platz mehr ist |
| `friend.folder.save` | `position`, `color`, `icon`, zum Ändern `id`; Antwort `id` |
| `friend.folder.delete` | `id` |
| `report` | `uuid`, `reason`, `text` (höchstens 1000 Zeichen), `messages` (höchstens 20, je `mine`, `at`, `text`); Antwort `id` |
| `conv.archive` | `conv`, `on`: nur für dieses Konto, auf allen Geräten. Push `conv.archived`, beim Anmelden `welcome.archived` |
| `mls.*`, `typing` | der verschlüsselte Direktchat, siehe [social-e2ee/CHAT.md](social-e2ee/CHAT.md#protokoll) |
| `profile.set` | das ganze Profil: `about`, `color`, `banner`, `links` (`service`, `name`), `servers`, `interests`. Falsches wird abgelehnt, nicht weggelassen |
| `profile.count` | `on`: ob die Spielzeit gezählt wird; `false` löscht sie |
| `notify.read`, `notify.delete` | `ids` oder `all: true` |
| `player.find` | `q`: voller Name, UUID oder Link; Antwort `player` oder `null` |
| `discover.list` | Antwort `players`: je `player`, `color`, `banner`, `mutual`, `interests`, `servers` |
| `discover.hide`, `discover.unhide` | `uuid` nicht mehr vorschlagen; alle zurückholen |
| `discover.set` | was sich ändert: `feed` (Arten: `rank`, `cosmetic`, `server`, `milestone`), `levels`, `history`. Ausschalten löscht |
| `follow.add`, `follow.remove`, `follow.drop` | `uuid`: folgen, nicht mehr folgen, einen Follower entfernen |
| `feed.list` | `before` (ms, 0 = neueste); Antwort `list` (`at`, `kind`, `player`, `detail`) und `more`, 50 je Seite |
| `feed.delete` | `at`: eine eigene Aktivität |
| `world.open` | `version`, `name` (leer = nicht zeigen), `friends` (alle oder nur Eingeladene), `max`, zum Ändern `id` |
| `world.close` | die eigene Welt schließen |
| `world.invite`, `world.kick` | `uuid`: einladen; Einladung zurücknehmen oder Gast entfernen |
| `world.join` | `uuid` des Gastgebers, `version`; Antwort `ticket` |
| Push `worlds`, `world` | Welten der Freunde (`uuid`, `world` mit `version`, `players`, `max`, `name`, `invited`), alle oder eine; ohne `world` ist sie zu |
| Push `world.mine` | die eigene: `id`, `friends`, `max`, `guests`, `invited`, oder `null` |
| Push `world.guest` | an den Gastgeber: `guest` kommt, dazu sein `ticket` |
| Push `world.invited` | `uuid` lädt dich ein, dazu `world` |
| Push `discover` | `feed`, `levels`, `history`, `following`, `followers`, `hidden` (Zahl) |
| Push `profile` | `profile`: das eigene, dazu `count` |
| Push `notices` | `list` (neueste zuerst: `id` = Zeit in ms, `kind`, `player`, `read`), immer der ganze Verlauf |
| Push `privacy` | `levels` (alle einundzwanzig), `exceptions` (`profile`, `key`, `allow`) |
| Push `friend.meta` | `friends` (UUID → Angaben oder `null`), `folders` (immer die ganze Liste; fehlt sie, bleibt sie), `full` = ersetzt alles |
| Push `presence` | `presence` mit `afk` (seit wann) und `activity` (`false`: nicht erlaubt), dazu `statusText` und `lastSeen` |
| `friends`, `player.card` | zusätzlich `statusText`, `lastSeen` (0 = nicht sichtbar); Karte auch `mutual` und `profile` (`color`, `banner` und nur, was zu sehen ist: `about`, `links`, `servers`, `joined`, `total`, `stats`, `together`, `playing`, `interests`, `friendship` (`level`, `percent`, `badges`), `shared` (`address`, `minutes`, `first`); Zeiten in Minuten) und `follow` (`following`, `follower`, `offered`). Auch für das eigene Konto |
| `requests` | zusätzlich `expires` |
| `settings` | zusätzlich `statusText`: der eigene oder `null` |
| `welcome.limits` | zusätzlich `folders` und `exceptions` |

Neue Codes: `friend.cooldown` (Dauer in ms), `friend.folder_not_found`, `friend.too_many_folders`, `group.not_accepting`,
`msg.not_accepting`, `privacy.invalid`, `privacy.too_many_exceptions`, `report.already_open`, `report.invalid`, `report.self`,
`report.too_many`, `status.text_invalid`, `profile.about_too_long`, `profile.link_invalid`, `profile.server_invalid`, `profile.too_many_servers`, `profile.cleared`, `profile.interests_invalid`, `notify.invalid`,
`follow.self`, `follow.friend`, `follow.too_many`, `follow.not_accepting`. In den Servertexten steht `{0:time}` für einen Zeitpunkt und `{0:duration}` für eine Dauer.

### Schlüssel im Spiel

Für den verschlüsselten Direktchat. Alles liegt in `dev.lumora.social.e2ee`:

- `Library` lädt die native Bibliothek, höchstens einmal je Prozess: nur unter Windows und macOS, nur eine Datei unter
  `<lumora.dir>/native/` mit der angekündigten SHA-256, danach `abi()` und `selfTest()`. Der Launcher übergibt `lumora.e2ee.library`,
  `lumora.e2ee.sha256`, `lumora.e2ee.dir` und `lumora.e2ee.keys=stdin`. Die Schlüssel der Datenbanken liest die Bibliothek selbst von der
  Standardeingabe, sie kommen nie nach Java. Zwischen Prüfen und Laden könnte ein anderes Programm desselben Benutzers die Datei noch tauschen.
- Fehlt etwas, gibt es einen Grund (`Library.Reason`), einen Text in den Einstellungen und keinen zweiten Versuch. Alles andere läuft
  weiter, und nichts tritt an die Stelle der Verschlüsselung.
- `Native` hat nur die Funktionen der Bibliothek, `DeviceStore` ist die Schnittstelle davor (Tests haben eine eigene). `DeviceKeys` ruft
  sie nur in einem eigenen Thread auf und hält für die Ansichten fertige Werte bereit.
- Ablauf: Die Verbindung wartet höchstens 10 s auf die Bibliothek und nennt `e2ee.keys` nur, wenn sie da ist und zum Konto passt. Nach
  `welcome` prüft `DeviceKeys` die eigene Geräteliste, antwortet mit `device.hello` (nicht, wenn dieses
  Gerät fehlt oder gesperrt ist), schickt das Notfall-Paket und füllt nach jedem
  `keys.low` auf 50 Pakete auf (höchstens einmal je Minute, höchstens 1000 auf der Platte).
- Eine geänderte eigene Identität meldet das Spiel nur. Annehmen kann sie allein der Launcher. Ebenso, wenn der Server keine mehr nennt, hier
  aber eine bekannt ist: Das heißt nicht „noch nicht eingerichtet“.
- Zeigt der Server für einen bekannten Freund keine, veraltete oder ungültige Schlüssel, steht das dort. Die gemerkte Nummer und
  „verglichen“ erscheinen erst wieder, wenn er die richtigen zeigt.
- `identity.get` fragt das Spiel, wenn man einen Freund öffnet, und nach der Anmeldung für Freunde mit verglichener Nummer. Eine veraltete
  Liste wird nach 2 s noch einmal gefragt, bevor gewarnt wird: Ein anderes Gerät kann schneller gewesen sein.
- „Verglichen“, „Annehmen“ und „Bei der bekannten bleiben“ fragen nach und gelten nur für die Nummer, die gerade geprüft wurde.
- Zeigt der Server bei einem Freund wieder die bekannte Identität, während eine neue noch offen ist, entscheidet der Spieler. Empfohlen ist, bei
  der bekannten zu bleiben („verglichen“ gilt dann weiter). Die Sicherheitsnummer steht so lange nicht da, denn sie gehört zur anderen.
- Der Client antwortet auf `challenge` mit einem `login` ohne `e2eeSig`: Im Spiel gibt es keine Identität, die unterschreiben könnte.
- Mods und Addons laufen im selben Prozess und könnten die Schlüssel dieses Geräts lesen. Der Identitätsschlüssel ist deshalb nie im Spiel.

## 6. Schlüssel und Geräte

Grundlage des verschlüsselten Direktchats, dessen Protokoll in [social-e2ee/CHAT.md](social-e2ee/CHAT.md) steht. Hier geht es darum, was der Server dafür verwaltet:
öffentliche Schlüssel, signierte Gerätelisten, Schlüsselpakete und eine verschlüsselte Sicherung. Formate, Labels
und Testwerte stehen in [social-e2ee/README.md](social-e2ee/README.md), Launcher, Spiel und Server prüfen dieselben Bytes.

- **Nie auf dem Server:** private Schlüssel, der Wiederherstellungsschlüssel, der Freigabecode. Der Server prüft Signaturen (Ed25519) und Hashes
  (SHA-256) nur mit dem JDK. Was er durchlässt, prüfen die Clients noch einmal selbst.
- **Nur für Clients mit `e2ee.keys` in `caps`.** Alle anderen bekommen weder Felder noch Nachrichten davon.
- `DeviceService` hält je Konto einen unveränderlichen `Keyring` im Speicher. Signaturen und Datenbank laufen nie unter der Sperre des Servers,
  sondern auf eigenen Threads, je Konto eins nach dem anderen. Jede Änderung wird erst gespeichert, dann gilt sie, dann folgen Antwort und
  Nachrichten. Von zwei Listen mit derselben Nummer zählt so genau eine. Geht die Antwort der Datenbank verloren, zählt, was wirklich
  gespeichert ist.
- **Neue Geräte** kommen nur mit einer Liste dazu, die die Identität signiert hat, und nur die des PCs, der gerade wartet (10 Minuten, auch über einen
  Neustart). Entfernte Geräte kommen nie zurück. Ihre Verbindungen enden mit `rejected` (`device.unknown`, `retry`).
- **Sperren** (`device.revoke`) wirkt sofort und ohne Signatur: Das Gerät steht dann in `blocked`, bis eine neue Liste es weglässt.
- **Neue Identität** (`identity.reset`): sofort, wenn kein anderes Gerät der alten Liste in den letzten 30 Tagen da war, sonst nach 24 Stunden.
  So lange kann jedes freigegebene Gerät sie ablehnen und jeder PC, der den Schlüssel der heutigen Identität hat, auch ein gesperrter oder einer
  mit dem Wiederherstellungsschlüssel. Diese Unterschrift gilt auch, wenn die Limits des Kontos aufgebraucht sind; ist zu viel auf einmal
  unterwegs, kommt `rate.changes`, und der Client versucht es gleich noch einmal. Auch gesperrte Geräte zählen als „da gewesen“. Ist das Konto
  beim Ablauf gesperrt, verfällt der Antrag. Ein neuer Antrag ersetzt den alten, deshalb nennt der Server die wartende Identität.
- **Beweis beim Anmelden:** Sind alle Verbindungen des Kontos belegt, bekommt trotzdem einen Platz, wer mit der Anmeldung den Schlüssel der heutigen
  Identität beweist. Dafür endet die älteste Verbindung, die weder das bewiesen noch `device.hello` geschickt hat, mit
  `account.too_many_connections`. Die Anmeldung bei Mojang ersetzt der Beweis nicht.
- **Schlüsselpakete:** Jedes wird genau einmal ausgegeben. Bevor es jemand bekommt, ist gespeichert, dass es weg ist, danach bleibt nur sein
  Hash. Nach einem Absturz geht höchstens eines verloren. Nur das Notfall-Paket (`lastResort`) kommt mehrmals. Ausgegeben werden Pakete 29 Tage lang,
  damit keines beim Empfänger schon abgelaufen ist.
- **Privatsphäre:** Identität und Pakete bekommt, wer dem Spieler schreiben darf. Für alle anderen sieht es aus, als hätte er keine. Freunde, die
  ihn gerade nicht online sehen dürfen, erfahren von neuen Schlüsseln (`identity.changed`) erst, wenn sie es wieder dürfen. PC-Namen,
  letzte Tage und Verbindungen sieht nur das eigene Konto.
- **Gespeichert** (`V8__keys.sql`): Identität mit Liste und Signatur, Geräte (PC, Name, öffentlicher Schlüssel, letzter Tag, gesperrt seit), der
  wartende PC, ein Antrag auf eine neue Identität, die Sicherung (89 Bytes, für den Server unlesbar) und Pakete. Alles steht im Export und geht mit
  dem Konto. Dateien statt Datenbank: `keyrings.json`, `packages.json`.

IDs sind hex, alles andere Base64. `sig` ist immer die Signatur zum Feld daneben.

| Anfrage | Inhalt | Antwort |
|---|---|---|
| `identity.create` | `list`, `sig`, `name` des PCs, `devices`: genau Launcher und Spiel, je `key`, `kind` (`launcher`, `game`), `sig` | |
| `identity.get` | `uuid`, auch die eigene | `identity`: `list`, `sig`, `blocked` (IDs) oder `null` |
| `identity.reset` | wie `identity.create`, Generation + 1 | `due`, wenn es eine Wartezeit gibt |
| `identity.reset.cancel` | `sig` der heutigen Identität (`ResetCancel`), nach `device.hello` nicht nötig | |
| `login` | zusätzlich `e2eeSig`, wenn der Client die Identität hat (`Login`), über `e2ee` aus `challenge`: dieselben Bytes wie `welcome.e2ee.challenge` | |
| `device.hello` | `device`, `sig` | |
| `device.all` | | `pcs`: `pc`, `name`, `state` (`active`, `blocked`, `pending`), `since`, `devices` (`id`, `kind`, `lastActive`) |
| `device.register` | `pc`, `name`, `identity`, `nonce`, `devices` | `expires` |
| `device.list` | `list`, `sig`: die nächste Liste | |
| `device.reject`, `device.revoke` | `pc` | |
| `device.rename` | `pc`, `name` (1 bis 32 Zeichen) | |
| `recovery.put` | `data`, `sig` | |
| `recovery.get` | | `data` oder `null` |
| `keys.publish` | `packages` (0 bis 50, je höchstens 4096 Bytes), `lastResort`; nur mit `device.hello`, alles oder nichts | `count` |
| `keys.claim` | `uuid` | `packages`: je Gerät höchstens eins mit `device`, `data`, `lastResort` |

| Nachricht | Inhalt |
|---|---|
| `welcome.e2ee` | `challenge`, `session`, `identity`, `pending`, `reset` (`due`, `identity`: der wartende Schlüssel) oder `null`, `recovery` (ob es eine Sicherung gibt) |
| `device.changed` | `identity`: die eigene |
| `device.pending` | `pending`: `pc`, `name`, `identity`, `devices` (`key`, `kind`), `nonce`, `expires` oder `null` |
| `identity.reset` | `due`, `identity`: der wartende Schlüssel; fehlen sie, wartet nichts mehr |
| `identity.changed` | `uuid`, `identity` |
| `keys.low` | `count`: weniger als 25 Pakete, auch gleich nach `device.hello` |

Codes: `device.invalid` (Form, Signatur, fremdes Gerät), `device.list_outdated` (Nummer oder Identität ist nicht die nächste), `device.not_signed_in`,
`device.pending_expired`, `device.too_many` (mehr als 4 PCs), `device.unknown`, `identity.exists`, `identity.missing`, `keys.invalid`,
`account.session_ended`. Limits je Konto: 5 neue Anmeldungen eines PCs und 60 Änderungen je Stunde, 20 neue PCs und Identitäten am Tag,
10 falsche Signaturen je Stunde, 10 Abrufe der Sicherung am Tag, 30 Uploads je Stunde, 60 Paketabfragen je Minute und 20 je Stunde für
denselben Spieler.

**Bekannte Grenzen**

- Sperren und der Antrag auf eine neue Identität brauchen nur eine Anmeldung. Wer die Minecraft-Sitzung stiehlt, kann alle PCs sperren und eine
  neue Identität beantragen. Ablehnen kann dann nur noch, wer innerhalb der 24 Stunden den Schlüssel der heutigen Identität benutzt; ein PC, der ihn
  nicht hat, kann es gesperrt nicht und kommt auch nicht hinein, wenn alle Verbindungen belegt sind. Nach dem Ablehnen kann ein neuer Antrag kommen,
  und verbrauchte Limits halten die Anmeldung eines PCs auf, bis die fremde Microsoft-Sitzung beendet ist.
- **Unsichtbar:** Neue Schlüsselpakete nimmt der Server so lange nicht an, und wer den Online-Status nicht sehen darf, bekommt immer das Notfall-Paket. Was trotzdem bleibt,
  steht unter „Grenzen“ in [CHAT.md](social-e2ee/CHAT.md#grenzen).
- Der Server erfährt nicht, wenn jemand einen falschen Freigabecode eintippt. Die Grenze von 5 Versuchen setzt nur der Client.
- `identity.get` nennt immer den heutigen Stand. Wer sehr oft fragt, sieht den Zeitpunkt einer Änderung, auch wenn der Spieler unsichtbar ist.
- `identity.changed` geht nur an Verbindungen, die gerade bestehen. Nach jeder Anmeldung fragt der Client selbst nach.
- Der Server kann eine neue Liste oder Sperre verschweigen. Eine gefälschte erkennen die Clients.
- Den Inhalt der Pakete liest der Server nicht. Ein unbrauchbares fällt erst dem auf, der es bekommt.
- Eine Nachricht hat höchstens 64 KB je Frame: Große Pakete schickt der Client in mehreren Anfragen.
- Limits zählen im Speicher und beginnen nach einem Neustart neu. Nach der Löschung eines Kontos beginnt die Generation wieder bei 1.
- Nichts davon hat jemand Unabhängiges geprüft.

## 7. Tests

- `lumora-social`: Textbereinigung, Adressen (TLS-Pflicht außerhalb des LAN), Konversations-IDs, JSON-Rundreise.
- `DeviceKeysTest`, `LibraryTest`, `KeysViewTest`: Anmelden und Entfernen des Geräts, Nachfüllen, Warnungen, welche Datei geladen werden darf und die
  Texte im Spiel. Sie laufen ohne die native Bibliothek.
- `lumora-social-server`: echter Server und echte Clients über WebSocket, jeder Test zweimal: mit Dateispeicher und
  mit echtem PostgreSQL (`SocialServerPgTest`, eingebettetes PostgreSQL 17). Freunde, Status, Direktnachrichten mit
  Lesebestätigung, Gruppen, Rollen und Rechte, 60 Nachrichten mit Nachladen, Stummschalten, Owner-Übergabe,
  Privatsphäre (Anfragen-Regel, Blockieren, Status-Modi, Unsichtbar), Nachrichten bearbeiten/löschen/suchen,
  Lumora-Badge (Push, Abfrage, Einstellung, Blockieren), Neustart mit gespeicherten Daten, gleiches Konto in Launcher
  und Spiel, geteilte Statuszeilen je Sichtbarkeit, `/health`, Müll-Anfragen, `--dev-auth` nur auf Loopback,
  `X-Real-IP` nur als IP-Literal. Dazu erfundene Konversations-IDs, Bearbeiten nach dem Ende einer Freundschaft,
  Unsichtbar über alle Wege, doppelt gesendete Nachrichten, Sperren, Partys beim Blockieren, Verlauf neuer
  Gruppenmitglieder, vom Schema abgelehnte Zeilen und IDs nach dem Löschen einer Gruppe.
- `HubTest`: der Server mit einer nachgestellten Mojang-Prüfung und einem Speicher, der ausfallen kann (Trennung während der
  Prüfung, Störung bei Mojang, `ok` erst nach dem Speichern, Freundeslimit), und zu jedem Code ein Text.
- `FriendsTest`: Anfragen mit Ende und Wartezeit, Sortierung, Statustext, AFK, „zuletzt online“, Lesebestätigungen nach dem Blockieren,
  ein neuer Name, solange man unsichtbar ist, und wer welche Meldungen sieht.
- `PrivacyTest`, `LimitsTest`, `SanctionTest`, `AccountTest`: wer was sehen und tun darf in allen Kombinationen, geänderte Limits,
  Strafen mit Ende und nach einem Neustart, Export und Löschung (auch mit Neustart mittendrin).
- `DiscoverTest`, `DiscoverPgTest`: Suchen, Vorschläge, Folgen, Aktivitäten, Level und gemeinsame Server in allen Stufen der Privatsphäre, unsichtbar, blockiert und nach einem Neustart.
- `KeyFormatTest`, `DeviceServiceTest`: die gemeinsamen Testwerte aus `social-e2ee/cases.json`, gleichzeitige Listen und Identitäten, eine
  Datenbank, die ausfällt oder deren Antwort verloren geht, PCs und Verbindungen über die REST-Schnittstelle.
- `ChatTest`: der verschlüsselte Direktchat aus Sicht des Servers. `E2eeTalkTest`: zwei echte Geräte über den echten Server, danach die Suche nach Klartext.
- `GroupChatTest`: verschlüsselte Gruppen aus Sicht des Servers, auch mit 100 Spielern.
- `FileTest`, `FrankingTest`: Tickets, Kontingente, Aufräumen, gemeldete Dateien und gefälschte Meldungen. `ChatFilesTest`: der Weg einer Datei aus Sicht des Spiels.
- `ChatsTest`, `DirectChatTest`: Direkt- und Gruppenchat im Spiel, ohne die native Bibliothek.
- Im Spiel: `.t/social-smoke.sh` startet einen Testserver mit Bots. Der Smoke-Test jeder Version schickt eine
  Freundschaftsanfrage. Ist das Konto in einer verschlüsselten Gruppe, sendet er dort eine Nachricht und prüft die Zustellung
  (Ergebnis `social` im Smoke-Bericht).

## 8. Grenzen

- Ein Profil hat keine Webadresse, und niemand prüft die Namen bei anderen Diensten.
- Freunde aus anderen Quellen einlesen geht nicht: Das wären viele Anfragen auf einmal, und eine Liste von Namen verriete dem Server, wen du kennst. Verabredungen zum Spielen gibt es auch nicht.
- Beim Cosmetic einer Aktivität nennt der Launcher keinen Namen, er kennt die Cosmetics nicht.
- Welten mit Freunden: nur mit derselben Minecraft-Version, nur über den Lumora-Server (keine direkte Verbindung), nicht für Spieler ohne Lumora. Startet der Server neu, müssen Gäste neu beitreten.
- Keine Sprachkanäle (dafür LabyVoice).
- Eigene Rollen und Gruppendetails bearbeitet man im Launcher, im Spiel nur ansehen.
- Ohne Mojang-Konto (z. B. Demo-Modus) keine Anmeldung, außer bei einem Testserver mit `--dev-auth`.
