import { useCallback, useEffect, useState } from "react";
import type { User } from "firebase/auth";
import {
  Activity, Bell, CalendarDays, CheckCircle2, ClipboardCheck, Clock, Coins,
  FileCheck2, FileText, Gauge, HeartPulse, MapPin, Monitor, ShieldAlert,
  Sparkles, Utensils, Droplets, Dumbbell, Moon, Lock, Calendar, Eye, X, XCircle,
} from "lucide-react";
import {
  api,
  fetchAuthorizedEvidenceFile,
  type ChildDataResponse,
  type LinkedChild,
} from "./api";
import { StudentContext, KpiRow, SectionChips, StatusPill, type StatusTone } from "./forest/Shell";
import { DataTable, type Column } from "./forest/DataTable";
import { ModalDialog } from "./forest/ModalDialog";
import { extractStructuredFields, formatStructuredRecord } from "./forest/recordFormatters";
import "./forest/pages.css";

type GymHeartSummary = {
  weeklyIncludedHearts: number;
  usedWeeklyHearts: number;
  remainingWeeklyHearts: number;
  availablePurchasedHearts: number;
  lifetimePurchasedHearts: number;
  lifetimePurchasedHeartsConsumed: number;
  totalAvailableHearts: number;
  lastResetWeekKey?: string;
};

type ExtendedChildDataResponse = ChildDataResponse & {
  summary: ChildDataResponse["summary"] & {
    gymHearts?: GymHeartSummary | null;
  };
};

type CategoryTab = {
  id: string;
  label: string;
  requiredScope: string;
  icon: typeof Activity;
};

const STUDENT_TABS: CategoryTab[] = [
  { id: "overview", label: "Overview", requiredScope: "profile:read", icon: Activity },
  { id: "activity-feed", label: "Child Activity Feed", requiredScope: "activity-feed:read", icon: Activity },
  { id: "timeline", label: "Unified Timeline", requiredScope: "profile:read", icon: Clock },
  { id: "points", label: "Points Ledger", requiredScope: "points:read", icon: Coins },
  { id: "coins", label: "Coins & Rewards", requiredScope: "coins:read", icon: Coins },
  { id: "proofs", label: "Proof Validation", requiredScope: "proofs:read", icon: FileCheck2 },
  { id: "attendance", label: "Attendance & Routines", requiredScope: "attendance:read", icon: ClipboardCheck },
  { id: "schedules", label: "Schedules", requiredScope: "schedules:read", icon: Calendar },
  { id: "diet", label: "Diet & Meals", requiredScope: "diet:read", icon: Utensils },
  { id: "hydration", label: "Hydration", requiredScope: "hydration:read", icon: Droplets },
  { id: "workouts", label: "Gym & Workouts", requiredScope: "workouts:read", icon: Dumbbell },
  { id: "sleep", label: "Sleep", requiredScope: "sleep:read", icon: Moon },
  { id: "focus", label: "Focus & Sessions", requiredScope: "focus:read", icon: Gauge },
  { id: "accessibility", label: "Accessibility ON/OFF", requiredScope: "accessibility:read", icon: ShieldAlert },
  { id: "devices", label: "Devices & Sync", requiredScope: "devices:read", icon: Monitor },
  { id: "browser-monitoring", label: "Browser Monitoring", requiredScope: "browser-monitoring:read", icon: Lock },
  { id: "restrictions", label: "Restrictions", requiredScope: "restrictions:read", icon: Lock },
  { id: "locations", label: "Locations", requiredScope: "locations:read", icon: MapPin },
  { id: "bookings", label: "Bookings & Events", requiredScope: "bookings:read", icon: CalendarDays },
  { id: "notes", label: "Session Notes", requiredScope: "notes:read", icon: FileText },
  { id: "notifications", label: "Notifications", requiredScope: "notifications:read", icon: Bell },
  { id: "chat-history", label: "Assistant Chat", requiredScope: "chat-history:read", icon: Sparkles },
  { id: "statistics", label: "Statistics & Reports", requiredScope: "statistics:read", icon: Gauge },
  { id: "audit", label: "Audit Events", requiredScope: "audit:read", icon: HeartPulse },
];

const ACTIVITY_SUBFILTERS: Array<{ id: string; label: string }> = [
  { id: "all", label: "All activities" },
  { id: "attendance", label: "Attendance" },
  { id: "camera_verification", label: "Camera verification" },
  { id: "hourly_checkin", label: "Hourly check-ins" },
  { id: "hydration", label: "Hydration" },
  { id: "diet", label: "Diet" },
  { id: "gym", label: "Gym" },
  { id: "health_evidence", label: "Health evidence" },
  { id: "strict_session", label: "Strict Session" },
  { id: "exams_travel", label: "Exams & travel" },
  { id: "points_coins", label: "Points & Coins" },
];

export default function LinkedStudentDashboard({
  user,
  linkedChild,
  categoryOverride,
  onCategoryChange,
}: {
  user: User;
  linkedChild: LinkedChild;
  categoryOverride?: string;
  onCategoryChange?: (nextCategory: string) => void;
}) {
  const [category, setCategory] = useState(categoryOverride || "overview");
  const [activityFilter, setActivityFilter] = useState("all");
  const [dateFilter, setDateFilter] = useState("");
  const [data, setData] = useState<ExtendedChildDataResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState("");
  const [actionError, setActionError] = useState("");
  const [actionNotice, setActionNotice] = useState("");

  const [previewUrl, setPreviewUrl] = useState("");
  const [previewLabel, setPreviewLabel] = useState("");
  const [previewFidelity, setPreviewFidelity] = useState("");

  const [pointsModalOpen, setPointsModalOpen] = useState(false);
  const [pointsDelta, setPointsDelta] = useState("10");
  const [pointsReason, setPointsReason] = useState("Parent verified completion");

  const [rejectTargetId, setRejectTargetId] = useState<string | null>(null);
  const [rejectReason, setRejectReason] = useState("Evidence does not match slot requirements");
  const [submitting, setSubmitting] = useState(false);

  useEffect(() => {
    if (categoryOverride) setCategory(categoryOverride);
  }, [categoryOverride]);

  const loadData = useCallback(
    async (silent = false) => {
      if (!silent) setLoading(true);
      setLoadError("");
      try {
        const token = await user.getIdToken();
        const params = new URLSearchParams({
          childUid: linkedChild.childUid,
          category,
        });
        if (dateFilter.trim()) params.set("date", dateFilter.trim());
        const res = await api<ExtendedChildDataResponse>(`/api/parent-data?${params.toString()}`, token);
        setData(res);
      } catch (e) {
        if (!silent) {
          setLoadError(e instanceof Error ? e.message : "Could not load synchronized student records.");
          setData(null);
        }
      } finally {
        if (!silent) setLoading(false);
      }
    },
    [user, linkedChild.childUid, category, dateFilter],
  );

  useEffect(() => {
    void loadData(false);
  }, [loadData]);

  // Real-time polling subscription when inspecting the live Child Activity Feed
  useEffect(() => {
    if (category !== "activity-feed") return;
    const timer = window.setInterval(() => {
      void loadData(true);
    }, 15_000);
    return () => window.clearInterval(timer);
  }, [category, loadData]);

  useEffect(() => {
    return () => {
      if (previewUrl) URL.revokeObjectURL(previewUrl);
    };
  }, [previewUrl]);

  const approvedSet = new Set(linkedChild.scopes || []);
  const canReviewProofs = approvedSet.has("proofs:review");
  const canAdjustPoints = approvedSet.has("points:adjust");
  const canManageDevices = approvedSet.has("devices:manage");

  const runManage = async (action: string, payload: Record<string, unknown>) => {
    setActionNotice("");
    setActionError("");
    setSubmitting(true);
    try {
      const token = await user.getIdToken();
      const res = await api<{ message?: string; status?: string }>("/api/parent-data", token, {
        method: "POST",
        body: JSON.stringify({ childUid: linkedChild.childUid, action, payload }),
      });
      setActionNotice(res.message || `Action ${action} completed (${res.status || "OK"}).`);
      await loadData(false);
    } catch (e) {
      setActionError(e instanceof Error ? e.message : "Action failed.");
    } finally {
      setSubmitting(false);
    }
  };

  const openEvidenceImage = async (evidenceId: string, storagePath?: string) => {
    setActionError("");
    try {
      const token = await user.getIdToken();
      if (previewUrl) URL.revokeObjectURL(previewUrl);
      const file = await fetchAuthorizedEvidenceFile(token, linkedChild.childUid, evidenceId, storagePath);
      setPreviewUrl(file.url);
      setPreviewLabel(file.evidenceId || evidenceId || storagePath || "Evidence");
      setPreviewFidelity(file.syncFidelity);
    } catch (e) {
      setActionError(e instanceof Error ? e.message : "Evidence image unavailable.");
    }
  };

  const handleChipSelect = (nextId: string) => {
    setCategory(nextId);
    onCategoryChange?.(nextId);
  };

  const summary = data?.summary;
  const fallbackGymDoc =
    (data?.collections?.workouts || []).find(
      (d) =>
        d.id === "gym_heart_inventory_current" ||
        d.entity_table === "gym_heart_inventory" ||
        typeof d.weekly_included_hearts === "number" ||
        typeof d.available_purchased_hearts === "number",
    ) ||
    (data?.collections?.coins_rewards || []).find(
      (d) =>
        d.id === "gym_heart_inventory_current" ||
        d.entity_table === "gym_heart_inventory" ||
        typeof d.weekly_included_hearts === "number",
    ) ||
    null;

  const gymHearts: GymHeartSummary | null =
    summary?.gymHearts ??
    (fallbackGymDoc
      ? {
          weeklyIncludedHearts: Number(fallbackGymDoc.weekly_included_hearts ?? 3),
          usedWeeklyHearts: Number(fallbackGymDoc.used_weekly_hearts ?? 0),
          remainingWeeklyHearts: Number(
            fallbackGymDoc.remaining_weekly_hearts ??
              Math.max(
                0,
                Number(fallbackGymDoc.weekly_included_hearts ?? 3) -
                  Number(fallbackGymDoc.used_weekly_hearts ?? 0),
              ),
          ),
          availablePurchasedHearts: Number(
            fallbackGymDoc.available_purchased_hearts ?? fallbackGymDoc.purchased_hearts ?? 0,
          ),
          lifetimePurchasedHearts: Number(fallbackGymDoc.lifetime_purchased_hearts ?? 0),
          lifetimePurchasedHeartsConsumed: Number(
            fallbackGymDoc.lifetime_purchased_hearts_consumed ?? 0,
          ),
          totalAvailableHearts: Number(
            fallbackGymDoc.total_available_hearts ??
              Math.max(
                0,
                Number(fallbackGymDoc.weekly_included_hearts ?? 3) -
                  Number(fallbackGymDoc.used_weekly_hearts ?? 0),
              ) +
                Number(
                  fallbackGymDoc.available_purchased_hearts ?? fallbackGymDoc.purchased_hearts ?? 0,
                ),
          ),
          lastResetWeekKey: String(
            fallbackGymDoc.last_reset_week_key || fallbackGymDoc.last_reset_week || "",
          ),
        }
      : null);

  const rawRecords = data?.records || [];
  const filteredRecords =
    category === "activity-feed" && activityFilter !== "all"
      ? rawRecords.filter((r) => String(r.event_category || r.activity_category || "").toLowerCase() === activityFilter)
      : rawRecords;

  type Row = {
    raw: Record<string, unknown>;
    rawCollection: string;
    id: string;
    collection: string;
    kind?: string;
    time?: string;
    status: string;
    tone: StatusTone;
    details: string;
    metaChips: string[];
    storagePath: string;
    evidenceId: string;
    hasPreviewImage: boolean;
    syncFidelity?: string;
    syncFidelityLabel?: string;
    uploadProvider?: string;
    acknowledgedAt?: string;
    analysisState?: string;
  };

  const rows: Row[] = filteredRecords.slice(0, 120).map((row, idx) => {
    const formatted = formatStructuredRecord(row, category, idx);
    return {
      raw: row,
      rawCollection: String(row._collection || row.entity_table || category),
      ...formatted,
    };
  });

  const proofCounts =
    category === "proofs" && rows.length > 0
      ? rows.reduce(
          (acc, r) => {
            const st = r.status.toUpperCase();
            if (st.includes("APPROVED") || st === "VALID" || st === "VERIFIED") acc.approved += 1;
            else if (st.includes("REJECT") || st === "DENIED") acc.rejected += 1;
            else acc.pending += 1;
            return acc;
          },
          { approved: 0, pending: 0, rejected: 0 },
        )
      : null;

  const num = (v: number | null | undefined) => (v === null || v === undefined ? undefined : v);

  const columns: Column<Row>[] = [
    {
      key: "collection",
      header: "Collection / Kind",
      render: (r) => (
        <div>
          <b>{r.collection}</b>
          {r.kind && <div style={{ fontSize: "10.5px", color: "var(--sr-text-muted)" }}>{r.kind}</div>}
        </div>
      ),
    },
    { key: "time", header: "Date / Time", render: (r) => r.time || "—" },
    {
      key: "status",
      header: "Status",
      render: (r) => <StatusPill tone={r.tone}>{r.status}</StatusPill>,
    },
    {
      key: "details",
      header: "Details",
      render: (r) => {
        const showEvidenceTelemetry =
          category === "proofs" ||
          category === "attendance" ||
          category === "timeline" ||
          r.rawCollection === "evidence";
        return (
          <div className="sr-cell-details" title={r.details}>
            <div className="sr-cell-title">{r.details || "—"}</div>
            {(r.metaChips.length > 0 || (showEvidenceTelemetry && (r.syncFidelityLabel || r.uploadProvider || r.acknowledgedAt || r.analysisState))) && (
              <div className="sr-cell-chips">
                {r.metaChips.map((chip, idx) => (
                  <span key={`${chip}_${idx}`}>{chip}</span>
                ))}
                {showEvidenceTelemetry && r.syncFidelityLabel && <span>{r.syncFidelityLabel}</span>}
                {showEvidenceTelemetry && r.uploadProvider && <span>{r.uploadProvider}</span>}
                {showEvidenceTelemetry && r.acknowledgedAt && <span>Ack: {r.acknowledgedAt}</span>}
                {showEvidenceTelemetry && r.analysisState && <span>AI: {r.analysisState}</span>}
              </div>
            )}
          </div>
        );
      },
    },
    {
      key: "actions",
      header: "Actions",
      render: (r) => (
        <div className="sr-row-actions">
          {r.hasPreviewImage && (
            <button
              type="button"
              className="sr-btn"
              onClick={() => void openEvidenceImage(r.evidenceId, r.storagePath)}
            >
              <Eye size={13} aria-hidden /> Image
            </button>
          )}
          {r.rawCollection === "evidence" && canReviewProofs && r.status !== "APPROVED" && (
            <button
              type="button"
              className="sr-btn sr-btn-primary"
              disabled={submitting}
              onClick={() => void runManage("approve_proof", { evidenceId: r.evidenceId, pointsAwarded: 15 })}
            >
              Approve
            </button>
          )}
          {r.rawCollection === "evidence" && canReviewProofs && r.status !== "REJECTED" && (
            <button
              type="button"
              className="sr-btn sr-btn-danger"
              disabled={submitting}
              onClick={() => {
                setRejectReason("Evidence does not match slot requirements");
                setRejectTargetId(r.evidenceId);
              }}
            >
              Reject
            </button>
          )}
        </div>
      ),
    },
  ];

  const lastSync = summary?.lastSyncAt
    ? new Date(summary.lastSyncAt).toLocaleString("en-IN", { timeZone: "Asia/Kolkata" })
    : undefined;

  const chips = STUDENT_TABS.filter((t) => approvedSet.has(t.requiredScope)).map((t) => ({
    id: t.id,
    label: t.label,
    icon: t.icon,
  }));

  return (
    <div className="sr-page">
      <StudentContext
        email={summary?.studentEmail || linkedChild.childEmail}
        name={summary?.studentName || linkedChild.childName}
        lastSync={lastSync}
        devices={summary?.sourceDevices?.length ? summary.sourceDevices.join(", ") : undefined}
        date={dateFilter}
        onDateChange={setDateFilter}
        onRefresh={() => void loadData(false)}
        loading={loading}
      />

      <KpiRow
        items={[
          {
            label: "Confirmed Points",
            value: num(summary?.confirmedPoints),
            helper: summary?.provisionalPoints != null ? `Provisional: ${summary.provisionalPoints}` : "Provisional: —",
            icon: Coins,
          },
          {
            label: "Coin Balance",
            value: num(summary?.coinBalance),
            helper: "Authoritative wallet",
            icon: Sparkles,
          },
          {
            label: "Daily Productivity",
            value: summary?.dailyProductivityPct != null ? `${summary.dailyProductivityPct}%` : undefined,
            helper: "From saved snapshot",
            icon: Gauge,
          },
          {
            label: "Connected Devices",
            value: summary ? summary.deviceCount : undefined,
            helper: summary?.sourceDevices?.length ? summary.sourceDevices[0] : "Connected device identifier",
            icon: Monitor,
          },
        ]}
      />

      {actionNotice && (
        <div className="sr-alert is-ok" role="status">
          <div className="sr-alert-main"><CheckCircle2 size={16} aria-hidden /><span>{actionNotice}</span></div>
          <button type="button" className="sr-btn sr-icon-btn" aria-label="Dismiss notice" onClick={() => setActionNotice("")}>
            <X size={13} aria-hidden />
          </button>
        </div>
      )}

      {actionError && (
        <div className="sr-alert is-error" role="alert">
          <div className="sr-alert-main"><XCircle size={16} aria-hidden /><span>{actionError}</span></div>
          <button type="button" className="sr-btn sr-icon-btn" aria-label="Dismiss error" onClick={() => setActionError("")}>
            <X size={13} aria-hidden />
          </button>
        </div>
      )}

      <SectionChips chips={chips} activeId={category} onSelect={handleChipSelect} />

      {category === "activity-feed" && (
        <div className="sr-chips" role="group" aria-label="Activity event filter">
          {ACTIVITY_SUBFILTERS.map((f) => (
            <button
              key={f.id}
              type="button"
              className="sr-pill-btn"
              aria-pressed={activityFilter === f.id}
              onClick={() => setActivityFilter(f.id)}
            >
              {f.label}
            </button>
          ))}
        </div>
      )}

      {proofCounts && (
        <div className="sr-card sr-proof-stats">
          <span className="sr-eyebrow">PROOF VERIFICATION SUMMARY</span>
          <div className="sr-proof-counts">
            <StatusPill tone="success">Approved: {proofCounts.approved}</StatusPill>
            <StatusPill tone="warning">Pending / Review: {proofCounts.pending}</StatusPill>
            <StatusPill tone="danger">Rejected: {proofCounts.rejected}</StatusPill>
            <StatusPill tone="neutral">Processed: {rows.length}</StatusPill>
          </div>
        </div>
      )}

      {gymHearts && (category === "overview" || category === "coins" || category === "workouts") && (
        <div className="sr-card sr-proof-stats">
          <span className="sr-eyebrow">GYM MODE HEART INVENTORY</span>
          <div className="sr-proof-counts">
            <StatusPill tone="success">
              Weekly Free: {gymHearts.remainingWeeklyHearts}/{gymHearts.weeklyIncludedHearts}
            </StatusPill>
            <StatusPill tone="info">
              Purchased Available: {gymHearts.availablePurchasedHearts}
            </StatusPill>
            <StatusPill tone="neutral">
              Lifetime Purchased: {gymHearts.lifetimePurchasedHearts}
            </StatusPill>
            <StatusPill tone="neutral">
              Purchased Consumed: {gymHearts.lifetimePurchasedHeartsConsumed}
            </StatusPill>
            <StatusPill tone="success">
              Total Hearts: {gymHearts.totalAvailableHearts}
            </StatusPill>
          </div>
        </div>
      )}

      {(canAdjustPoints || canManageDevices) && (
        <div className="sr-toolbar">
          <div className="sr-toolbar-group">
            {canAdjustPoints && (
              <button
                type="button"
                className="sr-btn"
                disabled={submitting}
                onClick={() => {
                  setPointsDelta("10");
                  setPointsReason("Parent verified completion");
                  setPointsModalOpen(true);
                }}
              >
                Adjust Child Points
              </button>
            )}
            {canManageDevices && (
              <button
                type="button"
                className="sr-btn"
                disabled={submitting}
                onClick={() => void runManage("send_device_command", { commandType: "SYNC_NOW" })}
              >
                Trigger Child Device Cloud Sync
              </button>
            )}
          </div>
          {category === "activity-feed" && (
            <span className="sr-meta">Live polling active (15s) · Latest event first</span>
          )}
        </div>
      )}

      <DataTable<Row>
        caption={`${summary?.categoryLabel || category} records for ${linkedChild.childEmail}`}
        columns={columns}
        rows={rows}
        loading={loading}
        error={loadError || null}
        onRetry={() => void loadData(false)}
        rowKey={(r, i) => `${r.rawCollection}_${r.id}_${i}`}
        emptyTitle="No synchronized records available"
        emptyText={`No uploaded records were found in ${summary?.categoryLabel || category} for ${linkedChild.childEmail}. Once Android or Windows finishes syncing this category, real records appear here without fabricated values.`}
        renderExpanded={(r) => {
          const fields = extractStructuredFields(r.raw);
          return (
            <div>
              {fields.length > 0 && (
                <div className="sr-fields">
                  {fields.map(([k, v]) => (
                    <div key={k}>
                      {k}
                      <b>{v}</b>
                    </div>
                  ))}
                </div>
              )}
              <details className="sr-raw-details">
                <summary>Raw JSON record</summary>
                <pre className="sr-raw">{JSON.stringify(r.raw, null, 2)}</pre>
              </details>
            </div>
          );
        }}
      />

      <ModalDialog
        open={Boolean(previewUrl)}
        eyebrow={
          previewFidelity === "ORIGINAL_EVIDENCE_SYNCED"
            ? "AUTHORIZED EVIDENCE PREVIEW · ORIGINAL SYNCED"
            : previewFidelity === "INLINE_PREVIEW_SYNCED"
              ? "AUTHORIZED EVIDENCE PREVIEW · PREVIEW ONLY"
              : "AUTHORIZED EVIDENCE PREVIEW"
        }
        title={`Evidence: ${previewLabel}`}
        onClose={() => {
          if (previewUrl) URL.revokeObjectURL(previewUrl);
          setPreviewUrl("");
          setPreviewLabel("");
          setPreviewFidelity("");
        }}
        maxWidth={680}
        actions={
          <button
            type="button"
            className="sr-btn"
            onClick={() => {
              if (previewUrl) URL.revokeObjectURL(previewUrl);
              setPreviewUrl("");
              setPreviewLabel("");
              setPreviewFidelity("");
            }}
          >
            Close
          </button>
        }
      >
        {previewUrl && <img className="sr-modal-img" src={previewUrl} alt={previewLabel} />}
      </ModalDialog>

      <ModalDialog
        open={pointsModalOpen}
        eyebrow="AUDITED LEDGER ADJUSTMENT"
        title="Adjust child points"
        subtitle={`All adjustments for ${linkedChild.childEmail} are verified and recorded in the immutable audit log.`}
        onClose={() => setPointsModalOpen(false)}
        actions={
          <>
            <button type="button" className="sr-btn" autoFocus onClick={() => setPointsModalOpen(false)}>
              Cancel
            </button>
            <button
              type="submit"
              form="sr-points-form"
              className="sr-btn sr-btn-primary"
              disabled={submitting || !pointsReason.trim()}
            >
              {submitting ? "Applying…" : "Apply adjustment"}
            </button>
          </>
        }
      >
        <form
          id="sr-points-form"
          className="sr-form"
          onSubmit={(e) => {
            e.preventDefault();
            const parsed = Number(pointsDelta);
            if (!Number.isFinite(parsed) || parsed < -500 || parsed > 500 || parsed === 0) {
              setActionError("Points delta must be between -500 and 500 (non-zero).");
              setPointsModalOpen(false);
              return;
            }
            setPointsModalOpen(false);
            void runManage("adjust_points", { points: parsed, reason: pointsReason.trim() });
          }}
        >
          <label className="sr-form">
            <span className="sr-meta">Points delta (-500 to 500)</span>
            <input
              type="number"
              min={-500}
              max={500}
              value={pointsDelta}
              onChange={(e) => setPointsDelta(e.target.value)}
              required
            />
          </label>
          <label className="sr-form">
            <span className="sr-meta">Audit reason</span>
            <input
              type="text"
              value={pointsReason}
              onChange={(e) => setPointsReason(e.target.value)}
              placeholder="Reason for points adjustment"
              required
            />
          </label>
        </form>
      </ModalDialog>

      <ModalDialog
        open={Boolean(rejectTargetId)}
        eyebrow="PROOF REVIEW"
        title="Reject evidence proof?"
        subtitle="Provide a clear reason so the child sees why the evidence was rejected. No points are awarded."
        onClose={() => setRejectTargetId(null)}
        actions={
          <>
            <button type="button" className="sr-btn" autoFocus onClick={() => setRejectTargetId(null)}>
              Cancel
            </button>
            <button
              type="submit"
              form="sr-reject-form"
              className="sr-btn sr-btn-danger"
              disabled={submitting || !rejectReason.trim()}
            >
              {submitting ? "Rejecting…" : "Confirm rejection"}
            </button>
          </>
        }
      >
        <form
          id="sr-reject-form"
          className="sr-form"
          onSubmit={(e) => {
            e.preventDefault();
            const target = rejectTargetId;
            setRejectTargetId(null);
            if (target) {
              void runManage("reject_proof", { evidenceId: target, reason: rejectReason.trim() });
            }
          }}
        >
          <label className="sr-form">
            <span className="sr-meta">Rejection reason</span>
            <input
              type="text"
              value={rejectReason}
              onChange={(e) => setRejectReason(e.target.value)}
              placeholder="Explain why this evidence was rejected"
              required
            />
          </label>
        </form>
      </ModalDialog>
    </div>
  );
}
