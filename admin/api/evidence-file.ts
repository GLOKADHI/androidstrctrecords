import type { VercelRequest, VercelResponse } from "@vercel/node";
import type { DocumentSnapshot, Firestore } from "firebase-admin/firestore";
import { cleanEmail, getAdminServices, handleAuthError, requireVerifiedUser } from "../server/firebaseAdmin.js";
import {
  decodeAndVerifyInlineEvidence,
  isInlineEvidenceDoc,
  isInlineStoragePath,
  isSafeEvidencePath,
} from "../server/inlineEvidence.js";
import { ParentAccessError, authorizeChildAccess } from "../server/parentAccessService.js";

function queryParam(req: VercelRequest, name: string): string {
  const val = req.query?.[name];
  if (Array.isArray(val)) return String(val[0] || "").trim();
  return typeof val === "string" ? val.trim() : "";
}

function normalizePath(rawPath: string): string {
  return rawPath.replace(/^\/+/, "").trim();
}

function isValidEvidenceId(id: string): boolean {
  if (!id || id.length > 240) return false;
  if (id === "." || id === ".." || id.includes("..")) return false;
  if (!/^[A-Za-z0-9._-]+$/.test(id)) return false;
  return isSafeEvidencePath(id);
}

function isPathAllowedForChild(rawPath: string, childUid: string): boolean {
  if (!isSafeEvidencePath(rawPath)) return false;
  const normalized = normalizePath(rawPath);
  return (
    normalized.startsWith(`workspaces/${childUid}/`) ||
    normalized.startsWith(`evidence/${childUid}/`) ||
    normalized.startsWith(`health_evidence/${childUid}/`)
  );
}

async function resolveEvidenceDocument(
  db: Firestore,
  childUid: string,
  evidenceId: string,
  normalizedPath: string,
): Promise<DocumentSnapshot | null> {
  const evidenceCol = db.collection("workspaces").doc(childUid).collection("evidence");

  if (evidenceId && isValidEvidenceId(evidenceId)) {
    const direct = await evidenceCol.doc(evidenceId).get();
    if (direct.exists) return direct;

    const byEvidenceId = await evidenceCol.where("evidence_id", "==", evidenceId).limit(1).get();
    if (!byEvidenceId.empty) return byEvidenceId.docs[0];

    const bySubmissionId = await evidenceCol.where("submission_id", "==", evidenceId).limit(1).get();
    if (!bySubmissionId.empty) return bySubmissionId.docs[0];
  }

  if (normalizedPath && isInlineStoragePath(normalizedPath)) {
    const byStoragePath = await evidenceCol.where("storage_path", "==", normalizedPath).limit(1).get();
    if (!byStoragePath.empty) return byStoragePath.docs[0];

    const segments = normalizedPath.split("/").filter(Boolean);
    const tail = segments[segments.length - 1] || "";
    if (tail && isValidEvidenceId(tail)) {
      const byTailDoc = await evidenceCol.doc(tail).get();
      if (byTailDoc.exists) return byTailDoc;

      const byTailEvidenceId = await evidenceCol.where("evidence_id", "==", tail).limit(1).get();
      if (!byTailEvidenceId.empty) return byTailEvidenceId.docs[0];
    }
  }

  return null;
}

export default async function handler(req: VercelRequest, res: VercelResponse) {
  res.setHeader("Cache-Control", "no-store, max-age=0");
  res.setHeader("Vary", "Authorization");

  if (req.method !== "GET") {
    res.setHeader("Allow", "GET");
    return res.status(405).json({ error: "METHOD_NOT_ALLOWED" });
  }

  try {
    const user = await requireVerifiedUser(req);
    const parentEmail = cleanEmail(user.email);
    const { db, storage, storageBucket } = getAdminServices();

    const childUid = queryParam(req, "childUid");
    const evidenceId = queryParam(req, "evidenceId");
    const requestedPath = queryParam(req, "path");

    const link = await authorizeChildAccess(db, user.uid, parentEmail, childUid, "proofs:read");

    if (evidenceId && !isValidEvidenceId(evidenceId)) {
      return res.status(400).json({
        error: "INVALID_EVIDENCE_ID",
        message: "Evidence identifier contains invalid characters.",
      });
    }

    if (requestedPath && !isSafeEvidencePath(requestedPath)) {
      return res.status(403).json({
        error: "UNAUTHORIZED_FILE_PATH",
        message: "File path contains invalid traversal segments.",
      });
    }

    const normalizedRequestedPath = requestedPath ? normalizePath(requestedPath) : "";
    const shouldQueryFirestoreFirst = Boolean(evidenceId) || isInlineStoragePath(normalizedRequestedPath);

    let evDoc: DocumentSnapshot | null = null;
    if (shouldQueryFirestoreFirst) {
      evDoc = await resolveEvidenceDocument(db, link.childUid, evidenceId, normalizedRequestedPath);
      if (evDoc && evDoc.exists) {
        const evData = (evDoc.data() || {}) as Record<string, unknown>;
        if (isInlineEvidenceDoc(evData)) {
          const decoded = decodeAndVerifyInlineEvidence(evData);
          if (!decoded.ok) {
            return res.status(decoded.statusCode).json({
              error: decoded.code,
              message: decoded.message,
            });
          }

          res.setHeader("Content-Type", decoded.mimeType);
          res.setHeader("Content-Length", String(decoded.buffer.length));
          res.setHeader("X-Content-Type-Options", "nosniff");
          res.setHeader("X-StrictRecords-Sync-Fidelity", decoded.syncFidelity);
          res.setHeader("X-StrictRecords-Evidence-Id", decoded.evidenceId || evDoc.id);
          return res.status(200).send(decoded.buffer);
        }
      } else if (!normalizedRequestedPath || isInlineStoragePath(normalizedRequestedPath)) {
        return res.status(404).json({ error: "EVIDENCE_NOT_FOUND", message: "Evidence record not found." });
      }
    }

    const evStoragePath = evDoc && evDoc.exists ? String(evDoc.get("storage_path") || "") : "";
    const storagePath = normalizedRequestedPath || normalizePath(evStoragePath);

    if (!storagePath) {
      return res.status(404).json({ error: "FILE_NOT_UPLOADED", message: "No cloud image path is stored for this evidence record." });
    }

    if (!isPathAllowedForChild(storagePath, link.childUid)) {
      return res.status(403).json({
        error: "UNAUTHORIZED_FILE_PATH",
        message: "File path does not belong to the authorized linked child account.",
      });
    }

    if (!storageBucket) {
      return res.status(503).json({ error: "STORAGE_NOT_CONFIGURED", message: "Firebase Storage bucket is not configured." });
    }

    const file = storage.bucket(storageBucket).file(storagePath);
    const [exists] = await file.exists();
    if (!exists) {
      return res.status(404).json({ error: "CLOUD_FILE_MISSING", message: "Uploaded file was not found in cloud storage." });
    }

    const [metadata] = await file.getMetadata();
    const contentType = String(metadata.contentType || "image/jpeg");
    const [buffer] = await file.download();

    res.setHeader("Content-Type", contentType);
    res.setHeader("Content-Length", String(buffer.length));
    res.setHeader("X-Content-Type-Options", "nosniff");
    if (evDoc && evDoc.exists) {
      const fidelity = String(evDoc.get("sync_fidelity") || "ORIGINAL_EVIDENCE_SYNCED").trim();
      const resolvedEvId = String(evDoc.get("evidence_id") || evDoc.get("submission_id") || evDoc.id).trim();
      if (fidelity) res.setHeader("X-StrictRecords-Sync-Fidelity", fidelity);
      if (resolvedEvId) res.setHeader("X-StrictRecords-Evidence-Id", resolvedEvId);
    }
    return res.status(200).send(buffer);
  } catch (error) {
    if (error instanceof ParentAccessError) {
      return res.status(error.statusCode).json({ error: error.code, message: error.message });
    }
    const msg = error instanceof Error ? error.message : "";
    if (msg === "FIREBASE_ADMIN_NOT_CONFIGURED" || msg === "MISSING_BEARER_TOKEN" || msg === "EMAIL_NOT_VERIFIED" || msg === "INVALID_FIREBASE_TOKEN") {
      return handleAuthError(error, res);
    }
    console.error("StrictRecords evidence-file error:", error);
    return res.status(500).json({ error: "EVIDENCE_FILE_ERROR", message: "Could not retrieve evidence image." });
  }
}
