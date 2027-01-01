# Lumora Social im Launcher

Ergänzt [SOCIAL.md](SOCIAL.md). Die Adressen und Codes der REST-API stehen in SOCIAL_API.md.

## Aufbau der Seite

Ein Rahmen: links die Chats, rechts der gewählte Chat, daneben die Infospalte (abschaltbar, erst ab 940 px Breite).

- **Statuspunkt oben links:** Online, Abwesend, Nicht stören, Unsichtbar, darunter „Statustext …“ und „Einstellungen …“ (Konto,
  Profil, Hinweise, Privatsphäre, Geräte, Moderation, Anfragen, Blockierte, neuer Ordner).
- **Chats:** Freunde und Gruppen in einer Liste, der neueste oben. Ohne Auswahl bleibt die rechte Seite leer, denn ein geöffneter Chat gilt als gelesen.
- **„Spieler entdecken“** steht über den Chats: suchen, Vorschläge, Aktivitäten, Folgen und was du teilst.
- **„Freunde“** (Knopf mit dem Plus): hinzufügen über den Namen, dazu offene Anfragen und Einladungen in Gruppen. Die Zahl am Knopf zählt, was auf eine Antwort wartet.
- **Glocke:** der Verlauf der Hinweise und ihre Einstellungen. Die Zahl zählt, was noch nicht gelesen ist, ohne Nachrichten und ohne das, was Freunde gerade tun.
- **Welt beitreten:** Hat ein Freund seine Welt geöffnet, steht das in seiner Zeile, mit Version und Spielerzahl. Der Pfeil daneben, das Rechtsklick-Menü und die Infospalte starten Minecraft in dieser Version. Gibt es sie im Launcher nicht oder läuft Minecraft schon, sagt ein Hinweis, was zu tun ist.
- **Verbindung:** Nur wenn sie fehlt, steht oben eine Anzeige. Ein Klick verbindet neu.

## Mein Social-Konto

Seite „Freunde“, Statuspunkt → „Einstellungen …“. Der Abschnitt ersetzt den Chat, solange er offen
ist. Erst beim Öffnen fragt der Launcher den Server.

- **Übersicht:** Name, Rang, dabei seit, geltende Verwarnungen und Strafen mit Grund und Ende.
- **Export:** erst der Speichern-Dialog, dann die Anfrage (der Server erlaubt fünf je Stunde). Eine vorhandene Datei wird nur durch
  eine vollständige ersetzt.
- **Löschung:** bestätigt durch den eigenen Spielernamen, den Rust noch einmal prüft. Bis zum Termin steht oben auf der Seite ein
  Hinweis mit „Konto behalten“.

Bei einem gesperrten Konto gibt es keine Verbindung zum Chat. Übersicht, Export und Löschung gehen trotzdem.

## Freunde ordnen

- **Abschnitte:** Angeheftet, Favoriten, eigene Ordner, weitere Chats. Jeder Abschnitt lässt sich einklappen. Ohne Ordner, Favoriten und
  Angeheftete bleibt es eine einfache Liste.
- **Sortieren:** mit der Maus ziehen, auch in einen anderen Abschnitt, oder mit `Alt` + `↑`/`↓` auf der ausgewählten Zeile. Ordner
  verschiebt man genauso oder über ihr Menü. `↑`/`↓` allein geht durch die Liste. „Weitere Chats“ und
  die einfache Liste ordnen sich nach der neuesten Nachricht. „Online zuerst“ (Statuspunkt → „Einstellungen …“) übergeht die eigene
  Reihenfolge, ohne sie zu ändern.
- **Suche:** in Namen, Notizen und Tags, nur auf diesem PC.
- **Notiz, Tags, Farbe:** Rechtsklick auf einen Freund oder die Infospalte. Die Farbe kennt der Server, Notiz und Tags nicht.
- Lange Listen zeichnen nur, was zu sehen ist (`components/VirtualList.svelte`).

Ein Freund steht einmal unter Angeheftet oder Favoriten, sonst in jedem seiner Ordner.

## Notizen auf diesem PC

Notizen, Tags und Ordnernamen liegen in `<Launcher-Ordner>/social/<uuid>.json` und verlassen den PC nicht. Launcher und Spiel
teilen sich die Datei nach den Regeln in [social-notes/README.md](social-notes/README.md). Den Ordner nennt der Launcher dem Spiel mit
`-Dlumora.socialDir`.

- Der Notizdialog lässt sich erst bearbeiten, wenn die Datei gelesen ist. Sonst ersetzte der neue Text eine Notiz, die niemand gesehen hat.
- Ein neuer Ordner entsteht auf dem Server erst, wenn sein Name noch in die Datei passt.
- Ein Ordner ohne Namen auf diesem PC heißt „Ordner“ mit seiner Nummer.
- Ist das Konto gelöscht, verschwindet die Datei. Das merkt der Launcher bei der nächsten Verbindung oder in „Mein Social-Konto“. Bekommt er
  keine Antwort mehr, weil ein anderes Konto aktiv ist, löscht er sie 30 Tage nach dem Termin.
- Die Datei steht in keinem Diagnosepaket und ihr Inhalt in keinem Log.

## Status, Privatsphäre, Melden

- **Statustext:** höchstens 80 Zeichen, dazu ein Emoji und eine Dauer. Während einer Stummschaltung lässt er sich nur löschen.
- **Emojis:** Liste und Bilder kommen beim Bauen aus `lumora-core` (`assets/lumora/emoji/emojis.json`, `textures/font/emoji_*.png`), es sind
  dieselben wie im Spiel. Ein unbekannter Name wird weggelassen.
- **Privatsphäre:** je Punkt nur die Stufen, die wirken, dazu Ausnahmen für Freunde und Gruppenmitglieder. Eine Stufe, die der
  Launcher nicht kennt, zeigt er als „Niemand“.
- **Melden:** im Menü eines Freundes oder Gruppenmitglieds. Der Gemeldete erfährt nichts.

## Profil und Hinweise

Was sie können und wer was sieht, steht in [SOCIAL.md](SOCIAL.md) unter „Profile“ und „Hinweise“.

- **Profil eines Freundes:** in der Infospalte, mit Farbe und Muster im Banner. Einen Link in einem Chat oder in der Suche öffnet ein eigenes Fenster, auch bei Spielern, die keine Freunde sind.
- **„Mein Profil“:** Was getippt und nicht gespeichert ist, bleibt, solange der Launcher läuft. „Profil ansehen“ zeigt die eigene Karte.
- **Links:** Rust setzt die Adresse aus Dienst und Namen zusammen (`rules::link`) und öffnet nur sie, nie eine Adresse aus dem Netz.
- **Hinweise auf dem Desktop** kommen nur, wenn das Fenster nicht vorne ist und der Status nicht „Nicht stören“ ist. Einstellungen › Chat › Benachrichtigungen geht vor. Hinweise zum eigenen Konto,
  etwa eine Verwarnung, erscheinen immer, in Ruhezeiten ohne Ton.
- **Töne:** unter Windows Töne des Systems, unter macOS Ping, Glass und Tink.

## Spieler entdecken

Was es kann und wer was sieht, steht in [SOCIAL.md](SOCIAL.md) unter „Entdecken“.

- **Vier Reiter:** Suchen, Aktivitäten, Folgen, Teilen. Der Server wird nur gefragt, wenn du einen Reiter öffnest oder „Aktualisieren“ drückst, nie von allein.
- **„Teilen“** zeigt die drei Stufen `discover`, `follow` und `feed`, die auch unter „Privatsphäre“ stehen, dazu je einen Schalter für jede Art von Aktivität, das Freundschaftslevel und die gemeinsamen Server.
- **Folgen** steht im Fenster mit dem Profil, bei Spielern, die es erlauben.
- **Interessen** wählst du unter „Mein Profil“. In einem anderen Profil sind die gemeinsamen umrandet.
- **„Mit mir vergleichen“** holt nur dein eigenes Profil dazu. Der andere erfährt nichts davon.
- Was der Server schickt, geht durch `model.rs`: Unbekannte Arten, falsche Adressen und Abzeichen fallen weg.

## Direktchat

Verschlüsselt, Regeln und Protokoll: [social-e2ee/CHAT.md](social-e2ee/CHAT.md).

- **Eine Nachricht:** Reaktion, Antworten und „⋯“ erscheinen beim Darüberfahren, dasselbe Menü beim Rechtsklick. Bearbeiten und Löschen für beide nur bei eigenen. Ein Klick auf ein
  Zitat springt zur Nachricht.
- **Der Chat („⋯“ oben):** Suche auf diesem PC, Angeheftetes, Nachrichten melden, archivieren, Verlauf auf diesem PC löschen.
- **Dateien:** mit der Büroklammer, durch Hineinziehen oder Einfügen, höchstens 10 zu je 25 MB. Bilder und GIFs stehen im Chat, ein Klick zeigt sie groß; alles andere lässt sich speichern. Bilder über 10 MB lädt erst ein Klick.
- **Links:** Unter einem Link bietet der Launcher „Vorschau hinzufügen“ an. Nur dann ruft dein Computer die Seite auf. Empfänger laden nichts.
- **Emotes:** Auswahl neben dem Eingabefeld oder `:name:`, darunter 12 eigene von Lumora.
- **Melden:** bis zu 20 Nachrichten auswählen. Der Dialog zeigt genau das, was das Team bekommt.
- **Archiv:** Archivierte Freunde bleiben in der Freundesliste. Gruppen, archivierte Chats und solche mit früheren Freunden stehen in „Archiv und frühere Chats“.
- **Unverschlüsselte Nachrichten** von Freunden mit altem Client meldet eine Leiste über dem Chat. Sie zählen erst als gelesen, wenn man sie dort öffnet. Antworten geht nur verschlüsselt.
- **Hinweise des Systems** nennen nur den Namen, nie den Text.
- Angezeigt werden höchstens 2000 Nachrichten, ältere findet die Suche. Geladen werden sie in Teilen zu 50.
- Die Seite kann nur, was ein Spieler kann (`Write` in `src/social/chats.rs`): Was der Server gesagt haben soll, kann sie dem Kern nicht unterschieben.
- Die Datenbanken bleiben zwischen zwei Schritten offen. Braucht ein anderer Schritt die Dateien (Spielstart, neue Identität), schließt er sie vorher (`files::lock`).

## Gruppen

Ende-zu-Ende-verschlüsselt, samt Name, Beschreibung und Rollen. Regeln und Protokoll: [social-e2ee/GROUPS.md](social-e2ee/GROUPS.md).

- **Erstellen und beitreten:** Knopf oben rechts in der Liste. Name eingeben, Freunde ankreuzen, sie werden sofort eingeladen. Dort steht auch „Mit Code beitreten“. Vor dem Beitritt zeigt der Launcher Name und Mitgliederzahl.
- **Einladen:** nur Freunde. Die Einladung steht unter „Freunde“ und als Nachricht im Direktchat, sie gilt 7 Tage.
- **Links:** höchstens 10, mit Ablauf (bis 30 Tage) und auf Wunsch mit Höchstzahl. Den Code zeigt nur der PC, auf dem der Link erstellt wurde.
- **Rollen:** Besitzer, Admin, Moderator, Mitglied und bis zu 8 eigene. Man vergibt nur Rechte unter den eigenen.
- **Erwähnungen:** `@` und Auswahl. Sie melden sich auch in stummen Gruppen.
- **Alte Gruppen** aus der Zeit vor der Verschlüsselung kann man nur noch lesen, sie heißen „Nicht verschlüsselt“.

## Geräte und Schlüssel

Statuspunkt → „Einstellungen …“ → „Geräte und Schlüssel“. Freiwillig, aber ohne sie gibt es keine neuen
Direktnachrichten. Formate: [social-e2ee/README.md](social-e2ee/README.md), Protokoll: Abschnitt 6 in
[SOCIAL.md](SOCIAL.md).

- **Einrichten:** Dieser PC bekommt eine Identität und zwei Geräte (Launcher, Spiel), danach zeigt der Launcher einen Wiederherstellungsschlüssel und
  fragt drei Teile davon ab. Mit „Später“ bleibt ein Hinweis stehen.
- **Weiterer PC:** mit einem Code, den man auf einem PC mit der Identität eintippt, oder mit dem Wiederherstellungsschlüssel. Ein per Code freigegebener PC
  kann selbst niemanden freigeben. Vor dem Freigeben nennt der Launcher die gesperrten PCs, die dabei endgültig aus der Liste fallen, und unterschreibt
  nur für genau diese. Nach einem Neustart des Launchers lässt sich ein Code nicht noch einmal zeigen, man holt sich einen neuen.
- **Entfernen:** Der Server sperrt den PC sofort, ein PC mit der Identität nimmt ihn dann aus der signierten Liste. Beim gestohlenen PC sagt der
  Launcher dazu, dass erst das Ende der Microsoft-Sitzung ihn sicher aussperrt. Beim verkauften rät er, den PC vorher dort selbst zu entfernen, denn sonst
  bleibt die Identität auf ihm liegen.
- **Ein PC kommt dazu, den dieser hier nicht freigegeben hat:** Der Launcher nennt ihn auf der Hauptseite, bis der Spieler „Das war ich“ sagt. Sonst rät er zum Entfernen,
  zu einer neuen Identität und zu einem neuen Microsoft-Passwort. Verglichen werden die Geräte, nicht die PC-IDs: Die ID eines bekannten PCs kann jeder mit der
  Identität noch einmal vergeben. Was beim ersten Blick auf eine Identität schon da ist, gilt als bekannt. Wer aus der Liste fällt und zurückkommt, ist wieder neu.
- **Dieser PC wurde gesperrt oder entfernt:** Zum Sperren reicht eine Anmeldung, zum Entfernen braucht man die Identität. Hat der PC sie noch, fragt der Launcher
  „Warst du das?“. Er kann eine wartende neue Identität ablehnen und sich mit neuen Geräteschlüsseln zurückholen. Erst „Das war ich“ löscht sie hier.
- **Der Server nennt keine Identität, dieser PC kennt aber eine:** Der Launcher warnt und richtet nur nach einer deutlichen Bestätigung neu ein.
- **Schlüssel nicht lesbar** (beschädigt, Windows-Passwort zurückgesetzt, Profil kopiert): Der PC lässt sich mit Code, Wiederherstellungsschlüssel oder neuer
  Identität neu hinzufügen. Die alten Dateien kommen nach `unreadable`. Ist `identity.bin` noch lesbar, reicht ein Klick für neue Geräteschlüssel.
- **Der Server zeigt eine ersetzte oder veraltete Identität** (`rollback`): Lumora nimmt nichts davon von selbst an. Zu einer hier ersetzten Identität kommt der
  Spieler zurück, wenn ihr Schlüssel noch hier liegt oder er den Wiederherstellungsschlüssel hat. Eine ältere Liste als die bekannte bleibt auch dann abgelehnt. Eine
  neue Identität geht immer, etwa wenn die Datenbank des Servers aus einer älteren Sicherung kommt.
  **Grenze:** Ein PC ohne den privaten Schlüssel kann nicht per Code zu einer ersetzten Identität zurück, weil der Kern dafür den Schlüssel verlangt. Er braucht den
  Wiederherstellungsschlüssel oder eine neue Identität.
- **Nach dem Beitritt mit einem Code** fragt der Launcher „Hast du den Code gerade auf dem anderen PC eingetippt?“. Vorher gilt der PC nicht als fertig: Ein gekaperter
  Server könnte ihm eine fremde Identität zeigen und ihn selbst freigeben. „Nein“ nimmt den PC sofort außer Betrieb, auch wenn der Server widerspricht oder es der
  letzte PC ist, und behält alle Schlüssel: Die Identität von vorher kann die richtige sein.
- **Neue Identität:** sofort oder nach 24 Stunden. Eine, die nicht auf diesem PC entstand, übernimmt der Launcher nie von selbst. Hat eine andere die von
  diesem PC ersetzt, warnt er: Verglichen wird der Schlüssel, den der Server beim wartenden Antrag nennt. Ablehnen wiederholt er nach `rate.changes` bis zu 5-mal.
- **Zeigt der Server für das eigene Konto eine falsche Identität**, entscheidet der eigene Schlüssel: Ein PC mit `identity.bin` kann weiter unterschreiben und
  lehnt die falsche von selbst ab, sobald der Server wieder die eigene zeigt. Ein PC ohne sie fragt dann den Spieler. War die andere die neue Identität von
  diesem PC, die noch in `next/` auf das Ende des Spiels wartet, fragt er ebenfalls.
- **Anmelden:** Liegt die Identität hier, beweist `login` sie mit `e2eeSig`. Sind alle Verbindungen belegt, macht der Server dafür Platz.
- **Freunde:** Sicherheitsnummer in der Infospalte. Nach dem Anmelden fragt der Launcher die Identität aller verglichenen Freunde ab (alle 300 ms einen) und warnt, je Identität einmal. Geänderte Schlüssel gelten erst, wenn der Spieler sie annimmt. Er kann auch
  bei den bekannten bleiben, dann gelten die anderen nie mehr. Veraltete oder falsch signierte lassen sich nicht annehmen.
- **Offene Verbindungen** kommen über die REST-API und lassen sich einzeln beenden.

**Dateien** in `<Launcher-Ordner>/e2ee/<uuid>/`:

| Datei | Inhalt |
|---|---|
| `identity.bin` | privater Schlüssel der Identität, nur auf PCs, die andere freigeben dürfen |
| `keys.bin` | ID des PCs und die Schlüssel der drei Datenbanken |
| `launcher.db`, `game.db`, `trust.db` | Gerät des Launchers, Gerät des Spiels, bekannte Identitäten (SQLCipher) |
| `next/`, `apply/` | vorbereitete und gerade übernommene Dateien |
| `removed` | Dieser PC steht nicht mehr in der signierten Liste |
| `joined` | Per Code beigetreten, die Frage danach ist noch offen |
| `familiar.json` | Geräte der eigenen Listen, die der Spieler kennt, nichts Geheimes |
| `identity.old`, `identity.old2` … | frühere Identitäten, versiegelt |
| `unreadable/` | ersetzte Dateien, die nicht mehr lesbar waren |

- Die `.bin`-Dateien schützt unter Windows DPAPI, unter macOS der Schlüsselbund. Unter **Linux** gibt es beides nicht, dort speichert der Launcher nichts und zeigt
  den Bereich als nicht verfügbar.
- **Erst auf die Platte, dann zum Server.** Neues entsteht in `next/`. Übernommen wird es erst, wenn der Server es zeigt. Nach jeder Anmeldung vergleicht
  `pc::look` beides, so schadet weder ein Absturz noch eine verlorene Antwort.
- **Kein privater Schlüssel einer Identität verschwindet, weil der Server etwas sagt oder verschweigt.** Verliert eine ihren Platz, auch eine zurückgenommene aus `next/`,
  bleibt sie als `identity.old`. Gelöscht wird sie, wenn der Spieler das will, den PC entfernt oder für die jetzige Identität einen Wiederherstellungsschlüssel
  bestätigt. Dort steht dann, dass die frühere mit gelöscht wird. Zeigt der Server so eine Identität, geht der Launcher nie von selbst zu ihr zurück, denn sie kann gestohlen sein.
- Neue Pakete erzeugt der Launcher höchstens einmal je Minute, und er hebt höchstens 1000 private Teile auf.
- Läuft noch ein Spiel, wartet die Übernahme, bis es zu ist.
- Private Schlüssel verlassen Rust nicht. Nur ein neuer Wiederherstellungsschlüssel geht einmal an die Oberfläche. Kopieren und Drucken nur auf Klick, die
  Zwischenablage wird nach einer Minute und beim Beenden geleert, wenn er noch darin ist. Ist sie gerade belegt, versucht der Launcher es weiter. Im Verlauf der
  Zwischenablage von Windows landet er nicht. Auf dem Mac gibt es kein Kopieren, weil Apple die Zwischenablage an andere Geräte weitergibt.
- **Grenze:** Beim Anzeigen und Eintippen läuft dieser Schlüssel als gewöhnlicher Text durch die Oberfläche. Rust löscht seine Kopien, die dort kann niemand gezielt löschen.
- **Spiel:** Der Launcher legt die Bibliothek nach `<Launcher-Ordner>/native/` und nennt sie mit `-Dlumora.e2ee.library` und `-Dlumora.e2ee.sha256`, den Ordner
  mit `-Dlumora.e2ee.dir`. Die Schlüssel von `game.db` und `trust.db` gehen als 85 Bytes über die Standardeingabe (`-Dlumora.e2ee.keys=stdin`),
  nie über Befehlszeile, Umgebung oder Log. Der Schlüssel der Identität geht nie ans Spiel. Hat der Build keine Bibliothek, bekommt das Spiel nur den Ordner genannt und keine Schlüssel.

## Moderation

Der Bereich erscheint nur, wenn das Konto einen Team-Rang hat und die Anmeldung das Recht nennt: `lumora.social.moderate` für Meldungen,
Verwarnung, Stummschaltung, Sperre und Aufheben, `lumora.social.settings` für die Limits. Der Server prüft jede Anfrage erneut.
Eine Meldung zeigt die Nachrichten, die der Meldende ausgewählt hat, samt Dateien. Der Server hat geprüft, dass sie genau so geschrieben wurden.
Limits heißen `social.limit.<Schlüssel>` in den Sprachdateien. Ein Limit ohne Namen, etwa von einem neueren Server, zeigt seinen Schlüssel.

## Technik

| Teil | Ort |
|---|---|
| Reihenfolge und Ordner | `src/social/sort.rs`, `src/social/client.rs` |
| Chat-Liste | `lib/friendList.ts`, `components/social/FriendList.svelte` |
| „Freunde“, „Neuer Gruppenchat“ | `components/social/FriendsDialog.svelte`, `GroupDialog.svelte`, Rahmen `SocialModal.svelte` |
| Notizdatei | `src/social/notes.rs` |
| Moderation | `crates/lumora-builds/src/admin.rs`, `src/social/moderation.rs`, `components/social/SocialModeration.svelte` |
| Privatsphäre | `components/social/SocialPrivacy.svelte` |
| Hinweise: Einstellungen, was Freunde tun, Verlauf | `src/social/alerts.rs`, `src/toast.rs`, `components/social/SocialAlerts.svelte` |
| Entdecken | `components/social/SocialDiscover.svelte`, `PrivacyLevels.svelte` (auch für „Privatsphäre“), Modelle in `src/social/model.rs` |
| Profile | `components/social/SocialProfile.svelte`, `ProfileView.svelte`, `ProfileBanner.svelte`, `PlayerDialog.svelte` |
| Schlüsseldateien, Schritte darauf | `src/e2ee/files.rs`, `src/e2ee/pc.rs` |
| Geräte und Schlüssel über das Protokoll | `src/social/devices.rs`, Befehle in `src/social/device_commands.rs` |
| Direktchat | `src/social/chats.rs`, `components/social/DirectChat.svelte`, `styles/chat.css` (auch für Gruppen) |
| Dateien, Link-Vorschau | `src/social/files.rs`, `src/social/links.rs`, `lib/chatFiles.svelte.ts`, `components/social/ChatFiles.svelte`, `ChatPicture.svelte` |
| Kryptografie | `crates/lumora-e2ee`, für das Spiel `crates/lumora-e2ee-jni` |
| Oberfläche dazu | `lib/devices.ts`, `components/social/SocialDevices.svelte`, `SocialRecovery.svelte`, `SocialSafety.svelte` |
| Anfragen an `/api/v1/me` | `crates/lumora-builds/src/own.rs` (`ReleaseApi::own`) |
| Anmeldung, einmal neu nach 401 | `src/builds.rs` (`own_account`), dieselbe Sitzung wie für Builds |
| Befehle für die Oberfläche | `src/social/account.rs` |
| Oberfläche | `components/social/SocialAccount.svelte`, `SocialDialog.svelte`, `pages/SocialPage.svelte` |

- Das Token bleibt im Speicher. Es gehört zu genau einem Konto: Nach einem Kontowechsel geht keine Anfrage mit der alten Sitzung hinaus.
- Befehle, die etwas ändern, nennen das Konto, für das sie gedacht sind (`me`, `Social::of`). Ist inzwischen ein
  anderes aktiv, passiert nichts. Offene Dialoge und Menüs schließen beim Wechsel.
- Fehlertexte nennen nie den Inhalt einer unlesbaren Antwort. Weiterleitungen folgt der Client nur auf demselben Server.
- Grenzen: Export 64 MB und 10 Minuten, alles andere 1 MB und 45 Sekunden.

## Protokoll

- `hello.caps` ist `["account", "privacy", "friend.meta", "status", "report", "profile", "notify", "discover"]`, dazu `e2ee.keys`, `e2ee.chat`, `e2ee.groups` und `files`, wo der PC Schlüssel sicher speichern kann. Nennt `welcome.caps` einen dieser Namen nicht, blendet der
  Launcher den Bereich aus. Notizen und Suche gehen auch ohne.
- Eine neue Reihenfolge ist sofort zu sehen und wird zurückgenommen, wenn der Server ablehnt. Verschieben ändert die Position
  eines Freundes; erst wenn zwischen zwei Nachbarn kein Platz mehr ist, gehen mit `friend.order` alle neu nummeriert hinaus.
- `welcome.limits`: `message`, `groupName` und `groupDescription` ersetzen die festen Werte (500, 32, 300). Fehlt ein Wert oder ist er
  unsinnig (0, mehr als 4000, 64 oder 2000), gilt der alte.
- `account`: beantragte Löschung und `mutedUntil`. Während einer Stummschaltung steht im Chat statt des Eingabefelds, bis wann sie
  gilt. Sie endet zur angegebenen Zeit von selbst, der Entwurf bleibt erhalten.
- `retryAfter` in Fehlern erscheint als Wartezeit hinter dem Text.

Server ohne diese Felder funktionieren wie bisher.
