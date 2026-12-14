import { FieldValue, Timestamp } from "firebase-admin/firestore";
import type { VercelRequest, VercelResponse } from "@vercel/node";
import { cleanEmail, getAdminServices, handleAuthError, requireVerifiedUser } from "../server/firebaseAdmin.js";
import {
  ALLOWED_SCOPES,
  AUDIT_COLLECTION,
  LINKS_COLLECTION,
  MANAGEMENT_SCOPES,
  ParentAccessError,
  READ_SCOPES,
  REQUESTS_COLLECTION,
  SCOPE_VERSION,
  deterministicLinkId,
  invalidateParentLinkCache,
  serializeDoc,
  validateParentChildIdentityPair,
} from "../server/parentAccessService.js";

type Action = "request" | "accept" | "decline" | "cancel" | "revoke";

function userName(user: Record<string, unknown>): string {
  return typeof user.name === "string" ? user.name : "";
}

async function notifyChildByEmail(childEmail: string, parentEmail: string, requestId: string): Promise<"EMAIL_SENT" | "IN_APP_ONLY" | "EMAIL_FAILED"> {
  const apiKey = process.env.RESEND_API_KEY;
  const from = process.env.ACCESS_REQUEST_FROM_EMAIL;
  if (!apiKey || !from) return "IN_APP_ONLY";
  const portalUrl = process.env.ADMIN_PORTAL_URL || "http://strictrecords-admin.vercel.app/";
  try {
    const response = await fetch("https://api.resend.com/emails", {
      method: "POST",
      headers: {
        Authorization: "Bearer " + apiKey,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        from,
        to: [childEmail],
        subject: "StrictRecords parent access request",
        text: `${parentEmail} has requested access to your StrictRecords account. Sign in with this exact verified email address (${childEmail}) in ${portalUrl} or in StrictRecords Settings -> Parent & Student Data Consent. Reference: ${requestId}. No data is shared unless you explicitly accept.`,
      }),
    });
    return response.ok ? "EMAIL_SENT" : "EMAIL_FAILED";
  } catch {
    return "EMAIL_FAILED";
  }
}

export default async function handler(req: VercelRequest, res: VercelResponse) {
  res.setHeader("Cache-Control", "no-store, max-age=0");
  res.setHeader("Vary", "Authorization");

  try {
    const user = await requireVerifiedUser(req);
    const email = cleanEmail(user.email);

    if (req.method === "GET") {
      const { db } = getAdminServices();
      const [incomingSnap, outgoingSnap, byParentSnap, byChildSnap] = await Promise.all([
        db.collection(REQUESTS_COLLECTION).where("childEmail", "==", email).get(),
        db.collection(REQUESTS_COLLECTION).where("parentUid", "==", user.uid).get(),
        db.collection(LINKS_COLLECTION).where("parentUid", "==", user.uid).get(),
        db.collection(LINKS_COLLECTION).where("childUid", "==", user.uid).get(),
      ]);

      const incoming = incomingSnap.docs
        .filter((doc) => doc.get("status") === "PENDING")
        .map(serializeDoc);
      const outgoing = outgoingSnap.docs.map(serializeDoc);
      const linksById = new Map<string, ReturnType<typeof serializeDoc>>();
      [...byParentSnap.docs, ...byChildSnap.docs].forEach((doc) => {
        if (doc.get("status") === "ACTIVE") linksById.set(doc.id, serializeDoc(doc));
      });

      return res.status(200).json({
        email,
        scopeVersion: SCOPE_VERSION,
        scopes: ALLOWED_SCOPES,
        readScopes: READ_SCOPES,
        managementScopes: MANAGEMENT_SCOPES,
        incoming,
        outgoing,
        activeLinks: [...linksById.values()],
      });
    }

    if (req.method !== "POST") {
      res.setHeader("Allow", "GET, POST");
      return res.status(405).json({ error: "METHOD_NOT_ALLOWED" });
    }

    const body = typeof req.body === "string" ? JSON.parse(req.body) : (req.body || {});
    const action = String(body.action || "") as Action;
    const { db } = getAdminServices();

    if (action === "request") {
      const childEmail = cleanEmail(body.childEmail);
      validateParentChildIdentityPair({
        parentUid: user.uid,
        parentEmail: email,
        childEmail,
        parentEmailVerified: user.email_verified === true,
      });

      const activeLinks = await db.collection(LINKS_COLLECTION).where("parentUid", "==", user.uid).get();
      if (activeLinks.docs.some((doc) => cleanEmail(doc.get("childEmail")) === childEmail && doc.get("status") === "ACTIVE")) {
        return res.status(409).json({ error: "ALREADY_LINKED", message: "This child account is already linked." });
      }

      const pending = await db.collection(REQUESTS_COLLECTION).where("parentUid", "==", user.uid).get();
      if (pending.docs.some((doc) => cleanEmail(doc.get("childEmail")) === childEmail && doc.get("status") === "PENDING")) {
        return res.status(409).json({ error: "REQUEST_ALREADY_PENDING", message: "A request is already awaiting this child's response." });
      }

      const requestRef = db.collection(REQUESTS_COLLECTION).doc();
      const expiresAt = Timestamp.fromDate(new Date(Date.now() + 30 * 24 * 60 * 60 * 1000));
      const requestedInput = Array.isArray(body.scopes) ? body.scopes : [...READ_SCOPES];
      const scopes = ALLOWED_SCOPES.filter((scope) => requestedInput.includes(scope));
      const finalScopes = scopes.length > 0 ? scopes : [...READ_SCOPES];

      await requestRef.set({
        parentUid: user.uid,
        parentEmail: email,
        parentName: userName(user as Record<string, unknown>),
        childEmail,
        childUid: null,
        status: "PENDING",
        scopeVersion: SCOPE_VERSION,
        requestedScopes: finalScopes,
        createdAt: FieldValue.serverTimestamp(),
        updatedAt: FieldValue.serverTimestamp(),
        expiresAt,
      });

      await db.collection(AUDIT_COLLECTION).add({
        action: "PARENT_ACCESS_REQUESTED",
        requestId: requestRef.id,
        parentUid: user.uid,
        parentEmail: email,
        childEmail,
        scopes: finalScopes,
        scopeVersion: SCOPE_VERSION,
        createdAt: FieldValue.serverTimestamp(),
      });

      const notificationStatus = await notifyChildByEmail(childEmail, email, requestRef.id);
      return res.status(201).json({
        requestId: requestRef.id,
        status: "PENDING",
        childEmail,
        scopeVersion: SCOPE_VERSION,
        requestedScopes: finalScopes,
        notificationStatus,
        expiresAt: expiresAt.toDate().toISOString(),
        message: notificationStatus === "EMAIL_SENT"
          ? "Access request created and email invitation sent. The student must sign in with this exact verified email and explicitly accept."
          : "Access request created. The student can review and accept it inside the portal or Android Settings.",
      });
    }

    const requestId = typeof body.requestId === "string" ? body.requestId.trim() : "";
    const linkId = typeof body.linkId === "string" ? body.linkId.trim() : "";

    if (action === "accept" || action === "decline" || action === "cancel") {
      if (!requestId) return res.status(400).json({ error: "REQUEST_ID_REQUIRED" });
      const requestRef = db.collection(REQUESTS_COLLECTION).doc(requestId);
      const requestResult = await db.runTransaction(async (tx) => {
        const snap = await tx.get(requestRef);
        if (!snap.exists) throw new ParentAccessError("REQUEST_NOT_FOUND", "This request does not exist.", 404);
        const data = snap.data()!;
        if (data.status !== "PENDING") throw new ParentAccessError("REQUEST_NOT_PENDING", "This request is no longer pending.", 409);

        if (action === "cancel") {
          if (data.parentUid !== user.uid) throw new ParentAccessError("NOT_REQUEST_OWNER", "Only the requesting parent can cancel this invitation.", 403);
          tx.update(requestRef, { status: "CANCELLED", updatedAt: FieldValue.serverTimestamp(), cancelledByUid: user.uid });
          return { status: "CANCELLED", link: null };
        }

        if (cleanEmail(data.childEmail) !== email) {
          throw new ParentAccessError("NOT_INVITED_CHILD", "Sign in with the exact verified email address invited by the parent.", 403);
        }

        validateParentChildIdentityPair({
          parentUid: String(data.parentUid || ""),
          parentEmail: String(data.parentEmail || ""),
          childUid: user.uid,
          childEmail: email,
          parentEmailVerified: user.email_verified === true,
        });

        const expiry = data.expiresAt as Timestamp | undefined;
        if (expiry && expiry.toMillis() < Date.now()) {
          tx.update(requestRef, { status: "EXPIRED", updatedAt: FieldValue.serverTimestamp() });
          return { status: "EXPIRED", link: null };
        }

        if (action === "decline") {
          tx.update(requestRef, {
            status: "DECLINED",
            declinedByUid: user.uid,
            declinedAt: FieldValue.serverTimestamp(),
            updatedAt: FieldValue.serverTimestamp(),
          });
          return { status: "DECLINED", link: null };
        }

        const requested = Array.isArray(data.requestedScopes) ? data.requestedScopes : [];
        const selectedRaw = Array.isArray(body.approvedScopes)
          ? body.approvedScopes.filter((scope: unknown) => typeof scope === "string" && ALLOWED_SCOPES.includes(scope as never))
          : requested;
        const selected = selectedRaw.filter((scope: string) => requested.includes(scope));
        if (selected.length === 0) throw new ParentAccessError("NO_SCOPES_SELECTED", "Select at least one category to share.", 400);

        const targetLinkId = deterministicLinkId(String(data.parentUid), user.uid);
        const linkRef = db.collection(LINKS_COLLECTION).doc(targetLinkId);
        const existingLink = await tx.get(linkRef);
        if (existingLink.exists && existingLink.get("status") === "ACTIVE") {
          throw new ParentAccessError("ACTIVE_LINK_EXISTS", "An active parent-child link already exists.", 409);
        }

        const consentTimestamp = new Date().toISOString();
        tx.set(linkRef, {
          parentUid: data.parentUid,
          parentEmail: cleanEmail(data.parentEmail),
          childUid: user.uid,
          childEmail: email,
          childName: userName(user as Record<string, unknown>),
          status: "ACTIVE",
          approvedScopes: selected,
          shareAllSelected: Boolean(body.shareAllSelected),
          scopeVersion: SCOPE_VERSION,
          requestId,
          consentTimestamp,
          acceptedAt: FieldValue.serverTimestamp(),
          updatedAt: FieldValue.serverTimestamp(),
        });
        tx.update(requestRef, {
          status: "ACCEPTED",
          childUid: user.uid,
          childName: userName(user as Record<string, unknown>),
          approvedScopes: selected,
          shareAllSelected: Boolean(body.shareAllSelected),
          scopeVersion: SCOPE_VERSION,
          consentTimestamp,
          acceptedAt: FieldValue.serverTimestamp(),
          updatedAt: FieldValue.serverTimestamp(),
        });
        invalidateParentLinkCache(String(data.parentUid), user.uid);
        return { status: "ACCEPTED", link: targetLinkId, approvedScopes: selected, scopeVersion: SCOPE_VERSION, consentTimestamp };
      });

      await db.collection(AUDIT_COLLECTION).add({
        action: requestResult.status === "ACCEPTED" ? "PARENT_ACCESS_ACCEPTED" : "PARENT_ACCESS_" + requestResult.status,
        requestId,
        actorUid: user.uid,
        actorEmail: email,
        result: requestResult.status,
        scopeVersion: SCOPE_VERSION,
        createdAt: FieldValue.serverTimestamp(),
      });

      if (requestResult.status === "EXPIRED") {
        return res.status(410).json({ error: "REQUEST_EXPIRED", message: "This invitation has expired." });
      }
      return res.status(200).json({ ...requestResult, message: "The request was processed successfully." });
    }

    if (action === "revoke") {
      if (!linkId) return res.status(400).json({ error: "LINK_ID_REQUIRED" });
      const linkRef = db.collection(LINKS_COLLECTION).doc(linkId);
      const snap = await linkRef.get();
      if (!snap.exists || snap.get("status") !== "ACTIVE") {
        return res.status(404).json({ error: "ACTIVE_LINK_NOT_FOUND" });
      }
      const data = snap.data()!;
      if (data.parentUid !== user.uid && data.childUid !== user.uid) {
        return res.status(403).json({ error: "NOT_LINK_PARTICIPANT" });
      }

      await linkRef.update({
        status: "REVOKED",
        revokedByUid: user.uid,
        revokedByEmail: email,
        revokedAt: FieldValue.serverTimestamp(),
        updatedAt: FieldValue.serverTimestamp(),
      });
      invalidateParentLinkCache(String(data.parentUid || ""), String(data.childUid || ""));
      await db.collection(AUDIT_COLLECTION).add({
        action: "PARENT_ACCESS_REVOKED",
        linkId,
        parentUid: data.parentUid,
        childUid: data.childUid,
        actorUid: user.uid,
        actorEmail: email,
        createdAt: FieldValue.serverTimestamp(),
      });
      return res.status(200).json({ status: "REVOKED", linkId, message: "Parent access has been revoked immediately." });
    }

    return res.status(400).json({ error: "UNKNOWN_ACTION", message: "Supported actions: request, accept, decline, cancel, revoke." });
  } catch (error) {
    if (error instanceof ParentAccessError) {
      return res.status(error.statusCode).json({ error: error.code, message: error.message });
    }
    const message = error instanceof Error ? error.message : "Unexpected parent-access error.";
    if (message === "FIREBASE_ADMIN_NOT_CONFIGURED" || message === "MISSING_BEARER_TOKEN" || message === "EMAIL_NOT_VERIFIED" || message === "INVALID_FIREBASE_TOKEN") {
      return handleAuthError(error, res);
    }
    return res.status(500).json({ error: "PARENT_ACCESS_FAILED", message: "Unable to process parent access. Try again." });
  }
}
