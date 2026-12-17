import type { Firestore, QueryDocumentSnapshot } from "firebase-admin/firestore";
import { cleanEmail } from "./firebaseAdmin.js";
import { summarizeInlineEvidenceFields } from "./inlineEvidence.js";

export const REQUESTS_COLLECTION = "strictrecordsParentAccessRequests";
export const LINKS_COLLECTION = "strictrecordsParentChildLinks";
export const AUDIT_COLLECTION = "strictrecordsParentAccessAudit";
export const SCOPE_VERSION = 2;

export const SEPARATE_ACCOUNT_ERROR_MESSAGE =
  "Parent and student must use two separate verified StrictRecords accounts.";

export const READ_SCOPES = [
  "profile:read",
  "points:read",
  "coins:read",
  "diet:read",
  "hydration:read",
  "workouts:read",
  "sleep:read",
  "attendance:read",
  "exams:read",
  "proofs:read",
  "bookings:read",
  "events:read",
  "schedules:read",
  "focus:read",
  "notes:read",
  "locations:read",
  "devices:read",
  "browser-monitoring:read",
  "accessibility:read",
  "restrictions:read",
  "notifications:read",
  "chat-history:read",
  "sync-history:read",
  "audit:read",
  "statistics:read",
  "reports:read",
  "activity-feed:read",
] as const;

export const MANAGEMENT_SCOPES = [
  "proofs:review",
  "points:adjust",
  "schedules:manage",
  "diet:manage",
  "hydration:manage",
  "workouts:manage",
  "locations:manage",
  "devices:manage",
  "restrictions:manage",
  "bookings:manage",
  "chat-responses:manage",
] as const;

export const ALLOWED_SCOPES = [...READ_SCOPES, ...MANAGEMENT_SCOPES] as const;

const LEGACY_SCOPE_COMPAT: Record<string, string[]> = {
  "platform-access:read": ["restrictions:read", "browser-monitoring:read"],
  "platform-access:manage": ["restrictions:manage", "devices:manage"],
};

const SENSITIVE_KEY_PATTERN =
  /^(password|passcode|refresh_?token|id_?token|access_?token|api_?key|private_?key|client_?email|service_?account|secret|fcm_?token|device_?token|admin_?pin)$/i;

export class ParentAccessError extends Error {
  constructor(
    public readonly code: string,
    message: string,
    public readonly statusCode: number = 403,
  ) {
    super(message);
  }
}

export function deterministicLinkId(parentUid: string, childUid: string): string {
  return encodeURIComponent(`${parentUid}_${childUid}`);
}

export function validateParentChildIdentityPair(params: {
  parentUid: string;
  parentEmail: string;
  childUid?: string | null;
  childEmail: string;
  parentEmailVerified?: boolean;
}): void {
  const pEmail = cleanEmail(params.parentEmail);
  const cEmail = cleanEmail(params.childEmail);
  if (!params.parentEmailVerified) {
    throw new ParentAccessError(
      "EMAIL_NOT_VERIFIED",
      "Verify this email address before requesting or accepting parent access.",
      403,
    );
  }
  if (!pEmail || !cEmail || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(cEmail) || cEmail.length > 254) {
    throw new ParentAccessError(
      "INVALID_CHILD_EMAIL",
      "Enter a valid child account email address.",
      400,
    );
  }
  if (pEmail === cEmail) {
    throw new ParentAccessError("SAME_ACCOUNT", SEPARATE_ACCOUNT_ERROR_MESSAGE, 400);
  }
  if (params.childUid && params.parentUid === params.childUid) {
    throw new ParentAccessError("SAME_ACCOUNT", SEPARATE_ACCOUNT_ERROR_MESSAGE, 400);
  }
}

export function expandApprovedScopes(rawScopes: unknown): Set<string> {
  const out = new Set<string>();
  if (!Array.isArray(rawScopes)) return out;
  rawScopes.forEach((entry) => {
    if (typeof entry !== "string") return;
    const s = entry.trim();
    if (!s) return;
    out.add(s);
    const compat = LEGACY_SCOPE_COMPAT[s];
    if (compat) compat.forEach((mapped) => out.add(mapped));
  });
  return out;
}

export function stripSensitiveFields<T>(value: T): T {
  if (Array.isArray(value)) {
    return value.map((item) => stripSensitiveFields(item)) as unknown as T;
  }
  if (value && typeof value === "object") {
    if ("toDate" in value && typeof (value as { toDate?: unknown }).toDate === "function") {
      return (value as { toDate: () => Date }).toDate().toISOString() as unknown as T;
    }
    const clean: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
      if (SENSITIVE_KEY_PATTERN.test(k)) continue;
      clean[k] = stripSensitiveFields(v);
    }
    return summarizeInlineEvidenceFields(clean) as T;
  }
  return value;
}

export type VerifiedParentLink = {
  linkId: string;
  parentUid: string;
  parentEmail: string;
  childUid: string;
  childEmail: string;
  childName: string;
  approvedScopes: string[];
  expandedScopes: Set<string>;
  scopeVersion: number;
  acceptedAt: string | null;
};

// Short-lived per-instance cache only; immediately deleted on revoke and re-verified against Firestore on miss.
const linkPermissionCache = new Map<string, { fetchedAt: number; link: VerifiedParentLink }>();
const CACHE_TTL_MS = 0; // Always revalidate directly against Firestore on protected requests per security policy.

export function invalidateParentLinkCache(parentUid: string, childUid: string): void {
  linkPermissionCache.delete(`${parentUid}:${childUid}`);
}

export async function authorizeChildAccess(
  db: Firestore,
  parentUid: string,
  parentEmail: string,
  childUid: string,
  requiredScope: string,
): Promise<VerifiedParentLink> {
  const cleanChildUid = String(childUid || "").trim();
  const cleanParentUid = String(parentUid || "").trim();
  const cleanParentEmail = cleanEmail(parentEmail);

  if (!cleanChildUid) {
    throw new ParentAccessError("CHILD_UID_REQUIRED", "Specify the target linked student UID.", 400);
  }
  if (!cleanParentUid || cleanParentUid === cleanChildUid) {
    throw new ParentAccessError("SAME_ACCOUNT", SEPARATE_ACCOUNT_ERROR_MESSAGE, 403);
  }

  const cacheKey = `${cleanParentUid}:${cleanChildUid}`;
  const cached = CACHE_TTL_MS > 0 ? linkPermissionCache.get(cacheKey) : undefined;
  let linkData: VerifiedParentLink | null =
    cached && Date.now() - cached.fetchedAt < CACHE_TTL_MS ? cached.link : null;

  if (!linkData) {
    const linkId = deterministicLinkId(cleanParentUid, cleanChildUid);
    const snap = await db.collection(LINKS_COLLECTION).doc(linkId).get();
    if (!snap.exists) {
      throw new ParentAccessError(
        "PARENT_LINK_REQUIRED",
        "No active student-approved parent link exists for this account.",
        403,
      );
    }
    const status = String(snap.get("status") || "");
    if (status !== "ACTIVE") {
      throw new ParentAccessError(
        "PARENT_ACCESS_REVOKED",
        "Parent access is inactive or has been revoked by the student.",
        403,
      );
    }

    const recordParentUid = String(snap.get("parentUid") || "").trim();
    const recordChildUid = String(snap.get("childUid") || "").trim();
    const recordParentEmail = cleanEmail(snap.get("parentEmail"));
    const recordChildEmail = cleanEmail(snap.get("childEmail"));

    if (
      recordParentUid !== cleanParentUid ||
      recordChildUid !== cleanChildUid ||
      recordParentUid === recordChildUid ||
      !recordParentEmail ||
      !recordChildEmail ||
      recordParentEmail === recordChildEmail ||
      (cleanParentEmail && recordParentEmail !== cleanParentEmail)
    ) {
      throw new ParentAccessError("UNAUTHORIZED_CHILD_LINK", SEPARATE_ACCOUNT_ERROR_MESSAGE, 403);
    }

    const approvedRaw = Array.isArray(snap.get("approvedScopes")) ? (snap.get("approvedScopes") as string[]) : [];
    const expanded = expandApprovedScopes(approvedRaw);
    const acceptedRaw = snap.get("acceptedAt");
    const acceptedAt =
      acceptedRaw && typeof acceptedRaw === "object" && "toDate" in acceptedRaw
        ? (acceptedRaw as { toDate: () => Date }).toDate().toISOString()
        : null;

    linkData = {
      linkId: snap.id,
      parentUid: recordParentUid,
      parentEmail: recordParentEmail,
      childUid: recordChildUid,
      childEmail: recordChildEmail,
      childName: String(snap.get("childName") || ""),
      approvedScopes: approvedRaw,
      expandedScopes: expanded,
      scopeVersion: Number(snap.get("scopeVersion") || 1),
      acceptedAt,
    };
  }

  if (requiredScope && !linkData.expandedScopes.has(requiredScope)) {
    throw new ParentAccessError(
      "SCOPE_NOT_GRANTED",
      `The student has not shared permission '${requiredScope}'.`,
      403,
    );
  }

  return linkData;
}

export function serializeDoc(doc: QueryDocumentSnapshot) {
  const value = doc.data() || {};
  return {
    id: doc.id,
    ...stripSensitiveFields(value),
  };
}
