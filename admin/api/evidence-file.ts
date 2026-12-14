import type { VercelRequest, VercelResponse } from "@vercel/node";
import { cleanEmail, getAdminServices, handleAuthError, requireVerifiedUser } from "../server/firebaseAdmin.js";
import { ParentAccessError, authorizeChildAccess } from "../server/parentAccessService.js";

function queryParam(req: VercelRequest, name: string): string {
  const val = req.query?.[name];
  if (Array.isArray(val)) return String(val[0] || "").trim();
  return typeof val === "string" ? val.trim() : "";
}

function isPathAllowedForChild(rawPath: string, childUid: string): boolean {
  const normalized = rawPath.replace(/\\/g, "/").replace(/^\/+/, "");
  if (!normalized || normalized.includes("..")) return false;
  return (
    normalized.startsWith(`workspaces/${childUid}/`) ||
    normalized.startsWith(`evidence/${childUid}/`) ||
    normalized.startsWith(`health_evidence/${childUid}/`)
  );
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

    let storagePath = requestedPath;
    if (!storagePath && evidenceId) {
      const evSnap = await db.collection("workspaces").doc(link.childUid).collection("evidence").doc(evidenceId).get();
      if (!evSnap.exists) {
        return res.status(404).json({ error: "EVIDENCE_NOT_FOUND", message: "Evidence record not found." });
      }
      storagePath = String(evSnap.get("storage_path") || "");
    }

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

    const file = storage.bucket(storageBucket).file(storagePath.replace(/^\/+/, ""));
    const [exists] = await file.exists();
    if (!exists) {
      return res.status(404).json({ error: "CLOUD_FILE_MISSING", message: "Uploaded file was not found in cloud storage." });
    }

    const [metadata] = await file.getMetadata();
    const contentType = String(metadata.contentType || "image/jpeg");
    const [buffer] = await file.download();

    res.setHeader("Content-Type", contentType);
    res.setHeader("Content-Length", String(buffer.length));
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
