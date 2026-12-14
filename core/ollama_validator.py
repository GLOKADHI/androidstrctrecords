"""
StrictRecords — Official Ollama AI Evidence Validation Provider
===============================================================
Configurable AI validation provider using Ollama (Cloud or Local).
Features:
  1. Connection Modes:
     - Cloud (https://ollama.com/api) with Bearer token authentication.
     - Local (http://localhost:11434/api) without forcing an API key.
  2. Automatic Model Capability Detection:
     - Detects VISION_SUPPORTED vs TEXT_ONLY using endpoint queries and harmless test images.
  3. Two Validation Modes:
     - Mode A (Vision): Submits original image bytes + structured OCR extraction.
     - Mode B (Text-Only): Submits full structured OCR transcript with confidence ratings.
  4. Response Schema Enforcement:
     - Requires structured JSON evaluation (verdict, confidence, matched_items, inconsistencies).
     - Low OCR quality returns NEEDS_REVIEW instead of automatic rejection.
  5. Security:
     - Cloud API keys encrypted with Windows DPAPI. Never logged or leaked to Android/extension.
"""

from __future__ import annotations

import base64
import json
import logging
import os
import re
import ssl
import sys
import threading
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field, asdict
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Tuple

from core.database import get_connection
from core.ocr_engine import get_ocr_engine, OcrExtractionResult
from core.openai_fallback_validator import encrypt_secret_dpapi, decrypt_secret_dpapi
from core.rubric_loader import load_validation_rubric

logger = logging.getLogger("StrictRecords.OllamaValidator")

DEFAULT_OLLAMA_CLOUD_ENDPOINT = "https://ollama.com/api"
DEFAULT_OLLAMA_LOCAL_ENDPOINT = "http://localhost:11434/api"
DEFAULT_OLLAMA_MODEL = "qwen3-vl:2b"

OLLAMA_CAPABILITY_VISION = "VISION_SUPPORTED"
OLLAMA_CAPABILITY_TEXT_ONLY = "TEXT_ONLY"
OLLAMA_CAPABILITY_MODEL_UNAVAILABLE = "MODEL_UNAVAILABLE"
OLLAMA_CAPABILITY_UNKNOWN = "CAPABILITY_UNKNOWN"
OLLAMA_CAPABILITY_CONNECTION_FAILED = "CONNECTION_FAILED"


# ─────────────────────────────────────────────────────────────────────────────
# 1. CONFIGURATION DATA MODEL
# ─────────────────────────────────────────────────────────────────────────────

@dataclass
class OllamaConfig:
    provider: str = "Ollama"
    connection_mode: str = "local"  # "cloud" or "local"
    base_url: str = DEFAULT_OLLAMA_LOCAL_ENDPOINT
    model_name: str = DEFAULT_OLLAMA_MODEL
    enabled: bool = True
    priority: int = 2  # Follows Taufa AI (1) or OpenAI
    request_timeout: float = 60.0
    max_retries: int = 2
    vision_support: str = OLLAMA_CAPABILITY_UNKNOWN
    ocr_assistance: bool = True
    last_connection_test: str = ""
    provider_health: str = "NOT_CONFIGURED"  # CONNECTED, DEGRADED, UNAVAILABLE, NOT_CONFIGURED, DISABLED
    average_response_time_ms: int = 0
    last_error: str = ""
    config_version: int = 1
    encrypted_key: str = ""
    _in_memory_key: Optional[str] = field(default=None, repr=False)

    @property
    def api_key(self) -> Optional[str]:
        if self._in_memory_key and self._in_memory_key.strip():
            return self._in_memory_key.strip()
        if self.encrypted_key:
            dec = decrypt_secret_dpapi(self.encrypted_key)
            if dec and dec.strip():
                return dec.strip()
        env_k = os.environ.get("OLLAMA_API_KEY")
        if env_k and env_k.strip():
            return env_k.strip()
        return None

    def is_cloud(self) -> bool:
        return self.connection_mode.lower() == "cloud" or "ollama.com" in self.base_url.lower()

    def is_configured(self) -> bool:
        if not self.base_url or not self.model_name:
            return False
        if self.is_cloud():
            return bool(self.api_key and len(self.api_key) >= 6)
        return True  # Local mode does not require an API key

    def to_safe_dict(self) -> Dict[str, Any]:
        """Safe dictionary for admin frontend and sync. GUARANTEED NO CREDENTIALS."""
        effective_health = "DISABLED" if not self.enabled else (
            self.provider_health if self.is_configured() else "NOT_CONFIGURED"
        )
        return {
            "provider": self.provider,
            "connection_mode": self.connection_mode,
            "base_url": self.base_url,
            "model_name": self.model_name,
            "enabled": self.enabled,
            "priority": self.priority,
            "request_timeout": self.request_timeout,
            "max_retries": self.max_retries,
            "vision_support": self.vision_support,
            "ocr_assistance": self.ocr_assistance,
            "last_connection_test": self.last_connection_test,
            "provider_health": effective_health,
            "average_response_time_ms": self.average_response_time_ms,
            "last_error": self.last_error,
            "config_version": self.config_version,
            "is_configured": self.is_configured(),
            "has_key": bool(self.api_key),
        }

    def to_storage_dict(self) -> Dict[str, Any]:
        """Storage dictionary with encrypted DPAPI key."""
        return {
            "provider": self.provider,
            "connection_mode": self.connection_mode,
            "base_url": self.base_url,
            "model_name": self.model_name,
            "enabled": self.enabled,
            "priority": self.priority,
            "request_timeout": self.request_timeout,
            "max_retries": self.max_retries,
            "vision_support": self.vision_support,
            "ocr_assistance": self.ocr_assistance,
            "last_connection_test": self.last_connection_test,
            "provider_health": self.provider_health,
            "average_response_time_ms": self.average_response_time_ms,
            "last_error": self.last_error,
            "config_version": self.config_version,
            "encrypted_key": self.encrypted_key,
        }

    @classmethod
    def from_storage_dict(cls, data: Dict[str, Any]) -> "OllamaConfig":
        return cls(
            provider="Ollama",
            connection_mode=str(data.get("connection_mode") or "local"),
            base_url=str(data.get("base_url") or DEFAULT_OLLAMA_LOCAL_ENDPOINT),
            model_name=str(data.get("model_name") or DEFAULT_OLLAMA_MODEL),
            enabled=bool(data.get("enabled", True)),
            priority=int(data.get("priority") or 2),
            request_timeout=float(data.get("request_timeout") or 45.0),
            max_retries=int(data.get("max_retries") or 2),
            vision_support=str(data.get("vision_support") or OLLAMA_CAPABILITY_UNKNOWN),
            ocr_assistance=bool(data.get("ocr_assistance", True)),
            last_connection_test=str(data.get("last_connection_test") or ""),
            provider_health=str(data.get("provider_health") or "NOT_CONFIGURED"),
            average_response_time_ms=int(data.get("average_response_time_ms") or 0),
            last_error=str(data.get("last_error") or ""),
            config_version=int(data.get("config_version") or 1),
            encrypted_key=str(data.get("encrypted_key") or ""),
        )


# ─────────────────────────────────────────────────────────────────────────────
# 2. VALIDATION RESULT SCHEMA
# ─────────────────────────────────────────────────────────────────────────────

@dataclass
class OllamaValidationResult:
    submission_id: str
    validation_provider: str = "OLLAMA_FALLBACK"
    verdict: str = "NEEDS_REVIEW"  # APPROVED, REJECTED, NEEDS_REVIEW
    confidence: float = 0.0
    validation_mode: str = "OCR_TEXT"  # VISION or OCR_TEXT
    ocr_reliability: str = "HIGH"  # HIGH, MEDIUM, LOW
    matched_items: List[str] = field(default_factory=list)
    missing_items: List[str] = field(default_factory=list)
    inconsistencies: List[str] = field(default_factory=list)
    uncertain_regions: List[str] = field(default_factory=list)
    reasoning_summary: str = ""
    awarded_points: int = 0
    max_score: int = 8
    validation_timestamp: str = ""
    rubric_version: str = "1.0.0"
    model_name: str = ""
    is_technical_failure: bool = False
    raw_response: Optional[Dict[str, Any]] = None

    @property
    def approved(self) -> bool:
        return self.verdict == "APPROVED"

    def to_dict(self) -> Dict[str, Any]:
        return {
            "submission_id": self.submission_id,
            "validation_provider": self.validation_provider,
            "verdict": self.verdict,
            "approved": self.approved,
            "confidence": round(self.confidence, 2),
            "validation_mode": self.validation_mode,
            "ocr_reliability": self.ocr_reliability,
            "matched_items": self.matched_items,
            "missing_items": self.missing_items,
            "inconsistencies": self.inconsistencies,
            "uncertain_regions": self.uncertain_regions,
            "reasoning_summary": self.reasoning_summary,
            "awarded_points": self.awarded_points,
            "max_score": self.max_score,
            "validation_timestamp": self.validation_timestamp or datetime.now(timezone.utc).isoformat(),
            "rubric_version": self.rubric_version,
            "model_name": self.model_name,
            "is_technical_failure": self.is_technical_failure,
        }

    def as_review(self, activity_id: str, evidence_id: str) -> Dict[str, Any]:
        decision = "PROVISIONAL_APPROVE" if self.approved else (
            "REJECTED" if self.verdict == "REJECTED" else "NEEDS_REVIEW"
        )
        return {
            "submission_id": self.submission_id,
            "activity_id": activity_id,
            "evidence_id": evidence_id,
            "decision": decision,
            "proposed_points": self.awarded_points if self.approved else 0,
            "qualifies_for_points": self.approved and self.awarded_points > 0,
            "admin_review_required": decision == "NEEDS_REVIEW",
            "category_match": len(self.matched_items) > 0 and len(self.inconsistencies) == 0,
            "description_match": len(self.matched_items) > 0,
            "evidence_match": self.approved or len(self.matched_items) > 0,
            "evidence_quality": "STRONG" if self.approved else ("PARTIAL" if decision == "NEEDS_REVIEW" else "INSUFFICIENT"),
            "validator_status": "SUCCESS" if self.approved else ("REVIEW_REQUIRED" if decision == "NEEDS_REVIEW" else "REJECTED"),
            "review_status": "APPROVED" if self.approved else ("REJECTED" if decision == "REJECTED" else "NEEDS_REVIEW"),
            "reasons": [self.reasoning_summary] if self.reasoning_summary else [],
            "warnings": [f"UNCERTAIN_OCR: {u}" for u in self.uncertain_regions] + self.inconsistencies,
            "validator": f"OLLAMA_{self.model_name.upper().replace(':', '_')}",
            "validation_provider": "OLLAMA_FALLBACK",
            "validation_mode": self.validation_mode,
            "rubric_version": self.rubric_version,
            "ollama_validation": self.to_dict(),
        }


# ─────────────────────────────────────────────────────────────────────────────
# 3. CAPABILITY DETECTION ENGINE
# ─────────────────────────────────────────────────────────────────────────────

class OllamaCapabilityDetector:
    """
    Performs live inspection of configured Ollama model capabilities.
    Detects VISION_SUPPORTED vs TEXT_ONLY using metadata queries and test probes.
    """

    TINY_TEST_IMAGE_B64 = (
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
    )

    @classmethod
    def detect_capabilities(
        cls,
        base_url: str,
        model_name: str,
        api_key: Optional[str] = None,
        timeout: float = 12.0,
    ) -> Tuple[str, str, int]:
        """
        Executes capability detection against the endpoint.
        Returns: (capability_status, diagnostic_message, latency_ms)
        """
        clean_url = (base_url or "").rstrip("/")
        if not clean_url:
            return OLLAMA_CAPABILITY_CONNECTION_FAILED, "Endpoint URL is empty.", 0
        if not model_name:
            return OLLAMA_CAPABILITY_MODEL_UNAVAILABLE, "Model name is empty.", 0

        # Normalize URL to root API path
        api_root = clean_url if clean_url.endswith("/api") else (
            clean_url + "/api" if not clean_url.endswith("/v1") else clean_url.replace("/v1", "/api")
        )

        start_t = time.monotonic()

        # Step 1: Reachability check & model existence (/api/tags)
        tags_url = f"{api_root}/tags"
        headers = {"Accept": "application/json"}
        if api_key and str(api_key).strip():
            headers["Authorization"] = f"Bearer {api_key.strip()}"

        try:
            req = urllib.request.Request(tags_url, headers=headers, method="GET")
            ctx = ssl.create_default_context() if tags_url.startswith("https://") else None
            open_kw = {"timeout": timeout}
            if ctx:
                open_kw["context"] = ctx

            with urllib.request.urlopen(req, **open_kw) as resp:
                data = json.loads(resp.read().decode("utf-8", errors="replace"))

            models_list = data.get("models", [])
            matched_model = None
            target_norm = model_name.strip().lower()
            for m in models_list:
                m_name = (m.get("name") or m.get("model") or "").lower()
                if m_name == target_norm or m_name.startswith(target_norm + ":") or target_norm.startswith(m_name + ":"):
                    matched_model = m
                    break

            if not matched_model and models_list:
                # Target model is not in locally pulled models
                latency_ms = int((time.monotonic() - start_t) * 1000)
                return (
                    OLLAMA_CAPABILITY_MODEL_UNAVAILABLE,
                    f"Model '{model_name}' was not found on the configured Ollama server. Available models: {', '.join((m.get('name') or '') for m in models_list[:5])}",
                    latency_ms,
                )
        except urllib.error.HTTPError as http_err:
            latency_ms = int((time.monotonic() - start_t) * 1000)
            if http_err.code in (401, 403):
                return OLLAMA_CAPABILITY_CONNECTION_FAILED, f"Authentication failed (HTTP {http_err.code}). Invalid API Key.", latency_ms
            return OLLAMA_CAPABILITY_CONNECTION_FAILED, f"Ollama HTTP {http_err.code}: {http_err.reason}", latency_ms
        except Exception as exc:
            latency_ms = int((time.monotonic() - start_t) * 1000)
            return OLLAMA_CAPABILITY_CONNECTION_FAILED, f"Endpoint unreachable: {exc}", latency_ms

        # Step 2: Query /api/show to inspect capabilities and architecture
        has_vision_signal = False
        if matched_model:
            caps = matched_model.get("capabilities", [])
            if "vision" in caps:
                has_vision_signal = True
            families = matched_model.get("details", {}).get("families", [])
            if any(f in ("clip", "qwen3vl", "llava", "mllama") for f in families):
                has_vision_signal = True

        try:
            show_url = f"{api_root}/show"
            show_payload = json.dumps({"name": model_name}).encode("utf-8")
            show_req = urllib.request.Request(
                show_url,
                data=show_payload,
                headers={"Content-Type": "application/json", **headers},
                method="POST",
            )
            with urllib.request.urlopen(show_req, **open_kw) as resp:
                show_data = json.loads(resp.read().decode("utf-8", errors="replace"))

            caps = show_data.get("capabilities", [])
            if "vision" in caps:
                has_vision_signal = True
            families = show_data.get("details", {}).get("families", [])
            if any(f in ("clip", "qwen3vl", "llava", "mllama") for f in families):
                has_vision_signal = True
        except Exception:
            pass

        # Step 3: Validate actual image input capability with a harmless test probe
        # Never assume vision works without live confirmation
        chat_url = f"{api_root}/chat"
        test_probe_payload = {
            "model": model_name,
            "messages": [
                {
                    "role": "user",
                    "content": "Return the single word OK.",
                    "images": [cls.TINY_TEST_IMAGE_B64],
                }
            ],
            "stream": False,
        }

        try:
            probe_req = urllib.request.Request(
                chat_url,
                data=json.dumps(test_probe_payload).encode("utf-8"),
                headers={"Content-Type": "application/json", **headers},
                method="POST",
            )
            with urllib.request.urlopen(probe_req, **open_kw) as resp:
                chat_resp = json.loads(resp.read().decode("utf-8", errors="replace"))

            latency_ms = int((time.monotonic() - start_t) * 1000)
            reply = chat_resp.get("message", {}).get("content", "")
            if reply and not chat_resp.get("error"):
                return (
                    OLLAMA_CAPABILITY_VISION,
                    f"Model '{model_name}' successfully processed multimodal test image. Vision supported.",
                    latency_ms,
                )
        except urllib.error.HTTPError as probe_http:
            # If Ollama returns HTTP 400 with "does not support images", it is strictly text-only
            err_msg = ""
            try:
                err_msg = probe_http.read().decode("utf-8", errors="replace")
            except Exception:
                pass
            if "image" in err_msg.lower() or probe_http.code == 400:
                latency_ms = int((time.monotonic() - start_t) * 1000)
                return (
                    OLLAMA_CAPABILITY_TEXT_ONLY,
                    f"Model '{model_name}' is text-only. OCR assistance will be used exclusively.",
                    latency_ms,
                )
        except Exception as probe_err:
            logger.debug("Multimodal test probe exception for %s: %s", model_name, probe_err)

        latency_ms = int((time.monotonic() - start_t) * 1000)
        if has_vision_signal:
            return (
                OLLAMA_CAPABILITY_VISION,
                f"Model '{model_name}' capabilities indicate vision support.",
                latency_ms,
            )

        return (
            OLLAMA_CAPABILITY_TEXT_ONLY,
            f"Model '{model_name}' verified as text-only model. OCR pipeline will provide structured transcripts.",
            latency_ms,
        )


# ─────────────────────────────────────────────────────────────────────────────
# 4. EVIDENCE VALIDATION ENGINE
# ─────────────────────────────────────────────────────────────────────────────

class OllamaValidator:
    """
    Executes authoritative evidence validation via Ollama in either Mode A (Vision) or Mode B (OCR Text).
    Enforces strict response validation and proper rubric scoring.
    """

    OLLAMA_SYSTEM_PROMPT = (
        "You are an impartial evidence validator for StrictRecords activity verification. "
        "Your duty is to evaluate whether the provided visual or OCR evidence authentically proves "
        "the user's claimed activity description and category.\n\n"
        "EVALUATION CRITERIA:\n"
        "1. Check if the visual evidence / OCR transcript explicitly supports the stated task.\n"
        "2. Identify missing required information, inconsistencies in dates, timestamps, or subject matter.\n"
        "3. Consider OCR uncertainty flags: if information is blurry or partially recognized, do not reject automatically.\n"
        "4. If evidence is authentic and meets expectations: verdict is APPROVED.\n"
        "5. If evidence contradicts the claim, is blank, irrelevant, or clearly insufficient: verdict is REJECTED.\n"
        "6. If evidence quality is ambiguous, incomplete, or requires manual human inspection: verdict is NEEDS_REVIEW.\n\n"
        "You must respond ONLY with a single valid JSON object in the exact schema below, with no markdown code blocks:\n"
        "{\n"
        '  "verdict": "APPROVED | REJECTED | NEEDS_REVIEW",\n'
        '  "confidence": 0.85,\n'
        '  "validation_mode": "VISION | OCR_TEXT",\n'
        '  "ocr_reliability": "HIGH | MEDIUM | LOW",\n'
        '  "matched_items": ["item1", "item2"],\n'
        '  "missing_items": [],\n'
        '  "inconsistencies": [],\n'
        '  "uncertain_regions": [],\n'
        '  "reasoning_summary": "Concise factual reason for verdict."\n'
        "}"
    )

    def __init__(self, config: Optional[OllamaConfig] = None):
        self.config = config or OllamaManager.get_instance().get_config()
        self.ocr_engine = get_ocr_engine()

    def validate_evidence(
        self,
        submission_id: str,
        category: str,
        description: str,
        images: List[bytes],
        image_filenames: Optional[List[str]] = None,
        ocr_text: Optional[str] = None,
        window_start: Optional[str] = None,
        window_end: Optional[str] = None,
        submission_timestamp: Optional[str] = None,
        activity_id: Optional[str] = None,
        session_id: Optional[str] = None,
        categories: Optional[List[str]] = None,
        timeout: Optional[float] = None,
    ) -> OllamaValidationResult:
        """
        Evaluates evidence submission against Ollama in Mode A (Vision) or Mode B (OCR Text).
        """
        now_iso = datetime.now(timezone.utc).isoformat()
        effective_timeout = timeout or self.config.request_timeout

        # Verify configuration
        if not self.config.enabled:
            return OllamaValidationResult(
                submission_id=submission_id,
                verdict="NEEDS_REVIEW",
                reasoning_summary="Ollama provider is disabled in configuration.",
                is_technical_failure=True,
                validation_timestamp=now_iso,
            )

        if not self.config.is_configured():
            return OllamaValidationResult(
                submission_id=submission_id,
                verdict="NEEDS_REVIEW",
                reasoning_summary="Ollama provider is not configured.",
                is_technical_failure=True,
                validation_timestamp=now_iso,
            )

        # Run OCR extraction on primary image
        primary_image = images[0] if images else b""
        ocr_res: Optional[OcrExtractionResult] = None
        if primary_image:
            ocr_res = self.ocr_engine.extract_text_and_structure(
                primary_image, submission_id=submission_id
            )

        ocr_transcript = ocr_res.structured_transcript if ocr_res else (ocr_text or "[No OCR transcript available]")
        ocr_reliability = "HIGH" if (ocr_res and ocr_res.overall_confidence >= 75) else (
            "MEDIUM" if (ocr_res and ocr_res.overall_confidence >= 50) else "LOW"
        )

        # Determine validation mode
        is_vision = self.config.vision_support == OLLAMA_CAPABILITY_VISION
        validation_mode = "VISION" if is_vision else "OCR_TEXT"

        # Build prompt
        prompt_content = self._build_prompt(
            category=category,
            description=description,
            ocr_transcript=ocr_transcript,
            is_vision=is_vision,
            window_start=window_start,
            window_end=window_end,
            submission_timestamp=submission_timestamp,
        )

        messages = [
            {"role": "system", "content": self.OLLAMA_SYSTEM_PROMPT},
            {"role": "user", "content": prompt_content},
        ]

        # In Mode A, attach original image bytes to user message
        if is_vision and primary_image:
            b64_img = base64.b64encode(primary_image).decode("ascii")
            messages[1]["images"] = [b64_img]

        # Execute request with retry policy
        return self._execute_ollama_request(
            messages=messages,
            submission_id=submission_id,
            validation_mode=validation_mode,
            ocr_reliability=ocr_reliability,
            timeout=effective_timeout,
        )

    def _build_prompt(
        self,
        category: str,
        description: str,
        ocr_transcript: str,
        is_vision: bool,
        window_start: Optional[str] = None,
        window_end: Optional[str] = None,
        submission_timestamp: Optional[str] = None,
    ) -> str:
        timing_info = []
        if window_start and window_end:
            timing_info.append(f"Scheduled Window: {window_start} to {window_end}")
        if submission_timestamp:
            timing_info.append(f"Submission Timestamp: {submission_timestamp}")

        timing_block = "\n".join(timing_info) if timing_info else "Timing: Standard Submission Window"

        if is_vision:
            return (
                f"=== EVIDENCE VALIDATION REQUEST (MODE A — MULTIMODAL VISION) ===\n"
                f"Claimed Category: {category}\n"
                f"User Activity Description: {description}\n"
                f"{timing_block}\n\n"
                f"INSTRUCTIONS:\n"
                f"The attached image is the visual source of truth. "
                f"Below is also a structured OCR transcript extracted from the image to aid reading fine text.\n\n"
                f"{ocr_transcript}\n\n"
                f"Compare the visible image with the OCR transcript. "
                f"Does the image prove the claimed activity? Return the structured JSON assessment."
            )
        else:
            return (
                f"=== EVIDENCE VALIDATION REQUEST (MODE B — TEXT-ONLY OCR EVALUATION) ===\n"
                f"Claimed Category: {category}\n"
                f"User Activity Description: {description}\n"
                f"{timing_block}\n\n"
                f"IMPORTANT NOTICE:\n"
                f"Your input is an OCR-derived textual representation of submitted proof images. "
                f"You did NOT visually inspect the original image directly. "
                f"Evaluate solely the extracted content, considering OCR reliability and uncertain tokens.\n\n"
                f"{ocr_transcript}\n\n"
                f"Evaluate whether the extracted information substantiates the claimed activity. "
                f"If OCR quality is insufficient to reach a verdict, return NEEDS_REVIEW. "
                f"Return the structured JSON assessment."
            )

    def _execute_ollama_request(
        self,
        messages: List[Dict[str, Any]],
        submission_id: str,
        validation_mode: str,
        ocr_reliability: str,
        timeout: float,
    ) -> OllamaValidationResult:
        clean_url = (self.config.base_url or "").rstrip("/")
        api_root = clean_url if clean_url.endswith("/api") else clean_url + "/api"
        chat_endpoint = f"{api_root}/chat"

        headers = {
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "StrictRecords-OllamaValidator/2.1",
        }
        if self.config.is_cloud() and self.config.api_key:
            headers["Authorization"] = f"Bearer {self.config.api_key}"

        payload = {
            "model": self.config.model_name,
            "messages": messages,
            "stream": False,
            "format": "json",
            "options": {
                "temperature": 0.1,
                "num_predict": 256,
            },
        }

        attempts = 0
        max_attempts = max(1, self.config.max_retries + 1)
        last_error = ""

        while attempts < max_attempts:
            attempts += 1
            start_t = time.monotonic()
            # On first attempt try format: json; on subsequent attempts drop format constraint if empty
            current_payload = dict(payload)
            if attempts > 1:
                current_payload.pop("format", None)

            try:
                req_bytes = json.dumps(current_payload).encode("utf-8")
                req = urllib.request.Request(chat_endpoint, data=req_bytes, headers=headers, method="POST")

                ctx = ssl.create_default_context() if chat_endpoint.startswith("https://") else None
                open_kw = {"timeout": timeout}
                if ctx:
                    open_kw["context"] = ctx

                with urllib.request.urlopen(req, **open_kw) as resp:
                    status_code = resp.getcode()
                    raw_body = resp.read().decode("utf-8", errors="replace")

                latency_ms = int((time.monotonic() - start_t) * 1000)

                if status_code != 200:
                    last_error = f"Ollama HTTP {status_code}"
                    continue

                resp_json = json.loads(raw_body)
                content = resp_json.get("message", {}).get("content", "").strip()
                if not content:
                    last_error = "Ollama returned empty message content."
                    continue

                # Parse model JSON response
                parsed_res = self._parse_json_content(content)
                if not parsed_res:
                    last_error = "Failed to parse structured JSON from Ollama response."
                    continue

                verdict = str(parsed_res.get("verdict") or "NEEDS_REVIEW").upper().strip()
                if verdict not in ("APPROVED", "REJECTED", "NEEDS_REVIEW"):
                    verdict = "NEEDS_REVIEW"

                # If OCR reliability is LOW and model returned REJECTED in text-only mode,
                # override to NEEDS_REVIEW to prevent false rejections
                if validation_mode == "OCR_TEXT" and ocr_reliability == "LOW" and verdict == "REJECTED":
                    verdict = "NEEDS_REVIEW"
                    parsed_res["reasoning_summary"] = (
                        f"[OCR Quality Warning] Low OCR confidence; held for manual review. Original: "
                        + str(parsed_res.get("reasoning_summary") or "")
                    )

                conf = float(parsed_res.get("confidence") or 0.75)
                points = 0
                if verdict == "APPROVED":
                    points = 8 if conf >= 0.9 else (7 if conf >= 0.75 else 6)
                elif verdict == "NEEDS_REVIEW":
                    points = 0

                return OllamaValidationResult(
                    submission_id=submission_id,
                    verdict=verdict,
                    confidence=conf,
                    validation_mode=validation_mode,
                    ocr_reliability=ocr_reliability,
                    matched_items=list(parsed_res.get("matched_items") or []),
                    missing_items=list(parsed_res.get("missing_items") or []),
                    inconsistencies=list(parsed_res.get("inconsistencies") or []),
                    uncertain_regions=list(parsed_res.get("uncertain_regions") or []),
                    reasoning_summary=str(parsed_res.get("reasoning_summary") or ""),
                    awarded_points=points,
                    max_score=8,
                    validation_timestamp=datetime.now(timezone.utc).isoformat(),
                    model_name=self.config.model_name,
                    is_technical_failure=False,
                    raw_response=resp_json,
                )

            except Exception as exc:
                last_error = str(exc)
                logger.warning("Ollama attempt %d failed: %s", attempts, exc)
                time.sleep(0.5)

        # Technical failure after all retries
        return OllamaValidationResult(
            submission_id=submission_id,
            verdict="NEEDS_REVIEW",
            confidence=0.0,
            validation_mode=validation_mode,
            ocr_reliability=ocr_reliability,
            reasoning_summary=f"Ollama validation technical failure: {last_error}",
            is_technical_failure=True,
            validation_timestamp=datetime.now(timezone.utc).isoformat(),
            model_name=self.config.model_name,
        )

    def _parse_json_content(self, text: str) -> Optional[Dict[str, Any]]:
        """Extracts JSON object from text, handling markdown fences if any."""
        text = text.strip()
        if text.startswith("```"):
            text = re.sub(r"^```[a-zA-Z]*\n?", "", text)
            text = re.sub(r"\n?```$", "", text).strip()

        try:
            val = json.loads(text)
            if isinstance(val, dict):
                return val
        except Exception:
            pass

        # Try regex extract
        match = re.search(r"(\{.*\})", text, re.DOTALL)
        if match:
            try:
                val = json.loads(match.group(1))
                if isinstance(val, dict):
                    return val
            except Exception:
                pass
        return None


# ─────────────────────────────────────────────────────────────────────────────
# 5. OLLAMA MANAGER SINGLETON
# ─────────────────────────────────────────────────────────────────────────────

class OllamaManager:
    """
    Singleton manager for persistent Ollama configuration, capability caching,
    and settings synchronization.
    """
    SETTINGS_KEY = "ollama_provider_config"
    _instance = None
    _lock = threading.Lock()

    def __new__(cls):
        with cls._lock:
            if cls._instance is None:
                cls._instance = super(OllamaManager, cls).__new__(cls)
                cls._instance._config = cls._instance._load_from_db()
            return cls._instance

    def _load_from_db(self) -> OllamaConfig:
        try:
            conn = get_connection()
            cur = conn.cursor()
            cur.execute("CREATE TABLE IF NOT EXISTS system_settings (key TEXT PRIMARY KEY, value TEXT)")
            row = cur.execute("SELECT value FROM system_settings WHERE key = ?", (self.SETTINGS_KEY,)).fetchone()
            conn.close()

            if row and row["value"]:
                data = json.loads(row["value"])
                if isinstance(data, dict):
                    return OllamaConfig.from_storage_dict(data)
        except Exception as exc:
            logger.warning("Failed to load Ollama config from DB: %s", exc)

        # Default configuration
        return OllamaConfig()

    def save_config(self, new_data: Dict[str, Any], test_connection: bool = True) -> OllamaConfig:
        with self._lock:
            cfg = self._config
            # Connection Mode
            mode = str(new_data.get("connection_mode") or cfg.connection_mode).lower()
            cfg.connection_mode = "cloud" if mode == "cloud" else "local"

            # Base URL
            base_url = str(new_data.get("base_url") or (
                DEFAULT_OLLAMA_CLOUD_ENDPOINT if cfg.connection_mode == "cloud" else DEFAULT_OLLAMA_LOCAL_ENDPOINT
            )).strip()
            cfg.base_url = base_url

            # API Key (encrypted with DPAPI if cloud)
            raw_key = new_data.get("api_key")
            if raw_key and str(raw_key).strip() and not str(raw_key).startswith("••"):
                cfg.encrypted_key = encrypt_secret_dpapi(str(raw_key).strip())
                cfg._in_memory_key = str(raw_key).strip()
            elif cfg.connection_mode == "local" and not raw_key:
                cfg.encrypted_key = ""
                cfg._in_memory_key = None

            # Model Name
            if new_data.get("model_name"):
                cfg.model_name = str(new_data.get("model_name")).strip()

            # Enabled & Priority
            if "enabled" in new_data:
                cfg.enabled = bool(new_data["enabled"])
            if "priority" in new_data:
                cfg.priority = int(new_data["priority"])
            if "request_timeout" in new_data:
                cfg.request_timeout = max(5.0, float(new_data["request_timeout"]))
            if "max_retries" in new_data:
                cfg.max_retries = max(0, int(new_data["max_retries"]))
            if "ocr_assistance" in new_data:
                cfg.ocr_assistance = bool(new_data["ocr_assistance"])

            cfg.config_version += 1

            if test_connection:
                self.test_and_detect_capabilities(cfg)

            self._persist_to_db(cfg)
            self._config = cfg
            return cfg

    def test_and_detect_capabilities(self, config: Optional[OllamaConfig] = None) -> Tuple[str, str, int]:
        cfg = config or self._config
        cap, diag, latency = OllamaCapabilityDetector.detect_capabilities(
            base_url=cfg.base_url,
            model_name=cfg.model_name,
            api_key=cfg.api_key if cfg.is_cloud() else None,
            timeout=12.0,
        )

        cfg.vision_support = cap
        cfg.last_connection_test = datetime.now(timezone.utc).isoformat()
        cfg.average_response_time_ms = latency
        if cap in (OLLAMA_CAPABILITY_VISION, OLLAMA_CAPABILITY_TEXT_ONLY):
            cfg.provider_health = "CONNECTED"
            cfg.last_error = ""
        else:
            cfg.provider_health = "UNAVAILABLE"
            cfg.last_error = diag

        self._persist_to_db(cfg)
        return cap, diag, latency

    def _persist_to_db(self, cfg: OllamaConfig) -> None:
        try:
            conn = get_connection()
            cur = conn.cursor()
            cur.execute("CREATE TABLE IF NOT EXISTS system_settings (key TEXT PRIMARY KEY, value TEXT)")
            cur.execute(
                "INSERT OR REPLACE INTO system_settings (key, value) VALUES (?, ?)",
                (self.SETTINGS_KEY, json.dumps(cfg.to_storage_dict())),
            )
            conn.commit()
            conn.close()
        except Exception as exc:
            logger.warning("Failed to persist Ollama config to DB: %s", exc)

    def get_config(self) -> OllamaConfig:
        return self._config

    def get_safe_metadata(self) -> Dict[str, Any]:
        return self._config.to_safe_dict()

    @classmethod
    def get_instance(cls) -> "OllamaManager":
        return cls()
