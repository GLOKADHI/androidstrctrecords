# Windows Control Centre UI Map

## Existing desktop architecture

- The Windows desktop shell is Python with PyWebView hosting the local HTML interface in WebView2/WinForms (`desktop_app.py`).
- `core/server.py` provides the embedded `ThreadingHTTPServer`, UI routes, and existing API contracts. Dashboard markup and page navigation live in `core/ui_dashboard.py`; the compact shell enhancement lives in `core/compact_marketplace_ui.py`.
- Existing background owners include the Windows activity agent, submission scheduler, exam protection runtime, and Family Mode monitor. Their startup remains in `desktop_app.py` and must remain independent of page navigation.
- Browser extension status is read through the existing browser extension monitor/API. Android heartbeats use the existing device and strict-session endpoints. iOS heartbeat and WebRTC media paths are separate in the existing server and camera monitor.

## Current route to primary-section map

| Primary section | Current routes and their existing owner |
| --- | --- |
| **Home** | Overview (`dashboard`), Tasks & routines (`tasks`), Daily score (`score`), Rewards & privileges (`privileges`), Points history (`history`), Statistics & reports (`reports`), Diet & health (`health`), Official events (`events`). |
| **Focus Session** | Session overview (`focus`), Strict Session readiness (`strict-session`), Family Mode (`family`), App & website controls (`controls`), Session history (`focus-history`), Session notes (`notepad`). |
| **Settings** | Preferences & routines (`settings`), Connected devices (`devices`), Accessibility monitoring (`accessibility`), Admin console (`admin`, existing protection retained). |

These routes are already declared by the three secondary navigation groups in `core/ui_dashboard.py`. The redesign keeps these route IDs and existing click handlers; it changes their presentation and grouping only.

## Desktop shell and Home dashboard composition

- The top header is the only primary navigation surface and exposes exactly Home, Focus Session, and Settings.
- The desktop left rail reuses the original secondary-route buttons for the active primary section. It retains their route IDs and click handlers; the compact horizontal route strip is reserved for narrow layouts.
- The static workspace status line is hidden. Actual connection statuses remain sourced from the existing device and synchronization UI.
- The Home protection overview reads the existing restriction badge, focus-session badge, browser monitor status, and Android status text. It displays `Checking`/`Unknown` until the source reports a current value; it does not create its own connection or enforcement state.
- Each protection overview card opens the existing controls, focus, or device route. The displayed observation time is local UI observation time, not a claimed backend event timestamp.

- **Protection overview:** existing StrictBot shield and restriction state, retaining unknown/error states from live status sources.
- **KPI strip:** existing authoritative points summary, daily score, restriction state, and live Windows/Android/sync status pills.
- **Next steps:** existing wake-up, hourly check-in, bath, and gym action cards with their existing handlers and current status values. Taufa validation remains in supporting system details because it is a service status, not a user task.
- **Recent activity:** existing `homeRecentActivity` list populated by the dashboard activity loader, including its existing unavailable/empty state.
- **Supporting details:** health, device, location, schedule, and other dashboard content stays available under the existing detail disclosure or its destination route.

## Safety boundaries for the UI redesign

- No service, agent, monitor, database, or enforcement lifecycle is restarted by changing pages.
- Display values continue to come from existing bridge/API/telemetry sources; the UI does not synthesize a green/connected state.
- Extension, device-heartbeat, session, accessibility, and iOS media status remain distinct signals.
- Admin authorization and existing focus-session readiness/start gates remain unchanged.
