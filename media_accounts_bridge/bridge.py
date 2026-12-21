"""
Tiny feature-flagged bridge between StrictRecords and the removable media_accounts_bridge module.
Set STRICTRECORDS_MEDIA_ACCOUNTS_ENABLED=0 to disable instantly, or delete media_accounts_bridge/.
"""
from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any, Dict

CAPABILITIES_FILE = Path(__file__).parent / "provider_capabilities.json"


def is_enabled() -> bool:
    return os.environ.get("STRICTRECORDS_MEDIA_ACCOUNTS_ENABLED", "1").strip().lower() not in (
        "0",
        "false",
        "no",
        "off",
    )


def get_provider_capabilities() -> Dict[str, Any]:
    if not is_enabled():
        return {"enabled": False, "providers": {}}
    data = json.loads(CAPABILITIES_FILE.read_text(encoding="utf-8"))
    data["enabled"] = True
    return data
