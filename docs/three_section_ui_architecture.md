# Three-section desktop UI mapping

The Windows desktop dashboard is rendered from `DASHBOARD_HTML` in
`core/ui_dashboard.py`. Its existing page routes are retained and grouped under
three primary destinations; the navigation layer does not replace backend
actions or ledger rules.

The compact marketplace-inspired presentation is applied after the existing
page augmentations by `core/compact_marketplace_ui.py`. It places the only three
primary destinations in the horizontal header, hides the permanent desktop
sidebar while retaining its route aliases, groups Home and Focus features into
compact navigation cards, and filters existing Settings cards through a
contextual category rail. On narrow screens, the existing three-item bottom
navigation remains the primary navigation. Cards are moved as existing DOM
nodes so their IDs, handlers, and data bindings remain intact.

| Primary section | Nested destination | Existing route / content |
| --- | --- | --- |
| Home | Overview | `dashboard` |
| Home | Authoritative points balance | New read-only summary from `/api/transactions`; shows a value only when the existing ledger checkpoint verifies |
| Home | Recent activity | New compact feed composed from existing transaction, focus-history, and event records |
| Home | Tasks & routines | `cockpit` → Tasks sub-view |
| Home | Daily score | `cockpit` → Score sub-view |
| Home | Rewards & privileges | `cockpit` → Privileges sub-view |
| Home | Coins & marketplace | `marketplace` (existing marketplace API and coin ledger UI) |
| Home | Statistics & reports | `cockpit` → Reports sub-view |
| Home | Points history | `history` (`/api/transactions`) |
| Home | Diet & health | `health` |
| Home | Official events | `events` (`/api/events/list`) |
| Focus Session | Session overview | `focus` (`/api/focus/active`) |
| Focus Session | Strict Session readiness | `strict-session` |
| Focus Session | App & website controls | `controls` |
| Focus Session | Family Mode | `family` (immediate/scheduled controls, PC inactivity watchdog, microphone status, and audit history) |
| Focus Session | Session history | Focus page history table (`/api/focus/history`) |
| Focus Session | Session notes | Notepad panel within `strict-session` |
| Settings | Preferences & routines | `settings` |
| Settings | Connected devices | `devices` |
| Settings | Accessibility monitoring | Accessibility panel within `settings` |
| Settings | Admin console | `admin` (existing PIN/authorization gate retained) |

## Existing data and behavior retained

- The dashboard and daily productivity values continue to use `/api/state` and
  the existing render logic.
- Transaction search uses the existing read-only
  `/api/transactions?date=all&q=...` endpoint. Search results do not alter or
  write to the ledger; the dedicated history page keeps its local filter.
- The Home points card keeps the authoritative ledger balance separate from
  the daily productivity score and never substitutes zero for an unavailable
  or unverified balance.
- The compact Home activity feed combines existing ledger, focus-session, and
  scheduled-event records. Entries open the corresponding existing history or
  event view; the frontend does not create a new activity ledger.
- Focus history and official-event search read `/api/focus/history` and
  `/api/events/list` respectively.
- Evidence search calls `/api/evidence/list` only when the current desktop
  session is already administrator-authorized. Opening an evidence result still
  passes through the existing protected Admin route.
- Device indicators reflect the registered-device list and existing online
  presence check. The sync label reports device synchronization, not cloud sync.
- Three-section navigation preserves the legacy route names internally so
  existing API calls and interactions continue to resolve.
- Home keeps the verified points card, current score/restriction summary, live
  submission notice, and recent activity visible; secondary dashboard panels
  are grouped under a disclosure. Feature catalogue cards route to the
  existing reports, events, marketplace, health, tasks, and ledger views.
- Focus shortcuts route to the existing Strict Session setup, controls, Family
  Mode, history, and notes views. Session rules and action handlers are
  unchanged.
- Settings categories reparent existing cards without cloning their IDs.
  Appearance and notification shortcuts invoke the existing header controls;
  device and admin shortcuts keep their existing route/authorization checks.

## Known source-level gaps

- The desktop data contract does not expose the Android Accessibility Service's
  current permission state or a verified transition-event history. The UI
  marks permission, service state, monitoring health, and device association as
  unreported/unknown and does not manufacture ON/OFF events. The timeline and
  its event filters need genuine Android observations plus a persisted sync/API
  contract before they can be populated.
- Activity search is built from the existing points transactions, focus history,
  and official events. The current dashboard does not expose a unified activity
  feed API, so no new feed or inferred activity records are created.
