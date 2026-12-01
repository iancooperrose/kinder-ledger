# Installing Kinder Ledger on the Synology NAS

> **Superseded by [install-macmini.md](install-macmini.md) (D-108); kept for reference, not maintained.**

The runbook for **this family's NAS**: a Synology Intel/AMD model, DSM 7.2+ with Container Manager. It installs Kinder Ledger from prebuilt images, serves it on **port 8050**, and moves the live data over from the Mac (`loch`). Decisions D-84 to D-97 are in [the decisions file](../context/kinder-ledger-decisions.md), and the work is in [the 1.1.0 plan](../context/kinder-ledger-1.1-plan.md).

> **Status: for v1.1.0.** **Phase 1** is built: the four images (`api`, `ui`, `proxy`, `backup`), the in-image `init`, `restore` and `export-ca` commands, and port 8050. It's tested on the Mac, **not yet on the NAS**, so steps marked *verify on the NAS* are unconfirmed. The images reach GHCR when the first `v*` release tag is pushed (use `KL_VERSION=1.1.0-rc.1` for the first one). Steps marked **(P4)**, **(P6)** etc. still need that later phase. The Mac install in the [README](../README.md) uses the same images.

Placeholders used below:

| Placeholder | Meaning | Example |
|-------------|---------|---------|
| `<owner>` | GitHub user or org that owns the repos | `ian-example` |
| `<nas>` | The NAS's network name | `kinder-nas.local` |
| `<nas-ip>` | The NAS's fixed LAN IP | `10.0.0.50` |
| `<domain>` | The domain bought for the real certificate (P6) | `example.com` → `kinder.example.com` |
| `KL_VERSION` | The release to run | `1.1.0-rc.1`, later `1.1.0` |

All commands run **over SSH on the NAS** unless marked *(Mac)*. DSM needs `sudo` for Docker.

---

## 1. Prepare the NAS (once)

1. **DSM 7.2 or later**: Control Panel › Update & Restore.
2. **Container Manager**: Package Center › install *Container Manager*. It creates the `docker` shared folder.
3. **SSH**: Control Panel › Terminal & SNMP › *Enable SSH service*. Sign in with an administrator account: `ssh <admin>@<nas>`.
4. **Fixed IP**: on the router, reserve `<nas-ip>` for the NAS (DHCP reservation). Certificates and bookmarks depend on it.
5. **Time zone**: Control Panel › Regional Options › *(GMT-05:00) Eastern Time*. The containers also get `TZ` from `.env`.
6. **Memory**: Kinder Ledger needs about 1.5 GB. Check Resource Monitor; 4 GB or more installed is comfortable.
7. **Firewall** (if enabled): Control Panel › Security › Firewall › allow **TCP 8050** from the local network.
8. **Docker check**:

   ```bash
   sudo docker version --format '{{.Server.Version}}'   # 24 or later
   sudo docker compose version                          # v2.20 or later
   ```

## 2. GitHub access (once)

1. **Pulling images**: create a GitHub *fine-grained personal access token* with **`read:packages`** for `<owner>`. Give it a long expiry and put a reminder in the calendar. Then:

   ```bash
   sudo docker login ghcr.io -u <github-user>     # paste the token as the password
   ```

2. **Off-site data repo** (D-88): create a private repo `<owner>/kinder-ledger-data` with no README. Then make a deploy key for it:

   ```bash
   sudo mkdir -p /volume1/docker/kinder-ledger/secrets && cd /volume1/docker/kinder-ledger/secrets
   sudo ssh-keygen -t ed25519 -N "" -C kinder-ledger-nas -f data-repo-key
   sudo sh -c 'ssh-keyscan -t ed25519 github.com > github-known-hosts'
   sudo cat data-repo-key.pub
   ```

   - Add the public key under the repo's **Settings › Deploy keys**, and tick **Allow write access**.
   - Compare the `github.com` key in `github-known-hosts` with GitHub's published SSH fingerprints (docs.github.com › "GitHub's SSH key fingerprints").
   - Then set ownership:

   ```bash
   sudo chown 10001:10001 data-repo-key github-known-hosts && sudo chmod 600 data-repo-key
   ```

## 3. Project folder and configuration

```bash
sudo mkdir -p /volume1/docker/kinder-ledger/{data,caddy}
cd /volume1/docker/kinder-ledger
```

1. **Get `compose.yaml` and `.env.example`** from the GitHub release for `KL_VERSION`. Download them on the Mac and copy them over with File Station or `scp`:

   *(Mac)*
   ```bash
   scp compose.yaml .env.example <admin>@<nas>:/volume1/docker/kinder-ledger/
   ```

2. **Create `.env`**:

   ```bash
   sudo cp .env.example .env && sudo chmod 600 .env
   sudo vi .env
   ```

   Set these values:

   ```dotenv
   GHCR_OWNER=<owner, lowercase>
   KL_VERSION=1.1.0-rc.1
   TZ=America/New_York
   POSTGRES_PASSWORD=<openssl rand -hex 24>
   JWT_SECRET=<openssl rand -base64 48>
   ADMIN_INITIAL_PASSWORD=<8-72 characters, for ian's next sign-in>
   HTTPS_PORT=8050
   TLS_MODE=local
   SITE_ADDRESSES=<nas>, <nas-ip>, localhost
   DEFAULT_SNI=<nas-ip>
   DATA_DIR=./data
   CADDY_DIR=./caddy
   DATA_REPO_REMOTE=git@github.com:<owner>/kinder-ledger-data.git
   DATA_REPO_SSH_KEY=./secrets/data-repo-key
   DATA_REPO_KNOWN_HOSTS=./secrets/github-known-hosts
   ```

   - `GHCR_OWNER` must be lowercase, even if the GitHub account name isn't. A `compose.yaml` taken from a release already has it as the default, but set it anyway.
   - `openssl` is available on DSM. The Mac's `JWT_SECRET` can be reused or replaced; replacing it just signs everyone out.
   - Leave the old Mac-only settings out: `HTTP_PORT` and port 443. DSM uses 80, 443, 5000 and 5001.

3. **Ownership**: the containers run as **uid 10001**.

   ```bash
   sudo chown -R 10001:10001 data caddy
   ```

   Don't change these folders' permissions in File Station afterwards; it can re-apply ACLs that lock uid 10001 out.

   *(verify on the NAS)* Check that no ACL got in the way:

   ```bash
   ls -le data caddy        # a "+" after the permission bits means an ACL is set
   sudo synoacltool -del data && sudo synoacltool -del caddy    # only if "+" showed up
   ```

**Fresh install, no move from the Mac?** Skip section 4. After step 3 here, create the data repo and start:

```bash
sudo docker compose pull
sudo docker compose run --rm --no-deps -T api init --empty            # or: init --seed - < seed.csv
sudo docker compose up -d --wait
sudo docker compose exec proxy export-ca                              # then trust the certificate, as in 4.6
```

## 4. Move the live data from the Mac (D-87)

Do this in one sitting. **The Mac and the NAS must never run the API at the same time**, or allowance would post twice.

1. *(Mac)* Stop posting, then take and commit a final backup:

   ```bash
   cd ~/src/scratch/kinder-ledger
   docker compose stop api ui proxy
   docker compose exec backup /ops/backup.sh --once
   git -C data add backups && git -C data commit -m "final backups before the move to the NAS"
   git -C data log --oneline | head -3                  # note the HEAD commit
   docker compose down                                  # NOT -v: keep the Mac copy until the NAS has run a week
   ```

2. *(Mac)* Copy the data repo, including its `.git`:

   ```bash
   rsync -a data/ <admin>@<nas>:/volume1/docker/kinder-ledger/data/
   ```

3. Fix ownership and check that the history arrived:

   ```bash
   cd /volume1/docker/kinder-ledger
   sudo chown -R 10001:10001 data
   sudo git -C data log --oneline | head -3             # same HEAD as on the Mac
   ```

   If DSM has no `git` (it's in Package Center as *Git Server*), compare the HEAD after step 5 instead: Admin › Status shows it.

4. Start the database only, then restore the final backup into it:

   ```bash
   sudo docker compose pull
   sudo docker compose up -d --wait db
   sudo docker compose run --rm backup restore          # newest data/backups/kinder-ledger-*.sql
   ```

   `restore` refuses if anything else is connected to the database (the API, say) or the database isn't empty (D-77).

5. Start everything:

   ```bash
   sudo docker compose up -d --wait
   sudo docker compose ps                               # api, ui, proxy healthy; db healthy; backup up
   ```

6. Export the certificate (while `TLS_MODE=local`) and trust it on each device:

   ```bash
   sudo docker compose exec proxy export-ca            # prints the fingerprint and steps
   ```

   Use `exec`, not `run --rm`: `run` would start the services the proxy depends on.

   This is a new CA, so devices that trusted the Mac's root need this one too. Phones can fetch it at `https://<nas-ip>:8050/kinder-ledger-ca.crt` after accepting the warning once. Check the fingerprint.

7. **Verify before telling the family:**
   - [ ] `https://<nas>:8050` and `https://<nas-ip>:8050` load without warnings on a device that trusts the new root.
   - [ ] ian signs in with `ADMIN_INITIAL_PASSWORD` and sets a new password.
   - [ ] Dashboard balances equal the Mac's last balances.
   - [ ] Admin › Users shows every user (passwords are reset by the restore, D-58). Admin › Status shows the ledger loaded, the expected row count, and the data-repo HEAD from step 1.
   - [ ] Admin › Status shows no push problems, and `<owner>/kinder-ledger-data` on GitHub shows the history.
   - [ ] Issue single-use passwords to everyone (Admin › Users) and hand them out.

8. Update bookmarks to **`https://<nas>:8050`**. The Mac's `https://loch.local` is gone.

## 5. Daily life on the NAS

```bash
cd /volume1/docker/kinder-ledger
sudo docker compose ps
sudo docker compose logs -f api
sudo docker compose exec backup /ops/backup.sh --once     # a backup now
```

- **Container Manager › Project / Container** shows status, logs and resource use. Use SSH for changes; editing the project in the UI can drop `.env` values.
- Backups land in `data/backups/` at 02:15, are committed at 02:30, and pushed to GitHub straight away.
- **Hyper Backup** is optional, since the data repo is off-site already. If you use it, include `data/`, `caddy/`, `secrets/` and `.env`.

## 6. Upgrading to a new release

```bash
cd /volume1/docker/kinder-ledger
sudo docker compose exec backup /ops/backup.sh --once     # safety copy first
sudo vi .env                                              # KL_VERSION=<new version>
sudo docker compose pull
sudo docker compose up -d --wait
sudo docker compose ps
```

- Database migrations run on API start.
- **Rolling back:** set the previous `KL_VERSION`, then `pull` and `up -d --wait`. If the newer version migrated the database, also do `down` → `up -d --wait db` → `run --rm backup restore` with that safety copy → `up -d --wait`.

## 7. Real certificate (P6, after buying the domain)

1. Buy `<domain>` and move its DNS to Cloudflare (free plan).
2. Create a Cloudflare **API token**: *Edit zone DNS*, for that zone only.
3. In Cloudflare DNS, add an **A record** for `kinder.<domain>` pointing to `<nas-ip>`, with **DNS only** (not proxied).
4. Check that devices resolve it: `nslookup kinder.<domain>` should answer `<nas-ip>`. Some routers drop private IPs from public DNS (rebinding protection). If yours does, add a local DNS entry instead, on the router or in Synology **DNS Server**.
5. Set these in `.env`:

   ```dotenv
   TLS_MODE=cloudflare
   SITE_ADDRESSES=kinder.<domain>
   ACME_EMAIL=<your email>
   CLOUDFLARE_API_TOKEN=<token>
   ```

6. Apply it: `sudo docker compose up -d --wait proxy`, then open **`https://kinder.<domain>:8050`**. It's trusted everywhere with nothing installed. Devices can remove the old local root (optional).

## 8. Retire the Mac (a week after the move)

*(Mac)*
```bash
cd ~/src/scratch/kinder-ledger
docker compose down -v           # removes the Mac's database volume; the NAS and GitHub have everything
```

The Mac stays the development machine. Run builds and tests there, and never point it at the live data again.
