# StrictRecords — Cross-Device Media Accounts Bridge (Standalone / Removable)

This module is intentionally isolated so it can be **disabled or completely removed at any time** without affecting Android, Windows, or Firestore core enforcement.

## How to Disable or Remove
1. **Disable immediately**: Set `STRICTRECORDS_MEDIA_ACCOUNTS_ENABLED=0` in the backend environment.
2. **Remove completely**: Delete the `media_accounts_bridge/` folder.

## Provider Capability Matrix

| Provider | Native iOS Remote Pause/Play | Mechanism | Notes |
| --- | --- | --- | --- |
| **Spotify** | Supported (Spotify Connect) | Official Spotify Web API (`user-read-playback-state`, `user-read-currently-playing`, `user-modify-playback-state`) | Requires user OAuth + Spotify Premium. Tokens live strictly on the backend — never in the Android APK. |
| **YouTube** | **Unsupported** | YouTube IFrame Player API (in StrictRecords-owned page) or Google Cast SDK | Linking a Google account cannot pause/resume the native YouTube iOS app. |
| **Instagram** | **Unsupported** | Official Instagram Platform (optional) + iOS Screen Time companion | No native Reels playback control API exists. Never collect passwords. |
| **iOS Companion** | Screen Time restrictions only | `FamilyControls`, `DeviceActivity`, `ManagedSettings` | Separate native Xcode project (not an APK). Requires Apple Family Controls entitlement. |

## Required Server-Side Secrets (Never Commit)
- `SPOTIFY_CLIENT_ID`
- `SPOTIFY_CLIENT_SECRET`
- `SPOTIFY_REDIRECT_URI`
