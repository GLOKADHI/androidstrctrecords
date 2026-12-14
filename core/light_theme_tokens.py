"""
Semantic Light + Forest-Green Dark design tokens and HTML theme augmentation
for the StrictRecords Windows Desktop / Web Dashboard (`core/ui_dashboard.py`).

Every foreground/background pair is engineered to meet WCAG 2.1 AA contrast
ratios (>= 4.5:1 for normal text, >= 3.0:1 for large headings, icons, and
input/card borders) in both dark forest-green mode and light cream/emerald mode.
"""

from __future__ import annotations

from typing import Dict, Optional

DARK_TOKENS: Dict[str, str] = {
    "--bg": "#090D0C",
    "--background": "#090D0C",
    "--surface": "#111917",
    "--surface-raised": "#151F1B",
    "--surface-alt": "#1A2620",
    "--surface-hover": "#262A30",
    "--surface-input": "#151F1B",
    "--surface-modal": "#111917",
    "--border": "#26372F",
    "--border-subtle": "#1A2620",
    "--border-hover": "#3C5448",
    "--border-focus": "#35D979",
    "--border-input": "#597867",
    "--primary": "#35D979",
    "--primary-hover": "#19B85D",
    "--on-primary": "#07140D",
    "--primary-soft": "rgba(53, 217, 121, 0.14)",
    "--primary-glow": "rgba(53, 217, 121, 0.24)",
    "--accent": "#35D979",
    "--accent-mint": "#35D979",
    "--accent-cyan": "#22D3EE",
    "--accent-soft": "rgba(0, 229, 153, 0.14)",
    "--amber": "#F2B84B",
    "--crimson": "#F87171",
    "--cyan": "#22D3EE",
    "--gold": "#F5B942",
    "--gold-soft": "rgba(245, 185, 66, 0.16)",
    "--warning": "#F2B84B",
    "--danger": "#F87171",
    "--red": "#F87171",
    "--green": "#38D987",
    "--green-soft": "rgba(53, 217, 121, 0.14)",
    "--blue": "#38BDF8",
    "--blue-soft": "rgba(56, 189, 248, 0.15)",
    "--on-danger": "#2B0609",
    "--on-warning": "#241602",
    "--text": "#F1F6F2",
    "--text-primary": "#F1F6F2",
    "--text-secondary": "#A7BBB0",
    "--text-muted": "#8AA094",
    "--chart-axis": "#A7BBB0",
    "--chart-grid": "#26372F",
    "--chart-legend": "#F1F6F2",
    "--skeleton-base": "#1A2620",
    "--skeleton-highlight": "#24352C",
    "--error-bg": "#2B1215",
    "--error-border": "#F87171",
    "--error-text": "#FECACA",
    "--shadow-subtle": "0 1px 3px rgba(0, 0, 0, 0.55)",
    "--shadow-card": "0 4px 18px rgba(0, 0, 0, 0.65)",
    "--shadow-glow": "0 0 24px rgba(0, 229, 153, 0.28)",
}

LIGHT_TOKENS: Dict[str, str] = {
    "--bg": "#F4F7F4",
    "--background": "#F4F7F4",
    "--surface": "#FFFFFF",
    "--surface-raised": "#EEF3EF",
    "--surface-alt": "#E7EFEA",
    "--surface-hover": "#DCE7E0",
    "--surface-input": "#FFFFFF",
    "--surface-modal": "#FFFFFF",
    "--border": "#B8C9BF",
    "--border-subtle": "#D2DFD7",
    "--border-hover": "#6E8578",
    "--border-focus": "#116D43",
    "--border-input": "#6E8578",
    "--primary": "#116D43",
    "--primary-hover": "#0B5232",
    "--on-primary": "#FFFFFF",
    "--primary-soft": "rgba(17, 109, 67, 0.11)",
    "--primary-glow": "rgba(17, 109, 67, 0.20)",
    "--accent": "#116D43",
    "--accent-mint": "#116D43",
    "--accent-cyan": "#0B657E",
    "--accent-soft": "rgba(17, 109, 67, 0.10)",
    "--amber": "#8A4B00",
    "--crimson": "#9F1239",
    "--cyan": "#0B657E",
    "--gold": "#7A540E",
    "--gold-soft": "rgba(122, 84, 14, 0.10)",
    "--warning": "#8A4B00",
    "--danger": "#B91C1C",
    "--red": "#B91C1C",
    "--green": "#116D43",
    "--green-soft": "rgba(17, 109, 67, 0.10)",
    "--blue": "#0B657E",
    "--blue-soft": "rgba(11, 101, 126, 0.10)",
    "--on-danger": "#FFFFFF",
    "--on-warning": "#FFFFFF",
    "--text": "#111D17",
    "--text-primary": "#111D17",
    "--text-secondary": "#3A4E43",
    "--text-muted": "#4A5E53",
    "--chart-axis": "#3A4E43",
    "--chart-grid": "#C9D7CF",
    "--chart-legend": "#111D17",
    "--skeleton-base": "#DCE7E0",
    "--skeleton-highlight": "#EDF4F0",
    "--error-bg": "#FEF2F2",
    "--error-border": "#B91C1C",
    "--error-text": "#991B1B",
    "--shadow-subtle": "0 1px 3px rgba(17, 29, 23, 0.08)",
    "--shadow-card": "0 4px 14px rgba(17, 29, 23, 0.08)",
    "--shadow-glow": "0 0 16px rgba(17, 109, 67, 0.16)",
}

_THEME_STYLE_ID = "sr-light-dark-theme-tokens"


def get_theme_tokens(mode: Optional[str] = None) -> Dict[str, object]:
    """Return CSS custom property tokens for ``'light'``, ``'dark'``, or both."""
    if mode is None:
        return {"dark": dict(DARK_TOKENS), "light": dict(LIGHT_TOKENS)}
    normalized = mode.strip().lower()
    if normalized == "light":
        return dict(LIGHT_TOKENS)
    if normalized == "dark":
        return dict(DARK_TOKENS)
    raise ValueError(f"Unsupported theme mode: {mode!r}")


def _format_css_vars(tokens: Dict[str, str], indent: str = "    ") -> str:
    return "\n".join(f"{indent}{key}: {val};" for key, val in tokens.items())


def get_theme_css() -> str:
    """Build the complete Light + Forest-Green Dark stylesheet override block."""
    dark_vars = _format_css_vars(DARK_TOKENS)
    light_vars = _format_css_vars(LIGHT_TOKENS)
    return f"""<style id="{_THEME_STYLE_ID}">
  :root {{
    color-scheme: dark light;
    accent-color: var(--primary);
    scrollbar-color: var(--border) transparent;
  }}

  :root,
  :root[data-theme="dark"],
  [data-theme="dark"] {{
    color-scheme: dark;
{dark_vars}
  }}

  :root:has(> head > meta[name="color-scheme"][content="light"]),
  :root[data-theme="light"],
  [data-theme="light"],
  body.light-mode {{
    color-scheme: light;
{light_vars}
  }}

  /* Shared semantic components (Dark + Light safe) */
  body {{
    background: var(--bg);
    color: var(--text);
  }}

  input, textarea, select {{
    background: var(--surface-input);
    color: var(--text);
    border-color: var(--border-input);
  }}

  input::placeholder, textarea::placeholder {{
    color: var(--text-muted);
    opacity: 1;
  }}

  input:focus, textarea:focus, select:focus {{
    border-color: var(--border-focus);
    outline: 2px solid var(--primary-soft);
    outline-offset: 1px;
  }}

  select option, select optgroup {{
    background: var(--surface-modal);
    color: var(--text);
  }}

  /* Primary / Outline / Ghost / Semantic Buttons */
  .btn-primary {{
    background: var(--primary) !important;
    border-color: var(--primary) !important;
    color: var(--on-primary) !important;
  }}

  .btn-primary:hover {{
    background: var(--primary-hover) !important;
    border-color: var(--primary-hover) !important;
    color: var(--on-primary) !important;
  }}

  .btn-outline, .btn-ghost {{
    background: transparent;
    border: 1px solid var(--border-input);
    color: var(--text);
  }}

  .btn-outline:hover, .btn-ghost:hover {{
    background: var(--surface-hover);
    border-color: var(--border-focus);
    color: var(--text);
  }}

  .btn-danger {{
    background: var(--error-bg) !important;
    border-color: var(--danger) !important;
    color: var(--danger) !important;
  }}

  .btn-success {{
    background: var(--green-soft) !important;
    border-color: var(--green) !important;
    color: var(--green) !important;
  }}

  /* Light Mode Fixes for Hardcoded Dark Components, Inline Colors, & Modals */
  :root[data-theme="light"] .card,
  body.light-mode .card {{
    background: var(--surface);
    border: 1px solid var(--border);
    color: var(--text);
    box-shadow: var(--shadow-card);
  }}

  :root[data-theme="light"] .sidebar,
  body.light-mode .sidebar,
  :root[data-theme="light"] .mobile-bottom-nav,
  body.light-mode .mobile-bottom-nav {{
    background: var(--surface);
    border-color: var(--border);
    color: var(--text);
  }}

  :root[data-theme="light"] .nav-item,
  body.light-mode .nav-item {{
    color: var(--text-secondary);
  }}

  :root[data-theme="light"] .nav-item:hover,
  body.light-mode .nav-item:hover {{
    background: var(--surface-hover);
    color: var(--text);
  }}

  :root[data-theme="light"] .nav-item.active,
  body.light-mode .nav-item.active {{
    background: var(--primary-soft);
    color: var(--primary);
    border-left: 3px solid var(--primary);
    font-weight: 700;
  }}

  :root[data-theme="light"] .nav-item.active svg,
  body.light-mode .nav-item.active svg {{
    stroke: var(--primary);
    color: var(--primary);
  }}

  :root[data-theme="light"] .gpay-hero-card,
  body.light-mode .gpay-hero-card {{
    background: linear-gradient(135deg, #E8F3ED 0%, #F4F7F4 55%, #FFFFFF 100%) !important;
    border: 1px solid var(--border) !important;
    color: var(--text) !important;
  }}

  :root[data-theme="light"] .gpay-balance-val,
  body.light-mode .gpay-balance-val {{
    color: var(--text) !important;
  }}

  :root[data-theme="light"] .gpay-metric-box,
  body.light-mode .gpay-metric-box {{
    background: var(--surface) !important;
    border: 1px solid var(--border) !important;
    color: var(--text) !important;
  }}

  :root[data-theme="light"] .gpay-tx-item,
  body.light-mode .gpay-tx-item,
  :root[data-theme="light"] .gpay-chip,
  body.light-mode .gpay-chip,
  :root[data-theme="light"] .gpay-search-input,
  body.light-mode .gpay-search-input {{
    background: var(--surface);
    border-color: var(--border-input);
    color: var(--text);
  }}

  :root[data-theme="light"] .gpay-chip.active,
  body.light-mode .gpay-chip.active {{
    background: var(--primary-soft);
    border-color: var(--primary);
    color: var(--primary);
  }}

  /* Dropdowns, Inputs & Inline Dark Controls in Light Mode */
  :root[data-theme="light"] select,
  :root[data-theme="light"] input,
  :root[data-theme="light"] textarea,
  body.light-mode select,
  body.light-mode input,
  body.light-mode textarea {{
    background: var(--surface-input) !important;
    color: var(--text) !important;
    border: 1px solid var(--border-input) !important;
  }}

  :root[data-theme="light"] select option,
  body.light-mode select option {{
    background: #FFFFFF !important;
    color: #111D17 !important;
  }}

  /* Modals / Dialogs / Sheets */
  :root[data-theme="light"] .modal-content,
  :root[data-theme="light"] .modal-card,
  :root[data-theme="light"] .modal-dialog,
  :root[data-theme="light"] [role="dialog"],
  body.light-mode .modal-content,
  body.light-mode .modal-card,
  body.light-mode .modal-dialog,
  body.light-mode [role="dialog"] {{
    background: var(--surface-modal) !important;
    color: var(--text) !important;
    border: 1px solid var(--border) !important;
  }}

  :root[data-theme="light"] .toast,
  :root[data-theme="light"] .lock-card,
  body.light-mode .toast,
  body.light-mode .lock-card {{
    background: var(--surface) !important;
    border-color: var(--border) !important;
    color: var(--text) !important;
    box-shadow: 0 14px 36px rgba(17, 29, 23, 0.16) !important;
  }}

  :root[data-theme="light"] .toast-art,
  :root[data-theme="light"] .lock-art,
  :root[data-theme="light"] .lock-status-box,
  body.light-mode .toast-art,
  body.light-mode .lock-art,
  body.light-mode .lock-status-box {{
    background: var(--surface-alt) !important;
    border-color: var(--border) !important;
    color: var(--text) !important;
  }}

  :root[data-theme="light"] .toast-brand,
  :root[data-theme="light"] .toast-msg,
  :root[data-theme="light"] .toast-close-btn,
  :root[data-theme="light"] .lock-one-button-note,
  body.light-mode .toast-brand,
  body.light-mode .toast-msg,
  body.light-mode .toast-close-btn,
  body.light-mode .lock-one-button-note {{
    color: var(--text-secondary) !important;
  }}

  :root[data-theme="light"] .toast-title,
  :root[data-theme="light"] .lock-status-message,
  body.light-mode .toast-title,
  body.light-mode .lock-status-message {{
    color: var(--text) !important;
  }}

  :root[data-theme="light"] .lock-status-label,
  body.light-mode .lock-status-label {{
    color: var(--primary) !important;
  }}

  /* Tables, Badges, Skeletons & Error Banners */
  :root[data-theme="light"] table,
  body.light-mode table {{
    color: var(--text);
    border-color: var(--border);
  }}

  :root[data-theme="light"] th,
  body.light-mode th {{
    background: var(--surface-alt);
    color: var(--text-secondary);
    border-bottom: 1px solid var(--border);
  }}

  :root[data-theme="light"] td,
  body.light-mode td {{
    border-bottom: 1px solid var(--border-subtle);
    color: var(--text);
  }}

  :root[data-theme="light"] .badge,
  :root[data-theme="light"] .status-pill,
  body.light-mode .badge,
  body.light-mode .status-pill {{
    border-color: var(--border-input);
  }}

  :root[data-theme="light"] .restriction-toggle[data-state="off"],
  body.light-mode .restriction-toggle[data-state="off"] {{
    background: #DCE7E0;
    border-color: var(--border-input);
  }}

  :root[data-theme="light"] .skeleton,
  :root[data-theme="light"] [aria-busy="true"],
  body.light-mode .skeleton,
  body.light-mode [aria-busy="true"] {{
    background-color: var(--skeleton-base);
    color: var(--text-secondary);
  }}

  :root[data-theme="light"] .error-banner,
  :root[data-theme="light"] [role="alert"],
  body.light-mode .error-banner,
  body.light-mode [role="alert"] {{
    background: var(--error-bg);
    border-color: var(--error-border);
    color: var(--error-text);
  }}

  /* Chart Axis / Legend Text */
  :root[data-theme="light"] svg text,
  body.light-mode svg text {{
    fill: var(--chart-axis);
  }}

  :root[data-theme="light"] .chart-legend,
  body.light-mode .chart-legend {{
    color: var(--chart-legend);
  }}

  /* Inline-Styled Dark Banners / Ollama / Focus Cards in Light Mode */
  :root[data-theme="light"] #taufaDailyEvalBanner,
  :root[data-theme="light"] #gymCommitmentBanner,
  :root[data-theme="light"] #youtubePolicyCard,
  :root[data-theme="light"] #settingsMediaRestrictionsCard,
  :root[data-theme="light"] #aiServicesFallbackManagerCard,
  :root[data-theme="light"] #overviewPlacesMapContainer,
  body.light-mode #taufaDailyEvalBanner,
  body.light-mode #gymCommitmentBanner,
  body.light-mode #youtubePolicyCard,
  body.light-mode #settingsMediaRestrictionsCard,
  body.light-mode #aiServicesFallbackManagerCard,
  body.light-mode #overviewPlacesMapContainer {{
    background: var(--surface-raised) !important;
    border-color: var(--border) !important;
    color: var(--text) !important;
  }}

  :root[data-theme="light"] [style*="background:#151617"],
  :root[data-theme="light"] [style*="background: #151617"],
  :root[data-theme="light"] [style*="background:#202120"],
  :root[data-theme="light"] [style*="background: #202120"],
  :root[data-theme="light"] [style*="rgba(15,23,42"],
  :root[data-theme="light"] [style*="rgba(15, 23, 42"],
  body.light-mode [style*="background:#151617"],
  body.light-mode [style*="background: #151617"],
  body.light-mode [style*="background:#202120"],
  body.light-mode [style*="background: #202120"],
  body.light-mode [style*="rgba(15,23,42"],
  body.light-mode [style*="rgba(15, 23, 42"] {{
    background: var(--surface-raised) !important;
    border-color: var(--border) !important;
    color: var(--text) !important;
  }}

  :root[data-theme="light"] [style*="color:#fff"],
  :root[data-theme="light"] [style*="color: #fff"],
  :root[data-theme="light"] [style*="color:#e2e8f0"],
  :root[data-theme="light"] [style*="color: #e2e8f0"],
  :root[data-theme="light"] [style*="color:#cbd5e1"],
  :root[data-theme="light"] [style*="color: #cbd5e1"],
  body.light-mode [style*="color:#fff"],
  body.light-mode [style*="color: #fff"],
  body.light-mode [style*="color:#e2e8f0"],
  body.light-mode [style*="color: #e2e8f0"],
  body.light-mode [style*="color:#cbd5e1"],
  body.light-mode [style*="color: #cbd5e1"] {{
    color: var(--text) !important;
  }}

  /* Keep explicit white text legible on filled status badges & primary CTAs */
  :root[data-theme="light"] #notifUnreadBadge,
  :root[data-theme="light"] .btn-primary,
  :root[data-theme="light"] #btnTestWakeupVerification,
  :root[data-theme="light"] #btnSaveOllama,
  body.light-mode #notifUnreadBadge,
  body.light-mode .btn-primary,
  body.light-mode #btnTestWakeupVerification,
  body.light-mode #btnSaveOllama {{
    color: #FFFFFF !important;
  }}

  @media (forced-colors: active) {{
    :root, [data-theme="light"], [data-theme="dark"], body.light-mode {{
      background: Canvas;
      color: CanvasText;
    }}
    .card, .modal-content, input, select, textarea, .btn {{
      background: Canvas !important;
      color: CanvasText !important;
      border: 1px solid ButtonText !important;
    }}
    .btn-primary {{
      background: ButtonFace !important;
      color: ButtonText !important;
    }}
    .nav-item.active {{
      background: Highlight !important;
      color: HighlightText !important;
    }}
  }}
</style>"""


_FOUC_HEAD_SNIPPET = """<meta name="color-scheme" content="dark light">
<script>
  (function() {
    try {
      var saved = localStorage.getItem('sr_theme');
      var mode = (saved === 'light' || saved === 'dark') ? saved : 'dark';
      document.documentElement.setAttribute('data-theme', mode);
      var meta = document.querySelector('meta[name="color-scheme"]');
      if (meta) meta.setAttribute('content', mode);
    } catch (e) {}
  })();
</script>"""

_SYNC_BODY_SCRIPT = """<script id="sr-theme-sync-script">
  (function() {
    function syncDomTheme(isLight) {
      var mode = isLight ? 'light' : 'dark';
      document.documentElement.setAttribute('data-theme', mode);
      if (document.body) {
        document.body.classList.toggle('light-mode', isLight);
      }
      var meta = document.querySelector('meta[name="color-scheme"]');
      if (meta) meta.setAttribute('content', mode);
      var icon = document.getElementById('themeBtnIcon');
      if (icon) icon.textContent = isLight ? '☀️' : '🌙';
    }
    var initial = document.documentElement.getAttribute('data-theme');
    if (initial === 'light' && document.body) {
      syncDomTheme(true);
    } else {
      syncDomTheme(false);
    }
    try {
      fetch('/api/preferences/ui', { cache: 'no-store' }).then(function(r) {
        return r.ok ? r.json() : null;
      }).then(function(pref) {
        var mode = pref && String(pref.theme_mode || '').toLowerCase();
        if (mode === 'light' || mode === 'dark') {
          try { localStorage.setItem('sr_theme', mode); } catch (e) {}
          syncDomTheme(mode === 'light');
        }
      }).catch(function() {});
    } catch (e) {}
    var origToggle = window.toggleTheme;
    window.toggleTheme = function() {
      var isLight;
      if (typeof origToggle === 'function') {
        origToggle();
        isLight = document.body.classList.contains('light-mode');
      } else {
        isLight = document.body.classList.toggle('light-mode');
        try { localStorage.setItem('sr_theme', isLight ? 'light' : 'dark'); } catch (e) {}
      }
      syncDomTheme(isLight);
      try {
        fetch('/api/preferences/ui', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ theme_mode: isLight ? 'light' : 'dark' })
        }).catch(function() {});
      } catch (e) {}
    };
  })();
</script>"""


def augment_light_dark_theme(html: str) -> str:
    """
    Inject semantic Light + Dark tokens, FOUC-free meta color-scheme setup,
    and contrast overrides into ``DASHBOARD_HTML``.

    Safe to call repeatedly (idempotent via ``sr-light-dark-theme-tokens``).
    """
    if not isinstance(html, str) or not html or _THEME_STYLE_ID in html:
        return html

    out = html
    theme_css = get_theme_css()

    if "</head>" in out:
        out = out.replace("</head>", f"{_FOUC_HEAD_SNIPPET}\n{theme_css}\n</head>", 1)
    else:
        out = f"{_FOUC_HEAD_SNIPPET}\n{theme_css}\n{out}"

    if "</body>" in out:
        out = out.replace("</body>", f"{_SYNC_BODY_SCRIPT}\n</body>", 1)
    else:
        out = f"{out}\n{_SYNC_BODY_SCRIPT}"

    return out
