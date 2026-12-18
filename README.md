<p align="center">
  <img src="docs/bilder/symbol.svg" width="112" alt="">
</p>

<h1 align="center">LiBurn</h1>

<p align="center">
  <b>CDs und DVDs direkt vom Handy brennen – mit einem USB-Brenner, ohne Root.</b><br>
  Android · offline · ohne Konto · GPL-3.0<br>
  <a href="https://lisoftware.de/liburn/">lisoftware.de/liburn</a>
</p>

<p align="center">
  <a href="https://github.com/veritasX1/LiBurn/releases/download/v0.9.4/LiBurn-0.9.4.apk"><b>⬇ APK herunterladen</b></a> · Android · Version 0.9.4<br>
  <sub>SHA-256 3276df1b571041e0f763b456397e10885bc3fc537ba4fd1a315666e636bb550d</sub><br>
  <sub><a href="https://github.com/veritasX1/LiBurn/releases">alle Versionen</a> · auch auf <a href="https://lisoftware.de/liburn/">lisoftware.de/liburn</a></sub>
</p>

<p align="center">
  <img src="docs/bilder/01-hero.jpg" width="200" alt="LiBurn: Startseite mit Brennen, Sichern und Kopieren">
  <img src="docs/bilder/02-audio.jpg" width="200" alt="Audio-CD">
  <img src="docs/bilder/03-video.jpg" width="200" alt="Video-DVD">
</p>

## Was LiBurn kann

Brenner per USB anstecken, Dateien in den Brennkorb legen, brennen. LiBurn spricht den Brenner selbst über die
normale USB-Schnittstelle von Android an (SCSI-MMC) und braucht dafür keine Sonderrechte.

- **Daten-CD/DVD** mit langen Dateinamen für Windows, Mac und Linux.
- **Audio-CD** mit Titeln und CD-Text aus den Tags, auch direkt aus [LiDio](https://github.com/veritasX1/LiDio).
- **Video-DVD und HD-Disc** aus Camcorder- oder Handy-Clips, mit Kapiteln und Menü.
- **Mit Passwort:** Daten als AES-256-verschlüsseltes 7z-Archiv.
- **Prüfen:** Nach dem Brennen liest LiBurn die Disk zurück und vergleicht.
- **Sichern und kopieren:** eine Disk als ISO aufs Handy holen oder eine Audio-CD kopieren.
- **Camcorder-DVDs:** eigene DVD- und AVCHD-Aufnahmen aufs Handy holen.
- **Retter:** Kratzer? LiBurn überspringt kaputte Stellen und rettet, was noch lesbar ist.
- **Später abschließen:** Disk offen lassen und weiterbrennen, DVD±RW anhängen.
- **Teilen an LiBurn** aus jeder App; der Brennkorb zeigt, wie viel Platz noch frei ist.

## Datenschutz

LiBurn arbeitet nur mit dem Brenner und deinen Dateien. Es gibt keine Internetverbindung, kein Konto und keine Statistik.

## Grundsätze

Alle Li-Apps folgen demselben Kompass:

- **Privatsphäre:** Deine Daten bleiben auf deinem Gerät oder deinem eigenen Server.
- **Kontrolle:** Jede Funktion lässt sich abschalten, nichts geschieht ungefragt.
- **Einfachheit:** Bedienung nach Apples Human Interface Guidelines.
- **Kostenlos für immer:** keine Käufe, keine Abos, keine Werbung, keine Telemetrie.

## Laden

APK unter [Releases](https://github.com/veritasX1/LiBurn/releases) oder auf [lisoftware.de/liburn](https://lisoftware.de/liburn/).
Gebraucht wird ein USB-Brenner und ein Handy mit USB-OTG.

## Aufbau

| Ordner | Inhalt |
|---|---|
| `kern/` | USB Mass Storage (Bulk-Only) und SCSI-MMC: Laufwerk erkennen, Fähigkeiten, Medium, Brennen, Auswerfen, Löschen. Auch in LiDio genutzt |
| `app/` | die App (Kotlin, Jetpack Compose) |
| `werkzeuge/` | Bau-Skripte für die mitgelieferten Programme |

## Bauen

```sh
./gradlew testDebugUnitTest assembleRelease
```

## Lizenz

GNU General Public License, Version 3 ([LICENSE](LICENSE)). Schrift: Inter (SIL Open Font License 1.1).

Mitgelieferte Programme (für Video-DVD und HD-Disc), als `app/src/main/jniLibs/arm64-v8a/lib*.so` gebaut mit
`werkzeuge/ffmpeg-bauen.sh`, `werkzeuge/dvdauthor-bauen.sh` und `werkzeuge/tsmuxer-bauen.sh`:
- FFmpeg 7.1.1 (LGPL 2.1+, nur LGPL-Teile), https://ffmpeg.org
- dvdauthor 0.7.2 (GPL 2+), https://dvdauthor.sourceforge.net
- libxml2 2.13.5 (MIT), statisch in dvdauthor und spumux
- spumux aus dvdauthor 0.7.2 (GPL 2+) mit libpng 1.6.44 (libpng-Lizenz)
- tsMuxeR 2.7.0 (Apache 2.0), https://github.com/justdan96/tsMuxer

---

LiBurn ist ein privates, nichtkommerzielles Projekt von LiSoftware und steht in keiner Verbindung zu Apple Inc. oder Google.
Genannte Namen gehören ihren Inhabern. Es werden keine Grafiken oder Schriften von Apple mitgeliefert.
Alle Bilder zeigen erfundene Beispieldaten.
