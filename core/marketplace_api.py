"""
StrictRecords — Coins & Marketplace REST API Dispatcher.
Provides authoritative endpoints for Windows EXE, Dashboard, Android APK, and Web Portal.
"""

from __future__ import annotations

import json
from typing import Any, Dict, Optional

from core.coins_marketplace_engine import CoinsMarketplaceEngine


def _read_json(handler) -> Dict[str, Any]:
    try:
        length = int(handler.headers.get("Content-Length") or 0)
        if length <= 0:
            return {}
        raw = handler.rfile.read(length)
        return json.loads(raw.decode("utf-8"))
    except Exception:
        return {}


def _send_json(handler, status_code: int, payload: Dict[str, Any]) -> None:
    body = json.dumps(payload, indent=2, ensure_ascii=False).encode("utf-8")
    handler.send_response(status_code)
    handler.send_header("Content-Type", "application/json; charset=utf-8")
    handler.send_header("Content-Length", str(len(body)))
    handler.send_header("Access-Control-Allow-Origin", "*")
    handler.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
    handler.send_header("Access-Control-Allow-Headers", "Content-Type, Authorization, X-Device-Id")
    handler.end_headers()
    handler.wfile.write(body)


def dispatch(handler, method: str, path: str, qs: Dict[str, Any], body: Optional[Dict[str, Any]] = None) -> bool:
    if not (path.startswith("/api/marketplace/") or path.startswith("/api/coins/")):
        return False

    db = getattr(handler, "db", None) or getattr(handler.server, "db", None)
    if not db:
        _send_json(handler, 500, {"success": False, "error": "Database handle unavailable"})
        return True

    engine = CoinsMarketplaceEngine(db)
    req_body = body if body is not None else (_read_json(handler) if method == "POST" else {})
    account_id = str(
        req_body.get("account_id")
        or (qs.get("account_id") or ["user_lok"])[0]
        or "user_lok"
    )
    device_id = str(
        req_body.get("device_id")
        or handler.headers.get("X-Device-Id")
        or "windows_lok_pc"
    )

    try:
        if method == "GET":
            if path in ("/api/marketplace/overview", "/api/marketplace/state"):
                _send_json(handler, 200, engine.get_marketplace_overview(account_id))
                return True
            if path in ("/api/marketplace/wallet", "/api/coins/wallet"):
                _send_json(handler, 200, {"success": True, "wallet": engine.get_coin_wallet(account_id)})
                return True
            if path == "/api/marketplace/products":
                inc = str((qs.get("include_inactive") or ["0"])[0]).lower() in ("1", "true")
                _send_json(handler, 200, {"success": True, "products": engine.list_products(include_inactive=inc)})
                return True
            if path == "/api/marketplace/purchases":
                _send_json(handler, 200, {"success": True, "purchases": engine.list_purchases(account_id)})
                return True
            if path in ("/api/marketplace/transactions", "/api/coins/transactions"):
                lim = int((qs.get("limit") or ["100"])[0])
                _send_json(handler, 200, {"success": True, "transactions": engine.get_coin_transactions(account_id, limit=lim)})
                return True
            if path in ("/api/marketplace/gym-hearts", "/api/marketplace/gym_hearts"):
                lim = int((qs.get("limit") or ["50"])[0])
                _send_json(handler, 200, {
                    "success": True,
                    "gym_hearts": engine.get_gym_heart_inventory(account_id),
                    "gym_heart_ledger": engine.get_gym_heart_ledger(account_id, limit=lim),
                })
                return True
            if path == "/api/marketplace/settings":
                _send_json(handler, 200, {
                    "success": True,
                    "settings": engine.get_settings(account_id),
                    "products": engine.list_products(include_inactive=True),
                })
                return True
            return False

        if method == "POST":
            if path == "/api/marketplace/purchase":
                res = engine.purchase_product(
                    product_id=str(req_body.get("product_id") or ""),
                    idempotency_key=str(req_body.get("idempotency_key") or ""),
                    account_id=account_id,
                    device_id=device_id,
                    actor_id=str(req_body.get("actor_id") or account_id),
                )
                _send_json(handler, 200 if res.get("success") else 400, res)
                return True

            if path == "/api/marketplace/refund":
                res = engine.refund_purchase(
                    purchase_id=str(req_body.get("purchase_id") or ""),
                    idempotency_key=str(req_body.get("idempotency_key") or ""),
                    reason=str(req_body.get("reason") or "User requested unused package refund"),
                    account_id=account_id,
                    device_id=device_id,
                    actor_id=str(req_body.get("actor_id") or account_id),
                )
                _send_json(handler, 200 if res.get("success") else 400, res)
                return True

            if path == "/api/marketplace/cancel":
                res = engine.cancel_purchase(
                    purchase_id=str(req_body.get("purchase_id") or ""),
                    reason=str(req_body.get("reason") or "Cancelled by user"),
                    account_id=account_id,
                )
                _send_json(handler, 200 if res.get("success") else 400, res)
                return True

            if path == "/api/marketplace/tick":
                res = engine.tick_foreground_usage(
                    app_name=req_body.get("app_name"),
                    elapsed_seconds=float(req_body.get("elapsed_seconds") or 0.0),
                    account_id=account_id,
                    device_id=device_id,
                    is_foreground=bool(req_body.get("is_foreground", True)),
                    idle_seconds=float(req_body.get("idle_seconds") or 0.0),
                )
                _send_json(handler, 200, res)
                return True

            if path == "/api/marketplace/pause":
                cnt = engine.pause_active_packages(
                    account_id=account_id,
                    device_id=req_body.get("device_id"),
                    reason=str(req_body.get("reason") or "Paused via API"),
                )
                _send_json(handler, 200, {"success": True, "paused_count": cnt})
                return True

            if path in ("/api/marketplace/admin/settings", "/api/marketplace/settings"):
                admin_pin = str(req_body.get("admin_pin") or "")
                if hasattr(db, "verify_admin_pin") and admin_pin:
                    if not db.verify_admin_pin(admin_pin):
                        _send_json(handler, 403, {"success": False, "error": "Invalid admin PIN"})
                        return True
                res = engine.update_admin_settings(
                    account_id=account_id,
                    conversion_threshold_points=req_body.get("conversion_threshold_points"),
                    activation_window_days=req_body.get("activation_window_days"),
                    product_updates=req_body.get("products"),
                    actor_id=str(req_body.get("actor_id") or "admin"),
                )
                _send_json(handler, 200, res)
                return True
    except Exception as exc:
        _send_json(handler, 400, {"success": False, "error": str(exc)})
        return True

    return False
