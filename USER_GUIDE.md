# APKUpdater Tracked · Preview 2

Upgrade Preview 1 in place by opening **APKUpdater-Tracked-preview2.apk** from the maintainer draft. Check the SHA-256 against **SHA256SUMS**. Cancel if Android offers to remove the existing app. Keep the same package, key and data. The regular APKUpdater installation is independent.

## Start here

1. Open **Tracked** from Home or Updates. An existing pairing carries over. Do not forget it or generate another key.
2. Open **Policies → Import** to load your private JSON if you have one. Review the group counts and conflicts. Choose **Merge · use incoming** to apply your file's priorities while keeping unrelated local entries. Tap **Apply preview**.
3. Return to Tracked and tap **Check**. With a private server configured, keep its network route connected. A first run can take several minutes. Subsequent checks reuse files and previous analysis.
4. Filter by app or publisher. **Ready** lists offers available for review. Expand **Details** for alternatives, source order, acquisition stage, compatibility, earlier releases and confirmation history.
5. Select **Download & verify**. Read the identity, version, signature, permission changes, file digest and warnings. Stop here to test safely. **Discard file** removes the reviewed temporary copy.

## Policies

Open **Policies → + Create group**, type a name, choose eligibility, search by application name or exact package, select members and save. Select all operates on the filtered set. Edit a group to rename, duplicate or delete it. **Select apps · bulk override** writes the chosen rule to the selected apps. Existing per-app rules can be edited individually.

- **inherit** adds no eligibility constraint. Existing tracked subscriptions have a protective default that excludes ordinary stores.
- **standard** allows ordinary APKUpdater providers subject to the global repository switches.
- **modified** permits private mod feeds and your explicitly tracked direct assets.
- **developer** permits configured projects and your explicit direct assets. You are responsible for choosing a genuine developer or intended fork.
- **selected** permits only checked providers. An empty selection blocks all.
- **no-play** excludes Play. **paused** blocks all providers. The card's **Pause** switch is an independent hold.

All matching restrictions apply together. A denial wins over a preference or an app override. A missing feed never adds another provider. Provider order is configurable globally, per group and per app. Tap a provider to move it first. For ordinary Update all, an explicit store preference comes before previous installation provenance.

Local restrictions survive loss of connectivity, removal of an asset and forgetting the private server. To release a retained package back to ordinary stores, explicitly apply **standard** and check any other restrictions. These controls apply inside this preview only. Other updaters, Android and the Google Play Store keep their own settings.

**Export** writes private schema 2 policy JSON. It contains group membership, priority, app rules and match decisions. Keep it private. Pairing credentials, tracked links, card pauses, skip history and installed files are separate. HMA template imports read membership only, deduplicate exact names and retain missing packages as dormant entries. Review selected groups before applying. No HMA configuration is edited. **Replace all** removes omitted rules. **Undo** restores the preceding saved policy set.

## Sources and matching

Under **Sources**, paste a GitHub release page to browse APKs or paste an exact asset URL. Select the intended installed app. **Track asset** saves the mapping. Use **Correct match** to replace a mistaken assignment.

- A link ending in `/releases/download/TAG/NAME.apk` follows that tag and filename.
- A link ending in `/releases/latest/download/NAME.apk` follows that filename on the latest release.
- The release browser requests public metadata directly. A paired check delegates acquisition and inspection to the server. Unpaired GitHub checks use the phone and compare GitHub digests or, when missing, asset ID, timestamp and size. Replacements without a digest or changed metadata can be missed.
- No file is executed during inspection. A changed file at the same Android version code may be a rebuild. Different DEX hashes alone cannot establish the runtime effect.

Use **Confirm / prefer**, **Only this edition**, **Prefer publisher**, **Only this provider** or **Ignore this match** in Details. **Skip** refers to a revision. **Reset match decisions** clears matching and skip choices. Provider exclusions and explicit priority remain editable in Policies. Correction never changes the package embedded in an APK. An incompatible file still requires a different build.

The private repository must support protocol 2. Initial pairing requires a dedicated app public key approved by the server operator and the verified server pairing code. Keep strict host verification enabled. **Check** sends effective private provider choices for managed packages, their installed codes and public signer digests, explicit tracked GitHub links, match decisions and limited install receipts. Raw templates and the full installed application list stay on the device. Local changes are applied immediately and synced on the next check. If a revision conflicts, inspect local choices before choosing **Replace server rules with local choices**. Separate local policy files are needed to recover full group definitions.

## Review, retry and install

**Retry** checks one application. A queued job needs another check. A mirror may require human verification or have no supported download control. Use **Source** to visit the publisher yourself and **Details → Import APK** for a manually obtained file. Verify the actual origin. Expected digests are enforced when known. An unverified listing alone never establishes compatibility.

**Sources → Tracked installer** remembers **Always ask**, **Android system** or **App Manager**. A reviewed file lets you change that choice for one installation. App Manager must be installed and its installer activity enabled. For supported split archives choose App Manager. The preview checks package, code and signer across APK entries. Complex bundles, expansion data and unverified sets may be held. Confirm the appropriate split set in the installer. Ordinary repository installations retain their existing flow.

Android makes the final installation decision. A public test key does not establish provenance. An embedded APK needs separate review. A valid rotated signer still needs platform approval. A different signer without a compatible rotation or a lower Android code requires the correct release for your installation. Keep the installed edition and data. Never uninstall just to clear an error.

Cancel to leave the app untouched. A return from the installer is inconclusive until installed bytes are confirmed. Use **Check** after a delayed installation. Review pending files again after a failed transfer, stale result or changed policy. Scheduled checks are optional and require both normal scheduling and **Include in scheduled checks**. No automatic installation is added.

## Recovery

Use **Policies → Undo** or import a previous private export. To pause private checks, turn off scheduled checks and avoid Check. Keep the pairing intact. Forgetting the server clears the local key and requires new approval. A lower version code generally cannot replace this build in place. Keep the signed preview and use a higher-code corrective build if needed. Reverting the server or guide does not revert APKs or app data.
