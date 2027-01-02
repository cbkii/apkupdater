# APKUpdater [![](https://github.com/rumboalla/apkupdater/workflows/Android%20Build/badge.svg)](https://github.com/rumboalla/apkupdater/actions?query=workflow%3A%22Android+Build%22)

## Native preview 23

Start with **Home → Check for updates**. Choose **Update** on one app or **Update All** for the eligible batch. When multiple versions match, **Compare → Use once** changes the current selection for both actions. **Prefer** saves a source without disabling other sources. Aborted and partial checks are labelled separately.

Tap **Apps → an app → Check for updates**. Choose **Download APK** on an individual release and inspect its signing identity before opening your installer. You can remember the source, the edition or both. With companion 3.1.21 you can request a different RockMods edition directly without making it eligible for automatic installation.

Open **Apps → an app → Update preferences → Which releases?** to follow the installed channel, wait for a release to mature or stay one minor line behind. Preview filters against saved examples and review suggested GitHub projects without enabling another source. The optional [Debian companion](backend/README.md) supports bounded repository lookups and historical project checks. [Version rules and limitations](USER_GUIDE.md#versions--releases)

On a paired phone use **Home → Check one source → Manage Custom Server** for live status, per-app acquisition, channel switches and priorities, evidence-based publisher suggestions, Telegram search names, mirror outcomes and host-bounded cache and browser settings. Choose **Home Wi-Fi and routing** to save your router and prefix, test the preferred connection and see when the app will use Tailscale. The tile and **Check updates** both open the normal Updates workflow. RockMods listings now show advertised editions, matching download details and file sizes where available. See [the phone guide](USER_GUIDE.md) and [Debian setup](backend/README.md).

Use **Apps → Filters → Smart groups** for overlapping evidence-based views and bulk selection. Optional **On-device access** reads Magisk modules, superuser grants and Vector / LSPosed registrations locally on explicit request. Review or correct a match inside the app’s details. Classification never starts tracking or authorises a new source. The optional Debian service rotates waiting listings and resumes untried free mirrors on the next permitted check. See the [guide](USER_GUIDE.md).

**Updates** groups matching upgrades and other permitted releases by app. Tap **Compare** beside the file action. Green labels identify matching updates, amber calls for review and red explains a compatibility risk. Comparison files stay out of Update All and update counts. The same releases are accessible under **Apps → an app → Compare releases**. The release menu separates the edition you want from the source that carries it. Changing the preferred source does not authorise an edition switch.

The queue prepares up to three files concurrently, checks each source policy again and sends APKUpdater itself last. Use **Apps → Filters → Update health** to find stale listings, skipped releases or alternatives. Set **Monitor**, **Manual**, **Update All** or **Pre-download** on an app’s source list. The optional Debian companion can prepare eligible files in advance. See the [roadmap](ROADMAP.md) for proposals that still need approval.

**Updates → Update** downloads and verifies the selected APK before opening the chosen installer. **Update All** groups eligible single APKs into an App Manager queue or opens the Android installer sequentially. Review is optional. High-risk findings stay visible for individual decisions. A failed transfer can be retried without repeating successful updates.

Start in **Apps**. All installed packages are visible, and tracking is opt-in. Select matching apps in bulk or open one app’s source list to reorder and toggle providers. The optional private repository shares the same local eligibility checks as the rest of the app.

The optional Custom Server source uses the existing Home tiles, Apps, Updates and Settings. It supports owner-approved release feeds, rolling GitHub APK assets, local source restrictions, review of same-version replacements and a Debian companion server. Set the tile name from **Settings → Sources → Manage Custom Server → Pairing and name**. Each approved Telegram channel has its own priority and switch. Tap an app to compare releases against its installed edition, change its update behaviour or choose Update preferences → Add source to link a repository or GitHub APK. Open the file icon in Apps to review an APK offline. Ordinary sources work without pairing. The preview uses a separate package from upstream APKUpdater and upgrades the earlier paired previews in place.

Follow the [Android user guide](USER_GUIDE.md) and [Debian setup guide](backend/README.md). The feature workflow tests both components from the same commit. CI APKs are unsigned. Use a signed maintainer draft to upgrade an existing preview.

## Upstream overview

**APKUpdater** is an open source tool that simplifies the process of **finding updates** for your installed apps.  
It provides similar functionality to an app store, but instead of depending on a single source, it aggregates the results from **APKMirror**, **Aptoide**, **F-Droid**, **IzzyOnDroid**, **APKPure**, **GitLab** and **GitHub**.

The 3.x branch is a full rewrite using modern technologies like **Jetpack Compose**, **Flow** and **WorkManager**.

# Features
* **Update Sources**: Find updates from **APKMirror**, **Aptoide**, **F-Droid**, **IzzyOnDroid**, **APKPure**, **GitLab**, **GitHub** and **Google Play**.
* **Search Sources**: Find new apps to install from **APKMirror**, **Aptoide**, **F-Droid**, **IzzyOnDroid**, **APKPure**, **GitLab**, **GitHub** and **Google Play**.
* Schedule **background update checks** and receive a **notification** when updates are found.
* Supports **Android 5** (**21**) to **Android 14** (**34**).
* Supports **Android TV**.
* **Material Design 3** with **Dark**, **Light** and **System** theme support.
* Supports **Material You** on Android 12+.
* **Direct install** of updates for sources that support it.
* Supports **installs without user interaction** on Android 12+.
* **Root install** of updates.
* No ads. No tracking.
* **Languages**: Albanian, Arabic, Burmese, Dutch, English, German, Hebrew, Hungarian, Indonesian, Italian, Korean, Malay, Portuguese, Romanian, Russian, Simplified Chinese, Spanish, Traditional Chinese, Turkish.

# Download
* [Stable Release (3.0.3)](https://github.com/rumboalla/apkupdater/releases/latest/download/com.apkupdater-release.apk)
* [CI Pre-release Builds](https://github.com/rumboalla/apkupdater/releases?q=CI&expanded=true)
* [Older releases](https://github.com/rumboalla/apkupdater/releases)

# Translations
If you want to help with translations, open a [Pull Request](https://github.com/rumboalla/apkupdater/pulls) or an [Issue](https://github.com/rumboalla/apkupdater/issues) with the translated [strings.xml](https://github.com/rumboalla/apkupdater/blob/3.x/app/src/main/res/values/strings.xml).

* Albanian by [Jvr2022](https://github.com/Jvr2022)
* Arabic by [Muhammadbahaa2001](https://github.com/Muhammadbahaa2001)
* Burmese by [kyawlinnthant](https://github.com/kyawlinnthant)
* Dutch by [AnonymousWP](https://github.com/AnonymousWP)
* German by [peat80](https://github.com/peat80)
* Hebrew by [electriquo](https://github.com/electriquo)
* Hungarian by [gidano](https://github.com/gidano)
* Indonesian by [HazakuraID](https://github.com/HazakuraID)
* Italian by [NicKoehler](https://github.com/NicKoehler)
* Korean by [Apious](https://github.com/Apious)
* Malay by [HazakuraID](https://github.com/HazakuraID)
* Portuguese by [zekabra](https://github.com/zekabra)
* Romanian by [StormProductionsMusic](https://github.com/StormProductionsMusic)
* Russian by [Xenorant](https://github.com/Xenorant)
* Simplified Chinese by [Nriver](https://github.com/Nriver)
* Traditional Chinese by [abc0922001](https://github.com/abc0922001)
* Turkish by [kyoyacchi](https://github.com/kyoyacchi)
* Japanese by [anonym499](https://github.com/anonym499)

# Feedback
- To give feedback and request new features go to [Discussions](https://github.com/rumboalla/apkupdater/discussions).
- To report bugs, crashes, typos and translations go to [Issues](https://github.com/rumboalla/apkupdater/issues).

# Screenshots

| ![1](https://github.com/rumboalla/apkupdater/assets/21153554/b5b4943b-e12a-43e2-a056-26d6f06f9bc4) | ![2](https://github.com/rumboalla/apkupdater/assets/21153554/c4679c1b-09d4-429d-9160-77d4d33b0a0f) | ![3](https://github.com/rumboalla/apkupdater/assets/21153554/7b89c5a6-672c-44e4-836e-e01f51f33591) | ![4](https://github.com/rumboalla/apkupdater/assets/21153554/7ec15783-e719-4feb-9e07-a14c0f1defcc) |
|----------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------|

| ![5](https://github.com/rumboalla/apkupdater/assets/21153554/bbf1132a-b0b6-4890-aed7-8fe95c0da11b) | ![6](https://github.com/rumboalla/apkupdater/assets/21153554/32236bfb-b53e-4999-8363-e957fa8f77a9) |
|----------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------|

# Other Projects
* [CoolRs](https://github.com/rumboalla/coolrs): A collection of Android RenderScript effects. 
* [KryptoPrefs](https://github.com/rumboalla/KryptoPrefs): Kotlin library for handling encrypted SharedPreferences.
* [KryptoStore](https://github.com/rumboalla/kryptostore): A thin wrapper around Jetpack Datastore Preferences that provides useful features.

# License
Copyright &copy; 2016-2024 rumboalla.  
Licensed under the [GNU General Public License v3](https://www.gnu.org/licenses/gpl-3.0.en.html).
