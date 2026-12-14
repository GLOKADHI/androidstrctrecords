import { useCallback, useEffect, useState, type FormEvent } from "react";
import { Check, CheckCircle2, ChevronDown, LogOut, RefreshCw, Users, X, XCircle } from "lucide-react";
import { api } from "./api";
import type { User } from "firebase/auth";
import type { AdminSession } from "./api";
import { PageHeader, StatusPill, EmptyState } from "./forest/Shell";
import { DataTable, type Column } from "./forest/DataTable";
import { ModalDialog } from "./forest/ModalDialog";
import "./forest/pages.css";

type AccessRequest = {
  id: string;
  parentUid: string;
  parentEmail: string;
  parentName?: string;
  childEmail: string;
  status: string;
  scopeVersion?: number;
  requestedScopes?: string[];
  approvedScopes?: string[];
  consentTimestamp?: string | null;
  createdAt?: string | null;
  expiresAt?: string | null;
};

type ActiveLink = {
  id: string;
  parentUid: string;
  parentEmail: string;
  childUid: string;
  childEmail: string;
  childName?: string;
  status: string;
  scopeVersion?: number;
  requestId?: string;
  consentTimestamp?: string | null;
  approvedScopes?: string[];
  acceptedAt?: string | null;
};

type AccessData = {
  incoming: AccessRequest[];
  outgoing: AccessRequest[];
  activeLinks: ActiveLink[];
  scopes: string[];
  readScopes?: string[];
  managementScopes?: string[];
};

const scopeLabels: Record<string, string> = {
  "profile:read": "Profile & account summary",
  "points:read": "Points & transaction ledger",
  "coins:read": "Coins & reward history",
  "diet:read": "Breakfast, lunch, dinner & nutrition",
  "hydration:read": "Hydration & water photo evidence",
  "workouts:read": "Gym & workout records",
  "sleep:read": "Sleep records",
  "attendance:read": "Hourly check-ins & college attendance",
  "exams:read": "Exam attendance & prebookings",
  "proofs:read": "Submitted proof images & AI validation",
  "bookings:read": "Travel, emergency travel & movie bookings",
  "events:read": "Official events",
  "schedules:read": "Wake-up & daily routines",
  "focus:read": "Focus, Strict Session & Family Mode history",
  "notes:read": "Session notes & snapshots",
  "locations:read": "Registered locations & geofence attendance",
  "devices:read": "Connected Android & Windows device status",
  "browser-monitoring:read": "Browser extension & monitoring history",
  "accessibility:read": "Accessibility ON/OFF & alarm history",
  "restrictions:read": "App & website restriction history",
  "notifications:read": "Notifications & alert history",
  "chat-history:read": "StrictBot conversation history",
  "sync-history:read": "Cross-device synchronization history",
  "audit:read": "Child-attributable audit events",
  "statistics:read": "Daily, weekly & monthly performance statistics",
  "reports:read": "Daily, weekly & monthly reports",
  "activity-feed:read": "Real-time child activity feed",
  "proofs:review": "Manage: Approve or reject eligible proofs",
  "points:adjust": "Manage: Adjust child points under rules",
  "schedules:manage": "Manage: Edit permitted schedules",
  "diet:manage": "Manage: Edit meal/nutrition entries",
  "hydration:manage": "Manage: Edit hydration entries",
  "workouts:manage": "Manage: Edit workout & Gym Mode entries",
  "locations:manage": "Manage: Edit child registered places",
  "devices:manage": "Manage: Remote device & restriction policies",
  "restrictions:manage": "Manage: Website/app block permissions",
  "bookings:manage": "Manage: Review/manage bookings",
  "chat-responses:manage": "Manage: Child chat permissions",
};

const isManagementScope = (scope: string) =>
  scope.endsWith(":manage") || scope.endsWith(":review") || scope.endsWith(":adjust");

export default function ParentAccessCenter({
  user,
  session,
  onRefreshSession,
  onLogout,
  embedded = false,
}: {
  user: User;
  session: AdminSession;
  onRefreshSession: () => Promise<void>;
  onLogout: () => void;
  embedded?: boolean;
}) {
  const [data, setData] = useState<AccessData>({ incoming: [], outgoing: [], activeLinks: [], scopes: [] });
  const [childEmail, setChildEmail] = useState(
    session.studentAccountEmail || import.meta.env.VITE_DEFAULT_STUDENT_EMAIL || "mdaadhithyalok@gmail.com",
  );
  const [includeManagementOnRequest, setIncludeManagementOnRequest] = useState(true);
  const [loading, setLoading] = useState(false);
  const [working, setWorking] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const [shareAllByReq, setShareAllByReq] = useState<Record<string, boolean>>({});
  const [selectedScopesByReq, setSelectedScopesByReq] = useState<Record<string, Record<string, boolean>>>({});
  const [confirmLink, setConfirmLink] = useState<ActiveLink | null>(null);

  const refresh = useCallback(async () => {
    setLoading(true);
    setError("");
    try {
      const token = await user.getIdToken();
      const result = await api<AccessData>("/api/parent-access", token);
      setData(result);
    } catch (e) {
      setError(e instanceof Error ? e.message : "Could not load parent-access requests.");
    } finally {
      setLoading(false);
    }
  }, [user]);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const sendRequest = async (e: FormEvent) => {
    e.preventDefault();
    setWorking(true);
    setError("");
    setNotice("");
    try {
      const token = await user.getIdToken();
      const scopesToRequest = includeManagementOnRequest
        ? data.scopes
        : (data.readScopes || data.scopes.filter((s) => !isManagementScope(s)));
      const result = await api<{ message: string; status: string; childEmail: string }>("/api/parent-access", token, {
        method: "POST",
        body: JSON.stringify({
          action: "request",
          childEmail: childEmail.trim(),
          scopes: scopesToRequest.length > 0 ? scopesToRequest : undefined,
        }),
      });
      setNotice(result.message);
      await refresh();
    } catch (e) {
      setError(e instanceof Error ? e.message : "Could not send the access request.");
    } finally {
      setWorking(false);
    }
  };

  const toggleShareAll = (req: AccessRequest, checked: boolean) => {
    setShareAllByReq((prev) => ({ ...prev, [req.id]: checked }));
    const reqScopes = req.requestedScopes || [];
    const nextMap: Record<string, boolean> = {};
    reqScopes.forEach((s) => {
      if (checked) {
        nextMap[s] = !isManagementScope(s) ? true : Boolean(selectedScopesByReq[req.id]?.[s]);
      } else {
        nextMap[s] = false;
      }
    });
    setSelectedScopesByReq((prev) => ({ ...prev, [req.id]: nextMap }));
  };

  const toggleScope = (reqId: string, scope: string, checked: boolean) => {
    setSelectedScopesByReq((prev) => ({
      ...prev,
      [reqId]: { ...(prev[reqId] || {}), [scope]: checked },
    }));
  };

  const perform = async (action: "accept" | "decline" | "cancel" | "revoke", item: AccessRequest | ActiveLink) => {
    setWorking(true);
    setError("");
    setNotice("");
    try {
      const token = await user.getIdToken();
      let body: Record<string, unknown>;
      if (action === "revoke") {
        body = { action, linkId: (item as ActiveLink).id };
      } else if (action === "accept") {
        const reqItem = item as AccessRequest;
        const map = selectedScopesByReq[reqItem.id] || {};
        const chosen = (reqItem.requestedScopes || []).filter((s) => Boolean(map[s]));
        body = {
          action,
          requestId: reqItem.id,
          shareAllSelected: Boolean(shareAllByReq[reqItem.id]),
          approvedScopes: chosen,
        };
      } else {
        body = { action, requestId: (item as AccessRequest).id };
      }
      const result = await api<{ message?: string; status: string }>("/api/parent-access", token, {
        method: "POST",
        body: JSON.stringify(body),
      });
      setNotice(result.message || `Request ${result.status.toLowerCase()}.`);
      await refresh();
      await onRefreshSession();
    } catch (e) {
      setError(e instanceof Error ? e.message : "The access request could not be processed.");
    } finally {
      setWorking(false);
    }
  };

  const isParent = session.role === "OWNER" || session.role === "ADMIN" || session.role === "PARENT";
  const configuredStudent = (session.studentAccountEmail || import.meta.env.VITE_DEFAULT_STUDENT_EMAIL || "")
    .trim()
    .toLowerCase();
  const isStudentAccount =
    session.accountType === "STUDENT" ||
    (Boolean(configuredStudent) && user.email?.trim().toLowerCase() === configuredStudent);
  const canSendRequest = !isStudentAccount;
  const visibleScopes = data.scopes.length > 0 ? data.scopes : Object.keys(scopeLabels);
  const readCount = visibleScopes.filter((s) => !isManagementScope(s)).length;

  const fmt = (v?: string | null) => {
    if (!v) return "—";
    const d = new Date(v);
    return Number.isNaN(d.getTime()) ? v : d.toLocaleString("en-IN", { timeZone: "Asia/Kolkata" });
  };

  const pill = (status: string) => {
    const s = status.toUpperCase();
    if (s === "ACCEPTED" || s === "ACTIVE") return <StatusPill tone="success">Accepted</StatusPill>;
    if (s === "PENDING") return <StatusPill tone="warning">Pending</StatusPill>;
    if (s === "REJECTED" || s === "DECLINED" || s === "REVOKED") return <StatusPill tone="danger">{s === "REVOKED" ? "Revoked" : "Rejected"}</StatusPill>;
    return <StatusPill>{status}</StatusPill>;
  };

  const historyCols: Column<AccessRequest>[] = [
    { key: "email", header: "Invited student email", render: (r) => <b>{r.childEmail}</b> },
    { key: "id", header: "Request ID", render: (r) => <span className="sr-meta">{r.id}</span> },
    { key: "sent", header: "Sent", render: (r) => fmt(r.createdAt) },
    { key: "status", header: "Status", render: (r) => pill(r.status) },
    {
      key: "actions",
      header: "Actions",
      render: (r) =>
        r.status === "PENDING" ? (
          <button type="button" className="sr-btn" disabled={working} onClick={() => void perform("cancel", r)}>
            Cancel request
          </button>
        ) : (
          "—"
        ),
    },
  ];

  const hasActiveLinks = data.activeLinks.length > 0;

  return (
    <div className={`sr-page${embedded ? "" : " sr-standalone"}`}>
      {!embedded && (
        <header className="sr-foot" style={{ marginBottom: 4 }}>
          <b>StrictRecords · Parent &amp; Student Consent Portal</b>
          <span style={{ display: "inline-flex", alignItems: "center", gap: 10 }}>
            {user.email}
            <button type="button" className="sr-btn" onClick={onLogout} aria-label="Sign out">
              <LogOut size={14} aria-hidden /> Sign out
            </button>
          </span>
        </header>
      )}

      {(!embedded || isStudentAccount) && (
        <PageHeader
          eyebrow="STRICTRECORDS / SECURITY"
          title={isStudentAccount ? "Student Consent & Data Sharing" : "Family access"}
          subtitle={
            isStudentAccount
              ? "Review parent access invitations, choose whether to share all StrictRecords categories, and revoke access whenever you choose."
              : "Verified student links approved by the student. Revoking immediately stops all access."
          }
        />
      )}

      {error && (
        <div className="sr-alert is-error" role="alert">
          <div className="sr-alert-main"><XCircle size={16} aria-hidden /><span>{error}</span></div>
        </div>
      )}
      {notice && (
        <div className="sr-alert is-ok" role="status">
          <div className="sr-alert-main"><CheckCircle2 size={16} aria-hidden /><span>{notice}</span></div>
        </div>
      )}

      <section className="sr-card sr-section">
        <div>
          <div className="sr-eyebrow">ACCOUNT CONNECTIONS</div>
          <h2>{isParent ? "Linked Student Accounts" : "Current Parent Access"}</h2>
          <p>
            {isParent
              ? "Verified student links approved by the student. Revoking immediately stops all access."
              : "View connected parent consent metadata and revoke access immediately at any time."}
          </p>
        </div>
        {data.activeLinks.length === 0 ? (
          <EmptyState
            icon={Users}
            title="No active parent-child link"
            text={
              isParent
                ? "The student must sign in and confirm the access request first."
                : "No parent account currently has access to your data."
            }
          />
        ) : (
          <div className="sr-link-grid">
            {data.activeLinks.map((link) => {
              const parentSide = link.parentUid === user.uid;
              const scopes = link.approvedScopes || [];
              return (
                <article className="sr-link-card" key={link.id}>
                  <div className="sr-link-top">
                    <b>{parentSide ? link.childEmail : link.parentEmail}</b>
                    <StatusPill tone="success">Active</StatusPill>
                  </div>
                  <div className="sr-meta">
                    Link ID: {link.id} · Request ID: {link.requestId || "—"} · Scope v{link.scopeVersion || 2}
                  </div>
                  <div className="sr-meta">Accepted: {fmt(link.consentTimestamp || link.acceptedAt)}</div>
                  <div className="sr-tags">
                    {scopes.length ? (
                      scopes.map((s) => <span key={s}>{scopeLabels[s] || s}</span>)
                    ) : (
                      <span>No categories</span>
                    )}
                  </div>
                  <div>
                    <button
                      type="button"
                      className="sr-btn sr-btn-danger"
                      disabled={working}
                      onClick={() => setConfirmLink(link)}
                    >
                      <XCircle size={14} aria-hidden /> Revoke access
                    </button>
                  </div>
                </article>
              );
            })}
          </div>
        )}
      </section>

      {data.incoming.length > 0 && (
        <section className="sr-card sr-section">
          <div>
            <div className="sr-eyebrow">EXPLICIT STUDENT CONSENT REQUIRED</div>
            <h2>Your parent account wants access to your complete StrictRecords account.</h2>
            <p>Review each category carefully. Data sharing remains inactive until you confirm.</p>
          </div>
          <div className="sr-link-grid">
            {data.incoming.map((item) => {
              const reqScopes = item.requestedScopes || visibleScopes;
              const selectedMap = selectedScopesByReq[item.id] || {};
              const selectedCount = reqScopes.filter((s) => Boolean(selectedMap[s])).length;
              return (
                <article className="sr-link-card" key={item.id}>
                  <div className="sr-link-top">
                    <div>
                      <b>Parent: {item.parentEmail}</b>
                      <div className="sr-meta">
                        Student: {item.childEmail} · Request ID: {item.id} · Scope v{item.scopeVersion || 2}
                      </div>
                    </div>
                    <StatusPill tone="warning">Pending Consent</StatusPill>
                  </div>
                  <label className="sr-check">
                    <input
                      type="checkbox"
                      checked={Boolean(shareAllByReq[item.id])}
                      onChange={(e) => toggleShareAll(item, e.target.checked)}
                    />
                    <span>
                      <b>Share all my StrictRecords data with this parent account.</b> (Selects all {readCount} read categories: profile, points, coins, proofs, location, health, sessions, devices, browser monitoring, accessibility history, statistics and reports.)
                    </span>
                  </label>
                  <div className="sr-scope-list">
                    {reqScopes.map((s) => (
                      <label key={s} className="sr-check">
                        <input
                          type="checkbox"
                          checked={Boolean(selectedMap[s])}
                          onChange={(e) => toggleScope(item.id, s, e.target.checked)}
                        />
                        <span>{scopeLabels[s] || s}</span>
                      </label>
                    ))}
                  </div>
                  <div className="sr-toolbar-group">
                    <button
                      type="button"
                      className="sr-btn sr-btn-primary"
                      disabled={working || selectedCount === 0}
                      onClick={() => void perform("accept", item)}
                    >
                      <Check size={14} aria-hidden /> Confirm &amp; Share ({selectedCount})
                    </button>
                    <button
                      type="button"
                      className="sr-btn"
                      disabled={working}
                      onClick={() => void perform("decline", item)}
                    >
                      <X size={14} aria-hidden /> Decline
                    </button>
                  </div>
                </article>
              );
            })}
          </div>
        </section>
      )}

      {canSendRequest && (
        <section className="sr-card sr-section">
          <details className="sr-details-toggle" open={!hasActiveLinks}>
            <summary>
              <div>
                <div className="sr-eyebrow">PARENT INVITATION</div>
                <h2>Request access to a student account</h2>
                <p>Parent and student must be two separate verified StrictRecords accounts. The student must sign in and explicitly confirm before data is shared.</p>
              </div>
              <ChevronDown size={16} aria-hidden style={{ color: "var(--sr-text-secondary)" }} />
            </summary>
            <form onSubmit={sendRequest} className="sr-form" style={{ marginTop: 14 }}>
              <label className="sr-form">
                <span className="sr-meta">Student account email</span>
                <input
                  type="email"
                  value={childEmail}
                  onChange={(e) => setChildEmail(e.target.value)}
                  placeholder="student@example.com"
                  required
                />
              </label>
              <label className="sr-check">
                <input
                  type="checkbox"
                  checked={includeManagementOnRequest}
                  onChange={(e) => setIncludeManagementOnRequest(e.target.checked)}
                />
                <span>
                  Also request explicit parent management scopes (approve proofs, edit permitted schedules, remote policies). Read-only access ({readCount} categories) is always included for approval.
                </span>
              </label>
              <div>
                <b>Child-owned categories requested ({visibleScopes.length}):</b>
                <p style={{ marginBottom: 8 }}>
                  Excludes passwords, refresh tokens, API keys, service-account credentials, private keys, global owner secrets, and unrelated accounts.
                </p>
                <div className="sr-tags">
                  {visibleScopes.map((s) => (
                    <span key={s}>{scopeLabels[s] || s}</span>
                  ))}
                </div>
              </div>
              <div>
                <button
                  type="submit"
                  className="sr-btn sr-btn-primary"
                  disabled={working || !childEmail.trim()}
                >
                  {working ? "Sending request…" : "Send parent access request"}
                </button>
              </div>
            </form>
          </details>
        </section>
      )}

      <section className="sr-card sr-section">
        <div>
          <div className="sr-eyebrow">REQUEST HISTORY</div>
          <h2>Request History</h2>
        </div>
        <DataTable<AccessRequest>
          caption="Parent access invitation history"
          columns={historyCols}
          rows={data.outgoing}
          loading={loading && data.outgoing.length === 0}
          rowKey={(r) => r.id}
          emptyTitle="No invitations sent"
          emptyText="Invitations you send to student accounts appear here."
        />
      </section>

      <div className="sr-foot">
        <span>Server-verified Firebase relationships. Every request, acceptance, revocation and management change is audited.</span>
        <button type="button" className="sr-btn" onClick={() => void refresh()} disabled={loading || working}>
          <RefreshCw size={14} className={loading ? "sr-spin" : undefined} aria-hidden />
          {loading ? "Refreshing…" : "Refresh status"}
        </button>
      </div>

      <ModalDialog
        open={Boolean(confirmLink)}
        eyebrow="IMMEDIATE REVOCATION"
        title="Revoke access?"
        subtitle={
          confirmLink
            ? `This immediately stops all access for ${confirmLink.parentUid === user.uid ? confirmLink.childEmail : confirmLink.parentEmail}. Historical records are preserved and this revocation is audited.`
            : undefined
        }
        onClose={() => setConfirmLink(null)}
        actions={
          <>
            <button type="button" className="sr-btn" autoFocus onClick={() => setConfirmLink(null)}>
              Cancel
            </button>
            <button
              type="button"
              className="sr-btn sr-btn-danger"
              disabled={working}
              onClick={() => {
                const l = confirmLink;
                setConfirmLink(null);
                if (l) void perform("revoke", l);
              }}
            >
              Revoke access
            </button>
          </>
        }
      >
        <p style={{ margin: 0 }}>
          Any active portal session or child data feed for this link will lose permission immediately.
        </p>
      </ModalDialog>
    </div>
  );
}
