import { createHash } from "node:crypto";

export type InlineEvidenceDecodeSuccess = {
  ok: true;
  buffer: Buffer;
  mimeType: string;
  syncFidelity: string;
  sha256: string;
  evidenceId: string;
};

export type InlineEvidenceDecodeFailure = {
  ok: false;
  statusCode: number;
  code: string;
  message: string;
  actualSha256?: string;
  expectedSha256?: string;
};

export type InlineEvidenceDecodeResult =
  | InlineEvidenceDecodeSuccess
  | InlineEvidenceDecodeFailure;

const SAFE_RASTER_MIME_TYPES = new Set([
  "image/jpeg",
  "image/jpg",
  "image/png",
  "image/webp",
  "image/gif",
]);

function cleanString(value: unknown): string {
  return typeof value === "string" ? value.trim() : "";
}

function normalizePath(rawPath: string): string {
  return rawPath.replace(/^\/+/, "").trim();
}

function hasUnsafePathCharsOrTraversal(candidate: string): boolean {
  if (!candidate) return true;
  if (/[\x00-\x1f\x7f]/.test(candidate)) return true;
  if (candidate.includes("\\")) return true;
  if (candidate.includes("..")) return true;
  const segments = candidate.split("/").filter(Boolean);
  if (segments.some((seg) => seg === "." || seg === "..")) return true;
  return false;
}

export function isSafeEvidencePath(rawPath: string): boolean {
  if (typeof rawPath !== "string") return false;
  let current = rawPath.trim();
  if (hasUnsafePathCharsOrTraversal(current)) {
    return false;
  }

  for (let pass = 0; pass < 3; pass += 1) {
    let decoded: string;
    try {
      decoded = decodeURIComponent(current);
    } catch {
      return false;
    }
    if (hasUnsafePathCharsOrTraversal(decoded)) {
      return false;
    }
    if (decoded === current) {
      break;
    }
    current = decoded;
  }

  return normalizePath(current).length > 0;
}

export function isInlineStoragePath(rawPath: string): boolean {
  if (!isSafeEvidencePath(rawPath)) return false;
  const normalized = normalizePath(rawPath);
  return normalized.startsWith("firestore_inline/");
}

export function isInlineEvidenceDoc(data: Record<string, unknown>): boolean {
  const payloadB64 = cleanString(data.inline_payload_b64);
  const previewB64 = cleanString(data.inline_preview_b64);
  const storageMode = cleanString(data.storage_mode);
  const storagePath = cleanString(data.storage_path);
  return (
    Boolean(payloadB64) ||
    Boolean(previewB64) ||
    storageMode === "firestore_inline" ||
    storageMode === "firestore_inline_spark" ||
    isInlineStoragePath(storagePath)
  );
}

function stripBase64Prefix(raw: string): string {
  const trimmed = raw.trim();
  const dataUriMatch = trimmed.match(/^data:[^;]+;base64,(.+)$/i);
  const body = dataUriMatch ? dataUriMatch[1] : trimmed;
  return body.replace(/\s+/g, "");
}

function decodeBase64Strict(raw: string): Buffer | null {
  const clean = stripBase64Prefix(raw);
  if (!clean || clean.length % 4 === 1) return null;
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(clean)) return null;
  const buf = Buffer.from(clean, "base64");
  return buf.length > 0 ? buf : null;
}

export function resolveInlineSyncFidelity(data: Record<string, unknown>): string {
  const explicit = cleanString(data.sync_fidelity);
  if (explicit) return explicit;
  if (cleanString(data.inline_payload_b64)) return "ORIGINAL_EVIDENCE_SYNCED";
  if (cleanString(data.inline_preview_b64)) return "INLINE_PREVIEW_SYNCED";
  return "";
}

export function summarizeInlineEvidenceFields(data: Record<string, unknown>): Record<string, unknown> {
  const payloadB64 = cleanString(data.inline_payload_b64);
  const previewB64 = cleanString(data.inline_preview_b64);
  const hasRawInline = Boolean(payloadB64 || previewB64);

  if (!hasRawInline && !("inline_payload_b64" in data) && !("inline_preview_b64" in data)) {
    return data;
  }

  const out: Record<string, unknown> = { ...data };
  delete out.inline_payload_b64;
  delete out.inline_preview_b64;

  if (hasRawInline) {
    const activeB64 = payloadB64 || previewB64;
    const decoded = decodeBase64Strict(activeB64);
    const decodedBytes =
      decoded?.length ??
      (typeof data.stored_byte_size === "number" && data.stored_byte_size > 0
        ? data.stored_byte_size
        : typeof data.original_byte_size === "number" && data.original_byte_size > 0
          ? data.original_byte_size
          : Math.floor((stripBase64Prefix(activeB64).replace(/=+$/, "").length * 3) / 4));

    out.has_inline_payload = true;
    out.inline_payload_bytes = decodedBytes;
    const fidelity = resolveInlineSyncFidelity(data);
    if (fidelity) {
      out.sync_fidelity = fidelity;
    }
  }

  return out;
}

export function decodeAndVerifyInlineEvidence(data: Record<string, unknown>): InlineEvidenceDecodeResult {
  const payloadB64 = cleanString(data.inline_payload_b64);
  const previewB64 = cleanString(data.inline_preview_b64);
  const activeB64 = payloadB64 || previewB64;

  if (!activeB64) {
    return {
      ok: false,
      statusCode: 404,
      code: "INLINE_PAYLOAD_MISSING",
      message: "No inline payload is stored for this evidence record.",
    };
  }

  const buffer = decodeBase64Strict(activeB64);
  if (!buffer) {
    return {
      ok: false,
      statusCode: 422,
      code: "CHECKSUM_MISMATCH",
      message: "Stored inline evidence payload is malformed or empty.",
    };
  }

  const actualSha256 = createHash("sha256").update(new Uint8Array(buffer)).digest("hex").toLowerCase();
  const explicitFidelity = cleanString(data.sync_fidelity);
  const originalSha = cleanString(data.original_sha256).toLowerCase();
  const derivativeSha = cleanString(data.derivative_sha256).toLowerCase();
  const legacySha = (cleanString(data.sha256_checksum) || cleanString(data.sha256_hash)).toLowerCase();

  if (explicitFidelity === "ORIGINAL_EVIDENCE_SYNCED") {
    const expectedSha = originalSha || legacySha;
    if (expectedSha && actualSha256 !== expectedSha) {
      return {
        ok: false,
        statusCode: 422,
        code: "CHECKSUM_MISMATCH",
        message: "Original inline evidence payload failed SHA-256 integrity verification.",
        actualSha256,
        expectedSha256: expectedSha,
      };
    }
    if (typeof data.original_byte_size === "number" && data.original_byte_size > 0 && buffer.length !== data.original_byte_size) {
      return {
        ok: false,
        statusCode: 422,
        code: "CHECKSUM_MISMATCH",
        message: "Original inline evidence byte size does not match recorded size.",
      };
    }
  } else if (explicitFidelity === "INLINE_PREVIEW_SYNCED") {
    // Only verify derivative_sha256 when explicitly recorded; never compare preview bytes against original SHA-256.
    if (derivativeSha && actualSha256 !== derivativeSha) {
      return {
        ok: false,
        statusCode: 422,
        code: "CHECKSUM_MISMATCH",
        message: "Inline preview payload failed SHA-256 integrity verification.",
        actualSha256,
        expectedSha256: derivativeSha,
      };
    }
    if (typeof data.stored_byte_size === "number" && data.stored_byte_size > 0 && buffer.length !== data.stored_byte_size) {
      return {
        ok: false,
        statusCode: 422,
        code: "CHECKSUM_MISMATCH",
        message: "Inline preview byte size does not match recorded size.",
      };
    }
  } else if (payloadB64) {
    const expectedSha = originalSha || legacySha;
    if (expectedSha && actualSha256 !== expectedSha) {
      return {
        ok: false,
        statusCode: 422,
        code: "CHECKSUM_MISMATCH",
        message: "Inline evidence payload failed SHA-256 integrity verification.",
        actualSha256,
        expectedSha256: expectedSha,
      };
    }
  } else {
    // Legacy b99d235/a4be87c inline_preview_b64 compatibility:
    // If sync_fidelity and derivative_sha256 are absent, sha256_checksum may hold the original full-res SHA.
    if (derivativeSha && actualSha256 !== derivativeSha) {
      return {
        ok: false,
        statusCode: 422,
        code: "CHECKSUM_MISMATCH",
        message: "Inline preview payload failed SHA-256 integrity verification.",
        actualSha256,
        expectedSha256: derivativeSha,
      };
    }
  }

  const rawMime = cleanString(data.mime_type).toLowerCase();
  const mimeType = SAFE_RASTER_MIME_TYPES.has(rawMime) ? rawMime : "image/jpeg";
  const syncFidelity = explicitFidelity || (payloadB64 ? "ORIGINAL_EVIDENCE_SYNCED" : "INLINE_PREVIEW_SYNCED");
  const evidenceId = cleanString(data.evidence_id) || cleanString(data.submission_id);

  return {
    ok: true,
    buffer,
    mimeType,
    syncFidelity,
    sha256: actualSha256,
    evidenceId,
  };
}
