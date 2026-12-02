# Chaos List — work items for Ian

This is the running list of what **you** need to do, in order, with exact steps. Claude updates it as work lands.

**Legend:**
- `[ ]` to do, `[x]` done, `[~]` in progress.
- **(You)** means only you can do it: accounts, hardware, secrets.
- **(Claude)** means Claude does it once you say go.
- **Tell Claude** marks where Claude needs an answer back.

Background: the v1.1.0 plan is `context/kinder-ledger-1.1-plan.md`; decisions are in `context/kinder-ledger-decisions.md`, up to D-110. The server is an **Intel Mac mini running Ubuntu Server + Docker Compose** (D-108). Its runbook is `docs/install-macmini.md`, and §-numbers below refer to it.

---

## Now

### 1. GitHub code repository (P-1)
- [ ] **(You)** On github.com: New repository, name `kinder-ledger`, **Private**, with **no** README, .gitignore or license (the repo must be empty).
- [ ] **Tell Claude** the repo URL, e.g. `git@github.com:<owner>/kinder-ledger.git`. Also say whether your GitHub login is a personal account or an org; image names use it, lowercased.
- [ ] **(Claude)** Push the history. It's safe to push: `.env`, `data/`, `certs/`, `caddy/` and `secrets/` are git-ignored. `wip/` (the family exports and the frozen seed) **is** included, because the tests need it and the repo is private. Claude will do:
  ```
  git remote add origin git@github.com:<owner>/kinder-ledger.git
  git push -u origin main m1/phase-8 v1.1/phase-1 v1.1/phase-2
  git tag v1.0.0 18fcfb9 && git push origin v1.0.0   # marks 1.0; no workflow runs for it
  ```
  `main` holds only the first planning commit today. Once you've reviewed it, Claude will fast-forward `main` to the reviewed v1.1 work, so releases are tagged on `main`.
- [ ] **(You)** In the repo: Settings › Actions › General › Workflow permissions: **Read and write**. This lets `release.yml` push images and create releases.
- [ ] **(You)** Check that the **Actions** tab shows `ci` green on the pushed branches (`./gradlew check`, about 10 minutes).

### 2. First release candidate: `v1.1.0-rc.1` (Phase 1 handoff H-2)
- [ ] **(Claude, after CI is green)** `git tag v1.1.0-rc.1 04583b0 && git push origin v1.1.0-rc.1`
- [ ] **(You)** Check that the Actions › `release` run is green, and that the repo's **Packages** show `kinder-ledger-api`, `-ui`, `-proxy` and `-backup` with tag `1.1.0-rc.1`. The **Releases** page should show a pre-release with `compose.yaml`, `.env.example` and `README.md` attached.
- [ ] **(You)** In each of the four packages, open Package settings and check that the visibility is **Private** and that the repo has access.

### 3. GitHub tokens and the data repo (P-2, P-3)
- [ ] **(You)** Create a **classic** personal access token (GitHub's container registry doesn't accept fine-grained tokens): Settings › Developer settings › Personal access tokens › **Tokens (classic)** › Generate new token (classic). Tick **only `read:packages`** and choose the longest expiry you're comfortable with. **Put a calendar reminder a week before it expires.** GitHub shows it once, so copy it straight into your password manager. You'll type it on the Mac mini with `docker login ghcr.io -u <your-github-login>` (runbook §4); it never goes into the repo.
- [ ] **(You)** Create a second private repo `kinder-ledger-data`, **empty**, the same way as step 1. The deploy key is added from the Mac mini in runbook §4 (with **write** access).

### 4. Mac mini hardware facts
- [ ] **Tell Claude** these, from macOS, before you wipe it:
  - Apple menu › **About This Mac**: model and year (e.g. "Mac mini (2018)"), processor and **memory**. If it's already wiped, read the model number on the bottom of the case.
  - Does it have a **T2 chip**? All 2018 Mac minis do. A T2 makes Ubuntu harder; runbook §2 covers it.
  - The disk size, and whether you can connect it with **wired Ethernet**. Recommended: Wi-Fi drivers on Intel Macs under Linux can be a problem.

### 5. Install and prepare the Mac mini (P-4)
- [ ] **(You)** Back up anything you want from macOS. The install **erases the disk**.
- [ ] **(You)** Runbook **§2**: install Ubuntu Server LTS, with OpenSSH enabled during the install.
- [ ] **(You)** Runbook **§3**:
  - updates;
  - SSH keys;
  - time zone `America/New_York`;
  - sleep disabled;
  - auto power-on after a power cut;
  - Docker Engine and the compose plugin;
  - firewall.
- [ ] **(You)** Router: a **DHCP reservation** for the Mac mini so its IP never changes.
- [ ] **Tell Claude** the hostname (e.g. `kinder-mini`), the reserved IP, the output of `docker version` and `docker compose version`, and `free -h`.

### 6. Smoke test on the Mac mini (Phase 1 handoff H-5)
- [ ] **(Claude)** Give you the exact commands once 1–5 are done. Roughly: install `git jq curl openssl`, clone the repo to `~/kl-smoke`, and run `GHCR_OWNER=<owner> ops/smoke.sh --images 1.1.0-rc.1` on spare ports. It doesn't touch the real install folder.

### 7. Install and move the live data off the old Mac (Phase 1 handoff H-6, H-7)
- [ ] **(You)** Runbook **§4**: `docker login ghcr.io`, then the data repo deploy key and known_hosts.
- [ ] **(You)** Runbook **§5**: the `/opt/kinder-ledger` folder, the release bundle and `.env`. **Don't start it yet if you're moving data.**
- [ ] **(You)** Runbook **§6**: the move, in order. **The old Mac's api must stop first.** If both stacks ever run at once, allowance posts twice (D-87). Then work through the verify checklist:
  - the data repo HEAD matches;
  - the six balances match;
  - the user, override and audit counts match;
  - the first nightly backup has been pushed to GitHub.
- [ ] **(You)** Trust the new root certificate on every family device (§5). The certificate changes, because the CA is new on the Mac mini.
- [ ] **(You)** Issue new single-use passwords as people need them.

### 8. Retire the old Mac stack (handoff H-9)
- [ ] **(You)** After one good week on the Mac mini, work through runbook **§8**. Until then, **don't run `docker compose up` in the repo on the old Mac**. `compose.yaml` there now expects GHCR images, so starting it would fail (see H-8 in `context/kinder-ledger-1.1-phase1-tasks.md` if you need to).
- [ ] **(Claude)** Then delete the old `ops/*.sh` 1.0 scripts and update D-80 and D-83.

---

## Decisions waiting for your OK
Reply "confirmed", or give your changes. These are the analyst's calls, already built:
- [ ] **D-104:** a single HTTPS port, 8050; the plain-HTTP 8080 port is gone. Phones download the root certificate over HTTPS after accepting one warning.
- [ ] **D-105:** `backup restore` refuses while anything is connected to the database, or when the database isn't empty. The old `ops/` scripts stay frozen until the old Mac is retired.
- [ ] **D-106:** release candidates don't move the `1.1` and `latest` image tags; only final releases do.
- [ ] **D-111 to D-114:** single-use password behaviour, `ADMIN_INITIAL_PASSWORD` re-applied while ian has no password, roles only CONTRIBUTOR/READ_ALL, and the Phase 4 backup-script change. See the decisions file.
- [ ] **D-107:** compose and smoke avoid newer compose features, and `compose.yaml` refuses to run without `GHCR_OWNER`.
- [ ] **Phase 2 defaults:**
  - there is never a second admin; roles switch only between CONTRIBUTOR and READ_ALL;
  - a user may reuse the issued string as their new password;
  - `ADMIN_INITIAL_PASSWORD` comes back after a restart whenever ian has no password, so **blank it in `.env` once you're live**.

## Later (not needed yet)
- [ ] **Phase 4, P-6 (You):** an SMTP account for report emails (e.g. Gmail with an app password) and a Slack **incoming webhook** for the family channel. **Tell Claude** which provider and which channel.
- [ ] **Phase 4 (You):** each family member's email address, for the admin users page.
- [ ] **Phase 6, P-5 (You):** buy a domain and move its DNS to Cloudflare, then create a Cloudflare API token with `Zone.DNS:Edit` for that zone.
- [ ] **After 1.1.0 (You):** internet access with Cloudflare Tunnel and Access (D-109), runbook **§9**.

## What Claude is working on
- [x] **Phase 2** built and committed on `v1.1/phase-2` (local gate passed: 484 API, 98 UI, 95 domain tests, smoke, E2E 9/9). Needs the server upgrade to `v1.1.0-rc.2` once the repo and server exist.
- [x] 1.1 plan, `docs/install-macmini.md` and the README now describe the Mac mini (D-108).
- [ ] Next: Phase 3 (import, export everything, the dashboard full name), then Phase 4 (reports) and Phase 5 (the `kl` CLI).
