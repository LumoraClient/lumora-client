# Lokale Notizen: gemeinsame Datei von Launcher und Spiel

Notizen und Tags zu Freunden und die Namen von Ordnern verlassen diesen PC nicht. Launcher (Rust) und Spiel (`dev.lumora.social.LocalNotes`)
teilen sich je Konto eine Datei. Beide Seiten halten sich an diese Regeln und prüfen sich mit [cases.json](cases.json).

## Ort

`<Launcher-Ordner>/social/<uuid>.json`, die UUID des eigenen Kontos ohne Striche und klein. Der Launcher nennt dem Spiel den Ordner `social` mit
`-Dlumora.socialDir`. Ohne die Angabe nimmt das Spiel den Ordner `social` neben `lumora.diagnosticsDir`, ohne Launcher `config/lumora/social`.
Die Datei gehört in kein Diagnosepaket und ihr Inhalt in kein Log.

## Inhalt

```json
{"schema":1,"friends":{"<uuid>":{"note":"…","tags":["…"]}},"folders":{"<id>":{"name":"…"}}}
```

- Unbekannte Felder bleiben auf jeder Ebene erhalten. Schlüssel, die keine UUID oder keine positive Ordner-ID sind, werden überlesen und bleiben stehen.
- `schema` größer als 1 (oder keine Zahl) und Dateien über 1 MB: lesen, soweit möglich, aber nie schreiben.
- Notiz höchstens 500 Zeichen (Codepoints) mit Zeilenumbrüchen, 10 Tags zu 24 Zeichen ohne Doppelte (Groß- und Kleinschreibung egal), Ordnername 32 Zeichen.
  Beide Seiten bereinigen beim Lesen und beim Schreiben wie `Rules.clean`. Was zu lang ist, wird gekürzt gezeigt; geschrieben wird nur ein geändertes Feld.
- Ein leerer Wert entfernt das Feld. Bleibt in einem Eintrag kein Feld übrig, verschwindet der Eintrag.
- Ist `friends`, `folders` oder ein Eintrag kein Objekt, gilt er als leer und wird erst ersetzt, wenn dort etwas geschrieben wird.
- UTF-8. Eine Byte-Order-Mark am Anfang wird überlesen.

## Schreiben

1. Sperrdatei `<uuid>.json.lock` exklusiv anlegen (`create_new`), Inhalt ist ein eigener Zufallswert. Gibt es sie schon: alle 25 ms erneut, höchstens 2 s.
   Weicht ihre Änderungszeit mehr als 10 s von jetzt ab, ist sie verwaist: ihren Inhalt merken, auf einen eindeutigen Namen (`<uuid>.json.<zufall>.tmp`)
   umbenennen, vergleichen, löschen und neu versuchen. Steht nach dem Umbenennen ein anderer Wert darin, war jemand schneller: zurückbenennen und weiter warten.
2. Liegen gebliebene `<uuid>.json.*.tmp` löschen.
3. Die Datei **neu lesen** und nur die eigenen Änderungen anwenden, Feld für Feld. Ändert sich nichts, wird nicht geschrieben.
   Ist die Datei kein JSON-Objekt, erst nach `<uuid>.json.corrupt-<Millisekunden>` umbenennen und leer beginnen. Das geht nur mit der Sperre.
4. In eine eindeutig benannte `<uuid>.json.<zufall>.tmp` schreiben, auf die Platte zwingen, prüfen, dass in der Sperrdatei noch der eigene Wert steht, dann
   über die Datei umbenennen.
5. Die Sperrdatei löschen, wenn noch der eigene Wert darin steht.

Würde die Datei größer als 1 MB, wird die Änderung abgelehnt und der Spieler erfährt es. Sie wartet nicht.

Klappt die Sperre nicht, bleibt die Änderung im Speicher und wird später erneut versucht. Ohne Sperre schreibt niemand. Fremde Änderungen erkennt man an
Änderungszeit und Größe. Sperren des Betriebssystems benutzen wir nicht, weil Java und Rust sie nicht überall gegenseitig sehen.

## Löschen

Notizen überleben das Ende einer Freundschaft. Wird das Konto gelöscht, verschwindet mit der Sperre auch die Datei samt `.corrupt-*` auf diesem PC.

## Beispiele

Jeder Fall in `cases.json`:

| Feld | Bedeutung |
|---|---|
| `before` | Datei vorher als Text; fehlt es, gibt es keine Datei |
| `changes` | `{"friend":uuid,"note":…}`, `{"friend":uuid,"tags":[…]}` oder `{"folder":id,"name":…}`, nacheinander, dann einmal schreiben |
| `result` | `ok` oder `read_only` |
| `after` | Datei danach als JSON, verglichen wird der Wert, nicht der Text; fehlt es, ist `before` unverändert oder es gibt keine Datei |
| `corrupt` | `true`, wenn eine Datei `.corrupt-*` mit dem Text aus `before` entstehen muss |
| `view` | was die Oberfläche danach zeigt (auch nicht geschriebene Änderungen) |
