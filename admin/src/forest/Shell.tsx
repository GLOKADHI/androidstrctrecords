import { useEffect, useRef, useState, type ComponentType, type ReactNode } from "react";
import {
  Bell, CalendarDays, ChevronDown, ChevronRight, Inbox, LogOut, Menu,
  RefreshCw, Settings, ShieldCheck, Users, X,
} from "lucide-react";
import "./tokens.css";
import "./shell.css";

// eslint-disable-next-line @typescript-eslint/no-explicit-any
type IconType = ComponentType<any>;

export type ForestSection = { id: string; label: string; group: string; icon: IconType };

export type ForestShellProps = {
  sections: ForestSection[];
  activeId: string;
  onSelect: (id: string) => void;
  adminName?: string;
  adminEmail?: string;
  roleLabel?: string;
  sessionVerified?: boolean;
  onSignOut: () => void;
  onNotifications?: () => void;
  onSettings?: () => void;
  children: ReactNode;
};

const GROUP_ORDER = ["WORKSPACE", "MANAGEMENT", "INSIGHTS", "SECURITY"];

export function ForestShell(p: ForestShellProps) {
  const [open, setOpen] = useState(false);
  const [menu, setMenu] = useState(false);
  const menuWrapRef = useRef<HTMLDivElement | null>(null);
  const name = p.adminName || p.adminEmail || "Admin";
  const initial = name.trim().charAt(0).toUpperCase() || "A";
  const active = p.sections.find((s) => s.id === p.activeId);
  const groups = Array.from(new Set([...GROUP_ORDER, ...p.sections.map((s) => s.group.toUpperCase())]));

  useEffect(() => {
    if (!open && !menu) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        setOpen(false);
        setMenu(false);
      }
    };
    const onPointerDown = (e: PointerEvent) => {
      if (menu && menuWrapRef.current && !menuWrapRef.current.contains(e.target as Node)) {
        setMenu(false);
      }
    };
    window.addEventListener("keydown", onKey);
    window.addEventListener("pointerdown", onPointerDown);
    return () => {
      window.removeEventListener("keydown", onKey);
      window.removeEventListener("pointerdown", onPointerDown);
    };
  }, [open, menu]);

  return (
    <div className="sr-shell">
      {open && <div className="sr-scrim" onClick={() => setOpen(false)} aria-hidden="true" />}
      <aside className={`sr-sidebar${open ? " is-open" : ""}`} aria-label="Primary navigation">
        <div className="sr-brand">
          <div className="sr-brand-mark"><ShieldCheck size={17} aria-hidden /></div>
          <div><b>StrictRecords</b><span>Control centre</span></div>
        </div>
        <div className="sr-identity">
          <div className="sr-avatar" aria-hidden="true">{initial}</div>
          <div className="sr-id-text">
            <div className="sr-id-name">{name}</div>
            <div className="sr-id-role">{p.roleLabel ?? "PARENT · OWNER · Authorized"}</div>
          </div>
          <span className="sr-dot" title="Authorized" />
        </div>
        <nav className="sr-nav" aria-label="Sections">
          {groups.map((g) => {
            const items = p.sections.filter((s) => s.group.toUpperCase() === g);
            if (!items.length) return null;
            return (
              <div key={g}>
                <div className="sr-nav-label">{g}</div>
                {items.map((s) => {
                  const Icon = s.icon;
                  const on = s.id === p.activeId;
                  return (
                    <button
                      key={s.id}
                      type="button"
                      className={`sr-nav-item${on ? " is-active" : ""}`}
                      aria-current={on ? "page" : undefined}
                      onClick={() => {
                        p.onSelect(s.id);
                        setOpen(false);
                      }}
                    >
                      <Icon size={15} aria-hidden />
                      <span>{s.label}</span>
                    </button>
                  );
                })}
              </div>
            );
          })}
        </nav>
        <div className="sr-side-foot">
          <b>Server-authorized controls</b>
          Every change is audited
          <button type="button" className="sr-btn" onClick={p.onSignOut}>
            <LogOut size={14} aria-hidden /> Sign out
          </button>
        </div>
      </aside>
      <div className="sr-frame">
        <header className="sr-topbar">
          <button
            type="button"
            className="sr-btn sr-icon-btn sr-hamburger"
            aria-label={open ? "Close navigation" : "Open navigation"}
            aria-expanded={open}
            onClick={() => setOpen(!open)}
          >
            {open ? <X size={16} /> : <Menu size={16} />}
          </button>
          <nav className="sr-crumb" aria-label="Breadcrumb">
            <span className="sr-hide-sm">Control centre</span>
            <ChevronRight size={13} className="sr-hide-sm" aria-hidden />
            <b>{active?.label ?? "Overview"}</b>
          </nav>
          <div className="sr-spacer" />
          {p.sessionVerified && (
            <span className="sr-verified">
              <span className="sr-dot" />
              <span className="sr-hide-sm">Session verified</span>
            </span>
          )}
          <button
            type="button"
            className="sr-btn sr-icon-btn"
            aria-label="Settings"
            title="Settings"
            onClick={p.onSettings ?? (() => p.onSelect("settings"))}
          >
            <Settings size={15} aria-hidden />
          </button>
          <button
            type="button"
            className="sr-btn sr-icon-btn"
            aria-label="Notifications"
            title="Notifications"
            onClick={p.onNotifications ?? (() => p.onSelect("notifications"))}
          >
            <Bell size={15} aria-hidden />
          </button>
          <div className="sr-menu-wrap" ref={menuWrapRef}>
            <button
              type="button"
              className="sr-user-btn"
              aria-haspopup="menu"
              aria-expanded={menu}
              onClick={() => setMenu(!menu)}
            >
              <span className="sr-avatar sr-avatar-sm" aria-hidden="true">{initial}</span>
              <span className="sr-hide-sm">{name}</span>
              <ChevronDown size={13} aria-hidden />
            </button>
            {menu && (
              <div className="sr-menu" role="menu">
                <div className="sr-menu-head">
                  <b>{name}</b>
                  <span>{p.adminEmail || p.roleLabel}</span>
                </div>
                <button type="button" role="menuitem" onClick={() => { setMenu(false); p.onSelect("family-access"); }}>
                  <Users size={14} aria-hidden /> Family access
                </button>
                <button type="button" role="menuitem" onClick={() => { setMenu(false); p.onSelect("settings"); }}>
                  <Settings size={14} aria-hidden /> Settings
                </button>
                <button type="button" role="menuitem" onClick={() => { setMenu(false); p.onSignOut(); }}>
                  <LogOut size={14} aria-hidden /> Sign out
                </button>
              </div>
            )}
          </div>
        </header>
        <main className="sr-main">
          <div className="sr-main-body">{p.children}</div>
          <footer className="sr-workspace-foot">
            <span>StrictRecords · Secure control workspace</span>
            <span>{p.adminEmail || name} · {p.roleLabel ?? "Authorized"}</span>
          </footer>
        </main>
      </div>
    </div>
  );
}

export function PageHeader(p: {
  eyebrow?: string;
  title: string;
  subtitle?: string;
  search?: ReactNode;
  dateChip?: ReactNode;
}) {
  return (
    <div className="sr-page-head">
      <div>
        {p.eyebrow && <div className="sr-eyebrow">{p.eyebrow}</div>}
        <h1>{p.title}</h1>
        {p.subtitle && <p>{p.subtitle}</p>}
      </div>
      {(p.search || p.dateChip) && (
        <div className="sr-head-tools">
          {p.search}
          {p.dateChip && (
            <span className="sr-chip-date">
              <CalendarDays size={13} aria-hidden />
              {p.dateChip}
            </span>
          )}
        </div>
      )}
    </div>
  );
}

const dash = (v?: string | number | null) => (v === undefined || v === null || v === "" ? "—" : String(v));

export function StudentContext(p: {
  email?: string;
  name?: string;
  lastSync?: string;
  devices?: string | number;
  date?: string;
  onDateChange?: (d: string) => void;
  onRefresh?: () => void;
  loading?: boolean;
}) {
  const displayName = p.name || (p.email ? p.email.split("@")[0] : undefined);
  const initial = (displayName || p.email || "").trim().charAt(0).toUpperCase() || "—";
  return (
    <section className="sr-card sr-student" aria-label="Student account context">
      <div className="sr-student-left">
        <div className="sr-avatar" aria-hidden="true">{initial}</div>
        <div style={{ minWidth: 0 }}>
          <div className="sr-student-kicker">
            <span className="sr-dot" aria-hidden />
            <span>STUDENT ACCOUNT: {dash(p.email).toUpperCase()}</span>
          </div>
          <div className="sr-student-name">{dash(displayName)}</div>
          <div className="sr-student-meta">
            <span>Last sync: {p.lastSync || "Not synced yet"}</span>
            <span>·</span>
            <span>Source devices: {p.devices || "No devices synced yet"}</span>
          </div>
        </div>
      </div>
      <div className="sr-student-right">
        <input
          className="sr-date-input"
          type="date"
          aria-label="Filter by date"
          value={p.date ?? ""}
          onChange={(e) => p.onDateChange?.(e.target.value)}
        />
        {p.date && p.onDateChange && (
          <button type="button" className="sr-btn" onClick={() => p.onDateChange?.("")}>
            Clear
          </button>
        )}
        {p.onRefresh && (
          <button type="button" className="sr-btn" onClick={p.onRefresh} disabled={p.loading}>
            <RefreshCw size={14} className={p.loading ? "sr-spin" : undefined} aria-hidden />
            {p.loading ? "Refreshing…" : "Refresh"}
          </button>
        )}
      </div>
    </section>
  );
}

export function KpiRow(p: {
  items: { label: string; value?: string | number | null; helper?: string; icon?: IconType }[];
}) {
  return (
    <div className="sr-kpis">
      {p.items.map((k) => {
        const Icon = k.icon;
        return (
          <div className="sr-card sr-kpi" key={k.label}>
            <div className="sr-kpi-top">
              <span>{k.label}</span>
              {Icon && <Icon size={14} aria-hidden />}
            </div>
            <strong>{dash(k.value)}</strong>
            <small>{k.helper || "—"}</small>
          </div>
        );
      })}
    </div>
  );
}

export function SectionChips(p: {
  chips: { id: string; label: string; icon?: IconType; disabled?: boolean; title?: string }[];
  activeId: string;
  onSelect: (id: string) => void;
}) {
  return (
    <div className="sr-chips" role="group" aria-label="Category shortcuts">
      {p.chips.map((c) => {
        const Icon = c.icon;
        return (
          <button
            key={c.id}
            type="button"
            className="sr-pill-btn"
            aria-pressed={c.id === p.activeId}
            disabled={c.disabled}
            title={c.title}
            onClick={() => p.onSelect(c.id)}
          >
            {Icon && <Icon size={13} aria-hidden />}
            <span>{c.label}</span>
          </button>
        );
      })}
    </div>
  );
}

export function EmptyState(p: { title: string; text?: string; icon?: IconType; action?: ReactNode }) {
  const Icon = p.icon ?? Inbox;
  return (
    <div className="sr-empty">
      <Icon size={26} aria-hidden />
      <h3>{p.title}</h3>
      {p.text && <p>{p.text}</p>}
      {p.action}
    </div>
  );
}

export type StatusTone = "success" | "warning" | "danger" | "info" | "neutral";

export function StatusPill(p: { tone?: StatusTone; children: ReactNode }) {
  return <span className={`sr-status sr-tone-${p.tone ?? "neutral"}`}>{p.children}</span>;
}
