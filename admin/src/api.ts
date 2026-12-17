export type AdminRole = "OWNER" | "ADMIN" | "PARENT" | "READ_ONLY" | "USER";

export type LinkedChild = {
  linkId: string;
  childUid: string;
  childEmail: string;
  childName?: string;
  scopes: string[];
  scopeVersion?: number;
  linkedAt?: string | null;
};

export type AdminSession = {
  uid: string;
  email: string;
  displayName?: string;
  role: AdminRole;
  permissions: string[];
  linkedChildren?: LinkedChild[];
  emailVerified?: boolean;
  appOwnerRegistered?: boolean;
  appOwnerEmail?: string;
  studentAccountEmail?: string;
  accountType?: "STUDENT" | "PARENT" | "STANDARD";
};

export type ChildDataResponse = {
  authorized: boolean;
  summary: {
    studentUid: string;
    studentEmail: string;
    studentName: string;
    category: string;
    categoryLabel: string;
    approvedScopes: string[];
    scopeVersion: number;
    lastSyncAt: string | null;
    sourceDevices: string[];
    confirmedPoints: number | null;
    provisionalPoints: number | null;
    coinBalance: number | null;
    dailyProductivityPct: number | null;
    deviceCount: number;
  };
  records: Array<Record<string, unknown>>;
  collections: Record<string, Array<Record<string, unknown>>>;
};

const base = (import.meta.env.VITE_STRICTRECORDS_API_BASE_URL || "").replace(/\/$/, "");
export const apiConfigured = true;

export class ApiError extends Error {
  constructor(message: string, public status: number, public isNetworkError = false) {
    super(message);
  }
}

const DEFAULT_API_TIMEOUT_MS = 15000;

export async function api<T>(path: string, token: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers);
  headers.set("Authorization", "Bearer " + token);
  if (init.body && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }

  const controller = new AbortController();
  const timeoutId = setTimeout(() => controller.abort(), DEFAULT_API_TIMEOUT_MS);
  const externalSignal = init.signal;
  if (externalSignal) {
    if (externalSignal.aborted) {
      controller.abort();
    } else {
      externalSignal.addEventListener("abort", () => controller.abort(), { once: true });
    }
  }

  let response: Response;
  try {
    response = await fetch(base + path, {
      ...init,
      headers,
      credentials: "omit",
      cache: "no-store",
      signal: controller.signal,
    });
  } catch (err) {
    if (err instanceof DOMException && err.name === "AbortError") {
      throw new ApiError("Request timed out. Unable to connect to StrictRecords.", 408, true);
    }
    throw new ApiError("Unable to connect to StrictRecords. Check your internet connection.", 0, true);
  } finally {
    clearTimeout(timeoutId);
  }

  const payload = await response.json().catch(() => ({}));
  if (!response.ok) {
    throw new ApiError(payload?.message || payload?.error || ("Request failed (" + response.status + ")"), response.status);
  }
  return payload as T;
}

export async function verifyAdminSession(token: string): Promise<AdminSession> {
  return api<AdminSession>("/api/admin/session", token);
}

export type AuthorizedEvidenceFileResult = {
  url: string;
  syncFidelity: string;
  evidenceId: string;
};

export async function fetchAuthorizedEvidenceFile(
  token: string,
  childUid: string,
  evidenceId: string,
  storagePath?: string,
): Promise<AuthorizedEvidenceFileResult> {
  const params = new URLSearchParams({ childUid });
  const cleanEvidenceId = evidenceId.trim();
  const cleanPath = (storagePath || "").trim();
  if (cleanEvidenceId) params.set("evidenceId", cleanEvidenceId);
  if (cleanPath) params.set("path", cleanPath);
  const response = await fetch(`${base}/api/evidence-file?${params.toString()}`, {
    headers: { Authorization: "Bearer " + token },
    credentials: "omit",
    cache: "no-store",
  });
  if (!response.ok) {
    const err = await response.json().catch(() => ({}));
    throw new Error(err?.message || err?.error || "Could not load evidence file.");
  }
  const blob = await response.blob();
  return {
    url: URL.createObjectURL(blob),
    syncFidelity: response.headers.get("X-StrictRecords-Sync-Fidelity") || "",
    evidenceId: response.headers.get("X-StrictRecords-Evidence-Id") || cleanEvidenceId,
  };
}

export async function fetchAuthorizedEvidenceBlob(
  token: string,
  childUid: string,
  evidenceId: string,
  storagePath?: string,
): Promise<string> {
  const result = await fetchAuthorizedEvidenceFile(token, childUid, evidenceId, storagePath);
  return result.url;
}
