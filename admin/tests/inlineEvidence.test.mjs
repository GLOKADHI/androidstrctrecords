import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import test from "node:test";
import {
  decodeAndVerifyInlineEvidence,
  isInlineEvidenceDoc,
  isInlineStoragePath,
  isSafeEvidencePath,
  summarizeInlineEvidenceFields,
} from "../node_modules/.tmp/server_test/server/inlineEvidence.js";

function makeDeterministicJpegBytes(totalBytes) {
  const buf = Buffer.alloc(totalBytes);
  // JPEG SOI + APP0 header
  buf[0] = 0xff;
  buf[1] = 0xd8;
  buf[2] = 0xff;
  buf[3] = 0xe0;
  for (let i = 4; i < totalBytes - 2; i += 1) {
    buf[i] = (i * 31 + 17) & 0xff;
  }
  // JPEG EOI
  buf[totalBytes - 2] = 0xff;
  buf[totalBytes - 1] = 0xd9;
  return buf;
}

function sha256Hex(buf) {
  return createHash("sha256").update(buf).digest("hex").toLowerCase();
}

const TARGET_SUBMISSION_ID = "wk_sub_20261216_3ce369cecbd4";
const TARGET_EVIDENCE_ID = "wk_ev_20261216_737d72a4fb0a";
const TARGET_BYTES_LEN = 48029;

test("verifies exact 48,029-byte Wake-Up JPEG payload and SHA-256 for ORIGINAL_EVIDENCE_SYNCED", () => {
  const jpegBytes = makeDeterministicJpegBytes(TARGET_BYTES_LEN);
  const expectedSha = sha256Hex(jpegBytes);
  const b64 = jpegBytes.toString("base64");

  const doc = {
    evidence_id: TARGET_EVIDENCE_ID,
    submission_id: TARGET_SUBMISSION_ID,
    file_name: `${TARGET_EVIDENCE_ID}.jpg`,
    mime_type: "image/jpeg",
    storage_mode: "firestore_inline",
    storage_path: `firestore_inline/2026-12-16/${TARGET_EVIDENCE_ID}`,
    sync_fidelity: "ORIGINAL_EVIDENCE_SYNCED",
    original_byte_size: TARGET_BYTES_LEN,
    stored_byte_size: TARGET_BYTES_LEN,
    original_sha256: expectedSha,
    sha256_checksum: expectedSha,
    inline_payload_b64: b64,
  };

  assert.equal(isInlineEvidenceDoc(doc), true);
  assert.equal(isInlineStoragePath(doc.storage_path), true);

  const decoded = decodeAndVerifyInlineEvidence(doc);
  assert.equal(decoded.ok, true);
  assert.equal(decoded.buffer.length, TARGET_BYTES_LEN);
  assert.equal(decoded.buffer.equals(jpegBytes), true);
  assert.equal(decoded.sha256, expectedSha);
  assert.equal(decoded.syncFidelity, "ORIGINAL_EVIDENCE_SYNCED");
  assert.equal(decoded.mimeType, "image/jpeg");
  assert.equal(decoded.evidenceId, TARGET_EVIDENCE_ID);
});

test("returns 422 CHECKSUM_MISMATCH on SHA-256 or byte-length mismatch", () => {
  const jpegBytes = makeDeterministicJpegBytes(TARGET_BYTES_LEN);
  const b64 = jpegBytes.toString("base64");

  const shaMismatch = decodeAndVerifyInlineEvidence({
    evidence_id: TARGET_EVIDENCE_ID,
    submission_id: TARGET_SUBMISSION_ID,
    sync_fidelity: "ORIGINAL_EVIDENCE_SYNCED",
    original_byte_size: TARGET_BYTES_LEN,
    original_sha256: "0".repeat(64),
    inline_payload_b64: b64,
  });
  assert.equal(shaMismatch.ok, false);
  assert.equal(shaMismatch.statusCode, 422);
  assert.equal(shaMismatch.code, "CHECKSUM_MISMATCH");

  const sizeMismatch = decodeAndVerifyInlineEvidence({
    evidence_id: TARGET_EVIDENCE_ID,
    submission_id: TARGET_SUBMISSION_ID,
    sync_fidelity: "ORIGINAL_EVIDENCE_SYNCED",
    original_byte_size: TARGET_BYTES_LEN + 100,
    original_sha256: sha256Hex(jpegBytes),
    inline_payload_b64: b64,
  });
  assert.equal(sizeMismatch.ok, false);
  assert.equal(sizeMismatch.statusCode, 422);
  assert.equal(sizeMismatch.code, "CHECKSUM_MISMATCH");
});

test("verifies INLINE_PREVIEW_SYNCED derivative against derivative_sha256 without comparing against original_sha256", () => {
  const originalBytes = makeDeterministicJpegBytes(320000);
  const previewBytes = makeDeterministicJpegBytes(18400);
  const originalSha = sha256Hex(originalBytes);
  const previewSha = sha256Hex(previewBytes);

  const previewDoc = {
    evidence_id: "ev_preview_1",
    submission_id: "sub_preview_1",
    mime_type: "image/jpeg",
    storage_mode: "firestore_inline",
    sync_fidelity: "INLINE_PREVIEW_SYNCED",
    original_byte_size: originalBytes.length,
    stored_byte_size: previewBytes.length,
    original_sha256: originalSha,
    derivative_sha256: previewSha,
    inline_preview_b64: previewBytes.toString("base64"),
  };

  const okRes = decodeAndVerifyInlineEvidence(previewDoc);
  assert.equal(okRes.ok, true);
  assert.equal(okRes.buffer.length, previewBytes.length);
  assert.equal(okRes.sha256, previewSha);
  assert.equal(okRes.syncFidelity, "INLINE_PREVIEW_SYNCED");

  const badDerivative = decodeAndVerifyInlineEvidence({
    ...previewDoc,
    derivative_sha256: "f".repeat(64),
  });
  assert.equal(badDerivative.ok, false);
  assert.equal(badDerivative.statusCode, 422);
  assert.equal(badDerivative.code, "CHECKSUM_MISMATCH");
});

test("maintains legacy b99d235 inline_preview_b64 compatibility without false 422 CHECKSUM_MISMATCH", () => {
  const originalBytes = makeDeterministicJpegBytes(TARGET_BYTES_LEN);
  const legacyPreviewBytes = makeDeterministicJpegBytes(9500);
  const originalSha = sha256Hex(originalBytes);

  // Legacy b99d235 doc has inline_preview_b64 + storage_mode=firestore_inline_spark + original sha256_checksum,
  // but omits sync_fidelity and derivative_sha256.
  const legacyDoc = {
    evidence_id: TARGET_EVIDENCE_ID,
    submission_id: TARGET_SUBMISSION_ID,
    storage_mode: "firestore_inline_spark",
    storage_path: `firestore_inline/2026-12-16/${TARGET_EVIDENCE_ID}`,
    mime_type: "image/jpeg",
    sha256_checksum: originalSha,
    inline_preview_b64: legacyPreviewBytes.toString("base64"),
  };

  const decoded = decodeAndVerifyInlineEvidence(legacyDoc);
  assert.equal(decoded.ok, true);
  assert.equal(decoded.buffer.length, legacyPreviewBytes.length);
  assert.equal(decoded.syncFidelity, "INLINE_PREVIEW_SYNCED");
});

test("rejects path traversal sequences including .. and %2e%2e", () => {
  assert.equal(isSafeEvidencePath("firestore_inline/2026-12-16/wk_ev_20261216_737d72a4fb0a"), true);
  assert.equal(isSafeEvidencePath("../secrets/key.json"), false);
  assert.equal(isSafeEvidencePath("firestore_inline/2026-12-16/../../etc/passwd"), false);
  assert.equal(isSafeEvidencePath("firestore_inline/%2e%2e/other"), false);
  assert.equal(isSafeEvidencePath("firestore_inline/%2E%2E/other"), false);
  assert.equal(isInlineStoragePath("firestore_inline/../secret"), false);
  assert.equal(isInlineStoragePath("evidence/user_1/file.jpg"), false);
});

test("summarizeInlineEvidenceFields strips raw base64 fields and attaches byte summary", () => {
  const jpegBytes = makeDeterministicJpegBytes(TARGET_BYTES_LEN);
  const sha = sha256Hex(jpegBytes);
  const rawDoc = {
    evidence_id: TARGET_EVIDENCE_ID,
    submission_id: TARGET_SUBMISSION_ID,
    storage_mode: "firestore_inline",
    original_byte_size: TARGET_BYTES_LEN,
    stored_byte_size: TARGET_BYTES_LEN,
    original_sha256: sha,
    inline_payload_b64: jpegBytes.toString("base64"),
  };

  const summarized = summarizeInlineEvidenceFields(rawDoc);
  assert.equal("inline_payload_b64" in summarized, false);
  assert.equal("inline_preview_b64" in summarized, false);
  assert.equal(summarized.has_inline_payload, true);
  assert.equal(summarized.inline_payload_bytes, TARGET_BYTES_LEN);
  assert.equal(summarized.sync_fidelity, "ORIGINAL_EVIDENCE_SYNCED");
  // Original input object is not mutated
  assert.equal("inline_payload_b64" in rawDoc, true);
});

test("rejects mixed-encoded and double-encoded path traversal sequences (%2e., .%2e, %252e)", () => {
  assert.equal(isSafeEvidencePath("firestore_inline/%2e./other"), false);
  assert.equal(isSafeEvidencePath("firestore_inline/.%2e/other"), false);
  assert.equal(isSafeEvidencePath("evidence/child_1/%2e./secret.jpg"), false);
  assert.equal(isSafeEvidencePath("firestore_inline/%252e%252e/other"), false);
  assert.equal(isInlineStoragePath("firestore_inline/%2e./other"), false);
});

test("sanitizes unsafe image/svg+xml and non-raster mime_type values to image/jpeg", () => {
  const jpegBytes = makeDeterministicJpegBytes(128);
  const sha = sha256Hex(jpegBytes);
  const b64 = jpegBytes.toString("base64");

  const svgMime = decodeAndVerifyInlineEvidence({
    evidence_id: "ev_svg_mime",
    submission_id: "sub_svg_mime",
    sync_fidelity: "ORIGINAL_EVIDENCE_SYNCED",
    original_byte_size: 128,
    original_sha256: sha,
    mime_type: "image/svg+xml",
    inline_payload_b64: b64,
  });
  assert.equal(svgMime.ok, true);
  assert.equal(svgMime.mimeType, "image/jpeg");

  const htmlMime = decodeAndVerifyInlineEvidence({
    evidence_id: "ev_html_mime",
    submission_id: "sub_html_mime",
    sync_fidelity: "ORIGINAL_EVIDENCE_SYNCED",
    original_byte_size: 128,
    original_sha256: sha,
    mime_type: "text/html",
    inline_payload_b64: b64,
  });
  assert.equal(htmlMime.ok, true);
  assert.equal(htmlMime.mimeType, "image/jpeg");
});

test("handles missing storage_mode on legacy docs and huge/malformed inline_payload_b64 in summarizeInlineEvidenceFields", () => {
  const bytes250k = makeDeterministicJpegBytes(256000);
  const b64250k = bytes250k.toString("base64");
  assert.equal(b64250k.length, 341336);

  const legacyOriginal = {
    evidence_id: "ev_legacy_orig",
    sha256_checksum: sha256Hex(bytes250k),
    inline_payload_b64: b64250k,
  };
  assert.equal(isInlineEvidenceDoc(legacyOriginal), true);
  const decodedLegacy = decodeAndVerifyInlineEvidence(legacyOriginal);
  assert.equal(decodedLegacy.ok, true);
  assert.equal(decodedLegacy.buffer.length, 256000);

  const hugeDoc = {
    evidence_id: "ev_huge",
    inline_payload_b64: "A".repeat(750000),
  };
  const hugeSum = summarizeInlineEvidenceFields(hugeDoc);
  assert.equal("inline_payload_b64" in hugeSum, false);
  assert.equal(hugeSum.has_inline_payload, true);
  assert.equal(hugeSum.inline_payload_bytes, 562500);

  const malformedDoc = {
    evidence_id: "ev_malformed",
    inline_payload_b64: "%%%NOT_BASE64%%%" + "!".repeat(100),
  };
  const malformedSum = summarizeInlineEvidenceFields(malformedDoc);
  assert.equal("inline_payload_b64" in malformedSum, false);
  assert.equal(malformedSum.has_inline_payload, true);
  assert.equal(typeof malformedSum.inline_payload_bytes, "number");
});

test("rejects backslash/control-char traversal and preserves safe raster mime types", () => {
  assert.equal(isSafeEvidencePath("firestore_inline\\..\\secret.jpg"), false);
  assert.equal(isSafeEvidencePath("firestore_inline/2026-12-16/bad\x00.jpg"), false);
  assert.equal(isInlineStoragePath("firestore_inline\\2026-12-16\\wk_ev"), false);

  const pngBytes = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 4]);
  const pngRes = decodeAndVerifyInlineEvidence({
    evidence_id: "ev_png_safe",
    mime_type: "IMAGE/PNG",
    sync_fidelity: "ORIGINAL_EVIDENCE_SYNCED",
    original_byte_size: pngBytes.length,
    original_sha256: sha256Hex(pngBytes),
    inline_payload_b64: pngBytes.toString("base64"),
  });
  assert.equal(pngRes.ok, true);
  assert.equal(pngRes.mimeType, "image/png");
});
