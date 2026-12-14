"""Client-side 15-second navigation responsiveness & performance layer for StrictRecords Web/EXE UI.

Exports `augment_navigation_budget(html: str) -> str` for `core/ui_dashboard.py` integration by
`@agent9-qa-integrator`.

Implements:
- Instant semantic loading skeletons (`aria-busy="true"`, `inert`, `role="status"`, reduced-motion & forced-colors aware)
- Stale-while-revalidate cached destination data rendering
- In-flight GET request deduplication + cooldown coalescing (never suppressing mutations or uploads)
- Non-destructive 15,000 ms destination responsiveness timer surfacing honest state
  (`STILL_LOADING_IN_BACKGROUND` / `TIMED_OUT_WAITING_FOR_<SOURCE>`), slow-dependency
  diagnostics (Firebase, Local AI, Backend API, Network), and a Retry button WITHOUT aborting
  safely running background tasks
- Outgoing destination timer/listener cleanup + scroll & filter state preservation on return
- Automatic 20-item client-side pagination with `Load More` for large evidence/audit lists
"""

from __future__ import annotations

NAV_BUDGET_MS = 15000
HISTORY_PAGE_SIZE = 20

CSS = r"""
<style id="strict-nav-budget-styles">
  .sr-nav-loading-status {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
  }
  .sr-nav-skeleton {
    --skeleton-tone: color-mix(in oklab, var(--surface, #171D19) 86%, var(--text, #F1F4F1));
    --skeleton-highlight: color-mix(in oklab, var(--surface, #171D19) 74%, var(--text, #F1F4F1));
    display: grid;
    gap: 10px;
    padding: 14px;
    margin: 0 0 12px;
    border: 1px solid var(--border, #303B32);
    border-radius: 12px;
    background: var(--surface, #171D19);
  }
  .sr-nav-skeleton[hidden] { display: none !important; }
  .sr-nav-skeleton-head {
    display: flex;
    align-items: center;
    gap: 10px;
  }
  progress.sr-nav-spinner:indeterminate {
    --spinner-color: var(--primary, #39B978);
    --track-color: var(--surface-alt, #1C241F);
    --_used-spinner-duration: 1.5s;
    width: 20px;
    height: 20px;
    flex: none;
    border-radius: 50%;
    appearance: none;
    background: conic-gradient(from 90deg, var(--spinner-color) 158deg, transparent 0) var(--track-color);
    mask-image: radial-gradient(farthest-side, transparent calc(100% - 2.5px), black calc(100% - 2.5px));
    animation: sr-nav-spin var(--_used-spinner-duration) linear infinite;
  }
  progress.sr-nav-spinner:indeterminate::-webkit-progress-bar,
  progress.sr-nav-spinner:indeterminate::-webkit-progress-value,
  progress.sr-nav-spinner:indeterminate::-moz-progress-bar {
    display: none;
    background: none;
  }
  @keyframes sr-nav-spin { to { rotate: 1turn; } }
  @media (prefers-reduced-motion: reduce) {
    progress.sr-nav-spinner:indeterminate { --_used-spinner-duration: 6s; }
  }
  .sr-nav-skeleton[aria-busy="true"] .sr-skel-bar,
  .sr-nav-skeleton[aria-busy="true"] .sr-skel-chip {
    display: block;
    min-block-size: 16px;
    border-radius: 8px;
    color: transparent;
    user-select: none;
    background-color: var(--skeleton-tone);
  }
  .sr-nav-skeleton[aria-busy="true"] .sr-skel-bar.is-title { min-block-size: 20px; width: 46%; }
  .sr-nav-skeleton[aria-busy="true"] .sr-skel-bar.is-wide { min-block-size: 42px; width: 100%; }
  .sr-nav-skeleton[aria-busy="true"] .sr-skel-bar.is-med { min-block-size: 38px; width: 82%; }
  .sr-nav-skeleton[aria-busy="true"] .sr-skel-bar.is-short { min-block-size: 14px; width: 62%; }
  @media (prefers-reduced-motion: no-preference) {
    .sr-nav-skeleton[aria-busy="true"] .sr-skel-bar,
    .sr-nav-skeleton[aria-busy="true"] .sr-skel-chip {
      background-image: linear-gradient(110deg, transparent 20%, var(--skeleton-highlight) 48%, transparent 76%);
      background-size: 220% 100%;
      background-attachment: fixed;
      animation: sr-nav-shimmer 1.8s linear infinite;
    }
  }
  @keyframes sr-nav-shimmer {
    from { background-position: 180% 0; }
    to { background-position: -80% 0; }
  }
  @media (forced-colors: active) {
    .sr-nav-skeleton[aria-busy="true"] {
      --skeleton-tone: GrayText;
      --skeleton-highlight: GrayText;
    }
    .sr-nav-skeleton[aria-busy="true"] :is(.sr-skel-bar, .sr-skel-chip) {
      forced-color-adjust: none;
    }
    progress.sr-nav-spinner:indeterminate {
      forced-color-adjust: none;
      --spinner-color: CanvasText;
      --track-color: Canvas;
    }
  }
  .sr-nav-budget-banner {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 10px 14px;
    margin: 0 0 12px;
    padding: 12px 14px;
    border: 1px solid color-mix(in oklab, var(--warning, #E7B456) 55%, var(--border, #303B32));
    border-radius: 10px;
    background: color-mix(in oklab, var(--warning, #E7B456) 10%, var(--surface, #171D19));
    color: var(--text, #F1F4F1);
  }
  .sr-nav-budget-banner[data-phase="LOAD_ERROR"] {
    border-color: color-mix(in oklab, var(--danger, #DB6666) 60%, var(--border, #303B32));
    background: color-mix(in oklab, var(--danger, #DB6666) 10%, var(--surface, #171D19));
  }
  .sr-nav-budget-banner__copy {
    flex: 1 1 280px;
    min-width: 0;
  }
  .sr-nav-budget-banner__title {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 0.84rem;
    font-weight: 700;
  }
  .sr-nav-budget-banner__badge {
    display: inline-flex;
    align-items: center;
    padding: 2px 8px;
    border-radius: 999px;
    font-size: 0.68rem;
    font-weight: 700;
    font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
    border: 1px solid currentColor;
    color: var(--warning, #E7B456);
  }
  .sr-nav-budget-banner[data-phase="LOAD_ERROR"] .sr-nav-budget-banner__badge {
    color: var(--danger, #DB6666);
  }
  .sr-nav-budget-banner__detail {
    margin-top: 4px;
    font-size: 0.76rem;
    color: var(--text-secondary, #A7B0A8);
    line-height: 1.4;
  }
  .sr-nav-budget-banner__actions {
    display: flex;
    align-items: center;
    gap: 8px;
    flex: 0 0 auto;
  }
  .sr-nav-pagination-bar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    margin-top: 10px;
    padding: 10px 12px;
    border: 1px solid var(--border, #303B32);
    border-radius: 8px;
    background: var(--surface, #171D19);
    font-size: 0.78rem;
    color: var(--text-secondary, #A7B0A8);
  }
</style>
"""

JS = r"""
<script id="strict-nav-budget-script">
(function () {
  if (window.StrictNavBudget && window.StrictNavBudget.__installed) return;

  const INITIAL_LOAD_BUDGET_MS = 15000;
  const DEDUP_COOLDOWN_MS = 2500;
  const CACHE_SOFT_TTL_MS = 30000;
  const HISTORY_PAGE_SIZE = 20;

  const inFlightGets = new Map();
  const recentGetCache = new Map();
  const destinationCache = new Map();
  const destinationUiStates = new Map();
  const destinationDisposables = new Map();
  const activeBackgroundTasks = new Map();
  const destinationSessions = new Map();
  let navGenerationSeq = 0;
  let abortedBackgroundTaskCount = 0;
  let lastAnnouncedStatus = '';

  function normalizeDest(dest) {
    return String(dest || 'dashboard').trim().toLowerCase() || 'dashboard';
  }

  function classifyDependencySource(url) {
    const u = String(url || '').toLowerCase();
    if (!navigator.onLine) return 'NETWORK';
    if (u.includes('firebase') || u.includes('/api/sync/firebase') || u.includes('notification-delivery')) {
      return 'FIREBASE';
    }
    if (u.includes('/api/ai') || u.includes('gemma') || u.includes('taufa') || u.includes('ollama') || u.includes('model_audit')) {
      return 'LOCAL_AI';
    }
    return 'BACKEND_API';
  }

  function isSafeBackgroundEndpoint(url, method) {
    const m = String(method || 'GET').toUpperCase();
    const u = String(url || '').toLowerCase();
    if (m !== 'GET') return true;
    return u.includes('/upload') || u.includes('/ai_health/check') || u.includes('/reconcile');
  }

  function ensureStatusRegion(pageEl) {
    if (!pageEl) return null;
    let statusEl = pageEl.querySelector(':scope > .sr-nav-loading-status');
    if (!statusEl) {
      statusEl = document.createElement('p');
      statusEl.className = 'sr-nav-loading-status';
      statusEl.setAttribute('role', 'status');
      pageEl.prepend(statusEl);
    }
    return statusEl;
  }

  function announceStatus(pageEl, message) {
    const statusEl = ensureStatusRegion(pageEl);
    if (!statusEl) return;
    if (!message) {
      statusEl.textContent = '';
      return;
    }
    let nextMsg = message;
    if (nextMsg === lastAnnouncedStatus) nextMsg += '\u00A0';
    lastAnnouncedStatus = nextMsg;
    setTimeout(() => { statusEl.textContent = nextMsg; }, 40);
  }

  function showPageSkeleton(pageId, hasCached) {
    const pageEl = document.getElementById('page-' + pageId);
    if (!pageEl) return null;
    ensureStatusRegion(pageEl);
    let skel = pageEl.querySelector(':scope > .sr-nav-skeleton');
    if (hasCached) {
      if (skel) {
        skel.setAttribute('aria-busy', 'false');
        skel.setAttribute('aria-hidden', 'true');
        skel.setAttribute('inert', '');
        skel.hidden = true;
      }
      return skel;
    }
    if (!skel) {
      skel = document.createElement('section');
      skel.className = 'sr-nav-skeleton';
      skel.innerHTML =
        '<div class="sr-nav-skeleton-head">' +
          '<progress aria-label="Loading" class="sr-nav-spinner"></progress>' +
          '<span class="sr-skel-bar is-title">Loading destination</span>' +
        '</div>' +
        '<div class="sr-skel-bar is-wide"></div>' +
        '<div class="sr-skel-bar is-med"></div>' +
        '<div class="sr-skel-bar is-short"></div>';
      const statusEl = ensureStatusRegion(pageEl);
      if (statusEl && statusEl.nextSibling) pageEl.insertBefore(skel, statusEl.nextSibling);
      else pageEl.prepend(skel);
    }
    skel.hidden = false;
    skel.setAttribute('aria-busy', 'true');
    skel.setAttribute('aria-hidden', 'true');
    skel.setAttribute('inert', '');
    announceStatus(pageEl, `Loading ${pageId}`);
    return skel;
  }

  function hidePageSkeleton(pageId) {
    const pageEl = document.getElementById('page-' + pageId);
    if (!pageEl) return;
    const skel = pageEl.querySelector(':scope > .sr-nav-skeleton');
    if (skel) {
      skel.setAttribute('aria-busy', 'false');
      skel.setAttribute('aria-hidden', 'true');
      skel.setAttribute('inert', '');
      skel.hidden = true;
    }
    announceStatus(pageEl, '');
  }

  function renderBudgetBanner(pageId, snapshot) {
    const pageEl = document.getElementById('page-' + pageId);
    if (!pageEl) return;
    let banner = pageEl.querySelector(':scope > .sr-nav-budget-banner');
    if (!snapshot || (!snapshot.isBudgetExceeded && snapshot.phase !== 'LOAD_ERROR')) {
      if (banner) banner.remove();
      return;
    }
    if (!banner) {
      banner = document.createElement('div');
      banner.className = 'sr-nav-budget-banner';
      banner.setAttribute('role', 'status');
      const skel = pageEl.querySelector(':scope > .sr-nav-skeleton');
      if (skel && skel.nextSibling) pageEl.insertBefore(banner, skel.nextSibling);
      else pageEl.prepend(banner);
    }
    banner.dataset.phase = snapshot.phase;
    banner.innerHTML = '';

    const copy = document.createElement('div');
    copy.className = 'sr-nav-budget-banner__copy';

    const title = document.createElement('div');
    title.className = 'sr-nav-budget-banner__title';
    const titleTxt = document.createElement('span');
    titleTxt.textContent = snapshot.phase === 'STILL_LOADING_IN_BACKGROUND'
      ? 'Background tasks still running'
      : (snapshot.phase === 'LOAD_ERROR' ? 'Destination refresh failed' : 'Slow dependency exceeded 15s budget');
    const badge = document.createElement('span');
    badge.className = 'sr-nav-budget-banner__badge';
    badge.textContent = snapshot.phase;
    title.append(titleTxt, badge);

    const detail = document.createElement('div');
    detail.className = 'sr-nav-budget-banner__detail';
    detail.textContent = snapshot.diagnosticMessage;

    copy.append(title, detail);

    const actions = document.createElement('div');
    actions.className = 'sr-nav-budget-banner__actions';
    const retryBtn = document.createElement('button');
    retryBtn.type = 'button';
    retryBtn.className = 'btn btn-outline btn-sm';
    retryBtn.textContent = 'Retry';
    retryBtn.addEventListener('click', () => {
      StrictNavBudget.retryDestination(pageId);
    });
    actions.appendChild(retryBtn);
    banner.append(copy, actions);
  }

  function computeSnapshot(session, nowMs) {
    const elapsedMs = Math.max(0, nowMs - session.startedAtMs);
    const unresolved = Array.from(session.dependencies.values()).filter(d => !d.resolved);
    const pendingSources = Array.from(new Set(unresolved.map(d => d.source)));
    const primarySlow = pendingSources.includes('NETWORK') ? 'NETWORK'
      : pendingSources.includes('FIREBASE') ? 'FIREBASE'
      : pendingSources.includes('LOCAL_AI') ? 'LOCAL_AI'
      : pendingSources.includes('BACKEND_API') ? 'BACKEND_API'
      : (pendingSources[0] || null);
    const isBudgetExceeded = !session.freshLoaded && (session.budgetExpired || elapsedMs >= INITIAL_LOAD_BUDGET_MS);

    let phase = session.hasCached ? 'RENDERING_CACHED_REFRESHING' : 'RENDERING_SKELETON';
    if (session.freshLoaded) {
      phase = 'FRESH_LOADED';
    } else if (isBudgetExceeded) {
      if (unresolved.length > 0 && unresolved.every(d => d.isBackgroundSafe)) {
        phase = 'STILL_LOADING_IN_BACKGROUND';
      } else if (primarySlow === 'NETWORK') {
        phase = 'TIMED_OUT_WAITING_FOR_NETWORK';
      } else if (primarySlow === 'FIREBASE') {
        phase = 'TIMED_OUT_WAITING_FOR_FIREBASE';
      } else if (primarySlow === 'LOCAL_AI') {
        phase = 'TIMED_OUT_WAITING_FOR_LOCAL_AI';
      } else if (primarySlow === 'BACKEND_API') {
        phase = 'TIMED_OUT_WAITING_FOR_BACKEND_API';
      } else {
        phase = 'STILL_LOADING_IN_BACKGROUND';
      }
    } else if (session.lastError) {
      phase = 'LOAD_ERROR';
    }

    const sec = Math.max(1, Math.round(elapsedMs / 1000));
    const depText = unresolved.length
      ? unresolved.map(d => `${d.source}: ${d.url}`).join(', ')
      : (primarySlow || 'background refresh');

    const diagnosticMessage = session.freshLoaded
      ? `Fresh data loaded in ${elapsedMs}ms.`
      : isBudgetExceeded
        ? `${phase} (${sec}s) — Slow dependency: ${depText}. Active background uploads, AI checks, and sync continue safely.`
        : (session.lastError ? `Refresh error: ${session.lastError}` : 'Refreshing data asynchronously…');

    return {
      destination: session.destination,
      generation: session.generation,
      phase,
      hasCached: session.hasCached,
      freshLoaded: session.freshLoaded,
      isBudgetExceeded,
      elapsedMs,
      pendingSources,
      primarySlow,
      diagnosticMessage,
      backgroundTasksRunning: activeBackgroundTasks.size,
      backgroundTasksAborted: abortedBackgroundTaskCount
    };
  }

  function saveDestinationUiState(dest) {
    const d = normalizeDest(dest);
    const pageEl = document.getElementById('page-' + d);
    const mainScroll = document.querySelector('.app-main');
    const filters = {};
    if (pageEl) {
      pageEl.querySelectorAll('select[id], input[type="search"][id], input[type="date"][id]').forEach(el => {
        filters[el.id] = el.value;
      });
    }
    destinationUiStates.set(d, {
      scrollTop: mainScroll ? mainScroll.scrollTop : 0,
      filters,
      updatedAtMs: Date.now()
    });
  }

  function restoreDestinationUiState(dest) {
    const d = normalizeDest(dest);
    const saved = destinationUiStates.get(d);
    if (!saved) return false;
    const pageEl = document.getElementById('page-' + d);
    if (pageEl && saved.filters) {
      for (const [id, val] of Object.entries(saved.filters)) {
        const el = document.getElementById(id);
        if (el && el.value !== val) el.value = val;
      }
    }
    const mainScroll = document.querySelector('.app-main');
    if (mainScroll && typeof saved.scrollTop === 'number') {
      requestAnimationFrame(() => { mainScroll.scrollTop = saved.scrollTop; });
    }
    return true;
  }

  function disposeDestinationCallbacks(dest) {
    const d = normalizeDest(dest);
    const session = destinationSessions.get(d);
    if (session && session.budgetTimerId) {
      clearTimeout(session.budgetTimerId);
      session.budgetTimerId = null;
    }
    const disposables = destinationDisposables.get(d);
    if (disposables) {
      for (const fn of disposables) {
        try { fn(); } catch (_) {}
      }
      destinationDisposables.delete(d);
    }
  }

  function beginNavigationBudget(dest, options = {}) {
    const d = normalizeDest(dest);
    const prev = destinationSessions.get(window.currentTab ? normalizeDest(window.currentTab) : '');
    if (prev && prev.destination !== d) {
      saveDestinationUiState(prev.destination);
      disposeDestinationCallbacks(prev.destination);
    }

    const existing = destinationSessions.get(d);
    if (existing && existing.budgetTimerId) {
      clearTimeout(existing.budgetTimerId);
    }

    const cached = destinationCache.get(d);
    const hasCached = Boolean(options.hasCached || cached);
    const gen = ++navGenerationSeq;
    const session = {
      destination: d,
      generation: gen,
      startedAtMs: Date.now(),
      hasCached,
      freshLoaded: false,
      budgetExpired: false,
      lastError: null,
      retryFn: options.onRetry || null,
      dependencies: new Map(),
      budgetTimerId: null
    };
    destinationSessions.set(d, session);
    showPageSkeleton(d, hasCached);
    renderBudgetBanner(d, null);

    session.budgetTimerId = setTimeout(() => {
      const cur = destinationSessions.get(d);
      if (!cur || cur.generation !== gen || cur.freshLoaded) return;
      cur.budgetExpired = true;
      hidePageSkeleton(d);
      renderBudgetBanner(d, computeSnapshot(cur, Date.now()));
    }, INITIAL_LOAD_BUDGET_MS);

    return computeSnapshot(session, Date.now());
  }

  function markDestinationFresh(dest, payload) {
    const d = normalizeDest(dest);
    if (payload !== undefined) {
      destinationCache.set(d, { payload, cachedAtMs: Date.now() });
    }
    const session = destinationSessions.get(d);
    if (!session) return null;
    session.freshLoaded = true;
    session.budgetExpired = false;
    session.lastError = null;
    if (session.budgetTimerId) {
      clearTimeout(session.budgetTimerId);
      session.budgetTimerId = null;
    }
    hidePageSkeleton(d);
    renderBudgetBanner(d, null);
    return computeSnapshot(session, Date.now());
  }

  function paginateTableRows(tbodyId, pageSize = HISTORY_PAGE_SIZE) {
    const tbody = document.getElementById(tbodyId);
    if (!tbody) return;
    const rows = Array.from(tbody.querySelectorAll('tr')).filter(r => r.id !== 'emptyProofsRow');
    if (rows.length <= pageSize) {
      const oldBar = tbody.parentElement?.parentElement?.querySelector('.sr-nav-pagination-bar[data-target="' + tbodyId + '"]');
      if (oldBar) oldBar.remove();
      return;
    }
    let visibleCount = Number(tbody.dataset.srVisibleCount || pageSize);
    if (!Number.isFinite(visibleCount) || visibleCount < pageSize) visibleCount = pageSize;
    rows.forEach((tr, idx) => { tr.hidden = idx >= visibleCount; });

    const host = tbody.closest('.table-wrap, .card, #page-evidence') || tbody.parentElement;
    if (!host) return;
    let bar = host.querySelector('.sr-nav-pagination-bar[data-target="' + tbodyId + '"]');
    if (!bar) {
      bar = document.createElement('div');
      bar.className = 'sr-nav-pagination-bar';
      bar.dataset.target = tbodyId;
      host.appendChild(bar);
    }
    const shown = Math.min(visibleCount, rows.length);
    bar.innerHTML = '';
    const info = document.createElement('span');
    info.textContent = `Showing ${shown} of ${rows.length} evidence items`;
    bar.appendChild(info);
    if (shown < rows.length) {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'btn btn-outline btn-sm';
      btn.textContent = `Load More (${Math.min(pageSize, rows.length - shown)})`;
      btn.addEventListener('click', () => {
        tbody.dataset.srVisibleCount = String(shown + pageSize);
        paginateTableRows(tbodyId, pageSize);
      });
      bar.appendChild(btn);
    }
  }

  function paginateListChildren(containerId, pageSize = HISTORY_PAGE_SIZE) {
    const container = document.getElementById(containerId);
    if (!container) return;
    const items = Array.from(container.children).filter(el => !el.classList.contains('sr-nav-pagination-bar'));
    if (items.length <= pageSize) return;
    let visibleCount = Number(container.dataset.srVisibleCount || pageSize);
    if (!Number.isFinite(visibleCount) || visibleCount < pageSize) visibleCount = pageSize;
    items.forEach((el, idx) => { el.hidden = idx >= visibleCount; });

    let bar = container.querySelector('.sr-nav-pagination-bar[data-target="' + containerId + '"]');
    if (!bar) {
      bar = document.createElement('div');
      bar.className = 'sr-nav-pagination-bar';
      bar.dataset.target = containerId;
      container.appendChild(bar);
    }
    const shown = Math.min(visibleCount, items.length);
    bar.innerHTML = '';
    const info = document.createElement('span');
    info.textContent = `Showing ${shown} of ${items.length} entries`;
    bar.appendChild(info);
    if (shown < items.length) {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'btn btn-outline btn-sm';
      btn.textContent = `Load More (${Math.min(pageSize, items.length - shown)})`;
      btn.addEventListener('click', () => {
        container.dataset.srVisibleCount = String(shown + pageSize);
        paginateListChildren(containerId, pageSize);
      });
      bar.appendChild(btn);
    }
  }

  function installFetchDeduplication() {
    if (typeof window.fetch !== 'function' || window.fetch.__srDedupWrapped) return;
    const rawFetch = window.fetch.bind(window);
    const wrappedFetch = function (input, init) {
      const url = typeof input === 'string' ? input : (input && input.url) || '';
      const method = ((init && init.method) || (typeof input !== 'string' && input && input.method) || 'GET').toUpperCase();
      const dest = normalizeDest(window.currentTab || 'dashboard');
      const session = destinationSessions.get(dest);
      const depSource = classifyDependencySource(url);
      const depKey = `${method}:${url}`;
      const bgSafe = isSafeBackgroundEndpoint(url, method);

      if (session && !session.freshLoaded && url.startsWith('/api/')) {
        session.dependencies.set(depKey, {
          key: depKey,
          url,
          source: depSource,
          isBackgroundSafe: bgSafe,
          resolved: false,
          startedAtMs: Date.now()
        });
      }

      if (bgSafe) {
        activeBackgroundTasks.set(depKey, { url, startedAtMs: Date.now() });
      }

      // Only deduplicate safe idempotent GET requests to /api/*
      if (method === 'GET' && url.startsWith('/api/')) {
        const cached = recentGetCache.get(url);
        if (cached && (Date.now() - cached.ts) < DEDUP_COOLDOWN_MS && !(init && init.forceRefresh)) {
          if (session) {
            const dep = session.dependencies.get(depKey);
            if (dep) dep.resolved = true;
            const allResolved = Array.from(session.dependencies.values()).every(d => d.resolved);
            if (allResolved && session.dependencies.size > 0) markDestinationFresh(dest);
          }
          return Promise.resolve(cached.response.clone());
        }

        if (inFlightGets.has(url)) {
          return inFlightGets.get(url).then(res => res.clone());
        }

        // Never pass a 15s AbortController signal here so background tasks never get aborted!
        const p = rawFetch(input, init).then(res => {
          if (res && res.ok) {
            recentGetCache.set(url, { ts: Date.now(), response: res.clone() });
          }
          if (session) {
            const dep = session.dependencies.get(depKey);
            if (dep) dep.resolved = true;
            const allResolved = Array.from(session.dependencies.values()).every(d => d.resolved);
            if (allResolved && session.dependencies.size > 0) markDestinationFresh(dest);
          }
          activeBackgroundTasks.delete(depKey);
          return res;
        }).catch(err => {
          activeBackgroundTasks.delete(depKey);
          if (session && !session.freshLoaded) {
            session.lastError = err && err.message ? err.message : 'Network error';
          }
          throw err;
        }).finally(() => {
          inFlightGets.delete(url);
        });

        inFlightGets.set(url, p);
        return p.then(res => res.clone());
      }

      return rawFetch(input, init).finally(() => {
        activeBackgroundTasks.delete(depKey);
      });
    };
    wrappedFetch.__srDedupWrapped = true;
    window.fetch = wrappedFetch;
  }

  function installNavigationHook() {
    if (typeof window.navAppPage === 'function' && !window.navAppPage.__srBudgetWrapped) {
      const originalNav = window.navAppPage;
      const wrappedNav = async function (pageId) {
        const prevTab = window.currentTab || 'dashboard';
        if (prevTab && prevTab !== pageId) {
          saveDestinationUiState(prevTab);
          disposeDestinationCallbacks(prevTab);
        }
        beginNavigationBudget(pageId, {
          onRetry: () => wrappedNav(pageId)
        });
        const res = await originalNav.apply(this, arguments);
        restoreDestinationUiState(pageId);
        // Settle quickly for pages that have no pending /api/* calls
        setTimeout(() => {
          const s = destinationSessions.get(normalizeDest(pageId));
          if (s && !s.freshLoaded && s.dependencies.size === 0) {
            markDestinationFresh(pageId);
          }
        }, 120);
        return res;
      };
      wrappedNav.__srBudgetWrapped = true;
      window.navAppPage = wrappedNav;
    }
  }

  function installPaginationObservers() {
    const targets = [
      ['aiProofTableBody', paginateTableRows],
      ['gpayTxListContainer', paginateListChildren]
    ];
    for (const [id, fn] of targets) {
      const el = document.getElementById(id);
      if (!el || el.__srPaginateObserved) continue;
      el.__srPaginateObserved = true;
      const obs = new MutationObserver(() => fn(id, HISTORY_PAGE_SIZE));
      obs.observe(el, { childList: true });
      fn(id, HISTORY_PAGE_SIZE);
    }
  }

  window.StrictNavBudget = {
    __installed: true,
    INITIAL_LOAD_BUDGET_MS,
    HISTORY_PAGE_SIZE,
    beginNavigationBudget,
    markDestinationFresh,
    retryDestination: function (dest) {
      const d = normalizeDest(dest);
      recentGetCache.clear();
      const s = destinationSessions.get(d);
      if (s && typeof s.retryFn === 'function') {
        return s.retryFn();
      }
      if (typeof window.navAppPage === 'function') {
        return window.navAppPage(d);
      }
      return null;
    },
    registerDisposable: function (dest, disposeFn) {
      const d = normalizeDest(dest);
      if (!destinationDisposables.has(d)) destinationDisposables.set(d, new Set());
      destinationDisposables.get(d).add(disposeFn);
    },
    disposeDestinationCallbacks,
    saveDestinationUiState,
    restoreDestinationUiState,
    paginateTableRows,
    paginateListChildren,
    getSnapshot: function (dest) {
      const s = destinationSessions.get(normalizeDest(dest));
      return s ? computeSnapshot(s, Date.now()) : null;
    },
    getAbortedBackgroundTaskCount: function () {
      return abortedBackgroundTaskCount;
    }
  };

  installFetchDeduplication();
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', () => {
      installNavigationHook();
      installPaginationObservers();
    }, { once: true });
  } else {
    installNavigationHook();
    installPaginationObservers();
  }
})();
</script>
"""


def augment_navigation_budget(html: str) -> str:
    """Inject the 15-second navigation budget, cache, dedup, and pagination client layer once."""
    if not isinstance(html, str) or not html:
        return html
    if 'id="strict-nav-budget-styles"' not in html:
        if "</head>" in html:
            html = html.replace("</head>", CSS + "\n</head>", 1)
        else:
            html = CSS + "\n" + html
    if 'id="strict-nav-budget-script"' not in html:
        if "</body>" in html:
            html = html.replace("</body>", JS + "\n</body>", 1)
        else:
            html = html + "\n" + JS
    return html
