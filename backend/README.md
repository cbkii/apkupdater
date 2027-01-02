# APKUpdater service 3.1.21

The Debian companion is optional. A restricted SSH command starts a process for each request. There is no daemon, new listener, cron job, inbound HTTP, password exchange or shared Telegram login. One service account serves one policy owner. The package contains no profiles, signing material, downloads or channel IDs. The architecture-independent package targets Debian 13 with Python 3.11 or later and native Android build tools.

## Install

Check the release hashes first. On the Debian host run

```sh
sudo apt install ./apkupdater-service_3.1.21_all.deb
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
2. Enable Custom Server in Settings → Sources. Open Connection and diagnostics and enter that line. Android generates its own app key. Copy only its public part.
3. Run `apkupdater-service pair` on the server and paste the single public key line. Review the restricted entry it prints. Only the server owner should authorise that entry, ideally further restricted by the client's Tailscale address. Never give the app an unrestricted shell. The tool does not edit SSH trust.
4. Run `apkupdater-service enable`, then Test connection on Android. Home → Custom Server runs the first check. A pairing from Preview 2 can retain its existing forced command via an administrator-owned adapter executing `/usr/bin/apkupdater-service serve`. Stop any older writer before switching. Preserve its private data and migrate feedback.json, history.json, index.json and verified cache files under an exclusive lock. Do not merge different users.

## Optional acquisition adapters

Install Playwright in a dedicated unprivileged virtual environment using `python3 -m venv ~/.local/share/apkupdater/browser`. Use that environment's pip to install playwright and its playwright command to install chromium. Supply the absolute Python path in browserPython. Chromium sandbox support is required. The browser uses a fresh context and normal visible controls. A challenge, login or ambiguity needs owner review. No solving or credential entry is automated.

Telegram is off with an empty channels array. For an account you control, install Debian's python3-telethon or use a compatible Telethon 1.x virtual environment. Supply a previously authorised, dedicated standard Telethon session named client.session and client.json containing api_id and api_hash in `~/.config/apkupdater-telegram` with private permissions. Keep these files on the account host. Do not point two clients at an active session. An existing isolated broker can instead implement telegramCommand as a trusted local argv array, using the request and result format of service/broadcast.py. Never configure a command received from a client.

Each channels entry specifies source (Telegram, RockMods or Other Telegram), name (public username without @ or a decimal pinned broadcast ID), and id (positive numeric ID verified separately by the owner). Only approved broadcasts are eligible. No joins, message sends or background polling. A forward into another publisher requires checking its independently approved original. Ambiguous matches stay out. The broker returns release coordinates and selected documents, never chat bodies.

A single service budget covers scans and attachments including manual checks. Limits are local precautions, not Telegram quotas. At most eight jobs in a rolling day, 30 seconds between successful jobs, 30 minutes between channel scans, a 60-post page with overlap, and longer waits on failures. A single transfer involves multiple Telegram requests. Flood waits persist with a margin. If suspended, check the official client and resolve account issues first. Only after owner review use `apkupdater-service resume-telegram --owner-reviewed`. This retains cooldowns and daily counters. It does not schedule a retry. See [Telegram API terms](https://core.telegram.org/api/terms) and [RPC errors](https://core.telegram.org/api/errors).

## Operation and recovery

Protocol 2 retains `profiles2`, `sync2`, `catalog2` and `fetch2`. Servers advertising `compact` support `profiles3` without annotations and `catalog3` with gzip framing. Clients bound the decoded payload to 1 MiB. A digest of unchanged rules and device state can suppress a redundant sync while the server confirms the same token, target and a recent acknowledgement (under ten minutes). A conflict still requires resolution. Android sends opted-in package records with source decisions, version codes, public signer fingerprints and review history. A stale write is refused. Downloads require a permitted current token, matching bytes and a current file grant. After four hours the service can renew an exact digest only from a recorded, still-permitted release. Changed bytes are quarantined and never streamed. The phone can refresh the affected application and retry the same file. One writer runs at a time. Status 73 means busy and 75 means rejected or unavailable. Manual checks share the same jobs and cooldowns. Stopping a check does not necessarily stop a server request already in progress. Interrupted jobs retain retry markers. The cache is private and persists across upgrades.

Run `apkupdater-service doctor` to inspect configuration, status and cooldown. Run `apkupdater-service disable` before maintenance. If busy, let the active check finish. Preserve the previous package and private state locally. Upgrade using apt install with the new file, run doctor and enable. Roll back with `sudo apt install --allow-downgrades ./previous.deb` only with a compatible protocol and state. Restore a private snapshot if needed and reconcile changed policies before enabling. Remove with `sudo apt remove apkupdater-service` after disabling it and revoking the app-only entry. Removal leaves user data intact.

To build from this directory run `python3 -IB test_service.py` and `./package.sh`. Builds use a fixed file list. Do not add account data to the source tree.

### Custom Server in Preview 9

The display name lives on each Android device. A rename leaves protocol 2, approved keys, server identity and package rules unchanged. The Debian companion server runs on demand through the existing SSH gate. The architecture in the example describes **the target phone**, independent of server CPU.

The optional channel directory uses numeric IDs for policy, with cached titles and usernames for display. The server returns post references and compact APK findings where available. A policy sync revalidates cached file permissions and preserves the original expiry. Old clients can continue sending source families. New clients use individual channel keys. Use separate private directories for independent accounts. Never distribute a live configuration, feed cache or Telegram account.

### Free mirrors and optional web fallback

Android source packs resolve against the phone's existing directory. The server receives the resulting scoped rules through protocol 2. A portable pack has no authority to enrol a channel or edit server configuration.

For an already configured Telegram channel that backs up the RockMods website, the optional channel field `"fallbackFor": "RockMods"` schedules it after the web result. A usable web file, an excluded web mapping or a deferred web attempt suppresses that lookup. An eligible app without a web mapping can use the channel. The shared Telegram budget and owner restrictions still apply. Omit the field for independent channels.

Product edition names are independent from download tiers. The adapter checks link labels before returning free mirror coordinates. Mirror-only rows from older adapters need a refreshed post with the new checks. The next permitted scan reprocesses a regular page under the current rules. No extra Telegram request is made. Eligible free mirrors are tried sequentially. A single advertised digest must match before a release is offered. Keep the bundled adapter and service together. Google Play references are package metadata only. Paid links and links to the store cannot serve as download targets.

Browser checks wait for visible, enabled public controls and respect countdowns within the transfer deadline. Ambiguous variants, login prompts and challenges require owner review. No challenge solver, authentication or account transfer is used. Run `python3 -IB backend/test_browser.py` from the repository with the existing Playwright environment for a network-offline Chromium fixture.

## Preview 10 · installation targets and transfer policy

Protocol 2 advertises `smart: 2` on `profiles2`. A compatible client sends its API level and ordered supported ABIs with each sync. A server-local profile takes precedence. Each service account has one active target and policy owner. Use separate accounts for concurrently independent devices. No phone model, serial or Telegram login needs to travel.

```sh
apkupdater-service target
apkupdater-service target set handset 36 arm64-v8a
apkupdater-service target set tablet 33 arm64-v8a armeabi-v7a
apkupdater-service target use handset
apkupdater-service target reset
apkupdater-service mirrors
```

Run Check after switching. Reset restores automatic selection on the next sync, with the legacy config as fallback. A changed profile invalidates the previous file grants on sync. Package metadata, ABI and signature checks still run at the destination. A developer project pattern may cover several architectures. Ambiguous equal matches need a narrower pattern. Exact direct subscriptions and tagged assets stay pinned. For unpinned configured mod assets, a unique version-number substitution can follow a changing filename. The module never infers patch parity from name similarity.

Mirror statistics are private. Each release route contributes a single latest sample for 30 days, capped at 600 entries. A verified package counts once. The table separates host families, domain suffixes and numbered website slots. Two neutral pseudocounts reduce noise. Suffix history is a weak hint for new hosts only. A challenge sets a temporary host cooldown for external links. Public wait controls are respected. Complete any login or challenge yourself and import the resulting APK. A different certificate still requires individual review.

## Preview 11 · eligibility before ranking

The second smart capability adds the installed version name, exact installed digest when matched, separate variant preferences and exclusions to sync2. Older clients can still read the catalogue. Pre-download needs current variant evidence and a new client. A changed sync token invalidates stale writes. File grants are rechecked against the current source and variant exclusions.

The client and server compare numeric version components and Android version codes independently. A lower code, a conflicting release number, an equal build, a different certificate, incompatible platform or unmatched edition cannot establish an upgrade. The catalogue retains permitted manual alternatives. The phone applies the latest local decisions again before an update reaches the installer. Do not infer patch equivalence from a matching identifier alone.

## Optional proactive cache

Off until enabled by the service account. Add a `prefetch` object in the private config if desired. Defaults are shown below.

```json
{"prefetch":{"limitMiB":1024,"perFileMiB":320,"rateKiB":2048,"days":3,"freshnessHours":24}}
```

Select **Pre-download** on Android, sync and try `apkupdater-service prefetch`. One invocation prepares at most one currently authorised direct developer, F-Droid or GitHub asset. The least recently tried mapping goes first. A recent phone sync, newer build, compatible target and matching installed certificate are required. The command skips stale policy, public test keys and review cases. It reserves disk headroom, uses a transfer speed cap and revalidates policy before publishing. An exact URL, asset timestamp, size and digest identify reusable bytes. The separate staging limit applies to unclaimed prefetch files. Files moved to the ordinary catalogue follow normal cache rules. Telegram reads and browser workflows stay on demand.

```sh
systemctl --user daemon-reload
systemctl --user enable --now apkupdater-prefetch.timer
systemctl --user list-timers apkupdater-prefetch.timer
journalctl --user -u apkupdater-prefetch.service -n 10
systemctl --user disable --now apkupdater-prefetch.timer
```

The optional hourly job runs at idle I/O priority with a CPU quota and a memory limit. Stop the timer before rollback or removal. The installer never starts it. Old clients do not opt into background preparation. Before downgrading the server, use a compatible client and restore matching pre-upgrade private state while disabled. A newer client suppresses monitor-only server queries if the older service lacks the capability.

### Release continuity

The optional compareInstalled list in profiles2 lets the paired client hash an installed APK once for a permitted profile with an edition and baseline. The client reuses the digest until that package changes. A recorded same-edition predecessor or a matching configured baseline with a corresponding edition label can link a newer file after an older release rolls off the feed. The phone independently checks the installed digest, variant identifier, signer, numeric progression and current policy. Keep baseline and edition mappings accurate. Unknown editions remain manual.

A feed edit preserves unchanged package queries. When the feed is incomplete, a permitted Telegram download from the previous seven days can be reconstructed from its successful job, package history and verified bytes. An unreferenced APK alone is insufficient. Recovery does not reset the source timestamp or the Telegram budget.

## Optional home route and acquisition limits

The existing pairing remains the fallback. In the private server config, optional `homeLan` and `homeClient` are private IPv4 strings for the server and expected phone, respectively. Reserve these addresses on the home network. If restricting the paired key by source address, the administrator must allow the specific client address on each route. Retain the same restricted command and host key. The package never edits SSH trust. A subnet match alone cannot prove home identity. The app checks the source address and SSH pin before issuing a command. VPN routing can prevent LAN use. Save an empty LAN override on Android to revert to Tailscale only.

Optional top-level `limits` settings use the following defaults.

| Setting | Default | Range | Purpose |
|---|---:|---:|---|
| freshSeconds | 1800 | 0–1800 | Successful listing reuse for ordinary checks |
| browserAttempts | 3 | 1–15 | Shared browser budget per check across mirrors |
| reserveMiB | 1536 | 512–32768 | Minimum free space before acquisition work |
| metadataMiB | 32 | 1–256 | Compressed listing cache after full checks |
| metadataDays | 7 | 1–30 | Public validator retention |
| partialDays | 7 | 1–60 | Abandoned digest-named partial file retention |

A single-app refresh rechecks listings subject to provider backoff, reusing matching verified files. A recent web listing with the same structured revision and profile can reuse the file for up to a day. An invisible change at a mirror with identical metadata may take that long to surface. Telegram budgets and cooldowns apply independently. A new request scope uses its own cursor check and preserves other matching cached posts.

Public validators require a fresh server response before reuse. A damaged validator forces a normal request. The metadata cap covers these validators only. Full checks never prune final APKs, private receipts or quarantine. Standalone prefetch remains opt-in with separate limits. APK transfers still check the full digest on the server and the receiving device. `doctor` reports counters from the most recent catalogue. Calls to a channel adapter can be cache hits, and browser attempts count dispatches rather than successful downloads.

### Interrupted checks

Protocol 2 advertises an optional recovery capability. Earlier clients keep using catalog2 or catalog3. A catalog4 request carries a random per-check identifier. If the response stream breaks, recover4 can read only that finished result, for up to five minutes. It rechecks the current policy token, target, source configuration, result binding and cached file metadata. It cannot start provider jobs, issue fresh download grants or extend their lifetime. A superseding check or changed state can invalidate recovery sooner. Files are still verified when served.

The connection screen can show aggregate browser attempts, channel checks, reuse, reassessment, deferred work, elapsed time and server limits. Counts refer to source checks and may include several per app. Limits stay host-controlled. Configure them in the private server configuration. No new service or scheduled task is required.

### Public mirror progression in 3.1.14

Listings are checked before opening Chromium. Only a unique application mapping qualifies. Unchanged verified files can satisfy a check. An outstanding listing keeps its place across ordinary checks, including a restart. Browser waits share the overall time limit but no longer exhaust the separate inexpensive metadata allowance. The configured browser-attempt limit still applies. No new timer or daemon is required.

The worker selects among the compatible controls actually offered. An untried mirror of this revision wins over a failed one regardless of historical success on other sites. Channel links retain per-post progress. A versioned APK name in a download disposition can contain an edition such as Premium. Paid routes, Play links and account challenges remain excluded. An owner-verification message means use the publisher page and associate the file after completing any required manual steps. A deferred check waits for a later authorised check.

### Mirror waits and transfers in 3.1.14

The worker accepts same-origin absolute or relative release links with the exact release path and version. It evaluates the variant information above numbered links, waits on visible positive countdowns and checks the enabled free control again before each click. A changed query token alone does not count as a new step. A wait that cannot fit the remaining budget can defer a known slow route to the next check.

Chromium stages the transfer in a private directory on the cache filesystem. After the browser finishes, the service checks the file header, size and digest and promotes it by rename. Package, ABI, signing and variant checks still govern catalogue use. This saves a second full-file copy without opening extra connections. Service-side throttles, account checks and interactive prompts remain in effect.

### Manage from Android · 3.1.16

Use **Home → Manage Custom Server** on an enabled paired phone. The existing restricted SSH command now accepts four additional protocol 2 operations.

* `manage2` reads service status, device target, configured app mappings, approved channel names, rolling request budget, cache usage, mirror outcomes and permitted result summaries. It makes no provider requests. Cache totals count files, not newly verified updates.
* `tune2 REV ATTEMPTS FREE MIB DAYS` sets bounded integer limits shared by clients of this service account. The host sets the maximum browser attempts, listing cache size and lifetime, and the minimum free space. The client can increase the free space reserve up to 32768 MiB. Changes take effect on subsequent checks. Returning to host defaults removes the corresponding overrides.
* `alias2 REV DATA` sets zero to six extra literal Telegram names for one existing mapped package. DATA is a URL-safe, unpadded base64 JSON object with `pkg` and `add`. An empty list restores the host mapping. This cannot configure a channel or change the package, website, signer or selected variant. Aliases change matching on subsequent permitted checks. Existing account limits still apply.

* `pilot2 REV ID PACKAGE` permits one host-reviewed candidate for one mapped app. `pilot2 REV 0 stop` stops it. The channel must already be accessible under its numeric broadcast ID. The service never joins channels. Existing policy, account checks, verification and budgets still apply. A pilot is separate from the permanent directory.

All writes use a nonblocking exclusive lease, compare the current revision and commit one private file atomically. A conflict requires reload. If a save is interrupted, reload to confirm its state. Host policies, credentials, account authorisation, service installation and provider registration remain local to Debian. Pair only clients you trust to edit these shared limits and aliases. Back up `client-limits.json` and `client-aliases.json` alongside your existing private files if present. Older services ignore both. No new process or scheduled job is required.

RockMods metadata comes from package-matched product pages and compatible version-specific download panels. Selected panel details are reused for six hours unless the listing or target changes. Advertised sizes, credits and features are supplementary evidence only. A page cannot change an APK identity, fingerprint or installation decision.

In 3.1.21 an explicit RockMods retry can recheck the version and compatible controls during a mirror wait, at most once per minute. New free slots can progress. A human check stays in the browser. The service can read the public DevUploads file card before that check and return a validated public page for manual completion. It never saves the single-use redirect as a handoff. Size labels from the page remain distinct from verified APK bytes. A package mismatch can show the publisher’s description but cannot start a file transfer.


### Telegram source suggestions

Normal permitted feed lookups retain at most 500 distinct publisher/post references for 180 days of recommendations. Data includes app, channel, timestamp, public username if available, and whether the reference pointed to an APK. No message bodies, sessions or extra requests are needed. An inferred publisher remains a lead. No release is verified by a forward.

To let the paired owner test a lead, add a private file `channel-candidates.json` in the service data directory with mode 600. Use a JSON object keyed by a verified numeric broadcast ID. Each value has a display `name`, optional public `handle` without @ and optional `targets` array of mapped packages. Keep reference-only feeds out. Entries are inactive until the owner confirms one channel and one app on Android. Only one pilot may be active across the account. Stop it in Telegram sources before removing a mapping or reverting the service. `client-pilot.json` holds that decision, and `publisher-history.json` contains local observations. Keep both private.

### Release policies and project discovery in 3.1.19

The existing protocol 2 profile response advertises `releaseRules` and `upstream2`. Older clients omit these fields. Preview 20 deduplicates identical rule objects in a request-local table. The service expands and validates references before computing the policy revision. History-dependent checks use the first page of GitHub releases and the latest endpoint, or the F-Droid package listing. An explicitly fixed asset tag stays fixed. A changed tag, a higher Android code or fresher upload cannot override installed lineage. The client rechecks its own current settings at download and installer handoff.

`upstream2` is a bounded project metadata lookup under the existing restricted command and writer lease. The client requests at most two unresolved packages per GitHub check. It checks tracking, device state, source policy and installation evidence before the request and again before saving suggestions. A discovery request allows at most three GitHub calls, twelve per rolling hour for the service and at most two searches per hour. One-hour backoff follows a provider failure. Conditional public metadata reads share the private ETag cache. The decision cache contains at most 256 records keyed by package and evidence, normally valid for a day or six hours after an empty lookup. No APK transfer, browser job, new token or timer is required for discovery.

Use **Source policies → Undo** for the last local edit. Before downgrading the service, finish any checks and revert advanced release policies or keep the client offline. Older services cannot evaluate these policies. Keep the last compatible service package and private configuration backup. Do not replace server credentials, transport configuration or Android app data.

### Explicit file requests
Preview 21 uses the optional rock4 capability for an individual RockMods download. A different advertised edition can be requested for manual review after an exact package listing match. Normal checks do not fetch another edition on their own. The restricted operation accepts the current policy revision, request ID and exactly one permitted package. It cannot take a URL, choose another provider or enable a disabled source. Signatures, package, architecture, browser limits, paid-route exclusions and installer verification still apply.

### Metadata-first checks and individual downloads

For normal RockMods and Telegram checks, manual apps and releases advertised at or below the installed version can appear without a browser or file transfer. Byte counts from verified files take precedence over attachment sizes and published size labels. A published version can establish a downgrade but cannot establish a safe update. The batch path still verifies plausible upgrades. Explicit pre-download settings remain in effect.

Clients supporting the optional \`post4\` operation can request a particular Telegram listing with the policy token, request ID, package and server-issued post key. The key is bound to the eligible channel, post, edit, document and mirrors. The operation rechecks permissions and the cached feed without a new channel search. Edits, expired cache entries and policy changes require refreshing the listing. Transfer and account limits still apply. Use a matching client for downloads from listings.
