/**
 * StrictRecords – Video Restriction Dialog & PiP Controller
 * =========================================================
 * One compact, centered, viewport-fixed restriction dialog shared by YouTube,
 * social-media players, internal file media and generic web players.
 *
 * Architecture (why it can no longer stretch or clip):
 *  - A single host element (<strictrecords-restriction-root>) is mounted on
 *    <html> (or the fullscreen element while a player is fullscreen), never
 *    inside a player container. Player containers are transformed /
 *    overflow:hidden / sized by the page, which is what used to clip the card.
 *  - The host owns a Shadow DOM, so YouTube/site CSS and the extension's other
 *    stylesheets cannot restyle the dialog and the dialog cannot leak styles.
 *  - Two independent layers live inside the shadow root:
 *      .sr-backdrop  position:fixed; inset:0  (viewport-sized, translucent)
 *      .sr-card      content-sized (height:auto), centered by the backdrop grid
 *    The card never inherits the backdrop's dimensions and only its body scrolls
 *    when the viewport is genuinely too short.
 *  - No body/document styles are touched (no scroll lock, no padding), so
 *    opening/closing causes no layout shift and there is nothing to restore.
 *
 * Invariants:
 *  - Exactly one dialog per page context; repeated calls update it in place.
 *  - Nothing in the dialog (backdrop click, Escape, close button) unlocks
 *    playback. Only removeRestriction() / isAuthorized does, driven by callers.
 *  - PiP badge / "×" button appear only while the browser reports real PiP.
 */

(() => {
  'use strict';

  // Do not re-initialize if already loaded in this context
  if (globalThis.__StrictRecordsOverlayModuleLoaded) return;
  globalThis.__StrictRecordsOverlayModuleLoaded = true;

  const ROOT_TAG = 'strictrecords-restriction-root';
  // Legacy identifiers: still purged so stale elements from older builds never linger.
  const LEGACY_OVERLAY_ID = 'strictrecords-yt-blur-overlay';
  const LEGACY_OVERLAY_CLASS = 'strictrecords-global-video-overlay';
  const LEGACY_STYLE_ID = 'strictrecords-overlay-styles';

  const DEFAULT_DESCRIPTION = 'Complete your pending activities to unlock access.';
  const PIP_DESCRIPTION = 'Picture-in-Picture playback cannot continue while restricted by StrictRecords.';
  const INTERNAL_DESCRIPTION = 'Local and internal video files longer than 5 minutes are restricted. Only short reference or study clips (5 minutes or less) are permitted.';
  const FOOTER_TEXT = 'Access requires an authorized reward or schedule window. Verified by StrictRecords.';

  const CSS = `
    :host { all: initial; }
    *, *::before, *::after { box-sizing: border-box; }

    .sr-backdrop {
      position: fixed;
      inset: 0;
      display: grid;
      grid-template: minmax(0, 1fr) / minmax(0, 1fr);
      place-items: center;
      padding:
        max(16px, env(safe-area-inset-top))
        max(16px, env(safe-area-inset-right))
        max(16px, env(safe-area-inset-bottom))
        max(16px, env(safe-area-inset-left));
      background: rgba(5, 9, 20, 0.5);
      -webkit-backdrop-filter: blur(2px) saturate(0.85);
      backdrop-filter: blur(2px) saturate(0.85);
      overflow: hidden;
      overscroll-behavior: contain;
      font-family: "Segoe UI", system-ui, -apple-system, BlinkMacSystemFont, Roboto, "Helvetica Neue", Arial, sans-serif;
      color: #f1f5f9;
      line-height: 1.45;
      -webkit-font-smoothing: antialiased;
      text-align: left;
      user-select: none;
      -webkit-user-select: none;
    }

    .sr-card {
      display: flex;
      flex-direction: column;
      gap: 18px;
      width: min(540px, 100%);
      height: auto;
      max-height: 82vh;
      max-height: 82dvh;
      padding: 28px;
      background: linear-gradient(180deg, #121b33 0%, #0d1428 100%);
      border: 1px solid rgba(129, 140, 248, 0.38);
      border-radius: 22px;
      box-shadow:
        0 28px 80px rgba(2, 6, 23, 0.7),
        0 0 0 1px rgba(56, 189, 248, 0.07),
        inset 0 1px 0 rgba(255, 255, 255, 0.05);
      overflow: hidden;
      animation: sr-in 180ms cubic-bezier(0.16, 1, 0.3, 1) both;
    }
    @keyframes sr-in {
      from { opacity: 0; transform: translateY(8px) scale(0.985); }
      to   { opacity: 1; transform: none; }
    }

    /* ── Header ─────────────────────────────────────────────── */
    .sr-header {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 12px;
      padding-bottom: 8px;
      border-bottom: none;
      flex: 0 0 auto;
    }
    .sr-brand { display: flex; align-items: center; gap: 12px; min-width: 0; }
    .sr-logo { flex: 0 0 auto; width: 32px; height: 32px; }
    .sr-brand-text { display: flex; flex-direction: column; min-width: 0; }
    .sr-brand-title { font-size: 15px; font-weight: 700; letter-spacing: -0.01em; color: #f8fafc; }
    .sr-brand-sub { font-size: 10.5px; font-weight: 600; letter-spacing: 0.1em; color: #a78bfa; }

    .sr-controls { display: flex; align-items: center; gap: 8px; flex: 0 0 auto; }
    .sr-status, .sr-pip-badge {
      display: inline-flex; align-items: center; gap: 6px;
      height: 24px; padding: 0 10px; border-radius: 999px;
      font-size: 10.5px; font-weight: 700; letter-spacing: 0.06em; text-transform: uppercase;
      white-space: nowrap;
    }
    .sr-status { color: #fda4af; background: rgba(244, 63, 94, 0.13); border: 1px solid rgba(244, 63, 94, 0.4); }
    .sr-status::before { content: ""; width: 6px; height: 6px; border-radius: 50%; background: #fb7185; }
    .sr-pip-badge { color: #7dd3fc; background: rgba(56, 189, 248, 0.13); border: 1px solid rgba(56, 189, 248, 0.4); }
    .sr-pip-badge svg { width: 12px; height: 12px; }
    .sr-pip-badge[hidden], .sr-close-pip[hidden], .sr-btn[hidden], .sr-score[hidden] { display: none; }

    .sr-close-pip {
      display: inline-grid; place-items: center;
      width: 28px; height: 28px; padding: 0; border-radius: 50%;
      color: #fecaca; background: rgba(239, 68, 68, 0.16); border: 1px solid rgba(239, 68, 68, 0.5);
      cursor: pointer; font: inherit;
      transition: background 120ms ease, transform 120ms ease, color 120ms ease;
    }
    .sr-close-pip:hover { background: rgba(239, 68, 68, 0.34); color: #fff; }
    .sr-close-pip:active { transform: scale(0.94); }
    .sr-close-pip svg { width: 12px; height: 12px; }

    /* ── Body ───────────────────────────────────────────────── */
    .sr-body {
      display: flex; flex-direction: column; align-items: center; gap: 14px;
      min-height: 0; flex: 0 1 auto;
      overflow-y: auto; overscroll-behavior: contain;
      text-align: center;
      scrollbar-width: thin; scrollbar-color: #334155 transparent;
    }
    .sr-title { margin: 0; font-size: 24px; font-weight: 750; letter-spacing: -0.02em; line-height: 1.2; color: #fff; }
    .sr-desc {
      margin: 0; max-width: 44ch; font-size: 14.5px; line-height: 1.55; color: #b4c0d4;
      white-space: pre-line; overflow-wrap: anywhere;
    }

    .sr-score {
      width: 100%; max-width: 420px; padding: 12px 16px 14px;
      background: rgba(15, 23, 42, 0.72); border: 1px solid rgba(100, 116, 139, 0.35); border-radius: 14px;
      display: flex; flex-direction: column; gap: 8px; text-align: center;
    }
    .sr-score-main { font-size: 15px; font-weight: 600; color: #cbd5e1; }
    .sr-score-value { font-weight: 800; font-variant-numeric: tabular-nums; color: #fb7185; }
    .sr-score[data-met="true"] .sr-score-value { color: #4ade80; }
    .sr-score-sub { font-size: 12.5px; color: #8b9bb4; font-variant-numeric: tabular-nums; }
    .sr-progress { height: 6px; border-radius: 999px; background: rgba(51, 65, 85, 0.8); overflow: hidden; }
    .sr-progress-fill { height: 100%; width: 0; border-radius: inherit; background: linear-gradient(90deg, #6366f1, #38bdf8); transition: width 240ms ease; }
    .sr-score[data-met="true"] .sr-progress-fill { background: linear-gradient(90deg, #22c55e, #4ade80); }

    /* ── Actions ────────────────────────────────────────────── */
    .sr-actions { display: flex; flex-wrap: wrap; gap: 12px; flex: 0 0 auto; }
    .sr-btn {
      flex: 1 1 200px; min-width: 0; min-height: 46px; padding: 11px 14px;
      display: inline-flex; align-items: center; justify-content: center; gap: 8px;
      border-radius: 12px; border: 1px solid transparent;
      font: inherit; font-size: 13.5px; font-weight: 650; line-height: 1.2; text-align: center;
      cursor: pointer; color: #fff;
      transition: background 120ms ease, border-color 120ms ease, transform 120ms ease, box-shadow 120ms ease;
    }
    .sr-btn-icon { font-size: 16px; line-height: 1; flex: 0 0 auto; }
    .sr-btn-primary {
      background: linear-gradient(135deg, #8b5cf6, #6d28d9); border-color: rgba(167, 139, 250, 0.65);
      box-shadow: 0 6px 18px rgba(139, 92, 246, 0.35);
    }
    .sr-btn-primary:hover { background: linear-gradient(135deg, #9333ea, #7c3aed); box-shadow: 0 8px 22px rgba(139, 92, 246, 0.48); transform: translateY(-1px); }
    .sr-btn-secondary { background: transparent; border-color: rgba(167, 139, 250, 0.4); color: #e2e8f0; }
    .sr-btn-secondary:hover { background: rgba(139, 92, 246, 0.12); border-color: rgba(167, 139, 250, 0.75); color: #fff; transform: translateY(-1px); }
    .sr-btn:active { transform: translateY(1px); box-shadow: none; }
    .sr-btn:focus-visible, .sr-close-pip:focus-visible { outline: 2px solid #8b5cf6; outline-offset: 2px; }

    /* ── Footer ─────────────────────────────────────────────── */
    .sr-footer {
      margin: 0; padding-top: 8px; border-top: none;
      font-size: 11.5px; line-height: 1.5; color: #7a889f; text-align: center; flex: 0 0 auto;
    }

    /* ── Tablet ─────────────────────────────────────────────── */
    @media (max-width: 820px) {
      .sr-card { width: min(540px, 90%); }
    }

    /* ── Mobile ─────────────────────────────────────────────── */
    @media (max-width: 520px) {
      .sr-backdrop {
        padding:
          max(12px, env(safe-area-inset-top))
          max(12px, env(safe-area-inset-right))
          max(12px, env(safe-area-inset-bottom))
          max(12px, env(safe-area-inset-left));
      }
      .sr-card { width: min(480px, 100%); padding: 18px 16px; gap: 14px; border-radius: 20px; }
      .sr-header { padding-bottom: 12px; }
      .sr-title { font-size: 21px; }
      .sr-actions { flex-direction: column; }
      .sr-btn { flex: 0 0 auto; width: 100%; min-height: 48px; }
    }

    /* ── Short viewports / small embedded frames ───────────── */
    @media (max-height: 520px), (max-width: 340px) {
      .sr-card { gap: 10px; padding: 14px; border-radius: 16px; }
      .sr-header { padding-bottom: 8px; }
      .sr-logo { width: 24px; height: 24px; }
      .sr-title { font-size: 18px; }
      .sr-desc { font-size: 13px; }
      .sr-body { gap: 8px; }
      .sr-score { padding: 8px 12px 10px; gap: 5px; }
      .sr-btn { min-height: 40px; padding: 8px 10px; font-size: 12.5px; }
      .sr-footer { display: none; }
    }

    @media (prefers-reduced-motion: reduce) {
      .sr-card { animation: none; }
      .sr-btn, .sr-close-pip, .sr-progress-fill { transition: none; }
      .sr-btn:hover, .sr-btn:active, .sr-close-pip:active { transform: none; }
    }
  `;

  const SHIELD_SVG = `
    <svg class="sr-logo" viewBox="0 0 24 24" fill="none" aria-hidden="true" focusable="false">
      <path d="M12 2L4 5V11.09C4 16.14 7.41 20.85 12 22C16.59 20.85 20 16.14 20 11.09V5L12 2Z" fill="url(#sr-g)" stroke="#a855f7" stroke-width="1.5" stroke-linejoin="round"/>
      <path d="M9 11.5L11 13.5L15 9.5" stroke="#fff" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round"/>
      <defs><linearGradient id="sr-g" x1="12" y1="2" x2="12" y2="22" gradientUnits="userSpaceOnUse"><stop stop-color="#8b5cf6"/><stop offset="1" stop-color="#1e1b4b"/></linearGradient></defs>
    </svg>`;
  const PIP_SVG = `<svg viewBox="0 0 16 16" fill="currentColor" aria-hidden="true" focusable="false"><path d="M0 3.5A1.5 1.5 0 0 1 1.5 2h13A1.5 1.5 0 0 1 16 3.5v9a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 0 12.5v-9zM1.5 3a.5.5 0 0 0-.5.5v9a.5.5 0 0 0 .5.5h13a.5.5 0 0 0 .5-.5v-9a.5.5 0 0 0-.5-.5h-13z"/><path d="M8 8.5a.5.5 0 0 1 .5-.5h5a.5.5 0 0 1 .5.5v3a.5.5 0 0 1-.5.5h-5a.5.5 0 0 1-.5-.5v-3z"/></svg>`;
  const CLOSE_SVG = `<svg viewBox="0 0 14 14" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true" focusable="false"><line x1="2" y1="2" x2="12" y2="12"/><line x1="12" y1="2" x2="2" y2="12"/></svg>`;

  const TEMPLATE = `
    <div class="sr-backdrop" part="backdrop">
      <div class="sr-card" role="dialog" aria-modal="true" aria-labelledby="sr-title" aria-describedby="sr-desc" tabindex="-1">
        <header class="sr-header">
          <div class="sr-brand">
            ${SHIELD_SVG}
            <div class="sr-brand-text">
              <span class="sr-brand-title">StrictRecords</span>
              <span class="sr-brand-sub">VIDEO ACCESS RESTRICTED</span>
            </div>
          </div>
          <div class="sr-controls">
            <span class="sr-pip-badge" hidden>${PIP_SVG}<span>PiP active</span></span>
            <span class="sr-status" role="status"></span>
            <button type="button" class="sr-close-pip" aria-label="Close Picture-in-Picture and pause video" title="Close Picture-in-Picture" hidden>${CLOSE_SVG}</button>
          </div>
        </header>
        <main class="sr-body">
          <h2 class="sr-title" id="sr-title"></h2>
          <p class="sr-desc" id="sr-desc"></p>
          <div class="sr-score" hidden>
            <div class="sr-score-main"></div>
            <div class="sr-progress" role="progressbar" aria-label="Progress toward required points" aria-valuemin="0" aria-valuemax="100" aria-valuenow="0"><div class="sr-progress-fill"></div></div>
            <div class="sr-score-sub"></div>
          </div>
        </main>
        <div class="sr-actions">
          <button type="button" class="sr-btn sr-btn-primary sr-btn-edu"><span class="sr-btn-icon" aria-hidden="true">🎓</span><span>Request Educational Access</span></button>
          <button type="button" class="sr-btn sr-btn-secondary sr-btn-dash"><span class="sr-btn-icon" aria-hidden="true">📊</span><span>Open Dashboard</span></button>
        </div>
        <p class="sr-footer">${FOOTER_TEXT}</p>
      </div>
    </div>`;

  /** Normalise caller text (legacy callers pass HTML with <br> / pre-escaped entities) to safe plain text. */
  function toPlainText(value) {
    if (value === null || value === undefined) return '';
    return String(value)
      .replace(/<br\s*\/?>/gi, '\n')
      .replace(/<[^>]*>/g, '')
      .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#39;/g, "'").replace(/&amp;/g, '&')
      .replace(/[ \t]+\n/g, '\n').replace(/\n{3,}/g, '\n\n').trim();
  }

  const finite = (n) => typeof n === 'number' && Number.isFinite(n);

  class StrictRecordsOverlayControllerImpl {
    constructor() {
      this.activeOverlay = null;   // host element
      this.activeRoot = null;      // shadow root (or host when Shadow DOM is unavailable)
      this.activeTargetMedia = null;
      this.activeOptions = null;
      this.activeSessionId = null;
      this._view = {};             // last rendered values, to avoid redundant DOM writes
      this._sheet = null;

      this.initGlobalListeners();
    }

    /** Registered once per page context; nothing is added per show/hide, so listeners can never duplicate. */
    initGlobalListeners() {
      try {
        document.addEventListener('enterpictureinpicture', (e) => this.handlePiPStateChanged(true, e.target), true);
        document.addEventListener('leavepictureinpicture', (e) => this.handlePiPStateChanged(false, e.target), true);
        document.addEventListener('fullscreenchange', () => this.remount(), true);
        document.addEventListener('webkitfullscreenchange', () => this.remount(), true);
      } catch (_) {}
    }

    /* ── PiP ──────────────────────────────────────────────── */
    isPiPActive() {
      try {
        if (document.pictureInPictureElement) return true;
        if (window.documentPictureInPicture && window.documentPictureInPicture.window) return true;
      } catch (_) {}
      return false;
    }

    getPiPElement() {
      try { return document.pictureInPictureElement || null; } catch (_) { return null; }
    }

    handlePiPStateChanged(isPiP) {
      if (!this.isOverlayActive()) return;
      if (this.activeOptions && this.activeOptions.isAuthorized) {
        this.removeRestriction();
        return;
      }
      // Trust the browser's real state, not the event direction alone.
      this.activeOptions = { ...this.activeOptions, pipActive: this.isPiPActive() };
      this.render();
    }

    exitPiP() {
      return new Promise((resolve) => {
        try {
          if (document.pictureInPictureElement && typeof document.exitPictureInPicture === 'function') {
            document.exitPictureInPicture().then(() => resolve(true)).catch(() => resolve(false));
            return;
          }
          if (window.documentPictureInPicture && window.documentPictureInPicture.window) {
            window.documentPictureInPicture.window.close();
            resolve(true);
            return;
          }
        } catch (_) {}
        resolve(false);
      });
    }

    async closePiP() {
      const media = this.activeOptions && this.activeOptions.targetMedia || this.getPiPElement();
      try { if (media && typeof media.pause === 'function') media.pause(); } catch (_) {}
      await this.exitPiP();
      if (this.isOverlayActive()) {
        this.activeOptions = { ...this.activeOptions, pipActive: this.isPiPActive() };
        this.render();
      }
      return !this.isPiPActive();
    }

    /* ── Mounting ─────────────────────────────────────────── */
    purgeStrayOverlays() {
      try {
        const selector = `${ROOT_TAG}, #${LEGACY_OVERLAY_ID}, .${LEGACY_OVERLAY_CLASS}`;
        document.querySelectorAll(selector).forEach((el) => {
          if (el !== this.activeOverlay) { try { el.remove(); } catch (_) {} }
        });
        const legacyStyle = document.getElementById(LEGACY_STYLE_ID);
        if (legacyStyle) legacyStyle.remove();
      } catch (_) {}
    }

    /** <html>, or the fullscreen element so the dialog stays visible in the top layer. */
    mountParent() {
      try {
        const fs = document.fullscreenElement || document.webkitFullscreenElement;
        if (fs) {
          if (fs.tagName === 'VIDEO' || fs.tagName === 'IFRAME') {
            // A bare <video> in fullscreen cannot display children; restricted playback must leave it.
            try { (document.exitFullscreen || document.webkitExitFullscreen).call(document); } catch (_) {}
          } else {
            return fs;
          }
        }
      } catch (_) {}
      return document.documentElement || document.body;
    }

    remount() {
      if (!this.isOverlayActive()) return;
      const parent = this.mountParent();
      if (parent && this.activeOverlay.parentNode !== parent) {
        try { parent.appendChild(this.activeOverlay); } catch (_) {}
      }
    }

    createHost() {
      const host = document.createElement(ROOT_TAG);
      host.setAttribute('data-sr-overlay-active', 'true');
      // Inline + !important: independent of any page stylesheet. Host itself is inert; the backdrop inside is fixed.
      host.style.cssText = 'all:initial!important;position:fixed!important;inset:0!important;z-index:2147483647!important;display:block!important;margin:0!important;padding:0!important;border:0!important;pointer-events:auto!important;contain:layout style!important;';

      let root = host;
      try { if (typeof host.attachShadow === 'function') root = host.attachShadow({ mode: 'open' }); } catch (_) { root = host; }

      let adopted = false;
      try {
        if (root !== host && 'adoptedStyleSheets' in root && typeof CSSStyleSheet === 'function') {
          if (!this._sheet) { this._sheet = new CSSStyleSheet(); this._sheet.replaceSync(CSS); }
          root.adoptedStyleSheets = [this._sheet];
          adopted = true;
        }
      } catch (_) { adopted = false; }

      if (!adopted) {
        const style = document.createElement('style');
        style.textContent = CSS;
        root.appendChild(style);
      }

      const wrap = document.createElement('div');
      wrap.innerHTML = TEMPLATE;
      while (wrap.firstChild) root.appendChild(wrap.firstChild);

      this.activeRoot = root;
      this.bindEvents(host, root);
      return host;
    }

    $(selector) {
      return this.activeRoot ? this.activeRoot.querySelector(selector) : null;
    }

    getRoot() { return this.activeRoot; }

    bindEvents(host, root) {
      // Handlers read live options so in-place updates (new callbacks / media) are honored without rebinding.
      const on = (selector, fn) => {
        const el = root.querySelector(selector);
        if (el) el.addEventListener('click', (e) => { e.preventDefault(); e.stopPropagation(); fn(e); });
      };

      on('.sr-close-pip', () => { this.closePiP(); });

      on('.sr-btn-edu', () => {
        const o = this.activeOptions || {};
        const handler = o.onRequestEdu || o.onRequestEducational;
        if (typeof handler === 'function') handler(o.targetMedia);
        else window.dispatchEvent(new CustomEvent('StrictRecordsRequestEduVideo', { detail: { media: o.targetMedia } }));
      });

      on('.sr-btn-dash', () => {
        const o = this.activeOptions || {};
        const handler = o.onOpenDash || o.onOpenDashboard;
        if (typeof handler === 'function') { handler(); return; }
        try {
          if (typeof chrome !== 'undefined' && chrome.runtime && chrome.runtime.sendMessage) {
            chrome.runtime.sendMessage({ type: 'STRICTBOT_OPEN_DASHBOARD' });
          }
        } catch (_) {}
      });

      // The backdrop swallows pointer input so the page below cannot be driven through it. It never dismisses anything.
      ['click', 'dblclick', 'mousedown', 'mouseup', 'pointerdown', 'pointerup', 'touchstart', 'contextmenu'].forEach((type) => {
        host.addEventListener(type, (e) => { e.stopPropagation(); if (type === 'contextmenu') e.preventDefault(); }, { passive: false });
      });

      host.addEventListener('keydown', (e) => {
        e.stopPropagation(); // keep page hotkeys (YouTube space/k/f) from receiving keys typed in the dialog
        if (e.key === 'Escape') {
          // Escape may close a restricted PiP window, but it NEVER lifts the restriction.
          if (this.isPiPActive()) this.closePiP();
          return;
        }
        if (e.key === 'Tab') this.trapFocus(e);
      });
    }

    trapFocus(e) {
      const root = this.activeRoot;
      if (!root || !root.querySelectorAll) return;
      const items = Array.from(root.querySelectorAll('button')).filter((b) => !b.hidden && (typeof b.getClientRects !== 'function' || b.getClientRects().length > 0));
      if (!items.length) return;
      const active = root.activeElement || null;
      const first = items[0];
      const last = items[items.length - 1];
      if (e.shiftKey && (active === first || !active || active === this.$('.sr-card'))) { e.preventDefault(); last.focus(); }
      else if (!e.shiftKey && active === last) { e.preventDefault(); first.focus(); }
    }

    /* ── Public API ───────────────────────────────────────── */
    showRestriction(options = {}) {
      // Authorized reward / schedule window: never show the restricted dialog.
      if (options.isAuthorized) {
        this.removeRestriction();
        return null;
      }

      this.purgeStrayOverlays();

      const effective = {
        ...options,
        pipActive: this.isPiPActive(),
        sessionId: options.sessionId || (options.videoId ? `yt_${options.videoId}` : (window.location.href || 'global'))
      };

      // Reuse the existing dialog (idempotent: polling / SPA navigation / duplicate playback events).
      if (this.isOverlayActive()) return this.updateRestriction(effective);

      const host = this.createHost();
      const parent = this.mountParent();
      try { parent.appendChild(host); } catch (_) { (document.documentElement || document.body).appendChild(host); }

      this.activeOverlay = host;
      this.activeTargetMedia = options.targetMedia || null;
      this.activeOptions = effective;
      this.activeSessionId = effective.sessionId;
      this._view = {};
      this.render();

      // Move keyboard focus into the dialog once, at creation (never on idempotent updates).
      try {
        const primary = this.$('.sr-btn-edu:not([hidden])') || this.$('.sr-btn-dash');
        (primary || this.$('.sr-card')).focus({ preventScroll: true });
      } catch (_) {}

      return host;
    }

    updateRestriction(options = {}) {
      if (!this.isOverlayActive()) return this.showRestriction(options);
      if (options.isAuthorized) {
        this.removeRestriction();
        return null;
      }
      const pip = typeof options.pipActive === 'boolean' ? options.pipActive : this.isPiPActive();
      this.activeOptions = { ...this.activeOptions, ...options, pipActive: pip };
      if (options.targetMedia) this.activeTargetMedia = options.targetMedia;
      if (options.sessionId) this.activeSessionId = options.sessionId;
      this.remount();
      this.render();
      return this.activeOverlay;
    }

    removeRestriction() {
      if (this.activeOverlay) { try { this.activeOverlay.remove(); } catch (_) {} }
      this.activeOverlay = null;
      this.activeRoot = null;
      this.activeTargetMedia = null;
      this.activeOptions = null;
      this.activeSessionId = null;
      this._view = {};
      this.purgeStrayOverlays();
    }

    isOverlayActive() {
      return !!(this.activeOverlay && this.activeOverlay.isConnected);
    }

    /* ── Rendering (in place; writes only what changed) ───── */
    setText(key, selector, text) {
      if (this._view[key] === text) return;
      this._view[key] = text;
      const el = this.$(selector);
      if (el) el.textContent = text;
    }

    setHidden(key, selector, hidden) {
      if (this._view[key] === hidden) return;
      this._view[key] = hidden;
      const el = this.$(selector);
      if (el) { if (hidden) el.setAttribute('hidden', ''); else el.removeAttribute('hidden'); }
    }

    render() {
      if (!this.isOverlayActive() || !this.activeOptions) return;
      const o = this.activeOptions;
      const pip = o.pipActive === true;

      this.setText('title', '.sr-title', toPlainText(o.title) || (o.isInternal ? 'Internal Video Exceeds 5 Minutes' : 'Video Playback Blocked'));

      let desc = toPlainText(o.description || o.reason || o.statusText);
      if (!desc) desc = o.isInternal ? INTERNAL_DESCRIPTION : DEFAULT_DESCRIPTION;
      if (pip) desc = PIP_DESCRIPTION;
      this.setText('desc', '.sr-desc', desc);

      this.setText('status', '.sr-status', toPlainText(o.statusBadge) || (o.isInternal ? 'File limit' : 'Locked'));

      // PiP indicator / close control: only when the browser really reports PiP.
      this.setHidden('pipBadge', '.sr-pip-badge', !pip);
      this.setHidden('pipClose', '.sr-close-pip', !pip);

      this.renderScore(o);

      const canEdu = o.canRequestEdu !== false && !o.isInternal && o.onRequestEducational !== null && o.onRequestEdu !== null;
      this.setHidden('edu', '.sr-btn-edu', !canEdu);
    }

    /** Score pill bound to the real points values; nothing is hardcoded and negatives are handled. */
    renderScore(o) {
      const score = finite(o.score) ? o.score : null;
      const required = finite(o.requiredScore) ? o.requiredScore : null;
      const fallbackText = toPlainText(o.scoreText);

      if (score === null && !fallbackText) { this.setHidden('score', '.sr-score', true); return; }
      this.setHidden('score', '.sr-score', false);

      const el = this.$('.sr-score');
      if (score === null) {
        this._view.scoreMarkup = undefined;
        this.setText('scoreMain', '.sr-score-main', fallbackText);
        this.setText('scoreSub', '.sr-score-sub', '');
        this.setHidden('scoreProgress', '.sr-progress', true);
        return;
      }

      const met = required !== null && score >= required;
      const needed = required !== null && score < required ? required - score : 0;
      const pct = required !== null && required > 0 ? Math.max(0, Math.min(100, Math.round((score / required) * 100))) : 0;

      // Number is styled separately; the node is rebuilt only when the score actually changes.
      this._view.scoreMain = undefined;
      const main = this.$('.sr-score-main');
      if (main && this._view.scoreMarkup !== score) {
        this._view.scoreMarkup = score;
        main.textContent = '';
        main.appendChild(document.createTextNode('Confirmed Score: '));
        const value = document.createElement('span');
        value.className = 'sr-score-value';
        value.textContent = String(score);
        main.appendChild(value);
      }

      const sub = required === null ? '' : `${required} points required · ${met ? 'requirement met' : `${needed} more needed`}`;
      this.setText('scoreSub', '.sr-score-sub', sub);

      this.setHidden('scoreProgress', '.sr-progress', required === null);
      if (el) el.setAttribute('data-met', met ? 'true' : 'false');
      const bar = this.$('.sr-progress');
      const fill = this.$('.sr-progress-fill');
      if (bar && this._view.pct !== pct) {
        this._view.pct = pct;
        bar.setAttribute('aria-valuenow', String(pct));
        if (fill) fill.style.width = pct + '%';
      }
    }
  }

  // Export singleton instance on window and globalThis
  const instance = new StrictRecordsOverlayControllerImpl();
  globalThis.__StrictRecordsOverlayController = instance;
  globalThis.StrictRecordsOverlayController = instance;
  globalThis.StrictRecordsOverlayControllerImpl = StrictRecordsOverlayControllerImpl;
  if (typeof window !== 'undefined') {
    window.__StrictRecordsOverlayController = instance;
    window.StrictRecordsOverlayController = instance;
    window.StrictRecordsOverlayControllerImpl = StrictRecordsOverlayControllerImpl;
  }
  if (typeof module !== 'undefined' && module.exports) {
    module.exports = {
      StrictRecordsOverlayController: instance,
      StrictRecordsOverlayControllerImpl: StrictRecordsOverlayControllerImpl
    };
  }
})();
