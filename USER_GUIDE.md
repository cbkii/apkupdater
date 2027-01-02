# APKUpdater · Preview 23

Install the signed **APKUpdater-Tracked-preview23.apk** over your previous preview. Check the SHA-256 against **SHA256SUMS**. Cancel if Android proposes removing the existing app. The regular APKUpdater package is independent. An existing preview keeps its data, Android Keystore key, rules, history, decisions, pending confirmations, subscriptions and scheduling choices.

## Everyday updates

1. On first use, open **Apps**. Tap **Track** beside each app you want to keep up to date. Use **Select** for several at once. You can leave all preferences at their defaults.
2. Tap **Home → Check for updates**. **Check one source** opens the individual tiles. A cancelled, partial or single-source check leaves the last full check time alone. A failed source can leave an earlier result visible.
3. In **Updates**, tap **Update** on one app or **Update All** for a batch. The count is the number of eligible apps. Tap **Why?** to see which apps need an individual decision. Confirm in your installer.

When several matching upgrades are available, **Compare** shows the installed version and the alternatives. **Use once** selects a specific release for this session, including Update All. **Use my usual choice** resets it. If that file disappears, check the current options again. **Prefer** saves a source for future checks, keeping other allowed sources available. Neither option changes the installed edition automatically.

## Read the Updates list

Each app has one card. The version at the top is installed. The larger version, edition and **From** line identify the release for the button below. A missing edition or version is labelled explicitly. Tap the summary above the cards for the colour key and any saved source issues.

- **Green · Matching update or Newer version** means an update fits your rules. **Update** continues through file checks and your installer. Green is not a security guarantee.
- **Amber · Check first** can mean another edition, a rebuild or an unverified listing. **Download** prepares that particular file for review. If the site requests a browser check, tap **Open mirror** or use **Compare → Open site**, then **Import APK**. A saved file shows **View APK** and is checked again. A website-only release may offer **Open source**.
- **Red · Compatibility risk** can mean a different signer, a public test key, an older build or a mismatched package. Read the warning. Android can refuse installation. A mismatched package cannot be installed from that card.

**Compare** on a card opens that app’s current choices. Check its installed version, see release details, use **Update preferences** to change sources, or **Check again** to refresh just that app. The release menu has preference, restriction and skip actions. For a detailed comparison select one or more server files, then tap the comparison count.

A comparison-only card cannot enter Update All or increase the update badge. The batch counts eligible apps once even if several providers have the same release. The list can include saved results without a new network check.

## Check one app and get a file

1. Open **Apps**, tap the app name and choose **Check for updates**. Only tracked, active apps use this action. The check uses the app’s enabled sources. Other apps keep their results.
2. For a matching upgrade tap **Update** in the app details or in **Updates**. For another edition, stay in the app details and open **Compare releases**. Tap **Download APK** on the specific release you want. **View downloaded APK** checks a saved file again. A file request for a RockMods listing uses only that site on companion 3.1.21.
3. Check the downloaded version, edition and certificate. Tap **Open in** with your installer’s name or **Change installer** for this file. Android can reject a different signing certificate even when the APK itself is valid. Never remove the installed app to work around an error.
4. To prefer this source or edition, use the release menu or **Remember this choice** after verification. A source preference orders matching candidates. A preferred edition does not approve an automatic switch. To undo matching preferences use **History and app details → Reset matching rules**.

### When the download needs your browser

If the listing still shows **Retry download**, tap it once. When a mirror requires verification, tap **Open mirror**, complete the site's check and save the file. In APKUpdater, use **Updates → Compare → Import APK** on that exact release. **Retry server** rechecks the publisher's free choices while respecting mirror waits. Repeated taps within a minute may share the same result. **View listing** opens the source if the advertised package differs. Use **Import local APK** for independent inspection of a different package.

The left version is installed. The right version is offered. **DOWNGRADE** means an older version or Android build. Cards offering only older versions appear at the bottom. Tapping **Downgrade…** asks before opening the page or preparing a review. It cannot auto-install or enter **Update All**.

For Telegram and RockMods, advertised sizes and version details can appear before any file transfer. A published version can rule out an upgrade. It cannot authorise one. A normal check can leave a manual or non-newer release at the listing stage. A plausible batch upgrade or an explicit pre-download can still need a transfer to verify eligibility. **Download** requests the file for inspection.

## Versions & releases

Choose **Apps → an installed app → Update preferences → Which releases?**. Keep the current release type to keep the installed release channel and look for a compatible upgrade. Choose **Apply** to return to preferences and **Save** to finish. **Include in Update All** controls batch updates. Expand **More options** under **How to update** to change installer or choose monitoring and pre-download. Under **Where to look**, drag or use the arrows to change priority.

- **Release type** narrows the possible releases. A beta stays on its beta line. A different channel can be explored without making a cross-channel build an automatic upgrade.
- Under **More options · timing, versions and files**, **Version** selects the latest compatible build, the publisher’s latest marker, a previous release, a previous minor line, a release lag or an exact version. For example, with 2.26.13, 2.26.11 and 2.25.12 available, previous minor selects 2.25.12 from 2.25.3. Previous release selects 2.26.11. Missing history leaves no recommendation.
- Open **More options → Branch, range and timing** for a branch such as **2.25**, inclusive numeric limits, minimum age or a temporary deferral. The later of publication and file modification sets the age. An unknown publication date cannot satisfy a minimum age.
- **Sort by** changes the ordering of eligible releases. A later date or a different hash alone cannot prove a version upgrade. Turn off history fallback to stop if the leading release fails the filters.
- **Filter releases and files** matches titles, tags, notes, version strings, filenames, editions, architectures and flavours. All filters apply. Missing fields cannot satisfy a rule. Advanced patterns support simple character classes, anchors and one quantifier. Avoid groups, backreferences and repetition counts.
- **Preview matches** uses cached examples, with no network requests. Tap a file family or edition to derive a filter. Inspect the examples again before saving. A rule match still requires a compatible installed edition, package, signature and higher Android build before handoff. If examples are empty, check the source once and reopen the editor.

**Use inherited settings → Apply → Save** removes the app override. Configure defaults under **Settings → Sources → Source priority → Which releases?**. In **Settings → Backup and tools → Source policies**, edit a named group or export and import the policy file. App overrides take precedence over the last matching named group, then the global rule. For bulk edits, select apps, open the source editor, apply the version rule and save the selection. Only selected apps change. Source exclusions still apply.

### GitHub projects

Open **Which releases? → More options → GitHub project**. For tracked and enabled apps with GitHub allowed, review the evidence, open a project, select it, dismiss it, or paste a corrected owner/repository and save. Manage existing linked assets in **Update sources**. Reset project choices to clear manual choices and dismissals. A verified exact release file can supply a project automatically for an otherwise unmapped app. Name similarity, a namespace and a README reference are insufficient.

A paired server running 3.1.17 or later advertises discovery support on the next policy sync. Check GitHub to use it. The optional lookup sends package identity, source hints, choices and available public signing and APK fingerprints to the paired host. That host may search for a public package identifier on GitHub. Disable GitHub to exclude this lookup. No Telegram search is performed for it. Without a server, the built-in repository list and already available local app and F-Droid evidence remain usable.

**Apps → Filters → Update health** highlights issues such as newer releases filtered out, ambiguous files, stale listings and project moves. Check the project before accepting a new mapping. Previews are bounded samples. GitHub checks use the recent releases page plus the publisher’s latest endpoint. Providers without trustworthy history, dates or per-file metadata cannot satisfy every rule. Replaced builds and alternative editions remain manual where available. A newer version found on a different channel will not automatically replace your installed channel.

## Manage the Debian companion from your phone

Under **Home → Check one source**, the **Custom Server** tile checks for releases. The **Manage Custom Server** button below the Home tiles opens the controls. You can also use **Settings → Sources → Manage Custom Server**. If you renamed the source, look for your chosen name.

**Reload status** contacts the paired service without searching providers. It reports the service version, route and Android target. **Check updates** opens **Updates** and starts the same check as the server tile. Use the back arrow to move up one level inside management.

- **Apps and releases** lets you search by name or package. Pick an app to see its mappings, check it individually or open its usual app settings. Add extra Telegram names only for an existing mapping. Separate names with commas. Clear the field and save to revert. Changes affect subsequent permitted checks on this service account.
- **Server results** lists pending work first. Show all to see cached results too. Use **Retry** when available, or tap the row to compare releases. An available file may be an older version or an alternative.
- **Telegram sources** lets you switch and reorder individual channels by stable ID. Tap **Save channels** after editing. **Confirm sync** asks the paired service to confirm the saved rules without running acquisition. Other providers keep their slots. Per-app restrictions still apply. **All sources and policies** changes priority across provider types and opens subscriptions and group rules.
- **Suggested channels** distinguishes private leads from actual forwarded releases. App coverage gaps mean a missing cached file, not proof that a publisher has a better one. Dismiss or restore locally. Choose a tracked app from the drop-down. **Review pilot** shows the exact scope before approval. Only host-reviewed leads qualify. One pilot at a time, one app only. **Stop pilot** under Telegram sources removes it. No channel is joined. New channel approvals never change your installed variant or authorise installation.
- **Acquisition and scheduling** shows the last job, Telegram usage or cooldown, and observed mirror results. Choose **Acquisition preferences** for participation and **Android update schedule** for timing.
- **Storage and browser limits** sets tighter host limits for all paired clients. Tap **Use server defaults**, then **Save limits** to reset them. If another client makes an edit, reload and review the current settings before saving again.
- **Home Wi-Fi and routing** controls network selection. **Pairing and name** manages the public key and tile name. Keep existing pairing on upgrade.

Management needs companion 3.1.16 or later. Initial host installation, account login and authorisation of new providers remain server tasks. No root grant is needed for these controls.

RockMods labels combine the product description with the matching download option. **Listed** means the site supplied a size. Once a file is inspected the app uses its actual byte count. Publisher claims and credits do not prove compatibility, features or authorship.

## Smart groups

Go to **Apps → Filters → Smart groups** to filter, or **Group by → Smart groups** for collapsible sections. An app can appear in several sections. Select all counts distinct filtered apps. Review bulk changes before saving. No match means Unclassified. Tap a row and open **Smart groups** to see why it matched. Choose Include or Exclude for a persistent correction, or Automatic to follow the evidence again.

In **Settings → Backup and tools → Source policies**, expand **Smart groups**. Edit a group, choose any combination of signals, inspect members, change its default order and switches or move it first. Matching uses any chosen signal. The first matching order leads when there is no explicit order. App, manual group and custom global priorities take precedence. Disabled defaults combine across groups. An explicit app override can change a group default within the existing global and source restrictions. A switch here never turns on a global provider. Policy export includes rules and corrections. Keep exports private. Undo restores the previous policy.

For detected Xposed modules, **Add source** can fill in the conventional repository URL. Verify the project and signer before following it. A module descriptor inside an installed APK indicates a possible companion. Flashable ZIPs are outside the APK install flow. Store installer records do not prove origin. Catalogue evidence reuses ordinary permitted checks and expires after 30 days or an app change. A purchase price or priced in-app products describe monetisation, not the installed edition. No extra Play lookups run for classification.

### Optional on-device scan

In **Settings → Backup and tools → On-device access** or **Apps → Filters → On-device access**, tap **Scan with root**. On upstream Magisk 31.1, use **Superuser → +** and search **com.apkupdater.tracked**. The main list only shows configured policies. A new request may return immediately without a prompt. Revoke the grant afterwards if you only want a single scan. You can also scan from **Settings → Backup and tools → Source policies → Smart groups**. Scanning is independent of the installer. Normal checks and startup never request a scan.

- **Superuser allowed** matches an unexpired Magisk allow row to a single installed app UID. Shared UIDs, denied requests and unrelated profiles do not count. Declaring a root permission alone is weaker evidence.
- **Vector / LSPosed** matches registered module packages and separates enabled from disabled. The scan does not read target scopes. A configured module may still be inactive at runtime.
- **Installed Magisk modules** lists module IDs, including disabled modules and pending removals. Only exact package or bundled descriptor matches associate modules with APKs. A standalone ZIP never becomes an APK update.

The existing Root tools, Xposed modules and Module companions groups use this evidence. Filter by **On-device access** for direct matches alone, or select specific scan signals in a custom group. Your exclusions, priorities and tracking decisions still apply.

**If APKUpdater has no grant**, you can instead use the optional [Termux helper](tools/apku-scan). It needs an existing Termux root grant, Python, and the Termux sqlite package for Vector. Review the file and run it with Python in Termux. Keep its output private. In APKUpdater choose **Apps → Filters → On-device access → Import device scan**, then **Termux → APKUpdater → Device-scan.txt**. Pick only a file you generated on this phone. The import checks the package and UID together, rejects scans older than 24 hours and labels the result as imported. Regenerate after permissions or apps change. Clear scan does not remove the Termux source file.

The last successful snapshot stays in private, backup-excluded device storage. The server receives no grant or module lists. Refresh after changing permissions, modules or APKs. An unavailable manager is reported separately. If a previously available manager cannot be read, the previous snapshot stays in place. **Clear scan** removes the snapshot. Revoke any persistent approval separately in your root manager.

## Everyday use

**Home → Check for updates → Updates → Update All** prepares eligible apps. The number counts apps once, even when multiple providers have releases. For one app use **Update**. **Compare** shows edition details, including lower versions and manual alternatives. Open the card menu to skip a release. **Arrange home tiles** changes layout only. A long-running check shows elapsed time and a square stop icon. You can switch tabs while it runs.

The paired server can return a completed response once more after an interrupted transfer. This reads the original result without repeating the acquisition. If unavailable, check **Settings → Sources → Manage Custom Server → Home Wi-Fi and routing → Test connection**. Expand **Acquisition and scheduling** for the last job. A deferred check means that a source still needs checking. Open the relevant app and use **Refresh releases**.

**Apps** opens with the complete installed list. A tinted row with an open eye is tracked. Tap the crossed-out eye to start tracking or the open eye to ignore. Ignoring keeps its source preferences. New installs start ignored. The first upgrade carries over saved private subscriptions and profiles, explicit app rules, watched or linked repositories and previous APKUpdater install records. Earlier explicit ignores take precedence. Simply having appeared in an old update check does not establish an opt-in. Review the Tracked filter after upgrading.

1. Type part of an app name or package. Open **Filters**. Choose any values within one category and combine categories to narrow results. For example, select **Tracked**, then **App type → Disabled**. Installation origin, enabled sources and sources with cached offers are distinct. Unknown means evidence is missing. **Group by** builds collapsible sections with counts. Select a section or use **Saved filters** to name and reopen a view. **All** clears filters. **Reset** also clears search and selection.
2. Tap **Select**, then individual apps or **Select all**. This covers all current matches, including off-screen results. Changing search or filters clears the selection. **Track**, **Ignore** and **Sources** act on selected matches only. Bulk source changes do not start tracking.
3. Tap the app name and open **Update preferences**. Drag a handle or use arrows. Every source keeps its place even when switched off. The first enabled source has the highest priority among compatible matches. Switches update the draft immediately. **Reset** discards pending edits, **Use defaults** restores inherited source choices and **Save** applies the draft. Existing match decisions are separate.
4. Tap a row to manage the installed edition, track or pause checks, search for updates, compare releases and see history. **App info** opens Android settings. Tap **Update preferences** for behaviour, installer, priority and linked repositories.
5. Check **Home → Check one source → Custom Server**, or use the large check button for all enabled sources. Stop cancels the phone request. A running server transfer can still finish.
6. Open **Updates → Update**. APKUpdater retrieves and verifies the selected APK and opens your chosen installer. For an advisory, read the warning and choose **Open in** with the installer name if you want to proceed. For comparison or an alternative edition use **Compare**.
7. **Update All** shows a count of eligible applications. App Manager receives verified single APKs together in a queue. Confirm each installation as required. The Android installer receives one at a time. **Retry incomplete** retries preparation or launch failures. It skips files already handed to the installer.

**Awaiting installation** means APKUpdater is waiting for Android to report a change and checking the installed APK or split files against the verified download. You can **Stop waiting** without cancelling the external installer. After two minutes without progress (up to 15 minutes per handoff), active checks stop. Choose **Check status** in the queue or reopen APKUpdater to check again. Pending installations can still be confirmed for up to 24 hours, including after a restart. If you cancelled in the installer, check its status before starting a new update.

**Missing a result?** Check the app’s tracking and sources, then use **Apps → app → Check for updates**. A paused app or excluded source stays out of the feed. A provider outage can leave earlier results visible. Check the status above the list for source issues.

A rolling feed can replace the old file. When available, the server compares the phone’s installed digest with a matching edition record. Changes to other apps’ searches no longer clear unchanged Telegram results. A recent verified file can return even if its post has left the feed. A cached result does not guarantee that the publisher has no newer release.

## Choose how each app updates

Use **Apps → app → Update preferences** on a single app or **Select → Sources** for several. Set the default in **Settings → Sources → Source priority** and use the policy editor for group rules. An individual setting takes precedence over group defaults. Choose **Inherit** to remove that override.

| Choice | During checks | During Update All |
| --- | --- | --- |
| Ignore (eye icon) | Skip this app | Skip |
| Monitor | Look for releases without fetching APKs | Skip |
| Manual | Allow individual updates | Skip |
| Update All | Check normally | Include eligible updates |
| Pre-download | Also allow optional server preparation | Include eligible updates |

Pre-download needs a recent sync and the optional Debian job. The job prepares eligible direct developer, F-Droid and GitHub assets. Telegram and browser downloads stay on demand. Setup and target selection are in the [server guide](backend/README.md). A server profile guides selection. The phone still verifies the actual file.

Choose a different installer per app when needed. Update All prepares up to three files in parallel, groups compatible single APKs by installer and hands off APKUpdater itself last. A failed file does not cancel other downloads. Cancel a running transfer from its row. After handoff, use the installer to cancel. Check the results before retrying if Android closed the updater. An advisory that needs a decision remains available individually.

**Apps → Filters → Update health** highlights repeated failures, inactive sources, stale descriptions, mirror or match problems and alternatives. Try **Apps → app → Check for updates** for one app. Open **Compare releases**. A publisher challenge needs your interaction. Use the original source and associate the file with that listing. A Telegram limit applies to manual retries too. Wait for the allowance to return.

## Settings

- **Sources → Source priority** sets the global order and provider switches. Turning on a globally disabled provider from an app requires confirmation and can enable it for other tracked apps whose policies allow it. Cancelling leaves it off. An exclusive edition needs confirmation before it is cleared.
- **Sources → Custom Server** controls the optional private repository. **Manage Custom Server → Pairing and name** contains **Server display name**. Clear it and save to restore **Custom Server**. Renaming preserves pairing, source order, policies and subscriptions. See the [Debian guide](backend/README.md) for initial setup. The client requires a pinned Tailscale server.
- **Update Checks → Custom Server checks** controls participation in the existing schedule. The phone starts no extra polling service. **Refresh before download** is off by default. Turn it on to refresh selected listings before transfer. A failed or stale transfer can trigger a targeted recovery check even when the switch is off. A changed file may require a fresh selection.
- **Installation → Default APK installer** sets the default for eligible APKs. App overrides take priority. Native sources that cannot hand a file to the selected installer retain the original Android, root or Shizuku path. Splits require a capable installer.
- **Backup and tools → Source policies** manages named groups, individual overrides, bulk editing, private import/export and undo. Select groups and review conflicts before applying. Merge preserves unrelated entries. Replace removes omitted rules. HMA templates provide membership only. Uninstalled entries remain dormant.

## Restrictions and recovery

You decide which sources to use. Groups are editable defaults. If several groups disagree, the source starts off. Enable it on a single app and save to override that source alone. This leaves other group members unchanged. **Use defaults** removes the app's source and ordering overrides. Changing the order never enables anything.

Older developer-only, modified-only and no-Play choices persist until you change them. A group can be renamed, duplicated, edited or deleted. A private feed can only check apps with matching profiles or subscriptions. Paused apps need **Resume** in Details. A failed transfer never enables a substitute.

Saved decisions are enforced locally. A paired enabled client coalesces edits and sends policy changes without starting a catalogue scan. If interrupted, the next private check synchronises before acquiring files. The server receives relevant private rules, not an export of all installed apps. Google Play exclusions apply inside APKUpdater. The independent Play Store has its own update controls.

**Export** writes private schema 2 policy JSON containing groups, priority, per-app rules and match decisions. Keep it private. The main settings backup covers tracking choices and store switches separately. Pairing and credentials stay on your device.

### Portable source packs

In Apps, select one app or several, open **Update preferences → More options → Source pack** (bulk **Sources → Source pack**) and choose **Preview a pack**. Use a version 1 source pack here. Full policy backups and HMA templates still belong in the existing policy editor.

1. Bind numbered channel slots to existing channels. Check the numeric ID when titles match. An empty priority slot has no effect. A slot marked **exclude** must be bound.
2. Inspect changes per app. The pack reorders the listed providers within their existing positions and adds any exclusions. Other providers retain their positions. Apps with preferred or exclusive editions are skipped. Keep custom forks out of the selection if they have no saved pin.
3. **Use in draft** stages changes. **Reset** discards them. **Save** commits locally through the normal policy flow. The policy editor's **Undo** restores the preceding saved policy.

For export, select a single app and use **Export pack**. The default shares priority only. The checkbox also exports app and group restrictions as exclusions. Account access, channel identities, installed apps, global switches, personal mappings, release history and specific subscriptions stay local. A pack cannot enable a provider or start tracking. A future format, unknown field, invalid binding or duplicate provider fails validation.

## Sources and matching

### Home Wi-Fi and mobile data

1. Open **Home → Check one source → Manage Custom Server → Home Wi-Fi and routing**. Turn on **Prefer LAN at home** and check the server’s private IPv4. **Load server default** uses the last suggested address from the paired host.
2. Connect to your home Wi-Fi and tap **Use current Wi-Fi**. You can also enter your router address and prefix manually, for example `192.168.1.1/24`. This is the router, not the server. If the host restricts the phone address, reserve that address in your router.
3. Tap **Save and test**. **Test connection** checks the current settings without starting acquisition. Check the authenticated route. Turn off the switch and save to use only Tailscale.

The app matches the router address and prefix on an active Wi-Fi network. It checks the phone address if required and the server must be on that subnet. An existing host with a specific phone address can remember the router after successful LAN authentication. No location permission is needed. Router addresses can repeat on other networks, so both routes verify the same paired SSH identity. Mobile data, ambiguous routes, a mismatch or an early LAN connection failure use Tailscale. An interrupted command or transfer is never replayed on another route. Retry it explicitly.

### GitHub assets

Open **Apps → app → Update preferences → Add source**. Paste a GitHub repository, release or direct APK link. **Follow repository** adds a normal native feed. **Choose a GitHub APK** lists release files when permitted. Pick an exact edition and architecture. **Latest matching file** follows that filename on subsequent latest releases. Select **Only** and the tag to pin a specific release. A GitLab repository uses its native feed.

**Link APK** records the mapping without changing tracking. A linked app is protected from unspecified store fallback. Check your effective order and global switches if it has no eligible sources. Exact links use the paired server when present and Android when unpaired. An unavailable paired server does not silently redirect acquisition.

Manage existing subscriptions in **Settings → Custom Repositories → GitHub APK links**. Repository list export and import include these mappings. Keep exports private. Removing a mapping does not remove the app or reset its source protections.

- A link ending in `/releases/download/TAG/NAME.apk` follows that tag and filename.
- A link ending in `/releases/latest/download/NAME.apk` follows that filename on the latest release.
- The release browser requests public metadata directly. A paired check delegates acquisition and inspection to the server. Unpaired GitHub checks use the phone and compare GitHub digests or, when missing, asset ID, timestamp and size. Replacements without a digest or changed metadata can be missed.
- No file is executed during inspection. A changed file at the same Android version code may be a rebuild. Different DEX hashes alone cannot establish the runtime effect.

### Choose a variant and a source independently

Open **Apps → tap an app** and tap the menu beside a release. **Prefer edition** or **Prefer source** puts that choice first. **Restrict** excludes competitors. **Exclude this variant** persists across revisions. **Skip this release** applies only to those bytes. Undo it in the release menu. Use **Reset matching rules** to clear the app’s match settings or **History → Reset match decisions** to clear skips too. App-level tracking and provider switches remain separate.

The installed file anchors an edition when a matching catalogue digest is available. A different variant stays a manual choice, even if you prioritise its source. If the preferred variant is absent, check the app again later. Switching publishers, signers or release tracks may require a manual decision.

A higher Android code cannot turn a lower release version into an upgrade. A reused code, unchanged numeric version, incompatible signer, ambiguous file or unknown modified edition stays outside the automatic queue. **Apps → Details** keeps permitted alternatives available for manual download and review. The standard sources use their listing evidence first. The verified queue checks the actual APK again before handoff.

Keep the Debian companion updated for two-way variant rules. During an outage the phone continues applying saved rules. Check Custom Server after reconnecting. Only replace server rules on a conflict if the local choices should win.

Each configured broadcast has a stable identity, even if the public handle changes. Settings use cached titles and handles where available. **Post** opens the release in Telegram when the server can confirm the reference. A private post requires access through your own Telegram account. A publisher or original post may be unavailable when forward details were hidden. Historical mirror downloads without an exact match retain their source link only.

The private repository must support protocol 2. Initial pairing requires a dedicated app public key approved by the server operator and the verified server pairing code. Keep strict host verification enabled. A private check sends effective private provider choices for managed packages, their installed codes and public signer digests, explicit tracked GitHub links, match decisions and limited install receipts. Raw templates and the full installed application list stay on the device. Local changes are applied immediately and synced on the next check. If a revision conflicts, inspect local choices before choosing **Replace server rules with local choices**. Separate local policy files are needed to recover full group definitions.

## Updates and exceptions

The queue chooses one eligible release per installed app. A preferred edition and explicit source order take priority. Skipped releases, watch-only apps, disabled sources, known signer conflicts, public test keys and same-code or older server releases stay outside automatic selection. Use an individual action to review a warning. Android verifies the actual signature and version at installation. APKUpdater never removes the existing app to make a downgrade or signer change work.

A mixed batch continues when an individual download fails. Use **Cancel** during preparation. After handoff, cancel in the installer. **Stop waiting** stops tracking that handoff and cannot withdraw a file already delivered to another app. APKUpdater compares installed bytes before reporting success. Some stores, split packages and archive workflows still use their original installation flow and separate progress.

A cached offer can be retried from the card or **Compare → Retry download**. The server checks current source permissions and the exact SHA-256. If the file is missing the app requests a fresh listing for that package. A replacement digest requires a new selection. **Retry check** refreshes a listing without verified bytes. For busy servers wait for the current scan to finish. Check pairing under **Settings → Sources** if the server stays unavailable.

Labels such as Premium and Pro can describe the app. Free mirrors are tried independently. Paid-only links and store redirects are excluded. A login or verification challenge needs your input on the original site.

## Review, retry and install

Use **Apps → app → Check for updates** for one app. Open **Compare releases**. Tick **Select** beside one or more versions. Tap **Compare** beside a selection to see the installed baseline and the choices in columns. Scroll sideways for extra releases. **Differences only** hides equal values. Open **What changed** for permission changes and modification clues. **Source & verification** includes technical evidence.

- **Import local APK** uses the file icon in Apps or Android Open with / Share when offered. Start in Downloads. If the provider hides the file, use **Show all files**. This inspects a private copy offline. It checks package identity, installed bytes and known hashes. Delete cached copies from the import list without changing the original.
- **Associate downloaded APK** is in the release menu. Use it when a download required browser interaction. The package must match the chosen listing and a known digest must match exactly. Without an expected digest the association is unconfirmed.
- A queued job needs another check. Mirror challenges require owner interaction. A listing alone cannot establish compatibility.

**Installation → Default APK installer** remembers **Always ask**, **Android system** or **App Manager**. A reviewed file lets you change that choice for one installation. App Manager must be installed and its installer activity enabled. For supported split archives choose App Manager. The preview checks package, code and signer across APK entries. Unsupported archives and invalid sets cannot be handed off. Confirm the appropriate split set in the installer. Without an installer preference, standalone downloads keep their original flow.

Android makes the final installation decision. A public test key does not establish provenance. An embedded APK needs separate review. A valid rotated signer still needs platform approval. A different signing certificate or lower Android code can prevent an in-place update. **High risk** remains actionable for verified files. Choose your installer and tap **Open in** with the installer name. A warning never authorises a background installation. Incorrect packages, digest mismatches, invalid files and prohibited sources remain blocked. APKUpdater never removes the existing app to force an update.

Cancel to leave the app untouched. A return from the installer is inconclusive until installed bytes are confirmed. Use **Home → Check one source → Custom Server** after a delayed installation. Review pending files again after a failed transfer, stale result or changed policy. Scheduled checks are optional and require both normal scheduling and **Include in scheduled checks**. No automatic installation is added.

## Reading the evidence

A source label describes where a file came from. It does not authenticate the publisher. A public signing key can be reused. Patch-family strings are clues and an exact owner build record is stronger evidence. The server can compare a configured baseline, previous offer and a matched upstream file when those artefacts are available. Equal class lists cannot establish equal behaviour. A missing comparison means unknown. APKUpdater checks installed bytes locally and never needs to upload your installed APK.

If Custom Server is busy, let the check finish and refresh. An unavailable or disabled source cannot authorise a new transfer. Manual checks cannot override Telegram budgets or waits. Challenges need owner interaction on the original source. Downloads are never opened as programs on the server.

## Recovery

Use **Source policies → Undo** or import a previous private export. To pause private checks, disable Custom Server in Sources. Keep the pairing intact. Forgetting the server clears the local key and requires new approval. A lower version code generally cannot replace this build in place. Keep the signed preview and use a higher-code corrective build if needed. Reverting the server or guide does not revert APKs or app data.
