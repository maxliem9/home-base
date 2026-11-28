# scripts/

Betriebs-Skripte für die NAS (`setup-env.sh`, `deploy.sh`, `backup.sh`, `restore.sh`) sind in
[docs/DEPLOYMENT.md](../docs/DEPLOYMENT.md) beschrieben. Die übrigen sind Entwickler-/CI-Werkzeuge,
alle aus dem Repo-Root aufzurufen:

| Skript | Zweck |
|---|---|
| `render-icons.mjs` | Rendert alle App-Icon-PNGs (Web/PWA + Android-Legacy-Mipmaps) aus den SVGs in `web/public/`. Nach jeder SVG-Änderung laufen lassen und die PNGs committen. Ziele in `icon-targets.mjs`. |
| `check-icon-pngs.mjs` | CI-Guard (#637): jedes Icon-Ziel existiert mit der deklarierten Kantenlänge. |
| `check-icon-map-parity.mjs` | CI-Guard (#452): Einkaufs-Icon-Maps Web ↔ Android synchron. |
| `check-migration-versions.sh` | CI-Guard (#505): keine doppelt vergebene Flyway-`Vn` (Arbeitsbaum ∪ `origin/main`). Vor jeder neuen Migration lokal laufen lassen. |
| `check-compose-layout.sh` | CI-Guard (#348): Compose-Layout-Falle `fillMax…` neben `weight(1f)`. |
| `next-version.sh` | Berechnet im Release-Job die nächste Version aus dem höchsten `v*`-Tag (#630). |
| `screenshots/` | Reproduzierbare UI-Screenshots (Web + Android), siehe [screenshots/README.md](screenshots/README.md). |
