# Installing Kinder Ledger on the Mac mini (Ubuntu Server)

The runbook for **this family's server**: an Intel Mac mini running Ubuntu Server LTS, with Docker Engine and the compose plugin (D-108). It installs Kinder Ledger from the prebuilt GHCR images, serves it on **port 8050** on the home network only, and moves the live data over from the old Mac (`loch`). It replaces [install-synology.md](install-synology.md), which is kept for reference only. Decisions are in [the decisions file](../context/kinder-ledger-decisions.md) (D-84 to D-110), and the work is in [the 1.1.0 plan](../context/kinder-ledger-1.1-plan.md). The generic install is in the [README](../README.md).

> **Status: for v1.1.0.** Phase 1 is built and tested on the Mac, **not yet on the Mac mini**. Steps marked *(verify)* are unconfirmed for this hardware or vendor and must be checked when you do them. Steps marked **(P2)**, **(P4)**, **(P6)** need that later phase. §9 is a draft for after 1.1.0 (D-109). The images reach GHCR when the first `v*` tag is pushed; use `KL_VERSION=1.1.0-rc.1` for the first one.

---

## 1. Before you start

Placeholders used below:

| Placeholder | Meaning | Example |
|-------------|---------|---------|
| `<owner>` | GitHub user or org that owns the repos and images (lowercase for `GHCR_OWNER`) | `ian-example` |
| `<server>` | The Mac mini's network name (hostname plus `.local`) | `kinder-mini.local` |
| `<ip>` | The Mac mini's fixed LAN IP (DHCP reservation, §3.11) | `10.0.0.50` |
| `<admin-user>` | The Ubuntu login you create at install time | `ian` |
| `<lan>` | The home network in CIDR form | `10.0.0.0/24` |
| `<domain>` | The domain bought for the real certificate (P-5, **(P6)**) | `example.com` |
| `KL_VERSION` | The release to run | `1.1.0-rc.1`, later `1.1.0` |

You need:
- the Mac mini, a **wired** USB keyboard, a display, and an Ethernet cable to the router;
- a USB stick of 8 GB or more (it gets erased);
- the old Mac, for making the installer and for SSH;
- access to the router's admin page (DHCP reservation);
- GitHub access to `<owner>` (tokens and deploy keys, §4).

All commands run **over SSH on the Mac mini** (`ssh <admin-user>@<server>`) unless marked *(old Mac)*. The project folder is **`/opt/kinder-ledger`**.

## 2. Install Ubuntu Server on the Mac mini

### 2.1 Identify the model and RAM
While macOS still runs on the Mac mini (or from its box or serial number on Apple's support site):

*(Mac mini, macOS)*
```bash
system_profiler SPHardwareDataType | grep -E 'Model Identifier|Memory|Chip|Processor Name'
system_profiler SPiBridgeDataType          # shows "Apple T2" on a T2 model; empty otherwise
```

- `Macmini8,1` is the **2018** model, which has the **T2 chip**: follow §2.4 as well.
- Older Intel models (`Macmini6,x` 2012, `Macmini7,1` 2014) have no T2 and install like a normal PC.
- **RAM:** at least 4 GB (the stack uses about 1.5 GB, R-1.1-01). Write the model, year and RAM into the plan's §10.
- On a 2018 model, do §2.4 step 1 **before** erasing macOS: the Startup Security Utility needs macOS Recovery and an admin password.

### 2.2 Make a USB installer
1. Download the current **Ubuntu Server LTS** ISO for amd64 from ubuntu.com/download/server. On a T2 model, use the ISO or instructions from t2linux.org instead (§2.4).
2. Write it to the stick *(old Mac)*. Check the disk number carefully; `dd` erases whatever you point it at:

   ```bash
   diskutil list                              # find the USB stick, e.g. /dev/disk4
   diskutil unmountDisk /dev/diskN
   sudo dd if=ubuntu-<version>-live-server-amd64.iso of=/dev/rdiskN bs=4m status=progress
   diskutil eject /dev/diskN
   ```

   balenaEtcher works too.

### 2.3 Boot from USB
1. Plug in the stick, the wired keyboard and Ethernet.
2. Power on and **hold Option (Alt)** until the boot picker shows.
3. Pick the **EFI Boot** entry (the USB stick).

A Bluetooth keyboard usually doesn't work in the boot picker, so use a wired one.

### 2.4 2018 Mac mini (T2) only
1. **Startup Security Utility** (while macOS is still installed): boot into macOS Recovery (hold **Cmd-R** at power-on), then Utilities › Startup Security Utility:
   - Secure Boot: **No Security**;
   - External Boot: **Allow booting from external or removable media**.
2. **Kernel:** the stock Ubuntu kernel doesn't support the T2's keyboard, storage and network well. The **t2linux project** provides patched Ubuntu ISOs and kernels. Follow the current Ubuntu guide on **t2linux.org** for the ISO, the kernel package source and any firmware steps; this runbook doesn't repeat them because they change. *(verify on t2linux.org at install time)*
3. Kernel updates on a T2 model come from the t2linux source, not only from Ubuntu. Check after each update that the box still boots with the patched kernel (`uname -r`). *(verify)*
4. Fan control and Wi-Fi need extra steps on T2 (see t2linux.org). Wi-Fi isn't needed (§2.5). Check fan speed and temperatures under load once Docker runs (§5, R-1.1-13). *(verify)*

### 2.5 Network: wired Ethernet
Use **wired Ethernet**. Wi-Fi on Intel Mac minis needs extra drivers or firmware (Broadcom, or T2 firmware) and is less reliable for a server. In the installer, leave the wired interface on DHCP; the router keeps its address fixed (§3.11).

### 2.6 Disk: the whole disk with LVM
In the installer's storage step:
1. Choose **Use an entire disk**, select the internal disk, and keep **Set up this disk as an LVM group** ticked. This erases macOS.
2. On the summary screen, the installer often gives `ubuntu-lv` only part of the volume group. Edit `ubuntu-lv` (mounted at `/`) and set its size to the maximum. If you miss this, grow it later:

   ```bash
   sudo lvextend -r -l +100%FREE /dev/ubuntu-vg/ubuntu-lv
   ```

3. No disk encryption: the server must come back by itself after a power cut (§3.5), with nobody there to type a passphrase.

### 2.7 Profile and OpenSSH
1. Your name, server name **`kinder-mini`** (without `.local`), user `<admin-user>`, and a strong password (needed for `sudo`).
2. Tick **Install OpenSSH server**. Optionally **Import SSH identity › from GitHub** with your GitHub username, which installs your public keys.
3. **Featured server snaps:** don't select `docker`. Docker comes from Docker's apt repo (§3.7).
4. Finish, remove the stick when asked, and reboot. Then from the old Mac: `ssh <admin-user>@<ip>` (the IP is shown on the console login screen, or in the router's client list).

## 3. Prepare the server

### 3.1 Updates and unattended-upgrades
```bash
sudo apt update && sudo apt full-upgrade -y
sudo apt install -y unattended-upgrades
sudo dpkg-reconfigure -plow unattended-upgrades     # answer Yes
```

- This installs Ubuntu security updates daily. Docker's own packages (§3.7) aren't in its default origins, so Docker isn't restarted under the family's feet; update it by hand with `apt full-upgrade`.
- Automatic reboots stay off. After a kernel update (`/var/run/reboot-required` exists), reboot at a quiet time: `sudo reboot`. The stack comes back by itself (`restart: unless-stopped`), and catch-up posts anything missed.

### 3.2 SSH: keys only
1. *(old Mac)* If you didn't import keys at install time: `ssh-copy-id <admin-user>@<server>`. Check that `ssh <admin-user>@<server>` signs in without a password.
2. Turn off password sign-in. sshd keeps the **first** value it reads, and files in `sshd_config.d` are read in name order, so use a name that sorts early (Ubuntu may ship a `50-cloud-init.conf` that allows passwords):

   ```bash
   sudo tee /etc/ssh/sshd_config.d/00-kinder.conf > /dev/null <<'EOF'
   PasswordAuthentication no
   KbdInteractiveAuthentication no
   PermitRootLogin no
   EOF
   sudo sshd -t && sudo systemctl restart ssh
   sudo sshd -T | grep -Ei 'passwordauthentication|kbdinteractive|permitrootlogin'   # all "no"
   ```

3. Keep the current session open and test a **new** SSH session before you log out.

### 3.3 Time zone
```bash
sudo timedatectl set-timezone America/New_York
timedatectl                                  # Time zone: America/New_York; NTP service: active
```

The containers also get `TZ` from `.env`. Allowance runs on Sundays at 00:05 local time.

### 3.4 Never sleep
```bash
sudo systemctl mask sleep.target suspend.target hibernate.target hybrid-sleep.target
systemctl status sleep.target | head -3       # "masked"
```

### 3.5 Power on after a power cut
A Mac mini stays off after power returns unless the chipset is told otherwise (R-1.1-14). macOS's "Start up automatically after a power failure" setting doesn't carry over to Linux. On many **Intel Mac minis without T2**, the setting is bit 0 of a register (`0xa4`) of the LPC bridge at PCI address `00:1f.0`: 0 means "power on when power returns". It resets at every boot, so a systemd unit writes it each time.

> **(verify for your model)** The device address and register differ by chipset. The values below are the ones commonly reported for Intel Mac minis (2012 to 2014); **they are not confirmed for this box, and on the 2018 (T2) model the setting may live elsewhere or not be reachable this way.** Check on t2linux.org or a model-specific source first. The only real test is pulling the plug (step 4).

1. Find the LPC/ISA bridge and read the current value:

   ```bash
   sudo apt install -y pciutils
   lspci | grep -i -E 'lpc|isa bridge'          # expect 00:1f.0
   sudo setpci -s 00:1f.0 0xa4.b                # current byte, e.g. 01
   ```

2. Install a unit that clears bit 0 (`value:mask` changes only that bit):

   ```bash
   sudo tee /etc/systemd/system/power-on-after-power-loss.service > /dev/null <<'EOF'
   [Unit]
   Description=Power on after power loss (Intel Mac mini; verify register for the model)

   [Service]
   Type=oneshot
   ExecStart=/usr/bin/setpci -s 00:1f.0 0xa4.b=0:1

   [Install]
   WantedBy=multi-user.target
   EOF
   sudo systemctl daemon-reload
   sudo systemctl enable --now power-on-after-power-loss.service
   sudo setpci -s 00:1f.0 0xa4.b                # bit 0 now clear, e.g. 00
   ```

3. Check that it runs at boot: `sudo reboot`, then `systemctl status power-on-after-power-loss` shows `status=0/SUCCESS`.
4. **Test it:** with nothing important running, pull the power cord, wait 30 seconds, and plug it back in. The Mac mini must start by itself. If it doesn't, disable the unit (`sudo systemctl disable power-on-after-power-loss`) and record the model in R-1.1-14; a small UPS is the fallback.

### 3.6 Avahi: `<server>.local`
```bash
sudo hostnamectl set-hostname kinder-mini         # if not set at install time
sudo apt install -y avahi-daemon
systemctl status avahi-daemon | head -3           # active (running)
```

*(old Mac)* `ping -c 2 kinder-mini.local` should answer from `<ip>`. Macs, iPhones and recent Windows resolve `.local`; some Android devices don't, so give them the IP (§10).

### 3.7 Docker Engine and the compose plugin
Install from **Docker's apt repository** (not the `docker.io` package or the snap). These are Docker's documented steps for Ubuntu; if they have changed, follow docs.docker.com › Install Docker Engine on Ubuntu instead.

```bash
for p in docker.io docker-doc docker-compose docker-compose-v2 podman-docker containerd runc; do sudo apt remove -y $p 2>/dev/null; done
sudo apt install -y ca-certificates curl
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "${UBUNTU_CODENAME:-$VERSION_CODENAME}") stable" \
  | sudo tee /etc/apt/sources.list.d/docker.list > /dev/null
sudo apt update
sudo apt install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo systemctl enable --now docker containerd
```

Check the versions (the README needs Docker 24+ and compose v2.20+):

```bash
sudo docker version --format '{{.Server.Version}}'
docker compose version
```

### 3.8 The docker group
```bash
sudo usermod -aG docker <admin-user>
exit                                          # then sign in again so the group applies
docker ps                                     # works without sudo
```

Membership of `docker` is equivalent to root on this box. Only `<admin-user>` gets it. The rest of this runbook runs `docker` without `sudo`.

### 3.9 Firewall (ufw)
```bash
sudo ufw default deny incoming
sudo ufw default allow outgoing
sudo ufw allow from <lan> to any port 22 proto tcp
sudo ufw allow from <lan> to any port 8050 proto tcp
sudo ufw allow from <lan> to any port 5353 proto udp      # mDNS, so <server>.local resolves
sudo ufw enable
sudo ufw status verbose
```

**Docker-published ports bypass ufw.** Docker writes its own iptables rules for published ports, and they're evaluated before ufw's. So the 8050 rule above documents intent but doesn't restrict who reaches the proxy. That's acceptable here because:
- `compose.yaml` publishes **only 8050 on all interfaces**; the UI (8082), API (8081) and database (5434) are published on `127.0.0.1` only, so the LAN can't reach them whatever ufw says;
- the router doesn't forward any port to the Mac mini, so 8050 is reachable from the home network only (D-86);
- SSH (not a Docker port) is restricted by ufw as usual.

Don't publish anything else on `0.0.0.0` without restricting it in Docker's `DOCKER-USER` chain. The later internet access (§9) adds no published port at all.

### 3.10 Check the result
```bash
sudo ss -tlnp | grep -v 127.0.0           # only sshd (22) for now; 8050 appears after §5
free -h                                   # RAM
df -h /                                   # the whole disk (§2.6)
```

### 3.11 DHCP reservation
On the router, reserve **`<ip>`** for the Mac mini's **wired** MAC address (`ip link show` shows it; the interface name is like `enp…`). Certificates, bookmarks and `SITE_ADDRESSES` depend on it. Reboot once and check `ip -4 addr` shows `<ip>`.

## 4. GitHub access

### 4.1 Pulling images from GHCR
1. On GitHub, create a **fine-grained personal access token** with **`read:packages`** for `<owner>` (P-3). If fine-grained tokens can't be given package access for `<owner>`, use a classic token with only `read:packages`. *(verify on GitHub at the time)* Give it a long expiry and put a reminder in the calendar (R-1.1-06).
2. Log in as `<admin-user>` (the user that runs `docker compose`):

   ```bash
   docker login ghcr.io -u <github-user>       # paste the token as the password
   ```

   The token is stored in `~/.docker/config.json`. Keep that file private (`chmod 600 ~/.docker/config.json`).

### 4.2 The data repo deploy key (D-88)
Create a private repo **`<owner>/kinder-ledger-data`**, with no README (P-2). Then make its deploy key and pin GitHub's host key:

```bash
sudo mkdir -p /opt/kinder-ledger/secrets
sudo chown <admin-user>: /opt/kinder-ledger /opt/kinder-ledger/secrets
cd /opt/kinder-ledger/secrets
ssh-keygen -t ed25519 -N "" -C kinder-ledger-mini -f data-repo-key
ssh-keyscan -t ed25519 github.com > github-known-hosts
ssh-keygen -lf github-known-hosts             # compare with GitHub's published fingerprint
cat data-repo-key.pub
```

- Add the public key under the data repo's **Settings › Deploy keys**, and tick **Allow write access**.
- Compare the fingerprint with GitHub's published SSH key fingerprints (docs.github.com › "GitHub's SSH key fingerprints"). If it doesn't match, stop.
- Hand both files to the containers' user (uid 10001):

```bash
sudo chown 10001:10001 data-repo-key github-known-hosts
sudo chmod 600 data-repo-key && sudo chmod 644 github-known-hosts
```

`.env` points at them in §5.3 (`DATA_REPO_SSH_KEY`, `DATA_REPO_KNOWN_HOSTS`). With the known_hosts file, host-key checking is strict (D-79).

## 5. Install Kinder Ledger

### 5.1 Project folder
```bash
cd /opt/kinder-ledger                          # created in §4.2, owned by <admin-user>
```

### 5.2 The release bundle
The GitHub release for `KL_VERSION` attaches `compose.yaml` (with the owner and version preset as defaults), `.env.example` and `README.md`. The repos are private, so download them on the old Mac and copy them over:

*(old Mac)*
```bash
gh release download v1.1.0-rc.1 --repo <owner>/kinder-ledger --pattern compose.yaml --pattern .env.example --dir /tmp/kl-bundle
scp /tmp/kl-bundle/compose.yaml /tmp/kl-bundle/.env.example <admin-user>@<server>:/opt/kinder-ledger/
```

Don't copy the repo's own `compose.yaml` from a working tree: the bundle's copy is the one tested for that release.

### 5.3 `.env`
```bash
cp .env.example .env && chmod 600 .env
openssl rand -hex 24          # POSTGRES_PASSWORD
openssl rand -base64 48       # JWT_SECRET
nano .env
```

Set these values (the others in `.env.example` keep their defaults):

```dotenv
GHCR_OWNER=<owner, lowercase>
KL_VERSION=1.1.0-rc.1
TZ=America/New_York
POSTGRES_PASSWORD=<from openssl above>
JWT_SECRET=<from openssl above>
ADMIN_INITIAL_PASSWORD=<8-72 characters, for ian's next sign-in>
TLS_MODE=local
SITE_ADDRESSES=<server>, <ip>, localhost
DEFAULT_SNI=<ip>
DATA_REPO_REMOTE=git@github.com:<owner>/kinder-ledger-data.git
DATA_REPO_SSH_KEY=./secrets/data-repo-key
DATA_REPO_KNOWN_HOSTS=./secrets/github-known-hosts
```

- `HTTPS_PORT` defaults to **8050**, `DATA_DIR` to `./data` and `CADDY_DIR` to `./caddy`; leave them unset.
- Leave out the old Mac-only settings (`HTTP_PORT`, port 443, `CADDY_DIR=./certs/caddy`).
- The old Mac's `JWT_SECRET` can be reused or replaced; replacing it signs everyone out, which the move does anyway.
- `ADMIN_INITIAL_PASSWORD` is used only while ian has no password (first start, or after a restore). Keep it in `.env`, which is `chmod 600`.
- Also keep a copy of `.env` in a password manager.

### 5.4 Data folders and ownership
The containers run as **uid 10001**:

```bash
mkdir data caddy && sudo chown 10001:10001 data caddy
```

The disk is plain ext4 with no ACLs, so this is all that's needed (R-1.1-03 retired by D-108).

### 5.5 Create the data repo, or move it
- **Moving from the old Mac** (the normal case): **don't run `init`.** Go to §6, which copies the existing data repo in.
- **Fresh install** (no data to move): create the data repo from a CSV export, or empty:

  ```bash
  docker compose run --rm --no-deps -T api init --seed - < seed.csv
  # or:
  docker compose run --rm --no-deps -T api init --empty
  ```

  `init` refuses if `data/.git` or `data/kinder-ledger.csv` already exists (R-20). `--no-deps` keeps it from starting the database.

### 5.6 Pull and start
```bash
docker compose pull
docker compose up -d --wait
docker compose ps                     # db, api and ui healthy; proxy and backup running
sudo ss -tlnp | grep -v 127.0.0       # only 22 and 8050 on all interfaces
```

`--wait` returns once every service is healthy. The API is healthy only after the ledger has loaded and been validated (README › Troubleshooting).

While it runs, check memory and heat once (R-1.1-01, R-1.1-13):

```bash
docker stats --no-stream
sudo apt install -y lm-sensors && sensors     # temperatures and fan speed, if the drivers expose them (verify on T2)
```

**Optional, before the move (H-5):** run the smoke test on this box in a throwaway project on spare ports. It needs a source checkout, the seed, `jq`, `openssl`, `curl` and `git`, and leaves `/opt/kinder-ledger` alone:

```bash
sudo apt install -y jq git
git clone git@github.com:<owner>/kinder-ledger.git ~/kl-src     # needs read access to the code repo
cd ~/kl-src && GHCR_OWNER=<owner> ops/smoke.sh --images 1.1.0-rc.1
```

### 5.7 Trust the certificate on each device
While `TLS_MODE=local`, the proxy's own CA signs the certificate. Each device must trust its root once:

```bash
docker compose exec proxy export-ca          # SHA-256 fingerprint, expiry and per-device steps
```

Use `exec`, not `run --rm`: `run` would start the services the proxy depends on.

- **Mac** *(old Mac)*:

  ```bash
  ssh <admin-user>@<server> 'cd /opt/kinder-ledger && docker compose exec -T proxy export-ca --pem' > kinder-ledger-ca.crt
  ```

  Double-click it, then Keychain Access › the certificate › Trust › **Always Trust**.
- **iPhone, iPad, Android, Windows:** open `https://<ip>:8050/kinder-ledger-ca.crt`, accept the warning once, and install it as the README's *HTTPS and certificates* section describes. **Check the fingerprint** against `export-ca` before trusting it.

This is a **new** root, different from the old Mac's, so devices that trusted `loch.local` need this one too. Remove the old Mac's root afterwards (optional).

### 5.8 First sign-in
1. Open **`https://<server>:8050`** (and `https://<ip>:8050`): no certificate warning on a device that trusts the root.
2. Sign in as **`ian`** with `ADMIN_INITIAL_PASSWORD`. You're sent to **Change password** first.
3. **Admin › Status:** the ledger is loaded, the data-repo HEAD is shown, and there are no push problems.
4. **Admin › Users:** issue a password to each person. **(P2)** These become single-use passwords that expire after 7 days (D-91, D-99) and must be changed at the first sign-in.

> **Fresh install, no move?** After §5.4 do §5.5 (`init`), §5.6, §5.7 and §5.8, and skip §6. Then check that the first nightly backup (02:15, committed at 02:30) reaches `<owner>/kinder-ledger-data` on GitHub.

## 6. Move from the old Mac (D-87)

Do this in one sitting, **after §2 to §5.4** (server ready, `.env` written, `data` and `caddy` created and empty, images pullable). **The old Mac and the Mac mini must never run the API at the same time**, or allowance would post twice (R-1.1-04).

The old Mac still runs the **1.0 stack** (compose project `kinder-ledger`, built from an older `compose.yaml`). Don't run `docker compose` against it from the current working tree: today's `compose.yaml` needs `GHCR_OWNER` and would recreate the stack from images (Rule 0, H-8). Use plain `docker` commands with the container names.

### 6.1 Steps
1. *(old Mac)* **Stop the API first**, then the UI and proxy:

   ```bash
   docker ps --format '{{.Names}}' | grep '^kinder-ledger-'     # e.g. kinder-ledger-api-1, -ui-1, -proxy-1, -backup-1, kinder-ledger-db
   docker stop kinder-ledger-api-1 kinder-ledger-ui-1 kinder-ledger-proxy-1   # use the names listed above
   ```

2. *(old Mac)* Take a final backup and commit it by hand (the API commits backups only at 02:30, and it's stopped):

   ```bash
   cd ~/src/scratch/kinder-ledger
   docker exec kinder-ledger-backup-1 /ops/backup.sh --once
   git -C data add backups && git -C data commit -m "final backups before the move to the Mac mini"
   git -C data log --oneline | head -3        # note the HEAD commit
   git -C data status --short                 # nothing left uncommitted
   ```

3. *(old Mac)* Stop the database and backup too, so nothing runs. Keep the containers and the volume until §8:

   ```bash
   docker stop kinder-ledger-backup-1 kinder-ledger-db
   ```

4. *(old Mac)* Copy the whole data repo, **including `.git`**. With rsync (the trailing slashes matter):

   ```bash
   rsync -a --info=progress2 data/ <admin-user>@<server>:/opt/kinder-ledger/data/
   ```

   or with scp, into the empty folder:

   ```bash
   scp -rp data/. <admin-user>@<server>:/opt/kinder-ledger/data/
   ```

   The copy needs write access to `/opt/kinder-ledger/data`, which belongs to uid 10001 since §5.4. Either `sudo chown <admin-user>: /opt/kinder-ledger/data` on the server before copying (step 5 hands it back), or copy to `~/data-move/` and `sudo mv` the contents in.

   Don't copy `certs/caddy`; the Mac mini has its own CA (§5.7).
5. Fix ownership and check that the history arrived:

   ```bash
   cd /opt/kinder-ledger
   sudo chown -R 10001:10001 data
   sudo git -C data log --oneline | head -3          # same HEAD as in step 2 (needs: sudo apt install -y git)
   ls data/backups | tail -2                         # today's kinder-ledger-YYYY-MM-DD.sql and -users.csv
   ```

   `sudo` is needed because the folder now belongs to uid 10001. If git refuses with "dubious ownership", use `sudo git -c safe.directory=/opt/kinder-ledger/data -C data log --oneline | head -3`.
6. Start the database only, then restore the final backup:

   ```bash
   docker compose pull
   docker compose up -d --wait db
   docker compose run --rm backup restore          # the newest data/backups/kinder-ledger-*.sql
   ```

   `restore` refuses if anything else is connected to the database (the API, say) or the database isn't empty (D-77, D-105). To pick a file: `docker compose run --rm backup restore kinder-ledger-YYYY-MM-DD.sql` (resolved under `data/backups`).
7. Start everything:

   ```bash
   docker compose up -d --wait
   docker compose ps
   ```

8. Trust the new root on each device (§5.7) and sign in as ian (§5.8). After the restore nobody has a password (D-58); ian's comes from `ADMIN_INITIAL_PASSWORD`.

### 6.2 Verify before telling the family
- [ ] `https://<server>:8050` and `https://<ip>:8050` load without warnings on a device that trusts the new root.
- [ ] ian signs in with `ADMIN_INITIAL_PASSWORD` and sets a new password.
- [ ] Admin › Status shows the ledger loaded, the expected row count, and **the same data-repo HEAD** as the old Mac (step 2), apart from any commit the API made on start (a CSV v1 → v2 conversion, catch-up postings).
- [ ] The **six balances** on the dashboard equal the old Mac's last balances.
- [ ] Admin › Users shows every user. The user count, withholding overrides and audit count match the old Mac.
- [ ] Admin › Status shows no push problems, and `<owner>/kinder-ledger-data` on GitHub shows the history.
- [ ] Issue passwords to everyone (Admin › Users) and hand them out (**(P2)** single-use).
- [ ] The next morning: the 02:15 backup was committed at 02:30 and pushed to GitHub.
- [ ] The old Mac's api container is still stopped (`docker ps` on the old Mac shows no `kinder-ledger-api`).

Then update everyone's bookmarks to **`https://<server>:8050`**. The old `https://loch.local` is gone.

## 7. Upgrades and rollback

### 7.1 Kinder Ledger releases
From Phase 2 on, each phase ships a pre-release (`v1.1.0-rc.<n>`) that this server upgrades to as part of the phase gate (D-97).

```bash
cd /opt/kinder-ledger
docker compose exec backup /ops/backup.sh --once     # safety copy first, into data/backups
nano .env                                            # KL_VERSION=<new version>
docker compose pull
docker compose up -d --wait                          # replaces containers; data/, caddy/ and the volume stay
docker compose ps
```

- If the release notes say `compose.yaml` or `.env.example` changed, take the new bundle (§5.2) first, and compare the new `.env.example` with your `.env` (`diff .env.example .env`).
- Database migrations (Flyway) run when the API starts.
- New settings for later phases go into `.env`: **(P4)** `SMTP_*` and `SLACK_WEBHOOK_URL`; **(P6)** `TLS_MODE=cloudflare`, `ACME_EMAIL` and `CLOUDFLARE_API_TOKEN` (plan §4.6, §7).

### 7.2 Rolling back
- **No migration in between:** set the previous `KL_VERSION` in `.env`, then `docker compose pull && docker compose up -d --wait`.
- **The newer version migrated the database:** go back to the safety copy too. `down -v` deletes only the database volume; `data/` and `caddy/` are host folders and stay.

  ```bash
  nano .env                                        # the previous KL_VERSION
  docker compose down -v
  docker compose pull
  docker compose up -d --wait db
  docker compose run --rm backup restore kinder-ledger-YYYY-MM-DD.sql   # the safety copy
  docker compose up -d --wait
  ```

  After a restore nobody has a password; ian signs in with `ADMIN_INITIAL_PASSWORD` and reissues passwords (D-58).
- If a ledger change from the newer version must go too, `git revert` it in `data/` (as uid 10001: `sudo -u '#10001' git -C data revert <commit>` *(verify)*) and restart the API. Phase 7 rehearses this rollback (plan §6).

### 7.3 Ubuntu and Docker
- Security updates install themselves (§3.1). Run `sudo apt update && sudo apt full-upgrade` monthly; a Docker package update restarts the daemon, and with it the stack.
- Reboot when `/var/run/reboot-required` exists. Afterwards: `docker compose ps` all healthy.
- **T2 model:** keep the t2linux kernel; check `uname -r` after a kernel update *(verify)*.
- **Ubuntu LTS-to-LTS upgrades** (`sudo do-release-upgrade`): take a backup first, and on a T2 model check t2linux.org for support of the new release before upgrading *(verify)*.

## 8. Retire the old Mac stack

**A week after the move**, once the Mac mini has run without problems and nightly backups reach GitHub.

1. *(old Mac)* Remove the 1.0 containers, network and database volume. Use plain `docker` with the names listed, not `docker compose` from the working tree (H-8):

   ```bash
   docker ps -a --format '{{.Names}}' | grep '^kinder-ledger-'
   docker rm kinder-ledger-api-1 kinder-ledger-ui-1 kinder-ledger-proxy-1 kinder-ledger-backup-1 kinder-ledger-db   # the names listed
   docker volume rm kinder-ledger_pgdata
   docker network rm kinder-ledger_default
   ```

2. *(old Mac)* Move the stale data repo and certificates out of the working tree, so nothing points at them again. Delete them later; the Mac mini and GitHub have everything:

   ```bash
   cd ~/src/scratch/kinder-ledger
   mkdir -p ~/kinder-ledger-retired && mv data certs ~/kinder-ledger-retired/
   ```

3. On each device, remove the old Mac's root certificate (optional; it's named after Caddy's local CA, so check the fingerprint or date to tell it from the Mac mini's).
4. **H-9 (repo cleanup, on a branch):**
   - delete the frozen 1.0 scripts: `ops/Caddyfile`, `ops/backup.sh`, `ops/empty`, `ops/restore.sh`, `ops/export-ca.sh`, `ops/init-data-repo.sh` (keep `ops/build-images.sh` and `ops/smoke.sh`);
   - update D-80 and D-83 in the decisions file;
   - remove the README's note that the `ops/*.sh` scripts are for the 1.0 Mac stack, and the API's "run ops/init-data-repo.sh" hint (`LedgerLoader`), which should name `api init`;
   - remove the Mac-only settings from the old Mac's `.env` (`HTTP_PORT`, port 443, `CADDY_DIR=./certs/caddy`).

The old Mac stays the **development machine**. Run builds, tests, smoke and E2E there, and never point it at the live data again.

## 9. Later: internet access with Cloudflare Tunnel and Access

> **Draft. Not part of 1.1.0**, which stays LAN-only (D-86, D-109). It needs the domain in Cloudflare (**P-5**) and is best done **after (P6)**, so the tunnel can verify the proxy's certificate. Plan §4.7 has the design and the open questions. Dashboard menu names change often: *(verify)* each one at the time.

How it works: a `cloudflared` container connects **out** to Cloudflare. Requests for `kl.<domain>` reach Cloudflare, pass **Cloudflare Access** (an email one-time PIN), go down the tunnel, and arrive at `https://proxy:8443` on the compose network: the same Caddy proxy and the same app sign-in as on the LAN. No router port is forwarded, and the Mac mini publishes no new port.

### 9.1 Create the tunnel
1. Cloudflare dashboard › **Zero Trust** › Networks › **Tunnels** › Create a tunnel › **Cloudflared**. Name it `kinder-mini`. *(verify menu names)*
2. Copy the **tunnel token** from the install command it shows (the long value after `--token`). Treat it like a password.
3. Add it to `.env`: `TUNNEL_TOKEN=<token>`.

### 9.2 The compose override
Create `/opt/kinder-ledger/compose.tunnel.yaml` next to the bundle's `compose.yaml`:

```yaml
# Internet access (D-109): Cloudflare Tunnel, outbound only. No ports published.
services:
  cloudflared:
    image: cloudflare/cloudflared:<pinned version>   # pin a release tag (verify the current one on Docker Hub)
    restart: unless-stopped
    mem_limit: 128m
    command: tunnel --no-autoupdate run
    environment:
      TUNNEL_TOKEN: ${TUNNEL_TOKEN:?set TUNNEL_TOKEN in .env}
    depends_on:
      - proxy
```

Then add this line to `.env`, so every `docker compose` command in this folder includes the override (and `up`, `pull` and `ps` don't treat `cloudflared` as an orphan):

```dotenv
COMPOSE_FILE=compose.yaml:compose.tunnel.yaml
```

```bash
docker compose config --services                # now lists cloudflared too
docker compose pull cloudflared
docker compose up -d --wait
docker compose logs cloudflared | tail -20      # "Registered tunnel connection" (verify wording)
```

### 9.3 The public hostname
In the tunnel's **Public hostname** settings *(verify menu names)*:

| Field | Value |
|-------|-------|
| Hostname | `kl.<domain>` (separate from the LAN name `kinder.<domain>`, which keeps its DNS-only private A record, plan §4.6) |
| Service | `HTTPS`, `proxy:8443` |
| TLS › Origin Server Name | `kl.<domain>`, so Caddy picks that site's certificate and cloudflared checks it by name |
| TLS › No TLS Verify | **off after (P6)**; **on** only under the local CA |

- **After (P6)**, Caddy has a Let's Encrypt certificate for `kl.<domain>`, so cloudflared verifies it normally with `originServerName`.
- **Under the local CA** (`TLS_MODE=local`), cloudflared doesn't trust Caddy's root, so it needs `noTLSVerify`. That's acceptable only because this hop never leaves the compose network on the Mac mini; it's one more reason to do this after P6. (cloudflared also has a CA-pool option that could trust the local root instead *(verify)*.)
- Cloudflare creates a proxied DNS record for `kl.<domain>` pointing to the tunnel. Browsers see Cloudflare's certificate for that name, so devices on the internet need no local root.
- cloudflared forwards the request's `Host` (`kl.<domain>`), which must be in `SITE_ADDRESSES` *(verify; there's an HTTP Host Header override if not)*.

### 9.4 `SITE_ADDRESSES`
Add the tunnel hostname, then `docker compose up -d proxy`:

```dotenv
# after (P6):
SITE_ADDRESSES=kinder.<domain>, kl.<domain>
# under the local CA (not recommended, see 9.3):
SITE_ADDRESSES=<server>, <ip>, localhost, kl.<domain>
```

With `TLS_MODE=cloudflare`, Caddy gets the `kl.<domain>` certificate by DNS-01 like the LAN name; no inbound port is needed.

### 9.5 Cloudflare Access
1. Zero Trust › **Settings › Authentication**: add **One-time PIN** as a login method. *(verify)*
2. Zero Trust › **Access › Applications** › Add an application › **Self-hosted** *(verify)*:
   - application domain: `kl.<domain>`;
   - session duration: an open question (plan §4.7); start with 24 hours;
   - identity provider: One-time PIN only.
3. Add a policy: action **Allow**, include **Emails**: the email addresses of the **11 users** (ian, aimee, matt, michelle, kristin, laurel, micah, nora, connor, kate, coop). Nobody else gets a code. The free plan covers this number of users.
4. Access sits **in front of** the app's own sign-in and doesn't replace it: a family member gets an emailed code from Cloudflare, then signs in to Kinder Ledger as usual.

### 9.6 Test and open items
- From a phone on mobile data (Wi-Fi off), open `https://kl.<domain>`: the Access page, an emailed code, then the Kinder Ledger sign-in.
- An address that isn't on the list gets no code.
- On the LAN, `https://kinder.<domain>:8050` still works as before, without Access.
- **Open (plan §4.7):** `kl` CLI over the internet (an Access service token, or LAN only); login throttling by IP (D-100) sees cloudflared's address unless the proxy trusts `Cf-Connecting-IP`; the session length.
- **Turn it off:** remove `COMPOSE_FILE` and `TUNNEL_TOKEN` from `.env`, run `docker compose -f compose.yaml -f compose.tunnel.yaml rm -sf cloudflared`, and delete the tunnel in the dashboard.
- **Fallback (R-1.1-15):** if home hosting proves unreliable, the same bundle moves to a small VPS (README › *Moving to another server*), and the tunnel moves with it.

## 10. Troubleshooting

| Symptom | Likely cause and fix |
|---------|----------------------|
| The boot picker doesn't show the USB stick | Hold Option from power-on, with a **wired** keyboard. On a 2018 model, External Boot isn't allowed yet (§2.4 step 1). Re-write the stick (§2.2) |
| Installer has no keyboard, disk or network on a 2018 model | The stock kernel lacks T2 support: use the t2linux.org ISO (§2.4) *(verify)* |
| No network after install | Check the cable and `ip -4 addr`. The installer's netplan file is in `/etc/netplan/`; the wired interface should have `dhcp4: true` *(verify the file name)* |
| `ssh: Permission denied (publickey)` | Password sign-in is off (§3.2). Use the console, check `~/.ssh/authorized_keys`, and `sudo sshd -T \| grep -i passwordauth` |
| `<server>.local` doesn't resolve | `systemctl status avahi-daemon`; ufw allows 5353/udp from `<lan>` (§3.9). Some Android devices don't do `.local`: use `https://<ip>:8050` |
| 8050 doesn't answer from the LAN | `docker compose ps` (proxy up?), `sudo ss -tlnp \| grep 8050`. A guest Wi-Fi network or client isolation on the router can block LAN traffic |
| Browser warns about the certificate | The device doesn't trust the Mac mini's root yet (§5.7), or the name or IP isn't in `SITE_ADDRESSES` |
| `https://<ip>:8050` fails but the name works | `DEFAULT_SNI` isn't `<ip>` |
| `pull access denied` or `unauthorized` | `GHCR_OWNER` must be lowercase. `docker login ghcr.io` must be done by the user that runs compose (with or without `sudo` matters, §4.1). The token may have expired (R-1.1-06) |
| `permission denied` on `/var/run/docker.sock` | Sign out and in again after `usermod -aG docker` (§3.8) |
| `Permission denied` on `/data` in the api log | `sudo chown -R 10001:10001 /opt/kinder-ledger/data /opt/kinder-ledger/caddy` |
| `api` never becomes healthy | `docker compose logs api`; see README › Troubleshooting (ledger invalid, no data repo, database) |
| `init` says "refusing" | `data/` already holds a data repo. On a move, don't run `init` (§5.5) |
| `restore` refuses | Something else is connected: `docker compose stop api ui`. Or the database isn't empty: restore only into a fresh volume (§7.2) |
| Pushes to GitHub fail (Admin › Status › Problems) | Deploy key without **write access**, wrong `DATA_REPO_SSH_KEY` path, `github-known-hosts` missing or not readable by uid 10001 (§4.2). Failed pushes retry hourly at :43 |
| Allowance posted twice | Both the old Mac and the Mac mini ran the API. Stop the old Mac's api at once (§6.1 step 1); ian voids the duplicates |
| Times or Sundays are off | `timedatectl` (§3.3) and `TZ` in `.env` |
| Stays off after a power cut | §3.5: `systemctl status power-on-after-power-loss`, and the register for this model *(verify)*. Fallback: a UPS |
| Loud fans or high temperatures | `sensors`, `docker stats`. Fan control on Intel Mac minis needs model-specific tools; see t2linux.org for T2 models *(verify)* |
| Doesn't boot after a kernel update (T2) | Pick the previous kernel from the GRUB menu (hold **Shift** or press **Esc** at boot), then follow t2linux.org *(verify)* |
| Disk full | `df -h /`; if the root LV is small, `lvextend` (§2.6); `docker image prune` removes old images |
| Plain `docker compose up` warns about an orphan `cloudflared` | §9 only: set `COMPOSE_FILE` in `.env` (§9.2) |
