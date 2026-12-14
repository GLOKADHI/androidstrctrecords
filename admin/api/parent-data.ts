import type { VercelRequest, VercelResponse } from "@vercel/node";
import { cleanEmail, getAdminServices, handleAuthError, requireVerifiedUser } from "../server/firebaseAdmin.js";
import {
  executeParentManagementAction,
  fetchAuthorizedChildCategory,
  type ParentManageAction,
} from "../server/childDataService.js";
import { ParentAccessError } from "../server/parentAccessService.js";

function queryParam(req: VercelRequest, name: string): string {
  const val = req.query?.[name];
  if (Array.isArray(val)) return String(val[0] || "").trim();
  return typeof val === "string" ? val.trim() : "";
}

export default async function handler(req: VercelRequest, res: VercelResponse) {
  res.setHeader("Cache-Control", "no-store, max-age=0");
  res.setHeader("Vary", "Authorization");

  try {
    const user = await requireVerifiedUser(req);
    const parentEmail = cleanEmail(user.email);
    const { db } = getAdminServices();

    if (req.method === "GET") {
      const childUid = queryParam(req, "childUid");
      const category = queryParam(req, "category") || "overview";
      const date = queryParam(req, "date");

      const data = await fetchAuthorizedChildCategory({
        db,
        parentUid: user.uid,
        parentEmail,
        childUid,
        category,
        date,
      });
      return res.status(200).json(data);
    }

    if (req.method === "POST") {
      const body = typeof req.body === "string" ? JSON.parse(req.body) : (req.body || {});
      const childUid = String(body.childUid || "").trim();
      const action = String(body.action || "") as ParentManageAction;
      const payload = (body.payload && typeof body.payload === "object") ? body.payload : body;

      const result = await executeParentManagementAction({
        db,
        parentUid: user.uid,
        parentEmail,
        childUid,
        action,
        payload,
      });
      return res.status(200).json(result);
    }

    res.setHeader("Allow", "GET, POST");
    return res.status(405).json({ error: "METHOD_NOT_ALLOWED" });
  } catch (error) {
    if (error instanceof ParentAccessError) {
      return res.status(error.statusCode).json({ error: error.code, message: error.message });
    }
    const msg = error instanceof Error ? error.message : "";
    if (msg === "FIREBASE_ADMIN_NOT_CONFIGURED" || msg === "MISSING_BEARER_TOKEN" || msg === "EMAIL_NOT_VERIFIED" || msg === "INVALID_FIREBASE_TOKEN") {
      return handleAuthError(error, res);
    }
    console.error("StrictRecords parent-data error:", error);
    return res.status(500).json({ error: "PARENT_DATA_ERROR", message: "Unable to load or update student data." });
  }
}
