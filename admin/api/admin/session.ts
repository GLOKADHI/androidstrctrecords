import type { VercelRequest, VercelResponse } from "@vercel/node";
import type { QueryDocumentSnapshot } from "firebase-admin/firestore";
import {
  cleanEmail,
  configuredOwnerEmail,
  configuredStudentEmail,
  getAdminServices,
  handleAuthError,
  requireVerifiedUser,
} from "../../server/firebaseAdmin.js";

type Role = "OWNER" | "ADMIN" | "PARENT" | "READ_ONLY" | "USER";

function emailSet(value?: string): Set<string> {
  return new Set((value || "").split(/[;,\s]+/).map((entry) => entry.trim().toLowerCase()).filter(Boolean));
}

function privilegedRole(email: string, claims: Record<string, unknown>): Role | null {
  const claim = String(claims.strictrecordsRole || "").toUpperCase();
  if (claim === "OWNER" || claim === "ADMIN" || claim === "READ_ONLY") return claim;
  if (emailSet(process.env.OWNER_EMAILS).has(email) || (configuredOwnerEmail() && email === configuredOwnerEmail())) return "OWNER";
  if (emailSet(process.env.ADMIN_EMAILS).has(email)) return "ADMIN";
  if (emailSet(process.env.READ_ONLY_EMAILS).has(email)) return "READ_ONLY";
  return null;
}

function permissionsFor(role: Role, links: QueryDocumentSnapshot[]): string[] {
  const linkScopes = new Set<string>();
  links.forEach((doc) => {
    const childUid = String(doc.get("childUid") || "");
    const values = doc.get("approvedScopes");
    if (childUid && Array.isArray(values)) {
      values.forEach((value) => linkScopes.add("child:" + childUid + ":" + String(value)));
    }
  });
  if (role === "OWNER" || role === "ADMIN") return ["*", ...linkScopes];
  if (role === "READ_ONLY") {
    return ["overview:read", "proofs:read", "attendance:read", "health:read", "bookings:read", "statistics:read", "devices:read"];
  }
  if (role === "PARENT") return [...linkScopes];
  return ["parent-access:request", "parent-access:respond", "parent-access:revoke"];
}

function dateIso(value: unknown): string | null {
  if (value && typeof value === "object" && "toDate" in value) {
    return (value as { toDate: () => Date }).toDate().toISOString();
  }
  return null;
}

export default async function handler(req: VercelRequest, res: VercelResponse) {
  res.setHeader("Cache-Control", "no-store, max-age=0");
  res.setHeader("Vary", "Authorization");

  if (req.method !== "GET") {
    res.setHeader("Allow", "GET");
    return res.status(405).json({ error: "METHOD_NOT_ALLOWED", message: "Use GET for session verification." });
  }

  try {
    const decoded = await requireVerifiedUser(req);
    const email = cleanEmail(decoded.email);
    const { db } = getAdminServices();

    const [parentLinksSnap, ownerSnap] = await Promise.all([
      db.collection("strictrecordsParentChildLinks").where("parentUid", "==", decoded.uid).get(),
      db.doc("strictrecordsAppAdmin/owner").get(),
    ]);

    const activeLinks = parentLinksSnap.docs.filter((doc) => {
      const childUid = String(doc.get("childUid") || "");
      const childEmail = cleanEmail(doc.get("childEmail"));
      const parentEmail = cleanEmail(doc.get("parentEmail"));
      return doc.get("status") === "ACTIVE" && childUid !== decoded.uid && (!parentEmail || parentEmail !== childEmail);
    });

    const ownerUid = ownerSnap.exists ? String(ownerSnap.get("ownerUid") || "") : "";
    const ownerEmail = ownerSnap.exists ? cleanEmail(ownerSnap.get("ownerEmail")) : "";
    const elevated =
      ownerSnap.exists && ownerUid === decoded.uid && (!ownerEmail || ownerEmail === email)
        ? "OWNER"
        : privilegedRole(email, decoded as Record<string, unknown>);

    const studentEmail = configuredStudentEmail();
    const role: Role = elevated || (activeLinks.length > 0 ? "PARENT" : "USER");
    const linkedChildren = activeLinks.map((doc) => ({
      linkId: doc.id,
      childUid: doc.get("childUid"),
      childEmail: cleanEmail(doc.get("childEmail")),
      childName: doc.get("childName") || "",
      scopes: Array.isArray(doc.get("approvedScopes")) ? doc.get("approvedScopes") : [],
      scopeVersion: Number(doc.get("scopeVersion") || 1),
      linkedAt: dateIso(doc.get("acceptedAt")),
    }));

    return res.status(200).json({
      uid: decoded.uid,
      email,
      displayName: typeof decoded.name === "string" ? decoded.name : undefined,
      role,
      permissions: permissionsFor(role, activeLinks),
      linkedChildren,
      emailVerified: true,
      appOwnerRegistered: ownerSnap.exists,
      appOwnerEmail: ownerEmail || configuredOwnerEmail(),
      studentAccountEmail: studentEmail || undefined,
      accountType: email && studentEmail && email === studentEmail
        ? "STUDENT"
        : (activeLinks.length > 0 || role === "PARENT" || role === "OWNER" ? "PARENT" : "STANDARD"),
    });
  } catch (error) {
    return handleAuthError(error, res);
  }
}
