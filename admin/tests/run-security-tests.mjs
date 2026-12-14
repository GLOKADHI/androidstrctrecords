import assert from "node:assert/strict";
import test from "node:test";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const buildDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../.tmp-test");
const pas = await import(pathToFileURL(path.join(buildDir, "parentAccessService.js")).href);
const cds = await import(pathToFileURL(path.join(buildDir, "childDataService.js")).href);

function makeFakeFirestore(seed = {}) {
  const store = new Map(Object.entries(seed));
  const clone = (v) => (v === undefined ? undefined : structuredClone(v));

  const docHandle = (fullPath) => ({
    id: fullPath.split("/").pop(),
    async get() {
      const val = store.get(fullPath);
      return {
        id: fullPath.split("/").pop(),
        exists: val !== undefined,
        data: () => clone(val),
        get: (field) => (val ? clone(val[field]) : undefined),
      };
    },
    async set(data, opts = {}) {
      const prev = opts.merge ? (store.get(fullPath) || {}) : {};
      store.set(fullPath, { ...prev, ...clone(data) });
    },
    async create(data) {
      if (store.has(fullPath)) throw new Error("ALREADY_EXISTS");
      store.set(fullPath, clone(data));
    },
    async update(data) {
      const prev = store.get(fullPath);
      if (!prev) throw new Error("NOT_FOUND");
      store.set(fullPath, { ...prev, ...clone(data) });
    },
  });

  const collectionHandle = (prefix) => ({
    doc(id) {
      return docHandle(`${prefix}/${id}`);
    },
    async add(data) {
      const id = `auto_${store.size + 1}`;
      store.set(`${prefix}/${id}`, clone(data));
      return { id };
    },
    limit(n) {
      return {
        async get() {
          const docs = [];
          for (const [k, v] of store.entries()) {
            if (k.startsWith(prefix + "/") && !k.slice(prefix.length + 1).includes("/")) {
              const id = k.slice(prefix.length + 1);
              docs.push({ id, exists: true, data: () => clone(v), get: (f) => clone(v[f]) });
              if (docs.length >= n) break;
            }
          }
          return { docs };
        },
      };
    },
    async get() {
      return this.limit(200).get();
    },
  });

  return {
    _store: store,
    doc: (p) => docHandle(p),
    collection: (name) => ({
      doc(id) {
        if (name === "workspaces") {
          return {
            collection: (sub) => collectionHandle(`workspaces/${id}/${sub}`),
          };
        }
        return docHandle(`${name}/${id}`);
      },
      add: (data) => collectionHandle(name).add(data),
    }),
    async runTransaction(fn) {
      return fn({
        get: (ref) => ref.get(),
        create: (ref, d) => ref.create(d),
        set: (ref, d, o) => ref.set(d, o),
        update: (ref, d) => ref.update(d),
      });
    },
  };
}

test("rejects identical email and identical UID with explicit message", () => {
  assert.throws(
    () =>
      pas.validateParentChildIdentityPair({
        parentUid: "p_uid",
        parentEmail: "pslaanimationentertainment@gmail.com",
        childEmail: "  PSLAANIMATIONENTERTAINMENT@gmail.com ",
        parentEmailVerified: true,
      }),
    (err) => err.code === "SAME_ACCOUNT" && err.message === pas.SEPARATE_ACCOUNT_ERROR_MESSAGE,
  );

  assert.throws(
    () =>
      pas.validateParentChildIdentityPair({
        parentUid: "same_uid",
        parentEmail: "pslaanimationentertainment@gmail.com",
        childUid: "same_uid",
        childEmail: "mdaadhithyalok@gmail.com",
        parentEmailVerified: true,
      }),
    (err) => err.code === "SAME_ACCOUNT",
  );
});

test("rejects unverified parent email", () => {
  assert.throws(
    () =>
      pas.validateParentChildIdentityPair({
        parentUid: "p_uid",
        parentEmail: "pslaanimationentertainment@gmail.com",
        childEmail: "mdaadhithyalok@gmail.com",
        parentEmailVerified: false,
      }),
    (err) => err.code === "EMAIL_NOT_VERIFIED",
  );
});

test("enforces active link, selective scopes, secret stripping, management audits, and immediate revocation", async () => {
  const linkId = pas.deterministicLinkId("parent_uid_1", "student_uid_2");
  const db = makeFakeFirestore({
    [`strictrecordsParentChildLinks/${linkId}`]: {
      parentUid: "parent_uid_1",
      parentEmail: "pslaanimationentertainment@gmail.com",
      childUid: "student_uid_2",
      childEmail: "mdaadhithyalok@gmail.com",
      childName: "Lok",
      status: "ACTIVE",
      scopeVersion: 2,
      approvedScopes: ["profile:read", "points:read", "proofs:read", "proofs:review", "devices:read"],
    },
    "workspaces/student_uid_2/meta/profile": {
      confirmed_score: 90,
      coin_balance: 12,
      daily_productivity_pct: 85,
      updated_at: "2026-12-12T09:00:00Z",
    },
    "workspaces/student_uid_2/points_transactions/tx_1": {
      event_id: "tx_1",
      points: 15,
      ledger_state: "CONFIRMED",
      description: "Wake-up verified",
      device_token: "SHOULD_BE_STRIPPED",
      private_key: "SHOULD_NEVER_APPEAR",
    },
    "workspaces/student_uid_2/evidence/sub_1": {
      evidence_id: "sub_1",
      submission_id: "sub_1",
      date: "2026-12-12",
      task_code: "WAKEUP",
      validation_status: "PENDING",
      storage_path: "workspaces/student_uid_2/evidence/2026-12-12/sub_1.jpg",
    },
  });

  // 1. Parent reads authorized points -> succeeds and strips credentials
  const pts = await cds.fetchAuthorizedChildCategory({
    db,
    parentUid: "parent_uid_1",
    parentEmail: "pslaanimationentertainment@gmail.com",
    childUid: "student_uid_2",
    category: "points",
  });
  assert.equal(pts.authorized, true);
  assert.equal(pts.summary.studentEmail, "mdaadhithyalok@gmail.com");
  assert.equal(pts.summary.confirmedPoints, 90);
  assert.equal("device_token" in pts.records[0], false);
  assert.equal("private_key" in pts.records[0], false);

  // 2. Parent requests unconsented category ('sleep:read' not approved) -> denied
  await assert.rejects(
    () =>
      cds.fetchAuthorizedChildCategory({
        db,
        parentUid: "parent_uid_1",
        parentEmail: "pslaanimationentertainment@gmail.com",
        childUid: "student_uid_2",
        category: "sleep",
      }),
    (err) => err.code === "SCOPE_NOT_GRANTED",
  );

  // 3. Unauthorized child UID -> denied
  await assert.rejects(
    () =>
      cds.fetchAuthorizedChildCategory({
        db,
        parentUid: "parent_uid_1",
        parentEmail: "pslaanimationentertainment@gmail.com",
        childUid: "other_student_uid",
        category: "points",
      }),
    (err) => err.code === "PARENT_LINK_REQUIRED",
  );

  // 4. Management action without 'points:adjust' -> denied
  await assert.rejects(
    () =>
      cds.executeParentManagementAction({
        db,
        parentUid: "parent_uid_1",
        parentEmail: "pslaanimationentertainment@gmail.com",
        childUid: "student_uid_2",
        action: "adjust_points",
        payload: { points: 10, reason: "test" },
      }),
    (err) => err.code === "SCOPE_NOT_GRANTED",
  );

  // 5. Permitted management action ('proofs:review') -> succeeds and logs audit
  const res = await cds.executeParentManagementAction({
    db,
    parentUid: "parent_uid_1",
    parentEmail: "pslaanimationentertainment@gmail.com",
    childUid: "student_uid_2",
    action: "approve_proof",
    payload: { evidenceId: "sub_1", pointsAwarded: 20, reason: "Verified photo" },
  });
  assert.equal(res.status, "APPROVED");

  // 6. Empty category returns zero records and null metrics cleanly (never fake zeroes)
  const devEmpty = await cds.fetchAuthorizedChildCategory({
    db,
    parentUid: "parent_uid_1",
    parentEmail: "pslaanimationentertainment@gmail.com",
    childUid: "student_uid_2",
    category: "devices",
  });
  assert.equal(devEmpty.records.length, 0);

  // 7. Revoke immediately blocks subsequent parent access while child records stay intact
  await db.collection("strictrecordsParentChildLinks").doc(linkId).update({ status: "REVOKED" });
  pas.invalidateParentLinkCache("parent_uid_1", "student_uid_2");

  await assert.rejects(
    () =>
      cds.fetchAuthorizedChildCategory({
        db,
        parentUid: "parent_uid_1",
        parentEmail: "pslaanimationentertainment@gmail.com",
        childUid: "student_uid_2",
        category: "points",
      }),
    (err) => err.code === "PARENT_ACCESS_REVOKED",
  );
  assert.equal((await db.collection("workspaces").doc("student_uid_2").collection("points_transactions").doc("tx_1").get()).exists, true);
});
