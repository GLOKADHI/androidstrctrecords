package com.strictrecords.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProofAwardIdentityTest {
    @Test fun differentAgentsAndEvidenceForOneActivityAreOneReward() {
        val local = ProofAwardIdentity("ACT-1900", "local-sub", "local-ev")
        val synced = ProofAwardIdentity("ACT-1900", "server-sub", "server-ev")
        assertTrue(local.matches(synced))
    }
    @Test fun retryAndAttachmentsMatchEvenWhenActivityIsMissing() {
        assertTrue(ProofAwardIdentity(submissionId="sub", evidenceId="photo1")
            .matches(ProofAwardIdentity(submissionId="sub", evidenceId="photo2")))
        assertTrue(ProofAwardIdentity(evidenceId="ev").matches(ProofAwardIdentity(evidenceId="ev")))
    }
    @Test fun emptyOrPartiallySimilarIdentifiersDoNotSuppressOtherRewards() {
        assertFalse(ProofAwardIdentity().matches(ProofAwardIdentity()))
        assertFalse(ProofAwardIdentity("ACT-19").matches(ProofAwardIdentity("ACT-1900")))
        assertFalse(ProofAwardIdentity("ACT-BATH1").matches(ProofAwardIdentity("ACT-BATH2")))
    }
    @Test fun nullAndMissingIdentifiersAreNotSharedEntitlements() {
        assertEquals(ProofAwardIdentity(), ProofAwardIdentity.from(JSONObject("{\"activity_id\":null}")))
        assertEquals("ACT", ProofAwardIdentity.from(JSONObject().put("related_task_id", "ACT")).activityId)
    }
}
