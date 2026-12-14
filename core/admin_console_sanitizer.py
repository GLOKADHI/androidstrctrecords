"""
Sanitizer removing the embedded Admin Console navigation and panels from the
normal user-facing Windows EXE / Web dashboard (`core/ui_dashboard.py`),
replacing any direct admin entry point with a clear notice directing authorized
administrators to the standalone StrictRecords Admin Console web app.
"""

from __future__ import annotations

import re

_SANITIZER_STYLE_ID = "sr-separated-admin-style"
_SANITIZER_NOTICE_ID = "sr-separated-admin-notice"

_ROUTE_BTN_RE = re.compile(
    r'<button[^>]*data-route-id="admin"[^>]*>.*?</button>',
    re.IGNORECASE | re.DOTALL,
)

_PAGE_ADMIN_SECTION_RE = re.compile(
    r'<!--\s*ADMIN CONSOLE\s*-->\s*<section\s+class="app-page"\s+id="page-admin">.*?</section>',
    re.IGNORECASE | re.DOTALL,
)


def _separated_admin_section_html() -> str:
    return f"""<!-- ADMIN CONSOLE (SEPARATED STANDALONE WEB APP) -->
      <section class="app-page" id="page-admin">
        <div id="{_SANITIZER_NOTICE_ID}" class="card" style="padding:24px; max-width:720px; margin:24px auto; border:1px solid var(--border); background:var(--surface);">
          <div style="display:flex; align-items:center; gap:10px; margin-bottom:10px;">
            <h2 style="font-size:1.35rem; font-weight:800; color:var(--text-primary, var(--text)); margin:0;">
              Standalone Admin Console Required
            </h2>
            <span class="badge" style="background:var(--gold-soft); color:var(--gold); border:1px solid var(--gold); font-size:0.72rem;">
              SEPARATED PORTAL
            </span>
          </div>
          <p style="color:var(--text-secondary); line-height:1.55; margin:0 0 14px 0;">
            The StrictRecords Admin Console has been separated from normal user-facing dashboards to enforce
            Firebase Authentication and strict server-side administrator custom claims (401/403).
          </p>
          <p style="color:var(--text-secondary); line-height:1.55; margin:0 0 16px 0;">
            Authorized administrators should sign in via the standalone Admin Console web repository
            (<code>strictrecords-admin-console</code>) with an administrator Firebase account.
          </p>
          <button type="button" class="btn btn-primary btn-sm" onclick="navAppPage('home')">
            Return to User Dashboard
          </button>
        </div>
      </section>"""


def strip_embedded_admin_console(html: str) -> str:
    """
    Removes embedded Admin Console sidebar navigation buttons and embedded admin panels
    from `DASHBOARD_HTML` so normal users never see or invoke the embedded admin console.
    Idempotent across repeated calls.
    """
    if not html:
        return html

    cleaned = _ROUTE_BTN_RE.sub("", html)

    if _PAGE_ADMIN_SECTION_RE.search(cleaned):
        cleaned = _PAGE_ADMIN_SECTION_RE.sub(_separated_admin_section_html(), cleaned, count=1)
    elif _SANITIZER_NOTICE_ID not in cleaned and "</main>" in cleaned:
        cleaned = cleaned.replace("</main>", f"{_separated_admin_section_html()}\n</main>", 1)

    if _SANITIZER_STYLE_ID not in cleaned:
        style_tag = f"""<style id="{_SANITIZER_STYLE_ID}">
  [data-route-id="admin"],
  #nav-item-admin,
  #adminKeyCard,
  #btnAdminReschedule {{
    display: none !important;
  }}
</style>"""
        if "</head>" in cleaned:
            cleaned = cleaned.replace("</head>", f"{style_tag}\n</head>", 1)
        else:
            cleaned = style_tag + "\n" + cleaned

    return cleaned
