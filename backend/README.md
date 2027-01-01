# APKUpdater service 3.0.1

The Debian companion is optional. A restricted SSH command starts a process for each request. There is no daemon, new listener, cron job, inbound HTTP, password exchange or shared Telegram login. One service account serves one policy owner. The package contains no profiles, signing material, downloads or channel IDs. The architecture-independent package targets Debian 13 with Python 3.11 or later and native Android build tools.

## Install

Check the release hashes first. On the Debian host run

```sh
sudo apt install ./apkupdater-service_3.0.1_all.deb
apkupdater-service init
apkupdater-service doctor
```

Browser navigation is limited to 185 seconds. One approved download can continue for up to 260 seconds total, with time reserved for verification.

Use the intended unprivileged SSH account for all commands except package installation. Its data stays in `~/.local/share/apkupdater` with mode 0700. Keep `config.json` private with mode 0600. Begin with the generated empty configuration. Asset subscriptions entered on Android work without a server app list. For other sources, add entries to the apps object. The following identifiers are fictional.

```json
{
  "sdk": 35,
  "abi": ["arm64-v8a"],
  "apps": {
    "org.example.reader": {
      "pkg":"org.example.reader",
      "terms":["Example Reader"],
      "project":["example/reader","reader-[0-9.]+[.]apk"],
      "assets":[{"edition":"Custom arm64","asset":{"repo":"example/builds","tag":"all","file":"reader.apk"}}]
    }
  },
  "channels":[]
}
```

Set sdk and abi to the target Android API level and supported ABIs. Use the exact package and a single full-match asset pattern. A project pair beginning with "F-Droid" selects the developer's F-Droid package. The asset tag may be empty for the latest release. For RockMods, add the `rock` slug between `/apps/` and `-mod-apk`, a title in terms and optional `variant` and `abiPattern` regexes, `mirror` index starting at zero, or `requireEdition` with an `edition` title string. Choose these locally. A listing alone never authorises an install.

The optional baseline and upstream fields of an app are SHA-256 digests of authorised APKs already in `cache/<digest>.apk`. An upstream comparison requires matching package, version and ABI. Check track and variant yourself. The optional top-level receipts object maps exact SHA-256 to an object with package and patches. Only use trusted build receipts. Marker strings and class counts cannot prove feature parity.

## Pair over Tailscale

1. Use an already configured SSH server on port 22. Check the public RSA host key locally. APKUpdater expects a line containing the SSH username, the host's 100.64.0.0/10 IPv4 address and the second field from `/etc/ssh/ssh_host_rsa_key.pub`, separated by spaces. Verify the host identity independently.
2. Enable Q8B in Settings → Sources. Open Pairing and GitHub assets and enter that line. Android generates its own app key. Copy only its public part.
3. Run `apkupdater-service pair` on the server and paste the single public key line. Review the restricted entry it prints. Only the server owner should authorise that entry, ideally further restricted by the client's Tailscale address. Never give the app an unrestricted shell. The tool does not edit SSH trust.
4. Run `apkupdater-service enable`, then Test connection on Android. Home → Q8B runs the first check. A pairing from Preview 2 can retain its existing forced command via an administrator-owned adapter executing `/usr/bin/apkupdater-service serve`. Stop any older writer before switching. Preserve its private data and migrate feedback.json, history.json, index.json and verified cache files under an exclusive lock. Do not merge different users.

## Optional acquisition adapters

Install Playwright in a dedicated unprivileged virtual environment using `python3 -m venv ~/.local/share/apkupdater/browser`. Use that environment's pip to install playwright and its playwright command to install chromium. Supply the absolute Python path in browserPython. Chromium sandbox support is required. The browser uses a fresh context and normal visible controls. A challenge, login or ambiguity needs owner review. No solving or credential entry is automated.

Telegram is off with an empty channels array. For an account you control, install Debian's python3-telethon or use a compatible Telethon 1.x virtual environment. Supply a previously authorised, dedicated standard Telethon session named client.session and client.json containing api_id and api_hash in `~/.config/apkupdater-telegram` with private permissions. Keep these files on the account host. Do not point two clients at an active session. An existing isolated broker can instead implement telegramCommand as a trusted local argv array, using the request and result format of service/broadcast.py. Never configure a command received from a client.

Each channels entry specifies source (Telegram, RockMods or Other Telegram), name (public username without @ or a decimal pinned broadcast ID), and id (positive numeric ID verified separately by the owner). Only approved broadcasts are eligible. No joins, message sends or background polling. A forward into another publisher requires checking its independently approved original. Ambiguous matches stay out. The broker returns release coordinates and selected documents, never chat bodies.

A single service budget covers scans and attachments including manual checks. Limits are local precautions, not Telegram quotas. At most eight jobs in a rolling day, 30 seconds between successful jobs, 30 minutes between channel scans, a 60-post page with overlap, and longer waits on failures. A single transfer involves multiple Telegram requests. Flood waits persist with a margin. If suspended, check the official client and resolve account issues first. Only after owner review use `apkupdater-service resume-telegram --owner-reviewed`. This retains cooldowns and daily counters. It does not schedule a retry. See [Telegram API terms](https://core.telegram.org/api/terms) and [RPC errors](https://core.telegram.org/api/errors).

## Operation and recovery

Protocol 2 supports profiles2, sync2, catalog2 and fetch2 only. Android sends opted-in package records with source decisions, version codes, public signer fingerprints and review history. A stale write is refused. Downloads require a permitted current token, a catalogue entry less than four hours old and matching bytes. One writer runs at a time. Status 73 means busy and 75 means rejected or unavailable. Manual checks share the same jobs and cooldowns. Stopping a check does not necessarily stop a server request already in progress. Interrupted jobs retain retry markers. The cache is private and persists across upgrades.

Run `apkupdater-service doctor` to inspect configuration, status and cooldown. Run `apkupdater-service disable` before maintenance. If busy, let the active check finish. Preserve the previous package and private state locally. Upgrade using apt install with the new file, run doctor and enable. Roll back with `sudo apt install --allow-downgrades ./previous.deb` only with a compatible protocol and state. Restore a private snapshot if needed and reconcile changed policies before enabling. Remove with `sudo apt remove apkupdater-service` after disabling it and revoking the app-only entry. Removal leaves user data intact.

To build from this directory run `python3 -IB test_service.py` and `./package.sh`. Builds use a fixed file list. Do not add account data to the source tree.
