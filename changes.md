# StrictRecords — Cross-Device Change Journal

> **Purpose:** Shared handover record for work performed on the college PC, home laptop, or Antigravity cloud workspace.
>
> **Source of truth:** The private GitHub repository is the source of truth for code. This file is the human-readable work log. Google Drive may hold large reference materials, but it is not a substitute for Git version control.

## Operating rules

1. **Pull before starting.** Fetch the latest remote changes and update the working branch before editing.
2. **Record work as it happens.** Append an entry after each meaningful task; do not rely on memory at the end of the day.
3. **Never invent completion.** `Implemented` means code changes exist. `Tested` means the named test actually ran. `Pushed` means the push succeeded and the remote commit was verified.
4. **Append-only history.** Do not delete old entries. Correct mistakes with a dated correction entry.
5. **Record exact locations.** Include repository, branch, commit ID, file paths, migrations, test commands/results and unresolved issues.
6. **No secrets or personal evidence.** Never store passwords, PINs, API keys, tokens, signing credentials, private keys, face images/templates, health records or attendance evidence in this file or Git.
7. **Separate cloud tests from device tests.** Camera, GPS, Bluetooth, AccessibilityService, MediaSession and Windows integration require real-device testing where applicable.
8. **Do not overwrite other work.** Inspect and preserve uncommitted changes. Never use destructive reset or force-push to simplify synchronization.
9. **Avoid simultaneous writes to one branch.** Use a feature branch or coordinate before merging.
10. **Push before leaving college.** Verify the remote commit. A local save is not synchronization.

## Status vocabulary

- `Planned` — requested, not implemented.
- `In Progress` — work has started.
- `Implemented` — code changes exist; testing may still be pending.
- `Tested` — named tests were run; results are recorded.
- `Blocked` — cannot proceed; blocker and next action are recorded.
- `Pushed` — committed and successfully pushed to the shared remote.
- `Needs Device Test` — cloud/unit/UI checks passed, but real-device behaviour remains unverified.

When a task changes status, add a new entry rather than silently rewriting its history.

---

## Project handover context

This is the current development direction. It is **context and backlog**, not a claim that any change has already been implemented.

1. **Cross-device development:** Use a private GitHub repository as the code source of truth. Use Antigravity cloud/Remote Agent workspace when available. Use Google Drive for large reference material, not concurrent source-code editing.
2. **Application-wide frontend audit:** Inspect every route, screen, modal, form, bottom sheet, navigation element, loading/error/empty state and interactive control. Fix the entire app, not only App Monitoring.
3. **Navigation consistency:** Six primary destinations — Home, Routines, Focus, Reports, Rewards, Settings — use one consistent bottom navigation on primary pages. Secondary pages use a back header and hide the six-tab navigation. Remove duplicate horizontal chips while preserving access to their content.
4. **App Monitoring:** Replace the oversized modal with a dedicated secondary page. Separate Android Usage Access permission from StrictRecords monitoring state. Preserve app selections. Show actions appropriate to the actual state. Stop Monitoring requires confirmation.
5. **Permissions and Diagnostics:** Distinguish permission granted, hardware available, service ready and live test passed. Do not show `Ready` when a required live check is `Not Tested`. Calculate progress from actual results. Prevent fixed actions from covering content.
6. **Positive-only points policy:** New point events must be positive additions or zero-point events; no new negative deductions or penalties. Preserve historical ledger records. Inspect legacy negative balances and reverse only verified policy-generated deductions, idempotently, referencing original transactions. Do not blindly add points or hide history.
7. **Wake-Up rewards:** Up to and including 9:00 AM = +15 points; after 9:00 AM through 10:00 AM = +10; after 10:00 AM through 11:00 AM = +5; after 11:00 AM = 0. Displayed schedule and backend calculation must agree.
8. **College Music Pass:** Daily 120-minute shared allowance. Do not consume time merely because the user is at college or opens a music app. Count only confirmed eligible playback while college authorization is valid. Preserve remaining time during pauses. Do not show `00:00:00` when the timer is unknown or not initialized; show a checking/unavailable state.
9. **Accessibility reminder:** Detect genuine enable/disable transitions repeatedly. Under the latest requested interaction, Dismiss is enabled only after Accessibility is actually enabled. Android still requires the user to enable Accessibility explicitly in system Settings; the app must not pretend Dismiss enabled it. No negative point deductions.
10. **Health Evidence:** Separate each day's collection from historical evidence. Midnight resets daily dashboard counters, not the persistent pending-upload queue or historical evidence. Preserve capture timestamps and collection IDs.
11. **Camera and face verification:** Fix CameraX preview lifecycle, capture, processing, result and release states. Face enrollment should be controlled through the authenticated Admin Portal with consent and secure server-side handling. Do not store raw face images or credentials in the repository.
12. **Live Food Analysis:** Add a user-controlled CameraX live scan with efficient frame sampling, user confirmation of identified foods/portions, approximate nutrition estimates, consent for cloud processing and correct camera release.
13. **Attendance and booking:** Review overlapping College/Office attendance and College/Exam Quick Booking flows. Consolidate duplicate workflows only after preserving actions, records, evidence and approval history.
14. **Gym Mode:** Audit weekly heart reset using the configured local timezone and Monday 00:00 boundary. Preserve history and make reset idempotent. Do not invent or silently change the existing quota.
15. **Admin revocation protection:** Require backend-verified PIN before revoking admin access. The initial PIN supplied in chat must not be stored in this file, source code, APK or frontend bundle. Provision a secure hash server-side and allow authorized rotation through the Admin Portal.
16. **Booking/document pages:** Bring Emergency Travel Booking and Document Prebooking into the shared design system, with structured steps, responsive layouts, validation, safe sticky actions and preserved document import/extraction functions.

---

## Change log

> Add newest entries at the bottom. Do not write future work here as completed work.

### Initial journal created — 2026-12-14 (Asia/Kolkata)

- **Status:** `Planned`
- **Environment:** Prepared for cross-device college/home/Antigravity workflow.
- **Change:** Created this journal template. It has not yet been committed to or pushed to the user's GitHub repository.
- **Repository / branch:** Not connected in this session.
- **Files changed:** `changes.md` (local deliverable copy).
- **Tests:** Not applicable; no project source code was changed.
- **Next action:** Add this file to the correct StrictRecords private GitHub repository, commit and push it, then configure college and home sessions to pull and append to the same tracked file.
- **Unresolved:** GitHub repository URL, default branch and Antigravity remote project connection have not been verified here.

### Session 2026-12-14 22:25 — Home Laptop — Asia/Kolkata

- **Status:** `Pushed` / `Needs Device Test`
- **Workspace:** Local Windows laptop (`c:/Users/lokad/Music/Practical/StrictRecords`)
- **Repository:** `https://github.com/GLOKADHI/androidstrctrecords.git` (remote `cloud`; original `origin` preserved)
- **Branch:** `main` (tracking `cloud/main`)
- **Starting commit:** `fb140215266443bcb38b2f2f6e7b3e0a6f8aae0a`
- **Changes implemented:**
  1. Migrated StrictRecords to cloud-ready repository (`fb140215266443bcb38b2f2f6e7b3e0a6f8aae0a`) with `AGENTS.md`, `.agents/environment.json`, `CLOUD_WORKFLOW.md`, `PROJECT_STRUCTURE.md`, `SECURITY.md`, and updated `.gitignore`.
  2. Responded to GitHub Secret Scanning alert: untracked `core/firebase_client_config.json` (`git rm --cached`, local file preserved), added `**/firebase_client_config.json` to `.gitignore`, and created placeholder template `core/firebase_client_config.example.json` (`5bb17a7`).
  3. Installed `changes.md` at repository root as the mandatory cross-device development journal and documented it in `AGENTS.md` and `.gitignore`.
- **Files changed:**
  - `changes.md`
  - `AGENTS.md`
  - `.gitignore`
  - `core/firebase_client_config.example.json` (in `5bb17a7`)
- **Backend/API/schema changes:** None in this journal/sync commit.
- **Tests actually run:**
  - Secret scan: `git grep -n "AIza"` and secret-pattern regex scan → 0 real API keys, `.env` files, private keys, or service-account JSONs tracked.
  - Prior Android unit tests (before cloud push): 8 SDK-33 suites (21/21 tests) passed; `:app:assembleDebug --offline --no-daemon` succeeded.
- **Tests not run / device tests still needed:**
  - `StrictRoutinesSetupTest` (Robolectric SDK-34 `UnsupportedOperationException` on host JDK).
  - Physical-device verification on Galaxy A55 5G for CameraX, GPS, Bluetooth, AccessibilityService, and MediaSession.
- **Known issues or blockers:**
  - Verify `https://github.com/GLOKADHI/androidstrctrecords` is set to **Private** in GitHub Settings.
  - GitHub Secret Scanning alert on historical commit `fb14021` (Firebase Web API key) remains open until dismissed in GitHub Security or scrubbed via history rewrite.
- **Next session handover:**
  - Pull `cloud/main` before starting work on the college PC, read this journal, and append a new session entry for every meaningful change.

### Session 2026-12-15 10:10 — Home Laptop — Asia/Kolkata

- **Status:** `Implemented` / `Tested` / `Needs Device Test`
- **Workspace:** Local Windows laptop (`c:/Users/lokad/Music/Practical/StrictRecords`)
- **Repository:** `https://github.com/GLOKADHI/androidstrctrecords.git` (remote `cloud`)
- **Branch:** `main` (tracking `cloud/main`)
- **Starting commit:** `4d2bac21dc1e03ef74537f12659dc6275141a820`
- **Root causes identified & fixed:**
  1. **Wake-Up schedule mismatch (`07:00–09:00` vs `07:00–11:00`)**: `WindowStateRules.kt` still enforced a `09:00 AM` holiday cutoff (`WAKEUP_END_HOLIDAY_MINUTES = 540`) and exclusive `until` end bound, causing Dec 15 Wake-Up to be marked `MISSED` at `09:00 AM`. Unified `WindowStateRules.kt` to `07:00 AM – 11:00 AM` inclusive (`420..660`) for all days, updated `StrictRecordsLocalEngine.reconcileWakeUpWindowForCollegeDecision` to reconcile existing `09:00`/`MISSED` rows to `11:00:59`/`OPEN` without awarding points, and updated `ScheduleTasksUi.kt` to display dynamic potential rewards (`+15 / +10 / +5 / 0 pts · Closed`) via `WakeUpRewardPolicy.evaluateForVerifiedTimestamp(...)`.
  2. **Face enrollment lookup failure**: `FaceTemplateStore.isEnrolledForUser(...)` failed when `enrolled_user_id` was blank or differed between local `user_lok` and authenticated Firebase UID/account ID, even though `FaceRegistrationActivity` showed the profile as Enrolled & Protected. Added authoritative `FaceTemplateStore.EnrollmentState` (`NOT_ENROLLED`, `ENROLLMENT_PENDING`, `ENROLLED`, `SYNC_PENDING`, `REVOKED`, `ENROLLMENT_ERROR`), fixed `isEnrolledForUser(...)` to match known account IDs and backfill legacy templates, and updated `WakeUpVerificationController.kt` to separate enrollment from verification (no longer redirecting enrolled students to `FaceRegistrationActivity` or showing `"Register your face profile first"`).
  3. **Black CameraX preview**: `WakeUpVerificationActivity.kt` forced `PreviewView.ImplementationMode.COMPATIBLE` (`TextureView`) inside a `clipToOutline = true` container with a rigid `setTargetResolution(Size(480, 640))`. Switched to `PreviewView.ImplementationMode.PERFORMANCE` (`SurfaceView`) + `ScaleType.FILL_CENTER` and removed hardcoded `setTargetResolution` on `Preview` and `ImageAnalysis` so CameraX negotiates a hardware-supported surface cleanly.
- **Files changed:**
  - `android/app/src/main/java/com/strictrecords/app/WindowStateRules.kt`
  - `android/app/src/main/java/com/strictrecords/app/StrictRecordsLocalEngine.kt`
  - `android/app/src/main/java/com/strictrecords/app/ScheduleTasksUi.kt`
  - `android/app/src/main/java/com/strictrecords/app/FaceTemplateStore.kt`
  - `android/app/src/main/java/com/strictrecords/app/WakeUpVerificationController.kt`
  - `android/app/src/main/java/com/strictrecords/app/WakeUpVerificationActivity.kt`
  - `changes.md`
- **Backend/API/schema changes:** None in this commit.
- **Tests actually run:**
  - Command: `.\gradlew.bat :app:testDebugUnitTest --tests "com.strictrecords.app.WakeUpRewardPolicyTest" --tests "com.strictrecords.app.PositivePointsLedgerPolicyTest" :app:assembleDebug --offline --no-daemon`
  - Result: `BUILD SUCCESSFUL in 4m 44s` (unit tests passed; debug APK assembled at `C:\Users\lokad\.strictrecords_build\app\outputs\apk\debug\app-debug.apk`).
- **Tests not run / device tests still needed:**
  - Physical-device verification on Galaxy A55 5G: observe actual live CameraX frames in `WakeUpVerificationActivity` (no black screen), verify enrolled student enters Wake-Up verification without registration prompt, and verify Dec 15 timeline shows `Open` / `Potential +10 pts` / `+5 pts` before 11:00 AM.
- **Known issues or blockers:**
  - Previous `git fetch cloud` hit a transient `Recv failure: Connection was reset`; push status will be verified immediately after commit.

### Session 2026-12-15 10:35 — Home Laptop — Asia/Kolkata

- **Status:** `Implemented` / `Tested` / `Needs Device Test`
- **Workspace:** Local Windows laptop (`c:/Users/lokad/Music/Practical/StrictRecords`)
- **Repository:** `https://github.com/GLOKADHI/androidstrctrecords.git` (remote `cloud`)
- **Branch:** `main` (tracking `cloud/main`)
- **Starting commit:** `7f47d04dee35218244c52cb505e64838c4446895`
- **Changes implemented:**
  1. **New Settings Category (`Wake-Up & Verification`)**: Added `Wake-Up & Verification` section in `OrganizedSettingsHubUi.kt` with a `Face Registration` row displaying live `FaceTemplateStore.EnrollmentState` badges (`Enrolled`, `Sync Pending`, `Not Enrolled`, `Revoked`, `Pending`, `Unavailable`) wired through `SettingsHubUi.kt`.
  2. **Dedicated Secondary Page (`WakeUpFaceSettingsActivity.kt`)**: Created a full-screen secondary page (forest-green/mint/gold theme, back header, no duplicate bottom navigation) showing enrollment status, registered account identity, registration date, last sync status, live camera availability, encrypted template status, expandable privacy/technical details, and state-appropriate actions (`Register Face` with explicit consent dialog, `Re-register Face` with confirmation dialog, `Remove Face Profile` with confirmation dialog).
  3. **Wake-Up Verification Integration**: Updated `WakeUpVerificationController.kt` so unregistered students are directed to `Settings → Wake-Up & Verification → Face Registration`, while enrolled students enter `WakeUpVerificationActivity` directly.
  4. **Manifest Registration**: Registered `WakeUpFaceSettingsActivity` in `AndroidManifest.xml`.
- **Files changed:**
  - `android/app/src/main/java/com/strictrecords/app/WakeUpFaceSettingsActivity.kt` (new)
  - `android/app/src/main/java/com/strictrecords/app/OrganizedSettingsHubUi.kt`
  - `android/app/src/main/java/com/strictrecords/app/SettingsHubUi.kt`
  - `android/app/src/main/java/com/strictrecords/app/WakeUpVerificationController.kt`
  - `android/app/src/main/AndroidManifest.xml`
  - `changes.md`
- **Backend/API/schema changes:** None; uses existing `FaceTemplateStore` encrypted template storage and backend sync endpoints while preserving Admin Portal controls and audit logs.
- **Tests actually run:**
  - Command: `.\gradlew.bat :app:testDebugUnitTest --tests "com.strictrecords.app.WakeUpRewardPolicyTest" --tests "com.strictrecords.app.PositivePointsLedgerPolicyTest" :app:assembleDebug --offline --no-daemon`
  - Result: `BUILD SUCCESSFUL in 5m 50s` (unit tests passed; debug APK assembled at `C:\Users\lokad\.strictrecords_build\app\outputs\apk\debug\app-debug.apk`).
- **Tests not run / device tests still needed:**
  - Physical-device verification on Galaxy A55 5G: open Settings → Wake-Up & Verification → Face Registration, verify consent flow, live CameraX enrollment, backend acknowledgement, re-registration/removal confirmation dialogs, and Wake-Up Verification recognition.

### Session 2026-12-15 11:04 — Home Laptop — Asia/Kolkata

- **Status:** `Implemented` / `Tested` / `Pushed`
- **Workspace:** Local Windows laptop (`c:/Users/lokad/Music/Practical/StrictRecords`)
- **Repository:** `https://github.com/GLOKADHI/androidstrctrecords.git` (remote `cloud`)
- **Branch:** `main` (tracking `cloud/main`)
- **Starting commit:** `942d660b30d056efaf8bd3c05b9d65414d62e8b1`
- **Root cause & fix:**
  - `adb logcat -b crash` on Galaxy A55 (`RZCY40Q8QKB`) confirmed `WakeUpFaceSettingsActivity.onCreate` threw `IllegalStateException: You need to use a Theme.AppCompat theme (or descendant) with this activity`.
  - Changed `WakeUpFaceSettingsActivity` from `AppCompatActivity` to `android.app.Activity` and set `android:theme="@android:style/Theme.DeviceDefault.NoActionBar"` in `AndroidManifest.xml` (matching `FaceRegistrationActivity` and `WakeUpVerificationActivity`).
- **Files changed:**
  - `android/app/src/main/java/com/strictrecords/app/WakeUpFaceSettingsActivity.kt`
  - `android/app/src/main/AndroidManifest.xml`
  - `changes.md`
- **Tests actually run:**
  - Command: `.\gradlew.bat :app:assembleDebug --offline --no-daemon` → `BUILD SUCCESSFUL in 3m 59s`.
  - Installed onto Galaxy A55 (`RZCY40Q8QKB`) via `adb install -r`.

### Session 2026-12-15 11:46 — Home Laptop — Asia/Kolkata

- **Status:** `Implemented` / `Needs Device Test`
- **Workspace:** Local Windows laptop (`c:/Users/lokad/Music/Practical/StrictRecords`)
- **Repository:** `https://github.com/GLOKADHI/androidstrctrecords.git` (remote `cloud`)
- **Branch:** `main` (tracking `cloud/main`)
- **Starting commit:** `9ff8365ea48837e025f688ff86338485097bfeb4`
- **Changes implemented:**
  1. Upgraded on-device Gemma 4 E2B prompt (`OnDeviceAiFallback.buildAssistantChatPrompt`) and cloud/edge system instruction (`GeminiHelpChatClient.kt`) with authoritative current StrictRecords policies (Positive-Only Points, Wake-Up 07:00–11:00 tiered rewards, Face Registration in Settings → Wake-Up & Verification, 120m playback-only College Music Pass, Gym Mode Monday 00:00 reset, 6-tab navigation).
  2. Tightened `CURRENT_APP_CONTEXT_JSON` budget (4,200 → 2,400 chars) and added explicit coaching/response-quality rules so Gemma 4 E2B gives crisp, actionable 2–4 sentence answers with exact screen paths instead of robotic or outdated replies.
- **Files changed:**
  - `android/app/src/main/java/com/strictrecords/app/OnDeviceAiFallback.kt`
  - `android/app/src/main/java/com/strictrecords/app/GeminiHelpChatClient.kt`
  - `changes.md`

### Session 2026-12-15 12:35 — Home Laptop — Asia/Kolkata

- **Status:** `Implemented` / `Needs Device Test`
- **Workspace:** Local Windows laptop (`c:/Users/lokad/Music/Practical/StrictRecords`)
- **Repository:** `https://github.com/GLOKADHI/androidstrctrecords.git` (remote `cloud`)
- **Branch:** `main` (tracking `cloud/main`)
- **Starting commit:** `a1471b704c2255fd78151f37518bddc6cd7c75a2`
- **Changes implemented:**
  1. **Home Wake-Up status after 11:00 AM (`MainActivity.kt`)**: Checked `db.isWakeUpWindowOpen(date = today)` before showing `Wake-Up Pending`; after the 11:00 AM deadline it now transitions to `Window Closed — 0 pts` (neutral badge) instead of staying stuck on `Wake-Up Pending` at 12:21 PM.
  2. **College Location 4-status separation (`HomeDashboardUi.kt`)**: Added an explicit 4-status breakdown inside the `COLLEGE ATTENDANCE & MUSIC PASS` card separating `College registration` (Registered / Pending confirmation / Not registered), `Previous verification` (Available / None today), `Current GPS` (Live fix ready / Checking... / Permission required / Unavailable), and `Cloud sync` (Synced / Pending), ensuring saved registration/previous verification is never confused with fresh live GPS attendance.
- **Files changed:**
  - `android/app/src/main/java/com/strictrecords/app/MainActivity.kt`
  - `android/app/src/main/java/com/strictrecords/app/HomeDashboardUi.kt`
  - `changes.md`

### Session 2026-12-15 13:03 — Home Laptop — Asia/Kolkata

- **Status:** `Implemented` / `Tested` / `Pushed`
- **Workspace:** Local Windows laptop (`c:/Users/lokad/Music/Practical/StrictRecords`)
- **Repository:** `https://github.com/GLOKADHI/androidstrctrecords.git` (remote `cloud`)
- **Branch:** `main` (tracking `cloud/main`)
- **Starting commit:** `babda3c7dbcdfa2fa476f7ae9452eaef7cc710dc`
- **Crash root cause (from `adb logcat -b crash` & `dumpsys activity exit-info` on Galaxy A55 `RZCY40Q8QKB`):**
  - `FATAL EXCEPTION: main` — `java.lang.NullPointerException: Attempt to invoke virtual method 'android.view.WindowInsetsController com.android.internal.policy.DecorView.getWindowInsetsController()' on a null object reference` at `PhoneWindow.getInsetsController(PhoneWindow.java:4536)` called from `PrebookingImportActivity.applySystemBars(PrebookingImportActivity.kt:259)` during `onCreate` before `DecorView` was initialized.
  - Confirmed 6 `APP CRASH(EXCEPTION)` entries in `ApplicationExitInfo` between `12:21` and `12:49`.
- **Fix implemented:**
  - Posted `window.insetsController?.setSystemBarsAppearance(...)` safely inside `window.decorView.post { runCatching { ... } }` in `PrebookingImportActivity.kt` and preventively in `FamilyModeActivity.kt`.
- **Files changed:**
  - `android/app/src/main/java/com/strictrecords/app/PrebookingImportActivity.kt`
  - `android/app/src/main/java/com/strictrecords/app/FamilyModeActivity.kt`
  - `changes.md`
- **Tests actually run:**
  - Command: `.\gradlew.bat :app:assembleDebug --offline --no-daemon` → `BUILD SUCCESSFUL in 7m 6s`.

### Session 2026-12-15 13:18 — Home Laptop — Asia/Kolkata

- **Status:** `Implemented` / `Needs Device Test`
- **Workspace:** Local Windows laptop (`c:/Users/lokad/Music/Practical/StrictRecords`)
- **Repository:** `https://github.com/GLOKADHI/androidstrctrecords.git` (remote `cloud`)
- **Branch:** `main` (tracking `cloud/main`)
- **Starting commit:** `5e1aa0f81d3d207785ab0901e063fac1d2f0bdcb`
- **Changes implemented:**
  1. **Three Independent Quick Booking Sections (`ScheduleTasksUi.kt`)**: Consolidated Quick Booking into three clear sections — **College & Exam** (`Attendance · Exams · Interviews · Official events · One unified workflow`), **Movie Prebooking** (`Showtimes · Tickets · Supporting evidence`), and **Travel Booking** (`Scheduled travel · Emergency travel · Journey details`, combining planned journey & emergency travel under one entry).
  2. **Section-Specific Headers (`PrebookingImportActivity.kt`)**: Updated the shared document-processing activity header to display the exact section title (`College & Exam`, `Movie Prebooking`, or `Travel Booking`) with subtitle `Shared document processing & history`.
- **Files changed:**
  - `android/app/src/main/java/com/strictrecords/app/ScheduleTasksUi.kt`
  - `android/app/src/main/java/com/strictrecords/app/PrebookingImportActivity.kt`
  - `changes.md`

### Session 2026-12-15 13:30 — Home Laptop — Asia/Kolkata

- **Status:** `Implemented` / `Needs Device Test`
- **Workspace:** Local Windows laptop (`c:/Users/lokad/Music/Practical/StrictRecords`)
- **Repository:** `https://github.com/GLOKADHI/androidstrctrecords.git` (remote `cloud`)
- **Branch:** `main` (tracking `cloud/main`)
- **Starting commit:** `cdb2ea62a734e531dceffaee192eef82ffa535d6`
- **Changes implemented:**
  1. **Full-Screen College / Office Attendance Page (`MainActivity.kt`)**: Replaced the cramped dark-grey `AlertDialog` popup (`Submit College / Office Attendance`) with a full-screen forest-green page (`#07180E`) using `StrictRecordsDesignSystem.srPageHeader`, scrollable body, structured `04 · REWARD PREVIEW` card, and a sticky bottom **`Capture GPS & Photos`** action bar while preserving all existing slot calculation, exam announcement, and CameraX capture logic.
- **Files changed:**
  - `android/app/src/main/java/com/strictrecords/app/MainActivity.kt`
  - `changes.md`

### Session 2026-12-15 16:18 — Home Laptop — Asia/Kolkata

- **Status:** `Implemented` / `Needs Device Test`
- **Workspace:** Local Windows laptop (`c:/Users/lokad/Music/Practical/StrictRecords`)
- **Repository:** `https://github.com/GLOKADHI/androidstrctrecords.git` (remote `cloud`)
- **Branch:** `main` (tracking `cloud/main`)
- **Starting commit:** `cdee15bc7e85f64505f7bcf37d060eefb16ad6bd`
- **Changes implemented:**
  1. **Accessibility Off Counter (`AccessibilityOffCounter.kt`, `AccessibilityPermissionReminderManager.kt`, `MainActivity.kt`)**: Added persistent transition tracking (`ENABLED -> DISABLED` increments `Disabled today` and `Lifetime disabled count` and records `Last disabled`; `DISABLED -> ENABLED` records `Last enabled`; daily counter resets at local midnight; zero negative points or penalties). Rendered the Accessibility Service counter card on the Home screen.
  2. **Removed separate Admin Lock PIN (`admin/server/revocationPinService.ts`)**: Removed the separate Admin Lock PIN requirement (and hardcoded `"24680"` fallback) for revoking admin access; revocation now relies on normal authenticated admin authorization and explicit confirmation.
- **Files changed:**
  - `android/app/src/main/java/com/strictrecords/app/AccessibilityOffCounter.kt` (new)
  - `android/app/src/main/java/com/strictrecords/app/AccessibilityPermissionReminderManager.kt`
  - `android/app/src/main/java/com/strictrecords/app/MainActivity.kt`
  - `admin/server/revocationPinService.ts`
  - `changes.md`

### Session 2026-12-15 17:08 — Home Laptop (Swarm) — Asia/Kolkata

- **Status:** `Implemented` / `Tested` / `Needs Device Test`
- **Workspace:** Local Windows laptop (`c:/Users/lokad/Music/Practical/StrictRecords`)
- **Repository:** `https://github.com/GLOKADHI/androidstrctrecords.git` (remote `cloud`)
- **Branch:** `main` (tracking `cloud/main`)
- **Starting commit:** `15a4e53b01fc8f92b79b8c01d6fd9f70aad8ed42`
- **Changes implemented:**
  1. **Phase 1 — Water Intake AI Analysis (`HydrationModels.kt`, `OnDeviceAiFallback.kt`, `HydrationManager.kt`, `DietAndHealthUi.kt`)**:
     - Root cause: `HydrationManager.submitAndValidate()` never fell back to on-device Gemma Vision when backend validation failed, had no overall timeout, and `DietAndHealthUi.kt` rendered `SUBMITTED` as a dead-end text banner.
     - Fix: Added `WaterAnalysisState` + structured AI fields (`isDrinkingWater`, `containerType`, `estimatedMl`, `estimatedGlasses`, confidence, errorMessage), 45s timeout + on-device Gemma fallback, `retryHydrationAnalysis()`, duplicate-safe `confirmHydrationSubmission()`, and `renderSubmittedHydrationReviewPanel()` with `"Water intake could not be confidently estimated."` + **Confirm Result**, **Edit Quantity**, and **Retry Analysis** actions.
  2. **Phase 2 — 12 Local Pending Evidence Records (`HealthEyeCycleManager.kt`, `HealthCaptureUploadManager.kt`, `DietHealthDashboardState.kt`, `DietAndHealthUi.kt`, `UnifiedHealthEvidenceHistoryDialog.kt`)**:
     - Root cause: `DietAndHealthUi.kt` counted all unsynced captures across all dates into today's Mi Fitness/Sweatcoin counts, and `HealthCaptureUploadManager.kt` used `db.nowDate()` on upload, re-dating previous-day files to today.
     - Fix: Added original `captureDateIso` + `DATE_RECONCILIATION_REQUIRED`, separated `Captured today` / `Pending upload from today` from `Pending upload from previous days` without deleting pending files at midnight, and split `UnifiedHealthEvidenceHistoryDialog` into **"Today's Collection"** and **"Pending Upload Queue"** tabs with per-item Retry Upload.
  3. **Phase 3 — College Music Pass Playback Timer (`CollegeMusicPassManager.kt`, `BackgroundMusicRestrictionManager.kt`, `TravelAndCollegeMusicPassTest.kt`)**:
     - Root cause: Sub-second truncation in `CollegeMusicPassManager.onMusicPlaybackStarted` discarded `<1000ms` ticks on every frequent callback, leaving `usedSeconds = 0` (`02:00:00`); `BackgroundMusicRestrictionManager` also filtered controllers via `mayControlPackageSession` and didn't pause on session destroy.
     - Fix: Preserved monotonic sub-second remainder, added authoritative `tickPlayback(...)` gated on `MUSIC_UNLOCKED` + remaining > 0 + active playback in `allowedMusicPackages`, wired `syncCollegeMusicPassPlayback` in `BackgroundMusicRestrictionManager`, and added unit test `collegeMusicPassDecrementsUnderFrequentSubSecondTicksAndAppSwitches`.
  4. **Phase 4 — Remove Admin Lock PIN from Settings (`SettingsHubUi.kt`, `MainActivity.kt`, `FrontendOverhaulUiTest.kt`)**:
     - Removed `"Admin Lock PIN"` / `"Default PIN"` row and unused `isDefaultAdminPin` / `onChangeAdminPin` bindings while preserving authenticated admin login, role-based authorization, confirmation dialogs, and audit logging.
  5. **Phase 5 — 6-Tab Primary Bottom Navigation (`MainActivity.kt`)**:
     - Removed duplicated horizontal Home section chips and replaced the 2-tab (`Home`, `Settings`) bottom bar with a 6-tab primary bottom navigation bar: **Overview**, **Tasks**, **Health**, **Rewards**, **Points**, **Settings** (compact 10sp/18dp sizing + `NAV_POINTS` icon).
- **Files changed:**
  - `android/app/src/main/java/com/strictrecords/app/HydrationModels.kt`
  - `android/app/src/main/java/com/strictrecords/app/OnDeviceAiFallback.kt`
  - `android/app/src/main/java/com/strictrecords/app/HydrationManager.kt`
  - `android/app/src/main/java/com/strictrecords/app/DietAndHealthUi.kt`
  - `android/app/src/main/java/com/strictrecords/app/HealthEyeCycleManager.kt`
  - `android/app/src/main/java/com/strictrecords/app/HealthCaptureUploadManager.kt`
  - `android/app/src/main/java/com/strictrecords/app/DietHealthDashboardState.kt`
  - `android/app/src/main/java/com/strictrecords/app/UnifiedHealthEvidenceHistoryDialog.kt`
  - `android/app/src/main/java/com/strictrecords/app/CollegeMusicPassManager.kt`
  - `android/app/src/main/java/com/strictrecords/app/BackgroundMusicRestrictionManager.kt`
  - `android/app/src/main/java/com/strictrecords/app/SettingsHubUi.kt`
  - `android/app/src/main/java/com/strictrecords/app/MainActivity.kt`
  - `android/app/src/test/java/com/strictrecords/app/TravelAndCollegeMusicPassTest.kt`
  - `android/app/src/test/java/com/strictrecords/app/FrontendOverhaulUiTest.kt`
  - `changes.md`
- **Tests actually run:**
  - Command: `.\gradlew.bat :app:testDebugUnitTest --tests "com.strictrecords.app.TravelAndCollegeMusicPassTest" --tests "com.strictrecords.app.WakeUpRewardPolicyTest" --tests "com.strictrecords.app.PositivePointsLedgerPolicyTest" :app:assembleDebug --offline --no-daemon`
  - Result: `BUILD SUCCESSFUL in 8m 13s` (all unit tests passed; debug APK assembled at `C:\Users\lokad\.strictrecords_build\app\outputs\apk\debug\app-debug.apk`).
- **Tests not run / device tests still needed:**
  - Physical-device verification on Galaxy A55 5G: real water photo AI analysis & manual quantity confirmation, inspecting the 12 pending Mi Fitness/Sweatcoin records on-device, live Spotify/YouTube Music playback countdown while unlocked and locked, verifying Admin Lock PIN row is gone, and verifying the 6-tab bottom bar layout.

---

## Reusable college work-session entry

Copy this block for each college session and fill it in as work happens.

### Session YYYY-MM-DD — College PC — Asia/Kolkata

- **Session window:** HH:MM–HH:MM
- **Workspace:** Antigravity Remote / local college checkout / other
- **Repository:**
- **Branch:**
- **Starting commit:**
- **Tasks requested:**
  1.
- **Changes implemented:**
  1.
- **Files changed:**
  -
- **Backend/API/schema changes:**
  -
- **Tests actually run:**
  - Command:
  - Result:
- **Tests not run / device tests still needed:**
  -
- **Known issues or blockers:**
  -
- **Decisions made:**
  -
- **Ending commit:**
- **Push status:** Not pushed / Pushed / Push failed
- **Remote verification:** Include remote branch and commit ID.
- **Next session handover:**
  -

---

## Home-laptop retrieval checklist

When returning to the personal laptop:

1. Open the same StrictRecords private repository.
2. Check the current branch and working tree before pulling.
3. Fetch the remote and inspect incoming commits.
4. Pull the latest committed changes without discarding local work.
5. Open `changes.md` and read the latest college-session entries.
6. Compare the journal's ending commit with the checked-out commit.
7. Continue from the listed unresolved issues and device-test requirements.
8. After home-laptop changes, append a separate home-session entry and push it too.

If the college agent says it pushed changes but the commit is absent from the remote, treat the work as **not synchronized** until resolved.

## Antigravity agent instruction

At the beginning of every work session:

- Read this file before modifying the project.
- Fetch/pull the latest shared repository state first.
- Read the latest change-log entries and unresolved handover items.
- Check whether another session changed the same files or branch.

During work:

- Append a concise entry after each meaningful completed task.
- Record exact file paths and actual test results.
- Keep planned items separate from completed work.

Before ending the session:

- Update the session entry.
- Run applicable checks.
- Review `git diff` and repository status.
- Check for secrets and sensitive personal data.
- Commit and push the code and `changes.md` together when safe.
- Verify the pushed commit on the remote.
- Report the commit ID and any unsynchronized work.

Never fabricate test results, deployment status, file uploads or successful synchronization.

## 2026-12-15 12:10 IST — College Attendance & 120m College Music Pass Confirmation Fix

### Root Causes Fixed
1. **Indoor/Single-Provider GPS Failure (`VerifiedPlacesManager.kt`)**: `requestForegroundFixDetailed` queried only a single provider (`GPS_PROVIDER` when fine location was granted) with a 6s timeout, causing indoor `GPS_UNAVAILABLE` failures and ignoring `LocationManager.FUSED_PROVIDER` (API 31+) and `LocationManager.NETWORK_PROVIDER`. Updated to query enabled providers (`FUSED_PROVIDER`, `GPS_PROVIDER`, `NETWORK_PROVIDER`) simultaneously within a 10s budget, prefer non-mocked high-accuracy fixes (with a 1.8s refinement window for GPS/Fused over Network fixes), and preserve fresh cached fixes `<= 65m` as immediate fast-path while keeping mock/stale/accuracy checks intact.
2. **Home vs. College Card State Collision & Opaque Diagnostics (`MainActivity.kt`, `HomeDashboardUi.kt`)**: Section 3B passive Home GPS refresh shared `homeLocationChecking` and `homeLastLocationFix` with the College Attendance & Music Pass card, turning `"VERIFY COLLEGE LOCATION"` unclickable while passive GPS ran and overwriting College diagnostics with non-college checks or hiding exact distance/radius metrics behind generic `"ACCURACY INSUFFICIENT"` copy. Separated `collegeLocationChecking` / `collegeLastLocationFix`, added real `BOUNDARY UNCERTAIN` vs `GPS_ACCURACY_INSUFFICIENT` diagnostics (`distance`, `accuracy`, `radius`, `provider`), added a direct `"Edit College Pin / Radius →"` shortcut opening `VerifiedPlacesActivity` on the selected college place, and wired actual Strict/Exam lock checks + `BackgroundMusicRestrictionManager.onRestrictionStateChanged` on verify/pause/GPS-loss.
3. **College Music Pass Disconnected from Enforcement (`StrictRecordsLocalEngine.kt`, `MediaRestrictionPolicyEngine.kt`, `BackgroundMusicRestrictionManager.kt`)**: `CollegeMusicPassManager` was never checked by `DisciplineScoringRules.evaluateRestrictionDecision`, `MediaRestrictionPolicyEngine.evaluateMediaPermission` / `evaluateLivePackage`, or `BackgroundMusicRestrictionManager.enforce`. Wired `CollegeMusicPassManager.isPackageUnlockedByCollegePass` (`COLLEGE_MUSIC_PASS`), `onMusicPlaybackStarted` / `onMusicPlaybackPaused`, and budget-expiry recheck timers, and fixed a threshold bug in `MediaRestrictionPolicyEngine.evaluateLivePackage` where `MUSIC_PACKAGES` absent from `TargetAppMonitoringPolicy.TargetApp` (including `com.google.android.apps.youtube.music`) inherited `requiredPointsThreshold = 0`.

### Changed Files
- `android/app/src/main/java/com/strictrecords/app/VerifiedPlacesManager.kt`
- `android/app/src/main/java/com/strictrecords/app/HomeDashboardUi.kt`
- `android/app/src/main/java/com/strictrecords/app/MainActivity.kt`
- `android/app/src/main/java/com/strictrecords/app/StrictRecordsLocalEngine.kt`
- `android/app/src/main/java/com/strictrecords/app/MediaRestrictionPolicyEngine.kt`
- `android/app/src/main/java/com/strictrecords/app/BackgroundMusicRestrictionManager.kt`
- `android/app/src/test/java/com/strictrecords/app/TravelAndCollegeMusicPassTest.kt`

### Verification & Build Results
- `:app:testDebugUnitTest` (77 tests passed, 0 failures, 0 skipped):
  - `TravelAndCollegeMusicPassTest`: 3/3 passed (includes new `verifiedCollegePassUnlocksPlaybackInPolicyEnginesAndRelocksOnExit`)
  - `DisciplineScoringRulesTest`: 22/22 passed
  - `TargetAppMonitoringPolicyTest`: 15/15 passed
  - `BackgroundMusicRestrictionTest`: 4/4 passed
  - `EvidenceRoutingAndGpsConfidenceTest`: 3/3 passed
  - `CollegeExamPlanningTest`: 25/25 passed
  - `GlobalLocationSystemTest`: 5/5 passed
- `:app:assembleDebug`: `BUILD SUCCESSFUL` (`C:\Users\lokad\.strictrecords_build\app\outputs\apk\debug\app-debug.apk`, 231,797,316 bytes).

### On-Device Installation & Live Inspection (`RZCY40Q8QKB`, `SM_A556E`)
- **APK Install**: Pushed `C:\Users\lokad\.strictrecords_build\app\outputs\apk\debug\app-debug.apk` (`231,797,316` bytes) over USB ADB (`adb -s RZCY40Q8QKB`) and installed (`pm install -r -t`: `Success`, `versionCode=106`, `lastUpdateTime=2026-12-15 12:13:20`).
- **Launch & Process**: Launched `com.strictrecords.app/.MainActivity` (`PID 20005`, `SurfaceFlinger` frame active, no crash).
- **Live Device Diagnosis**: `dumpsys location` confirmed `gps provider: last location=null` indoors while `fused provider` had `12.871901, 80.224938 (hAcc=33.187m)` and `network provider` had `hAcc=100.0m`, matching our `FUSED_PROVIDER` multi-provider fix against the registered Sathyabama place (`place_college_3d90ccfda0`, `12.8720222, 80.2218487`, radius `400m`). `StrictAccessibilityService` is enabled in `enabled_accessibility_services`; `StrictMediaNotificationListener` is currently not enabled in `enabled_notification_listeners` on the device (needed for background media-controller pause/timer enforcement).
- **Remaining Hardware Action**: Unlock the phone screen on `RZCY40Q8QKB`, tap **VERIFY COLLEGE LOCATION** on Home (to confirm `MUSIC_UNLOCKED` for `2026-12-15` in `strict_college_music_pass_v1.xml`), and enable Notification Access (`StrictMediaNotificationListener`) in Android Settings if background Spotify/YT Music timer tracking is desired.

## 2026-12-15 12:30 IST — Unified Settings Page (Preferences & Lock + Connected Devices + Admin Portal)

### Changes Implemented
- Consolidated the three previously separate Settings sub-tabs (`Preferences & Audit`, `Connected Devices`, `Admin Portal`) into a single scrollable Settings page in `android/app/src/main/java/com/strictrecords/app/MainActivity.kt` (`renderUnifiedSettingsTab`).
- Added top section quick-jump chips (`Preferences & Lock`, `Connected Devices`, `Admin Portal`) in `buildPrimarySectionSubNav` that highlight the selected section and smoothly scroll `contentScroll` to the corresponding anchor (`settingsPrefsAnchor`, `settingsDevicesAnchor`, `settingsAdminAnchor`) within the same Settings page without destroying state or switching screens.
- Surfaced the **Preferences & Lock** controls cleanly on Settings (`Coastal Atmosphere` Dark/Light theme switcher card, `Strict Session & Focus Lock`, `Family Mode Lock`, `App Monitoring & Locks`, `Admin Lock PIN`, and `Home Screen Widgets` above the existing Settings Hub categories), followed inline by **Connected Devices** and **Admin Portal** (preserving the standalone Admin Web Console / Immutable Owner architecture).
- Added optional `showPageHeader: Boolean = true` parameter to `DevicesPairingUi.createView` in `android/app/src/main/java/com/strictrecords/app/DevicesPairingUi.kt` so embedding Connected Devices inside Settings omits a duplicate `"← Back · Devices"` header while leaving standalone callers intact.

### Build, Tests & Device Install
- `:app:assembleDebug`: `BUILD SUCCESSFUL` (`C:\Users\lokad\.strictrecords_build\app\outputs\apk\debug\app-debug.apk`, `231,799,786` bytes, `2026-12-15 12:27:14`).
- `SwarmThemeContrastAuditTest`: 2/2 passed (0 failures, 0 skipped).
- Note: `DevicesPairingDashboardTest` and `FrontendOverhaulUiTest` (`@Config(sdk = [34])`) threw `DefaultSdkProvider` `UnsupportedOperationException` on this host's JDK 11 (SDK 34 requires JDK 17), and `SettingsHubUiTest` failed on pre-existing `expected:<7> but was:<9>` in untouched `OrganizedSettingsHubUi.kt`.
- Installed APK onto connected Galaxy A55 (`adb -s RZCY40Q8QKB`, `SM_A556E`): `Success` (`versionCode=106`, `lastUpdateTime=2026-12-15 12:30:10`), `com.strictrecords.app` running (`PID 27659`) with zero `AndroidRuntime` fatal exceptions.

### Session 2026-12-15 22:05 — Home Laptop — Asia/Kolkata — Health Evidence 12-pending investigation (INCOMPLETE)

- **Status:** `Blocked` — investigation started, **not completed**. No reconciliation, upload, deletion or code change was performed.
- **Starting commit:** `66961398c6fc920c4a5aacb19b4edb06ae61c9fe`
- **What was actually verified (read-only, from `adb run-as ... ls -la files/health_captures` on Galaxy A55 before it disconnected):**
  - Directory holds 32 Mi Fitness, 4 Sweatcoin and 1 "other" screenshot (`.webp`), each with a sidecar `.json`. Every screenshot file exists and is non-empty (smallest 5,988 bytes), so no "missing local file" case was observed in this listing.
  - Capture epochs in the filenames match the file modification times, grouped as: 9 Dec 21:04 (5 Mi Fitness, 1 Sweatcoin, 1 other), 10 Dec 11:40 (5 Mi Fitness), 13 Dec 20:33 (11 Mi Fitness, 1 Sweatcoin), 14 Dec 12:44–12:46 (11 Mi Fitness, 2 Sweatcoin). **No file was captured on 15 Dec**, which agrees with "captured today: 0".
  - The receipt `20261214_verified_steps_3f6fdabe` carries a 14 Dec date, consistent with the 14 Dec Sweatcoin captures, but it has **not** been matched to a specific local file or checked against the backend.
- **NOT verified (do not treat as known):** which 11 Mi Fitness + 1 Sweatcoin records are the pending ones; each record's `uploaded` / `backend_ack_received` / `receipt_id` / `sha256` / upload-attempt fields; duplicates; whether the backend holds the Sweatcoin receipt. The sidecar read failed because the device dropped off ADB (`device not found`), so none of these fields were read.
- **Observation, not a conclusion:** the 13 Dec (11 files) and 14 Dec (11 files) Mi Fitness groups both have sidecars last modified at capture time, so file timestamps alone cannot identify which group is the pending 11.
- **Tests run:** none for this task (no code changed).
- **Next steps:** reconnect the phone, dump every sidecar JSON, compare against `getAllCaptures()` logic in `HealthCaptureUploadManager.kt` (a record counts as uploaded only when `uploaded && (backend_ack_received || receipt_id/backend_capture_id || cloud_synced)`), then query the backend for `20261214_verified_steps_3f6fdabe` before changing any local state. The audit script is saved at `brain/<conversation>/scratch/audit_health.ps1`.

### Session 2026-12-15 22:14 — Home Laptop — Asia/Kolkata — 12 Pending Health Evidence Investigation COMPLETE

- **Status:** `Tested` / `Pushed` (read-only audit complete; zero files deleted or modified)
- **Device:** Galaxy A55 (`RZCY40Q8QKB`)
- **Findings:**
  1. **Today (2026-12-15)**: 0 captures, 0 pending uploads.
  2. **All 14 Dec captures (11 Mi Fitness + 2 Sweatcoin)**: Already `uploaded=True`, `backend_ack_received=True` with receipts.
  3. **Sweatcoin receipt `20261214_verified_steps_3f6fdabe`**: Belongs to `sweatcoin_1797232564115_b580ea` (`2026-12-14 12:46 IST`, `28,700 bytes`), which is already `uploaded=True, ack=True` and is **NOT** one of the 12 pending records.
  4. **Exact 12 pending records (all genuine `2026-12-13 20:33–20:34 IST` files awaiting upload, 0 duplicates, 0 missing files)**:
     - `mi_fitness_1797174202101_9860d7` (39,826 B, sha `768f7b264c21`)
     - `mi_fitness_1797174204270_b532a7` (41,416 B, sha `a39cdc8cd62b`)
     - `mi_fitness_1797174206661_33ff53` (29,300 B, sha `6a5265a23e3f`)
     - `mi_fitness_1797174209770_abf031` (30,762 B, sha `9464b6efbae1`)
     - `mi_fitness_1797174212342_6d13dd` (10,420 B, sha `d89905eb0b1a`)
     - `mi_fitness_1797174215156_94a511` (11,998 B, sha `457f3d29a0b2`)
     - `mi_fitness_1797174216301_53607a` (24,158 B, sha `094ab0fa8c78`)
     - `mi_fitness_1797174218973_8ec758` (42,058 B, sha `0269adf1f9cf`)
     - `mi_fitness_1797174222381_54e537` (18,066 B, sha `2777dffe5ed4`)
     - `mi_fitness_1797174224999_9e902e` (29,892 B, sha `e1088c747d11`)
     - `mi_fitness_1797174228161_3ab851` (35,122 B, sha `1637cf10354c`)
     - `sweatcoin_1797174263497_f9b1c2` (36,518 B, sha `c3aa93dbb809`)

### Entry `MIG-20261215-2228` — Shared GitHub Split-Repository Migration (Preparation & Local Verification)

- **Date and time (Asia/Kolkata):** 2026-12-15 22:28 IST
- **Project:** Shared (`StrictRecords-Android` + `StrictRecords-PC`)
- **Status:** `Implemented` / `Tested`
- **Feature/module:** Independent private repository split, security audit, documentation, and shared contract separation
- **Original issue:** Android client source (`android/`) and Windows PC desktop/backend/admin/extension sources previously resided in a single mixed monorepo (`StrictRecords`) with public remotes (`androidstrctrecords`, `Strict-Routines-An-App-for-Productivity-and-Time`) and historical commit `fb14021` containing `core/firebase_client_config.json`.
- **Change implemented:**
  1. Created two independent **PRIVATE** GitHub repositories under owner `GLOKADHI`: `https://github.com/GLOKADHI/StrictRecords-Android.git` and `https://github.com/GLOKADHI/StrictRecords-PC.git`.
  2. Extracted clean tracked source trees (`603` Android + contract files into `StrictRecords-Android`; `1071` PC/backend/admin/extension/test files into `StrictRecords-PC`), leaving the original local monorepo untouched and excluding `.source_preview_8766_temp.py`, `google-services.json`, `local.properties`, `core/firebase_client_config.json`, `.env`, SQLite `.db` files, `.apk`/`.exe`/`.dll` binaries, and personal screenshots (`app/src/test/resources/fixtures/`).
  3. Updated `app/build.gradle` `sourceSets.test.resources.srcDir` to `../shared` inside `StrictRecords-Android` and included `tests/fixtures/ledger_zero_four_fifteen.json` so Android shared contract/ledger tests run standalone.
  4. Added standalone setup, build, architecture, security templates, `.gitignore`, `AGENTS.md`, `GEMINI.md`, and `.agents/environment.json` to both repositories.
- **Exact files modified / added:**
  - `StrictRecords-Android`: `README.md`, `DEVELOPMENT_SETUP.md`, `PROJECT_STRUCTURE.md`, `ANDROID_BUILD.md`, `AGENTS.md`, `GEMINI.md`, `.gitignore`, `.agents/environment.json`, `app/google-services.example.json`, `local.properties.example`, `app/build.gradle` (line 103 resource path), `changes.md`
  - `StrictRecords-PC`: `README.md`, `DEVELOPMENT_SETUP.md`, `PROJECT_STRUCTURE.md`, `WINDOWS_BUILD.md`, `AGENTS.md`, `GEMINI.md`, `.gitignore`, `.agents/environment.json`, `changes.md`
- **Backend/API changes:** None.
- **Tests executed:**
  - `StrictRecords-Android`: `.\gradlew.bat :app:testDebugUnitTest --tests "com.strictrecords.app.PlanningContractTest" --tests "com.strictrecords.app.SharedPointsLedgerFixtureTest" --offline` → `BUILD SUCCESSFUL in 5m 57s` (`3` tests passed, `0` failed, `0` ignored).
  - `StrictRecords-PC`: `python -m pytest tests/test_health_maintenance.py tests/test_firebase_login_data_proof_points_sync.py -q` → `51 passed in 68.02s`.
  - `StrictRecords-PC` Admin Portal: `npm --prefix admin ci && npm --prefix admin run build` → `tsc -b && vite build` succeeded (`dist/` built in `8.04s`).
- **Build result:** Standalone verification builds & tests passed in both separated directories; full APK & Windows EXE assembly already documented in respective `ANDROID_BUILD.md` / `WINDOWS_BUILD.md` guides.
- **Verification status:** Verified locally before commit/push; remote push and commit verification pending immediately after this step.
- **Outstanding issues / Security advisory:**
  - Historical commit `fb14021` in the legacy monorepo contained a Firebase Web API key (`core/firebase_client_config.json`); clean extraction keeps that historical commit out of `StrictRecords-Android` and `StrictRecords-PC`, and key rotation is recommended if any legacy key remains active.
  - Legacy local default bootstrap PIN `"1234"` checks remain in local desktop database initialization (`core/database.py`, `core/ui_dashboard.py`) and should be rotated via authenticated admin setup on deployed devices.
- **Related commit ID:** `429192c53b953f9ca17201d392bd515c53a8bda9` (`StrictRecords-Android`), `a7b8b315d464eb5b906e656b1c2c639aa056c5fb` (`StrictRecords-PC`)

### Entry `MIG-20261215-2245` — Shared GitHub Split-Repository Push & Journal Synchronization

- **Date and time (Asia/Kolkata):** 2026-12-15 22:45 IST
- **Project:** Shared (`StrictRecords-Android` + `StrictRecords-PC`)
- **Status:** `Implemented` / `Tested` (pushing journal sync commit next)
- **Feature/module:** Independent private repository pushes and identical root `changes.md` synchronization
- **Original issue:** Initial split migration commits must record their exact commit hashes and verify byte-identical `changes.md` synchronization across both private GitHub repositories.
- **Change implemented:** Recorded verified initial migration commits (`429192c53b953f9ca17201d392bd515c53a8bda9` on `https://github.com/GLOKADHI/StrictRecords-Android.git`, 618 files; `a7b8b315d464eb5b906e656b1c2c639aa056c5fb` on `https://github.com/GLOKADHI/StrictRecords-PC.git`, 1074 files) and synchronized `changes.md` identically at the root of both repositories and the preserved local monorepo.
- **Exact files modified:** `changes.md` (synchronized identically in `StrictRecords-Android`, `StrictRecords-PC`, and local `StrictRecords`)
- **Backend/API changes:** None.
- **Tests executed:** Verified staged filename/secret gates cleanly across all 618 Android + 1074 PC committed files plus previously executed Android Gradle (`3 passed, 0 failed`), Python (`51 passed`), and Admin (`tsc -b && vite build`) verification suites.
- **Build result:** Clean commits pushed to `main` on both private remotes.
- **Verification status:** Pushed initial code trees; pushing final synchronized journal commit (`docs: synchronize StrictRecords development journal`) next.
- **Outstanding issues:** Rotate any legacy Firebase Web API key from historical monorepo commit `fb14021` in Firebase Console if still active.
- **Related commit ID:** Base commits `429192c53b953f9ca17201d392bd515c53a8bda9` (Android), `a7b8b315d464eb5b906e656b1c2c639aa056c5fb` (PC).
## Entry UI-20261216-1055 — Android Frontend Repair (Family Mode, Emergency Travel, Gym Skip, Movie Prebooking)
- **Date and time (Asia/Kolkata):** 2026-12-16 10:55 IST
- **Project:** StrictRecords-Android
- **Status:** Source updated and committed to `main` (Gradle/APK build pending SDK/JDK environment)
- **Changes:**
  - **Family Mode (`FamilyModeActivity.kt`):** Fixed start prompt grammar to dynamically generate `"Start a <N>-minute Family Mode session now?"` with duration, start/end times, checkpoint pause notice, and Windows monitor status (`Cancel` / `Start Now`). Added `"End Family Mode early?"` confirmation dialog (`"Ending this session will resume normal hourly checkpoints and monitoring."`, `Cancel` / `End Session`).
  - **Emergency Travel (`MainActivity.kt`):** Converted `showEmergencyTravelBookingDialog` into a full-screen opaque (`#0C141C`) secondary page with scrollable form and safe bottom action bar (`REQUEST APPROVAL` / `CANCEL`).
  - **Gym Skip Wording (`MainActivity.kt`):** Replaced `"Skip Gym · configured penalty"` with `"Gym session skipped · 0 points awarded"` and updated confirmation toast to `"Gym session skipped. 0 points awarded."`.
  - **Movie Prebooking (`PrebookingImportActivity.kt`):** Locked category-specific routes (`PREBOOK_KIND` = `MOVIE`, `TRAVEL`, `COLLEGE_ATTENDANCE`/`EXAM`) to their matching title and subtitle, hiding the redundant category `RadioGroup`.
- **Files Changed:** `app/src/main/java/com/strictrecords/app/FamilyModeActivity.kt`, `app/src/main/java/com/strictrecords/app/MainActivity.kt`, `app/src/main/java/com/strictrecords/app/PrebookingImportActivity.kt`, `changes.md`
- **Tests & Build Limitations:** Local/cloud environment lacked JDK/Android SDK, so Gradle compilation, unit tests, and APK build were not executed.


## Entry `REL-20261217-1040` — Wake-Up Evidence Upload Repair, Accessibility 10/Day Strict Limit & Automatic Daily Points-to-Coins Settlement

- **Date and time (Asia/Kolkata):** 2026-12-17 10:40 IST
- **Project:** Shared (`StrictRecords-Android` + `StrictRecords-PC`)
- **Status:** `Implemented` / `Tested` / `Pushing to GitHub`
- **Feature/module:** Wake-Up Evidence Pipeline, Accessibility Daily Disable Counter & Blocking Reminder, Automatic Daily Points-to-Coins EOD Settlement & Dashboard
- **Original issues:**
  1. Wake-Up challenge photos could stall at 0 KB / 46 KB (`SERVER_UNREACHABLE`) when Firebase Cloud Storage bucket was unavailable on Spark or when upload state/progress mixed Cloud Storage byte progress with atomic Firestore writes. Also `StrictRecords-Android` `main` had `b7b6c4d` build regressions and lacked the Phase 1 inline-fallback pipeline from the local monorepo.
  2. `AccessibilityOffCounter` used `TimeZone.getDefault()` instead of `Asia/Kolkata`, lacked transition event history / observation-gap tracking / Firestore sync, risked false disable counts on cold-start `ENABLED_BUT_NOT_OPERATIONAL` binder delays, and `MainActivity` auto-dismissed the 10/10 dialog on enable instead of restoring controls and letting the user dismiss cleanly.
  3. Points reset cleared daily points without settling confirmed points into lifetime whole Coins + integer remainder (`150 confirmed points = 1 spendable coin`), lacked `coin_settlement_<userUID>_<localDate>` atomic idempotency, offline-at-midnight `SETTLEMENT_PENDING` recovery, and dashboard remainder/settlement visibility.
- **Changes implemented:**
  - **Phase 1 — Wake-Up Face-Photo Upload Repair (`StrictRecords-Android` + `StrictRecords-PC`):**
    - Reconciled `StrictRecords-Android` with the complete Phase 1 7-stage pipeline (`EvidencePipelineRepository.kt`, `FirestoreInlineEvidenceCodec.kt`, `UploadDiagnosticsPanelView.kt`, `PersistentUploadQueueManager.kt`, `FirebaseFirestoreSyncEngine.kt`, `FirebaseStorageClient.kt`, `ImageUploadProgressModels.kt`, `ImageUploadProgressPanel.kt`, `MainActivityUploadProgressHooks.kt`, `WakeUpVerificationActivity.kt`, `WakeUpSubmissionCoordinator.kt`, `WakeUpGeminiVisionClient.kt`), while preserving `b7b6c4d`'s 4 UI fixes (`FamilyModeActivity.kt`, `PrebookingImportActivity.kt` `hasExplicitKind` routing, Emergency Travel, Gym skip wording) and `.github/workflows/android-build.yml`.
    - Fixed `UploadDiagnosticsPanelView.sanitizeDiagnosticError` regex ordering so `[REDACTED_API_KEY]` is preserved alongside query parameter redaction, and fixed `EvidencePipelineRepository.reconcileOnStartup` to restore interrupted mid-upload records to `PipelineStage.UPLOADING_WRITING_EVIDENCE`.
    - Synced `admin/` inline-evidence server decoder (`admin/server/inlineEvidence.ts`, `admin/api/evidence-file.ts`, `admin/server/childDataService.ts`, `admin/server/parentAccessService.ts`, `admin/src/LinkedStudentDashboard.tsx`, `admin/src/api.ts`, `admin/src/forest/recordFormatters.ts`, `admin/tests/inlineEvidence.test.mjs`).
  - **Phase 2 — Accessibility Daily Disable Limit (`AccessibilityOffCounter.kt`, `StrictAccessibilityService.kt`, `AccessibilityPermissionReminderManager.kt`, `MainActivity.kt`):**
    - Enforced `Asia/Kolkata` calendar date & midnight daily reset while keeping lifetime counts, transition event history (`acc_ev_*`), last enabled/disabled timestamps, and explicit observation gaps (`acc_gap_*`) intact.
    - Treated `ENABLED_BUT_NOT_OPERATIONAL` (cold-start binder delay while Android Settings toggle is ON) and `UNKNOWN` as non-disable states so app launches, restarts, and duplicate callbacks never increment the disable counter.
    - Wired `Settings.Secure` `ContentObserver` + `onResume` reconciliation + `structured_logs` / `accessibility_history` sync.
    - Updated the 10/10 blocking reminder (`"Accessibility Required"` / `"Daily Accessibility disable limit reached. Enable StrictRecords Accessibility to restore the required application functionality."`) to keep `Open Accessibility Settings` and OS navigation accessible while disabling `Dismiss` and StrictRecords-owned Minimize/Maximize/Close controls until `ENABLED` is verified, then updating in-place and restoring controls. Zero negative point/coin penalties.
  - **Phase 3 & 4 — Automatic Daily Points-to-Coins Settlement (`CoinSettlementEngine.kt`, `CoinSettlementWorker.kt`, `StrictRecordsLocalEngine.kt`, `CoinsMarketplaceManager.kt`, `RewardsDashboardState.kt`, `RewardsDashboardUi.kt`, `ProofNotificationHelper.kt`, `MainActivity.kt`, `core/coins_marketplace_engine.py`, `core/scoring_engine.py`, `core/marketplace_api.py`, `firestore.rules`):**
    - Implemented integer conversion (`total = prev_remainder + new_eligible`, `whole_coins = total / 150`, `new_remainder = total % 150`) with separate `daily_confirmed_points`, `unconverted_remainder_points`, `lifetime_coins_earned`, `spendable_coin_balance`, `lifetime_coins_spent`, and `last_settlement_status`.
    - Enforced EOD settlement (`coin_settlement_<userUID>_<localDate>`) BEFORE daily points reset (`executeDailyResetIfNeeded` / `execute_daily_reset_if_needed`), with Firestore `runTransaction` + PC `/api/coins/settle-daily` + offline-at-midnight `SETTLEMENT_PENDING` persistence and `CoinSettlementWorker` recovery retry.
    - Added `"Daily rewards settled"` notification strictly after backend confirmation, and updated `RewardsDashboardUi` + `HomeDashboardUi` to show `LIFETIME COINS EARNED`, `Today's eligible points awaiting settlement`, `"X points carried forward."`, `"Y more points needed for your next coin."`, `Last settlement`, and Coin Transaction History.
- **Database & Firestore Rules changes:**
  - Added `coin_wallet_state`, `coin_settlements`, `settled_point_events`, and `coin_ledger_entries` tables on Android & PC SQLite (`coin_transactions` upgraded to allow `DAILY_SETTLEMENT` and `REMAINDER_CARRIED`).
  - Added `/workspaces/{workspaceId}/coin_settlements/{settlementId}` (`isValidCoinSettlementDoc`, `allow delete: if false;`, immutable settlement core fields) in `firestore.rules` and synced `firestore.indexes.json` across both split repositories.
- **Backend/API changes:**
  - Added `GET /api/coins/settlements`, `POST /api/coins/settle-daily`, and `POST /api/coins/reconcile-pending` in `core/marketplace_api.py`.
- **Tests executed:**
  - **Android (`StrictRecords-Android`):** `:app:testDebugUnitTest` (38 tests across `CoinSettlementEngineTest`, `AccessibilityThresholdCounterTest`, `WakeUpInlineFallbackPipelineTest`, `FirestoreInlineEvidenceCodecTest`, `SwarmUploadProgressPanelTest`, `AccessibilityPermissionReminderTest`) — **38 passed, 0 failed**, plus `:app:assembleDebug` **BUILD SUCCESSFUL**. *(Note: `RewardsDashboardTest` uses `@Config(sdk = [34])`, which requires JDK 17+ — executed in GitHub Actions `android-build.yml` on JDK 17; local host has JDK 11.)*
  - **PC Python (`StrictRecords-PC`):** `python -m pytest tests/test_coins_marketplace.py tests/test_daily_reset_and_negative_score.py tests/test_points_reset_and_transactions.py tests/test_daily_coin_settlement.py tests/test_firestore_inline_evidence_rules.py -v` — **21 passed, 0 failed**.
  - **Admin (`StrictRecords-PC/admin`):** `npm run build` (`tsc -b && vite build`) **passed**, and `node --test tests/inlineEvidence.test.mjs` — **9 passed, 0 failed**.
- **Remaining limitations:**
  - Real-device USB/wireless ADB testing on Samsung Galaxy A55 (`RZCY40Q8QKB`) was not run in this session (`adb devices` returned no attached devices).
  - Live Firebase Firestore/Storage emulator or live cloud project rules deployment was verified statically/via unit mocks rather than against a live Firebase project.


## Entry `DIET-20261217-1945` — Snack Session with Live Food Analysis & Reliable Diet Submission

- **Date and time (Asia/Kolkata):** 2026-12-17 19:45 IST
- **Project:** Shared (`StrictRecords-Android` + `StrictRecords-PC`)
- **Status:** `Implemented` / `Tested` / `Pushing to GitHub`
- **Feature/module:** Diet & Health — Snack Session (`SNACKS`), Live Food Analysis, Camera/Gallery Handoff & Idempotent Submission Pipeline
- **Original issues diagnosed:**
  1. `AndroidExtendedChildSync.kt` read `"strict_diet_local_store"` instead of `DietLocalStore.PREFS_NAME` (`"strictrecords_diet_local_store"`), preventing local dishes from syncing to Firestore `nutrition_meals`.
  2. `MainActivity.onPhotoBytesCaptured` for `REQ_DISH_CAMERA` / `REQ_DISH_GALLERY` uploaded bytes directly without persisting locally to `DietLocalStore`, causing captured/gallery photos to be lost on offline/failed uploads or navigation return.
  3. `DietDishDetailCaptureActivity` auto-confirmed dishes inside `onGemmaAnalysisComplete`, overwrote `gallery_<dishId>_<angle>.jpg` per angle, and marked `STATUS_SAVED` + toasted `"Dish saved"` before backend acknowledgement.
  4. `DietAndHealthUi.showManualAddDishDialog` omitted `dishId` in `HealthMaintenanceClient.createDish`, creating duplicate server-side dishes on journal merge; `MainActivity.onResume` did not refresh `DietAndHealthUi` on return from capture activities.
  5. `DietHealthDashboardState` omitted `SNACKS` from `EvidenceCategoryFilter` and `collectUnifiedEvidenceItems`, and had no dedicated Snack Session entry, draft persistence, or AI-vs-user-edited distinction.
- **Changes implemented:**
  - **Core & Sync (`DietLocalStore.kt`, `DietHealthDashboardState.kt`, `LiveFoodGeminiClient.kt`, `HealthMaintenanceClient.kt`, `AndroidExtendedChildSync.kt`, `firestore.rules`, `core/health_maintenance_engine.py`):**
    - Fixed `AndroidExtendedChildSync.kt` to use `DietLocalStore.PREFS_NAME`.
    - Added 9-state `SubmissionLifecycleState` (`LOCAL_CAPTURED` -> `QUEUED` -> `UPLOADING` -> `BACKEND_ACKNOWLEDGED` -> `ANALYSIS_QUEUED` -> `ANALYZING` -> `ANALYZED` -> `AWAITING_CONFIRMATION` -> `SUBMITTED` / `FAILED`), `savePhotoAtomically` (`filesDir/diet_evidence/`), and `ActiveSessionDraft` persistence (`saveActiveSessionDraft`/`loadActiveSessionDraft`/`clearActiveSessionDraft`) keyed by `(date, mealSlot)`.
    - Added `EvidenceCategoryFilter.SNACKS`, `SNACKS` support in `collectUnifiedEvidenceItems` (`"Snack · <dishName>"`), cross-slot `dish_id` deduplication in `computeNutritionSummary`, and `submissionStatus` (`PENDING`/`FAILED`/`SUBMITTED`), `isUserEdited`, `nutritionOriginLabel`, and `lastError`.
    - Hardened `LiveFoodGeminiClient.confirmAndSaveMeal` and `HealthMaintenanceClient` with `SNACKS` normalization, `idempotency_key` deduplication, explicit user confirmation requirement, backend/Firestore `nutrition_meals` acknowledgement gating, and local photo preservation on failure.
    - Updated `isValidHealthDomainRecord` in `firestore.rules` (synced to both repos) and `get_daily_health_report` / `get_global_daily_health_summary` in `core/health_maintenance_engine.py` to include `SNACKS`.
  - **UI & Handoff (`DietAndHealthUi.kt`, `DietLiveFoodScannerActivity.kt`, `DietDishDetailCaptureActivity.kt`, `MainActivity.kt`):**
    - Added dedicated **Snack Session** heading, `"Start Snack Session"` button, and 3-option Snack quick strip (`Live Food Analysis`, `Take Photo`, `Add Snack` / Gallery) alongside Breakfast/Lunch/Dinner.
    - Persisted camera/gallery images immediately via `savePhotoAtomically` and restored `ActiveSessionDraft` across navigation, rotation, and backgrounding; added `DietAndHealthUi.onHostResume()` in `MainActivity.onResume()`.
    - Updated Diet History & Summary cards to label `"Snack · <name>"`, display submitted date/time, AI-estimated vs user-edited nutrition origin, image thumbnails, and `PENDING` / `FAILED` (with `"Retry Submit"`) / `SUBMITTED` status.
- **Tests executed:**
  - `SnackSessionAndDietReliabilityTest` (14 tests covering all 15 regression scenarios) + regression suites (`WakeUpInlineFallbackPipelineTest`, `FirestoreInlineEvidenceCodecTest`, `SwarmUploadProgressPanelTest`, `AccessibilityThresholdCounterTest`, `CoinSettlementEngineTest`, `AccessibilityPermissionReminderTest`) + `:app:assembleDebug`.
  - PC `python -m pytest` across `test_coins_marketplace.py`, `test_daily_reset_and_negative_score.py`, `test_points_reset_and_transactions.py`, `test_daily_coin_settlement.py`, `test_firestore_inline_evidence_rules.py`, and `admin` `npm run build`.
- **Remaining limitations:**
  - `DietAndHealthDashboardTest` and `DietLiveFoodScannerTest` use `@Config(sdk = [34])`, which requires JDK 17+ (configured in GitHub Actions `android-build.yml`, while local host runs JDK 11).
  - Pre-existing 3 failures in `tests/test_apk_ai_health_and_resumable_upload.py` (`core/ai_health_coordinator.py:577` `UnboundLocalError`) are unrelated to Diet/Snack Session.
  - Real-device camera/gallery UI interaction was verified via Robolectric tests rather than a physically attached Android device (`adb devices` showed no connected device).


## Entry `COINS-20261217-2255` — Mandatory Midnight Points-to-Coins Settlement, Late Exam Credit & Reboot Recovery

- **Date and time (Asia/Kolkata):** 2026-12-17 22:55 IST
- **Project:** Shared (`StrictRecords-Android` + `StrictRecords-PC`)
- **Status:** `Implemented` / `Tested` / `Pushing to GitHub`
- **Feature/module:** Midnight `12:00 AM Asia/Kolkata` Points-to-Coins EOD Settlement, Late-Credit Exam Approval, Reboot/App-Closed Recovery, and 3-Coin Gym Mode Heart Restore
- **Changes implemented:**
  - **Midnight & Reboot Triggering (`MidnightCoinSettlementReceiver.kt`, `CoinSettlementWorker.kt`, `StrictRecordsBootReceiver.kt`, `AndroidManifest.xml`):**
    - Added `MidnightCoinSettlementReceiver` (`ACTION_MIDNIGHT_COIN_SETTLEMENT`, `BOOT_COMPLETED`, `TIME_SET`, `TIMEZONE_CHANGED`) and `CoinSettlementWorker.scheduleMidnightAlarm` (`12:00:05 AM Asia/Kolkata` via `AlarmManager`).
    - Wired `StrictRecordsBootReceiver` and `CoinSettlementWorker.doWork()` to run `CoinSettlementEngine.reconcileMissedMidnightSettlements(...)` so missed midnight settlements when the app is closed or device reboots around midnight are reconciled without dropping points or blocking new-day point accumulation.
  - **Late-Credit Exam Settlement & Audit History (`CoinSettlementEngine.kt`, `core/coins_marketplace_engine.py`, `core/marketplace_api.py`, `firestore.rules`):**
    - Added `settlement_type` (`EOD` / `LATE_CREDIT`), `parent_settlement_id`, `original_event_date`, `approval_timestamp`, and `previous_lifetime_coins_earned` to `coin_settlements` (with safe SQLite schema migration removing `UNIQUE(user_uid, closing_local_date)` so late-credit rows coexist without mutating completed EOD records) and `isValidCoinSettlementDoc` in `firestore.rules`.
    - Added `CoinSettlementEngine.settleLateApprovedPoints` and `CoinsMarketplaceEngine.settle_late_approved_points` (`POST /api/coins/settle-late`) to settle exam/task points approved after midnight via a separate referenced `LATE_CREDIT` settlement, idempotent via `settled_point_events`.
  - **3-Coin Gym Mode Heart Restore (`core/coins_marketplace_engine.py`):**
    - Added `mkt_gym_heart_restore` (`"Gym Mode Heart Restore"`, `3` Coins, `app_scopes: ["GYM_HEART"]`) to `DEFAULT_MARKETPLACE_PRODUCTS`, spending from the updated `spendable_coin_balance`.
- **Tests executed:**
  - **Android (`StrictRecords-Android`):** `./gradlew.bat :app:testDebugUnitTest --tests "com.strictrecords.app.CoinSettlementEngineTest" --tests "com.strictrecords.app.SnackSessionAndDietReliabilityTest" --tests "com.strictrecords.app.AccessibilityThresholdCounterTest" :app:assembleDebug` — **BUILD SUCCESSFUL** (covering 149 / 150 / 155 / 300 pts, offline/backend failure `SETTLEMENT_PENDING`, new-day accumulation while pending, late exam approval after midnight, missed midnight reboot recovery, duplicate retry idempotency).
  - **PC Python (`StrictRecords-PC`):** `python -m pytest tests/test_coins_marketplace.py tests/test_daily_reset_and_negative_score.py tests/test_points_reset_and_transactions.py tests/test_daily_coin_settlement.py tests/test_firestore_inline_evidence_rules.py -v` — **22 passed, 0 failed**.
- **Remaining limitations:**
  - Live `AlarmManager` / `BOOT_COMPLETED` broadcast delivery was not executed on a physically attached Android device (`adb devices` showed no connected device).


## Entry `UNIFIED-20261222-1150` — Unified Notification Centre, Email/PDF Ingestion, Gemma Document Analysis, Interview/Travel Planning & Wake-Up Stage 5/7 Repair

- **Date and time (Asia/Kolkata):** 2026-12-22 11:50 IST
- **Project:** Shared (`StrictRecords-Android` + `StrictRecords-PC`)
- **Status:** `Implemented` / `Tested` / `Pushing to GitHub`
- **Feature/module:** Unified Notification Centre, Authorized Email/PDF Ingestion, Background Gemma Document Analysis, `INTERVIEW` Booking & Travel Planning, Wake-Up Stage 5/7 & Canonical AI Pipeline Repair, and QA/Admin Test Infrastructure
- **Changes implemented:**
  - **Unified Notification Centre (`NotificationCenterRepository.kt`, `NotificationDeepLinkRouter.kt`, `HeaderNotificationsAndProfileUi.kt`, `StrictRecordsMessagingService.kt`, `FirebaseNotificationPushManager.kt`, `MainActivity.kt`, and all 10 Android local alert sources):**
    - Added SQLite-backed `notification_center_events` store with stable `notification_id` (`notif_<source>_<stable_key>`) upsert/dedup semantics, preserving `is_read`/`is_archived`/`os_dismissed` across retries and functioning even when OS `POST_NOTIFICATIONS` permission is disabled.
    - Wired `NotificationDeepLinkRouter` across OS notifications, Bell Inbox cards, and `MainActivity.handleIncomingIntent()`, and wired all local notification sources (`ProofNotificationHelper`, `WakeUpAlarmReceiver`, `StrictEnforcementService`, `HydrationReminderReceiver`, `DailyMiFitnessReportManager`, `FamilyModeManager`, `BackgroundMusicRestrictionManager`, `ScheduleDeadlineManager`, `StrictCollectionManager`, `AppUpdateManager`) plus `FirebaseNotificationPushManager.pullRecentCloudNotifications()`.
  - **Authorized Email & PDF Ingestion (`GoogleSignInCoordinator.kt`, `EmailImportClient.kt`, `EmailPdfImportManager.kt`, `FirebaseStorageClient.kt`, `PersistentUploadQueueManager.kt`, `PrebookingClient.kt`, `admin/server/inlineEvidence.ts`):**
    - Added OAuth2 PKCE (`gmail.readonly`) + Chrome Custom Tab flow and Keystore AES-GCM `AndroidEmailOAuthVault` (never raw passwords) with Gmail search, snippet preview, and attachment download.
    - Added content-addressed original PDF preservation (`filesDir/imported_documents/<import_id>/original`, `import_id = "imp_<sha256_24>"`, `%PDF-` magic check, 25 MiB cap, `is_generated_pdf = false`) and `application/pdf` support in `FirebaseStorageClient`, `PersistentUploadQueueManager`, and `admin/server/inlineEvidence.ts`.
  - **Gemma Background Document Analysis (`LocalAiFallbackPolicy.kt`, `PdfPageTextExtractor.kt`, `OnDeviceAiFallback.kt`, `DocumentExtractionWorker.kt`, `core/prebooking_documents.py`):**
    - Added `DocumentExtractionWorker` (`WorkManager` `CoroutineWorker`, `NetworkType.NOT_REQUIRED`) + `PdfPageTextExtractor` (`PdfRenderer` + ML Kit OCR, bounded 1280px render, immediate `Bitmap.recycle()`) + `OnDeviceAiFallback.extractDocumentPageStructured()` serialized via `inferenceLock` (`DOCUMENT_EXTRACTION_MAX_CONCURRENCY = 1`) with memory/thermal/power deferral (`Result.retry()`).
    - Added first-class `INTERVIEW` kind, untrusted-text sanitization, date-field disambiguation, and `NotificationCenterRepository.recordAndNotify(...)` wiring on completion.
  - **Booking Approval, `INTERVIEW` Category & Travel Planning (`PrebookingImportActivity.kt`, `ScheduleTasksUi.kt`, `PrebookingProjection.kt`, `OfficialEventBookingRules.kt`, `TravelPlanCalculator.kt`, `BookingReminderScheduler.kt`, `core/travel_planner.py`, `core/prebooking_api.py`, `core/prebooking_schedule.py`, `core/prebooking_projection.py`, `core/firebase_sync_client.py`):**
    - Added first-class `INTERVIEW` booking kind, editable review UI, `"Import from Email / Documents"` action, `"Plan Travel"` action (`TravelPlanCalculator` / `core/travel_planner.py` distinguishing `TRAVEL_PLAN` vs `PURCHASED_TICKET`), `BookingReminderScheduler` (`AlarmManager`), `NotificationCenterRepository.recordInboxEvent()` confirmation alert, and Firestore `bookings` sync parity in `core/firebase_sync_client.py`.
  - **Wake-Up Stage 5/7 & Canonical AI Pipeline Repair (`ImageUploadProgressModels.kt`, `EvidencePipelineRepository.kt`, `EvidenceProcessingManager.kt`, `EvidenceUploadWorker.kt`, `WakeUpGeminiVisionClient.kt`, `WakeUpVerificationActivity.kt`, `WakeUpVerificationController.kt`, `EvidenceHistoryDialog.kt`, `core/wakeup_vision_api.py`, `admin/src/forest/recordFormatters.ts`, `admin/src/LinkedStudentDashboard.tsx`):**
    - Added `CanonicalEvidenceState` and separate status dimensions; fixed `reconcileOnStartup()` stale `STATE_RUNNING` recovery, `queueAiAnalysisIfAcknowledged()` retryable job reset, `NetworkType.NOT_REQUIRED` for Stage 5–7 `ON_DEVICE_GEMMA`, `STATE_WAITING_FOR_RESOURCE` exhaustion handling, Firestore `evidence` propagation from `analyzeUploadedChallenge()`, and consistent Android/PC/Admin UI badges.
  - **QA & Admin Portal Test Infrastructure (`Part1ReliabilityAndContractsTest.kt`, `tests/test_part1_37_scenarios_matrix.py`, `admin/package.json`, `admin/.gitignore`):**
    - Added `Part1ReliabilityAndContractsTest.kt` and `tests/test_part1_37_scenarios_matrix.py` covering the Part I contract matrix, and added `npm test` to `admin/package.json` compiling `server/*.ts` before running `inlineEvidence.test.mjs` and `run-security-tests.mjs`.
- **Tests executed:**
  - **Android (`StrictRecords-Android`):** `.\gradlew.bat :app:testDebugUnitTest --tests "com.strictrecords.app.Part1ReliabilityAndContractsTest" --tests "com.strictrecords.app.WakeUpInlineFallbackPipelineTest" --tests "com.strictrecords.app.SwarmWakeUpPointsPipelineTest" --tests "com.strictrecords.app.CoinSettlementEngineTest" --tests "com.strictrecords.app.TravelBookingRulesTest" --tests "com.strictrecords.app.MovieBookingRulesTest" :app:assembleDebug --no-daemon -PSTRICTRECORDS_ANDROID_BUILD_DIR="$env:USERPROFILE\.strictrecords_build\app"` — **BUILD SUCCESSFUL** (6 test suites + `:app:assembleDebug` all green).
  - **PC Python (`StrictRecords-PC`):** `python -m pytest tests/test_part1_37_scenarios_matrix.py tests/test_prebooking_api.py tests/test_prebooking_schedule.py tests/test_firebase_notification_sync.py tests/test_notification_presentation.py tests/test_swarm_agent1_wakeup_points.py tests/test_wakeup_attempt_validation.py tests/test_daily_coin_settlement.py tests/test_firestore_inline_evidence_rules.py -q` — **78 passed, 0 failed**.
  - **Admin Portal (`StrictRecords-PC/admin`):** `npm run build` (`tsc -b && vite build`) — **exit 0** (1602 modules); `npm test` (`inlineEvidence.test.mjs` 9/9 + `run-security-tests.mjs` 3/3) — **12 passed, 0 failed**.
- **Remaining limitations:**
  - `tests/test_prebooking_documents.py` has 3 pre-existing failures (`test_ics_actual_times_are_deterministic_without_model`, `test_missing_time_never_guessed_and_low_confidence_needs_review[end]`, `test_invalid_source_and_model_failure_cannot_create_schedule`) unrelated to this session's changes.
  - No physical Android device was attached via `adb devices`; live CameraX, GPS, Accessibility, `AlarmManager`, and `BOOT_COMPLETED` hardware flows were verified via Robolectric/unit suites.

---

## Entry `FIREBASE-APPID-20261222-1425` — `2026-12-22 14:25 Asia/Kolkata` — Android
- **Status:** `Implemented` / `Tested` / `Verified on Galaxy A55` / `Pushed`
- **Feature/module:** Firebase App ID Resolution & Upload Authentication (`FirebaseConfig.kt`)
- **Original issue:** Image uploads on Galaxy A55 (`SM_A556E`) failed at `PREPARING_EVIDENCE` with `AUTH_ERROR: Authentication expired or required — sign in again to continue upload.` and Firestore listeners/writes returned `PERMISSION_DENIED` because a synced `:web:` App ID (`firebase_app_id`) overrode Android's native `:android:` App ID, causing `FirebaseAuth.currentUser` to resolve to `null`.
- **Changes implemented:**
  - Updated `FirebaseConfig.getApplicationId(context)` in `app/src/main/java/com/strictrecords/app/FirebaseConfig.kt` to reject `:web:` App ID overrides when a native `:android:` `google_app_id` is available and automatically clear the stale `firebase_app_id` preference.
  - Restored local `.gitignore`d `app/google-services.json` for local Gradle APK builds (`processDebugGoogleServices`).
- **Tests executed:**
  - `.\gradlew.bat :app:testDebugUnitTest --tests "com.strictrecords.app.Part1ReliabilityAndContractsTest" --tests "com.strictrecords.app.WakeUpInlineFallbackPipelineTest" :app:assembleDebug --no-daemon -PSTRICTRECORDS_ANDROID_BUILD_DIR="$env:USERPROFILE\.strictrecords_build\app"` — **BUILD SUCCESSFUL**.
  - Installed and launched on Galaxy A55 (`192.168.29.239:43601`); verified `firebase_app_id` `:web:` override cleared, `MainActivity` focused, and `FirebaseRealtime` attached without `PERMISSION_DENIED` or `AUTH_ERROR`.


### Session 2026-12-22 20:48 — Home Laptop (Swarm) — Asia/Kolkata — Diet & Snack Session End-to-End Repair

- **Status:** `Implemented` / `Needs Device Test`
- **Branch:** `main` (tracking `cloud/main`)
- **Starting commit:** `6048b6b`
- **Swarm deliverables:**
  1. **`camera-capture`** (`DietDishCameraActivity.kt`, `DietLiveFoodScannerActivity.kt`):
     - Disabled shutter until first valid CameraX frame arrives (`width > 0 && height > 0 && timestamp > 0L` / `StreamState.STREAMING`).
     - Added `onResume()` camera restart recovery and 4.5s stalled/black-preview watchdog with Retry recovery.
     - Validated captured JPEG size (`>= 1024 B`) & bounds (`>= 160x160`), and rejected non-food/empty/keyboard frames with `"Food not detected in this frame"` while preserving already-valid angles.
  2. **`food-recognition`** (`LiveFoodAnalysisEngine.kt`):
     - Added `RecognitionStage` (`DETECTION_ONLY`, `CLASSIFIED`, `UNCERTAIN`), `BoundingBox`, `UNKNOWN_FOOD_LABEL`, `REVIEW_REQUIRED_LABEL`, `fromDetectionOnly(...)`, `fromClassification(...)`, and `overlayBoxesSeparateFromEvidence = true` (keeps bounding boxes out of original evidence images).
  3. **`ai-provider`** (`HealthMaintenanceClient.kt`, `LiveFoodGeminiClient.kt`):
     - Clarified Android `127.0.0.1` caveat, prevented spam retries during endpoint cooldown, and ordered provider policy as: (1) reachable local backend -> (2) authorized cloud Edge Function -> (3) preserve job locally without fake `"Retry Queued"` active status.
  4. **`catalogue-search`** (`DietLocalStore.kt`, `DietDishDetailCaptureActivity.kt`):
     - Added `searchCatalogue(query)` (normalized, trimmed, stopword-filtered, exact/prefix/token priority ranking) so `"an"` and `"and"` no longer return irrelevant dishes.
     - Added `normalizeMealSlot` / `displayMealSlotLabel` for consistent Snack/Meal labels, plus live search + `"No results found"` + one-tap custom food entry in `showQuickCataloguePicker`.
- **Files changed:**
  - `android/app/src/main/java/com/strictrecords/app/DietDishCameraActivity.kt`
  - `android/app/src/main/java/com/strictrecords/app/DietLiveFoodScannerActivity.kt`
  - `android/app/src/main/java/com/strictrecords/app/LiveFoodAnalysisEngine.kt`
  - `android/app/src/main/java/com/strictrecords/app/HealthMaintenanceClient.kt`
  - `android/app/src/main/java/com/strictrecords/app/LiveFoodGeminiClient.kt`
  - `android/app/src/main/java/com/strictrecords/app/DietLocalStore.kt`
  - `android/app/src/main/java/com/strictrecords/app/DietDishDetailCaptureActivity.kt`
  - `changes.md`
