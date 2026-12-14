"""
StrictRecords — Centralized Multi-Tier AI Validation Fallback Coordinator
========================================================================
Coordinates evidence validation across authoritative AI tiers:
  Tier 1: Taufa AI (Primary Validator)
  Tier 2: Official OpenAI Multi-Profile Fallback (Sequential Profiles 1 to 5)
  Tier 3: Ollama AI Fallback (Multimodal Vision or Advanced OCR Text)
  Tier 4: PENDING_VALIDATION / Needs Review

Strict Fallback Rules:
  1. An authentic verdict (APPROVED, REJECTED, NEEDS_REVIEW) is FINAL.
  2. Never call the next provider merely because a verdict is unfavorable.
  3. Continue the fallback chain ONLY for technical failures:
     - Request timeout / connection errors
     - Service unavailable / HTTP 5xx
     - Authentication failure / unconfigured credentials
     - Rate limit exhaustion / quota limits
     - Unparseable response schema
  4. Preserves submission ID, original image bytes, checksum, and provenance throughout.
  5. If OpenAI is disabled or unconfigured, Ollama is invoked immediately upon Taufa's failure.
  6. If all providers fail technically, retains evidence in PENDING_VALIDATION.
"""

from __future__ import annotations

import hashlib
import json
import logging
import threading
import time
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Tuple

from core.database import get_connection
from core.ocr_engine import get_ocr_engine, OcrExtractionResult
from core.ollama_validator import OllamaManager, OllamaValidator, OllamaValidationResult
from core.openai_fallback_validator import OpenAiMultiProfileManager, OpenAiValidationResult
from core.taufa_ai_validator import TaufaAiValidator, TaufaValidationResult

logger = logging.getLogger("StrictRecords.AiFallbackCoordinator")


@dataclass
class MasterValidationOutcome:
    submission_id: str
    decision: str  # PROVISIONAL_APPROVE, REJECTED, NEEDS_REVIEW, PROCESSING_ERROR
    approved: bool
    proposed_points: int
    awarded_points: int
    max_score: int
    qualifies_for_points: bool
    admin_review_required: bool
    review_status: str  # APPROVED, REJECTED, NEEDS_REVIEW
    validator_status: str  # SUCCESS, REJECTED, REVIEW_REQUIRED, FAILED_RETRYABLE, UNCONFIGURED
    validation_provider: str  # TAUFA_AI, OPENAI_FALLBACK, OLLAMA_FALLBACK, PENDING_VALIDATION
    validation_mode: str  # VISION, OCR_TEXT, HEURISTIC
    explanation: str
    reasons: List[str] = field(default_factory=list)
    warnings: List[str] = field(default_factory=list)
    ocr_result: Optional[Dict[str, Any]] = None
    validation_chain: List[Dict[str, Any]] = field(default_factory=list)
    is_technical_failure: bool = False
    raw_details: Dict[str, Any] = field(default_factory=dict)

    def to_review_dict(self, activity_id: str = "", evidence_id: str = "") -> Dict[str, Any]:
        return {
            "submission_id": self.submission_id,
            "activity_id": activity_id,
            "evidence_id": evidence_id,
            "decision": self.decision,
            "proposed_points": self.proposed_points,
            "qualifies_for_points": self.qualifies_for_points,
            "admin_review_required": self.admin_review_required,
            "category_match": self.approved or self.decision != "REJECTED",
            "description_match": self.approved or self.decision != "REJECTED",
            "evidence_match": self.approved or self.decision != "REJECTED",
            "evidence_quality": "STRONG" if self.approved else ("PARTIAL" if self.decision == "NEEDS_REVIEW" else "INSUFFICIENT"),
            "validator_status": self.validator_status,
            "review_status": self.review_status,
            "reasons": self.reasons or ([self.explanation] if self.explanation else []),
            "warnings": self.warnings,
            "validator": self.validation_provider,
            "validation_provider": self.validation_provider,
            "validation_mode": self.validation_mode,
            "validation_chain": self.validation_chain,
            "ocr_result": self.ocr_result,
            "is_technical_failure": self.is_technical_failure,
            "metadata": {"reviewed_at": datetime.now(timezone.utc).isoformat()},
        }


class AiFallbackCoordinator:
    """
    Singleton coordinator orchestrating evidence validation across Taufa, OpenAI, and Ollama.
    """
    _instance = None
    _lock = threading.Lock()

    def __new__(cls):
        with cls._lock:
            if cls._instance is None:
                cls._instance = super(AiFallbackCoordinator, cls).__new__(cls)
                cls._instance._init_coordinator()
            return cls._instance

    def _init_coordinator(self):
        self.ocr_engine = get_ocr_engine()
        self.openai_manager = OpenAiMultiProfileManager.get_instance()
        self.ollama_manager = OllamaManager.get_instance()

    def validate_submission(
        self,
        submission_id: str,
        category: str,
        description: str,
        images: List[bytes],
        image_filenames: Optional[List[str]] = None,
        metadata: Optional[Dict[str, Any]] = None,
        taufa_client: Optional[Any] = None,
        timeout: float = 45.0,
    ) -> MasterValidationOutcome:
        """
        Executes multi-tier validation adhering strictly to the fallback policy.
        """
        meta = metadata or {}
        chain_log: List[Dict[str, Any]] = []

        # Run OCR extraction upfront so all providers benefit from it
        ocr_extraction: Optional[OcrExtractionResult] = None
        if images and images[0]:
            try:
                ocr_extraction = self.ocr_engine.extract_text_and_structure(
                    images[0], submission_id=submission_id
                )
            except Exception as ocr_err:
                logger.warning("Upfront OCR extraction error: %s", ocr_err)

        ocr_dict = ocr_extraction.to_dict() if ocr_extraction else None
        ocr_text = ocr_extraction.structured_transcript if ocr_extraction else meta.get("ocr_text")

        # ─────────────────────────────────────────────────────────────────────
        # OFFLINE / LOCAL-FIRST: LM STUDIO GEMMA VISION (google/gemma-4-e4b)
        # ─────────────────────────────────────────────────────────────────────
        from core.lmstudio_validator import LMStudioValidator, is_offline_only
        offline_only = is_offline_only()
        lms = LMStudioValidator()
        if taufa_client is None and lms.probe().get("ok"):
            logger.info("Local-First: Invoking LM Studio Gemma Vision for submission %s", submission_id)
            try:
                lms_res = lms.validate_evidence(
                    submission_id=submission_id,
                    category=category,
                    description=description,
                    images=images,
                    timeout=max(90.0, timeout),
                    window_start=meta.get("window_start"),
                    window_end=meta.get("window_end"),
                )
                if lms_res and lms_res.score is not None and not lms_res.is_technical_failure:
                    chain_log.append({
                        "tier": 0,
                        "provider": "LM_STUDIO_FALLBACK",
                        "status": "COMPLETED",
                        "review_status": lms_res.review_status,
                        "score": lms_res.score,
                        "is_technical_failure": False,
                    })
                    decision = "PROVISIONAL_APPROVE" if lms_res.qualifies_for_points else (
                        "REJECTED" if lms_res.review_status == "REJECTED" else "NEEDS_REVIEW"
                    )
                    return MasterValidationOutcome(
                        submission_id=submission_id,
                        decision=decision,
                        approved=lms_res.qualifies_for_points,
                        proposed_points=lms_res.score or 0,
                        awarded_points=(lms_res.score or 0) if lms_res.qualifies_for_points else 0,
                        max_score=8,
                        qualifies_for_points=lms_res.qualifies_for_points,
                        admin_review_required=decision == "NEEDS_REVIEW",
                        review_status=lms_res.review_status,
                        validator_status=lms_res.validator_status or "SUCCESS",
                        validation_provider="LM_STUDIO_FALLBACK",
                        validation_mode="VISION",
                        explanation=lms_res.reason or "LM Studio Gemma validation completed.",
                        reasons=[lms_res.reason] if lms_res.reason else [],
                        warnings=lms_res.warnings or [],
                        ocr_result=ocr_dict,
                        validation_chain=chain_log,
                        is_technical_failure=False,
                        raw_details=lms_res.model_metadata,
                    )
                chain_log.append({
                    "tier": 0,
                    "provider": "LM_STUDIO_FALLBACK",
                    "status": "TECHNICAL_FAILURE",
                    "reason": lms_res.reason if lms_res else "LM Studio returned technical error.",
                    "is_technical_failure": True,
                })
            except Exception as lms_err:
                chain_log.append({
                    "tier": 0,
                    "provider": "LM_STUDIO_FALLBACK",
                    "status": "TECHNICAL_FAILURE",
                    "reason": str(lms_err),
                    "is_technical_failure": True,
                })

        # ─────────────────────────────────────────────────────────────────────
        # TIER 1: TAUFA AI (PRIMARY - skipped when STRICTRECORDS_OFFLINE_AI=1)
        # ─────────────────────────────────────────────────────────────────────
        taufa_failed_technically = False
        taufa_tech_reason = ""
        if offline_only and taufa_client is None:
            taufa_failed_technically = True
            taufa_tech_reason = "Skipped external Taufa AI in offline mode."
            chain_log.append({
                "tier": 1,
                "provider": "TAUFA_AI",
                "status": "SKIPPED_OFFLINE",
                "reason": taufa_tech_reason,
                "is_technical_failure": True,
            })
        else:
            try:
                logger.info("Tier 1: Invoking Taufa AI Primary Validator for submission %s", submission_id)
                taufa_val = TaufaAiValidator()
                # Attempt primary validation
                t_res: TaufaValidationResult = taufa_val.validate_hourly_submission(
                    submission_id=submission_id,
                    category=category,
                    description=description,
                    images=images,
                    image_filenames=image_filenames,
                    timeout=timeout,
                    metadata={**meta, "ocr_text": ocr_text},
                    taufa_client=taufa_client,
                )

                # Check if Taufa succeeded non-technically
                if t_res and not t_res.is_technical_failure and t_res.validator_status not in ("UNCONFIGURED", "FAILED_RETRYABLE", "FAILED_FINAL", "PROCESSING_ERROR"):
                    logger.info("Tier 1: Taufa AI completed with final verdict %s (Score: %s)", t_res.review_status, t_res.score)
                    chain_log.append({
                        "tier": 1,
                        "provider": t_res.validation_provider or "TAUFA_AI",
                        "status": "COMPLETED",
                        "review_status": t_res.review_status,
                        "score": t_res.score,
                        "is_technical_failure": False,
                    })

                    decision = "PROVISIONAL_APPROVE" if t_res.qualifies_for_points else (
                        "REJECTED" if t_res.review_status == "REJECTED" else "NEEDS_REVIEW"
                    )
                    return MasterValidationOutcome(
                        submission_id=submission_id,
                        decision=decision,
                        approved=t_res.qualifies_for_points,
                        proposed_points=t_res.score or 0,
                        awarded_points=(t_res.score or 0) if t_res.qualifies_for_points else 0,
                        max_score=8,
                        qualifies_for_points=t_res.qualifies_for_points,
                        admin_review_required=decision == "NEEDS_REVIEW",
                        review_status=t_res.review_status,
                        validator_status=t_res.validator_status or "SUCCESS",
                        validation_provider=t_res.validation_provider or "TAUFA_AI",
                        validation_mode="VISION",
                        explanation=t_res.reason or "Taufa AI validation completed.",
                        reasons=[t_res.reason] if t_res.reason else [],
                        warnings=t_res.warnings or [],
                        ocr_result=ocr_dict,
                        validation_chain=chain_log,
                        is_technical_failure=False,
                        raw_details=t_res.model_metadata,
                    )
                else:
                    taufa_failed_technically = True
                    taufa_tech_reason = t_res.reason if t_res else "Taufa AI returned technical error or unconfigured."
                    chain_log.append({
                        "tier": 1,
                        "provider": "TAUFA_AI",
                        "status": "TECHNICAL_FAILURE",
                        "reason": taufa_tech_reason,
                        "is_technical_failure": True,
                    })
            except Exception as taufa_err:
                taufa_failed_technically = True
                taufa_tech_reason = str(taufa_err)
                chain_log.append({
                    "tier": 1,
                    "provider": "TAUFA_AI",
                    "status": "TECHNICAL_FAILURE",
                    "reason": taufa_tech_reason,
                    "is_technical_failure": True,
                })
                logger.warning("Tier 1 Taufa AI encountered technical exception: %s", taufa_err)

        # ─────────────────────────────────────────────────────────────────────
        # TIER 2: OPENAI MULTI-PROFILE SEQUENTIAL FALLBACK (skipped in offline mode)
        # ─────────────────────────────────────────────────────────────────────
        openai_failed_technically = False
        openai_enabled_profiles = [] if offline_only else self.openai_manager.get_enabled_configured_profiles()

        if openai_enabled_profiles:
            logger.info("Tier 2: Taufa failed technically (%s); invoking sequential OpenAI Fallback (%d enabled profiles)", taufa_tech_reason, len(openai_enabled_profiles))
            try:
                fb_res: OpenAiValidationResult = self.openai_manager.validate_with_sequential_fallback(
                    submission_id=submission_id,
                    category=category,
                    description=description,
                    images=images,
                    image_filenames=image_filenames,
                    ocr_text=ocr_text,
                    window_start=meta.get("window_start"),
                    window_end=meta.get("window_end"),
                    submission_timestamp=meta.get("submission_timestamp"),
                    activity_id=meta.get("activity_id"),
                    session_id=meta.get("session_id"),
                    categories=meta.get("categories"),
                )

                if fb_res and not fb_res.is_technical_failure:
                    logger.info("Tier 2: OpenAI Fallback completed with final verdict %s (Approved: %s, Points: %s)", fb_res.validation_status, fb_res.approved, fb_res.awarded_points)
                    chain_log.append({
                        "tier": 2,
                        "provider": "OPENAI_FALLBACK",
                        "profile_id": fb_res.profile_id,
                        "status": "COMPLETED",
                        "validation_status": fb_res.validation_status,
                        "points": fb_res.awarded_points,
                        "is_technical_failure": False,
                    })

                    decision = "PROVISIONAL_APPROVE" if fb_res.approved else (
                        "REJECTED" if fb_res.validation_status == "REJECTED" else "NEEDS_REVIEW"
                    )
                    return MasterValidationOutcome(
                        submission_id=submission_id,
                        decision=decision,
                        approved=fb_res.approved,
                        proposed_points=fb_res.awarded_points,
                        awarded_points=fb_res.awarded_points,
                        max_score=8,
                        qualifies_for_points=fb_res.approved and fb_res.awarded_points > 0,
                        admin_review_required=decision == "NEEDS_REVIEW",
                        review_status="APPROVED" if fb_res.approved else ("REJECTED" if decision == "REJECTED" else "NEEDS_REVIEW"),
                        validator_status=fb_res.validation_status,
                        validation_provider="OPENAI_FALLBACK",
                        validation_mode="VISION",
                        explanation=fb_res.explanation or "OpenAI fallback validation completed.",
                        reasons=[fb_res.explanation] if fb_res.explanation else [],
                        warnings=fb_res.warnings or [],
                        ocr_result=ocr_dict,
                        validation_chain=chain_log,
                        is_technical_failure=False,
                        raw_details={"profile_id": fb_res.profile_id, "model": fb_res.validator_id},
                    )
                else:
                    openai_failed_technically = True
                    reason = fb_res.explanation if fb_res else "All OpenAI profiles experienced technical failure."
                    chain_log.append({
                        "tier": 2,
                        "provider": "OPENAI_FALLBACK",
                        "status": "TECHNICAL_FAILURE",
                        "reason": reason,
                        "is_technical_failure": True,
                    })
            except Exception as oai_err:
                openai_failed_technically = True
                chain_log.append({
                    "tier": 2,
                    "provider": "OPENAI_FALLBACK",
                    "status": "TECHNICAL_FAILURE",
                    "reason": str(oai_err),
                    "is_technical_failure": True,
                })
                logger.warning("Tier 2 OpenAI Fallback exception: %s", oai_err)
        else:
            logger.info("Tier 2: No enabled configured OpenAI profiles; proceeding immediately to Tier 3 Ollama Fallback.")
            openai_failed_technically = True
            chain_log.append({
                "tier": 2,
                "provider": "OPENAI_FALLBACK",
                "status": "SKIPPED_UNCONFIGURED",
                "reason": "No OpenAI profiles enabled or configured.",
                "is_technical_failure": True,
            })

        # ─────────────────────────────────────────────────────────────────────
        # TIER 3: OLLAMA AI FALLBACK (VISION OR OCR TEXT)
        # ─────────────────────────────────────────────────────────────────────
        ollama_cfg = self.ollama_manager.get_config()
        if ollama_cfg.enabled and ollama_cfg.is_configured():
            logger.info("Tier 3: Invoking Ollama Fallback (Model: %s, Mode: %s)", ollama_cfg.model_name, ollama_cfg.vision_support)
            try:
                ollama_val = OllamaValidator(config=ollama_cfg)
                ol_res: OllamaValidationResult = ollama_val.validate_evidence(
                    submission_id=submission_id,
                    category=category,
                    description=description,
                    images=images,
                    image_filenames=image_filenames,
                    ocr_text=ocr_text,
                    window_start=meta.get("window_start"),
                    window_end=meta.get("window_end"),
                    submission_timestamp=meta.get("submission_timestamp"),
                    activity_id=meta.get("activity_id"),
                    session_id=meta.get("session_id"),
                    categories=meta.get("categories"),
                    timeout=timeout,
                )

                if ol_res and not ol_res.is_technical_failure:
                    logger.info("Tier 3: Ollama Fallback completed with final verdict %s (Approved: %s, Points: %s)", ol_res.verdict, ol_res.approved, ol_res.awarded_points)
                    chain_log.append({
                        "tier": 3,
                        "provider": "OLLAMA_FALLBACK",
                        "status": "COMPLETED",
                        "verdict": ol_res.verdict,
                        "mode": ol_res.validation_mode,
                        "points": ol_res.awarded_points,
                        "is_technical_failure": False,
                    })

                    decision = "PROVISIONAL_APPROVE" if ol_res.approved else (
                        "REJECTED" if ol_res.verdict == "REJECTED" else "NEEDS_REVIEW"
                    )
                    return MasterValidationOutcome(
                        submission_id=submission_id,
                        decision=decision,
                        approved=ol_res.approved,
                        proposed_points=ol_res.awarded_points,
                        awarded_points=ol_res.awarded_points,
                        max_score=8,
                        qualifies_for_points=ol_res.approved and ol_res.awarded_points > 0,
                        admin_review_required=decision == "NEEDS_REVIEW",
                        review_status="APPROVED" if ol_res.approved else ("REJECTED" if decision == "REJECTED" else "NEEDS_REVIEW"),
                        validator_status="SUCCESS" if ol_res.approved else ("REVIEW_REQUIRED" if decision == "NEEDS_REVIEW" else "REJECTED"),
                        validation_provider="OLLAMA_FALLBACK",
                        validation_mode=ol_res.validation_mode,
                        explanation=ol_res.reasoning_summary or "Ollama validation completed.",
                        reasons=[ol_res.reasoning_summary] if ol_res.reasoning_summary else [],
                        warnings=[f"UNCERTAIN_OCR: {u}" for u in ol_res.uncertain_regions] + ol_res.inconsistencies,
                        ocr_result=ocr_dict,
                        validation_chain=chain_log,
                        is_technical_failure=False,
                        raw_details={"model_name": ol_res.model_name, "validation_mode": ol_res.validation_mode},
                    )
                else:
                    reason = ol_res.reasoning_summary if ol_res else "Ollama returned technical error."
                    chain_log.append({
                        "tier": 3,
                        "provider": "OLLAMA_FALLBACK",
                        "status": "TECHNICAL_FAILURE",
                        "reason": reason,
                        "is_technical_failure": True,
                    })
            except Exception as ol_err:
                chain_log.append({
                    "tier": 3,
                    "provider": "OLLAMA_FALLBACK",
                    "status": "TECHNICAL_FAILURE",
                    "reason": str(ol_err),
                    "is_technical_failure": True,
                })
                logger.warning("Tier 3 Ollama Fallback exception: %s", ol_err)
        else:
            chain_log.append({
                "tier": 3,
                "provider": "OLLAMA_FALLBACK",
                "status": "SKIPPED_UNCONFIGURED",
                "reason": "Ollama provider disabled or unconfigured.",
                "is_technical_failure": True,
            })

        # ─────────────────────────────────────────────────────────────────────
        # TIER 4: ALL PROVIDERS EXPERIENCED TECHNICAL FAILURE -> PENDING_VALIDATION
        # ─────────────────────────────────────────────────────────────────────
        logger.warning("All AI validation providers experienced technical failure for submission %s. Retaining as PENDING_VALIDATION.", submission_id)
        chain_log.append({
            "tier": 4,
            "provider": "PENDING_VALIDATION",
            "status": "RETAINED_PENDING",
            "reason": "All validation tiers unavailable due to technical failures.",
            "is_technical_failure": True,
        })

        return MasterValidationOutcome(
            submission_id=submission_id,
            decision="NEEDS_REVIEW",
            approved=False,
            proposed_points=0,
            awarded_points=0,
            max_score=8,
            qualifies_for_points=False,
            admin_review_required=True,
            review_status="NEEDS_REVIEW",
            validator_status="FAILED_RETRYABLE",
            validation_provider="PENDING_VALIDATION",
            validation_mode="OCR_TEXT" if ocr_dict else "HEURISTIC",
            explanation="All AI validation providers (Taufa AI, OpenAI, Ollama) experienced technical failures. Submission retained as PENDING_VALIDATION for administrative review.",
            reasons=["All AI validation tiers experienced technical failures."],
            warnings=["ALL_AI_PROVIDERS_UNAVAILABLE", "VALIDATION_PENDING"],
            ocr_result=ocr_dict,
            validation_chain=chain_log,
            is_technical_failure=True,
            raw_details={},
        )


def get_ai_fallback_coordinator() -> AiFallbackCoordinator:
    return AiFallbackCoordinator()
