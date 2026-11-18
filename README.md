# LiBurn

CDs und DVDs am Android-Handy brennen – mit einem USB-Brenner, ohne Root. Board „LiBurn“ (050139e3).

- `kern/` – USB Mass Storage (Bulk-Only) und SCSI-MMC: Laufwerk erkennen, Fähigkeiten, Medium, Auswerfen, Löschen.
  Auch für LiDio Android (Karte 3ea010a2).
- `app/` – die App (Compose, Gestaltung nach `~/Team/LI-GESTALTUNG.md`).

Bauen auf Mike: `~/Team/Claude/m1-bauen.sh LiBurn testDebugUnitTest assembleDebug`.

Schrift: Inter (SIL Open Font License 1.1).
