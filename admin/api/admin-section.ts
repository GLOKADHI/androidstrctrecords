import type { VercelRequest, VercelResponse } from "@vercel/node";
import { cleanEmail, getAdminServices, handleAuthError, requireVerifiedUser } from "../server/firebaseAdmin.js";
import { fetchAuthorizedChildCategory } from "../server/childDataService.js";
import { ParentAccessError } from "../server/parentAccessService.js";

function queryParam(req: VercelRequest, name: string): string {
  const val = req.query?.[name];
  if (Array.isArray(val)) return String(val[0] || "").trim();
  return typeof val === "string" ? val.trim() : "";
}

const SECTION_CATEGORY_MAP: Record<string, string> = {
  overview: "overview",
  proofs: "proofs",
  assistant: "chat-history",
  points: "points",
  marketplace: "coins",
  locations: "locations",
  "policies/platform-access": "restrictions",
  devices: "devices",
  health: "diet",
  bookings: "bookings",
  attendance: "attendance",
  statistics: "statistics",
  notifications: "notifications",
  audit: "audit",
  settings: "profile",
};

export default async function handler(req: VercelRequest, res: VercelResponse) {
  res.setHeader("Cache-Control", "no-store, max-age=0");
  res.setHeader("Vary", "Authorization");

  if (req.method !== "GET") {
    res.setHeader("Allow", "GET");
    return res.status(405).json({ error: "METHOD_NOT_ALLOWED" });
  }

  try {
    const user = await requireVerifiedUser(req);
    const email = cleanEmail(user.email);
    const { db } = getAdminServices();

    const section = queryParam(req, "section") || "overview";
    const childUid = queryParam(req, "childUid");
    const date = queryParam(req, "date");

    // If a linked childUid is supplied, strictly authorize via active parent-child link!
    if (childUid) {
      const category = SECTION_CATEGORY_MAP[section] || section;
      const result = await fetchAuthorizedChildCategory({
        db,
        parentUid: user.uid,
        parentEmail: email,
        childUid,
        category,
        date,
      });
      return res.status(200).json({ ...result.summary, records: result.records, collections: result.collections });
    }

    // Without a childUid, return only active link status / non-secret owner metadata (never leak arbitrary student records).
    const linksSnap = await db.collection("strictrecordsParentChildLinks")
      .where("parentUid", "==", user.uid)
      .get();
    const activeLinks = linksSnap.docs.filter((doc) => doc.get("status") === "ACTIVE");
    if (activeLinks.length === 0) {
      return res.status(200).json({
        linkedStudentCount: 0,
        records: [],
        notice: "No linked student records requested. Link a student account via Family access first.",
      });
    }

    // Automatically scope to first actively consented linked student cleanly
    const targetChildUid = String(activeLinks[0].get("childUid") || "");
    const category = SECTION_CATEGORY_MAP[section] || section;
    const result = await fetchAuthorizedChildCategory({
      db,
      parentUid: user.uid,
      parentEmail: email,
      childUid: targetChildUid,
      category,
      date,
    });
    return res.status(200).json({ ...result.summary, records: result.records, collections: result.collections });
  } catch (error) {
    if (error instanceof ParentAccessError) {
      return res.status(error.statusCode).json({ error: error.code, message: error.message });
    }
    const msg = error instanceof Error ? error.message : "";
    if (msg === "FIREBASE_ADMIN_NOT_CONFIGURED" || msg === "MISSING_BEARER_TOKEN" || msg === "EMAIL_NOT_VERIFIED" || msg === "INVALID_FIREBASE_TOKEN") {
      return handleAuthError(error, res);
    }
    return res.status(500).json({ error: "ADMIN_SECTION_ERROR", message: "Unable to query workspace section." });
  }
}
