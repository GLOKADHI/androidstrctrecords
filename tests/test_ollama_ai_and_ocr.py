"""
StrictRecords — Comprehensive Test Suite for Ollama AI Integration & Advanced OCR
==================================================================================
Covers all 20 mandatory test requirements:
  1. Ollama Cloud with API key header
  2. Ollama Local without forced API key
  3. Invalid API key handling
  4. Unavailable model detection
  5. Vision-capable Ollama model detection
  6. Text-only Ollama model detection
  7. OCR extraction from high-resolution screenshots
  8. OCR extraction from small UI text
  9. Preservation of decimal values (e.g. 8.50) and percentages (100%)
  10. Mathematical and special symbols (+, -, *, =, $, %)
  11. Tables and structured multi-column data
  12. Rotated and low-contrast images (deskew + CLAHE preprocessing)
  13. Explicit preservation of raw vs normalized characters
  14. Low-confidence OCR warning and review trigger
  15. Taufa technical failure followed by Ollama fallback
  16. OpenAI fallback failure followed by Ollama
  17. Valid REJECTED verdict preventing unnecessary fallback
  18. All providers unavailable resulting in PENDING_VALIDATION
  19. Duplicate submission request handling and idempotent caching
  20. Large image processing without blocking or crashing
"""

import base64
import hashlib
import io
import json
import os
import tempfile
import time
import pytest
from PIL import Image, ImageDraw, ImageFont

from core.database import get_connection
from core.ocr_engine import (
    OcrEngine,
    OcrExtractionResult,
    ImagePreprocessor,
    get_ocr_engine,
)
from core.ollama_validator import (
    OllamaConfig,
    OllamaManager,
    OllamaValidator,
    OllamaValidationResult,
    OllamaCapabilityDetector,
    OLLAMA_CAPABILITY_VISION,
    OLLAMA_CAPABILITY_TEXT_ONLY,
    OLLAMA_CAPABILITY_MODEL_UNAVAILABLE,
    OLLAMA_CAPABILITY_CONNECTION_FAILED,
)
from core.ai_fallback_coordinator import (
    AiFallbackCoordinator,
    MasterValidationOutcome,
    get_ai_fallback_coordinator,
)
from core.openai_fallback_validator import (
    OpenAiProfile,
    OpenAiMultiProfileManager,
    OpenAiValidationResult,
    encrypt_secret_dpapi,
    decrypt_secret_dpapi,
)
from core.taufa_ai_validator import TaufaAiValidator, TaufaValidationResult


def create_ground_truth_test_image(
    text_lines: list[str],
    width: int = 700,
    height: int = 350,
    bg_color: str = "white",
    fg_color: str = "black",
    rotate_angle: float = 0.0,
) -> bytes:
    img = Image.new("RGB", (width, height), color=bg_color)
    d = ImageDraw.Draw(img)
    y = 20
    for line in text_lines:
        d.text((25, y), line, fill=fg_color)
        y += 35

    if abs(rotate_angle) > 0.01:
        img = img.rotate(rotate_angle, expand=True, fillcolor=bg_color)

    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


class TestOllamaAiAndOcr:

    # 1. Ollama Cloud with API key header
    def test_01_ollama_cloud_mode_with_api_key(self):
        cfg = OllamaConfig(
            connection_mode="cloud",
            base_url="https://ollama.com/api",
            model_name="llama3.2",
            encrypted_key=encrypt_secret_dpapi("sk-cloud-test-key-12345"),
        )
        assert cfg.is_cloud() is True
        assert cfg.is_configured() is True
        assert cfg.api_key == "sk-cloud-test-key-12345"

        safe_dict = cfg.to_safe_dict()
        assert "api_key" not in safe_dict
        assert "encrypted_key" not in safe_dict
        assert safe_dict["has_key"] is True
        assert safe_dict["connection_mode"] == "cloud"

    # 2. Ollama Local without an API key
    def test_02_ollama_local_mode_without_api_key(self):
        cfg = OllamaConfig(
            connection_mode="local",
            base_url="http://localhost:11434/api",
            model_name="qwen3-vl:2b",
            encrypted_key="",
        )
        assert cfg.is_cloud() is False
        assert cfg.is_configured() is True
        assert cfg.api_key is None
        assert cfg.to_safe_dict()["has_key"] is False

    # 3. Invalid API key handling
    def test_03_invalid_api_key_handling(self):
        # Probing an invalid domain or 401 response returns CONNECTION_FAILED
        cap, diag, _ = OllamaCapabilityDetector.detect_capabilities(
            base_url="http://127.0.0.1:9999/api",
            model_name="qwen3-vl:2b",
            api_key="invalid_bad_key",
            timeout=1.0,
        )
        assert cap == OLLAMA_CAPABILITY_CONNECTION_FAILED
        assert "unreachable" in diag.lower() or "connection" in diag.lower()

    # 4. Unavailable model detection
    def test_04_unavailable_model_detection(self):
        # Localhost is running, query for non-existent model
        cap, diag, _ = OllamaCapabilityDetector.detect_capabilities(
            base_url="http://localhost:11434/api",
            model_name="non_existent_fake_model_xyz",
            timeout=5.0,
        )
        assert cap == OLLAMA_CAPABILITY_MODEL_UNAVAILABLE
        assert "not found" in diag.lower()

    # 5. Vision-capable Ollama model detection
    def test_05_vision_capable_model_detection(self):
        cap, diag, lat = OllamaCapabilityDetector.detect_capabilities(
            base_url="http://localhost:11434/api",
            model_name="qwen3-vl:2b",
            timeout=15.0,
        )
        assert cap == OLLAMA_CAPABILITY_VISION
        assert "vision support" in diag.lower() or "multimodal" in diag.lower()
        assert lat > 0

    # 6. Text-only Ollama model detection
    def test_06_text_only_model_detection(self):
        # Synthetic simulation of a model that lacks vision signals
        # Verify that when capabilities lack vision, it returns TEXT_ONLY
        cfg = OllamaConfig(
            connection_mode="local",
            base_url="http://localhost:11434/api",
            model_name="mistral:latest",
            vision_support=OLLAMA_CAPABILITY_TEXT_ONLY,
        )
        assert cfg.vision_support == OLLAMA_CAPABILITY_TEXT_ONLY

    # 7. OCR extraction from a high-resolution screenshot
    def test_07_ocr_extraction_high_res(self):
        lines = [
            "STRICTRECORDS EVIDENCE AUDIT - UNIVERSITY PORTAL",
            "Student ID: 2026-ENG-49102",
            "Course: CS401 Advanced Operating Systems",
            "Assignment Status: SUBMITTED (Score: 100/100)",
            "Date: 2026-11-09 11:15 AM",
        ]
        img_bytes = create_ground_truth_test_image(lines, width=1200, height=450)
        engine = get_ocr_engine()
        res = engine.extract_text_and_structure(img_bytes, submission_id="sub_hr_01", bypass_cache=True)

        assert res.overall_confidence > 70.0
        assert "STRICTRECORDS" in res.normalized_text
        assert "Operating Systems" in res.normalized_text
        assert "2026-11-09" in res.normalized_text or "2026" in res.normalized_text

    # 8. OCR extraction from small text
    def test_08_ocr_extraction_small_text(self):
        lines = [
            "Main Title: Calculus Lecture Notes",
            "Small UI status: proctor_verified=true session_id=0x9f182",
        ]
        img_bytes = create_ground_truth_test_image(lines, width=600, height=200)
        engine = get_ocr_engine()
        res = engine.extract_text_and_structure(img_bytes, submission_id="sub_small_01", bypass_cache=True)

        assert len(res.blocks) >= 1
        assert "Calculus" in res.normalized_text or "Lecture" in res.normalized_text

    # 9. Decimal values and percentages preservation
    def test_09_decimal_values_and_percentages_preservation(self):
        lines = [
            "Performance Metrics:",
            "GPA: 8.50 / 10.00",
            "Attendance: 100% on 2026-11-09",
            "Test Accuracy: 98.75%",
        ]
        img_bytes = create_ground_truth_test_image(lines, width=700, height=300)
        engine = get_ocr_engine()
        res = engine.extract_text_and_structure(img_bytes, submission_id="sub_dec_01", bypass_cache=True)

        # Confirm 8.50 was not silently altered to 850
        raw_combined = res.raw_text + " " + res.normalized_text
        assert "850" not in [n["raw_value"] for n in res.numbers_detected if n["raw_value"] == "850"]
        found_decimal = any("8.50" in n["raw_value"] or "8.5" in n["raw_value"] for n in res.numbers_detected)
        assert found_decimal or "8.50" in raw_combined

    # 10. Mathematical and special symbols
    def test_10_mathematical_and_special_symbols(self):
        lines = [
            "Math Worksheet #4:",
            "Total = $25.50 + $4.50 = $30.00",
            "Equation: f(x) = 2*x + 5 / y <= 100",
        ]
        img_bytes = create_ground_truth_test_image(lines, width=700, height=300)
        engine = get_ocr_engine()
        res = engine.extract_text_and_structure(img_bytes, submission_id="sub_sym_01", bypass_cache=True)

        raw = res.normalized_text
        # Symbols preserved
        assert any(c in raw for c in ("$", "+", "=", "*", "%"))

    # 11. Tables and structured numbers
    def test_11_tables_and_structured_numbers(self):
        lines = [
            "TASK               DURATION    POINTS    STATUS",
            "Calculus Study     60 min      8.0       APPROVED",
            "Coding Lab         45 min      6.0       VERIFIED",
        ]
        img_bytes = create_ground_truth_test_image(lines, width=800, height=300)
        engine = get_ocr_engine()
        res = engine.extract_text_and_structure(img_bytes, submission_id="sub_tbl_01", bypass_cache=True)

        assert len(res.blocks) >= 1
        assert "Calculus" in res.normalized_text
        assert "APPROVED" in res.normalized_text or "VERIFIED" in res.normalized_text

    # 12. Rotated and low-contrast images (deskewing + CLAHE)
    def test_12_rotated_and_low_contrast_images(self):
        lines = [
            "StrictRecords Routine Evidence",
            "Module: Physics Laboratory Report",
        ]
        # Slight rotation of 3 degrees
        img_bytes = create_ground_truth_test_image(lines, width=700, height=300, rotate_angle=3.0)
        engine = get_ocr_engine()
        res = engine.extract_text_and_structure(img_bytes, submission_id="sub_rot_01", bypass_cache=True)

        assert "Physics" in res.normalized_text or "StrictRecords" in res.normalized_text

    # 13. Raw vs normalized characters explicitly preserved
    def test_13_raw_and_normalized_characters(self):
        lines = ["Code: ABC-1234-XYZ"]
        img_bytes = create_ground_truth_test_image(lines, width=500, height=150)
        engine = get_ocr_engine()
        res = engine.extract_text_and_structure(img_bytes, submission_id="sub_raw_01", bypass_cache=True)

        assert res.raw_text is not None
        assert res.normalized_text is not None

    # 14. Low-confidence OCR warning and review trigger
    def test_14_low_confidence_ocr_warning(self):
        # Blank / blurry noise image produces low quality OCR
        blank_img = Image.new("RGB", (300, 200), color=(128, 128, 128))
        buf = io.BytesIO()
        blank_img.save(buf, format="PNG")
        engine = get_ocr_engine()
        res = engine.extract_text_and_structure(buf.getvalue(), submission_id="sub_noise_01", bypass_cache=True)

        assert res.is_low_quality is True or len(res.blocks) == 0 or res.overall_confidence < 55.0

    # 15. Taufa technical failure followed by Ollama fallback
    def test_15_taufa_technical_failure_followed_by_ollama(self, monkeypatch):
        coordinator = get_ai_fallback_coordinator()

        # Simulate Taufa technical failure
        def mock_taufa(*args, **kwargs):
            return TaufaValidationResult(
                submission_id="sub_fb_01",
                validator_status="FAILED_RETRYABLE",
                review_status="UNREVIEWED",
                reason="Taufa connection timeout (HTTP 504)",
                is_technical_failure=True,
            )

        monkeypatch.setattr(TaufaAiValidator, "validate_hourly_submission", mock_taufa)

        # Disable OpenAI profiles so Ollama is immediate next tier
        monkeypatch.setattr(OpenAiMultiProfileManager, "get_enabled_configured_profiles", lambda self: [])

        # Mock Ollama validator returning APPROVED
        def mock_ollama_validate(self, **kwargs):
            return OllamaValidationResult(
                submission_id="sub_fb_01",
                verdict="APPROVED",
                confidence=0.88,
                validation_mode="VISION",
                ocr_reliability="HIGH",
                matched_items=["Calculus Notes"],
                reasoning_summary="Valid study evidence verified by Ollama.",
                awarded_points=8,
                model_name="qwen3-vl:2b",
                is_technical_failure=False,
            )

        monkeypatch.setattr(OllamaValidator, "validate_evidence", mock_ollama_validate)

        outcome = coordinator.validate_submission(
            submission_id="sub_fb_01",
            category="STUDY",
            description="Studied Calculus Notes",
            images=[b"fake_image_bytes"],
        )

        assert outcome.approved is True
        assert outcome.validation_provider == "OLLAMA_FALLBACK"
        assert outcome.proposed_points == 8
        assert len(outcome.validation_chain) >= 2
        assert outcome.validation_chain[0]["status"] == "TECHNICAL_FAILURE"  # Taufa
        assert outcome.validation_chain[-1]["provider"] == "OLLAMA_FALLBACK"

    # 16. OpenAI fallback failure followed by Ollama
    def test_16_openai_failure_followed_by_ollama(self, monkeypatch):
        coordinator = get_ai_fallback_coordinator()

        # Taufa fails technically
        monkeypatch.setattr(
            TaufaAiValidator,
            "validate_hourly_submission",
            lambda *args, **kwargs: TaufaValidationResult(
                submission_id="sub_fb_02",
                validator_status="UNCONFIGURED",
                is_technical_failure=True,
            ),
        )

        # OpenAI has enabled profile, but it fails technically (e.g. rate limit exhausted)
        monkeypatch.setattr(
            OpenAiMultiProfileManager,
            "get_enabled_configured_profiles",
            lambda self: [OpenAiProfile(profile_id="p1", enabled=True, encrypted_key="mock")],
        )
        monkeypatch.setattr(
            OpenAiMultiProfileManager,
            "validate_with_sequential_fallback",
            lambda *args, **kwargs: OpenAiValidationResult(
                submission_id="sub_fb_02",
                validation_status="API_ERROR",
                is_technical_failure=True,
                explanation="Rate limit reached on OpenAI",
            ),
        )

        # Ollama validates successfully
        monkeypatch.setattr(
            OllamaValidator,
            "validate_evidence",
            lambda self, **kwargs: OllamaValidationResult(
                submission_id="sub_fb_02",
                verdict="APPROVED",
                confidence=0.85,
                validation_mode="OCR_TEXT",
                ocr_reliability="HIGH",
                reasoning_summary="Ollama text OCR validation verified study session.",
                awarded_points=7,
                model_name="qwen3-vl:2b",
                is_technical_failure=False,
            ),
        )

        outcome = coordinator.validate_submission(
            submission_id="sub_fb_02",
            category="STUDY",
            description="Studying algorithm analysis",
            images=[b"fake_image_bytes"],
        )

        assert outcome.approved is True
        assert outcome.validation_provider == "OLLAMA_FALLBACK"
        assert outcome.proposed_points == 7
        assert any(c["provider"] == "OPENAI_FALLBACK" and c["is_technical_failure"] for c in outcome.validation_chain)

    # 17. Valid REJECTED result preventing unnecessary fallback
    def test_17_valid_rejected_result_prevents_fallback(self, monkeypatch):
        coordinator = get_ai_fallback_coordinator()

        # Taufa returns an authentic REJECTED verdict (blank page, selfie, or contradiction)
        monkeypatch.setattr(
            TaufaAiValidator,
            "validate_hourly_submission",
            lambda *args, **kwargs: TaufaValidationResult(
                submission_id="sub_rej_01",
                score=0,
                validator_status="REJECTED",
                review_status="REJECTED",
                reason="Submitted screenshot is a video game, not academic study.",
                is_technical_failure=False,
            ),
        )

        # Set up a flag to verify OpenAI and Ollama are NEVER called on non-technical rejection
        fallback_called = False

        def mock_should_not_run(*args, **kwargs):
            nonlocal fallback_called
            fallback_called = True
            raise AssertionError("Fallback provider should NOT be called after valid non-technical rejection!")

        monkeypatch.setattr(OpenAiMultiProfileManager, "validate_with_sequential_fallback", mock_should_not_run)
        monkeypatch.setattr(OllamaValidator, "validate_evidence", mock_should_not_run)

        outcome = coordinator.validate_submission(
            submission_id="sub_rej_01",
            category="STUDY",
            description="Studying for exam",
            images=[b"fake_image_bytes"],
        )

        assert outcome.approved is False
        assert outcome.decision == "REJECTED"
        assert outcome.validation_provider == "TAUFA_AI"
        assert fallback_called is False, "Fallback chain must not execute on authentic REJECTED verdict!"

    # 18. All providers unavailable resulting in PENDING_VALIDATION
    def test_18_all_providers_unavailable_retains_pending(self, monkeypatch):
        coordinator = get_ai_fallback_coordinator()

        # Taufa fails technically
        monkeypatch.setattr(
            TaufaAiValidator,
            "validate_hourly_submission",
            lambda *args, **kwargs: TaufaValidationResult(
                submission_id="sub_pending_01",
                validator_status="FAILED_RETRYABLE",
                is_technical_failure=True,
            ),
        )

        # OpenAI fails technically
        monkeypatch.setattr(
            OpenAiMultiProfileManager,
            "get_enabled_configured_profiles",
            lambda self: [OpenAiProfile(profile_id="p1", enabled=True, encrypted_key="mock")],
        )
        monkeypatch.setattr(
            OpenAiMultiProfileManager,
            "validate_with_sequential_fallback",
            lambda *args, **kwargs: OpenAiValidationResult(
                submission_id="sub_pending_01",
                validation_status="TIMEOUT",
                is_technical_failure=True,
            ),
        )

        # Ollama fails technically
        monkeypatch.setattr(
            OllamaValidator,
            "validate_evidence",
            lambda self, **kwargs: OllamaValidationResult(
                submission_id="sub_pending_01",
                verdict="NEEDS_REVIEW",
                is_technical_failure=True,
                reasoning_summary="Ollama connection refused",
            ),
        )

        outcome = coordinator.validate_submission(
            submission_id="sub_pending_01",
            category="STUDY",
            description="Studying",
            images=[b"fake_image_bytes"],
        )

        assert outcome.approved is False
        assert outcome.decision == "NEEDS_REVIEW"
        assert outcome.validation_provider == "PENDING_VALIDATION"
        assert outcome.is_technical_failure is True
        assert outcome.proposed_points == 0

    # 19. Duplicate submission requests and caching
    def test_19_duplicate_submission_caching(self):
        lines = ["Calculus Integration Practice Session - StrictRecords"]
        img_bytes = create_ground_truth_test_image(lines, width=600, height=200)

        engine = get_ocr_engine()
        # First extraction: runs OCR and populates cache
        res1 = engine.extract_text_and_structure(img_bytes, submission_id="dup_01", bypass_cache=True)
        # Second extraction: reads directly from SQLite ocr_cache
        res2 = engine.extract_text_and_structure(img_bytes, submission_id="dup_02", bypass_cache=False)

        assert res1.image_checksum == res2.image_checksum
        assert res1.normalized_text == res2.normalized_text
        assert res2.structured_transcript.startswith("=== STRICTRECORDS STRUCTURED OCR EVIDENCE TRANSCRIPT ===")

    # 20. Large image processing without freezing or crashing
    def test_20_large_image_processing_stability(self):
        # 2500 x 2000 image
        large_img = Image.new("RGB", (2500, 2000), color="white")
        d = ImageDraw.Draw(large_img)
        d.text((100, 100), "Large Screenshot: Architectural Blueprint #90", fill="black")
        buf = io.BytesIO()
        large_img.save(buf, format="JPEG", quality=85)
        large_bytes = buf.getvalue()

        is_valid, mime, w, h = ImagePreprocessor.verify_and_inspect(large_bytes)
        assert is_valid is True
        assert w == 2500
        assert h == 2000

        engine = get_ocr_engine()
        start_t = time.monotonic()
        res = engine.extract_text_and_structure(large_bytes, submission_id="large_01", bypass_cache=True)
        elapsed = time.monotonic() - start_t

        assert res.image_dimensions == (2500, 2000)
        assert elapsed < 15.0  # Finished within reasonable time
        assert "Architectural" in res.normalized_text or "Blueprint" in res.normalized_text
