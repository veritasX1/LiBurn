# LiBurn

CDs und DVDs am Android-Handy brennen – mit einem USB-Brenner, ohne Root. Board „LiBurn“ (050139e3).

- `kern/` – USB Mass Storage (Bulk-Only) und SCSI-MMC: Laufwerk erkennen, Fähigkeiten, Medium, Auswerfen, Löschen.
  Auch für LiDio Android (Karte 3ea010a2).
- `app/` – die App (Compose, Gestaltung nach `~/Team/LI-GESTALTUNG.md`).

Bauen auf Mike: `~/Team/Claude/m1-bauen.sh LiBurn testDebugUnitTest assembleDebug`.

Schrift: Inter (SIL Open Font License 1.1).

Fremde Programme (Karte 98cd85a0, Video-DVD), als `app/src/main/jniLibs/arm64-v8a/lib*.so` gebaut mit
`werkzeuge/ffmpeg-bauen.sh` und `werkzeuge/dvdauthor-bauen.sh` (nicht im Repo, Quellen in `~/LiBurn-nativ/quellen`):
- FFmpeg 7.1.1 (LGPL 2.1+, nur LGPL-Teile, Signatur geprüft), https://ffmpeg.org
- dvdauthor 0.7.2 (GPL 2+), https://dvdauthor.sourceforge.net
- libxml2 2.13.5 (MIT), statisch in dvdauthor und spumux
- spumux aus dvdauthor 0.7.2 (GPL 2+) mit libpng 1.6.44 (libpng-Lizenz), ohne freetype
