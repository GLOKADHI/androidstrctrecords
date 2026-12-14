"""
StrictRecords — Family Mode Dashboard UI Component for Windows Desktop EXE
Injects:
1. Navigation button in dashboard sidebar.
2. Complete Family Mode page with:
   - Live Countdown & Inactivity Watchdog Active Banner.
   - Quick Start Immediate Activation (15m, 30m, 45m, 1h, 1h 30m, 2h).
   - Configurable Future Scheduling Form.
   - Hourly Slots Classification Preview.
   - PC Inactivity Watchdog Status & Interruption Log.
   - Microphone Privacy Status.
   - Session History Table.
"""

FAMILY_MODE_NAV_HTML = """
      <button class="nav-item" id="nav-item-family" title="Family Mode" onclick="navAppPage('family')">
        <span class="nav-item-icon">
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
            <path d="M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2"/>
            <circle cx="9" cy="7" r="4"/>
            <path d="M23 21v-2a4 4 0 0 0-3-3.87"/>
            <path d="M16 3.13a4 4 0 0 1 0 7.75"/>
          </svg>
        </span>
        <span>Family Mode</span>
        <span class="nav-badge" id="familyNavBadge" style="background:rgba(74,222,128,0.15); color:#4ade80;">IDLE</span>
      </button>
"""

FAMILY_MODE_ROUTE_HTML = """
          <button type="button" class="secondary-route-item" data-route-id="family" onclick="navAppPage('family')"><span>Family Mode</span><span class="route-lock">Scheduled</span></button>
"""

FAMILY_MODE_PAGE_HTML = """
      <!-- FAMILY MODE PAGE (Protected Family Time & PC Inactivity Verification) -->
      <section class="app-page" id="page-family">
        <div style="display:flex; justify-content:space-between; align-items:flex-start; margin-bottom:20px; flex-wrap:wrap; gap:12px;">
          <div>
            <div style="display:flex; align-items:center; gap:8px; margin-bottom:4px;">
              <h2 style="font-size:1.45rem; font-weight:800; color:var(--text);">Family Mode — Protected Family Time</h2>
              <span class="badge" id="familyHeaderBadge" style="background:rgba(74,222,128,0.15); color:#4ade80; border:1px solid #4ade80; font-size:0.70rem;">INACTIVE</span>
            </div>
            <div style="font-size:0.84rem; color:var(--text-secondary);">
              Reserve uninterrupted time with family. Normal proof submissions and monitoring are paused while Windows EXE quietly verifies genuine PC inactivity.
            </div>
          </div>
          <div style="display:flex; gap:8px;">
            <button class="btn btn-outline btn-sm" onclick="loadFamilyModeState(true)">🔄 Refresh Status</button>
          </div>
        </div>

        <!-- ACTIVE FAMILY MODE BANNER & COUNTDOWN -->
        <div id="familyActiveBanner" style="display:none; background:linear-gradient(135deg, rgba(74,222,128,0.12), rgba(14,165,233,0.12)); border:1px solid #4ade80; border-radius:16px; padding:24px; margin-bottom:24px; box-shadow:0 0 28px rgba(74,222,128,0.2);">
          <div style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:20px;">
            <div>
              <div style="display:flex; align-items:center; gap:8px; margin-bottom:8px;">
                <span class="badge" style="background:#4ade80; color:#064e3b; font-weight:800; font-size:0.75rem; padding:4px 10px;">FAMILY TIME IN PROGRESS</span>
                <span id="familyActiveDesc" style="font-size:0.95rem; font-weight:700; color:var(--text);">Family Time</span>
              </div>
              <div style="display:flex; align-items:baseline; gap:12px; margin-bottom:8px;">
                <span id="familyActiveCountdown" style="font-size:2.8rem; font-weight:900; color:#4ade80; letter-spacing:1px; line-height:1;">--:--</span>
                <span id="familyActiveDurationSubtitle" style="font-size:1rem; color:var(--text-secondary);">of -- min</span>
              </div>
              <div style="font-size:0.85rem; color:#94a3b8; display:flex; gap:16px; flex-wrap:wrap;">
                <span>🔒 PC Watchdog: <b id="familyActivePcStatus" style="color:#6ee7b7;">Monitoring Inactivity</b></span>
                <span>🎙️ Microphone Privacy: <b id="familyActiveMicStatus" style="color:#6ee7b7;">ON</b></span>
                <span>🕒 Resumes: <b id="familyActiveEndTime" style="color:#cbd5e1;">--:--</b></span>
              </div>
            </div>
            <div>
              <button class="btn btn-danger btn-md" onclick="endFamilyMode()" style="background:#ef4444; border:none; padding:10px 22px; font-weight:700; border-radius:10px;">
                ✕ End Family Mode
              </button>
            </div>
          </div>
        </div>

        <!-- INTERRUPTED BANNER (If PC activity detected) -->
        <div id="familyInterruptedBanner" style="display:none; background:rgba(239,68,68,0.12); border:1px solid #ef4444; border-radius:16px; padding:20px; margin-bottom:24px;">
          <div style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:12px;">
            <div>
              <div style="display:flex; align-items:center; gap:8px; margin-bottom:4px;">
                <span class="badge" style="background:#ef4444; color:#fff; font-weight:800; font-size:0.75rem;">FAMILY MODE INTERRUPTED</span>
                <span style="font-weight:700; color:#fca5a5;">PC Activity Detected</span>
              </div>
              <div id="familyInterruptedDetails" style="font-size:0.88rem; color:#f87171; margin-top:4px;">
                Activity detected in application. Normal monitoring and proof scheduling have resumed.
              </div>
            </div>
            <div>
              <button class="btn btn-outline btn-sm" onclick="dismissFamilyInterruptedBanner()" style="border-color:#ef4444; color:#fca5a5;">Dismiss</button>
            </div>
          </div>
        </div>

        <div style="display:grid; grid-template-columns:repeat(auto-fit, minmax(340px, 1fr)); gap:20px; margin-bottom:24px;">
          <!-- QUICK START: IMMEDIATE ACTIVATION -->
          <div class="card" style="padding:22px; border-radius:14px; background:var(--card-bg, #111827); border:1px solid var(--border);">
            <h3 style="font-size:1.1rem; font-weight:700; color:var(--text); margin-bottom:6px;">⚡ Quick Start Immediate Family Time</h3>
            <p style="font-size:0.82rem; color:var(--text-muted); margin-bottom:16px;">
              Activate Family Mode immediately with one click.
            </p>
            <div style="display:grid; grid-template-columns:repeat(3, 1fr); gap:10px; margin-bottom:16px;">
              <button class="btn btn-outline btn-sm" onclick="activateImmediateFamilyMode(15)">15 mins</button>
              <button class="btn btn-outline btn-sm" onclick="activateImmediateFamilyMode(30)">30 mins</button>
              <button class="btn btn-outline btn-sm" onclick="activateImmediateFamilyMode(45)">45 mins</button>
              <button class="btn btn-outline btn-sm" onclick="activateImmediateFamilyMode(60)">1 hour</button>
              <button class="btn btn-primary btn-sm" onclick="activateImmediateFamilyMode(90)" style="background:#10b981; border:none; font-weight:700;">1 hr 30m</button>
              <button class="btn btn-outline btn-sm" onclick="activateImmediateFamilyMode(120)">2 hours</button>
            </div>
            <div style="font-size:0.78rem; color:var(--text-muted); line-height:1.4;">
              💡 <i>Includes a 5-second activation grace period to allow locking your PC and putting your phone down.</i>
            </div>
          </div>

          <!-- SCHEDULE FUTURE FAMILY TIME -->
          <div class="card" style="padding:22px; border-radius:14px; background:var(--card-bg, #111827); border:1px solid var(--border);">
            <h3 style="font-size:1.1rem; font-weight:700; color:var(--text); margin-bottom:6px;">📅 Schedule Family Mode</h3>
            <p style="font-size:0.82rem; color:var(--text-muted); margin-bottom:14px;">
              Plan uninterrupted family time for today or upcoming dates.
            </p>
            <form id="familyScheduleForm" onsubmit="submitFamilyModeSchedule(event)">
              <div style="display:grid; grid-template-columns:1fr 1fr; gap:10px; margin-bottom:10px;">
                <div>
                  <label style="font-size:0.75rem; font-weight:700; color:var(--text-secondary); display:block; margin-bottom:4px;">DATE</label>
                  <input type="date" id="familySchedDate" class="input input-sm" style="width:100%;" required />
                </div>
                <div>
                  <label style="font-size:0.75rem; font-weight:700; color:var(--text-secondary); display:block; margin-bottom:4px;">TIMEZONE</label>
                  <input type="text" class="input input-sm" value="Asia/Kolkata (IST)" disabled style="width:100%; opacity:0.7;" />
                </div>
              </div>
              <div style="display:grid; grid-template-columns:1fr 1fr; gap:10px; margin-bottom:10px;">
                <div>
                  <label style="font-size:0.75rem; font-weight:700; color:var(--text-secondary); display:block; margin-bottom:4px;">START TIME</label>
                  <input type="time" id="familySchedStart" class="input input-sm" style="width:100%;" onchange="updateAffectedSlotsPreview()" required />
                </div>
                <div>
                  <label style="font-size:0.75rem; font-weight:700; color:var(--text-secondary); display:block; margin-bottom:4px;">END TIME</label>
                  <input type="time" id="familySchedEnd" class="input input-sm" style="width:100%;" onchange="updateAffectedSlotsPreview()" required />
                </div>
              </div>
              <div style="margin-bottom:10px;">
                <label style="font-size:0.75rem; font-weight:700; color:var(--text-secondary); display:block; margin-bottom:4px;">DESCRIPTION (OPTIONAL)</label>
                <input type="text" id="familySchedDesc" class="input input-sm" placeholder="e.g. Family Lunch & Walk" style="width:100%;" />
              </div>
              <div style="display:grid; grid-template-columns:1fr 1fr; gap:10px; margin-bottom:14px;">
                <div>
                  <label style="font-size:0.75rem; font-weight:700; color:var(--text-secondary); display:block; margin-bottom:4px;">PC MONITORING</label>
                  <select id="familySchedPcDevice" class="input input-sm" style="width:100%;">
                    <option value="windows_lok_pc">Lok PC (Connected)</option>
                  </select>
                </div>
                <div>
                  <label style="font-size:0.75rem; font-weight:700; color:var(--text-secondary); display:block; margin-bottom:4px;">MICROPHONE PRIVACY</label>
                  <select id="familySchedMic" class="input input-sm" style="width:100%;">
                    <option value="REQUIRED">Required (Quick Settings OFF)</option>
                    <option value="OPTIONAL">Optional</option>
                  </select>
                </div>
              </div>

              <!-- SLOTS CLASSIFICATION PREVIEW -->
              <div id="familyAffectedSlotsBox" style="display:none; background:rgba(255,255,255,0.03); border:1px solid rgba(255,255,255,0.08); border-radius:8px; padding:10px; margin-bottom:14px; font-size:0.80rem;">
                <div style="font-weight:700; color:#60a5fa; margin-bottom:4px;">AFFECTED HOURLY SLOTS:</div>
                <div id="familyAffectedSlotsList" style="color:var(--text-secondary);"></div>
              </div>

              <button type="submit" class="btn btn-primary btn-md" style="width:100%; font-weight:700; background:#3b82f6; border:none;">
                ✓ Confirm &amp; Schedule Family Time
              </button>
            </form>
          </div>
        </div>

        <!-- PC INACTIVITY WATCHDOG & CONNECTION HEALTH -->
        <div class="card" style="padding:20px; border-radius:14px; background:var(--card-bg, #111827); border:1px solid var(--border); margin-bottom:24px;">
          <h3 style="font-size:1.05rem; font-weight:700; color:var(--text); margin-bottom:12px;">🖥️ Windows Inactivity Watchdog Status</h3>
          <div style="display:grid; grid-template-columns:repeat(auto-fit, minmax(200px, 1fr)); gap:16px; font-size:0.85rem;">
            <div>
              <span style="color:var(--text-muted); display:block; margin-bottom:2px;">Connected PC:</span>
              <span style="font-weight:700; color:var(--text);" id="pcWatchdogDevice">Lok PC (windows_lok_pc)</span>
            </div>
            <div>
              <span style="color:var(--text-muted); display:block; margin-bottom:2px;">Connection Health:</span>
              <span style="font-weight:700; color:#4ade80;" id="pcWatchdogHealth">ONLINE (5s Heartbeat)</span>
            </div>
            <div>
              <span style="color:var(--text-muted); display:block; margin-bottom:2px;">Last Detected Idle Time:</span>
              <span style="font-weight:700; color:#cbd5e1;" id="pcWatchdogIdle">--</span>
            </div>
            <div>
              <span style="color:var(--text-muted); display:block; margin-bottom:2px;">Active Foreground App:</span>
              <span style="font-weight:700; color:#cbd5e1;" id="pcWatchdogApp">--</span>
            </div>
          </div>
        </div>

        <!-- HISTORY LOG -->
        <div class="card" style="padding:22px; border-radius:14px; background:var(--card-bg, #111827); border:1px solid var(--border);">
          <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:16px;">
            <h3 style="font-size:1.05rem; font-weight:700; color:var(--text);">📜 Family Mode History &amp; Audit Log</h3>
            <button class="btn btn-outline btn-sm" onclick="loadFamilyModeHistory()">Refresh History</button>
          </div>
          <div style="overflow-x:auto;">
            <table class="table" style="width:100%; font-size:0.82rem; text-align:left;">
              <thead>
                <tr style="border-bottom:1px solid var(--border); color:var(--text-muted);">
                  <th style="padding:10px 12px;">DATE</th>
                  <th style="padding:10px 12px;">INTERVAL</th>
                  <th style="padding:10px 12px;">DURATION</th>
                  <th style="padding:10px 12px;">DESCRIPTION</th>
                  <th style="padding:10px 12px;">STATUS</th>
                  <th style="padding:10px 12px;">PC INTERRUPTIONS</th>
                  <th style="padding:10px 12px;">MICROPHONE</th>
                </tr>
              </thead>
              <tbody id="familyHistoryTableBody">
                <tr><td colspan="7" style="padding:20px; text-align:center; color:var(--text-muted);">Loading history...</td></tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>
"""

FAMILY_MODE_JS = """
<script>
// --- STRICTRECORDS FAMILY MODE CLIENT ENGINE ---
let familyModePollTimer = null;
let currentFamilyActiveSession = null;

async function loadFamilyModeState(showToastFeedback = false) {
  try {
    const res = await fetch('/api/family_mode/state?account_id=user_lok');
    if (!res.ok) return;
    const data = await res.json();
    if (!data.success) return;

    renderFamilyModeState(data);
    if (showToastFeedback) {
      if (typeof showToast === 'function') showToast('Family Mode status refreshed.', 'info');
    }
  } catch (err) {
    console.debug('Family Mode state poll error:', err);
  }
}

function renderFamilyModeState(data) {
  const active = data.active_session;
  currentFamilyActiveSession = active;
  const navBadge = document.getElementById('familyNavBadge');
  const headerBadge = document.getElementById('familyHeaderBadge');
  const activeBanner = document.getElementById('familyActiveBanner');
  const interruptedBanner = document.getElementById('familyInterruptedBanner');

  // Watchdog info
  const pcState = data.pc_state;
  if (pcState) {
    const idleEl = document.getElementById('pcWatchdogIdle');
    const appEl = document.getElementById('pcWatchdogApp');
    if (idleEl) idleEl.textContent = `${pcState.pc_idle_seconds.toFixed(1)}s`;
    if (appEl) appEl.textContent = pcState.pc_active_process ? `${pcState.pc_active_process} ("${pcState.pc_window_title}")` : 'Idle / Desktop';
  }

  if (active && active.status === 'ACTIVE') {
    if (navBadge) { navBadge.textContent = 'ACTIVE'; navBadge.style.color = '#4ade80'; }
    if (headerBadge) { headerBadge.textContent = 'ACTIVE'; headerBadge.style.color = '#4ade80'; headerBadge.style.borderColor = '#4ade80'; }
    if (activeBanner) activeBanner.style.display = 'block';

    const descEl = document.getElementById('familyActiveDesc');
    const subtitleEl = document.getElementById('familyActiveDurationSubtitle');
    const endEl = document.getElementById('familyActiveEndTime');
    const micEl = document.getElementById('familyActiveMicStatus');

    if (descEl) descEl.textContent = active.description || 'Family Time';
    if (subtitleEl) subtitleEl.textContent = `of ${active.duration_minutes} min`;
    if (endEl) {
      const d = new Date(active.end_time);
      endEl.textContent = d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
    }
    if (micEl) micEl.textContent = active.microphone_status === 'MICROPHONE_PRIVACY_ENABLED' ? 'ON' : 'OFF';

    // Calculate countdown
    const nowMs = Date.now();
    const remainingMs = Math.max(0, active.end_ms - nowMs);
    const mins = Math.floor(remainingMs / 60000);
    const secs = Math.floor((remainingMs % 60000) / 1000);
    const countdownEl = document.getElementById('familyActiveCountdown');
    if (countdownEl) {
      countdownEl.textContent = `${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}`;
    }
  } else {
    if (navBadge) { navBadge.textContent = 'IDLE'; navBadge.style.color = '#94a3b8'; }
    if (headerBadge) { headerBadge.textContent = 'INACTIVE'; headerBadge.style.color = '#94a3b8'; headerBadge.style.borderColor = '#64748b'; }
    if (activeBanner) activeBanner.style.display = 'none';
  }
}

async function activateImmediateFamilyMode(durationMinutes) {
  try {
    const res = await fetch('/api/family_mode/activate_immediate', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        account_id: 'user_lok',
        duration_minutes: durationMinutes,
        description: `Immediate ${durationMinutes}m Family Time`,
        pc_device_id: 'windows_lok_pc',
      })
    });
    const data = await res.json();
    if (data.success) {
      if (typeof showToast === 'function') showToast(`Family Mode activated for ${durationMinutes} minutes.`, 'success');
      loadFamilyModeState();
      loadFamilyModeHistory();
    } else {
      if (typeof showToast === 'function') showToast(data.error || 'Failed to activate Family Mode', 'err');
    }
  } catch (err) {
    if (typeof showToast === 'function') showToast('Network error activating Family Mode', 'err');
  }
}

async function submitFamilyModeSchedule(event) {
  event.preventDefault();
  const dateVal = document.getElementById('familySchedDate').value;
  const startVal = document.getElementById('familySchedStart').value;
  const endVal = document.getElementById('familySchedEnd').value;
  const descVal = document.getElementById('familySchedDesc').value;
  const pcVal = document.getElementById('familySchedPcDevice').value;
  const micVal = document.getElementById('familySchedMic').value;

  if (!dateVal || !startVal || !endVal) {
    if (typeof showToast === 'function') showToast('Please select date, start time, and end time.', 'err');
    return;
  }

  const startIso = `${dateVal}T${startVal}:00+05:30`;
  const endIso = `${dateVal}T${endVal}:00+05:30`;

  try {
    const res = await fetch('/api/family_mode/create', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        account_id: 'user_lok',
        start_time: startIso,
        end_time: endIso,
        description: descVal || 'Family Time',
        pc_device_id: pcVal,
        microphone_requirement: micVal,
      })
    });
    const data = await res.json();
    if (data.success) {
      if (typeof showToast === 'function') showToast('Family Mode successfully scheduled!', 'success');
      loadFamilyModeState();
      loadFamilyModeHistory();
    } else {
      if (typeof showToast === 'function') showToast(data.error || 'Failed to schedule', 'err');
    }
  } catch (err) {
    if (typeof showToast === 'function') showToast('Network error scheduling Family Mode', 'err');
  }
}

async function endFamilyMode() {
  if (!confirm('Are you sure you want to end active Family Mode? Regular proof scheduling will resume.')) return;
  try {
    const res = await fetch('/api/family_mode/cancel', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        account_id: 'user_lok',
        reason: 'User clicked End Family Mode from dashboard'
      })
    });
    const data = await res.json();
    if (data.success) {
      if (typeof showToast === 'function') showToast('Family Mode ended. Normal monitoring resumed.', 'info');
      loadFamilyModeState();
      loadFamilyModeHistory();
    }
  } catch (err) {
    if (typeof showToast === 'function') showToast('Error ending Family Mode', 'err');
  }
}

function updateAffectedSlotsPreview() {
  const startVal = document.getElementById('familySchedStart').value;
  const endVal = document.getElementById('familySchedEnd').value;
  const box = document.getElementById('familyAffectedSlotsBox');
  const list = document.getElementById('familyAffectedSlotsList');
  if (!startVal || !endVal) {
    if (box) box.style.display = 'none';
    return;
  }
  const sHour = parseInt(startVal.split(':')[0], 10);
  const eHour = parseInt(endVal.split(':')[0], 10);
  const slots = [];
  for (let h = sHour; h <= eHour; h++) {
    slots.push(`${h.toString().padStart(2, '0')}:00-${(h+1).toString().padStart(2, '0')}:00 (FAMILY_TIME)`);
  }
  if (box && list) {
    box.style.display = 'block';
    list.innerHTML = slots.map(s => `• <b>${s}</b>`).join('<br>');
  }
}

async function loadFamilyModeHistory() {
  try {
    const res = await fetch('/api/family_mode/history?account_id=user_lok&limit=20');
    if (!res.ok) return;
    const data = await res.json();
    if (!data.success) return;

    const tbody = document.getElementById('familyHistoryTableBody');
    if (!tbody) return;

    if (!data.sessions || data.sessions.length === 0) {
      tbody.innerHTML = '<tr><td colspan="7" style="padding:20px; text-align:center; color:var(--text-muted);">No Family Mode sessions recorded yet.</td></tr>';
      return;
    }

    tbody.innerHTML = data.sessions.map(s => {
      let statusColor = '#94a3b8';
      if (s.status === 'ACTIVE') statusColor = '#4ade80';
      else if (s.status === 'COMPLETED') statusColor = '#10b981';
      else if (s.status === 'INTERRUPTED_PC_ACTIVITY') statusColor = '#ef4444';
      else if (s.status === 'CANCELLED') statusColor = '#f59e0b';

      let interruptText = 'None';
      if (s.status === 'INTERRUPTED_PC_ACTIVITY') {
        try {
          const intObj = JSON.parse(s.interruption_json || '{}');
          interruptText = `⚠️ Detected in ${intObj.process_name || 'PC'}`;
        } catch (e) {
          interruptText = '⚠️ Interrupted';
        }
      }

      const start = s.start_time.substring(11, 16);
      const end = s.end_time.substring(11, 16);

      return `
        <tr style="border-bottom:1px solid rgba(255,255,255,0.05);">
          <td style="padding:10px 12px; font-weight:600;">${s.date}</td>
          <td style="padding:10px 12px; font-family:monospace;">${start} – ${end}</td>
          <td style="padding:10px 12px;">${s.duration_minutes} min</td>
          <td style="padding:10px 12px; color:var(--text-secondary);">${s.description || 'Family Time'}</td>
          <td style="padding:10px 12px;"><span style="color:${statusColor}; font-weight:700;">${s.status}</span></td>
          <td style="padding:10px 12px; color:${s.status === 'INTERRUPTED_PC_ACTIVITY' ? '#ef4444' : 'var(--text-muted)'};">${interruptText}</td>
          <td style="padding:10px 12px;">${s.microphone_status === 'MICROPHONE_PRIVACY_ENABLED' ? '✅ ON' : '⚠️ OFF'}</td>
        </tr>
      `;
    }).join('');
  } catch (err) {
    console.debug('Error loading family history:', err);
  }
}

// Start polling
document.addEventListener('DOMContentLoaded', () => {
  loadFamilyModeState();
  loadFamilyModeHistory();
  const today = new Date().toISOString().split('T')[0];
  const dateInput = document.getElementById('familySchedDate');
  if (dateInput) dateInput.value = today;
  if (!familyModePollTimer) {
    familyModePollTimer = setInterval(loadFamilyModeState, 2000);
  }
});
</script>
"""


def augment(html: str) -> str:
    if 'id="page-family"' in html:
        return html

    # 1. Add Family Mode inside the existing Focus Session section.
    focus_group = '<section class="secondary-route-group" data-section="focus"'
    if 'data-route-id="family"' not in html:
        group_start = html.find(focus_group)
        group_end = html.find('</section>', group_start) if group_start >= 0 else -1
        if group_end >= 0:
            html = html[:group_end] + FAMILY_MODE_ROUTE_HTML + '\n        ' + html[group_end:]
        else:
            target_nav = '</button>\n\n      <button class="nav-item" id="nav-item-strict-session"'
            if target_nav in html:
                html = html.replace(target_nav, '</button>\n' + FAMILY_MODE_NAV_HTML + '\n      <button class="nav-item" id="nav-item-strict-session"', 1)
            elif 'id="nav-item-events"' in html:
                idx = html.find('</button>', html.find('id="nav-item-events"'))
                if idx != -1:
                    html = html[:idx+9] + '\n' + FAMILY_MODE_NAV_HTML + html[idx+9:]

    # 2. Insert page-family section
    target_page = '</section>\n\n      <!-- AUTHORIZED EVENT EXIT MODAL'
    if target_page in html:
        html = html.replace(target_page, '</section>\n\n' + FAMILY_MODE_PAGE_HTML + '\n\n      <!-- AUTHORIZED EVENT EXIT MODAL', 1)
    elif '</section>' in html:
        html = html.replace('</body>', FAMILY_MODE_PAGE_HTML + '\n</body>', 1)

    # 3. Insert JS script before </body>
    if 'familyModePollTimer' not in html:
        html = html.replace('</body>', FAMILY_MODE_JS + '\n</body>', 1)

    return html

