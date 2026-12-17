import type { StatusTone } from "./Shell";

export type FormattedRecord = {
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

const COLLECTION_TITLES: Record<string, string> = {
  daily_summary_snapshots: "Daily summary",
  points_transactions: "Points ledger",
  daily_point_summaries: "Daily points",
  coins_rewards: "Coins & rewards",
  rewards: "Reward claim",
  evidence: "Proof evidence",
  attendance_records: "Attendance slot",
  schedules: "Routine schedule",
  nutrition_meals: "Meal entry",
  hydration_records: "Hydration log",
  workouts: "Gym & workout",
  sleep_records: "Sleep log",
  health_domain_records: "Health telemetry",
  focus_sessions: "Focus session",
  strict_sessions: "Strict Session",
  family_mode: "Family Mode",
  strict_session_notes: "Session note",
  strict_session_note_snapshots: "Note snapshot",
  verified_places: "Verified place",
  devices: "Device profile",
  device_heartbeats: "Device heartbeat",
  browser_monitoring: "Browser monitor",
  accessibility_history: "Accessibility log",
  restriction_events: "App restriction",
  user_settings: "Workspace setting",
  notifications_history: "Alert delivery",
  notification_events: "Notification event",
  assistant_conversations: "StrictBot message",
  bookings: "Prebooking",
  audit_events: "Audit event",
  activity_events: "Child activity",
  meta: "Workspace profile",
};

function cleanStr(v: unknown): string {
  if (v === undefined || v === null || v === "") return "";
  if (typeof v === "object") return "";
  return String(v).trim();
}

function formatIstDateOrMs(rawStr: unknown, rawMs?: unknown): string | undefined {
  const text = cleanStr(rawStr);
  if (text) {
    if (/^\d{4}-\d{2}-\d{2}$/.test(text)) return text;
    const ms = Date.parse(text);
    if (!Number.isNaN(ms)) {
      return new Date(ms).toLocaleString("en-IN", {
        timeZone: "Asia/Kolkata",
        year: "numeric",
        month: "2-digit",
        day: "2-digit",
        hour: "2-digit",
        minute: "2-digit",
        second: "2-digit",
        hour12: false,
      });
    }
    return text;
  }
  const tsMs = typeof rawMs === "number" ? rawMs : Number(rawMs || 0);
  if (Number.isFinite(tsMs) && tsMs > 1_600_000_000_000) {
    return new Date(tsMs).toLocaleString("en-IN", {
      timeZone: "Asia/Kolkata",
      year: "numeric",
      month: "2-digit",
      day: "2-digit",
      hour: "2-digit",
      minute: "2-digit",
      second: "2-digit",
      hour12: false,
    });
  }
  return undefined;
}

export function formatIstTimestamp(row: Record<string, unknown>): string | undefined {
  const candidates = [
    row.updated_at,
    row.timestamp,
    row.created_at,
    row.submitted_at,
    row.reviewed_at,
    row.last_frame_at,
    row.date,
    row.tx_date,
    row.schedule_date,
  ];
  for (const raw of candidates) {
    const formatted = formatIstDateOrMs(raw);
    if (formatted) return formatted;
  }
  return formatIstDateOrMs("", row.server_timestamp_ms ?? row.server_version_ms);
}

function resolveTone(status: string): StatusTone {
  const up = status.toUpperCase();
  if (/APPROVED|VALID|VERIFIED|CONFIRMED|COMPLETED|PASSED|ACTIVE|ONLINE|SYNCED|GRANTED|OPENED|OK/.test(up)) {
    return "success";
  }
  if (/REJECT|FAIL|DENIED|INTERRUPTED|MISSED|OFF|REVOKED|BLOCKED/.test(up)) {
    return "danger";
  }
  if (/PENDING|PROVISIONAL|REVIEW|QUEUED|AWAITING|CREATED|EXCUSED/.test(up)) {
    return "warning";
  }
  if (/RECEIVED|INFO|RECORDED/.test(up)) {
    return "info";
  }
  return "neutral";
}

export function formatStructuredRecord(
  row: Record<string, unknown>,
  fallbackCategory: string,
  index: number,
): FormattedRecord {
  const rawCol = cleanStr(row._collection || row.entity_table || fallbackCategory);
  const collection = COLLECTION_TITLES[rawCol] || rawCol || fallbackCategory;
  const subKind = cleanStr(row.record_kind || row.activity_type || row.event_category);
  const kind = subKind && subKind !== rawCol ? subKind : rawCol !== collection ? rawCol : undefined;

  const status =
    cleanStr(row.validation_status) ||
    cleanStr(row.verification_status) ||
    cleanStr(row.status) ||
    cleanStr(row.ledger_state) ||
    cleanStr(row.event_type) ||
    cleanStr(row.sync_status) ||
    "RECORDED";

  const tone = resolveTone(status);

  const primaryCandidates = [
    cleanStr(row.description),
    cleanStr(row.product_name),
    cleanStr(row.message),
    cleanStr(row.task_title) || cleanStr(row.task_code),
    cleanStr(row.title),
    cleanStr(row.dish_name),
    cleanStr(row.exam_name),
    cleanStr(row.movie_title),
    cleanStr(row.place_name),
    cleanStr(row.slot_label),
    cleanStr(row.package_name),
    cleanStr(row.reason),
    cleanStr(row.setting_key),
    cleanStr(row.device_connectivity),
    cleanStr(row.content),
    cleanStr(row.summary),
  ].filter(Boolean);

  let details = primaryCandidates[0] || "";
  if (!details && rawCol === "daily_summary_snapshots") {
    const pct = row.productivity_pct ?? row.daily_productivity_pct;
    const pts = row.points_net ?? row.confirmed_points;
    const d = cleanStr(row.date || row.id);
    details = [d ? `Summary ${d}` : "Daily snapshot", pct !== undefined ? `${pct}% productivity` : "", pts !== undefined ? `${pts} pts` : ""]
      .filter(Boolean)
      .join(" · ");
  } else if (!details && rawCol === "daily_point_summaries") {
    const d = cleanStr(row.date || row.id);
    const bal = row.net_points ?? row.confirmed_points ?? row.total_points;
    details = [d ? `Points summary ${d}` : "Daily points", bal !== undefined ? `Net: ${bal} pts` : ""].filter(Boolean).join(" · ");
  } else if (!details) {
    const label = cleanStr(row.entity_key || row.id || row.event_id);
    details = label ? `${collection} (${label})` : collection;
  }

  const chips: string[] = [];
  if (typeof row.points === "number" && row.points !== 0) {
    chips.push(`${row.points > 0 ? "+" : ""}${row.points} pts`);
  } else if (typeof row.points_awarded === "number" && row.points_awarded !== 0) {
    chips.push(`+${row.points_awarded} pts`);
  }
  if (typeof row.coins === "number" || typeof row.coin_delta === "number") {
    const c = (row.coins ?? row.coin_delta) as number;
    chips.push(`${c > 0 ? "+" : ""}${c} coins`);
  } else if (typeof row.price_coins_paid === "number" && row.price_coins_paid > 0) {
    chips.push(`-${row.price_coins_paid} coins`);
  }
  if (typeof row.hearts_delta === "number" && row.hearts_delta !== 0) {
    chips.push(`${row.hearts_delta > 0 ? "+" : ""}${row.hearts_delta} heart${Math.abs(row.hearts_delta) === 1 ? "" : "s"}`);
  } else if (typeof row.gym_hearts_granted === "number" && row.gym_hearts_granted > 0) {
    chips.push(`+${row.gym_hearts_granted} heart`);
  }
  const heartSource = cleanStr(row.heart_source);
  if (heartSource) chips.push(heartSource);
  const purchaseId = cleanStr(row.purchase_id);
  if (purchaseId) chips.push(`Receipt: ${purchaseId}`);
  const slot = cleanStr(row.slot_label || row.slot_id);
  if (slot && !details.includes(slot)) chips.push(slot);
  const sourceDevice = cleanStr(row.source_device_id || row.device_id);
  if (sourceDevice) chips.push(sourceDevice);
  const verdict = cleanStr(row.ai_verdict || row.decision);
  if (verdict && verdict.toUpperCase() !== status.toUpperCase()) chips.push(verdict);
  if (typeof row.amount_ml === "number") chips.push(`${row.amount_ml} ml`);
  if (typeof row.calories === "number") chips.push(`${row.calories} kcal`);

  const id = cleanStr(row.id || row.evidence_id || row.submission_id || row.event_id || row.entity_key) || String(index);
  const storagePath = cleanStr(row.storage_path || row.evidence_ref);
  const storageMode = cleanStr(row.storage_mode);
  const hasPreviewImage =
    Boolean(storagePath) ||
    Boolean(row.has_inline_payload) ||
    storageMode === "firestore_inline" ||
    storageMode === "firestore_inline_spark";

  const rawFidelity = cleanStr(row.sync_fidelity);
  const syncFidelity =
    rawFidelity ||
    (storageMode === "firestore_inline_spark" && hasPreviewImage ? "INLINE_PREVIEW_SYNCED" : "");
  const syncFidelityLabel =
    syncFidelity === "ORIGINAL_EVIDENCE_SYNCED"
      ? "Original Synced"
      : syncFidelity === "INLINE_PREVIEW_SYNCED"
        ? "Preview Only"
        : undefined;

  const uploadProvider =
    cleanStr(row.upload_provider) ||
    (storageMode === "firestore_inline" || storageMode === "firestore_inline_spark"
      ? "FIRESTORE_INLINE"
      : storagePath
        ? "CLOUD_STORAGE"
        : "");

  const acknowledgedAt = formatIstDateOrMs(row.acknowledged_at, row.acknowledged_at_ms);
  const analysisState = cleanStr(row.analysis_state || row.ai_validation_status);

  return {
    id,
    collection,
    kind,
    time: formatIstTimestamp(row),
    status,
    tone,
    details,
    metaChips: chips.slice(0, 4),
    storagePath,
    evidenceId: cleanStr(row.id || row.submission_id || row.evidence_id),
    hasPreviewImage,
    syncFidelity: syncFidelity || undefined,
    syncFidelityLabel,
    uploadProvider: uploadProvider || undefined,
    acknowledgedAt,
    analysisState: analysisState || undefined,
  };
}

const SENSITIVE_KEYS = new Set([
  "password",
  "refresh_token",
  "api_key",
  "private_key",
  "client_email",
  "inline_payload_b64",
  "inline_preview_b64",
]);

export function extractStructuredFields(raw: Record<string, unknown>): Array<[string, string]> {
  const out: Array<[string, string]> = [];
  for (const [k, v] of Object.entries(raw)) {
    if (k.startsWith("_") || SENSITIVE_KEYS.has(k.toLowerCase())) continue;
    if (v === null || v === undefined || v === "" || typeof v === "object") continue;
    out.push([k, String(v)]);
    if (out.length >= 12) break;
  }
  return out;
}
