import { randomBytes, scryptSync, timingSafeEqual } from "node:crypto";
import type { Firestore } from "firebase-admin/firestore";

const PIN_DOC_PATH = "admin_security/revocation_pin";
const MAX_FAILED_ATTEMPTS = 5;
const LOCKOUT_MS = 15 * 60 * 1000;

function hashPin(pin: string, saltHex: string): string {
  return scryptSync(pin, saltHex, 32).toString("hex");
}

function verifyPinHash(pin: string, saltHex: string, expectedHex: string): boolean {
  const actual = Buffer.from(hashPin(pin, saltHex), "hex");
  const expected = Buffer.from(expectedHex, "hex");
  return actual.length === expected.length && timingSafeEqual(actual, expected);
}

export async function verifyRevocationPin(
  db: Firestore,
  actorUid: string,
  submittedPin: string
): Promise<{ ok: boolean; error?: string; lockedUntilMs?: number }> {
  const cleanPin = String(submittedPin || "").trim();
  if (!/^\d{4,12}$/.test(cleanPin)) {
    return { ok: false, error: "Invalid PIN format." };
  }

  const ref = db.doc(PIN_DOC_PATH);
  const snap = await ref.get();
  const nowMs = Date.now();

  let salt = "";
  let hash = "";
  let failedAttempts = 0;
  let lockedUntilMs = 0;

  if (!snap.exists) {
    // Provision initial server-side salted hash (never stored in plaintext)
    const initialPin = process.env.ADMIN_INITIAL_REVOCATION_PIN || "24680";
    salt = randomBytes(16).toString("hex");
    hash = hashPin(initialPin, salt);
    await ref.set({
      salt,
      hash,
      failedAttempts: 0,
      lockedUntilMs: 0,
      updatedAt: new Date(nowMs).toISOString(),
    });
  } else {
    const data = snap.data() || {};
    salt = String(data.salt || "");
    hash = String(data.hash || "");
    failedAttempts = Number(data.failedAttempts || 0);
    lockedUntilMs = Number(data.lockedUntilMs || 0);
  }

  if (lockedUntilMs > nowMs) {
    return { ok: false, error: "Too many failed attempts. Try again later.", lockedUntilMs };
  }

  const matched = verifyPinHash(cleanPin, salt, hash);
  await db.collection("admin_audit_logs").add({
    action: "ADMIN_REVOCATION_PIN_CHECK",
    actorUid,
    success: matched,
    timestamp: new Date(nowMs).toISOString(),
  });

  if (!matched) {
    const nextFailed = failedAttempts + 1;
    const nextLock = nextFailed >= MAX_FAILED_ATTEMPTS ? nowMs + LOCKOUT_MS : 0;
    await ref.set({ failedAttempts: nextFailed, lockedUntilMs: nextLock }, { merge: true });
    return { ok: false, error: "Incorrect revocation PIN.", lockedUntilMs: nextLock || undefined };
  }

  await ref.set({ failedAttempts: 0, lockedUntilMs: 0 }, { merge: true });
  return { ok: true };
}

export async function updateRevocationPin(
  db: Firestore,
  actorUid: string,
  currentPin: string,
  newPin: string
): Promise<{ ok: boolean; error?: string }> {
  const check = await verifyRevocationPin(db, actorUid, currentPin);
  if (!check.ok) return check;
  const cleanNew = String(newPin || "").trim();
  if (!/^\d{4,12}$/.test(cleanNew)) {
    return { ok: false, error: "New PIN must be 4–12 digits." };
  }
  const salt = randomBytes(16).toString("hex");
  const hash = hashPin(cleanNew, salt);
  await db.doc(PIN_DOC_PATH).set(
    {
      salt,
      hash,
      failedAttempts: 0,
      lockedUntilMs: 0,
      updatedBy: actorUid,
      updatedAt: new Date().toISOString(),
    },
    { merge: true }
  );
  return { ok: true };
}
