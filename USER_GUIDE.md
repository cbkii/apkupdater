# APKUpdater · Preview 4

Install the signed **APKUpdater-Tracked-preview4.apk** over your previous preview. Check the SHA-256 against **SHA256SUMS**. Cancel if Android proposes removing the existing app. The regular APKUpdater package is independent. An existing preview keeps its data, Android Keystore key, rules, history, decisions, pending confirmations, subscriptions and scheduling choices.

## Everyday use

**Apps** opens with the complete installed list. Tap **Ignored** to track an app or **Tracked** to stop its checks. Ignoring keeps its source preferences. New installs start ignored. The first upgrade carries over saved private subscriptions and profiles, explicit app rules, watched or linked repositories and previous APKUpdater install records. Earlier explicit ignores take precedence. Simply having appeared in an old update check does not establish an opt-in. Review the Tracked filter after upgrading.

1. Type part of an app name or package. Choose **Tracked** or **Ignored**. Open **Filters** to combine System or User with Disabled, Store, source and policy. Store refers to installation via Play or Amazon. Source refers to permitted providers, including configured preferences on ignored apps. **All** clears the filters. **Reset** also clears search and selection. Sorting is separate.
2. Tap **Select**, then individual apps or **Select all**. This covers all current matches, including off-screen results. Changing search or filters clears the selection. **Track**, **Ignore** and **Sources** act on selected matches only. Bulk source changes do not start tracking.
3. Tap the sliders or shield beside an app for **Update sources**. Drag a handle or use arrows. Every source keeps its place even when switched off. The first enabled source has the highest priority among compatible matches. Switches update the draft immediately. **Reset** discards pending edits, **Use defaults** restores inherited source choices and **Save** applies the draft. Existing match decisions are separate.
4. Open **Details** for editions, single-app **Refresh**, pause, GitHub assets and matching. A missing profile or subscription requires setup. Enabling a provider cannot create a publisher mapping.
5. Open **Home → Q8B** or use the large check button for all enabled sources. Stop cancels the phone request. A server transfer in progress may finish. Open **Updates → Review** for comparison evidence and alternatives. Review-required files never join Update all.
6. Choose **Download & verify** to inspect package, version, signer and permissions. **Discard file** removes the temporary copy. **Open installer for review** hands off only after another check.

## Settings

- **Sources → Source priority** sets the global order and provider switches. Turning on a globally disabled provider from an app requires confirmation and can enable it for other tracked apps whose policies allow it. Cancelling leaves it off. An exclusive edition needs confirmation before it is cleared.
- **Sources → Q8B** controls the optional private repository. **Pairing and GitHub assets** contains the connection check and subscriptions. See the [Debian guide](backend/README.md) for initial setup. The client requires a pinned Tailscale server.
- **Update Checks → Q8B checks** controls participation in the existing schedule. No extra polling service is installed.
- **Installation → Verified APK installer** sets the default for reviewed files.
- **Backup and tools → Source policies** manages named groups, individual overrides, bulk editing, private import/export and undo. Select groups and review conflicts before applying. Merge preserves unrelated entries. Replace removes omitted rules. HMA templates provide membership only. Uninstalled entries remain dormant.

## Restrictions and recovery

You decide which sources to use. Groups are editable defaults. If several groups disagree, the source starts off. Enable it on a single app and save to override that source alone. This leaves other group members unchanged. **Use defaults** removes the app's source and ordering overrides. Changing the order never enables anything.

Older developer-only, modified-only and no-Play choices persist until you change them. A group can be renamed, duplicated, edited or deleted. A private feed can only check apps with matching profiles or subscriptions. Paused apps need **Resume** in Details. A failed transfer never enables a substitute.

Saved decisions are enforced locally. A paired enabled client coalesces edits and sends policy changes without starting a catalogue scan. If interrupted, the next private check synchronises before acquiring files. The server receives relevant private rules, not an export of all installed apps. Google Play exclusions apply inside APKUpdater. The independent Play Store has its own update controls.

**Export** writes private schema 2 policy JSON containing groups, priority, per-app rules and match decisions. Keep it private. The main settings backup covers tracking choices and store switches separately. Pairing and credentials stay on your device.

## Sources and matching

Under **Pairing and GitHub assets**, paste a GitHub release page to browse APKs or paste an exact asset URL. Select the intended installed app. **Track asset** saves the mapping. Use **Correct match** to replace a mistaken assignment.

- A link ending in `/releases/download/TAG/NAME.apk` follows that tag and filename.
- A link ending in `/releases/latest/download/NAME.apk` follows that filename on the latest release.
- The release browser requests public metadata directly. A paired check delegates acquisition and inspection to the server. Unpaired GitHub checks use the phone and compare GitHub digests or, when missing, asset ID, timestamp and size. Replacements without a digest or changed metadata can be missed.
- No file is executed during inspection. A changed file at the same Android version code may be a rebuild. Different DEX hashes alone cannot establish the runtime effect.

Use **Confirm / prefer**, **Only this edition**, **Prefer publisher**, **Only this provider** or **Ignore this match** in Details. **Skip** refers to a revision. **Reset match decisions** clears matching and skip choices. Provider exclusions and explicit priority remain editable in Policies. Correction never changes the package embedded in an APK. An incompatible file still requires a different build.

The private repository must support protocol 2. Initial pairing requires a dedicated app public key approved by the server operator and the verified server pairing code. Keep strict host verification enabled. A private check sends effective private provider choices for managed packages, their installed codes and public signer digests, explicit tracked GitHub links, match decisions and limited install receipts. Raw templates and the full installed application list stay on the device. Local changes are applied immediately and synced on the next check. If a revision conflicts, inspect local choices before choosing **Replace server rules with local choices**. Separate local policy files are needed to recover full group definitions.

## Review, retry and install

**Refresh** checks one application. A queued job needs another check. A mirror may require human verification or have no supported download control. Use **Source** to visit the publisher yourself and **Details → Import APK** for a manually obtained file. Verify the actual origin. Expected digests are enforced when known. An unverified listing alone never establishes compatibility.

**Installation → Verified APK installer** remembers **Always ask**, **Android system** or **App Manager**. A reviewed file lets you change that choice for one installation. App Manager must be installed and its installer activity enabled. For supported split archives choose App Manager. The preview checks package, code and signer across APK entries. Complex bundles, expansion data and unverified sets may be held. Confirm the appropriate split set in the installer. Ordinary repository installations retain their existing flow.

Android makes the final installation decision. A public test key does not establish provenance. An embedded APK needs separate review. A valid rotated signer still needs platform approval. A different signer without a compatible rotation or a lower Android code requires the correct release for your installation. Keep the installed edition and data. Never uninstall just to clear an error.

Cancel to leave the app untouched. A return from the installer is inconclusive until installed bytes are confirmed. Use **Home → Q8B** after a delayed installation. Review pending files again after a failed transfer, stale result or changed policy. Scheduled checks are optional and require both normal scheduling and **Include in scheduled checks**. No automatic installation is added.

## Reading the evidence

A source label describes where a file came from. It does not authenticate the publisher. A public signing key can be reused. Patch-family strings are clues and an exact owner build record is stronger evidence. The server can compare a configured baseline, previous offer and a matched upstream file when those artefacts are available. Equal class lists cannot establish equal behaviour. A missing comparison means unknown. APKUpdater checks installed bytes locally and never needs to upload your installed APK.

If Q8B is busy, let the check finish and refresh. An offline, disabled or expired source cannot authorise installation from stale results. Manual checks cannot override Telegram budgets or waits. Challenges need owner interaction on the original source. Downloads are never opened as programs on the server.

## Recovery

Use **Source policies → Undo** or import a previous private export. To pause private checks, disable Q8B in Sources. Keep the pairing intact. Forgetting the server clears the local key and requires new approval. A lower version code generally cannot replace this build in place. Keep the signed preview and use a higher-code corrective build if needed. Reverting the server or guide does not revert APKs or app data.
