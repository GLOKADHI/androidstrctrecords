"""Tests for Agent 4 — 15-Second Navigation Responsiveness, Caching, Deduplication & Pagination."""

from __future__ import annotations

import json
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from core.nav_budget_client import HISTORY_PAGE_SIZE, NAV_BUDGET_MS, augment_navigation_budget


def _extract_js_body(augmented_html: str) -> str:
    match = re.search(
        r'<script id="strict-nav-budget-script">(.*?)</script>',
        augmented_html,
        flags=re.DOTALL,
    )
    assert match is not None, "Expected strict-nav-budget-script tag"
    return match.group(1)


def _run_node_harness(js_test_code: str) -> dict:
    sample_html = (
        "<!doctype html><html><head><title>Test</title></head>"
        "<body><div class='app-main'><div id='page-dashboard' class='app-page active'></div>"
        "<div id='page-devices' class='app-page'></div>"
        "<div id='page-evidence' class='app-page'><table><tbody id='aiProofTableBody'></tbody></table></div>"
        "<div id='page-history' class='app-page'><div id='gpayTxListContainer'></div></div>"
        "</div></body></html>"
    )
    augmented = augment_navigation_budget(sample_html)
    nav_js = _extract_js_body(augmented)

    script = f"""
const vm = require('node:vm');

function makeElement(tag, id) {{
  const attrs = {{}};
  const children = [];
  const classSet = new Set();
  const listeners = {{}};
  const el = {{
    tagName: String(tag || 'DIV').toUpperCase(),
    id: id || '',
    dataset: {{}},
    style: {{}},
    children,
    classList: {{
      add: (c) => classSet.add(c),
      remove: (c) => classSet.delete(c),
      contains: (c) => classSet.has(c),
    }},
    set className(v) {{
      classSet.clear();
      String(v || '').split(/\\s+/).filter(Boolean).forEach(c => classSet.add(c));
    }},
    get className() {{ return Array.from(classSet).join(' '); }},
    value: '',
    hidden: false,
    textContent: '',
    _innerHTML: '',
    set innerHTML(v) {{
      this._innerHTML = String(v);
      if (v === '') children.length = 0;
    }},
    get innerHTML() {{ return this._innerHTML; }},
    parentElement: null,
    scrollTop: 0,
    setAttribute: (k, v) => {{ attrs[k] = String(v); }},
    getAttribute: (k) => attrs[k] ?? null,
    append: (...nodes) => {{
      for (const n of nodes) {{
        n.parentElement = el;
        children.push(n);
      }}
    }},
    appendChild: (n) => {{
      n.parentElement = el;
      children.push(n);
      return n;
    }},
    prepend: (n) => {{
      n.parentElement = el;
      children.unshift(n);
    }},
    insertBefore: (n, ref) => {{
      n.parentElement = el;
      const idx = children.indexOf(ref);
      if (idx >= 0) children.splice(idx, 0, n);
      else children.unshift(n);
    }},
    remove: () => {{
      if (el.parentElement) {{
        const idx = el.parentElement.children.indexOf(el);
        if (idx >= 0) el.parentElement.children.splice(idx, 1);
      }}
    }},
    addEventListener: (ev, fn) => {{
      (listeners[ev] = listeners[ev] || []).push(fn);
    }},
    click: () => {{
      for (const fn of (listeners.click || [])) fn({{ target: el }});
    }},
    querySelector: (sel) => {{
      if (sel.startsWith(':scope > .')) {{
        const cls = sel.slice(':scope > .'.length);
        return children.find(c => c.classList.contains(cls)) || null;
      }}
      if (sel.startsWith('.sr-nav-pagination-bar')) {{
        const m = sel.match(/data-target="([^"]+)"/);
        const target = m ? m[1] : null;
        return findTree(el, c => c.classList.contains('sr-nav-pagination-bar') && (!target || c.dataset.target === target));
      }}
      return null;
    }},
    querySelectorAll: (sel) => {{
      if (sel === 'tr') return children.filter(c => c.tagName === 'TR');
      if (sel.includes('select[id]')) return findAllTree(el, c => (c.tagName === 'SELECT' || c.tagName === 'INPUT') && c.id);
      return [];
    }},
    closest: (sel) => {{
      let cur = el.parentElement;
      while (cur) {{
        if (sel.includes('#page-evidence') && cur.id === 'page-evidence') return cur;
        cur = cur.parentElement;
      }}
      return el.parentElement;
    }},
    get nextSibling() {{
      if (!el.parentElement) return null;
      const idx = el.parentElement.children.indexOf(el);
      return idx >= 0 && idx + 1 < el.parentElement.children.length ? el.parentElement.children[idx + 1] : null;
    }},
  }};
  return el;
}}

function findTree(root, pred) {{
  for (const c of root.children) {{
    if (pred(c)) return c;
    const hit = findTree(c, pred);
    if (hit) return hit;
  }}
  return null;
}}

function findAllTree(root, pred, out = []) {{
  for (const c of root.children) {{
    if (pred(c)) out.push(c);
    findAllTree(c, pred, out);
  }}
  return out;
}}

const appMain = makeElement('div', '');
appMain.className = 'app-main';
const pages = {{
  'page-dashboard': makeElement('div', 'page-dashboard'),
  'page-devices': makeElement('div', 'page-devices'),
  'page-evidence': makeElement('div', 'page-evidence'),
  'page-history': makeElement('div', 'page-history'),
}};
for (const p of Object.values(pages)) {{
  p.className = 'app-page';
  appMain.appendChild(p);
}}
const tbody = makeElement('tbody', 'aiProofTableBody');
pages['page-evidence'].appendChild(tbody);
const txContainer = makeElement('div', 'gpayTxListContainer');
pages['page-history'].appendChild(txContainer);
const dateFilter = makeElement('select', 'gpayDateFilter');
dateFilter.value = 'today';
pages['page-history'].appendChild(dateFilter);

const byId = {{
  'page-dashboard': pages['page-dashboard'],
  'page-devices': pages['page-devices'],
  'page-evidence': pages['page-evidence'],
  'page-history': pages['page-history'],
  'aiProofTableBody': tbody,
  'gpayTxListContainer': txContainer,
  'gpayDateFilter': dateFilter,
}};

let nowMs = 100000;
let timerIdSeq = 1;
const activeTimers = new Map();
const fetchCalls = [];
let pendingResolvers = [];
let navHandlerCalls = [];

const sandbox = {{
  console,
  Map,
  Set,
  Promise,
  Array,
  Object,
  Number,
  String,
  Boolean,
  Error,
  Date: {{ now: () => nowMs }},
  navigator: {{ onLine: true }},
  requestAnimationFrame: (fn) => fn(),
  setTimeout: (fn, ms) => {{
    const id = timerIdSeq++;
    activeTimers.set(id, {{ fn, fireAt: nowMs + (ms || 0) }});
    return id;
  }},
  clearTimeout: (id) => {{ activeTimers.delete(id); }},
  MutationObserver: class {{ observe() {{}} }},
  document: {{
    readyState: 'complete',
    getElementById: (id) => byId[id] || null,
    querySelector: (sel) => sel === '.app-main' ? appMain : null,
    createElement: (tag) => makeElement(tag, ''),
    addEventListener: () => {{}},
  }},
}};
sandbox.window = sandbox;
sandbox.currentTab = 'dashboard';
sandbox.navAppPage = async (pageId) => {{
  navHandlerCalls.push(pageId);
  sandbox.currentTab = pageId;
  return pageId;
}};
sandbox.fetch = (url, init = {{}}) => {{
  fetchCalls.push({{ url, method: (init.method || 'GET').toUpperCase(), signal: init.signal || null }});
  return new Promise((resolve, reject) => {{
    pendingResolvers.push({{ url, resolve, reject, aborted: false }});
  }});
}};

function advanceTime(ms) {{
  nowMs += ms;
  for (const [id, t] of Array.from(activeTimers.entries())) {{
    if (t.fireAt <= nowMs) {{
      activeTimers.delete(id);
      t.fn();
    }}
  }}
}}

vm.createContext(sandbox);
vm.runInContext({json.dumps(nav_js)}, sandbox);

(async () => {{
  {js_test_code}
}})().then((out) => {{
  process.stdout.write(JSON.stringify(out));
}}).catch((err) => {{
  console.error(err && err.stack ? err.stack : String(err));
  process.exit(1);
}});
"""
    proc = subprocess.run(
        ["node", "-e", script],
        capture_output=True,
        text=True,
        check=False,
        timeout=15,
    )
    assert proc.returncode == 0, f"Node harness failed:\nSTDOUT: {proc.stdout}\nSTDERR: {proc.stderr}"
    return json.loads(proc.stdout)


def test_augment_navigation_budget_injects_once_and_supports_real_dashboard_html():
    from core.ui_dashboard import DASHBOARD_HTML

    augmented = augment_navigation_budget(DASHBOARD_HTML)
    assert 'id="strict-nav-budget-styles"' in augmented
    assert 'id="strict-nav-budget-script"' in augmented
    assert "INITIAL_LOAD_BUDGET_MS = 15000" in augmented
    assert "HISTORY_PAGE_SIZE = 20" in augmented

    # Idempotent second call must not duplicate tags
    second = augment_navigation_budget(augmented)
    assert second.count('id="strict-nav-budget-styles"') == 1
    assert second.count('id="strict-nav-budget-script"') == 1
    assert NAV_BUDGET_MS == 15_000
    assert HISTORY_PAGE_SIZE == 20


def test_15_second_budget_surfaces_diagnostic_and_retry_without_aborting_background_work():
    out = _run_node_harness(
        """
        const p = sandbox.navAppPage('devices');
        // Slow Firebase request starts while on 'devices' and does NOT resolve within 15s
        const fbPromise = sandbox.fetch('/api/sync/firebase/status');
        let fbSettled = false;
        fbPromise.then(() => { fbSettled = true; });
        await p;

        // Before 15s: skeleton is active and freshLoaded is false
        const snapBefore = sandbox.StrictNavBudget.getSnapshot('devices');
        const skelBefore = byId['page-devices'].children.find(c => c.classList.contains('sr-nav-skeleton'));
        const skelBusyBefore = skelBefore ? skelBefore.getAttribute('aria-busy') : null;

        // Advance past 15,000 ms budget
        advanceTime(15050);

        const snapAfter = sandbox.StrictNavBudget.getSnapshot('devices');
        const banner = byId['page-devices'].children.find(c => c.classList.contains('sr-nav-budget-banner'));
        const bannerText = banner ? banner.querySelector(':scope > .sr-nav-budget-banner__copy').children[1].textContent : '';
        const retryBtn = banner ? banner.querySelector(':scope > .sr-nav-budget-banner__actions').children[0] : null;

        // Background fetch must NOT be aborted! Resolve it AFTER 15s timeout and ensure it succeeds cleanly
        const abortedCount = sandbox.StrictNavBudget.getAbortedBackgroundTaskCount();
        pendingResolvers[0].resolve({
          ok: true,
          status: 200,
          clone() { return this; },
          json: async () => ({ firebase: { signed_in: true } }),
        });
        await fbPromise;
        const snapAfterLateResolve = sandbox.StrictNavBudget.getSnapshot('devices');

        // Clicking Retry re-triggers navigation cleanly
        const navCallsBeforeRetry = navHandlerCalls.length;
        if (retryBtn) retryBtn.click();
        await Promise.resolve();

        return {
          snapBeforePhase: snapBefore.phase,
          skelBusyBefore,
          snapAfterPhase: snapAfter.phase,
          snapAfterFresh: snapAfter.freshLoaded,
          snapAfterExceeded: snapAfter.isBudgetExceeded,
          bannerText,
          hasRetryBtn: Boolean(retryBtn && retryBtn.textContent === 'Retry'),
          abortedCount,
          fbSettledAfter15s: fbSettled,
          latePhase: snapAfterLateResolve.phase,
          lateFresh: snapAfterLateResolve.freshLoaded,
          retriedNavCalls: navHandlerCalls.length - navCallsBeforeRetry,
          hadAbortSignal: Boolean(fetchCalls[0].signal),
        };
        """
    )

    assert out["snapBeforePhase"] == "RENDERING_SKELETON"
    assert out["skelBusyBefore"] == "true"
    assert out["snapAfterPhase"] == "TIMED_OUT_WAITING_FOR_FIREBASE"
    assert out["snapAfterFresh"] is False
    assert out["snapAfterExceeded"] is True
    assert "TIMED_OUT_WAITING_FOR_FIREBASE" in out["bannerText"]
    assert out["hasRetryBtn"] is True
    assert out["abortedCount"] == 0
    assert out["hadAbortSignal"] is False
    assert out["fbSettledAfter15s"] is True
    assert out["latePhase"] == "FRESH_LOADED"
    assert out["lateFresh"] is True
    assert out["retriedNavCalls"] == 1


def test_in_flight_get_deduplication_coalesces_concurrent_calls_without_blocking_posts():
    out = _run_node_harness(
        """
        const p1 = sandbox.fetch('/api/state?dev_mode=0');
        const p2 = sandbox.fetch('/api/state?dev_mode=0');
        const p3 = sandbox.fetch('/api/state?dev_mode=0');
        const p4 = sandbox.fetch('/api/state?dev_mode=0');
        const p5 = sandbox.fetch('/api/state?dev_mode=0');

        // POST uploads/mutations must NEVER be deduplicated
        const post1 = sandbox.fetch('/api/evidence/upload', { method: 'POST' });
        const post2 = sandbox.fetch('/api/evidence/upload', { method: 'POST' });

        const getCount = fetchCalls.filter(c => c.method === 'GET').length;
        const postCount = fetchCalls.filter(c => c.method === 'POST').length;

        for (const r of pendingResolvers) {
          r.resolve({
            ok: true,
            status: 200,
            clone() { return { ok: true, status: 200, json: async () => ({ score: 88 }) }; },
            json: async () => ({ score: 88 }),
          });
        }
        const results = await Promise.all([p1, p2, p3, p4, p5, post1, post2]);
        const scores = await Promise.all(results.slice(0, 5).map(r => r.json()));

        return { getCount, postCount, scores: scores.map(s => s.score) };
        """
    )

    assert out["getCount"] == 1
    assert out["postCount"] == 2
    assert out["scores"] == [88, 88, 88, 88, 88]


def test_pagination_slices_20_items_and_state_preservation_and_disposal():
    out = _run_node_harness(
        """
        // Populate 45 proof rows in aiProofTableBody
        for (let i = 1; i <= 45; i++) {
          const tr = sandbox.document.createElement('tr');
          tr.textContent = 'Proof ' + i;
          byId['aiProofTableBody'].appendChild(tr);
        }
        sandbox.StrictNavBudget.paginateTableRows('aiProofTableBody', 20);
        const rows = byId['aiProofTableBody'].querySelectorAll('tr');
        const hiddenAfterPage1 = rows.filter(r => r.hidden).length;
        const bar = byId['page-evidence'].querySelector('.sr-nav-pagination-bar[data-target="aiProofTableBody"]');
        const loadMoreBtn = bar.children[1];
        loadMoreBtn.click();
        const hiddenAfterPage2 = rows.filter(r => r.hidden).length;

        // Scroll, filter state preservation & disposable cleanup across tab switches
        await sandbox.navAppPage('history');
        let disposedCount = 0;
        sandbox.StrictNavBudget.registerDisposable('history', () => { disposedCount++; });
        appMain.scrollTop = 640;
        byId['gpayDateFilter'].value = 'all';

        // Switch away to dashboard -> saves history state & disposes history callback
        await sandbox.navAppPage('dashboard');
        const disposedOnLeave = disposedCount;
        appMain.scrollTop = 0;
        byId['gpayDateFilter'].value = 'today';

        // Switch back to history -> restores scrollTop=640 and gpayDateFilter='all'
        await sandbox.navAppPage('history');

        return {
          totalRows: rows.length,
          hiddenAfterPage1,
          hiddenAfterPage2,
          disposedOnLeave,
          restoredScrollTop: appMain.scrollTop,
          restoredFilter: byId['gpayDateFilter'].value,
        };
        """
    )

    assert out["totalRows"] == 45
    assert out["hiddenAfterPage1"] == 25
    assert out["hiddenAfterPage2"] == 5
    assert out["disposedOnLeave"] == 1
    assert out["restoredScrollTop"] == 640
    assert out["restoredFilter"] == "all"


def test_typescript_navigation_budget_service_contract_present():
    ts_path = ROOT / "strictfocus" / "imported-session-ui" / "src" / "services" / "navigationBudget.ts"
    text = ts_path.read_text(encoding="utf-8")
    for symbol in [
        "INITIAL_LOAD_BUDGET_MS = 15_000",
        "DEFAULT_HISTORY_PAGE_SIZE = 20",
        "class NavigationBudgetCoordinator",
        "TIMED_OUT_WAITING_FOR_FIREBASE",
        "STILL_LOADING_IN_BACKGROUND",
        "deduplicatedFetch",
        "paginateItems",
        "onNavigateAway",
        "getAbortedBackgroundTaskCount",
    ]:
        assert symbol in text, f"Missing expected TypeScript contract symbol: {symbol}"


def test_android_navigation_budget_files_have_required_contracts():
    kt_dir = ROOT / "android" / "app" / "src" / "main" / "java" / "com" / "strictrecords" / "app"
    expected_files = [
        "NavigationLoadBudgetController.kt",
        "ScreenStateCacheManager.kt",
        "PaginatedHistoryLoader.kt",
        "ImageDecodeOptimizer.kt",
        "MainActivityNavBudgetHooks.kt",
        "NavigationTransitions.kt",
        "EvidenceHistoryDialog.kt",
        "DiagnosticsOverviewUi.kt",
        "StrictCalendarDataRepository.kt",
        "AiServiceHealthManager.kt",
        "ServiceHealthMatrixManager.kt",
    ]
    for fname in expected_files:
        assert (kt_dir / fname).is_file(), f"Missing Android file: {fname}"

    budget_kt = (kt_dir / "NavigationLoadBudgetController.kt").read_text(encoding="utf-8")
    assert "INITIAL_LOAD_BUDGET_MS = 15_000L" in budget_kt
    assert "TIMED_OUT_WAITING_FOR_FIREBASE" in budget_kt
    assert "STILL_LOADING_IN_BACKGROUND" in budget_kt
    assert "class InFlightRequestDeduplicator" in budget_kt

    test_kt = ROOT / "android" / "app" / "src" / "test" / "java" / "com" / "strictrecords" / "app" / "SwarmNavigationBudgetTest.kt"
    assert test_kt.is_file()
    test_text = test_kt.read_text(encoding="utf-8")
    assert "test15SecondBudgetTransitionsToDiagnosticAndRetryWithoutAbortingBackgroundWork" in test_text
