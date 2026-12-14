"""Compact marketplace-inspired shell for the existing StrictRoutines UI.

This module only reorganizes existing dashboard nodes and adds navigation
surfaces. Existing page IDs, controls, API calls, and account state stay intact.
"""

from __future__ import annotations


CSS = r"""
<style id="compact-marketplace-ui-styles">
  :root {
    --ui-graphite: #101412;
    --ui-surface: #171D19;
    --ui-surface-raised: #222C25;
    --ui-emerald: #39B978;
    --ui-emerald-deep: #218B58;
    --ui-copy: #F1F4F1;
    --ui-muted: #A7B0A8;
    --ui-border: #303B32;
  }
  body:not(.light-mode) {
    --bg:#101412;
    --background:#101412;
    --surface:#171D19;
    --surface-raised:#222C25;
    --surface-alt:#1C241F;
    --surface-hover:#222C25;
    --border:#303B32;
    --border-subtle:#263029;
    --border-hover:#465349;
    --border-focus:rgba(57,185,120,.52);
    --primary:#39B978;
    --primary-hover:#218B58;
    --primary-soft:rgba(57,185,120,.11);
    --primary-glow:rgba(57,185,120,.12);
    --warning:#E7B456;
    --danger:#DB6666;
    --red:#DB6666;
    --gold:#E7B456;
    --accent:#39B978;
    --accent-mint:#39B978;
    --green:#36B878;
    --green-soft:rgba(54,184,120,.11);
    --text:#F1F4F1;
    --text-primary:#F1F4F1;
    --text-secondary:#A7B0A8;
    --text-muted:#89948B;
    background:#101412;
  }
  body { font-family:"Segoe UI Variable","Segoe UI",-apple-system,BlinkMacSystemFont,sans-serif; }
  .pc-topbar {
    position:relative; z-index:210; height:56px; min-height:56px; justify-content:flex-start; gap:10px;
    padding:0 clamp(12px,1.6vw,22px); border-color:var(--border);
    background:var(--surface); backdrop-filter:none; box-shadow:none;
  }
  .app-shell { display:grid!important; grid-template-columns:218px minmax(0,1fr)!important; height:calc(100dvh - 56px)!important; min-width:0; width:100%; overflow:hidden; }
  .app-sidebar,#mainSidebar { display:flex!important; width:auto!important; min-width:0; min-height:0; height:100%; flex-direction:column; justify-content:space-between; padding:12px 10px; overflow:hidden; border-right:1px solid var(--border); background:var(--surface); }
  .sidebar-main { display:flex; flex:1 1 auto; min-height:0; flex-direction:column; gap:12px; }
  .sidebar-brand,.primary-section-nav { display:none!important; }
  .sidebar-route-groups { display:block; flex:1 1 auto; min-height:0; overflow-y:auto; padding:3px 0; }
  .secondary-route-heading { padding:4px 9px 7px; color:var(--text-muted); font-size:.62rem; font-weight:700; letter-spacing:.08em; }
  .secondary-route-item { min-height:34px; margin:2px 0; padding:6px 9px; border-radius:7px; color:var(--text-secondary); font-size:.78rem; font-weight:500; }
  .secondary-route-item.is-active { color:var(--text); background:var(--primary-soft); border-color:transparent; box-shadow:inset 2px 0 0 var(--primary); }
  .sidebar-bottom { flex:0 0 auto; gap:7px; margin-top:10px; padding-top:9px; border-color:var(--border); }
  .sidebar-bottom .app-status-row { display:none!important; }
  .profile-chip { border-radius:8px; background:var(--surface-alt); }
  .app-main { min-width:0; min-height:0; overflow-y:auto; padding:14px clamp(14px,1.6vw,22px)!important; background:var(--bg); }
  .content-container { width:min(100%,1380px); max-width:1380px; margin-inline:auto; }
  .tablet-sidebar-toggle { display:none!important; }
  .brand-group { flex:0 0 auto; min-width:max-content; }
  .brand-icon { color:var(--primary); border:1px solid var(--border); background:var(--primary-soft); box-shadow:none; }
  .brand-title { font-family:inherit; font-size:.88rem; font-weight:700; letter-spacing:0; }
  .compact-main-nav { order:2; display:flex; align-items:center; gap:2px; flex:0 0 auto; padding:2px; border:0; border-radius:8px; background:transparent; -webkit-app-region:no-drag; app-region:no-drag; }
  .compact-main-nav button { display:flex; align-items:center; gap:6px; min-height:34px; padding:0 11px; border:1px solid transparent; border-radius:7px; color:var(--text-secondary); background:transparent; font-family:inherit; font-size:.78rem; line-height:1; font-weight:600; cursor:pointer; white-space:nowrap; transition:background-color 140ms ease,color 140ms ease,border-color 140ms ease; }
  .compact-main-nav button:hover { color:var(--text); background:var(--surface-hover); }
  .compact-main-nav button.is-active { color:var(--text); border-color:transparent; background:var(--primary-soft); box-shadow:inset 0 -2px 0 var(--primary); }
  .compact-main-nav .compact-nav-icon { font-size:.94rem; line-height:1; }
  .global-search { order:3; flex:1 1 210px; max-width:300px; min-width:125px; -webkit-app-region:no-drag; app-region:no-drag; }
  .topbar-center-status { order:4; display:flex; flex:0 1 auto; align-items:center; gap:5px; min-width:0; white-space:nowrap; }
  .topbar-center-status > .status-pill:first-child { display:none!important; }
  .topbar-center-status > .header-device-status { display:none!important; }
  .header-device-status { display:grid; gap:7px; min-width:210px; }
  .header-device-status .status-pill { justify-content:flex-start; padding:6px 8px; font-size:.68rem; }
  .topbar-right-controls { order:5; margin-left:auto; flex:0 0 auto; gap:5px; -webkit-app-region:no-drag; app-region:no-drag; }
  #strictbotOpenButton { display:flex!important; }
  .device-connection-popover { position:relative; flex:none; -webkit-app-region:no-drag; app-region:no-drag; }
  .device-connection-popover > summary { display:flex; align-items:center; gap:7px; min-height:34px; padding:0 10px; border:1px solid var(--border); border-radius:8px; color:var(--text-secondary); background:var(--surface-raised); font-size:.72rem; font-weight:650; cursor:pointer; list-style:none; white-space:nowrap; }
  .device-connection-popover > summary::-webkit-details-marker { display:none; }
  .device-connection-popover > summary:hover,.device-connection-popover[open] > summary { color:var(--text); border-color:var(--border-hover); }
  .device-connection-dot { width:7px; height:7px; flex:none; border-radius:50%; background:var(--text-muted); }
  .device-connection-dot[data-state="connected"] { background:var(--primary); box-shadow:0 0 0 3px var(--primary-soft); }
  .device-connection-dot[data-state="offline"] { background:var(--warning); }
  .device-connection-popover-panel { position:absolute; z-index:260; top:calc(100% + 8px); right:0; width:min(290px,calc(100vw - 24px)); padding:12px; border:1px solid var(--border); border-radius:10px; background:var(--surface-raised); box-shadow:0 18px 44px #0008; }
  .device-connection-popover-panel > strong { display:block; margin:0 0 9px; font-size:.76rem; }
  .compact-profile-wrap { position:relative; margin-left:2px; -webkit-app-region:no-drag; app-region:no-drag; }
  .compact-profile-button { display:flex; align-items:center; gap:7px; min-height:34px; padding:3px 9px 3px 4px; border:1px solid var(--border); border-radius:999px; color:var(--text); background:var(--surface-raised); font-family:inherit; font-size:.7rem; line-height:1; font-weight:600; cursor:pointer; }
  .compact-profile-avatar { display:grid; place-items:center; flex:none; width:26px; height:26px; border:1px solid var(--border-focus); border-radius:50%; color:var(--primary); background:var(--primary-soft); font-size:.65rem; font-weight:800; }
  .compact-profile-button .compact-profile-chevron { color:var(--text-muted); font-size:.62rem; }
  .compact-profile-menu { position:absolute; z-index:260; top:calc(100% + 8px); right:0; width:min(270px,calc(100vw - 24px)); padding:8px; border:1px solid var(--border); border-radius:13px; color:var(--text); background:var(--surface-raised); box-shadow:0 18px 44px #0008; }
  .compact-profile-menu[hidden] { display:none!important; }
  .compact-profile-identity { padding:10px 11px 12px; border-bottom:1px solid var(--border); }
  .compact-profile-identity strong,.compact-profile-identity small { display:block; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
  .compact-profile-identity strong { font-size:.78rem; }
  .compact-profile-identity small { margin-top:3px; color:var(--text-secondary); font-size:.67rem; }
  .compact-profile-menu button { width:100%; margin-top:4px; padding:9px 10px; border:0; border-radius:8px; color:var(--text); background:transparent; text-align:left; font-family:inherit; font-size:.74rem; line-height:1.3; font-weight:600; cursor:pointer; }
  .compact-profile-menu button:hover { color:var(--primary); background:var(--surface-hover); }
  #strictbotOpenButton[aria-expanded="true"] { color:var(--primary); border-color:var(--border-focus); background:var(--primary-soft); }
  .home-command-overview { display:grid; grid-template-columns:minmax(0,1fr); grid-template-areas:"welcome" "next"; align-items:stretch; gap:9px; margin:0 0 10px; }
  .home-welcome-panel { grid-area:welcome; display:flex; flex-direction:column; justify-content:center; min-width:0; margin:0!important; padding:11px 14px; border:1px solid var(--border); border-radius:8px; background:var(--surface); }
  .home-welcome-panel h1,.home-welcome-panel h2 { margin:0; font-size:clamp(1.05rem,1.7vw,1.38rem)!important; letter-spacing:-.025em; }
  #page-dashboard #headerStatusPills { display:none!important; }
  .home-command-overview > #hourlyDashboardBanner { grid-area:next; min-width:0; margin:0!important; padding:10px 12px!important; border-color:var(--border)!important; border-radius:8px!important; background:var(--surface)!important; box-shadow:none!important; }
  .home-points-summary { align-self:stretch; min-width:0; min-height:122px; margin:0!important; padding:12px!important; border:1px solid var(--border)!important; border-radius:8px!important; background:var(--surface)!important; box-shadow:none!important; }
  .home-dashboard-metrics { grid-template-columns:repeat(3,minmax(0,1fr)); gap:8px; margin:0 0 10px; }
  .home-dashboard-metrics > .card { min-width:0; min-height:122px; margin:0!important; padding:11px 12px; border-color:var(--border); border-radius:8px; background:var(--surface); box-shadow:none; }
  .home-dashboard-metrics > .home-points-summary { display:flex!important; flex-direction:column; justify-content:space-between; align-items:stretch; gap:8px; }
  .home-points-main { min-width:0; }
  .home-points-number strong { font-size:1.65rem!important; }
  .home-points-summary[data-state="unverified"] .home-points-number strong { font-size:.92rem!important; letter-spacing:0; }
  .home-points-eyebrow #homePointsVerification { color:var(--text-secondary); }
  .home-points-summary[data-state="unverified"] .home-points-eyebrow #homePointsVerification { color:var(--warning); }
  #gradeBadge[data-score-state="pending"],#gradeBadge[data-score-state="calculating"] { color:var(--text-secondary)!important; border-color:var(--border)!important; background:var(--surface-alt)!important; }
  #gradeBadge[data-score-state="failed"] { color:var(--warning)!important; border-color:rgba(231,180,86,.42)!important; background:rgba(231,180,86,.1)!important; }
  #gradeBadge[data-score-state="available"][data-grade="F"] { color:var(--danger)!important; border-color:rgba(219,102,102,.42)!important; background:rgba(219,102,102,.1)!important; }
  .home-points-metrics { gap:7px!important; }
  .home-points-summary > .btn { align-self:flex-start; }
  #dashboardScoreCard .score-card-body { gap:12px; }
  #dashboardScoreCard .score-ring-wrap { width:72px; height:72px; }
  #dashboardScoreCard .score-ring-wrap svg { width:72px; height:72px; }
  .restriction-overview { gap:7px; margin:3px 0 8px; }
  .restriction-overview-tile { padding:8px 9px; }
  .marketplace-catalogue { margin:12px 0; }
  .marketplace-catalogue-heading { display:flex; align-items:flex-end; justify-content:space-between; gap:10px; margin-bottom:7px; }
  .marketplace-catalogue-heading h2 { margin:0; color:var(--text); font-size:.98rem; font-weight:800; }
  .marketplace-catalogue-heading p { margin:3px 0 0; color:var(--text-secondary); font-size:.68rem; }
  .marketplace-feature-grid { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:8px; }
  .marketplace-feature-card { display:grid; grid-template-columns:32px minmax(0,1fr) 14px; align-items:center; gap:8px; min-width:0; min-height:56px; padding:8px 9px; border:1px solid var(--border); border-radius:7px; color:var(--text); background:var(--surface); text-align:left; cursor:pointer; transition:border-color 150ms ease,background-color 150ms ease; }
  .marketplace-feature-card:hover { border-color:var(--border-hover); background:var(--surface-alt); }
  .marketplace-feature-icon { display:grid; place-items:center; width:29px; height:29px; border:1px solid var(--border); border-radius:6px; color:var(--primary); background:var(--surface-raised); font-size:.9rem; }
  .marketplace-feature-copy { min-width:0; }
  .marketplace-feature-copy strong,.marketplace-feature-copy small { display:block; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
  .marketplace-feature-copy strong { font-size:.76rem; font-weight:750; }
  .marketplace-feature-copy small { margin-top:4px; color:var(--text-secondary); font-size:.69rem; }
  .marketplace-feature-arrow { color:var(--text-muted); font-size:.86rem; }
  .home-more-details { margin:10px 0 18px; border:1px solid var(--border); border-radius:8px; background:var(--surface); }
  .home-more-details > summary { display:flex; align-items:center; justify-content:space-between; min-height:39px; padding:0 12px; color:var(--text); font-size:.74rem; font-weight:750; cursor:pointer; list-style:none; }
  .home-more-details > summary::-webkit-details-marker { display:none; }
  .home-more-details > summary::after { content:'Expand  +'; color:var(--text-secondary); font-size:.68rem; font-weight:650; }
  .home-more-details[open] > summary::after { content:'Collapse  −'; }
  .home-more-content { display:grid; gap:9px; padding:0 10px 10px; }
  .home-more-content > * { min-width:0; }
  .home-activity-card { margin-top:14px!important; }
  .home-workspace-grid { display:grid; grid-template-columns:minmax(0,1.1fr) minmax(300px,.9fr); align-items:stretch; gap:10px; min-width:0; margin:10px 0 12px; }
  .home-next-steps { min-width:0; margin:0!important; padding:12px!important; border:1px solid var(--border); border-radius:8px; background:var(--surface); box-shadow:none; }
  .home-tasks-heading { display:flex!important; align-items:center; justify-content:space-between; gap:8px; margin:0 0 9px!important; }
  .home-tasks-heading h3 { margin:0; color:var(--text); font-size:.91rem!important; font-weight:760!important; letter-spacing:-.015em!important; text-transform:none!important; }
  .home-tasks-heading > span { color:var(--text-muted)!important; font-size:.66rem!important; }
  .home-quick-actions { display:flex; flex-wrap:wrap; gap:6px; margin:0 0 10px; }
  .home-quick-action { display:inline-flex; align-items:center; gap:6px; min-height:30px; padding:5px 9px; border:1px solid var(--border); border-radius:8px; color:var(--text-secondary); background:var(--surface-raised); font-family:inherit; font-size:.68rem; line-height:1.2; font-weight:600; cursor:pointer; }
  .home-quick-action:hover,.home-quick-action:focus-visible { color:var(--primary); border-color:var(--border-focus); outline:none; }
  .home-next-steps .tasks-compact-grid { grid-template-columns:repeat(2,minmax(0,1fr)); gap:7px; margin:0; }
  .home-next-steps .task-card { min-height:116px; padding:9px 10px; border-radius:9px; }
  .home-next-steps .task-card:hover { border-color:var(--border-focus); transform:translateY(-1px); }
  .home-next-steps .task-title { font-size:.75rem; }
  .home-next-steps .task-target,.home-next-steps .task-info-line { font-size:.65rem; }
  .home-next-steps .task-card .btn { min-height:29px; padding:5px 8px; font-size:.68rem; }
  .home-workspace-grid > .home-activity-card { min-width:0; height:100%; margin:0!important; padding:12px!important; border-radius:8px; }
  .home-activity-card .home-activity-heading { margin-bottom:7px; }
  .home-activity-card .home-activity-list { gap:5px; }
  .home-activity-card .home-activity-item { grid-template-columns:28px minmax(0,1fr) auto auto; gap:8px; padding:7px 8px; }
  .home-activity-icon[data-kind="gain"] { color:var(--primary); background:var(--primary-soft); }
  .home-activity-icon[data-kind="deduction"] { color:var(--danger); background:rgba(219,102,102,.12); }
  .home-activity-icon[data-kind="pending"] { color:var(--warning); background:rgba(231,180,86,.12); }
  .home-activity-delta { min-width:62px; color:var(--text-secondary); font-size:.67rem; font-weight:750; text-align:right; white-space:nowrap; }
  .home-activity-delta[data-kind="gain"] { color:var(--primary); }
  .home-activity-delta[data-kind="deduction"] { color:var(--danger); }
  .home-activity-delta[data-kind="pending"] { color:var(--warning); }
  .home-more-details { margin-top:9px; }
  .focus-feature-catalogue { margin:0 0 16px; }
  .focus-feature-grid { display:grid; grid-template-columns:repeat(5,minmax(0,1fr)); gap:8px; }
  .focus-feature-grid .marketplace-feature-card { min-height:64px; }
  .focus-feature-grid .marketplace-feature-copy small { white-space:normal; line-height:1.35; }
  .focus-feature-grid .marketplace-feature-card:first-child { border-color:var(--border-focus); background:var(--surface); }
  .focus-existing-header { margin-bottom:12px!important; }
  .focus-existing-header h1 { font-size:1.28rem!important; }
  #page-focus .focus-existing-header + .focus-feature-catalogue + div { margin-bottom:12px!important; padding:16px!important; border:1px solid var(--border)!important; border-radius:8px!important; background:var(--surface)!important; box-shadow:none!important; }
  #page-focus .focus-existing-header + .focus-feature-catalogue + div #focusCenterCountdown { font-size:clamp(2.1rem,4vw,3rem)!important; color:var(--primary)!important; }
  #page-focus [style*="background:#151617"],#page-focus [style*="background: #151617"],#page-focus [style*="background:#202120"],#page-focus [style*="background: #202120"] { background:var(--surface-raised)!important; }
  #page-focus [style*="#303236"] { border-color:var(--border)!important; }
  #page-focus [style*="#8b5cf6"],#page-focus [style*="#8B5CF6"],#page-focus [style*="#6366f1"],#page-focus [style*="#6366F1"] { color:var(--primary)!important; }
  #page-focus [style*="linear-gradient(90deg, #6366f1"] { background:var(--primary)!important; }
  .settings-page-intro { grid-column:1/-1; margin:0 0 12px; padding:13px 16px; border:1px solid var(--border); border-radius:8px; background:var(--surface); }
  .settings-page-intro > * { max-width:100%; }
  .settings-page-heading { display:flex; justify-content:space-between; align-items:flex-end; gap:12px; margin:0 0 12px; }
  .settings-page-heading h1 { margin:0; color:var(--text); font-size:1.3rem; letter-spacing:-.025em; }
  .settings-page-heading p { margin:4px 0 0; color:var(--text-secondary); font-size:.7rem; }
  .settings-workspace { display:grid; grid-template-columns:176px minmax(0,1fr); align-items:start; gap:11px; }
  .settings-category-nav { position:sticky; top:8px; display:grid; gap:9px; padding:8px; border:1px solid var(--border); border-radius:8px; background:var(--surface); }
  .settings-category-group { display:grid; gap:3px; }
  .settings-category-group h2 { margin:0 0 3px; padding:0 8px; color:var(--text-muted); font-size:.57rem; font-weight:850; letter-spacing:.12em; text-transform:uppercase; }
  .settings-category-button { display:flex; align-items:center; gap:8px; width:100%; min-height:35px; padding:6px 8px; border:1px solid transparent; border-radius:8px; color:var(--text-secondary); background:transparent; text-align:left; font-family:inherit; font-size:.68rem; line-height:1.35; font-weight:600; cursor:pointer; }
  .settings-category-button:hover { color:var(--text); background:var(--surface-hover); }
  .settings-category-button[aria-current="page"] { color:var(--primary); border-color:var(--border-focus); background:var(--primary-soft); }
  .settings-category-button > span:first-child { width:17px; flex:none; text-align:center; }
  .settings-main { min-width:0; }
  .settings-category-title { display:flex; justify-content:space-between; align-items:center; gap:12px; margin:0 0 10px; padding:2px 2px 9px; border-bottom:1px solid var(--border); }
  .settings-category-title h2 { margin:0; color:var(--text); font-size:.95rem; }
  .settings-category-title p { margin:4px 0 0; color:var(--text-secondary); font-size:.68rem; line-height:1.45; }
  .settings-category-shortcut { flex:none; min-height:32px; padding:6px 10px; border:1px solid var(--border); border-radius:8px; color:var(--text); background:var(--surface-raised); font:inherit; font-size:.67rem; font-weight:700; cursor:pointer; }
  .settings-category-shortcut:hover { border-color:var(--border-focus); color:var(--primary); }
  .settings-quick-shortcuts .settings-shortcut-actions { display:flex; flex-wrap:wrap; gap:8px; margin-top:10px; }
  .settings-quick-shortcuts .settings-shortcut-actions button { min-height:34px; }
  .settings-category-content { display:grid; gap:8px; min-width:0; }
  .settings-category-content > .card { width:100%; min-width:0; margin:0!important; padding:10px 12px; border-color:var(--border); border-radius:8px; background:var(--surface); box-shadow:none; }
  .settings-category-content > [hidden] { display:none!important; }
  .home-dashboard-metrics { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(100%,260px),1fr)); gap:9px; margin:0 0 12px; }
  .home-dashboard-metrics > .card { min-width:0; margin:0!important; padding:11px 12px; border-color:var(--border); border-radius:8px; background:var(--surface); }
  #page-settings .card-header { margin-bottom:9px; }
  #page-settings .card-title { font-size:.83rem; }
  .settings-category-content :is(input,select,textarea) { max-width:100%; }
  .mobile-primary-nav { z-index:150; }
  .app-page .card { border-color:var(--border); border-radius:8px; box-shadow:none; }
  .mobile-route-nav { display:none!important; }
  .mobile-route-nav::-webkit-scrollbar { display:none; }
  .mobile-route-item { min-height:28px; flex:none; padding:5px 9px; border:1px solid transparent; border-radius:7px; color:var(--text-secondary); background:transparent; font-family:inherit; font-size:.7rem; white-space:nowrap; cursor:pointer; }
  .mobile-route-item:hover,.mobile-route-item.is-active { color:var(--primary); border-color:var(--border-focus); background:var(--primary-soft); }
  .home-system-status { margin:0 0 10px; }
  .home-system-status-heading { margin:0 0 7px; color:var(--text); font-size:.91rem; font-weight:650; }
  .home-system-status-grid { display:grid; grid-template-columns:repeat(4,minmax(0,1fr)); gap:8px; }
  .system-status-card { display:flex; min-width:0; min-height:108px; flex-direction:column; align-items:stretch; padding:10px 11px; border:1px solid var(--border); border-radius:8px; color:var(--text); background:var(--surface); text-align:left; cursor:pointer; }
  .system-status-card:hover,.system-status-card:focus-visible { border-color:var(--border-hover); background:var(--surface-alt); outline:none; }
  .system-status-card-top { display:flex; align-items:center; justify-content:space-between; gap:7px; }
  .system-status-card-title { min-width:0; overflow:hidden; color:var(--text-secondary); font-size:.73rem; font-weight:600; text-overflow:ellipsis; white-space:nowrap; }
  .system-status-value { flex:none; padding:2px 6px; border:1px solid var(--border); border-radius:5px; color:var(--text-secondary); font-size:.62rem; font-weight:650; white-space:nowrap; }
  .system-status-value[data-state="healthy"] { color:#36B878; border-color:rgba(54,184,120,.32); background:rgba(54,184,120,.08); }
  .system-status-value[data-state="warning"] { color:#E7B456; border-color:rgba(231,180,86,.32); background:rgba(231,180,86,.08); }
  .system-status-value[data-state="error"] { color:#DB6666; border-color:rgba(219,102,102,.32); background:rgba(219,102,102,.08); }
  .system-status-description { display:-webkit-box; min-height:31px; margin:7px 0 5px; overflow:hidden; color:var(--text); font-size:.72rem; line-height:1.38; -webkit-box-orient:vertical; -webkit-line-clamp:2; }
  .system-status-foot { display:flex; align-items:center; justify-content:space-between; gap:5px; margin-top:auto; color:var(--text-muted); font-size:.61rem; }
  @media (max-width:1280px) {
    .pc-topbar { gap:8px; }
    .compact-main-nav button { padding-inline:9px; }
    .global-search { flex-basis:160px; max-width:210px; }
    .topbar-center-status { gap:4px; }
    .device-connection-popover > summary { min-height:32px; padding-inline:8px; }
    .device-connection-popover-panel { width:min(270px,calc(100vw - 20px)); }
  }
  @media (max-width:1020px) {
    .app-shell { grid-template-columns:202px minmax(0,1fr)!important; }
    .home-system-status-grid { grid-template-columns:repeat(2,minmax(0,1fr)); }
    .compact-main-nav button { gap:5px; padding-inline:8px; font-size:.71rem; }
    .compact-main-nav .compact-nav-icon { display:none; }
    .compact-profile-button > span:not(.compact-profile-avatar) { display:none; }
    .compact-profile-button { padding-right:4px; }
    .global-search { flex-basis:120px; max-width:150px; min-width:88px; }
    #clockPill { display:none!important; }
    .device-connection-popover > summary { font-size:.65rem; }
    .home-workspace-grid { grid-template-columns:minmax(0,1.05fr) minmax(290px,.95fr); }
    .marketplace-feature-grid { grid-template-columns:repeat(2,minmax(0,1fr)); }
    .focus-feature-grid { grid-template-columns:repeat(3,minmax(0,1fr)); }
    .settings-workspace { grid-template-columns:160px minmax(0,1fr); }
  }
  @media (max-width:820px) {
    .app-shell { grid-template-columns:184px minmax(0,1fr)!important; }
    .app-sidebar { padding-inline:8px; }
    .secondary-route-item { padding-inline:8px; font-size:.72rem; }
    .global-search { display:none!important; }
    .pc-topbar { gap:6px; }
    .topbar-right-controls { gap:3px; }
    #notifCenterBtn,#themeToggleBtn { min-width:30px; padding-inline:7px; }
    #notifCenterBtn > span:not(#notifUnreadBadge),#themeToggleBtn > span:not(#themeBtnIcon) { display:none!important; }
    .compact-profile-button { padding-inline:3px; }
    .compact-profile-button > span:not(.compact-profile-avatar) { display:none; }
    .home-workspace-grid { grid-template-columns:1fr; }
    .home-workspace-grid > .home-activity-card { height:auto; }
  }
  @media (max-width:720px) {
    .pc-topbar { height:54px; min-height:54px; gap:6px; padding-inline:9px; }
    .app-shell { display:flex!important; flex-direction:column; height:calc(100dvh - 54px)!important; grid-template-columns:minmax(0,1fr)!important; }
    .app-sidebar { display:none!important; }
    .compact-main-nav { display:none!important; }
    .mobile-route-nav { position:static!important; inset:auto!important; display:flex!important; flex:0 0 auto; align-items:center; gap:6px; width:100%; height:auto!important; min-height:36px; max-height:38px; margin:0 0 8px; padding:4px 2px; overflow-x:auto; overscroll-behavior-x:contain; border:0; border-bottom:1px solid var(--border); background:transparent; backdrop-filter:none; scrollbar-width:none; }
    .mobile-route-nav::-webkit-scrollbar { display:none; }
    .mobile-route-item { min-height:29px; padding:5px 9px; font-size:.69rem; }
    .mobile-primary-nav { position:fixed; z-index:220; left:0; right:0; bottom:0; display:grid!important; grid-template-columns:repeat(3,minmax(0,1fr)); padding:5px 10px max(5px,env(safe-area-inset-bottom)); border-top:1px solid var(--border); background:var(--surface); backdrop-filter:blur(16px); }
    .mobile-primary-item { min-height:40px; }
    .app-main { flex:1 1 auto; height:auto!important; min-height:0; overflow:auto; padding:12px 12px calc(72px + env(safe-area-inset-bottom))!important; }
    .topbar-center-status { display:none!important; }
    .global-search { order:3; flex:1 1 100px; min-width:70px; max-width:220px; }
    .brand-title { font-size:.76rem; }
    .brand-group { gap:5px; }
    .brand-icon { width:23px; }
    .topbar-right-controls { gap:3px; }
    .compact-main-nav { gap:1px; padding:2px; }
    .compact-main-nav button { gap:4px; min-height:31px; padding-inline:6px; font-size:.70rem; }
    .compact-profile-button { min-height:30px; padding:2px; }
    #strictbotOpenButton { min-width:30px; padding-inline:7px; }
    .home-command-overview { grid-template-columns:minmax(0,1fr); gap:7px; }
    .home-welcome-panel { padding:10px 11px; }
    .home-points-summary { grid-template-columns:1fr!important; gap:10px!important; padding:13px!important; }
    .home-points-summary > .btn { justify-self:start; }
    .home-dashboard-metrics { grid-template-columns:repeat(2,minmax(0,1fr)); }
    .home-system-status-grid { grid-template-columns:repeat(2,minmax(0,1fr)); }
    .home-next-steps .tasks-compact-grid { grid-template-columns:repeat(2,minmax(0,1fr)); }
    .marketplace-feature-grid { grid-template-columns:repeat(2,minmax(0,1fr)); gap:7px; }
    .marketplace-feature-card { grid-template-columns:30px minmax(0,1fr) 12px; gap:7px; min-height:60px; padding:8px; }
    .marketplace-feature-icon { width:29px; height:29px; border-radius:8px; }
    .marketplace-feature-copy strong { font-size:.73rem; }
    .marketplace-feature-copy small { font-size:.68rem; }
    .focus-feature-grid { grid-template-columns:repeat(2,minmax(0,1fr)); }
    .focus-feature-grid .marketplace-feature-card { min-height:70px; }
    .settings-page-heading h1 { font-size:1.15rem; }
    .settings-workspace { display:block; }
    .settings-category-nav { position:static; display:flex; gap:6px; overflow-x:auto; margin-bottom:9px; padding:6px; overscroll-behavior-x:contain; }
    .settings-category-group { display:flex; flex:none; gap:4px; }
    .settings-category-group h2 { display:none; }
    .settings-category-button { width:auto; min-height:34px; flex:none; white-space:nowrap; font-size:.7rem; }
    .settings-category-content > .card { padding:12px; }
  }
  @media (max-width:390px) {
    .brand-title { font-size:.7rem; }
    .focus-feature-grid { grid-template-columns:1fr; }
    .focus-feature-grid .marketplace-feature-card { min-height:58px; }
  }
  @media (max-width:640px) {
    .compact-main-nav { display:none!important; }
    .app-shell { display:flex!important; flex-direction:column; grid-template-columns:minmax(0,1fr)!important; }
    .mobile-route-nav { position:static!important; inset:auto!important; display:flex!important; flex:0 0 auto; align-items:center; gap:6px; width:100%; height:auto!important; min-height:36px; max-height:38px; margin:0 0 8px; padding:4px 2px; overflow-x:auto; overscroll-behavior-x:contain; border:0; border-bottom:1px solid var(--border); background:transparent; backdrop-filter:none; scrollbar-width:none; }
    .mobile-route-nav::-webkit-scrollbar { display:none; }
    .mobile-route-item { min-height:29px; padding:5px 9px; font-size:.69rem; }
    .app-main { flex:1 1 auto; height:auto!important; min-height:0; overflow:auto; padding:12px 12px calc(72px + env(safe-area-inset-bottom))!important; }
    .home-command-overview { grid-template-columns:1fr; grid-template-areas:"welcome" "next"; }
    .home-dashboard-metrics { grid-template-columns:1fr; }
  }
  @media (max-width:480px) {
    .marketplace-feature-grid,.focus-feature-grid { grid-template-columns:1fr; }
    .marketplace-feature-card { min-height:56px; }
    .compact-profile-wrap { display:none; }
    .global-search { flex:0 1 92px; min-width:62px; }
    .home-command-overview { gap:6px; }
    .home-next-steps .tasks-compact-grid { grid-template-columns:1fr; }
  }
  @media (max-width:390px) {
    .home-system-status-grid { grid-template-columns:1fr; }
  }
  @media (prefers-reduced-motion:reduce) {
    .compact-main-nav button,.marketplace-feature-card { transition:none!important; }
    .marketplace-feature-card:hover { transform:none; }
  }
</style>
"""


JS = r"""
<script id="compact-marketplace-ui-script">
(() => {
  if (window.__compactMarketplaceUiReady) return;
  window.__compactMarketplaceUiReady = true;

  const makeFeatureCard = ({icon,title,description,action,label}) => {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'marketplace-feature-card';
    button.setAttribute('aria-label', label || `${title}: ${description}`);
    button.addEventListener('click', action);
    const iconNode = document.createElement('span');
    iconNode.className = 'marketplace-feature-icon';
    iconNode.setAttribute('aria-hidden','true');
    iconNode.textContent = icon;
    const copy = document.createElement('span');
    copy.className = 'marketplace-feature-copy';
    const strong = document.createElement('strong'); strong.textContent = title;
    const small = document.createElement('small'); small.textContent = description;
    copy.append(strong,small);
    const arrow = document.createElement('span'); arrow.className='marketplace-feature-arrow'; arrow.setAttribute('aria-hidden','true'); arrow.textContent='→';
    button.append(iconNode,copy,arrow);
    return button;
  };

  function createHomeSystemStatus() {
    const section=document.createElement('section');
    section.className='home-system-status';
    section.setAttribute('aria-labelledby','homeSystemStatusTitle');
    const heading=document.createElement('h2');
    heading.id='homeSystemStatusTitle';
    heading.className='home-system-status-heading';
    heading.textContent='Protection overview';
    const grid=document.createElement('div');
    grid.className='home-system-status-grid';
    const definitions=[
      {key:'protection',title:'Windows protection',source:'#strictModeBadge',description:'Current restriction decision for configured targets.',route:()=>navAppPage('controls')},
      {key:'focus',title:'Focus session',source:'#focusCenterStatusBadge',description:'Current state from the focus-session monitor.',route:()=>switchPrimarySection('focus')},
      {key:'browser',title:'Browser monitoring',source:'#browserExtensionStatus',description:'Native browser monitor state from restriction telemetry.',route:()=>navAppPage('controls')},
      {key:'android',title:'Android connection',source:'#topbarAndroidText',description:'Companion connection state from the device monitor.',route:()=>navAppPage('devices')}
    ];
    const readers=[];
    definitions.forEach(item=>{
      const button=document.createElement('button');
      button.type='button';
      button.className='system-status-card';
      button.dataset.statusCard=item.key;
      button.setAttribute('aria-label',`${item.title}. Open details.`);
      button.addEventListener('click',item.route);
      const top=document.createElement('span'); top.className='system-status-card-top';
      const label=document.createElement('span'); label.className='system-status-card-title'; label.textContent=item.title;
      const value=document.createElement('span'); value.className='system-status-value'; value.dataset.state='unknown'; value.textContent='Checking';
      top.append(label,value);
      const description=document.createElement('span'); description.className='system-status-description'; description.textContent=item.description;
      const foot=document.createElement('span'); foot.className='system-status-foot';
      const observed=document.createElement('span'); observed.textContent='Awaiting status source';
      const action=document.createElement('span'); action.textContent='View →';
      foot.append(observed,action);
      button.append(top,description,foot);
      grid.appendChild(button);

      const source=document.querySelector(item.source);
      let sourceConfirmed=!!source && !(
        item.key==='focus' && /^IDLE$/i.test((source.textContent||'').trim()) ||
        item.key==='protection' && /^●?\s*LOCKED$/i.test((source.textContent||'').trim()) ||
        item.key==='android' && /checking/i.test(source.textContent||'')
      );
      const reader=()=>{
        let text='Unknown';
        let state='unknown';
        let detail=item.description;
        if(source){
          const raw=(source.innerText||source.textContent||'').replace(/\s+/g,' ').trim();
          if(!sourceConfirmed){
            text='Checking';
          } else if(item.key==='browser'){
            const sourceState=source.dataset.state||'unknown';
            state=sourceState==='connected'?'healthy':sourceState==='disconnected'?'warning':'unknown';
            text=sourceState==='connected'?'Connected':sourceState==='disconnected'?'Disconnected':'Unknown';
            const sourceCopy=source.querySelector('span:not([aria-hidden])');
            if(sourceCopy?.textContent?.trim()) detail=sourceCopy.textContent.trim();
          } else if(item.key==='android'){
            text=raw.replace(/^Android:\s*/i,'')||'Unknown';
            state=/online|connected|synced/i.test(text)?'healthy':/offline|disconnected/i.test(text)?'warning':'unknown';
          } else if(item.key==='focus'){
            text=raw.replace(/^.*?([A-Za-z ]+)$/,'$1').trim()||'Unknown';
            state=/active|running|completed/i.test(text)?'healthy':/paused|interrupted|error/i.test(text)?'warning':/^idle$/i.test(text)?'neutral':'unknown';
          } else {
            text=raw.replace(/^●\s*/,'')||'Unknown';
            state=/unknown|checking|waiting/i.test(text)?'unknown':/locked|restricted|active/i.test(text)?'healthy':/error|failed/i.test(text)?'error':'neutral';
          }
        }
        value.textContent=text;
        value.dataset.state=state;
        description.textContent=detail;
        observed.textContent=source?'Observed in app · '+new Intl.DateTimeFormat(undefined,{hour:'numeric',minute:'2-digit'}).format(new Date()):'Status source unavailable';
      };
      reader();
      readers.push({source,reader,confirm:()=>{sourceConfirmed=true;reader();}});
    });
    const Observer=window.MutationObserver;
    if(Observer){
      const observer=new Observer(entries=>{
        readers.forEach(({source,confirm})=>{
          if(!source) return;
          const sourceChanged=entries.some(entry=>entry.target===source||source.contains(entry.target));
          if(sourceChanged) confirm();
        });
      });
      readers.forEach(({source})=>{if(source) observer.observe(source,{subtree:true,childList:true,characterData:true,attributes:true});});
    }
    return section;
  }

  function addPrimaryHeader() {
    const header = document.querySelector('.pc-topbar');
    if (!header || document.getElementById('compactPrimaryNav')) return;
    const nav = document.createElement('nav');
    nav.id = 'compactPrimaryNav'; nav.className = 'compact-main-nav';
    nav.setAttribute('aria-label','Primary navigation');
    [
      ['home','⌂','Home'],
      ['focus','◷','Focus Session'],
      ['settings','⚙','Settings']
    ].forEach(([section,icon,label]) => {
      const button = document.createElement('button');
      button.type='button'; button.dataset.primarySection=section;
      button.innerHTML = `<span class="compact-nav-icon" aria-hidden="true">${icon}</span><span>${label}</span>`;
      button.addEventListener('click', () => switchPrimarySection(section));
      nav.appendChild(button);
    });
    const brand = header.querySelector('.brand-group');
    if (brand) brand.after(nav); else header.prepend(nav);

    const controls = header.querySelector('.topbar-right-controls');
    if (controls) {
      const connectionSource = header.querySelector('.header-device-status');
      if (connectionSource && !document.getElementById('deviceConnectionPopover')) {
        const details = document.createElement('details');
        details.id = 'deviceConnectionPopover';
        details.className = 'device-connection-popover';
        const summary = document.createElement('summary');
        const dot = document.createElement('span'); dot.className = 'device-connection-dot'; dot.dataset.state = 'checking'; dot.setAttribute('aria-hidden','true');
        const label = document.createElement('span'); label.textContent = 'Devices';
        const status = document.createElement('span'); status.className = 'device-connection-summary-status'; status.textContent = 'Checking';
        summary.append(dot,label,status);
        const panel = document.createElement('div'); panel.className = 'device-connection-popover-panel';
        const panelTitle = document.createElement('strong'); panelTitle.textContent = 'Devices & connections';
        panel.append(panelTitle,connectionSource); details.append(summary,panel);
        controls.insertBefore(details,controls.firstChild);
        const refreshConnectionSummary = () => {
          const deviceTexts = ['topbarAndroidText','topbarWindowsText'].map(id => document.getElementById(id)?.textContent || '');
          const statuses = deviceTexts.map(text => /\b(offline|disconnected|not connected|unavailable|failed|error)\b/i.test(text)
            ? 'offline' : /\b(connected|online|synced)\b/i.test(text) ? 'connected' : 'checking');
          const online = statuses.filter(value => value === 'connected').length;
          const unknown = statuses.includes('checking');
          status.textContent = unknown ? (online ? `${online} online · checking` : 'Checking') : online ? `${online} online` : 'Offline';
          dot.dataset.state = unknown ? 'checking' : online ? 'connected' : 'offline';
        };
        refreshConnectionSummary();
        if (window.MutationObserver) {
          const observer = new MutationObserver(refreshConnectionSummary);
          ['topbarAndroidText','topbarWindowsText'].forEach(id => {
            const node=document.getElementById(id); if(node) observer.observe(node,{childList:true,characterData:true,subtree:true});
          });
        }
      }
      const wrap = document.createElement('div'); wrap.className='compact-profile-wrap';
      const trigger = document.createElement('button');
      trigger.type='button'; trigger.id='compactProfileButton'; trigger.className='compact-profile-button';
      trigger.setAttribute('aria-haspopup','menu'); trigger.setAttribute('aria-expanded','false');
      const avatar = document.createElement('span'); avatar.className='compact-profile-avatar'; avatar.textContent='SR'; avatar.setAttribute('aria-hidden','true');
      const name = document.createElement('span'); name.textContent='Profile';
      const chevron=document.createElement('span'); chevron.className='compact-profile-chevron'; chevron.textContent='▾'; chevron.setAttribute('aria-hidden','true');
      trigger.append(avatar,name,chevron);
      const menu=document.createElement('div'); menu.id='compactProfileMenu'; menu.className='compact-profile-menu'; menu.setAttribute('role','menu'); menu.hidden=true;
      const identity=document.createElement('div'); identity.className='compact-profile-identity';
      const identityName=document.createElement('strong');
      const identityRole=document.createElement('small');
      const syncIdentity=()=>{
        const source=document.getElementById('profileChipName');
        const role=document.getElementById('profileChipRole');
        const display=(source?.textContent||'Profile').trim();
        identityName.textContent=display || 'Profile';
        identityRole.textContent=(role?.textContent||'StrictRecords account').trim();
        name.textContent=display.split(/\s+/)[0] || 'Profile';
        const initials=display.split(/\s+/).filter(Boolean).slice(0,2).map(part=>part[0]).join('').toUpperCase();
        avatar.textContent=initials || 'SR';
      };
      syncIdentity();
      identity.append(identityName,identityRole);
      const settings=document.createElement('button'); settings.type='button'; settings.setAttribute('role','menuitem'); settings.textContent='Account & settings'; settings.addEventListener('click',()=>{menu.hidden=true;trigger.setAttribute('aria-expanded','false');navAppPage('settings');});
      const admin=document.createElement('button'); admin.type='button'; admin.setAttribute('role','menuitem'); admin.textContent='Administration'; admin.addEventListener('click',()=>{menu.hidden=true;trigger.setAttribute('aria-expanded','false');navAppPage('admin');});
      menu.append(identity,settings,admin); wrap.append(trigger,menu);
      const windowControls=controls.querySelector('.window-controls-group');
      if(windowControls) controls.insertBefore(wrap,windowControls); else controls.appendChild(wrap);
      trigger.addEventListener('click',(event)=>{event.stopPropagation(); syncIdentity(); menu.hidden=!menu.hidden; trigger.setAttribute('aria-expanded',String(!menu.hidden));});
      document.addEventListener('click',(event)=>{if(!wrap.contains(event.target)){menu.hidden=true;trigger.setAttribute('aria-expanded','false');}});
      document.addEventListener('keydown',(event)=>{if(event.key==='Escape'&&!menu.hidden){menu.hidden=true;trigger.setAttribute('aria-expanded','false');trigger.focus();}});
    }

    if (typeof updatePrimaryNavigation === 'function') {
      const active=document.querySelector('.app-page.active')?.id?.replace(/^page-/,'') || 'dashboard';
      updatePrimaryNavigation(primarySectionForPage(active),active);
    }
  }

  function reorganizeHome() {
    const page=document.getElementById('page-dashboard');
    if(!page||page.dataset.compactHomeReady==='true') return;
    page.dataset.compactHomeReady='true';
    const children=Array.from(page.children);
    const welcome=children[0];
    const points=page.querySelector(':scope > .home-points-summary');
    const banner=page.querySelector(':scope > #hourlyDashboardBanner');
    const metrics=page.querySelector(':scope > .metrics-tri-grid');
    const activity=page.querySelector(':scope > .home-activity-card');
    const tasks=page.querySelector(':scope > .tasks-compact-grid');
    const tasksHeading=tasks?.previousElementSibling || null;
    const taufaCard=tasks?.querySelector(':scope > #overviewTaufaCard') || null;
    const kept=new Set([welcome,points,metrics,activity,tasks,tasksHeading].filter(Boolean));
    const more=children.filter(node=>!kept.has(node));

    const details=document.createElement('details'); details.id='homeMoreDashboardDetails'; details.className='home-more-details';
    const summary=document.createElement('summary'); summary.textContent='More system details';
    const content=document.createElement('div'); content.className='home-more-content';
    more.forEach(node=>content.appendChild(node));
    if(taufaCard) content.appendChild(taufaCard);
    details.append(summary,content);

    const overview=document.createElement('section'); overview.className='home-command-overview';
    overview.setAttribute('aria-label','Today at a glance');
    if(welcome) overview.appendChild(welcome);

    const welcomeHeading=welcome?.querySelector('h1,h2');
    if(welcomeHeading){welcome.classList.add('home-welcome-panel');}
    if(metrics){
      metrics.classList.add('home-dashboard-metrics');
      if(points) metrics.prepend(points);
    }

    const next=document.createElement('section'); next.className='home-next-steps card';
    next.setAttribute('aria-labelledby','homeNextStepsTitle');
    if(tasksHeading){
      tasksHeading.classList.add('home-tasks-heading');
      const heading=tasksHeading.querySelector('h3');
      const freshness=tasksHeading.querySelector('span');
      if(heading){heading.id='homeNextStepsTitle';heading.textContent='Your next steps';}
      if(freshness) freshness.textContent='From today’s routine';
      next.appendChild(tasksHeading);
    } else {
      const heading=document.createElement('h2'); heading.id='homeNextStepsTitle'; heading.textContent='Your next steps';
      next.appendChild(heading);
    }
    const quick=document.createElement('nav'); quick.className='home-quick-actions'; quick.setAttribute('aria-label','Quick actions');
    [
      ['◷','Focus Session',()=>switchPrimarySection('focus')],
      ['⊘','Restriction rules',()=>navAppPage('controls')],
      ['▣','Device connections',()=>navAppPage('devices')],
      ['↗','Enforcement history',()=>navAppPage('history')]
    ].forEach(([icon,label,action])=>{
      const button=document.createElement('button'); button.type='button'; button.className='home-quick-action';
      const mark=document.createElement('span'); mark.setAttribute('aria-hidden','true'); mark.textContent=icon;
      const text=document.createElement('span'); text.textContent=label;
      button.append(mark,text); button.addEventListener('click',action); quick.appendChild(button);
    });
    next.appendChild(quick);
    if(tasks) next.appendChild(tasks);

    const workspace=document.createElement('section'); workspace.className='home-workspace-grid';
    workspace.setAttribute('aria-label','Next steps and recent activity');
    [next,activity].filter(Boolean).forEach(node=>workspace.appendChild(node));
    page.replaceChildren(...[overview,metrics,workspace,details].filter(Boolean));
  }

  function addFocusCatalogue() {
    const page=document.getElementById('page-focus');
    if(!page||page.dataset.compactFocusReady==='true') return;
    const first=page.firstElementChild;
    if(first) first.classList.add('focus-existing-header');
    const section=document.createElement('section'); section.className='focus-feature-catalogue'; section.setAttribute('aria-labelledby','focusFeatureTitle');
    const heading=document.createElement('div'); heading.className='marketplace-catalogue-heading';
    const titleBlock=document.createElement('div'); const title=document.createElement('h2'); title.id='focusFeatureTitle'; title.textContent='Focus tools';
    const copy=document.createElement('p'); copy.textContent='Jump into setup, restrictions, protected time or your saved session notes.';
    titleBlock.append(title,copy); heading.append(titleBlock); section.append(heading);
    const grid=document.createElement('div'); grid.className='focus-feature-grid';
    [
      {icon:'◉',title:'Strict session setup',description:'Check session prerequisites and start safely.',action:()=>navAppPage('strict-session')},
      {icon:'⊘',title:'App & website controls',description:'Review current restriction controls.',action:()=>navAppPage('controls')},
      {icon:'⌂',title:'Family Mode',description:'Open protected family routines.',action:()=>navAppPage('family')},
      {icon:'▤',title:'Session history',description:'Review completed and interrupted sessions.',action:()=>openFocusSessionHistory()},
      {icon:'✎',title:'Session notes',description:'Open notes for the active strict session.',action:()=>openStrictSessionNotes()}
    ].forEach(item=>grid.appendChild(makeFeatureCard(item)));
    section.appendChild(grid);
    if(first) first.after(section); else page.prepend(section);
    page.dataset.compactFocusReady='true';
  }

  const SETTINGS_CATEGORIES = [
    {id:'account',group:'ACCOUNT',icon:'●',label:'Account & profile',title:'Account & profile',description:'Your profile, shared routine settings and account-level controls.'},
    {id:'devices',group:'DEVICES',icon:'▣',label:'Connected devices',title:'Connected devices',description:'Pairing, synchronization and Windows or Android connection settings.'},
    {id:'monitoring',group:'MONITORING',icon:'◉',label:'Accessibility monitoring',title:'Accessibility monitoring',description:'Verified service status and observed permission telemetry.'},
    {id:'permissions',group:'MONITORING',icon:'⌑',label:'Permissions & controls',title:'Permissions & controls',description:'Device app permissions and existing enforcement controls.'},
    {id:'integrations',group:'PREFERENCES',icon:'⌘',label:'Integrations',title:'Integrations',description:'AI services, browser integrations and notification connections.'},
    {id:'preferences',group:'PREFERENCES',icon:'⚙',label:'Routines & preferences',title:'Routines & preferences',description:'Schedules, exercise plans and efficiency preferences.'},
    {id:'appearance',group:'PREFERENCES',icon:'◐',label:'Appearance & notifications',title:'Appearance & notifications',description:'Shortcuts to the existing theme and notification controls.'},
    {id:'administration',group:'SYSTEM',icon:'⌘',label:'Administration & diagnostics',title:'Administration & diagnostics',description:'Role-protected administration, service health and developer diagnostics.'}
  ];
  const SETTINGS_GROUPS = ['ACCOUNT','DEVICES','MONITORING','PREFERENCES','SYSTEM'];

  function categorizeSettingsCard(card) {
    const id=card.id || '';
    const explicit={
      sharedClientPanel:'account',
      accessibilityMonitoringPanel:'monitoring',
      settingsMediaRestrictionsCard:'permissions',
      settingsGymRoutineCard:'preferences',
      aiServicesFallbackManagerCard:'integrations',
      settingsScheduleRoutineCard:'preferences',
      managerAndroidAppsCard:'permissions',
      managerPcWebsitesCard:'integrations',
      managerBackgroundOptimizedCard:'preferences',
      managerRamOptimizerCard:'administration',
      managerAndroidNotificationMirrorCard:'integrations',
      managerYouTubePrivilegeCard:'permissions',
      adminMarketplaceSettingsCard:'administration',
      adminKeyChangeCard:'administration'
    };
    if(explicit[id]) return explicit[id];
    const text=(card.innerText||card.textContent||'').toLowerCase();
    if(text.includes('device center')||text.includes('windows desktop integration')||text.includes('connected devices')) return 'devices';
    if(text.includes('cloud points')||text.includes('browser connection')||text.includes('taufa ai')) return 'integrations';
    if(text.includes('internal services health')||text.includes('developer / diagnostics')||text.includes('audit logs')) return 'administration';
    if(text.includes('accessibility')||text.includes('monitoring')) return 'monitoring';
    if(text.includes('permission')||text.includes('restricted app')||text.includes('website')) return 'permissions';
    if(text.includes('schedule')||text.includes('routine')||text.includes('gym')) return 'preferences';
    return 'administration';
  }

  function prepareSettings() {
    const page=document.getElementById('page-settings');
    if(!page||page.dataset.compactSettingsReady==='true') return;
    const cards=Array.from(page.querySelectorAll(':scope > .card'));
    const intro=Array.from(page.children).find(node=>!cards.includes(node));
    if(intro) intro.classList.add('settings-page-intro');
    const heading=document.createElement('header'); heading.className='settings-page-heading';
    const titleBlock=document.createElement('div'); const title=document.createElement('h1'); title.textContent='Settings';
    const description=document.createElement('p'); description.textContent='Manage your account, connected devices and StrictRoutines preferences.';
    titleBlock.append(title,description); heading.append(titleBlock);
    const workspace=document.createElement('div'); workspace.className='settings-workspace';
    const nav=document.createElement('nav'); nav.className='settings-category-nav'; nav.setAttribute('aria-label','Settings categories');
    const main=document.createElement('section'); main.className='settings-main'; main.setAttribute('aria-live','polite');
    const categoryTitle=document.createElement('header'); categoryTitle.className='settings-category-title';
    const categoryHeading=document.createElement('h2'); const categoryDescription=document.createElement('p');
    categoryTitle.append(categoryHeading,categoryDescription);
    const content=document.createElement('div'); content.className='settings-category-content';
    main.append(categoryTitle,content); workspace.append(nav,main);

    SETTINGS_GROUPS.forEach(groupName=>{
      const definitions=SETTINGS_CATEGORIES.filter(item=>item.group===groupName);
      if(!definitions.length) return;
      const group=document.createElement('section'); group.className='settings-category-group';
      const groupHeading=document.createElement('h2'); groupHeading.textContent=groupName;
      group.appendChild(groupHeading);
      definitions.forEach(item=>{
        const button=document.createElement('button'); button.type='button'; button.className='settings-category-button';
        button.dataset.settingsCategory=item.id; button.setAttribute('aria-current','false');
        const icon=document.createElement('span'); icon.textContent=item.icon; icon.setAttribute('aria-hidden','true');
        const label=document.createElement('span'); label.textContent=item.label;
        button.append(icon,label); button.addEventListener('click',()=>selectSettingsCategory(item.id)); group.appendChild(button);
      });
      nav.appendChild(group);
    });

    cards.forEach(card=>{
      const category=categorizeSettingsCard(card);
      card.dataset.compactSettingsCategory=category;
      card.dataset.compactOriginallyHidden=String(card.hidden);
      content.appendChild(card);
    });
    const appearance=document.createElement('section'); appearance.className='card settings-quick-shortcuts';
    appearance.dataset.compactSettingsCategory='appearance'; appearance.dataset.compactOriginallyHidden='false';
    const appearanceHeading=document.createElement('h3'); appearanceHeading.className='card-title'; appearanceHeading.textContent='Existing appearance & alert controls';
    const appearanceCopy=document.createElement('p'); appearanceCopy.textContent='Open the controls already available in the application header.';
    const actions=document.createElement('div'); actions.className='settings-shortcut-actions';
    [['themeToggleBtn','Change theme'],['notifCenterBtn','Open notification center']].forEach(([id,label])=>{
      const button=document.createElement('button'); button.type='button'; button.className='btn btn-outline btn-sm'; button.textContent=label;
      button.addEventListener('click',()=>document.getElementById(id)?.click()); actions.appendChild(button);
    });
    appearance.append(appearanceHeading,appearanceCopy,actions); content.appendChild(appearance);
    page.replaceChildren(...[heading,intro,workspace].filter(Boolean));
    page.dataset.compactSettingsReady='true';
    selectSettingsCategory('account');
  }

  function selectSettingsCategory(category) {
    const page=document.getElementById('page-settings');
    if(!page) return;
    const definition=SETTINGS_CATEGORIES.find(item=>item.id===category) || SETTINGS_CATEGORIES[0];
    page.dataset.activeSettingsCategory=definition.id;
    const title=page.querySelector('.settings-category-title h2');
    const description=page.querySelector('.settings-category-title p');
    if(title) title.textContent=definition.title;
    if(description) description.textContent=definition.description;
    let shortcut=page.querySelector('.settings-category-shortcut');
    if(definition.id==='devices'){
      if(!shortcut){shortcut=document.createElement('button');shortcut.type='button';shortcut.className='settings-category-shortcut';shortcut.textContent='Open Device Center →';shortcut.addEventListener('click',()=>navAppPage('devices'));page.querySelector('.settings-category-title')?.appendChild(shortcut);}
      shortcut.hidden=false;
    } else if(shortcut) shortcut.hidden=true;
    page.querySelectorAll('.settings-category-button').forEach(button=>{
      const active=button.dataset.settingsCategory===definition.id;
      button.setAttribute('aria-current',active?'page':'false');
    });
    page.querySelectorAll('.settings-category-content > .card').forEach(card=>{
      card.hidden=card.dataset.compactSettingsCategory!==definition.id || card.dataset.compactOriginallyHidden==='true';
    });
  }
  window.selectSettingsCategory=selectSettingsCategory;

  function placeRouteNavigation() {
    const main=document.querySelector('.app-main');
    const content=main?.querySelector('.content-container');
    const routeNav=document.getElementById('mobileRouteNav');
    if(main&&content&&routeNav&&routeNav.parentElement!==main) main.insertBefore(routeNav,content);
  }

  function init() {
    addPrimaryHeader();
    reorganizeHome();
    addFocusCatalogue();
    prepareSettings();
    placeRouteNavigation();
    updateDashboardWelcome();
    window.setInterval(updateDashboardWelcome,60000);
    try {
      const knownRoutes=new Set(GLOBAL_SEARCH_PAGES.map(item=>item.route));
      document.querySelectorAll('.secondary-route-item[data-route-id]').forEach(item=>{
        const route=item.dataset.routeId;
        if(!route||knownRoutes.has(route)) return;
        const group=item.closest('.secondary-route-group');
        const section=(group?.dataset.section||'home').replace(/^./,char=>char.toUpperCase());
        const title=(item.innerText||item.textContent||route).replace(/\s+Protected$/,'').trim();
        GLOBAL_SEARCH_PAGES.push({title,detail:`${section} · More features`,route,terms:`${route.replace(/-/g,' ')} ${title.toLowerCase()}`,protected:!!item.querySelector('.route-lock')});
        knownRoutes.add(route);
      });
    } catch (_) {}
    ['topbarAndroidStatus','topbarWindowsStatus','topbarSyncStatus'].forEach(id=>{
      const status=document.getElementById(id);
      if(status) status.title=(status.innerText||status.textContent||'').trim();
    });
    if (typeof updatePrimaryNavigation === 'function') {
      const active=document.querySelector('.app-page.active')?.id?.replace(/^page-/,'') || 'dashboard';
      updatePrimaryNavigation(primarySectionForPage(active),active);
    }
    const oldOpenAccessibility=window.openAccessibilityMonitoring;
    if(typeof oldOpenAccessibility==='function'&&!oldOpenAccessibility.__compactWrapped){
      const wrapped=async function(...args){selectSettingsCategory('monitoring');return oldOpenAccessibility.apply(this,args);};
      wrapped.__compactWrapped=true;window.openAccessibilityMonitoring=wrapped;
    }
  }

  function updateDashboardWelcome() {
    const heading=document.getElementById('dashboardGreeting');
    const dateDisplay=document.getElementById('dynamicDateDisplay');
    const name=(document.getElementById('profileChipName')?.textContent||'').trim();
    const hour=new Date().getHours();
    const greeting=hour<12?'Good morning':hour<18?'Good afternoon':'Good evening';
    if(heading) heading.textContent=`${greeting}${name ? `, ${name}` : ''}`;
    if(dateDisplay) dateDisplay.textContent=new Intl.DateTimeFormat(undefined,{weekday:'long',month:'short',day:'numeric',year:'numeric'}).format(new Date());
  }

  if(document.readyState==='loading') document.addEventListener('DOMContentLoaded',init,{once:true}); else init();
})();
</script>
"""


def augment_compact_marketplace_ui(html: str) -> str:
    """Append the compact navigation and catalogue layer once."""
    html = html.replace(
        "onclick=\"navAppPage('settings'); document.getElementById('adminKeyChangeCard')?.scrollIntoView();\"",
        "onclick=\"navAppPage('settings').then(() => { window.selectSettingsCategory?.('administration'); document.getElementById('adminKeyChangeCard')?.scrollIntoView({behavior:'smooth',block:'start'}); });\"",
        1,
    )
    if 'id="compact-marketplace-ui-styles"' not in html:
        html = html.replace("</head>", CSS + "\n</head>", 1)
    if 'id="compact-marketplace-ui-script"' not in html:
        html = html.replace("</body>", JS + "\n</body>", 1)
    return html
