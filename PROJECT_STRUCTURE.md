# StrictRecords — Project Structure

## Directory Inventory

| Path | Purpose | Cloud-Buildable? |
| --- | --- | --- |
| `android/` | Native Android app (Kotlin, Jetpack Compose, Accessibility service, local SQLite, Firestore sync) | Yes (unit tests & debug APK via Gradle) |
| `admin/` | Admin & Parent web portal (`src/` React + Vite + TS) and Vercel Serverless API (`api/`) | Yes (`npm ci && npm run build`) |
| `core/` | Shared Python domain logic, policy engines, scoring, and sync utilities | Yes (`pytest`) |
| `windows/` | Windows desktop companion, proctoring monitors, audio/display controllers, native browser bridge | Partial (pure logic tests only; OS/hardware hooks require Windows) |
| `firestore.rules` | Cloud Firestore v2 security rules and schema validation | Yes (Firebase CLI / emulator) |
| `functions/` | Firebase Cloud Functions | Yes |
| `tests/` | Automated Python test suites | Yes (excluding hardware-tagged tests) |
| `browser_extension/` & `taufa_extension/` | Browser extension components for focus/monitoring | Yes |
| `scripts/` & `tools/` | Developer utilities and automation helpers | Mixed |
| `docs/` | Supplementary architecture and operational documentation | N/A |
| `.agents/environment.json` | Antigravity Remote Agent environment definition | N/A |

> **Note**: Local build outputs (`build/`, `dist/`, `output/`, `temp_frames/`, `*.apk`, `*.sqlite`) are transient artifacts and should not be treated as source of truth.

## Test Separation: Cloud-Runnable vs. Hardware-Dependent

To keep CI and Antigravity Remote Agents fast and deterministic, tests are separated by environment requirements:

### Cloud-Runnable (Run in Antigravity Remote Agents / CI)
- **Admin Portal**: `npm --prefix admin run build` (TypeScript type-checking + Vite production bundle).
- **Android Unit Tests**: `gradlew :app:testDebugUnitTest` (JVM unit tests for Wake-Up 15/10/5/0 scoring, Positive-Only Points, Gym Mode Monday 00:00 reset, College Music Pass 120m logic, and Dismiss gate state machines).
- **Python Unit Tests**: `pytest` for `core/` and pure-logic modules in `windows/` that do not invoke Win32/hardware APIs.
- **Firestore Rules**: Schema and access-control validation against `firestore.rules`.

### Hardware-Dependent (Run on Physical Windows PC / Android Device)
- **Android Instrumentation & Device Tests**: Accessibility Service overlay/Dismiss gate UI behavior, background service persistence, geofencing, and real audio/playback focus checks on physical Android hardware.
- **Windows Hardware & OS Monitors**: Dual-camera proctoring, headphone/audio endpoint detection, Win32 window/process termination, native browser host IPC, and iOS/iPad camera gateway tests.
- **End-to-End Media Capture**: Screen recording and camera frame pipeline verification.
