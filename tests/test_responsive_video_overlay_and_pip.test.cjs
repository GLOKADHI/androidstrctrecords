const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

/**
 * Minimal DOM double. Supports Shadow DOM (attachShadow), querySelector over the shadow tree and the
 * handful of APIs the restriction controller uses. Real layout, centering, clipping, zoom and PiP are
 * verified in Brave by tests/brave_restriction_dialog_check.py; these tests cover logic and invariants.
 */
function setupMockDOM() {
  const docListeners = new Map();

  class ClassList {
    constructor() { this.s = new Set(); }
    add(...n) { n.forEach((x) => this.s.add(x)); }
    remove(...n) { n.forEach((x) => this.s.delete(x)); }
    contains(n) { return this.s.has(n); }
  }

  class El {
    constructor(tag) {
      this.tagName = String(tag).toUpperCase();
      this.id = ''; this.className = '';
      this.classList = new ClassList();
      this.children = []; this.parentNode = null; this.isConnected = false;
      this.attrs = new Map(); this.listeners = new Map();
      this.style = { cssText: '' };
      this._text = ''; this._html = ''; this.hidden = false;
      this.paused = true; this.shadowRoot = null;
    }
    get parentElement() { return this.parentNode; }
    get firstChild() { return this.children[0] || null; }
    get textContent() { return this._text + this.children.map((c) => c.textContent).join(''); }
    set textContent(v) { this._text = String(v); this.children = []; }
    get innerHTML() { return this._html; }
    set innerHTML(html) {
      this._html = html; this.children = [];
      const re = /<([a-zA-Z][\w-]*)((?:\s+[\w:-]+(?:="[^"]*")?)*)\s*>(?:([^<]*)<\/\1>)?/g;
      let m;
      while ((m = re.exec(html))) {
        const tag = m[1];
        if (/^(svg|path|line|defs|lineargradient|stop|circle|rect)$/i.test(tag)) continue;
        const el = new El(tag); el.parentNode = this; el.isConnected = this.isConnected;
        const cls = /class="([^"]*)"/.exec(m[2]); if (cls) { el.className = cls[1]; cls[1].split(/\s+/).forEach((c) => c && el.classList.add(c)); }
        const id = /\sid="([^"]*)"/.exec(m[2]); if (id) el.id = id[1];
        if (/\shidden(\s|$)/.test(m[2])) el.hidden = true;
        if (m[3]) el._text = m[3];
        this.children.push(el);
      }
    }
    getClientRects() { return this.hidden ? [] : [{ width: 100, height: 40 }]; }
    setAttribute(k, v) { this.attrs.set(k, String(v)); if (k === 'hidden') this.hidden = true; }
    removeAttribute(k) { this.attrs.delete(k); if (k === 'hidden') this.hidden = false; }
    getAttribute(k) { return this.attrs.has(k) ? this.attrs.get(k) : null; }
    attachShadow() { this.shadowRoot = new El('#shadow-root'); this.shadowRoot.isConnected = true; return this.shadowRoot; }
    appendChild(c) {
      if (c.parentNode) c.parentNode.removeChild(c);
      c.parentNode = this; this._setConnected(c, this.isConnected); this.children.push(c); return c;
    }
    _setConnected(n, v) { n.isConnected = v; n.children.forEach((k) => this._setConnected(k, v)); if (n.shadowRoot) this._setConnected(n.shadowRoot, v); }
    removeChild(c) { const i = this.children.indexOf(c); if (i > -1) { this.children.splice(i, 1); c.parentNode = null; this._setConnected(c, false); } return c; }
    remove() { if (this.parentNode) this.parentNode.removeChild(this); }
    addEventListener(t, fn) { if (!this.listeners.has(t)) this.listeners.set(t, []); this.listeners.get(t).push(fn); }
    focus() {}
    pause() { this.paused = true; }
    matches(sel) {
      return sel.split(',').map((s) => s.trim()).some((s) => {
        if (s.startsWith('#')) return this.id === s.slice(1);
        if (s.startsWith('.')) return this.classList.contains(s.slice(1)) || this.className.split(/\s+/).includes(s.slice(1));
        if (s.includes(':not([hidden])')) return this.matches(s.replace(':not([hidden])', '')) && !this.hidden;
        return this.tagName === s.toUpperCase();
      });
    }
    querySelectorAll(sel) {
      const out = [];
      const walk = (n) => { n.children.forEach((c) => { if (c.matches(sel)) out.push(c); walk(c); }); };
      walk(this); return out;
    }
    querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }
  }

  const html = new El('html'); html.isConnected = true;
  const body = new El('body'); html.appendChild(body);
  const doc = {
    documentElement: html, body, head: new El('head'),
    pictureInPictureElement: null, fullscreenElement: null,
    exitPictureInPicture: async () => { doc.pictureInPictureElement = null; },
    createElement: (t) => new El(t),
    createTextNode: (t) => { const n = new El('#text'); n._text = t; return n; },
    getElementById: (id) => { let f = null; const walk = (n) => { if (!f && n.id === id) f = n; n.children.forEach(walk); }; walk(html); return f; },
    querySelectorAll: (s) => html.querySelectorAll(s),
    querySelector: (s) => html.querySelector(s),
    addEventListener: (t, fn) => { if (!docListeners.has(t)) docListeners.set(t, []); docListeners.get(t).push(fn); },
    fire: (t, e = {}) => (docListeners.get(t) || []).forEach((fn) => fn(e)),
  };
  html.appendChild(doc.head);
  const win = { document: doc, location: { href: 'https://www.youtube.com/watch?v=mock', pathname: '/watch' }, addEventListener() {}, dispatchEvent() { return true; } };
  return { doc, win, El };
}

function load() {
  const { doc, win, El } = setupMockDOM();
  const g = { __StrictRecordsOverlayModuleLoaded: false, CustomEvent: class { constructor(type, init) { this.type = type; this.detail = init && init.detail; } } };
  const code = fs.readFileSync(path.join(__dirname, '../browser_extension/video_restriction_overlay.js'), 'utf8');
  new Function('document', 'window', 'globalThis', 'CSSStyleSheet', 'chrome', code)(doc, win, g, undefined, undefined);
  return { doc, win, El, controller: g.StrictRecordsOverlayController, g };
}

const q = (c, s) => c.getRoot().querySelector(s);

test.describe('StrictRecords restriction dialog', () => {
  test('exposes a singleton controller', () => {
    const { controller, win } = load();
    assert.equal(typeof controller.showRestriction, 'function');
    assert.equal(typeof controller.removeRestriction, 'function');
    assert.equal(win.StrictRecordsOverlayController, controller);
  });

  test('mounts one Shadow-DOM host on <html>, never inside a player container', () => {
    const { controller, doc, El } = load();
    const player = new El('div'); player.id = 'movie_player'; doc.body.appendChild(player);
    const host = controller.showRestriction({ container: player, score: -16, requiredScore: 80 });
    assert.equal(host.tagName, 'STRICTRECORDS-RESTRICTION-ROOT');
    assert.equal(host.parentNode, doc.documentElement, 'host is a child of <html>');
    assert.equal(player.children.length, 0, 'player container is untouched');
    assert.ok(host.shadowRoot, 'dialog lives in a shadow root');
    assert.match(host.style.cssText, /position:fixed!important/);
    assert.match(host.style.cssText, /inset:0!important/);
  });

  test('stylesheet: independent fixed backdrop + content-sized card, no stretching rules', () => {
    const { controller } = load();
    controller.showRestriction({});
    const styleEl = controller.getRoot().children.find((c) => c.tagName === 'STYLE');
    const css = styleEl ? styleEl.textContent : '';
    assert.match(css, /\.sr-backdrop\s*\{[^}]*position:\s*fixed;[^}]*inset:\s*0;/);
    assert.match(css, /\.sr-card\s*\{[^}]*width:\s*min\(540px,\s*100%\);[^}]*height:\s*auto;[^}]*max-height:\s*82vh;[^}]*max-height:\s*82dvh;/);
    assert.match(css, /border-radius:\s*22px/);
    assert.match(css, /@media \(max-width: 520px\)[\s\S]*flex-direction:\s*column/);
    assert.match(css, /safe-area-inset/);
    assert.match(css, /prefers-reduced-motion/);
    assert.match(css, /\.sr-body\s*\{[^}]*overflow-y:\s*auto/);
    assert.doesNotMatch(css, /\.sr-card\s*\{[^}]*(width|height):\s*100(vw|vh|dvh|%)\s*;/);
  });

  test('required content hierarchy and exact copy', () => {
    const { controller } = load();
    controller.showRestriction({ score: -16, requiredScore: 80, statusBadge: 'Locked' });
    assert.equal(q(controller, '.sr-brand-title').textContent, 'StrictRecords');
    assert.equal(q(controller, '.sr-brand-sub').textContent, 'VIDEO ACCESS RESTRICTED');
    assert.equal(q(controller, '.sr-title').textContent, 'Video Playback Blocked');
    assert.equal(q(controller, '.sr-desc').textContent, 'Complete your pending activities to unlock access.');
    assert.equal(q(controller, '.sr-status').textContent, 'Locked');
    assert.equal(q(controller, '.sr-footer').textContent, 'Access requires an authorized reward or schedule window. Verified by StrictRecords.');
    assert.equal(q(controller, '.sr-btn-edu').matches('.sr-btn-primary'), true);
    assert.equal(q(controller, '.sr-btn-dash').matches('.sr-btn-secondary'), true);
  });

  test('score is bound to real values (negative, partial, met, custom threshold, unknown)', () => {
    const { controller } = load();
    const read = () => [q(controller, '.sr-score-main').textContent, q(controller, '.sr-score-sub').textContent, q(controller, '.sr-score').hidden];
    controller.showRestriction({ score: -16, requiredScore: 80 });
    assert.deepEqual(read(), ['Confirmed Score: -16', '80 points required · 96 more needed', false]);
    controller.updateRestriction({ score: 45, requiredScore: 80 });
    assert.deepEqual(read().slice(0, 2), ['Confirmed Score: 45', '80 points required · 35 more needed']);
    controller.updateRestriction({ score: 80, requiredScore: 80 });
    assert.equal(read()[1], '80 points required · requirement met');
    controller.updateRestriction({ score: 10, requiredScore: 120 });
    assert.equal(read()[1], '120 points required · 110 more needed');
    controller.updateRestriction({ score: null, requiredScore: null, scoreText: '' });
    assert.equal(read()[2], true, 'no invented score when none is known');
  });

  test('single instance: repeated calls update in place, never duplicate', () => {
    const { controller, doc } = load();
    const first = controller.showRestriction({ score: 1, requiredScore: 80 });
    for (let i = 0; i < 25; i += 1) controller.showRestriction({ score: i, requiredScore: 80 });
    assert.equal(doc.querySelectorAll('strictrecords-restriction-root').length, 1);
    assert.equal(controller.activeOverlay, first, 'same node reused');
    assert.equal(q(controller, '.sr-score-main').textContent, 'Confirmed Score: 24');
  });

  test('stray / legacy overlays are purged on show', () => {
    const { controller, doc, El } = load();
    const legacy = new El('div'); legacy.id = 'strictrecords-yt-blur-overlay'; doc.body.appendChild(legacy);
    const second = new El('strictrecords-restriction-root'); doc.body.appendChild(second);
    controller.showRestriction({});
    assert.equal(doc.querySelectorAll('#strictrecords-yt-blur-overlay').length, 0);
    assert.equal(doc.querySelectorAll('strictrecords-restriction-root').length, 1);
  });

  test('authorized reward: no dialog, existing dialog removed', () => {
    const { controller, doc } = load();
    controller.showRestriction({});
    assert.equal(controller.showRestriction({ isAuthorized: true }), null);
    assert.equal(controller.isOverlayActive(), false);
    assert.equal(doc.querySelectorAll('strictrecords-restriction-root').length, 0);
    assert.equal(controller.showRestriction({ isAuthorized: true }), null);
  });

  test('PiP badge and × only when the browser reports real PiP', async () => {
    const { controller, doc, El } = load();
    controller.showRestriction({ score: 0, requiredScore: 80 });
    assert.equal(q(controller, '.sr-pip-badge').hidden, true);
    assert.equal(q(controller, '.sr-close-pip').hidden, true);

    const video = new El('video'); doc.pictureInPictureElement = video;
    controller.updateRestriction({ targetMedia: video });
    assert.equal(q(controller, '.sr-pip-badge').hidden, false);
    assert.equal(q(controller, '.sr-close-pip').hidden, false);
    assert.match(q(controller, '.sr-desc').textContent, /Picture-in-Picture/);

    video.paused = false;
    await controller.closePiP();
    assert.equal(video.paused, true, 'video paused');
    assert.equal(doc.pictureInPictureElement, null, 'PiP exited via document.exitPictureInPicture');
    assert.equal(q(controller, '.sr-close-pip').hidden, true);
    assert.equal(controller.isOverlayActive(), true, 'restriction stays active after closing PiP');
  });

  test('Escape / backdrop interaction never lifts the restriction', () => {
    const { controller } = load();
    const host = controller.showRestriction({});
    let stopped = 0;
    const evt = { key: 'Escape', stopPropagation() { stopped += 1; }, preventDefault() {} };
    host.listeners.get('keydown')[0](evt);
    ['click', 'mousedown', 'pointerdown'].forEach((t) => host.listeners.get(t)[0]({ stopPropagation() { stopped += 1; }, preventDefault() {} }));
    assert.ok(stopped >= 4);
    assert.equal(controller.isOverlayActive(), true);
  });

  test('buttons call live handlers (updated callbacks are honored)', () => {
    const { controller } = load();
    const calls = [];
    controller.showRestriction({ onRequestEducational: () => calls.push('old-edu'), onOpenDashboard: () => calls.push('old-dash') });
    controller.updateRestriction({ onRequestEducational: () => calls.push('edu'), onOpenDashboard: () => calls.push('dash') });
    const click = (sel) => q(controller, sel).listeners.get('click')[0]({ preventDefault() {}, stopPropagation() {} });
    click('.sr-btn-edu'); click('.sr-btn-dash');
    assert.deepEqual(calls, ['edu', 'dash']);
  });

  test('internal-file variant hides educational request and uses file-limit copy', () => {
    const { controller } = load();
    controller.showRestriction({ isInternal: true, onRequestEducational: null });
    assert.equal(q(controller, '.sr-title').textContent, 'Internal Video Exceeds 5 Minutes');
    assert.equal(q(controller, '.sr-btn-edu').hidden, true);
    assert.match(q(controller, '.sr-desc').textContent, /5 minutes/);
  });

  test('caller text is sanitised to plain text (no HTML injection)', () => {
    const { controller } = load();
    controller.showRestriction({ reason: 'Line one<br>Line <b>two</b><img src=x onerror=alert(1)>' });
    assert.equal(q(controller, '.sr-desc').textContent, 'Line one\nLine two');
  });

  test('removeRestriction fully cleans up and the dialog can be shown again', () => {
    const { controller, doc } = load();
    controller.showRestriction({});
    controller.removeRestriction();
    assert.equal(doc.querySelectorAll('strictrecords-restriction-root').length, 0);
    assert.equal(controller.isOverlayActive(), false);
    controller.showRestriction({});
    assert.equal(doc.querySelectorAll('strictrecords-restriction-root').length, 1);
  });

  test('no document/body style mutations (no scroll lock, no layout shift)', () => {
    const { controller, doc } = load();
    controller.showRestriction({});
    assert.equal(doc.body.style.cssText, '');
    assert.equal(doc.documentElement.style.cssText, '');
  });
});
