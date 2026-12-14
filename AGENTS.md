# StrictRecords — Agent & Engineering Guide

StrictRecords is a multi-platform accountability, focus, and routine enforcement platform spanning Android, Windows, a Vercel-hosted Admin/Parent Portal, and Cloud Firestore/Supabase backends.

## Architecture Overview

- **Android (`android/`)**: Native Kotlin/Jetpack Compose mobile client handling daily routine tracking, Accessibility-based enforcement, College Music Pass, Gym Mode, Wake-Up verification, local SQLite state, and Firestore sync.
- **Admin & Parent Portal (`admin/`)**: React + Vite + TypeScript frontend (`admin/src/`) paired with Vercel Serverless Functions (`admin/api/`) using `firebase-admin` for server-side verification, parent access, evidence retrieval, and administrative revocation.
- **Core Python Engine (`core/`)**: Shared domain logic, scoring, sync helpers, and policy evaluators used by the desktop runtime and automated test suites.
- **Windows Desktop Companion (`windows/`)**: Python-based Windows monitoring, proctoring, native browser bridge, audio/media enforcement, and local session management.
- **Cloud Security Rules (`firestore.rules`)**: Firestore schema enforcement, workspace ownership/membership checks, append-only `points_transactions` ledger rules, and path-traversal protection for evidence records.

## Module Map

| Path | Role | Primary Stack |
| --- | --- | --- |
| `android/` | Mobile app, Accessibility service, local DB, Firestore sync | Kotlin, Gradle |
| `admin/` | Admin/Parent web portal and serverless API endpoints | TypeScript, React, Vite, Vercel Functions |
| `core/` | Shared Python business logic, models, and utilities | Python 3 |
| `windows/` | Windows proctoring, native host bridge, media/display monitors | Python 3, Windows APIs |
| `firestore.rules` | Cloud Firestore access control & schema validation | Firestore Rules v2 |
| `tests/` | Python unit and integration test suites | Pytest |

## Build & Test Commands

Run commands from the repository root unless noted:

- **Android Unit Tests**:
  ```powershell
  cd android
  .\gradlew.bat :app:testDebugUnitTest
  ```
- **Admin Portal Build (TypeScript + Vite)**:
  ```powershell
  cd admin
  npm ci
  npm run build
  ```
- **Python Test Suite**:
  ```powershell
  pytest
  ```

## Policy Invariants (Non-Negotiable)

Every change across Android, Admin, Core, Windows, and Firestore rules MUST preserve these invariants:

1. **Positive-Only Points (`pointsDelta >= 0`)**:
   - Point deltas are strictly non-negative (`pointsDelta >= 0`). Never introduce negative point deductions or penalty subtractions in scoring, ledger writes, or UI calculations.
   - `points_transactions` in Firestore is an append-only ledger (no delete, no soft-delete, immutable core fields).
2. **Wake-Up Scoring (15 / 10 / 5 / 0 until 11:00 AM)**:
   - Wake-Up rewards follow the tiered `15 / 10 / 5 / 0` schedule with a hard cutoff at **11:00 AM** local time. Submissions after 11:00 AM award `0` points.
3. **College Music Pass (120m Playback-Only)**:
   - Grants a **120-minute** allowance strictly for **playback-only** music use; do not expand to general media browsing or unapproved apps.
4. **Accessibility Positive-Only + Dismiss Gate**:
   - Accessibility enforcement flows must remain positive-only (no punitive point deductions) and require passing the explicit **Dismiss gate** before clearing an active intervention.
5. **Gym Mode Monday 00:00 Reset**:
   - Weekly Gym Mode state and counters reset at **Monday 00:00** local time.
6. **Server-Side Admin Revocation PIN**:
   - Admin revocation PIN verification MUST occur server-side (e.g., Vercel API / Firebase Admin). Never hardcode, embed, or validate the real revocation PIN exclusively on the client.

## Strict No-Mock & No-Secret Rules

- **No Mocks for Core Verification**: Do not stub out policy invariants, Firestore rule checks, or build verification with fake/mocked pass results. Test real logic paths and report clearly if hardware-dependent tests cannot run in a cloud sandbox.
- **No Secrets in Git**: Never commit `.env` files, `google-services.json` with private credentials, Firebase Admin service account JSONs, Supabase service-role keys, signing keystores (`.jks` / `.keystore`), or real Admin PINs.
- **No Client-Side Privileged Keys**: `SUPABASE_SERVICE_ROLE_KEY`, Firebase Admin private keys, and Admin Revocation PINs belong exclusively in server-side secret stores (Vercel Environment Variables / Antigravity Network Secrets). See `SECURITY.md` for details.

## Mandatory Cross-Device Development Journal (`changes.md`)

Treat `changes.md` in the repository root as the mandatory append-only cross-device development journal:

- **Before starting**: Fetch and pull the latest changes from `cloud/main`, read `changes.md` completely (especially the latest entries), check the current branch and working tree, and continue without overwriting other work.
- **During work**: Append every meaningful implemented change to `changes.md` with date/time in `Asia/Kolkata`, changed file paths, backend/API changes, actual tests run and results, untested hardware-dependent features, and blockers. Never mark planned work as implemented.
- **Before ending**: Update the session entry in `changes.md`, run available tests, scan for secrets, commit source changes and `changes.md` together, push to the remote branch (never force-push), verify the remote commit exists, and report the commit ID and sync status. Never create duplicate copies like `changes_final.md` or `changes_new.md`.
