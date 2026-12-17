import { FieldValue, type Firestore } from "firebase-admin/firestore";
import { summarizeInlineEvidenceFields } from "./inlineEvidence.js";
import {
  AUDIT_COLLECTION,
  ParentAccessError,
  authorizeChildAccess,
  stripSensitiveFields,
  type VerifiedParentLink,
} from "./parentAccessService.js";

export type CategorySpec = {
  scope: string;
  collections: string[];
  label: string;
};

export const CHILD_CATEGORY_SPECS: Record<string, CategorySpec> = {
  overview: {
    scope: "profile:read",
    collections: ["meta", "devices", "device_heartbeats", "points_transactions", "daily_summary_snapshots"],
    label: "Linked student overview",
  },
  profile: { scope: "profile:read", collections: ["meta", "devices", "verified_places"], label: "Profile and account summary" },
  points: { scope: "points:read", collections: ["points_transactions", "daily_point_summaries", "meta"], label: "Points and transaction ledger" },
  coins: { scope: "coins:read", collections: ["coins_rewards", "rewards", "meta"], label: "Coins and reward history" },
  diet: { scope: "diet:read", collections: ["nutrition_meals", "health_domain_records"], label: "Meals, calories and nutrition" },
  hydration: { scope: "hydration:read", collections: ["hydration_records", "evidence"], label: "Hydration and water evidence" },
  workouts: { scope: "workouts:read", collections: ["workouts", "health_domain_records"], label: "Gym and workouts" },
  sleep: { scope: "sleep:read", collections: ["sleep_records", "health_domain_records"], label: "Sleep records" },
  attendance: { scope: "attendance:read", collections: ["attendance_records", "schedules"], label: "Hourly check-ins and college attendance" },
  exams: { scope: "exams:read", collections: ["bookings", "attendance_records"], label: "Exam attendance and bookings" },
  proofs: { scope: "proofs:read", collections: ["evidence"], label: "Submitted proofs and AI validation" },
  bookings: { scope: "bookings:read", collections: ["bookings"], label: "Travel, movie and exam bookings" },
  events: { scope: "events:read", collections: ["bookings", "schedules"], label: "Official events" },
  schedules: { scope: "schedules:read", collections: ["schedules"], label: "Wake-up and daily routines" },
  focus: { scope: "focus:read", collections: ["focus_sessions", "strict_sessions", "family_mode"], label: "Focus, Strict Session and Family Mode" },
  notes: { scope: "notes:read", collections: ["strict_session_notes", "strict_session_note_snapshots"], label: "Session notes" },
  locations: { scope: "locations:read", collections: ["verified_places", "attendance_records"], label: "Registered locations and geofence logs" },
  devices: { scope: "devices:read", collections: ["devices", "device_heartbeats"], label: "Connected Android and Windows devices" },
  "browser-monitoring": { scope: "browser-monitoring:read", collections: ["browser_monitoring"], label: "Browser extension and monitoring" },
  accessibility: { scope: "accessibility:read", collections: ["accessibility_history", "notification_events"], label: "Accessibility ON/OFF history" },
  restrictions: { scope: "restrictions:read", collections: ["restriction_events", "user_settings"], label: "App and website restriction history" },
  notifications: { scope: "notifications:read", collections: ["notifications_history", "notification_events"], label: "Notifications and alerts" },
  "chat-history": { scope: "chat-history:read", collections: ["assistant_conversations"], label: "StrictBot conversation history" },
  "sync-history": { scope: "sync-history:read", collections: ["device_heartbeats", "devices", "meta"], label: "Cross-device sync status" },
  audit: { scope: "audit:read", collections: ["audit_events"], label: "Child audit events" },
  "activity-feed": { scope: "activity-feed:read", collections: ["activity_events"], label: "Real-time child activity feed" },
  statistics: { scope: "statistics:read", collections: ["daily_summary_snapshots", "daily_point_summaries"], label: "Statistics and productivity" },
  reports: { scope: "reports:read", collections: ["daily_summary_snapshots", "daily_point_summaries"], label: "Daily, weekly and monthly reports" },
  timeline: { scope: "profile:read", collections: ["points_transactions", "evidence", "attendance_records", "focus_sessions", "accessibility_history", "audit_events"], label: "Unified activity timeline" },
};

const COLLECTION_READ_SCOPE: Record<string, string> = {
  meta: "profile:read",
  devices: "devices:read",
  device_heartbeats: "devices:read",
  points_transactions: "points:read",
  daily_point_summaries: "points:read",
  coins_rewards: "coins:read",
  rewards: "coins:read",
  nutrition_meals: "diet:read",
  health_domain_records: "diet:read",
  hydration_records: "hydration:read",
  workouts: "workouts:read",
  sleep_records: "sleep:read",
  attendance_records: "attendance:read",
  bookings: "bookings:read",
  schedules: "schedules:read",
  focus_sessions: "focus:read",
  strict_sessions: "focus:read",
  family_mode: "focus:read",
  strict_session_notes: "notes:read",
  strict_session_note_snapshots: "notes:read",
  verified_places: "locations:read",
  browser_monitoring: "browser-monitoring:read",
  accessibility_history: "accessibility:read",
  restriction_events: "restrictions:read",
  user_settings: "restrictions:read",
  notifications_history: "notifications:read",
  notification_events: "notifications:read",
  assistant_conversations: "chat-history:read",
  audit_events: "audit:read",
  daily_summary_snapshots: "reports:read",
  evidence: "proofs:read",
};

function rowDate(doc: Record<string, unknown>): string {
  const candidates = [doc.date, doc.tx_date, doc.schedule_date, doc.evidence_date, doc.score_date, doc.created_at, doc.timestamp, doc.updated_at];
  for (const val of candidates) {
    if (typeof val === "string" && /^\d{4}-\d{2}-\d{2}/.test(val.trim())) {
      return val.trim().slice(0, 10);
    }
  }
  return "";
}

async function readWorkspaceCollection(
  db: Firestore,
  childUid: string,
  collectionName: string,
  dateFilter?: string,
  limitCount: number = 120,
): Promise<Array<Record<string, unknown>>> {
  const wsRef = db.collection("workspaces").doc(childUid);
  if (collectionName === "meta") {
    const profile = await wsRef.collection("meta").doc("profile").get();
    if (!profile.exists) return [];
    return [{ id: profile.id, _collection: "meta", ...stripSensitiveFields(profile.data() || {}) }];
  }

  const snap = await wsRef.collection(collectionName).limit(limitCount).get();
  const rows = snap.docs.map((doc) => {
    const data = summarizeInlineEvidenceFields(stripSensitiveFields(doc.data() || {}));
    return {
      id: doc.id,
      _collection: collectionName,
      ...data,
    } as Record<string, unknown>;
  });

  const cleanDate = (dateFilter || "").trim();
  const filtered = cleanDate
    ? rows.filter((r) => {
        const d = rowDate(r);
        return !d || d === cleanDate;
      })
    : rows;

  return filtered.sort((a, b) => {
    const tA = String(a.updated_at || a.timestamp || a.created_at || a.submitted_at || "");
    const tB = String(b.updated_at || b.timestamp || b.created_at || b.submitted_at || "");
    return tB.localeCompare(tA);
  });
}

export async function fetchAuthorizedChildCategory(params: {
  db: Firestore;
  parentUid: string;
  parentEmail: string;
  childUid: string;
  category: string;
  date?: string;
}) {
  const catKey = (params.category || "overview").trim().toLowerCase();
  const spec = CHILD_CATEGORY_SPECS[catKey];
  if (!spec) {
    throw new ParentAccessError("UNKNOWN_CATEGORY", `Unsupported student data category '${catKey}'.`, 400);
  }

  const link: VerifiedParentLink = await authorizeChildAccess(
    params.db,
    params.parentUid,
    params.parentEmail,
    params.childUid,
    spec.scope,
  );

  // Only fetch subcollections whose read scope the student actually approved!
  const allowedCollections = spec.collections.filter((col) => {
    const reqScope = COLLECTION_READ_SCOPE[col] || spec.scope;
    return link.expandedScopes.has(reqScope) || link.expandedScopes.has(spec.scope);
  });

  const bucketed: Record<string, Array<Record<string, unknown>>> = {};
  await Promise.all(
    allowedCollections.map(async (col) => {
      bucketed[col] = await readWorkspaceCollection(params.db, link.childUid, col, params.date);
    }),
  );

  const profileDoc = (bucketed.meta || []).find((d) => d.id === "profile") || null;
  const devices = bucketed.devices || [];
  const heartbeats = bucketed.device_heartbeats || [];

  const allRecords = Object.entries(bucketed)
    .filter(([k]) => k !== "meta")
    .flatMap(([, list]) => list);

  const lastSyncAt =
    String(
      profileDoc?.updated_at ||
        heartbeats[0]?.last_frame_at ||
        heartbeats[0]?.updated_at ||
        devices[0]?.last_seen_at ||
        allRecords[0]?.updated_at ||
        "",
    ) || null;

  const sourceDevices = [
    ...new Set(
      [
        ...devices.map((d) => String(d.device_name || d.platform || d.device_id || "").trim()),
        ...allRecords.map((r) => String(r.source_device_id || r.device_id || "").trim()),
      ].filter(Boolean),
    ),
  ];

  const pointsRows = bucketed.points_transactions || [];
  const coinsRows = bucketed.coins_rewards || [];
  let workoutsRows = bucketed.workouts || [];
  if (!workoutsRows.length && (catKey === "overview" || catKey === "coins") && link.expandedScopes.has("workouts:read")) {
    workoutsRows = await readWorkspaceCollection(params.db, link.childUid, "workouts", undefined, 40);
  }
  const gymInvDoc =
    workoutsRows.find(
      (d) =>
        d.id === "gym_heart_inventory_current" ||
        d.entity_table === "gym_heart_inventory" ||
        typeof d.weekly_included_hearts === "number" ||
        typeof d.available_purchased_hearts === "number",
    ) ||
    coinsRows.find(
      (d) =>
        d.id === "gym_heart_inventory_current" ||
        d.entity_table === "gym_heart_inventory" ||
        typeof d.weekly_included_hearts === "number",
    ) ||
    null;

  const gymHearts = gymInvDoc
    ? (() => {
        const weeklyIncluded = Number(gymInvDoc.weekly_included_hearts ?? 3);
        const usedWeekly = Number(gymInvDoc.used_weekly_hearts ?? 0);
        const remainingWeekly = Number(
          gymInvDoc.remaining_weekly_hearts ?? Math.max(0, weeklyIncluded - usedWeekly),
        );
        const availablePurchased = Number(
          gymInvDoc.available_purchased_hearts ?? gymInvDoc.purchased_hearts ?? 0,
        );
        const lifetimePurchased = Number(gymInvDoc.lifetime_purchased_hearts ?? 0);
        const lifetimeConsumed = Number(gymInvDoc.lifetime_purchased_hearts_consumed ?? 0);
        const totalAvailable = Number(
          gymInvDoc.total_available_hearts ?? remainingWeekly + availablePurchased,
        );
        return {
          weeklyIncludedHearts: weeklyIncluded,
          usedWeeklyHearts: usedWeekly,
          remainingWeeklyHearts: remainingWeekly,
          availablePurchasedHearts: availablePurchased,
          lifetimePurchasedHearts: lifetimePurchased,
          lifetimePurchasedHeartsConsumed: lifetimeConsumed,
          totalAvailableHearts: totalAvailable,
          lastResetWeekKey: String(gymInvDoc.last_reset_week_key || gymInvDoc.last_reset_week || ""),
        };
      })()
    : null;

  const confirmedBalance = profileDoc?.confirmed_score ?? null;
  const provisionalPoints = pointsRows
    .filter((r) => String(r.ledger_state || "").toUpperCase() === "PROVISIONAL")
    .reduce((acc, r) => acc + Number(r.points || 0), 0);

  const latestSnap = (bucketed.daily_summary_snapshots || [])[0] || null;
  const summary = {
    studentUid: link.childUid,
    studentEmail: link.childEmail,
    studentName: link.childName || String(profileDoc?.display_name || ""),
    category: catKey,
    categoryLabel: spec.label,
    approvedScopes: link.approvedScopes,
    scopeVersion: link.scopeVersion,
    lastSyncAt,
    sourceDevices,
    confirmedPoints: confirmedBalance,
    provisionalPoints: pointsRows.length > 0 ? provisionalPoints : null,
    coinBalance: profileDoc?.coin_balance ?? (coinsRows[0]?.coin_balance ?? null),
    dailyProductivityPct:
      latestSnap?.productivity_pct ??
      latestSnap?.overall_productivity_pct ??
      profileDoc?.daily_productivity_pct ??
      null,
    deviceCount: devices.length,
    gymHearts,
  };

  return {
    authorized: true,
    summary,
    records: allRecords,
    collections: bucketed,
  };
}

export type ParentManageAction =
  | "approve_proof"
  | "reject_proof"
  | "adjust_points"
  | "update_schedule"
  | "send_device_command";

const ACTION_REQUIRED_SCOPE: Record<ParentManageAction, string> = {
  approve_proof: "proofs:review",
  reject_proof: "proofs:review",
  adjust_points: "points:adjust",
  update_schedule: "schedules:manage",
  send_device_command: "devices:manage",
};

export async function executeParentManagementAction(params: {
  db: Firestore;
  parentUid: string;
  parentEmail: string;
  childUid: string;
  action: ParentManageAction;
  payload: Record<string, unknown>;
}) {
  const requiredScope = ACTION_REQUIRED_SCOPE[params.action];
  if (!requiredScope) {
    throw new ParentAccessError("UNKNOWN_MANAGE_ACTION", "Unsupported parent management operation.", 400);
  }

  const link = await authorizeChildAccess(
    params.db,
    params.parentUid,
    params.parentEmail,
    params.childUid,
    requiredScope,
  );

  const wsRef = params.db.collection("workspaces").doc(link.childUid);
  const nowIso = new Date().toISOString();
  const nowMs = Date.now();
  let resultSummary: Record<string, unknown> = {};

  if (params.action === "approve_proof" || params.action === "reject_proof") {
    const evidenceId = String(params.payload.evidenceId || params.payload.submissionId || "").trim();
    const reasonNote = String(params.payload.reason || "").trim().slice(0, 300);
    if (!evidenceId) {
      throw new ParentAccessError("EVIDENCE_ID_REQUIRED", "Specify an evidence ID to review.", 400);
    }
    const evRef = wsRef.collection("evidence").doc(evidenceId);
    const evSnap = await evRef.get();
    if (!evSnap.exists) {
      throw new ParentAccessError("EVIDENCE_NOT_FOUND", "Target evidence record does not exist.", 404);
    }
    const isApprove = params.action === "approve_proof";
    const status = isApprove ? "APPROVED" : "REJECTED";
    const pointsAwarded = isApprove ? Number(params.payload.pointsAwarded ?? evSnap.get("points_awarded") ?? 0) : 0;

    await evRef.set(
      {
        validation_status: status,
        ai_validation_status: status,
        decision: status,
        reviewed_by: link.parentEmail,
        reviewed_at: nowIso,
        reason_note: reasonNote || (isApprove ? "Approved by linked parent" : "Rejected by linked parent"),
        points_awarded: pointsAwarded,
        updated_at: nowIso,
        server_version_ms: nowMs,
      },
      { merge: true },
    );

    if (isApprove && pointsAwarded > 0) {
      const txId = `parent_proof_${evidenceId}`;
      await wsRef.collection("points_transactions").doc(txId).set(
        {
          event_id: txId,
          tx_date: String(evSnap.get("date") || nowIso.slice(0, 10)),
          event_type: "PARENT_PROOF_APPROVAL",
          description: reasonNote || `Parent approved proof ${evidenceId}`,
          points: pointsAwarded,
          ledger_state: "CONFIRMED",
          actor_uid: link.parentUid,
          created_at: nowIso,
          server_version_ms: nowMs,
          entity_table: "points_transactions",
          entity_key: txId,
          user_id: link.childUid,
          source_device_id: "parent_portal",
        },
        { merge: true },
      );
    }
    resultSummary = { evidenceId, status, pointsAwarded };
  } else if (params.action === "adjust_points") {
    const delta = Number(params.payload.points);
    const reason = String(params.payload.reason || "").trim().slice(0, 240);
    const txId = String(params.payload.idempotencyKey || `parent_adj_${nowMs}`).trim().slice(0, 120);
    if (!Number.isFinite(delta) || delta === 0 || Math.abs(delta) > 500 || !reason) {
      throw new ParentAccessError(
        "INVALID_POINTS_ADJUSTMENT",
        "Provide a non-zero points delta (-500..500) and a reason.",
        400,
      );
    }
    const txRef = wsRef.collection("points_transactions").doc(txId);
    const txResult = await params.db.runTransaction(async (tx) => {
      const existing = await tx.get(txRef);
      if (existing.exists) return { duplicate: true, eventId: txId };
      tx.create(txRef, {
        event_id: txId,
        tx_date: String(params.payload.date || nowIso.slice(0, 10)),
        event_type: "PARENT_POINTS_ADJUSTMENT",
        description: reason,
        points: Math.trunc(delta),
        ledger_state: "CONFIRMED",
        actor_uid: link.parentUid,
        created_at: nowIso,
        server_version_ms: nowMs,
        entity_table: "points_transactions",
        entity_key: txId,
        user_id: link.childUid,
        source_device_id: "parent_portal",
      });
      return { duplicate: false, eventId: txId };
    });
    resultSummary = { ...txResult, points: Math.trunc(delta), reason };
  } else if (params.action === "update_schedule") {
    const scheduleId = String(params.payload.scheduleId || "").trim();
    if (!scheduleId) {
      throw new ParentAccessError("SCHEDULE_ID_REQUIRED", "Specify a scheduleId to update.", 400);
    }
    const updates: Record<string, unknown> = {
      updated_at: nowIso,
      server_version_ms: nowMs,
      modified_by_parent_email: link.parentEmail,
    };
    if (typeof params.payload.wake_up_time === "string") updates.wake_up_time = params.payload.wake_up_time.slice(0, 16);
    if (typeof params.payload.bath_time === "string") updates.bath_time = params.payload.bath_time.slice(0, 16);
    if (typeof params.payload.gym_time === "string") updates.gym_time = params.payload.gym_time.slice(0, 16);
    if (typeof params.payload.gym_enabled === "boolean") updates.gym_enabled = params.payload.gym_enabled;
    await wsRef.collection("schedules").doc(scheduleId).set(updates, { merge: true });
    resultSummary = { scheduleId, updated: true };
  } else if (params.action === "send_device_command") {
    const cmdType = String(params.payload.commandType || "").trim().toUpperCase();
    if (!["SYNC_NOW", "LOCK_BROWSER_EXTENSION", "REFRESH_DEVICE_POLICY"].includes(cmdType)) {
      throw new ParentAccessError("UNSUPPORTED_COMMAND", "Unsupported parent device command.", 400);
    }
    const cmdId = `pcmd_${nowMs}_${link.parentUid.slice(0, 6)}`;
    await wsRef.collection("admin_commands").doc(cmdId).set({
      command_id: cmdId,
      command_type: cmdType,
      status: "QUEUED",
      created_by_uid: link.parentUid,
      created_by_email: link.parentEmail,
      created_at: nowIso,
      created_at_ms: nowMs,
      updated_at: nowIso,
      server_version_ms: nowMs,
    });
    resultSummary = { commandId: cmdId, commandType: cmdType, status: "QUEUED" };
  }

  await params.db.collection(AUDIT_COLLECTION).add({
    action: `PARENT_MANAGEMENT_${params.action.toUpperCase()}`,
    linkId: link.linkId,
    parentUid: link.parentUid,
    parentEmail: link.parentEmail,
    childUid: link.childUid,
    childEmail: link.childEmail,
    requiredScope,
    resultSummary,
    createdAt: FieldValue.serverTimestamp(),
  });

  await wsRef.collection("audit_events").add({
    action_type: `PARENT_${params.action.toUpperCase()}`,
    actor_uid: link.parentUid,
    actor_email: link.parentEmail,
    target_child_uid: link.childUid,
    details: resultSummary,
    timestamp: nowIso,
    server_version_ms: nowMs,
    user_id: link.childUid,
  });

  return {
    success: true,
    action: params.action,
    childUid: link.childUid,
    ...resultSummary,
  };
}
