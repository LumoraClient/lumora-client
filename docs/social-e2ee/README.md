# Schlüssel und Geräte: Formate und Regeln

Grundlage für den verschlüsselten Chat ([Plan](../SOCIAL_SYSTEM_PLAN.md), Abschnitt 6): Identitäten, Geräte und KeyPackages. Gruppen, Nachrichten und
das Protokoll des Direktchats stehen in [CHAT.md](CHAT.md), was in Gruppen anders ist, in [GROUPS.md](GROUPS.md). Party-Chats gibt es noch nicht.

Der Kern ist die Rust-Crate `launcher-tauri/src-tauri/crates/lumora-e2ee`. Der Launcher nutzt sie direkt, das Spiel über
`lumora-e2ee-jni` (Klasse `dev.lumora.social.e2ee.Native`). Der Server prüft dieselben Bytes in Java.

`cases.json` enthält feste Testwerte. Rust und Java müssen sie genau so erzeugen und prüfen. `cases.mjs` hat sie unabhängig von beiden
berechnet und macht sie bei Bedarf neu. Alle Schlüssel darin sind Testschlüssel.

## Bausteine

Keine eigene Kryptografie, nur gepflegte Bibliotheken:

| Zweck | Verfahren | Bibliothek |
|---|---|---|
| Signaturen | Ed25519, streng geprüft | `ed25519-dalek` |
| Hash, Ableitung | SHA-256, SHA-512, HKDF-SHA256 (RFC 5869) | `sha2`, `hkdf` |
| Sicherung der Identität | XChaCha20-Poly1305 | `chacha20poly1305` |
| KeyPackages, Gruppen | MLS (RFC 9420), `MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519` | OpenMLS 0.10.0 mit RustCrypto |
| Datenbanken | SQLCipher 4 | `rusqlite`; Windows mit OpenSSL, macOS mit CommonCrypto |

Eine unabhängige Prüfung gab es nur für einen älteren Stand von OpenMLS, ohne Speicher und Krypto-Anbieter. „Unabhängig geprüft“ darf deshalb
nirgends stehen.

## Schreibweise

- Zahlen sind Big Endian: `u8`, `u32`, `u64`. **`u32` ab 2^31 und `u64` ab 2^63 sind ungültig**, weil Java sie negativ läse.
- `·` hängt aneinander. Zeiten sind Millisekunden seit 1970.
- UUID, Geräte-ID und PC-ID haben 16 Bytes, öffentliche Schlüssel 32, Signaturen 64.
- In JSON stehen UUIDs, Geräte- und PC-IDs hex und klein, alles andere in Base64 (Standardalphabet, mit Auffüllung, ohne Umbruch).
- Alles, was nicht genau die beschriebene Form hat, wird abgelehnt. Auch ein Byte zu viel.

`VL(x)` ist die Länge von `x` wie in RFC 9420 Abschnitt 2.1.2 (kürzeste Form), dann `x`:

| Länge | Bytes der Länge |
|---|---|
| bis 63 | 1: `00` + 6 Bit |
| bis 16383 | 2: `01` + 14 Bit |
| darüber | 4: `10` + 30 Bit |

```
form(label, inhalt)     = VL("Lumora 1.0 " + label) · VL(inhalt)
hash(label, inhalt)     = SHA-256(form(label, inhalt))
signiert(label, inhalt) = Ed25519(form(label, inhalt))
```

Das Label nennt den Zweck. Keine Signatur gilt für einen zweiten Zweck und keine für MLS, dort beginnen sie mit `MLS 1.0 `.

**Streng geprüft** heißt: `S` ist kleiner als die Ordnung der Gruppe, Schlüssel und `R` sind kanonisch kodiert und haben keine kleine Ordnung.

## Geräteliste

**Geräte-ID** = erste 16 Bytes von `hash("DeviceId", öffentlicher Schlüssel)`. **PC-ID** = 16 Zufallsbytes.

```
u8  1
16  Konto (UUID)
u32 Generation              zählt die Identitäten des Kontos, beginnt bei 1
32  Identität
u64 Nummer                  zählt die Listen dieser Identität, beginnt bei 1
u64 Zeit
u8  Anzahl                  1 bis 8
Anzahl mal:
  16  Geräte-ID
  16  PC-ID
  u8  Art                   1 Launcher, 2 Spiel
  32  Schlüssel
  u64 seit
```

Signatur: `signiert("DeviceList", Liste)` mit der Identität aus der Liste. Eine Liste hat höchstens 654 Bytes.

Zusätzlich gilt:
- Einträge streng aufsteigend nach Geräte-ID, und die ID passt zum Schlüssel (damit gibt es auch keinen Schlüssel zweimal)
- je PC höchstens ein Gerät jeder Art, höchstens 4 PCs
- Generation und Nummer sind nie 0
- Die nächste Liste derselben Identität hat genau die Nummer + 1. Eine neue Identität erhöht die Generation um 1 und beginnt wieder bei Nummer 1.

Der Client prüft Form und Signatur selbst. Ob es die richtige Identität ist, weiß nur sein eigener Speicher (siehe „Vertrauen“).

## Nachweise

`Challenge` sind 32 Zufallsbytes, die der Server je Verbindung in `welcome` schickt, für `Login` schon mit
`challenge`. Sie gelten bis zum Ende dieser Verbindung.

| Label | Inhalt | Schlüssel | Wofür |
|---|---|---|---|
| `DeviceRegister` | `Konto · PC-ID · u8 Art · Schlüssel · Challenge` | Gerät | Besitz beim Anmelden eines Geräts |
| `DeviceHello` | `Konto · Geräte-ID · Challenge` | Gerät | die Verbindung gehört diesem Gerät |
| `Recovery` | `Konto · u32 Generation · SHA-256(Sicherung) · Challenge` | Identität | Sicherung hochladen |
| `ResetCancel` | `Konto · aktuelle Identität · Challenge` | aktuelle Identität | eine beantragte neue Identität ablehnen |
| `Login` | `Konto · aktuelle Identität · Challenge` | aktuelle Identität | beim Anmelden einen Platz bekommen, auch wenn alle Verbindungen belegt sind |

`ResetCancel` braucht kein angemeldetes Gerät: Wer den Identitätsschlüssel hat, kann eine gestohlene Anmeldung auch von einem gesperrten PC aus abwehren.

## Freigabe eines neuen PCs

```
hash("ApprovalCode", Konto · Identität · PC-ID · Schlüssel Launcher · Schlüssel Spiel · nonce)
```

Die ersten 80 Bit in Crockford-Base32 (`0123456789ABCDEFGHJKMNPQRSTVWXYZ`), angezeigt als `XXXX-XXXX-XXXX-XXXX`. Bei der Eingabe zählen
Groß- und Kleinschreibung, Striche und Leerzeichen nicht, `O` ist `0`, `I` und `L` sind `1`. Verglichen wird in fester Zeit.

**Der Zufall (`nonce`, 32 Bytes) kommt immer vom neuen PC, nie vom Server.** Mit 80 Bit ist der Code nur sicher, solange niemand Werte auf beiden
Seiten wählen kann. Ein gekaperter Server, der das kann, fände mit rund 2^40 Versuchen zwei Schlüsselsätze mit demselben Code und bekäme ein
eigenes Gerät freigegeben. So müsste er genau einen vorgegebenen Code treffen: 2^80.

1. Der neue PC holt die Identität vom Server, legt sie fest und erzeugt **danach** den Zufall (`ApprovalRequest`). Dann meldet er sich an.
2. Er zeigt den Code, berechnet aus seinen eigenen Werten. Ein `nonce`, das der Server zurückschickt, benutzt er nie.
3. Auf einem PC mit der Identität tippt der Spieler den Code ein. Dieser PC rechnet mit **seinem** Konto und **seiner** Identität nach (`PendingPc`) und
   signiert nur bei richtigem Code die nächste Liste. Nach 5 falschen Codes ist die Anfrage tot. Geräte, die der Server gesperrt nennt, fehlen in der neuen
   Liste, das ist endgültig. Der Spieler sieht vorher, welche. Nennt der Server den eigenen PC gesperrt, wird nicht signiert (`invalid`).
4. Der neue PC nimmt nur eine Liste an, die genau diese Identität signiert hat und die genau seine beiden Schlüssel enthält.

Ändert sich die Identität, während der PC wartet, beginnt er mit neuem Zufall von vorn. Eine Anfrage gilt 10 Minuten.

**Bis der Code auf dem alten PC angenommen ist, kann der neue PC nicht prüfen, ob die Identität echt ist, die ihm der Server zeigt.** Ein gekaperter Server könnte ihm eine
fremde zeigen und dazu selbst eine Liste signieren. Der Code passt dann auf dem alten PC nicht. Der neue PC darf deshalb nur als fertig gelten, wenn der Code dort
angenommen wurde, und seine Anzeige muss das sagen.

Ein so freigegebener PC hat die Identität **nicht**. Er kann keine Geräte freigeben, bis dort der Wiederherstellungsschlüssel eingegeben wird.

## Wiederherstellung

Der **Wiederherstellungsschlüssel** sind 32 Zufallsbytes, die nur der Spieler hat. Angezeigt werden sie als Bech32m (BIP 350) mit dem Vorsatz
`lumora`, 65 Zeichen. Leerraum zählt bei der Eingabe nicht, gemischte Groß- und Kleinschreibung ist ungültig.

Die **Sicherung** liegt auf dem Server und hat genau 89 Bytes:

```
u8 1 · 16 Salz · 24 Nonce · 48 Geheimtext

Schlüssel  = HKDF-SHA256(ikm = Wiederherstellungsschlüssel, salt = Salz, info = "Lumora 1.0 Recovery", 32 Bytes)
Geheimtext = XChaCha20-Poly1305(Schlüssel, Nonce, privater Identitätsschlüssel (32 Bytes Seed), aad)
aad        = u8 1 · Konto · u32 Generation · Identität
```

Nach dem Entschlüsseln muss der öffentliche Schlüssel zur erwarteten Identität passen. Es gibt kein langsames Ableiten wie bei Passwörtern, weil der
Schlüssel 256 Bit Zufall ist.

## Sicherheitsnummer

Das Verfahren von Signal („numeric fingerprint“, Version 0), 60 Ziffern. Je Seite:

```
h = SHA-512(0x0000 · Identität · Konto · Identität)
5199 mal: h = SHA-512(h · Identität)
Hälfte = sechs Gruppen aus je 5 Bytes von h, als Zahl modulo 100000, fünfstellig
```

Die kleinere Hälfte steht vorn, deshalb sehen beide Spieler dieselbe Nummer. Die Identität geht hier als 32 Bytes ein (Signal stellt ein Byte für die
Art davor); mit Signals veröffentlichten Werten kommt dessen Ergebnis heraus (`signal` in `cases.json`). Verglichen wird das Konto, nicht das Gerät:
Neue Geräte ändern die Nummer nicht.

## KeyPackages

Die Bytes sind `KeyPackage` aus RFC 9420, ohne `MLSMessage` außen herum, höchstens 4096.

- Suite `0x0001`, Signaturschlüssel = Geräteschlüssel
- `BasicCredential` mit `u8 1 · 16 Konto · 16 Geräte-ID`
- `not_before` = Beginn des Tages (UTC) der Erzeugung minus 24 Stunden (für falsch gehende Uhren), `not_after` = derselbe Beginn plus 30 Tage. Beide sind also auf ganze Tage
  abgerundet, die Spanne ist 31 Tage; mehr wird abgelehnt. Ein spät am Abend erzeugtes Paket gilt nur gut 29 Tage, deshalb gibt der Server jedes höchstens 29 Tage lang
  aus. Ganze Tage, weil jeder, der das Paket bekommt, die Zeiten lesen kann: Die Uhrzeit würde verraten, wann das Gerät da war, auch bei „Unsichtbar“
- je Gerät 50, nachgefüllt unter 25. Dazu ein Notfall-Paket (Erweiterung `last_resort`), das wöchentlich neu gemacht wird
- Der private Teil ist gespeichert, bevor das Paket die Crate verlässt. Er verschwindet bei Benutzung oder Ablauf. Der private Teil eines Notfall-Pakets
  bleibt bis zum Ablauf, weil es mehrmals benutzt werden darf.
- Sind alle Pakete auf einmal abgelaufen, war das Gerät lange aus oder seine Uhr geht weit vor. Dann bleiben die privaten Teile noch 30 Tage, also länger,
  als der Server Pakete ausgibt (29 Tage).

`verify_key_package` prüft ein fremdes Paket: Größe vor dem Lesen, Form, beide Signaturen, Suite, Laufzeit, Credential, und dass der Schlüssel in der
Geräteliste der angenommenen Identität steht. Vom Server gesperrte Geräte (`blocked`) gelten als nicht vorhanden.

## Vertrauen

`trust.db` merkt sich je Konto Identität, Generation, Nummer und Liste. Das eigene Konto steht auch darin, es kommt über denselben Weg hinein.

| Ergebnis | Wann |
|---|---|
| `First` | Konto noch nie gesehen |
| `Same` | dieselbe Liste, oder eine neuere ohne neue Geräte |
| `NewDevices` | neuere Liste derselben Identität mit neuen Geräten. Kommt einmal, dann `Same` |
| `Changed` | eine andere Identität. Bleibt, bis der Spieler sie annimmt oder vergleicht |
| `Back` | die angenommene Identität ist wieder da, nachdem eine andere kam, die niemand angenommen hat. Der Spieler entscheidet: bei der bekannten bleiben (empfohlen) oder die andere annehmen |
| `Rollback` | ältere Generation oder Nummer, eine zweite Liste mit derselben Nummer, oder eine Identität, die schon ersetzt oder abgelehnt wurde. Es ändert sich nichts |

- Eine **unbekannte** Identität ist immer `Changed`, auch mit kleinerer Generation. Wer eine Identität erzeugt, kann jede Generation hineinschreiben, und ein
  gelöschtes Konto beginnt wieder bei 1.
- **Bei der bekannten bleiben** (`Trust::keep`, `trustKeep`): Die neue Identität ist damit für immer abgelehnt, „verglichen“ bleibt. So kann ein kurz gekaperter Server
  die echte Identität eines Kontakts nicht unbrauchbar machen. Von selbst geschieht das nie, denn auch bei `Back` kann der Server gerade der gekaperte sein. Ausnahme ist
  das eigene Konto im Launcher: Dort entscheidet, zu welcher Identität der eigene Schlüssel passt (`Trust::own_list`).
- **Zurück zu einer eigenen Identität** (`Trust::restore`, nur im Launcher und nur für das eigene Konto): Wer den privaten Schlüssel einer ersetzten oder abgelehnten Identität
  noch hat, kann sie wieder zur angenommenen machen. Alle anderen gelten danach als abgelehnt. Eine ältere Liste als die zuletzt bekannte wird auch hier nicht angenommen
  (`not_trusted`). Das geschieht nie von selbst: Sie kann ersetzt worden sein, weil jemand den Schlüssel gestohlen hat.
- Neue Geräte, die während `Back` auftauchen, werden nach dem Entscheiden einmal als `NewDevices` gemeldet.
- Solange eine Identität nicht angenommen ist, gibt `Trust::list` keine Geräte heraus.
- „Verglichen“ setzt nur, wer die Nummer mitschickt, die der Spieler gesehen hat. Hat sich die Identität inzwischen geändert, wird abgelehnt.
- Die Sicherheitsnummer gilt für die neueste bekannte Identität des anderen. Ist die **eigene** Identität geändert und nicht angenommen, gibt es keine.
- Im Spiel lässt sich eine Änderung der eigenen Identität weder annehmen noch ablehnen. Das kann nur der Launcher.
- Hinweise zu `Rollback` dürfen nie dazu drängen, eine neue Identität anzunehmen.

## Dateien auf dem PC

`<Datenordner>/e2ee/<konto-uuid>/`:

| Datei | Inhalt | Wer |
|---|---|---|
| `identity.bin` | Seed der Identität, versiegelt vom System | Launcher |
| `keys.bin` | drei Schlüssel zu 32 Bytes für die Datenbanken, versiegelt | Launcher |
| `launcher.db` | Geräteschlüssel, KeyPackages, Gruppen und Verlauf des Launchers | Launcher, allein |
| `game.db` | dasselbe für das Spiel | wird vom Launcher angelegt, danach das Spiel, allein |
| `trust.db` | gesehene Identitäten | beide gleichzeitig |

- Ist `game.db` noch gesperrt, weil ein altes Spiel gerade endet, wartet die Spielbibliothek bis zu 10 Sekunden. Danach kommt `locked`.
- Jede Datenbank ist mit SQLCipher verschlüsselt, mit fertigem 256-Bit-Schlüssel. Fehlt SQLCipher, wird **keine Datei angefasst**: Fehler `unavailable`.
- `journal_mode=DELETE`, `synchronous=FULL`, `secure_delete=ON`, `foreign_keys=ON`. Jeder Vorgang ist eine Transaktion.
- Beim Anlegen heißt die Datei `<name>.new`, bis sie vollständig ist. `open` legt nie eine an.
- `user_version` ist bei `launcher.db` und `game.db` 2 (eine 1 wird beim Öffnen erweitert), bei `trust.db` 1. Eine höhere wird nicht geöffnet: `newer`, der Build ist zu alt.
- Der falsche Schlüssel und eine beschädigte Datei sehen gleich aus: `corrupt`.

**Schlüssel ins Spiel:** Der Launcher schreibt genau 85 Bytes in die Standardeingabe des Spiels und schließt sie. Nur die native Bibliothek liest sie, einmal:

```
"LE2K" · u8 1 · 16 Konto · 32 Schlüssel game.db · 32 Schlüssel trust.db
```

## Fehler

`unavailable`, `locked`, `newer`, `corrupt`, `invalid`, `not_trusted`, `io`. Es sind feste Codes ohne Inhalt. Nach einem Fehler gilt die Transaktion als nicht geschehen.
Eine Panic in der Bibliothek wird abgefangen (`unavailable`), die Sitzung ist danach geschlossen.

## Grenzen

- Mods und Addons laufen im selben Prozess wie das Spiel, Schadsoftware als derselbe Benutzer. Beide können an die Schlüssel des Spiels kommen. Der Schlüssel der
  Identität ist deshalb nie im Spiel.
- SQLCipher löscht und sperrt seinen Arbeitsspeicher (`cipher_memory_security`). OpenMLS liest und schreibt private Schlüssel aber über gewöhnliche Puffer, die niemand
  löscht. Wer den Speicher des Prozesses oder ein Speicherabbild lesen kann, findet sie dort möglicherweise.
- Der Wiederherstellungsschlüssel läuft beim Anzeigen und Eintippen als gewöhnlicher Text durch die Oberfläche des Launchers (WebView) und ihre Verbindung zu Rust. Dort lässt
  er sich nicht sicher löschen.
- Ein Freund kann erkennen, dass ein Gerät nach „nur noch das Notfall-Paket“ wieder normale Pakete hat, also gerade da war, auch bei „Unsichtbar“.
- „Gelöscht“ gilt in der Datenbank. SSDs und Sicherungen des Systems können alte, verschlüsselte Blöcke behalten.
- Der Server kann eine neue Liste zurückhalten. Der Kontakt merkt das nicht sofort ([PRUEFUNG.md](PRUEFUNG.md), „Schlüsselverzeichnis“).
- Unter Linux gibt ein offener Schlüsselbund seine Schlüssel jedem Programm desselben Benutzers, das danach fragt. Ohne Schlüsselbund gibt es dort keinen verschlüsselten Chat.

## In Phase 4 gelöst

Einzelheiten in [CHAT.md](CHAT.md):

- **Lange liegende Einladungen:** Kann ein Gerät sein Welcome nicht mehr öffnen, meldet es `mls.lost` und wird neu eingeladen. Private Teile werden nicht länger aufgehoben.
- **Unsichtbar und KeyPackages:** Der Server nimmt von einem Unsichtbaren keine neuen Pakete an. Wer seinen Online-Status nicht sehen darf, bekommt immer das Notfall-Paket.
- **Grenze für private Teile:** höchstens 25 normale Pakete eines Geräts in 24 Stunden, danach das Notfall-Paket. So bleiben es weniger als 1000.
- **Mitglieder:** Jedes Blatt wird beim Beitritt und bei jedem Commit gegen die angenommene Geräteliste geprüft. Externe Commits und `SelfRemove` werden abgelehnt.

## Prüfungen

| Wo | Was |
|---|---|
| `e2ee.yml` (Teil von `build.yml`, `macos.yml` und `linux.yml`) | baut die Bibliothek, führt die Tests auf Windows, macOS und Linux aus, benutzt danach jede Funktion aus Java 21 und 25 |
| `mls-vectors.yml` (bei neuer `Cargo.lock` und monatlich) | alle Tests von OpenMLS und die offiziellen Testvektoren der MLS-Arbeitsgruppe, auf Windows und beiden Arten von Mac |
| `audit.yml` (bei jedem Push und wöchentlich) | bekannte Lücken in den Bibliotheken. Ausnahmen stehen mit Grund in `launcher-tauri/src-tauri/.cargo/audit.toml` |

Die Tests der Crate (`src/tests/`) decken jede Regel oben ab, dazu zufällige Eingaben für alle Formate. `crash.rs` beendet einen eigenen Prozess vor jedem einzelnen
Schreibvorgang der Datenbank und prüft, dass danach der alte oder der neue Stand da ist. `leftovers.rs` sucht in der entsperrten Datenbank nach
privaten Schlüsseln, die weg sein müssen, auch nach einem Schlüsselwechsel in einer Gruppe. `courier.rs` lässt mehrere Geräte über einen nachgestellten Server reden, dessen
Verbindungen an jeder Stelle abreißen. `groups.rs` tut dasselbe mit Gruppen.
