import { FieldValue } from "firebase-admin/firestore";
import type { VercelRequest, VercelResponse } from "@vercel/node";
import {
  cleanEmail,
  configuredOwnerEmail,
  configuredStudentEmail,
  getAdminServices,
  handleAuthError,
  requireVerifiedUser,
} from "../../server/firebaseAdmin.js";
import { SEPARATE_ACCOUNT_ERROR_MESSAGE } from "../../server/parentAccessService.js";

const OWNER_DOC = "strictrecordsAppAdmin/owner";

export default async function handler(req: VercelRequest, res: VercelResponse) {
  res.setHeader("Cache-Control", "no-store, max-age=0");
  res.setHeader("Vary", "Authorization");

  try {
    const { db, auth } = getAdminServices();
    const ownerRef = db.doc(OWNER_DOC);
    const portalUrl = process.env.ADMIN_PORTAL_URL || "http://strictrecords-admin.vercel.app/";

    if (req.method === "GET") {
      const ownerSnap = await ownerRef.get();
      const ownerEmailConfigured = Boolean(configuredOwnerEmail());
      const ownerRegistered = ownerSnap.exists;
      return res.status(200).json({
        ownerRegistered,
        registrationOpen: !ownerRegistered && ownerEmailConfigured,
        setupConfigured: ownerEmailConfigured,
        ownerEmail: ownerRegistered ? cleanEmail(ownerSnap.get("ownerEmail")) : "",
        message: ownerRegistered
          ? "The StrictRecords app owner has already been registered permanently. Manage StrictRecords in the web portal."
          : ownerEmailConfigured
            ? "One-time app owner registration is available."
            : "Set OWNER_BOOTSTRAP_EMAIL in Vercel before the APK can register the first owner.",
        portalUrl,
      });
    }

    if (req.method !== "POST") {
      res.setHeader("Allow", "GET, POST");
      return res.status(405).json({ error: "METHOD_NOT_ALLOWED" });
    }

    const bootstrapEmail = configuredOwnerEmail();
    if (!bootstrapEmail) {
      return res.status(503).json({
        error: "OWNER_BOOTSTRAP_NOT_CONFIGURED",
        message: "The one-time owner email has not been configured by the project owner in Vercel.",
      });
    }

    const decoded = await requireVerifiedUser(req);
    const signedInEmail = cleanEmail(decoded.email);

    if (decoded.email_verified !== true || !signedInEmail) {
      return res.status(403).json({
        error: "VERIFIED_EMAIL_REQUIRED",
        message: "Verify the Firebase account email before registering the app owner.",
      });
    }

    const studentEmail = configuredStudentEmail();
    if (studentEmail && signedInEmail === studentEmail) {
      return res.status(403).json({
        error: "SAME_ACCOUNT",
        message: SEPARATE_ACCOUNT_ERROR_MESSAGE,
      });
    }

    if (signedInEmail !== bootstrapEmail) {
      return res.status(403).json({
        error: "OWNER_EMAIL_MISMATCH",
        message: "Sign in with the exact email configured for the one-time StrictRecords app owner.",
      });
    }

    const body = typeof req.body === "string" ? JSON.parse(req.body) : (req.body || {});
    const requestedAppId = typeof body.appId === "string" ? body.appId.trim() : "";
    if (requestedAppId !== "com.strictrecords.app") {
      return res.status(400).json({
        error: "INVALID_APP_ID",
        message: "This owner registration is only valid for the official StrictRecords Android application.",
      });
    }

    const registration = await db.runTransaction(async (tx) => {
      const snapshot = await tx.get(ownerRef);
      if (snapshot.exists) {
        const existingUid = String(snapshot.get("ownerUid") || "");
        const existingEmail = cleanEmail(snapshot.get("ownerEmail"));
        if (existingUid !== decoded.uid || (existingEmail && existingEmail !== signedInEmail)) {
          throw new Error("OWNER_ALREADY_REGISTERED");
        }
        return { alreadyRegistered: true };
      }

      tx.create(ownerRef, {
        ownerUid: decoded.uid,
        ownerEmail: signedInEmail,
        ownerName: typeof decoded.name === "string" ? decoded.name : "",
        registeredFrom: "ANDROID_APK",
        androidPackage: requestedAppId,
        appVersion: typeof body.appVersion === "string" ? body.appVersion.slice(0, 40) : "",
        provider: typeof decoded.firebase?.sign_in_provider === "string"
          ? decoded.firebase.sign_in_provider
          : "unknown",
        emailVerified: true,
        immutable: true,
        createdAt: FieldValue.serverTimestamp(),
      });
      return { alreadyRegistered: false };
    });

    const userRecord = await auth.getUser(decoded.uid);
    await auth.setCustomUserClaims(decoded.uid, {
      ...(userRecord.customClaims || {}),
      strictrecordsRole: "OWNER",
    });

    await db.collection("strictrecordsAppAdminAudit").add({
      action: registration.alreadyRegistered
        ? "APP_OWNER_REGISTRATION_CONFIRMED"
        : "APP_OWNER_REGISTERED_FROM_APK",
      ownerUid: decoded.uid,
      ownerEmail: signedInEmail,
      appId: requestedAppId,
      createdAt: FieldValue.serverTimestamp(),
    });

    return res.status(registration.alreadyRegistered ? 200 : 201).json({
      ownerRegistered: true,
      role: "OWNER",
      ownerUid: decoded.uid,
      ownerEmail: signedInEmail,
      portalUrl,
      message: registration.alreadyRegistered
        ? "This account is already the permanent registered StrictRecords app owner."
        : "Permanent StrictRecords admin confirmed and locked. Continue administration in the web portal.",
    });
  } catch (error) {
    const message = error instanceof Error ? error.message : "OWNER_REGISTRATION_FAILED";
    if (
      message === "FIREBASE_ADMIN_NOT_CONFIGURED" ||
      message === "MISSING_BEARER_TOKEN" ||
      message === "EMAIL_NOT_VERIFIED" ||
      message === "INVALID_FIREBASE_TOKEN"
    ) {
      return handleAuthError(error, res);
    }
    if (message === "OWNER_ALREADY_REGISTERED") {
      return res.status(409).json({
        error: message,
        message: "A different owner has already been permanently registered and cannot be changed.",
      });
    }
    console.error("StrictRecords app owner registration failed:", error);
    return res.status(500).json({
      error: "OWNER_REGISTRATION_FAILED",
      message: "Owner registration could not be completed. No local admin mode was unlocked.",
    });
  }
}
