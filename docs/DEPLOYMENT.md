# HomeBase — Setup & Deployment Guide

End-to-end walkthrough: run it locally, deploy it on a Synology NAS, expose it
through a FRITZ!Box with HTTPS, and install the Android app on your phone.

Architecture (production):

```
 Phone / Browser ──HTTPS:443──> FRITZ!Box ──forward 443──> Synology NAS
                                                             │
                                          DSM reverse proxy  (terminates TLS,
                                                             │   DSM-managed cert)
                                                             ▼  http://localhost:3000
                                                  ┌────────────────────┐
                                                  │  web (nginx :3000)  │  serves the SPA,
                                                  └─────────┬──────────┘  proxies /api + WS
                                                  /api, /ws →│
                                                       backend:8080
                                                             │
                                                       db (postgres:16)
```

The web app and the Android app talk to the **same** backend at
`https://<your-domain>/api/v1/`. Real-time sync uses WebSockets on the same host.

> **Don't want the NAS on the internet?** [Part 12](#12-alternative-private-access-via-tailscale-no-open-ports) replaces the
> public path (Parts 4, 5 and 7: DSM reverse proxy, Let's Encrypt, FRITZ!Box port
> forwarding) with **Tailscale**: private HTTPS for your own devices only, no open
> ports on the router, no separate VPN.

---

## 0. Prerequisites

- A **Synology NAS**, DSM 7.x, with the **Container Manager** package installed
  (Package Center → Container Manager).
- A **domain name** that will point at your home IP. Easiest options:
  - **Synology DDNS** (e.g. `yourname.synology.me`) — DSM can manage the cert for it, or
  - a **DynDNS** hostname configured in the FRITZ!Box (covered in Part F).
- Admin access to your **FRITZ!Box**.
- A computer with **Android Studio** (or the Android SDK) to build the phone app.
- The backend/web images are pulled from **GHCR** (`ghcr.io/maxliem9/homebase-*`).
  This repo is private, so the packages are private too — you'll need a **GitHub
  Personal Access Token** with the `read:packages` scope for the NAS login in
  Part 2. (Or make the two packages public on GitHub, then no login is needed.)
- Roughly 15–30 minutes.

> **Prebuilt images:** the backend and web images are built by CI and published
> to GitHub Container Registry, so the NAS **pulls** them and never compiles
> anything. You don't need Java, Node, or the app source on the NAS — only
> `docker-compose.yml` and your `.env`.

> **TLS:** Synology DSM's built-in **reverse proxy** terminates HTTPS using a
> DSM-managed certificate (auto-renewed, no container restart needed) and forwards
> to the `web` container, which serves the SPA and proxies `/api` + WebSocket to
> the backend. There is no nginx container in this stack — DSM is the front door.

---

## 1. (Optional) Run it locally first

Good for a smoke test before touching the NAS.

```bash
# 1. Start just the database
docker compose -f docker-compose.dev.yml up -d

# 2. Backend (needs a JDK; uses the Gradle wrapper)
cd backend
DB_URL=jdbc:postgresql://localhost:5432/homebase \
DB_USER=homebase DB_PASSWORD=devpass \
JWT_SECRET=$(openssl rand -hex 32) \
SEED_USERS=max:test1234,partner:test1234 \
./gradlew run
# → http://localhost:8080

# 3. Web (in another terminal)
cd web
npm install
npm run dev
# → http://localhost:5173  (proxies /api to :8080)
```

Log in with one of the `SEED_USERS` you set. When happy, move on.

---

## 2. Put the deployment files on the NAS & log in to GHCR

Because the images are prebuilt and pulled from GHCR, the NAS only needs a few
files — not the whole source tree.

1. In **File Station**, create a folder, e.g. `/docker/homebase`
   (full path `/volume1/docker/homebase`).
2. Copy just **`docker-compose.yml`** and **`.env.example`** into it (plus the
   **`scripts/`** folder if you want the helpers). Copying the whole repo also
   works — the extra files are simply unused.
3. Log Docker in to GHCR so it can pull the private images. SSH into the NAS:
   ```bash
   echo <YOUR_GITHUB_PAT> | sudo docker login ghcr.io -u <your-github-username> --password-stdin
   ```
   Use a token with the `read:packages` scope. (Skip this step if you made the
   packages public.) The login persists, so this is a one-time setup.

---

## 3. Create your `.env`

Copy `.env.example` to `.env` in the project root on the NAS — **`.env.example` is the complete,
commented reference for every variable** (with defaults). Below are just the fields you must set
for a first start; leave everything else at its default unless you have a reason to change it:

```ini
# Database
DB_URL=jdbc:postgresql://db:5432/homebase
DB_USER=homebase
DB_PASSWORD=<a-strong-password>

# JWT — generate with:  openssl rand -hex 32
JWT_SECRET=<64-hex-char-random-string>

# The two fixed users (no self-registration).
# Format: username:password,username2:password2
# Re-seeded on every backend start, so you can change a password here later.
SEED_USERS=max:<password1>,partner:<password2>

# Container timezone — interprets the (in-app) digest time / RECURRING_TIME and the
# CSV-export timestamps. Defaults to Europe/Berlin; change it if your household is elsewhere.
TZ=Europe/Berlin

# Telegram daily digest (optional — leave blank to disable). Bot credentials only;
# the send time is set in-app (Einstellungen → Benachrichtigungen), not here.
TELEGRAM_BOT_TOKEN=
TELEGRAM_CHAT_ID=
```

- `DB_URL` keeps the hostname `db` — that's the compose service name, don't change it.
- Generate the secret on any machine: `openssl rand -hex 32`.
- **Telegram (optional):** create a bot via [@BotFather](https://t.me/BotFather)
  to get `TELEGRAM_BOT_TOKEN`; get your `TELEGRAM_CHAT_ID` by messaging the bot
  and reading `https://api.telegram.org/bot<token>/getUpdates`. The digest fires
  daily at the time set in-app (Einstellungen → Benachrichtigungen, default `20:00`,
  in `TZ`) and is skipped on empty days.
- **In-app settings (no env var):** the household name (sidebar) and the digest time
  are edited in *Einstellungen → Haushalt / Benachrichtigungen* and stored in the
  database (defaults `Mäxchen` / `20:00`). See issue #100.
- **All other variables** — `IMAGE_TAG`, `UPLOAD_DIR` / `MAX_UPLOAD_MB` (note images),
  `DOMAIN` (health check + CORS), `TRUSTED_PROXY_COUNT` (login throttling), `RECURRING_TIME`,
  and the `VAPID_*` web-push keys — carry working defaults and are **documented in full in
  [`.env.example`](../.env.example)**, the single source of truth for env vars. Set them there
  only to change a default.

> **Timezone:** the digest's firing time and "today/tomorrow" boundaries — and the
> time-tracking CSV timestamps — follow the container's `TZ`, which is **preset to
> `Europe/Berlin`** in `docker-compose.yml`. Override it via `TZ` in `.env` only if
> your household is in another zone.

> **Note images:** uploads are stored in the `uploads` Docker volume, wired up
> automatically by `docker-compose.yml` (mounted at `/data/uploads`), so there's
> nothing to configure for a default setup. To change the 10 MB per-image cap,
> set `MAX_UPLOAD_MB` in `.env`. Remember to back up the `uploads` volume — see
> Part 10.

> **Non-root containers:** both images run unprivileged (backend uid 10001, web
> nginx uid 101), so the `uploads` volume has to be writable by uid 10001.
> `scripts/deploy.sh` chowns it on every run — start the stack that way and it just
> works. Any other start path (Container Manager **GUI** or raw `docker compose`)
> skips that step; see the caveat in Part 6.

---

## 4. HTTPS via DSM's reverse proxy

> Using Tailscale instead ([Part 12](#12-alternative-private-access-via-tailscale-no-open-ports))? Skip Parts 4, 5 and 7.

DSM terminates HTTPS for you: it obtains/renews the certificate and forwards the
decrypted traffic to the `web` container. No certificate is mounted into any
container, and **renewals apply automatically — no restarts**. You can set this
up after the stack is running (Part 6), since the proxy targets `localhost:3000`.

**4a. Get a certificate**

1. Make sure your domain reaches the NAS on port 80 — that needs the FRITZ!Box
   port-forward from **Part 7** (do that first, or issue the cert once it's in place).
2. **DSM → Control Panel → Security → Certificate → Add → Add a new certificate
   → Get a certificate from Let's Encrypt.** Enter your domain (e.g.
   `homebase.example.com` or `yourname.synology.me`) and finish the wizard.
   (Issuance needs inbound port 80.)

**4b. Add the reverse-proxy rule**

**DSM → Control Panel → Login Portal → Advanced → Reverse Proxy → Create**
(older DSM: **Application Portal → Reverse Proxy**):

- **Source:** protocol **HTTPS**, hostname **your domain**, port **443**.
- **Destination:** protocol **HTTP**, hostname **localhost**, port **3000**
  (the `web` container's published port).
- Open **Custom Header → Create → WebSocket** (or tick *Enable WebSocket*) — this
  is required for real-time sync.
- Save. Then in **Control Panel → Security → Certificate → Settings**, make sure
  the service for your domain uses the certificate from 4a.

DSM now serves `https://<your-domain>` and renews the cert on its own.

---

## 5. Ports

The app stack binds only **`127.0.0.1:3000`** (the `web` container, reachable
just by the NAS itself) — so there's no container fighting DSM over ports 80/443.
DSM's reverse proxy listens on **443**, which it owns.

If DSM's own Login Portal already uses 443, either move the portal
(**Control Panel → Login Portal**) or pick a different source port for the
reverse-proxy rule and forward that port in Part 7.

> Synology firewall on? Allow the reverse-proxy port (Control Panel → Security →
> Firewall).

---

## 6. Start the stack (Container Manager)

**GUI way:**

1. **Container Manager → Project → Create.**
2. **Project name:** `homebase`. **Path:** the folder from Part 2
   (`/docker/homebase`). It will detect `docker-compose.yml`.
3. Create and start. Container Manager **pulls** the prebuilt images from GHCR
   (under a minute) and starts the three services — nothing is compiled on the NAS.

**CLI way (often more reliable for the first run):** SSH into the NAS:

```bash
cd /volume1/docker/homebase
sudo docker compose pull        # fetch the backend/web images from GHCR
sudo docker compose up -d
sudo docker compose ps          # all services "running"/"healthy"
sudo docker compose logs -f backend
```

Healthy state: `db` healthy, `backend` and `web` up. The backend runs Flyway
migrations automatically on first boot (creates the tables) and seeds the users
from `SEED_USERS`. HTTPS is then served by DSM's reverse proxy (Part 4) — the
stack itself only listens on `localhost:3000`.

> **Non-root & the uploads volume:** both containers run unprivileged (backend uid
> 10001, web nginx uid 101), so the `uploads` volume must be writable by uid 10001.
> `scripts/deploy.sh` (Part 10b) chowns it automatically — but the raw `docker
> compose` commands above and the GUI start do **not**. So if you reuse an older,
> root-owned `uploads` volume without going through the script, the first note-image
> upload fails with `AccessDenied`. Fix it once (the backend also logs a warning at
> startup when `UPLOAD_DIR` isn't writable):
> ```bash
> docker compose run --rm --no-deps --user root --entrypoint chown \
>   backend -R 10001:10001 /data/uploads
> ```

> **Operational invariant — run exactly ONE backend (#557).** The backend is deliberately
> **single-instance**: the WebSocket session registry (`WsSessionManager`), the login throttler
> (`LoginThrottler`, IP buckets) and the schedulers (Digest / Reminder / Recurring) all live in
> **process memory**. A second replica would break **silently** — sync events would reach only the
> sessions on the replica that broadcast them, login throttling would be diluted across instances, and
> digests/reminders would fire twice. So **do not** run `docker compose up --scale backend=N`, add a
> second `backend` service, or put the backend behind a load balancer with more than one upstream.
> `docker-compose.yml` ships one `backend` on purpose. A future scale-out would first have to move the
> WS fan-out to a shared bus (Redis pub/sub or Postgres `LISTEN`/`NOTIFY`), the throttler state into the
> DB, and give the schedulers leader-election. Full rationale: [architecture.md → single-instance](architecture.md#single-instance).

---

## 7. FRITZ!Box: DynDNS + port forwarding

> Using Tailscale instead ([Part 12](#12-alternative-private-access-via-tailscale-no-open-ports))? Skip this part. No port
> forwarding needed.

Goal: a stable hostname that points at your home, with ports 80/443 forwarded to
the NAS. (Menu labels below are the German FRITZ!OS names with English in
parentheses.)

### 7a. A hostname for your changing IP

Pick **one**:

- **Synology DDNS (simplest):** DSM → Control Panel → External Access → DDNS →
  Add → provider *Synology*, hostname `yourname.synology.me`. DSM updates it and
  can issue the Let's Encrypt cert for it (Part 4).
- **FRITZ!Box DynDNS:** **Internet → Freigaben → DynDNS (Internet → Permit Access
  → DynDNS)**. Enable it, pick a provider (e.g. dynv6, No-IP, deSEC), and enter
  the domain, username, password, and update URL from that provider. The
  FRITZ!Box then keeps the record pointed at your current WAN IP.
- **MyFRITZ! (zero-config):** **Internet → MyFRITZ!-Konto** gives you a
  `xxxxx.myfritz.net` hostname. Works, but a custom/Synology domain is tidier for
  certificates.

### 7b. Forward the ports to the NAS

1. **Internet → Freigaben → Portfreigaben (Internet → Permit Access → Port
   Sharing) → Gerät für Freigaben hinzufügen (Add device for sharing).**
2. Select your **NAS** from the device list.
3. Add **two** "new sharing" entries (*Neue Freigabe → Portfreigabe*):
   - **HTTPS:** protocol TCP, external port **443** → NAS port **443**
     (DSM's reverse proxy; use your chosen port if you changed it in Part 5).
   - **HTTP:** protocol TCP, external port **80** → NAS port **80**
     (DSM uses it for Let's Encrypt issuance and renewal).
4. Apply. Keep the NAS on a **fixed local IP** (FRITZ!Box → Heimnetz → Netzwerk →
   the NAS → "Diesem Gerät immer die gleiche IP-Adresse zuweisen").

> Most German ISPs now give a real IPv4. If you're on **DS-Lite / CGNAT**
> (IPv4-only forwarding won't work), enable **IPv6** forwarding too, or ask your
> ISP for a public IPv4 ("Public-IP" option).

---

## 8. Verify

From a device **outside** your home network (e.g. phone on mobile data). With
Tailscale (Part 12): from any device with the Tailscale app connected.

```
https://<your-domain>/api/v1/health      → {"status":"ok"}   (or similar)
https://<your-domain>/                    → the HomeBase login page
```

Log in with a `SEED_USERS` account. Open the web app on two devices and add a
todo — it should appear on both in real time (WebSocket sync).

If the browser warns about the certificate, the reverse-proxy rule or its
assigned certificate (Part 4) doesn't match the domain you're visiting.

---

## 9. Android app

The app ships pointing at a placeholder domain, so you set your domain and build
an installable APK. Two paths — pick one.

### First: point the app at your domain

The URL isn't committed. Put it in the gitignored `android/local.properties` (see
`android/local.properties.example`), with the `/api/v1/` suffix and trailing slash:

```properties
homebase.baseUrl=https://<your-domain>/api/v1/
```

Alternatively, export `HOMEBASE_BASE_URL` in the build environment.

### Path A — Quick (release APK, auto-signed)

Simplest for personal use; no keystore needed. The release build is signed with
the debug key, so it installs as-is:

```bash
cd android
./gradlew assembleRelease
# APK: android/app/build/outputs/apk/release/app-release.apk
```

> Don't use `assembleDebug` for a phone: the debug build is hardwired to
> `http://10.0.2.2:8080/api/v1/` (emulator + local backend) and ignores
> `homebase.baseUrl`.

### Path B — Proper signed release

Smaller, optimized, and what you'd keep installed long-term.

1. Generate a keystore once (keep it safe — you need it for every update):
   ```bash
   keytool -genkey -v -keystore homebase.jks -keyalg RSA -keysize 2048 \
     -validity 10000 -alias homebase
   ```
2. Add a signing config to `android/app/build.gradle.kts` inside `android { }`:
   ```kotlin
   signingConfigs {
       create("release") {
           storeFile = file("/path/to/homebase.jks")
           storePassword = "…"
           keyAlias = "homebase"
           keyPassword = "…"
       }
   }
   buildTypes {
       release {
           signingConfig = signingConfigs.getByName("release")
           // …existing isMinifyEnabled / proguardFiles stay as-is…
       }
   }
   ```
   (R8/ProGuard keep-rules for Retrofit/Moshi are already in
   `app/proguard-rules.pro`.)
3. Build:
   ```bash
   ./gradlew assembleRelease
   # APK: android/app/build/outputs/apk/release/app-release.apk
   ```

> Or skip Gradle entirely: open the project in **Android Studio → Build →
> Generate Signed Bundle / APK → APK**, and let the wizard create the keystore.

### Install on the phone

1. Transfer the `.apk` to the phone (USB, email, cloud, or
   `adb install app-…​.apk`).
2. On the phone, allow **Install unknown apps** for the app you're opening the
   APK from (Settings → Apps → Special access).
3. Tap the APK, install, open, and log in with a `SEED_USERS` account.

To update later, bump the [`VERSION`](../VERSION) file in the repo root (see
[§10a](#10a-versionierung-626-630) — `versionCode`/`versionName` are derived from it),
rebuild, and reinstall (same signing key for Path B).

---

## 10. Day-2 operations

```bash
cd /volume1/docker/homebase

# Update to the latest published images (CI republishes on every merge to main)
sudo docker compose pull && sudo docker compose up -d

# Logs (CLI only — the Container Manager log tab stays empty with the json-file driver, see below)
sudo docker compose logs -f backend

# (Cert renewals need no action — DSM's reverse proxy applies them automatically.)

# Back up the database (todos, notes, recipes, … live in the pgdata volume)
sudo docker compose exec db pg_dump -U "$DB_USER" homebase > homebase-$(date +%F).sql

# Back up uploaded note images — these live in the `uploads` volume, NOT in the
# SQL dump above. (Volume name is <project>_uploads; check with `docker volume ls`.)
sudo docker run --rm -v homebase_uploads:/data -v "$PWD":/backup alpine \
  tar czf /backup/homebase-uploads-$(date +%F).tar.gz -C /data .
```

> **Logs are CLI-only (#649):** `docker-compose.yml` sets the `json-file` log driver (rotated,
> 3 × 10 MB) for every service instead of Synology's `db` driver, to cut disk I/O. As a result the
> **Container Manager log tab stays empty** — by design. Read logs over SSH with
> `sudo docker compose logs -f backend` (or `web`/`db`). The nginx access log only records 4xx/5xx.

Two Docker volumes hold all persistent state and survive restarts/rebuilds:
- **`pgdata`** — the Postgres database (todos, notes, recipes, time entries, …).
- **`uploads`** — the original note image files (added with the "Bilder in
  Notizen" feature). These are **not** part of the `pg_dump`, so back this volume
  up separately (command above) or you'll lose all note images on a rebuild.

Don't delete either volume unless you intend to wipe that data.

---

## 10a. Versionierung (#626, #630)

Die Datei [`VERSION`](../VERSION) im Repo-Root ist die **einzige** Quelle der Produktversion —
Backend, Web und Android lesen sie beim Bauen.

**Du musst sie nicht selbst pflegen: jeder Merge auf `main` bumpt sie automatisch** (#630). Der
`release`-Job in [`ci.yml`](../.github/workflows/ci.yml) schreibt die neue Zahl nach `VERSION` (und
ins `version`-Feld von `web/package.json`), committet sie als `chore(release): vX.Y.Z [skip ci]`
und setzt den Git-Tag `vX.Y.Z`. Er läuft erst, wenn alle Test-/Build-Jobs dieses Merges grün sind —
getaggt wird nur ein Stand, der auch gebaut und nach GHCR veröffentlicht wurde.

Wie groß der Bump ausfällt, entscheidet der **Titel des gemergten Commits** (bei Squash-Merge also
der PR-Titel) nach Conventional Commits:

| Commit-Titel | Bump | Beispiel |
|---|---|---|
| `feat!: …`, `feat(x)!: …` oder `BREAKING CHANGE` im Body | major | 1.2.3 → **2**.0.0 |
| `feat: …`, `feat(scope): …` | minor | 1.2.3 → 1.**3**.0 |
| alles andere (`fix`, `chore`, `docs`, `refactor`, `test`, …) | patch | 1.2.3 → 1.2.**4** |

Die Logik steckt in [`scripts/next-version.sh`](../scripts/next-version.sh) und lässt sich lokal
trocken durchspielen:

```bash
COMMIT_MESSAGE="feat: neues Ding" bash scripts/next-version.sh
```

**Von Hand übersteuern** geht weiterhin: steht in `VERSION` beim Merge bereits eine **höhere**
Version als der letzte Tag, gilt diese unverändert (kein Bump obendrauf). So schneidest du bewusst
eine `2.0.0`, ohne auf den Commit-Titel angewiesen zu sein — der Ein-Zeilen-Commit im PR reicht:

```bash
echo "2.0.0" > VERSION
```

Basis für den automatischen Bump ist immer der höchste vorhandene `v*`-Tag, **nicht** der Stand der
Datei. Ein versehentliches Herunterschreiben von `VERSION` kann eine Release also nicht rückwärts
laufen lassen.

Was aus der Version automatisch folgt:

| Komponente | Wie sie die Version bekommt | Wo sie sichtbar ist |
|---|---|---|
| Backend | Gradle backt `version.properties` ins Jar (`AppVersion`) | erste Log-Zeile beim Start, `GET /api/v1/version` (mit JWT) |
| Web | Vite setzt die Version zur Build-Zeit ins Bundle | Einstellungen → **Über** (dort auch die Backend-Version) |
| Android | `versionName` aus `VERSION`, `versionCode` = `major*10000 + minor*100 + patch` | Einstellungen, letzte Zeile („App … / Server …") |

Der **Commit-Kurz-SHA** steht in Klammern hinter der Version. Er kommt lokal aus dem Checkout,
in CI aus dem Build-Arg `GIT_SHA` — die Docker-Build-Contexts sind `./backend` bzw. `./web`, dort
liegt die `VERSION`-Datei nicht, deshalb reicht der Docker-Job Version und SHA als Build-Args
durch. Ein Build ganz ohne Git und ohne Build-Args meldet sich als `0.0.0-dev`; das ist der
Normalfall bei `./gradlew run` aus einem Tarball, kein Fehler.

Die GHCR-Images tragen neben `latest` und `<sha>` auch das **Versions-Tag** (`…/homebase-backend:1.2.0`).
Ein gezielter Rollback braucht also keine SHA-Recherche mehr — in `docker-compose.yml` das Tag
eintragen und `scripts/deploy.sh` laufen lassen.

Zwei Nebensachen beim Bumpen:
- `web/package.json` hat ein eigenes `version`-Feld — es wird **nicht** ausgewertet (npm-Pflichtfeld);
  der `release`-Job zieht es automatisch mit, damit die beiden nicht auseinanderlaufen.
- Der `versionCode` von Android muss monoton wachsen: eine Version **kleiner** als die installierte
  lässt sich auf dem Handy nicht drüber installieren (Semver rückwärts also nur mit Neuinstallation).
  Der automatische Bump geht immer aufwärts, das ist also nur bei manueller Übersteuerung relevant.

---

## 10b. Helper scripts

The scripts in [`scripts/`](../scripts) take the repetitive bits off your hands.
Run them from the project folder; on the NAS prefix with `sudo` if Docker needs it.

| Script | What it does |
|---|---|
| `scripts/setup-env.sh` | Creates `.env` — random `JWT_SECRET`/`DB_PASSWORD`, prompts for the two login passwords (blank ⇒ generated & printed). Won't overwrite an existing `.env` without `--force`. |
| `scripts/deploy.sh` | `docker compose pull && up -d` + status, and chowns the `uploads` volume to the non-root backend (uid 10001) — first start and every later update. |
| `scripts/backup.sh [dir]` | Dumps the database **and** tars the `uploads` volume (note images) into `./backups/` (or `[dir]`). |
| `scripts/restore.sh <db.sql> <uploads.tar.gz>` | Restores a backup — **destructive**, asks for confirmation. |

Typical first run on the NAS:

```bash
cd /volume1/docker/homebase
./scripts/setup-env.sh                  # create .env (Part 3)
sudo docker login ghcr.io -u <user>     # one-time, for the private images (Part 2)
sudo ./scripts/deploy.sh                # pull + start (Part 6)
```

Point a weekly **DSM → Control Panel → Task Scheduler** job at `scripts/backup.sh`
to keep snapshots of both the database and the note images.

---

## 11. Troubleshooting

| Symptom | Likely cause / fix |
|---|---|
| `docker compose pull` fails with `unauthorized` / `denied` | NAS not logged in to GHCR (Part 2), PAT missing the `read:packages` scope, or the package is private and not yours. Re-run `docker login ghcr.io`, or make the packages public. |
| Pull fails with `manifest unknown` / `not found` | CI hasn't published the images yet — merge to `main` once so the `docker` job runs — or `IMAGE_TAG` in `.env` points at a tag that doesn't exist. |
| `docker login ghcr.io` keeps rejecting the password (`sudo: N incorrect password attempts`) | That `Password:` prompt is **`sudo`** asking for your **NAS account password**, not Docker asking for the token. Type the account password there; the GHCR token is fed in separately through the pipe (`--password-stdin`) and is never typed at a prompt. The account must be in DSM's **administrators** group for `sudo` to work at all. |
| `deploy.sh` finishes but `docker compose ps` shows nothing running | The script is `set -euo pipefail`, so it aborts on the first error: a failed `docker compose pull` (not logged in to GHCR — Part 2) or a missing `.env` stops it **before** `up -d` ever runs. Fix that cause, then re-run `sudo ./scripts/deploy.sh`. |
| DSM shows **502 / 503 Bad Gateway** | The reverse-proxy destination is wrong or `web` isn't up. Confirm the rule points at `localhost:3000` and `docker compose ps` shows `web` running. |
| Browser cert warning / `ERR_CERT` | The reverse-proxy rule's domain ≠ the domain you visit, or it isn't using the Let's Encrypt cert (Part 4). |
| Cert is still `CN=synology` (self-signed) after issuing Let's Encrypt | Issuing isn't enough — **assign** it in **Control Panel → Security → Certificate → Settings** for your domain / reverse-proxy service. DSM serves whatever cert is mapped to the SNI hostname; unmapped ⇒ the default self-signed one. Check with `openssl s_client -connect <domain>:443 -servername <domain> 2>/dev/null \| openssl x509 -noout -issuer`. |
| Visiting the domain redirects to DSM itself (`:5000` over HTTP, `:5001` over HTTPS) | No reverse-proxy rule matches that hostname, so DSM's default vhost bounces you to its own UI. Create the rule with **Source hostname = your exact domain** (Part 4b) — a typo or a leftover old hostname won't match. Also confirm DSM's own Login Portal isn't sitting on 443 (Part 5). |
| Site loads but login fails | `SEED_USERS` not set, or password mismatch. Check `docker compose logs backend` for the seeding line; fix `.env` and `up -d`. |
| Works at home, not outside | Port forwarding missing/wrong, or **DS-Lite/CGNAT** (Part 7b note). Test the health URL on mobile data. |
| Real-time sync not updating | WebSocket not enabled on the DSM reverse-proxy rule — add the **WebSocket** custom header (Part 4b) — and confirm you're on HTTPS. |
| Android app can't connect | `homebase.baseUrl` not set (app still uses the placeholder), missing `/api/v1/` suffix, or you installed an `assembleDebug` APK (hardwired to the emulator, Part 9). |
| Telegram digest never arrives | `TELEGRAM_BOT_TOKEN`/`TELEGRAM_CHAT_ID` empty, wrong chat id, or nothing to report that day (empty digests are skipped by design). |
| Note image upload fails / HTTP 413 | Image exceeds `MAX_UPLOAD_MB` (default 10 MB); or the DSM reverse proxy caps the request body — raise it in the rule's advanced settings (the `web` container itself already allows 12 MB). |
| Note image upload fails with `AccessDenied` / permission denied | The `uploads` volume is root-owned but the backend runs as uid 10001. Use `scripts/deploy.sh` (it chowns automatically) or run the one-time `chown -R 10001:10001` from Part 6. Backend startup logs warn when `UPLOAD_DIR` isn't writable. |
| Note images vanish after a rebuild | The `uploads` volume wasn't backed up/restored — images live there, not in the SQL dump (Part 10). |

---

## 12. Alternative: private access via Tailscale (no open ports)

Use this instead of Parts 4, 5 and 7 if the NAS should **not** be reachable from
the internet. [Tailscale](https://tailscale.com) puts the NAS and your phones and
laptops into a private WireGuard network (a "tailnet"). Your devices reach
HomeBase over HTTPS with a real, auto-renewed certificate. The FRITZ!Box needs
**no port forwarding, no DynDNS and no VPN**: Tailscale traverses NAT on its own
and falls back to its relay servers when a direct connection isn't possible.

```
 Phone / Browser ──Tailscale (WireGuard)──> Synology NAS
   (tailnet member)                            │
                               tailscale serve  (terminates TLS on :443,
                                               │   cert for <nas>.<tailnet>.ts.net)
                                               ▼  http://localhost:3000
                                       web (nginx :3000) → backend:8080 → db
```

Nothing in the repo changes. Only `.env`, one command on the NAS, and the
Android `BASE_URL` differ from the public setup.

### 12a. Tailscale on the NAS

1. **DSM → Package Center** → install **Tailscale** → open it and sign in (this
   creates your tailnet on first use).
2. In the [Tailscale admin console](https://login.tailscale.com/admin):
   - **DNS** tab → enable **MagicDNS** and **HTTPS Certificates**.
   - **Machines** → the NAS → **⋯ → Disable key expiry**. Otherwise the NAS drops
     out of the tailnet after 180 days, and with no other way in you can only
     fix that from home.
3. Note the NAS's MagicDNS name, e.g. `nas-name.tail1234.ts.net`. This is your new
   `<your-domain>` everywhere below.

### 12b. Serve HomeBase over HTTPS

SSH into the NAS and run once:

```bash
sudo tailscale serve --bg --https=443 http://localhost:3000
```

This fetches the certificate (and renews it automatically), listens on the NAS's
tailnet address only, and proxies to the `web` container, **WebSockets included**.
`--bg` makes the config persistent across reboots. Check it with
`sudo tailscale serve status`. If the command first prints a link to enable Serve
for your tailnet, open it, approve, and run the command again.

> Enabling HTTPS certificates puts the machine and tailnet name
> (`nas-name.tail1234.ts.net`) into public Certificate Transparency logs. The
> hostname becomes public, but the service is still unreachable from outside the
> tailnet. Pick a neutral machine name if that bothers you.

> If 443 is reported as busy (DSM's own web server), serve on another port, e.g.
> `--https=8443`, and append `:8443` to the hostname in `DOMAIN` and in the Android
> `BASE_URL` below.

The DSM reverse-proxy rule and the Let's Encrypt certificate from Part 4 aren't
used anymore. Delete them, along with the FRITZ!Box port forwards and DynDNS
entry from Part 7.

### 12c. `.env`

```ini
# MagicDNS name of the NAS. Pins the CORS origin to https://<DOMAIN>, so the web
# app's writes fail with 403 until this matches the address in the browser.
DOMAIN=nas-name.tail1234.ts.net

# tailscale serve + nginx = 2 hops, same as the DSM chain. Keep 2.
TRUSTED_PROXY_COUNT=2
```

If both of you get login-throttled at the same time, `tailscale serve` isn't
passing the device IP in `X-Forwarded-For`, so all logins share one throttle
bucket. Lowering the value doesn't help: 1 would pick nginx's Docker-gateway
peer, which is shared too. On a private tailnet that's tolerable; just wait out
the lockout.

Restart with `sudo ./scripts/deploy.sh` (or `docker compose up -d`).

> **Set `HEALTH_URL=http://localhost:3000/api/v1/health` in `.env`.** Otherwise
> `deploy.sh` curls `https://<DOMAIN>/…` **from the NAS** and ends with "health check
> FAILED": by default the Synology Tailscale package runs in userspace-networking mode,
> so the NAS's own processes can't reach its tailnet address (the containers are fine;
> `up -d` already ran). `HEALTH_URL` replaces only the health-check target — `DOMAIN`
> keeps pinning CORS, so don't blank it.

### 12d. Clients

- **Every device** (phones, laptops) installs the **Tailscale** app and signs in
  to the same tailnet. Without it connected, HomeBase is unreachable.
- **Web:** open `https://nas-name.tail1234.ts.net`. Web Push keeps working (it
  only needs HTTPS). Moving from an old public domain is a **new origin**, though:
  log in again on every device and re-enable push in the settings. Subscriptions
  for the old origin stay unused in the DB.
- **Android:** build a new APK pointing at the new hostname (Part 9). In
  `android/local.properties`:

  ```properties
  homebase.baseUrl=https://nas-name.tail1234.ts.net/api/v1/
  ```

  then `./gradlew assembleRelease` and install it over the old app. It's a
  public Let's Encrypt certificate, so `network_security_config.xml` stays as it is.
- Outgoing integrations (Telegram digest, Web Push delivery) are unaffected. They
  only make outbound connections.

### 12e. Optional: replace your router VPN too

Tailscale already is a VPN, so the FRITZ!Box VPN can go if HomeBase was its only
use. Two NAS settings cover what it used to do (approve each in the admin console
afterwards):

```bash
# reach the rest of the home LAN (FRITZ!Box UI, printer, …) over Tailscale
sudo tailscale set --advertise-routes=192.168.178.0/24   # your LAN subnet
# route a phone's internet traffic through home (e.g. on public Wi-Fi)
sudo tailscale set --advertise-exit-node
```

> **Single point of entry:** with no router VPN, the NAS is the only way in. If it
> (or its Tailscale) is down, nothing at home is reachable remotely. Keep the
> FRITZ!Box VPN configured but unused if you want a fallback.

### 12f. Troubleshooting

| Symptom | Likely cause / fix |
|---|---|
| Hostname doesn't resolve / times out | Tailscale app not connected on that device, or MagicDNS off (12a). |
| Resolves on the laptop, not on Android | Android **Private DNS** set to a custom provider bypasses MagicDNS. Set it to *Automatic* or *Off* (Settings → Network → Private DNS). |
| Browser cert warning on the `ts.net` name | **HTTPS Certificates** not enabled in the admin console (12a); re-run the `serve` command after enabling. |
| Web app loads, but saving anything returns 403 | `DOMAIN` in `.env` doesn't match the browser's address (incl. a non-443 port), so CORS rejects the origin (12c). |
| NAS suddenly unreachable after months | Key expiry wasn't disabled for the NAS (12a). Re-authenticate it from home. |
