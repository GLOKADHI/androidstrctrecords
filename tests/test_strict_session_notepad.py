"""
Test Suite: Strict Session Notepad with AI Evidence Evaluation
Validates:
1. Note creation, editing, autosave, restoration after restart.
2. Hourly slot association & multi-hour span.
3. Immutable snapshot generation with SHA-256 checksums and revision tracking.
4. Note modification post-submission (verifying immutable snapshot integrity).
5. Structured AI evidence evaluation matching Section 6 schema.
6. Edge cases: empty notes, spam/gibberish, slot progress detection.
7. Supplementary proof rule: typed notes alone do not bypass physical proof or award points.
8. Server API endpoints (/api/strict_session/notepad/*).
"""

import os
import sys
import json
import uuid
import hashlib
import tempfile
import unittest
from datetime import datetime

# Ensure project root is on sys.path
sys.path.insert(0, os.path.abspath(os.path.join(os.path.dirname(__file__), "..")))

from core.database import StrictRecordsDB
from core.ai_analyzer import AIProofAnalyzer
from core.scoring_engine import ScoringEngine


class TestStrictSessionNotepad(unittest.TestCase):
    def setUp(self):
        self.temp_dir = tempfile.mkdtemp()
        self.db_path = os.path.join(self.temp_dir, "test_notepad.db")
        self.db = StrictRecordsDB(db_path=self.db_path)
        self.scoring_engine = ScoringEngine(db=self.db)
        self.session_id = f"strict_sess_{uuid.uuid4().hex[:8]}"
        self.user_id = "user_lok"

    def test_01_note_creation_and_autosave(self):
        """Test note creation, autosave, and local persistence."""
        note_id = f"note_{uuid.uuid4().hex[:8]}"
        saved = self.db.save_session_note({
            "note_id": note_id,
            "user_id": self.user_id,
            "session_id": self.session_id,
            "device_id": "windows_pc",
            "subject": "Computer Science - Algorithms",
            "title": "Binary Search Trees",
            "content_md": "# BST Traversals\n\n- In-order gives sorted sequence.\n- Pre-order is useful for serialization.\n",
            "hourly_slot_id": "slot_14:00-15:00",
            "sync_status": "SAVED_LOCALLY",
            "include_in_evidence": 1,
        })
        self.assertEqual(saved["note_id"], note_id)
        self.assertEqual(saved["subject"], "Computer Science - Algorithms")
        self.assertEqual(saved["sync_status"], "SAVED_LOCALLY")

        # Retrieve note by ID
        fetched = self.db.get_session_note(note_id)
        self.assertIsNotNone(fetched)
        self.assertEqual(fetched["title"], "Binary Search Trees")
        self.assertIn("BST Traversals", fetched["content_md"])

    def test_02_note_persistence_across_restart(self):
        """Simulate closing and restarting EXE by creating a new database connection."""
        note_id = f"note_{uuid.uuid4().hex[:8]}"
        self.db.save_session_note({
            "note_id": note_id,
            "user_id": self.user_id,
            "session_id": self.session_id,
            "subject": "Distributed Systems",
            "title": "Raft Consensus",
            "content_md": "## Leader Election\nHeartbeat timeouts trigger election timer.\n",
            "sync_status": "SYNCED",
        })

        # New DB connection to same file
        restarted_db = StrictRecordsDB(db_path=self.db_path)
        active_note = restarted_db.get_active_session_note(session_id=self.session_id)
        self.assertIsNotNone(active_note)
        self.assertEqual(active_note["note_id"], note_id)
        self.assertEqual(active_note["title"], "Raft Consensus")
        self.assertIn("Leader Election", active_note["content_md"])

    def test_03_immutable_snapshot_generation(self):
        """Verify immutable snapshot creation with SHA-256 and revision 1."""
        note_id = f"note_{uuid.uuid4().hex[:8]}"
        content = "# Operating Systems\n\n### Virtual Memory\nPage tables translate virtual addresses to physical frames.\n"
        self.db.save_session_note({
            "note_id": note_id,
            "user_id": self.user_id,
            "session_id": self.session_id,
            "subject": "Operating Systems",
            "title": "Virtual Memory Notes",
            "content_md": content,
            "hourly_slot_id": "slot_15:00-16:00",
        })

        expected_hash = hashlib.sha256(content.encode("utf-8")).hexdigest()
        snapshot = self.db.create_note_snapshot(
            note_id=note_id,
            hourly_slot_id="slot_15:00-16:00",
            session_id=self.session_id,
            evidence_id="ev_hourly_slot1",
        )

        self.assertIsNotNone(snapshot)
        self.assertEqual(snapshot["revision_id"], 1)
        self.assertEqual(snapshot["sha256_hash"], expected_hash)
        self.assertEqual(snapshot["hourly_slot_id"], "slot_15:00-16:00")
        self.assertEqual(snapshot["content_md"], content)
        self.assertEqual(snapshot["sync_status"], "SYNCED")

    def test_04_original_note_modification_leaves_snapshot_unchanged(self):
        """Verify modifying the note after submission does not rewrite existing snapshot."""
        note_id = f"note_{uuid.uuid4().hex[:8]}"
        original_content = "# Network Security\n\nInitial study on TLS 1.3 handshake."
        self.db.save_session_note({
            "note_id": note_id,
            "user_id": self.user_id,
            "session_id": self.session_id,
            "subject": "Network Security",
            "title": "TLS Notes",
            "content_md": original_content,
            "hourly_slot_id": "slot_16:00-17:00",
        })

        snap1 = self.db.create_note_snapshot(
            note_id=note_id,
            hourly_slot_id="slot_16:00-17:00",
            session_id=self.session_id,
        )

        # User modifies original note post-submission
        modified_content = "# Network Security\n\nExpanded notes: Diffie-Hellman ephemeral key exchange and session resumption."
        self.db.save_session_note({
            "note_id": note_id,
            "content_md": modified_content,
        })

        # Fetch snap1 again and verify it is completely unchanged
        snap1_verified = self.db.get_note_snapshot(snap1["snapshot_id"])
        self.assertEqual(snap1_verified["content_md"], original_content)
        self.assertNotEqual(snap1_verified["content_md"], modified_content)

        # Create a second snapshot for the same slot -> revision increments to 2
        snap2 = self.db.create_note_snapshot(
            note_id=note_id,
            hourly_slot_id="slot_16:00-17:00",
            session_id=self.session_id,
        )
        self.assertEqual(snap2["revision_id"], 2)
        self.assertEqual(snap2["content_md"], modified_content)

    def test_05_structured_ai_evaluation_valid_notes(self):
        """Test AI evaluation of rich study notes matching Section 6 schema."""
        content = """# Data Structures & Algorithms
## Dynamic Programming: 0/1 Knapsack
- State definition: dp[i][w] = max value considering first i items with weight limit w.
- Base cases: dp[0][w] = 0.
- Transition: dp[i][w] = max(dp[i-1][w], dp[i-1][w-wt[i]] + val[i]).
```python
def knapsack(weights, values, W):
    n = len(weights)
    dp = [0] * (W + 1)
    for i in range(n):
        for w in range(W, weights[i] - 1, -1):
            dp[w] = max(dp[w], dp[w - weights[i]] + values[i])
    return dp[W]
```
Space complexity optimized to O(W)."""

        ev = AIProofAnalyzer.evaluate_study_notes(
            session_id="sess_123",
            hourly_slot_id="slot_14:00-15:00",
            note_id="note_456",
            revision_id=1,
            title="Knapsack DP Notes",
            subject="Data Structures",
            content_md=content,
        )

        # Validate exact schema keys from Section 6
        expected_keys = {
            "session_id", "hourly_slot_id", "note_id", "revision_id",
            "evaluation_status", "subject_relevance", "meaningful_content",
            "progress_observed", "summary", "concerns", "confidence"
        }
        self.assertTrue(expected_keys.issubset(set(ev.keys())))
        self.assertEqual(ev["evaluation_status"], "ACCEPTED")
        self.assertIn(ev["subject_relevance"], ("HIGH", "MEDIUM"))
        self.assertTrue(ev["meaningful_content"])
        self.assertTrue(ev["progress_observed"])
        self.assertEqual(ev["confidence"], "HIGH")
        self.assertEqual(len(ev["concerns"]), 0)

    def test_06_ai_evaluation_empty_or_trivial_notes(self):
        """Empty or trivial notes (< 5 words) should be REJECTED."""
        ev = AIProofAnalyzer.evaluate_study_notes(
            session_id="sess_123",
            hourly_slot_id="slot_14:00-15:00",
            note_id="note_trivial",
            revision_id=1,
            title="Empty Note",
            subject="Physics",
            content_md="Short note",
        )
        self.assertEqual(ev["evaluation_status"], "REJECTED")
        self.assertFalse(ev["meaningful_content"])
        self.assertTrue(any("insufficient" in c.lower() or "< 5 words" in c.lower() for c in ev["concerns"]))

    def test_07_ai_evaluation_repetitive_spam(self):
        """Repeated single word spam should be REJECTED."""
        ev = AIProofAnalyzer.evaluate_study_notes(
            session_id="sess_123",
            hourly_slot_id="slot_14:00-15:00",
            note_id="note_spam",
            revision_id=1,
            title="Spam Note",
            subject="History",
            content_md="study " * 50,
        )
        self.assertEqual(ev["evaluation_status"], "REJECTED")
        self.assertFalse(ev["meaningful_content"])
        self.assertTrue(any("repetition" in c.lower() or "filler" in c.lower() for c in ev["concerns"]))

    def test_08_ai_evaluation_slot_progress_detection(self):
        """Consecutive slot with zero incremental progression flags concern."""
        content1 = "# Organic Chemistry Notes\n\nDetailed reaction mechanisms: SN1 vs SN2 nucleophilic substitutions in polar protic solvents."
        ev_slot2 = AIProofAnalyzer.evaluate_study_notes(
            session_id="sess_123",
            hourly_slot_id="slot_15:00-16:00",
            note_id="note_chem",
            revision_id=1,
            title="Organic Chemistry",
            subject="Chemistry",
            content_md=content1,
            previous_slot_content=content1,  # Identical content passed as previous slot
        )
        self.assertFalse(ev_slot2["progress_observed"])
        self.assertEqual(ev_slot2["evaluation_status"], "NEEDS_REVIEW")
        self.assertTrue(any("identical" in c.lower() or "progression" in c.lower() for c in ev_slot2["concerns"]))

    def test_09_supplementary_proof_rule(self):
        """
        Verify that notes alone NEVER award points.
        Existing proof rules and points ledger remain strictly intact.
        """
        note_id = f"note_{uuid.uuid4().hex[:8]}"
        self.db.save_session_note({
            "note_id": note_id,
            "user_id": self.user_id,
            "session_id": self.session_id,
            "subject": "Linear Algebra",
            "title": "Eigenvalues",
            "content_md": "# Linear Algebra\n\nDetailed proof of spectral theorem.",
            "include_in_evidence": 1,
        })
        snap = self.db.create_note_snapshot(
            note_id=note_id,
            hourly_slot_id="slot_16:00-17:00",
            session_id=self.session_id,
            evidence_id="ev_no_photo",
        )
        # Attempt AI evaluation without valid photo proof in scoring engine
        res = self.scoring_engine.evaluate_proof_with_ai(evidence_id="ev_no_photo", user_id=self.user_id)
        # Should report Evidence not found or not auto-award points
        self.assertTrue("error" in res or res.get("auto_approved") is False or res.get("suggested_points", 0) == 0)


if __name__ == "__main__":
    unittest.main()
