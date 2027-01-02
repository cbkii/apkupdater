# APKUpdater roadmap

Item 9, release maturity, is in Preview 20. See [Versions & releases](USER_GUIDE.md#versions--releases) for branch locks, channel matching, minimum age, deferral and provider limits.

The items below await separate approval. The current preview keeps installer choice, source bans and local policy checks in effect throughout acquisition.

| Future work | Intended behaviour | Dependencies | Acceptance test |
| --- | --- | --- | --- |
| 10 · Trusted publishers | Maintain owner-approved publisher identities and certificate histories separately from ordinary match history. | Android signing lineages, verified installation receipts, revocation UX | Rotation and unrelated resigning produce distinct evidence. Revocation takes effect offline. |
| 11 · Obtainium imports | Preview and map supported exports into editable, reusable source templates. | Versioned adapter, explicit unsupported-option handling | Dry runs and round trips preserve exclusions. No imported script, credential or provider is activated. |
| 12 · Share source | Offer source discovery for a shared release URL. | Intent routing and canonical provider identifiers | A shared post previews the exact proposed subscription. Cancel leaves configuration unchanged. |
| 13 · Versioned policy backups | Keep bounded private snapshots and selectively restore an app or group. | Redaction, schema migration and conflict detection | Restore one group without changing later app overrides, pairing or unrelated groups. |
| 14 · Automation | Offer scoped check and status actions for Tasker, deep links and other clients. | Caller authentication, operation limits and safe cancellation | No external caller can override a source ban, consume an extra Telegram allowance or install an app unattended. |
| 15 · Plain-English rules | Preview advanced matching and exclusion rules with examples. | Deterministic rule parser, test corpus and explanation model | Every preview explains the matched terms. Invalid or ambiguous rules leave the live rules unchanged. |

## Implementation references

The preview used [Obtainium's install coordinator](https://github.com/ImranR98/Obtainium/blob/6d104b8a485e03a9c6d9ef8b6986f55b5291cc2e/lib/providers/apps_provider_install.dart) as a reference for separating parallel file preparation from installer dispatch and installing the updater last. The [ABI selector](https://github.com/ImranR98/Obtainium/blob/6d104b8a485e03a9c6d9ef8b6986f55b5291cc2e/lib/services/apk_filter_service.dart) informed ordered ABI preferences with universal fallback. Its [version reconciliation](https://github.com/ImranR98/Obtainium/blob/6d104b8a485e03a9c6d9ef8b6986f55b5291cc2e/lib/services/version_service.dart) informed separating display versions from installable Android codes. APKUpdater independently rechecks bytes, identity and policy at handoff.

The [Obtainium source at the reviewed revision](https://github.com/ImranR98/Obtainium/tree/6d104b8a485e03a9c6d9ef8b6986f55b5291cc2e/lib) informed release-history selection, source-specific metadata, architecture filtering and manifest reconciliation. APKUpdater applies its own installed-variant and provider rules before ranking.
