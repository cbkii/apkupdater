# APKUpdater Preview · Tracked releases

Install `APKUpdater-Tracked-preview.apk` yourself and open **APKUpdater Preview**.
This test build has its own package, storage and signing key. Your regular APKUpdater stays in place.
Use **Tracked** on Home or Updates. The first visit opens **Sources**.
GitHub works independently of private pairing.

## Track an APK on GitHub

1. Paste a direct GitHub release APK link into **Sources**.
   Alternatively, paste a release page, tap **Browse APKs**, filter by file name and select the exact edition and CPU architecture.
2. Type the installed app's name or package, tap its match and select **Track asset**.
3. Tap **Check**. Use the filter to narrow the results.
4. A first check establishes a baseline. If the asset differs, tap **Download & verify** to see its actual version, signer, permissions and file hash.
5. Stop at the report to test without installing. Use **Discard file** to remove the cached download.

### Choosing a link

* A direct link such as `https://github.com/OWNER/REPO/releases/download/all/app.apk` follows exactly the file on tag `all`, even if the publisher replaces it in place.
* `https://github.com/OWNER/REPO/releases/latest/download/app.apk` follows that exact filename across releases designated latest by GitHub.
* Pasting a page ending in `/releases` or `/releases/latest` opens the latest file list. A page ending in `/releases/tag/all` keeps the tag fixed.
* If a publisher changes the filename, select the new one yourself. A missing file or failed check keeps the old result marked stale. A stale result cannot be installed.

The check uses the asset's SHA-256 when available. Without a digest it compares the asset ID, update time and length. Metadata alone cannot establish that a file has changed or that it is newer. A replacement with identical metadata and no digest can be missed.
The app requests public release metadata directly from GitHub. Repeated requests may hit GitHub's anonymous rate limit.

**Asset changed** means the publisher's file or its identifying metadata changed.
A higher Android version code indicates a newer build. For equal codes the review also compares simple dotted version names. An older numeric name at equal code is held. A same-code rebuild can contain different patches. Check the edition and publisher before accepting it.

## Private repository

Your server needs a compatible restricted SSH feed. A normal Telegram login or GitHub token is never entered into APKUpdater.

1. Connect to your tailnet. In **Tracked → Sources**, paste the server pairing code supplied through your trusted connection. It contains a login name, tailnet address and public host key.
2. Tap **Set up pairing**, then **Copy app public key**. The private key stays in Android Keystore.
3. Approve that public key through your existing trusted administrative connection. Grant only the restricted feed command. Never add the key as an unrestricted shell key.
4. Tap **Check**. The first refresh may take several minutes. The app filters the returned profiles locally to installed packages. Look for Telegram or other publisher names. Some listings have a **Source** link for manual review only.

The repository handles the approved release sources. The preview does not sign in to Telegram, copy chats or ask for your existing SSH key.
A source that needs a browser challenge or lacks a verified standalone APK can remain a listing without a download button.

## Everyday use

* **Tracked → Check** refreshes both kinds of sources. **Sources** lets you remove individual GitHub links.
* **Pin** pauses a package across tracked sources. **Skip** hides the install action for this particular revision. Use **Unpin** or **Restore** to undo.
* **Download & verify** fetches one APK into private cache. Files over 600 MiB, incompatible packages, mismatched signers, unsupported split installs and older builds cannot proceed. A matching signer alone cannot confirm the publisher's claims or preserve every patch.
* **Review in Android installer** rechecks the file and opens Android for your decision. Cancel to leave the installed app untouched. If you choose to install, tap **Check** afterwards.
* Tracked packages are excluded from ordinary update checks and batch installation in this preview once the GitHub link is saved or the private catalogue has loaded. Other updater apps have their own settings.
* Optional alerts require **Include in scheduled checks** under Sources, regular scheduling in APKUpdater settings and Android notification permission. Leave them off for manual checks. A notice means there is something to review. Checks do not install files.
* If a transfer fails, check connectivity and free space, then tap **Check** and retry. After an SSH error, check tailnet access, pairing and the server's host key. Do not disable host verification.

## Disconnect or undo

Revoke the app key on the server first. Then choose **Forget server and local key**. Removing the preview leaves the regular APKUpdater and other apps installed. Removing the preview cannot roll back a separate APK you chose to install.
