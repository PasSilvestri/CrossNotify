# CrossNotify — Version Compatibility Matrix

This document records the compatibility ranges between the **CrossNotify Android App** (`versionName` / `versionCode` in `android/app/build.gradle.kts`) and the **CrossNotify Server** (`version` in `server/package.json`), derived from the repository's git history.

> **Versioning convention:** Consecutive commits that share the same app or server version represent work toward that single release. Each version in the tables below therefore reflects the complete state of that version's commit range.

---

## 1. Compatibility Model & Legend

CrossNotify is designed for broad backward and forward compatibility across `/api/v1` and E2E payloads:
- **Server** validates request bodies with Zod schemas (without `.strict()`), so unrecognized optional fields sent by newer apps are stripped rather than rejected.
- **Android App** parses JSON responses and E2E payloads with `ignoreUnknownKeys = true`, so new fields from newer servers or newer relay devices are safely ignored.
- **QR Payloads** (`cn-relay`, `cn-sub`) have remained on `v = 1` across all releases.

### Matrix Legend
| Symbol | Meaning |
| :--- | :--- |
| ✅ **Full** | All features introduced up to that pair of versions work as intended. |
| ⚠️ **Partial** | Core notification relay, encryption/decryption, and pairing work; newer features degrade gracefully (e.g., `404` on new endpoints, stripped optional fields, or missing push events). |
| ⚠️* **Partial (Caveat)** | Core works, but a specific edge-case bug or security enforcement affects a flow (see notes below). |

---

## 2. App × Server Compatibility Matrix

| App \ Server | `1.0.0` | `1.0.0.1` | `1.0.1.0` | `1.0.1.1` | `1.1.0` | `1.2.0` | `1.2.1` | `1.2.2` |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **`1.0.0`** (code 1) | ✅ | ✅ | ⚠️* | ✅ | ✅ | ✅ | ✅ | ⚠️* |
| **`1.0.1`** (code 2) | ✅ | ✅ | ⚠️* | ✅ | ✅ | ✅ | ✅ | ⚠️* |
| **`1.1.0`** (code 3) | ⚠️ | ⚠️ | ⚠️* | ✅ | ✅ | ✅ | ✅ | ⚠️* |
| **`1.1.1`** (code 4) | ⚠️ | ⚠️ | ✅ | ✅ | ✅ | ✅ | ✅ | ⚠️* |
| **`1.1.2`** (code 5) | ⚠️ | ⚠️ | ⚠️ | ✅ | ✅ | ✅ | ✅ | ⚠️* |
| **`1.1.3`** (code 6) | ⚠️ | ⚠️ | ⚠️ | ✅ | ✅ | ✅ | ✅ | ⚠️* |
| **`1.1.4`** (code 7) | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ✅ | ✅ | ✅ | ⚠️* |
| **`1.1.5`** (code 8) | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ✅ | ✅ | ✅ | ⚠️* |
| **`1.2.0`** (code 9) | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ✅ | ✅ | ⚠️* |
| **`1.2.1`** (code 10) | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ✅ | ⚠️* |
| **`1.2.2`** (code 11) | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ✅ |
| **`1.3.0`** (code 12) | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ⚠️ | ✅ |

> **Key Caveats (`⚠️*`):**
> 1. **App `1.0.0`–`1.1.0` + Server `1.0.1.0`**: App serializes `null` for omitted fields in `PUT /api/v1/channels/:channelId/subscribers/self`, which Server `1.0.1.0` rejects with `422 validation_error` when updating device name or delivery mode. Fixed in App `1.1.1` (`explicitNulls = false`) and Server `1.0.1.1` (`.nullable()`).
> 2. **App `< 1.2.2` + Server `1.2.2`**:
>    - Initial `relay/init` and `subscribers/init` succeed, but idempotent re-init retries on an already-active key fail with `409 channel_already_active` / `409 subscriber_already_active` because older apps do not send `retryNonce`.
>    - Subscriber replacement (`replacesSubscriberId`) is not available in older apps, and Server `1.2.2` removed automatic `fcmToken`-based revocation during `subscribers/init`. Re-pairing the same device creates a new active subscriber without revoking the old one.

---

## 3. Android App → Server Compatibility Ranges

| App Version | `versionCode` | Commit Range | Date | Full Compatibility (Server) | Core / Partial Compatibility (Server) | Notable Protocol / Feature Changes |
| :--- | :---: | :--- | :--- | :--- | :--- | :--- |
| **`1.0.0`** | 1 | `0d5588d`–`9821366` | 2026-10-20 – 2026-10-30 | `1.0.0`–`1.0.0.1`, `1.0.1.1`–`1.2.1` | `1.0.1.0`, `1.2.2` | Initial release: core relay/subscriber pairing, E2E AES-256-GCM (`cn1\|...`), push & catch-up sync. |
| **`1.0.1`** | 2 | `2058333`–`05746fc` | 2026-11-03 | `1.0.0`–`1.0.0.1`, `1.0.1.1`–`1.2.1` | `1.0.1.0`, `1.2.2` | Added `PUT /api/v1/channels/:channelId/relay` for relay device name broadcast. |
| **`1.1.0`** | 3 | `102275e` | 2026-11-03 | `1.0.1.1`–`1.2.1` | `1.0.0`–`1.0.1.0`, `1.2.2` | Added `GET /api/v1/channels/:channelId/subscribers` for relay paired-subscribers list (`404` on `< 1.0.1.0`). |
| **`1.1.1`** | 4 | `924f097` | 2026-11-04 | `1.0.1.0`–`1.2.1` | `1.0.0`–`1.0.0.1`, `1.2.2` | Enabled `explicitNulls = false` in Retrofit JSON, fixing subscriber self-update `422` against Server `1.0.1.0`. |
| **`1.1.2`** | 5 | `1785cf0` | 2026-11-04 | `1.0.1.1`–`1.2.1` | `1.0.0`–`1.0.1.0`, `1.2.2` | Sends `fcmToken` on relay init/update and handles `channel_revoked` push on relay devices. |
| **`1.1.3`** | 6 | `97c224b` | 2026-11-14 | `1.0.1.1`–`1.2.1` | `1.0.0`–`1.0.1.0`, `1.2.2` | Client-only: automatic notification catch-up & decryption on Inbox/Channels navigation. |
| **`1.1.4`** | 7 | `c71f779` | 2026-11-18 | `1.1.0`–`1.2.1` | `1.0.0`–`1.0.1.1`, `1.2.2` | Added `GET/PUT/DELETE .../subscribers/self/silence` ("Silence for" mute rules; `404` on `< 1.1.0`). |
| **`1.1.5`** | 8 | `6490d2c`–`ec8a002` | 2026-11-18 | `1.1.0`–`1.2.1` | `1.0.0`–`1.0.1.1`, `1.2.2` | Client-only: per-channel notification retention time on subscriber side. |
| **`1.2.0`** | 9 | `6a1b789` | 2026-11-19 | `1.2.0`–`1.2.1` | `1.0.0`–`1.1.0`, `1.2.2` | Added notification actions/replies (`POST .../actions`), dismissal sync (`POST .../dismiss`), media images, and `allowActions` (`PUT .../subscribers/:id`). |
| **`1.2.1`** | 10 | `402c2fe`–`a8fb0a0` | 2026-11-20 | `1.2.1` | `1.0.0`–`1.2.0`, `1.2.2` | Sends subscriber `appVersion` on init/update; filters pending subscribers from paired list. |
| **`1.2.2`** | 11 | `4f8bdbf`–`82aba30` | 2026-12-01 | `1.2.2` | `1.0.0`–`1.2.1` | Added `retryNonce` on relay/subscriber init (QR replay protection), `replacesSubscriberId` replacement flow, and fail-closed revocation & FCM `senderId` verification. |
| **`1.3.0`** | 12 | `1d1d476` | 2026-12-02 | `1.2.2` | `1.0.0`–`1.2.1` | Client-only: Room DB v3 registry persistence, `threadKey` grouping, `silentUpdate` post-reply handling, action reliability fixes. |

---

## 4. Server → Android App Compatibility Ranges

| Server Version | Commit Range | Date | DB Migrations | Full Compatibility (App) | Core / Partial Compatibility (App) | Notable Server / API Changes |
| :--- | :--- | :--- | :---: | :--- | :--- | :--- |
| **`1.0.0`** | `086db07`–`2058333` | 2026-10-20 – 2026-11-03 | `001` | `1.0.0`–`1.0.1` | `1.1.0`–`1.3.0` | Initial server & Vue 3 dashboard, plus `PUT /api/v1/channels/:channelId/relay`. |
| **`1.0.0.1`** | `05746fc` | 2026-11-03 | `001` | `1.0.0`–`1.0.1` | `1.1.0`–`1.3.0` | Added `version` field to `/admin/api/settings` and `/admin/api/state` (dashboard version banner). |
| **`1.0.1.0`** | `102275e` | 2026-11-03 | `001` | `1.1.1` | `1.0.0`–`1.1.0`, `1.1.2`–`1.3.0` | Added `GET /api/v1/channels/:channelId/subscribers` and `subscribers` on `GET /channels/:channelId`. Rejects `null`s in `SubscriberUpdateSelfSchema`. |
| **`1.0.1.1`** | `924f097`–`97c224b` | 2026-11-04 – 2026-11-14 | `001`–`002` | `1.0.0`–`1.1.3` | `1.1.4`–`1.3.0` | Allowed `.nullable()` fields in update schemas; added `002_relay_fcm_token.sql` (`fcmToken` on relay + `channel_revoked` push to relay). |
| **`1.1.0`** | `c71f779`–`ec8a002` | 2026-11-18 | `001`–`003` | `1.0.0`–`1.1.5` | `1.2.0`–`1.3.0` | Added `003_subscriber_silences.sql` and `/subscribers/self/silence` endpoints. |
| **`1.2.0`** | `6a1b789` | 2026-11-19 | `001`–`004` | `1.0.0`–`1.2.0` | `1.2.1`–`1.3.0` | Added `004_actions_and_handled.sql`; `/dismiss`, `/:notificationId/actions`, `allowActions`, and new FCM push types. |
| **`1.2.1`** | `402c2fe`–`a8fb0a0` | 2026-11-20 | `001`–`005` | `1.0.0`–`1.2.1` | `1.2.2`–`1.3.0` | Added `005_subscriber_app_version.sql`; tracks subscriber `appVersion`; filters pending subscribers from relay list. |
| **`1.2.2`** | `4f8bdbf`–`1d1d476` | 2026-12-01 – 2026-12-02 | `001`–`007` | `1.2.2`–`1.3.0` | `1.0.0`–`1.2.1` | Added `006_init_retry_nonce.sql` (`retryNonce` + `fcmToken` + 15-min window on active re-init) and `007_replaces_subscriber_id.sql` (explicit `replacesSubscriberId` replacement + `channel_revoked` push to replaced subscriber). |

---

## 5. Relay ↔ Subscriber (Peer App) Compatibility

Because notification content (`NotificationPlaintext`) and pairing metadata (`cn-sub`) are end-to-end encrypted or exchanged directly between phones, feature availability also depends on both Android devices:

| Feature | Minimum Relay App | Minimum Server | Minimum Subscriber App | Behavior When One Side Is Older |
| :--- | :---: | :---: | :---: | :--- |
| **Core notification forwarding & E2E decryption** | `1.0.0` | `1.0.0` | `1.0.0` | Always supported. |
| **Media image forwarding (`image`)** | `1.2.0` | `1.0.0` | `1.2.0` | Subscriber `< 1.2.0` ignores `image` and displays text normally. |
| **Bidirectional actions & quick replies** | `1.2.0` | `1.2.0` | `1.2.0` | Subscriber `< 1.2.0` ignores `actions`; Relay `< 1.2.0` sends empty `actions`. |
| **Cross-device dismissal sync** | `1.2.0` | `1.2.0` | `1.2.0` | Older side will not send or process `notifications_handled` pushes. |
| **Per-subscriber `allowActions` enforcement** | `1.2.0` | `1.2.0` | `1.2.0` | Server `>= 1.2.0` enforces `allow_actions` at `POST .../actions`; older subscriber UI may not hide action buttons until `GET /channels/:id` or push. |
| **Explicit subscriber replacement (`replacesSubscriberId`)** | `1.2.2` | `1.2.2` | `1.0.0` | Works with any subscriber app version; older servers ignore `replacesSubscriberId` and keep the old subscriber active. |
| **Conversation thread grouping (`threadKey`) & silent post-reply updates (`silentUpdate`)** | `1.3.0` | `1.0.0` | `1.3.0` | Subscriber `< 1.3.0` ignores `threadKey` and `silentUpdate` (notifications still display, ungrouped and with normal alert behavior). |
