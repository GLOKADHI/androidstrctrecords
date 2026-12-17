"""
StrictRecords — Authoritative Coins Economy & Marketplace Engine (Phase 2).

Implements:
- Independent Points -> Coins conversion (1 Coin per 150 eligible current balance points, configurable)
- Exact formulas:
    eligible_coin_entitlement = floor(max(0, current_eligible_points_balance) / threshold)
    available_coins = max(0, eligible_coin_entitlement - lifetime_coins_spent)
    coin_debt = max(0, lifetime_coins_spent - eligible_coin_entitlement)
- Immutable Coin transaction ledger (spending Coins never deducts Points)
- Configurable Marketplace catalog (YouTube 15m / 2 Coins, Instagram 15m / 2 Coins, Social Combo 15m each / 3 Coins)
- First-use activation lifecycle: PURCHASED -> ACTIVATION_PENDING -> ACTIVE -> PAUSED -> EXPIRED (+ REFUND_PENDING, REFUNDED, CANCELLED)
- Cross-device lease lock, crash/restart persistence, and foreground-only countdown
"""

from __future__ import annotations

import json
import logging
import math
import sqlite3
import uuid
from datetime import datetime, timedelta
from typing import Any, Dict, List, Optional
from zoneinfo import ZoneInfo

logger = logging.getLogger("StrictRecords.CoinsMarketplace")
IST = ZoneInfo("Asia/Kolkata")

DEFAULT_CONVERSION_THRESHOLD = 150
DEFAULT_ACTIVATION_WINDOW_DAYS = 7

DEFAULT_MARKETPLACE_PRODUCTS: List[Dict[str, Any]] = [
    {
        "product_id": "mkt_youtube_15m",
        "slug": "youtube-15m",
        "name": "YouTube Pass (15 Min)",
        "description": "15 minutes of foreground YouTube access activated on first use. Independent of alternate-day YouTube schedule.",
        "app_scopes": ["YOUTUBE"],
        "duration_seconds_per_app": 900,
        "price_coins": 2,
        "is_active": True,
        "sort_order": 1,
    },
    {
        "product_id": "mkt_instagram_15m",
        "slug": "instagram-15m",
        "name": "Instagram Pass (15 Min)",
        "description": "15 minutes of foreground Instagram access activated on first use.",
        "app_scopes": ["INSTAGRAM"],
        "duration_seconds_per_app": 900,
        "price_coins": 2,
        "is_active": True,
        "sort_order": 2,
    },
    {
        "product_id": "mkt_social_combo_15m",
        "slug": "social-combo-15m",
        "name": "Social Combo (15 Min Each)",
        "description": "15 minutes of foreground YouTube AND 15 minutes of foreground Instagram independently, activated on first use.",
        "app_scopes": ["YOUTUBE", "INSTAGRAM"],
        "duration_seconds_per_app": 900,
        "price_coins": 3,
        "activation_mode": "FIRST_USE",
        "quantity_granted": 1,
        "is_active": True,
        "sort_order": 3,
    },
    {
        "product_id": "mkt_gym_heart_1",
        "slug": "gym-mode-heart",
        "name": "Gym Mode Heart (+1)",
        "description": "Adds 1 persistent Gym Mode Heart immediately for 3 Coins. Persists across Monday 00:00 resets; weekly free hearts are used first.",
        "app_scopes": ["GYM_HEART"],
        "duration_seconds_per_app": 0,
        "price_coins": 3,
        "activation_mode": "IMMEDIATE_INVENTORY",
        "quantity_granted": 1,
        "is_active": True,
        "sort_order": 4,
    },
]

TERMINAL_OR_NON_SPENDABLE_PURCHASE_STATES = {"EXPIRED", "REFUNDED", "CANCELLED"}


def _now_ist() -> datetime:
    return datetime.now(IST)


def _iso(dt: Optional[datetime] = None) -> str:
    return (dt or _now_ist()).isoformat()


def _parse_iso(val: Optional[str]) -> Optional[datetime]:
    if not val:
        return None
    try:
        dt = datetime.fromisoformat(str(val).replace("Z", "+00:00"))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=IST)
        return dt.astimezone(IST)
    except Exception:
        return None


def _normalize_app_key(app_name: str) -> str:
    low = (app_name or "").strip().lower()
    if "youtube" in low:
        return "YOUTUBE"
    if "instagram" in low:
        return "INSTAGRAM"
    return (app_name or "").strip().upper()


class CoinsMarketplaceEngine:
    """Authoritative backend controller for Coins & Marketplace."""

    def __init__(self, db):
        self.db = db
        with self.db._connect() as conn:
            self.ensure_schema(conn)

    @classmethod
    def ensure_schema(cls, conn: sqlite3.Connection) -> None:
        conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS marketplace_settings (
                account_id TEXT PRIMARY KEY,
                conversion_threshold_points INTEGER NOT NULL DEFAULT 150,
                activation_window_days INTEGER NOT NULL DEFAULT 7,
                updated_by TEXT NOT NULL DEFAULT 'system',
                updated_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS marketplace_products (
                product_id TEXT PRIMARY KEY,
                slug TEXT NOT NULL UNIQUE,
                name TEXT NOT NULL,
                description TEXT NOT NULL DEFAULT '',
                app_scopes_json TEXT NOT NULL,
                duration_seconds_per_app INTEGER NOT NULL DEFAULT 900,
                price_coins INTEGER NOT NULL DEFAULT 2,
                activation_mode TEXT NOT NULL DEFAULT 'FIRST_USE',
                quantity_granted INTEGER NOT NULL DEFAULT 1,
                is_active INTEGER NOT NULL DEFAULT 1,
                sort_order INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS coin_transactions (
                tx_id TEXT PRIMARY KEY,
                account_id TEXT NOT NULL,
                tx_type TEXT NOT NULL CHECK (tx_type IN ('PURCHASE', 'REFUND', 'ADMIN_ADJUSTMENT')),
                coins_delta INTEGER NOT NULL,
                idempotency_key TEXT NOT NULL,
                reference_purchase_id TEXT DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                eligible_points_snapshot INTEGER NOT NULL DEFAULT 0,
                conversion_threshold_snapshot INTEGER NOT NULL DEFAULT 150,
                entitlement_snapshot INTEGER NOT NULL DEFAULT 0,
                coin_debt_after INTEGER NOT NULL DEFAULT 0,
                device_id TEXT NOT NULL DEFAULT '',
                actor_id TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL,
                UNIQUE (account_id, idempotency_key)
            );
            CREATE INDEX IF NOT EXISTS idx_coin_tx_acc ON coin_transactions(account_id, created_at DESC);

            CREATE TABLE IF NOT EXISTS marketplace_purchases (
                purchase_id TEXT PRIMARY KEY,
                account_id TEXT NOT NULL,
                product_id TEXT NOT NULL,
                product_name TEXT NOT NULL,
                price_coins_paid INTEGER NOT NULL,
                activation_mode TEXT NOT NULL DEFAULT 'FIRST_USE',
                status TEXT NOT NULL DEFAULT 'ACTIVATION_PENDING'
                    CHECK (status IN ('PURCHASED', 'ACTIVATION_PENDING', 'ACTIVE', 'PAUSED', 'EXPIRED', 'REFUND_PENDING', 'REFUNDED', 'CANCELLED')),
                app_scopes_json TEXT NOT NULL,
                duration_seconds_per_app INTEGER NOT NULL DEFAULT 900,
                remaining_seconds_json TEXT NOT NULL,
                consumed_seconds_json TEXT NOT NULL,
                active_app TEXT NOT NULL DEFAULT '',
                active_lease_device_id TEXT NOT NULL DEFAULT '',
                active_lease_token TEXT NOT NULL DEFAULT '',
                last_tick_at TEXT DEFAULT '',
                purchased_at TEXT NOT NULL,
                activation_expires_at TEXT NOT NULL,
                first_activated_at TEXT DEFAULT '',
                expired_at TEXT DEFAULT '',
                refunded_at TEXT DEFAULT '',
                idempotency_key TEXT NOT NULL,
                device_id TEXT NOT NULL DEFAULT '',
                version INTEGER NOT NULL DEFAULT 1,
                updated_at TEXT NOT NULL,
                UNIQUE (account_id, idempotency_key)
            );
            CREATE INDEX IF NOT EXISTS idx_mkt_purch_acc_status ON marketplace_purchases(account_id, status);

            CREATE TABLE IF NOT EXISTS marketplace_purchase_events (
                event_id TEXT PRIMARY KEY,
                purchase_id TEXT NOT NULL,
                account_id TEXT NOT NULL,
                from_status TEXT NOT NULL DEFAULT '',
                to_status TEXT NOT NULL,
                app_key TEXT NOT NULL DEFAULT '',
                delta_seconds INTEGER NOT NULL DEFAULT 0,
                reason TEXT NOT NULL DEFAULT '',
                device_id TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_mkt_ev_purch ON marketplace_purchase_events(purchase_id, created_at DESC);
            """
        )
        prod_cols = {r[1] for r in conn.execute("PRAGMA table_info(marketplace_products)").fetchall()}
        if "activation_mode" not in prod_cols:
            conn.execute("ALTER TABLE marketplace_products ADD COLUMN activation_mode TEXT NOT NULL DEFAULT 'FIRST_USE'")
        if "quantity_granted" not in prod_cols:
            conn.execute("ALTER TABLE marketplace_products ADD COLUMN quantity_granted INTEGER NOT NULL DEFAULT 1")
        from core.gym_mode_engine import GymModeEngine
        GymModeEngine.ensure_heart_schema(conn)
        cls._seed_defaults(conn)

    @classmethod
    def _seed_defaults(cls, conn: sqlite3.Connection) -> None:
        now_str = _iso()
        conn.execute(
            """
            INSERT OR IGNORE INTO marketplace_settings
            (account_id, conversion_threshold_points, activation_window_days, updated_by, updated_at)
            VALUES ('user_lok', ?, ?, 'system', ?)
            """,
            (DEFAULT_CONVERSION_THRESHOLD, DEFAULT_ACTIVATION_WINDOW_DAYS, now_str),
        )
        for p in DEFAULT_MARKETPLACE_PRODUCTS:
            act_mode = p.get("activation_mode", "FIRST_USE")
            qty = int(p.get("quantity_granted", 1))
            conn.execute(
                """
                INSERT OR IGNORE INTO marketplace_products
                (product_id, slug, name, description, app_scopes_json, duration_seconds_per_app, price_coins, activation_mode, quantity_granted, is_active, sort_order, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    p["product_id"],
                    p["slug"],
                    p["name"],
                    p["description"],
                    json.dumps(p["app_scopes"]),
                    int(p["duration_seconds_per_app"]),
                    int(p["price_coins"]),
                    act_mode,
                    qty,
                    1 if p["is_active"] else 0,
                    int(p["sort_order"]),
                    now_str,
                    now_str,
                ),
            )
            if act_mode == "IMMEDIATE_INVENTORY":
                conn.execute(
                    """
                    UPDATE marketplace_products
                    SET activation_mode = 'IMMEDIATE_INVENTORY', quantity_granted = ?
                    WHERE product_id = ? AND activation_mode != 'IMMEDIATE_INVENTORY'
                    """,
                    (qty, p["product_id"]),
                )

    def get_settings(self, account_id: str = "user_lok") -> Dict[str, Any]:
        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT * FROM marketplace_settings WHERE account_id = ?",
                (account_id,),
            ).fetchone()
            if not row:
                row = conn.execute(
                    "SELECT * FROM marketplace_settings WHERE account_id = 'user_lok'"
                ).fetchone()
            if row:
                return {
                    "account_id": account_id,
                    "conversion_threshold_points": max(1, int(row["conversion_threshold_points"])),
                    "activation_window_days": max(1, int(row["activation_window_days"])),
                    "updated_by": row["updated_by"],
                    "updated_at": row["updated_at"],
                }
        return {
            "account_id": account_id,
            "conversion_threshold_points": DEFAULT_CONVERSION_THRESHOLD,
            "activation_window_days": DEFAULT_ACTIVATION_WINDOW_DAYS,
            "updated_by": "system",
            "updated_at": _iso(),
        }

    def update_admin_settings(
        self,
        *,
        account_id: str = "user_lok",
        conversion_threshold_points: Optional[int] = None,
        activation_window_days: Optional[int] = None,
        product_updates: Optional[List[Dict[str, Any]]] = None,
        actor_id: str = "admin",
    ) -> Dict[str, Any]:
        now_str = _iso()
        cur = self.get_settings(account_id)
        thresh = (
            max(1, int(conversion_threshold_points))
            if conversion_threshold_points is not None
            else cur["conversion_threshold_points"]
        )
        win_days = (
            max(1, int(activation_window_days))
            if activation_window_days is not None
            else cur["activation_window_days"]
        )
        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT INTO marketplace_settings
                (account_id, conversion_threshold_points, activation_window_days, updated_by, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(account_id) DO UPDATE SET
                    conversion_threshold_points = excluded.conversion_threshold_points,
                    activation_window_days = excluded.activation_window_days,
                    updated_by = excluded.updated_by,
                    updated_at = excluded.updated_at
                """,
                (account_id, thresh, win_days, actor_id, now_str),
            )
            if product_updates:
                for upd in product_updates:
                    pid = str(upd.get("product_id") or "").strip()
                    if not pid:
                        continue
                    existing = conn.execute(
                        "SELECT * FROM marketplace_products WHERE product_id = ?", (pid,)
                    ).fetchone()
                    if not existing:
                        continue
                    new_price = (
                        max(1, int(upd["price_coins"]))
                        if upd.get("price_coins") is not None
                        else int(existing["price_coins"])
                    )
                    is_imm = str(existing["activation_mode"] if "activation_mode" in existing.keys() else "FIRST_USE") == "IMMEDIATE_INVENTORY"
                    new_dur = (
                        max(0 if is_imm else 60, int(upd["duration_seconds_per_app"]))
                        if upd.get("duration_seconds_per_app") is not None
                        else int(existing["duration_seconds_per_app"])
                    )
                    new_active = (
                        (1 if bool(upd["is_active"]) else 0)
                        if upd.get("is_active") is not None
                        else int(existing["is_active"])
                    )
                    new_name = str(upd.get("name") or existing["name"])
                    conn.execute(
                        """
                        UPDATE marketplace_products
                        SET name = ?, price_coins = ?, duration_seconds_per_app = ?, is_active = ?, updated_at = ?
                        WHERE product_id = ?
                        """,
                        (new_name, new_price, new_dur, new_active, now_str, pid),
                    )
        return {
            "success": True,
            "settings": self.get_settings(account_id),
            "products": self.list_products(include_inactive=True),
        }

    def list_products(self, include_inactive: bool = False) -> List[Dict[str, Any]]:
        with self.db._connect() as conn:
            self.ensure_schema(conn)
            sql = "SELECT * FROM marketplace_products"
            if not include_inactive:
                sql += " WHERE is_active = 1"
            sql += " ORDER BY sort_order ASC, product_id ASC"
            rows = conn.execute(sql).fetchall()
            out = []
            for r in rows:
                d = dict(r)
                d["app_scopes"] = json.loads(d.pop("app_scopes_json") or "[]")
                d["is_active"] = bool(d["is_active"])
                d["duration_minutes"] = d["duration_seconds_per_app"] // 60
                d["activation_mode"] = d.get("activation_mode") or (
                    "IMMEDIATE_INVENTORY" if d.get("product_id") == "mkt_gym_heart_1" else "FIRST_USE"
                )
                d["quantity_granted"] = int(d.get("quantity_granted") or 1)
                out.append(d)
            return out

    def compute_current_eligible_points_balance(self, account_id: str = "user_lok") -> int:
        """
        Computes current cumulative eligible points balance from verified score_events
        (excluding daily reset markers, dev-mode events, rejected/provisional proofs,
        and unapproved deduction proposals).
        """
        from core.account_scope import filter_account_score_events

        with self.db._connect() as conn:
            self.ensure_schema(conn)
            raw_events = [dict(r) for r in conn.execute(
                """
                SELECT e.event_id, e.date, e.is_dev_mode, e.timestamp, e.event_type,
                       e.device_id, e.description, e.points, e.evidence_id,
                       e.related_task_id, e.audit_json,
                       pr.status AS proof_status, ef.is_deleted AS evidence_deleted
                FROM score_events e
                LEFT JOIN proof_reviews pr ON e.evidence_id = pr.evidence_id
                LEFT JOIN evidence_files ef ON e.evidence_id = ef.evidence_id
                WHERE e.is_dev_mode = 0
                ORDER BY e.timestamp ASC, e.rowid ASC
                """
            ).fetchall()]
            scoped = filter_account_score_events(conn, raw_events, account_id)
            if not scoped and account_id == "user_lok":
                # Include unowned legacy rows belonging to primary account when no explicit owner exists
                other_accounts = set()
                try:
                    other_accounts = {r["user_id"] for r in conn.execute("SELECT user_id FROM devices WHERE user_id <> 'user_lok'").fetchall()}
                except Exception:
                    pass
                scoped = []
                for ev in raw_events:
                    try:
                        a = json.loads(ev.get("audit_json") or "{}")
                    except Exception:
                        a = {}
                    owner = a.get("account_id") or a.get("user_id")
                    if owner is None or owner == account_id:
                        scoped.append(ev)
                    elif owner not in other_accounts:
                        continue
            events = scoped

        eligible_positive_types = {
            "PROOF_APPROVED",
            "TASK_VERIFIED",
            "POINTS_AWARDED",
            "PC_SHUTDOWN_BONUS",
            "SCORE_CORRECTION",
            "INITIAL_RESET",
            "REVERSAL",
            "ADMIN_SCORE_ADJUSTMENT",
            "WAKEUP_COMPLETED",
            "WAKEUP_ON_TIME_BONUS",
            "MOTIVATION_TRACK_COMPLETED",
            "BATH_COMPLETED",
            "GYM_COMPLETED",
            "GYM_EVIDENCE",
            "FOCUS_SESSION_COMPLETED",
            "DEEP_WORK_COMPLETED",
            "CUSTOM_TASK_COMPLETED",
            "STREAK_BONUS",
            "CONSISTENCY_BONUS",
            "HOURLY_PRODUCTIVE",
            "HOURLY_EVIDENCE",
            "HOURLY_WATER_INTAKE",
            "SWEATCOIN_ACTIVITY_BONUS",
            "MI_FITNESS_SLEEP_BONUS",
            "POST_EXAM_CLASS_BONUS",
            "EXAM_EXCUSED",
        }
        excluded_types = {"DAILY_RESET"}

        net_points = 0
        for ev in events:
            etype = str(ev.get("event_type") or "").upper()
            if etype in excluded_types:
                continue
            pts = int(ev.get("points") or 0)
            audit = {}
            try:
                audit = json.loads(ev.get("audit_json") or "{}")
            except Exception:
                pass
            ledger_state = str(audit.get("ledger_state") or "").upper()

            if etype == "INITIAL_RESET" and audit.get("action") == "INITIAL_POINTS_RESET":
                net_points = 0
                continue

            if pts > 0:
                if ledger_state in ("PROVISIONAL", "REJECTED", "REVOKED", "REJECTED_OR_REVOKED"):
                    continue
                if etype == "PROOF_APPROVED":
                    p_status = ev.get("proof_status")
                    if p_status in ("REJECTED", "REVOKED", "PENDING", "UNDER_REVIEW", "PROVISIONAL", "NEEDS_REVIEW"):
                        continue
                    if ev.get("evidence_deleted") == 1:
                        continue
                    net_points += pts
                elif etype in eligible_positive_types:
                    if ev.get("evidence_deleted") == 1:
                        continue
                    net_points += pts
            elif pts < 0:
                net_points += pts

        return max(0, net_points)

    def get_coin_wallet(self, account_id: str = "user_lok") -> Dict[str, Any]:
        """
        Calculates and returns the exact Coin wallet state:
          eligible_coin_entitlement = floor(max(0, current_eligible_points_balance) / threshold)
          available_coins = max(0, eligible_coin_entitlement - lifetime_coins_spent)
          coin_debt = max(0, lifetime_coins_spent - eligible_coin_entitlement)
        """
        cfg = self.get_settings(account_id)
        threshold = cfg["conversion_threshold_points"]
        current_points = self.compute_current_eligible_points_balance(account_id)
        entitlement = math.floor(max(0, current_points) / threshold)

        with self.db._connect() as conn:
            self.ensure_schema(conn)
            txs = conn.execute(
                "SELECT * FROM coin_transactions WHERE account_id = ? ORDER BY created_at DESC",
                (account_id,),
            ).fetchall()

        gross_spent = 0
        refunded = 0
        admin_delta = 0
        for row in txs:
            ttype = str(row["tx_type"])
            delta = int(row["coins_delta"])
            if ttype == "PURCHASE":
                gross_spent += abs(delta)
            elif ttype == "REFUND":
                refunded += abs(delta)
            elif ttype == "ADMIN_ADJUSTMENT":
                admin_delta += delta

        # admin_delta > 0 adds spendable headroom (reduces net spent), < 0 reduces headroom
        lifetime_coins_spent = max(0, gross_spent - refunded - admin_delta)
        available_coins = max(0, entitlement - lifetime_coins_spent)
        coin_debt = max(0, lifetime_coins_spent - entitlement)
        points_to_next_coin = threshold - (current_points % threshold) if current_points >= 0 else threshold

        return {
            "account_id": account_id,
            "current_eligible_points_balance": current_points,
            "conversion_threshold_points": threshold,
            "activation_window_days": cfg["activation_window_days"],
            "eligible_coin_entitlement": entitlement,
            "gross_coins_spent": gross_spent,
            "refunded_coins": refunded,
            "lifetime_coins_spent": lifetime_coins_spent,
            "available_coins": available_coins,
            "coin_debt": coin_debt,
            "points_to_next_coin": points_to_next_coin,
            "coins_expire": False,
        }

    def get_coin_transactions(self, account_id: str = "user_lok", limit: int = 100) -> List[Dict[str, Any]]:
        with self.db._connect() as conn:
            self.ensure_schema(conn)
            rows = conn.execute(
                "SELECT * FROM coin_transactions WHERE account_id = ? ORDER BY created_at DESC LIMIT ?",
                (account_id, max(1, min(500, int(limit)))),
            ).fetchall()
            return [dict(r) for r in rows]

    def _expire_stale_activation_windows(self, conn: sqlite3.Connection, account_id: str, now_dt: datetime) -> None:
        rows = conn.execute(
            """
            SELECT * FROM marketplace_purchases
            WHERE account_id = ? AND status IN ('PURCHASED', 'ACTIVATION_PENDING')
              AND activation_mode != 'IMMEDIATE_INVENTORY'
            """,
            (account_id,),
        ).fetchall()
        now_str = _iso(now_dt)
        for row in rows:
            exp_dt = _parse_iso(row["activation_expires_at"])
            if exp_dt and now_dt >= exp_dt:
                conn.execute(
                    """
                    UPDATE marketplace_purchases
                    SET status = 'EXPIRED', expired_at = ?, updated_at = ?, version = version + 1
                    WHERE purchase_id = ?
                    """,
                    (now_str, now_str, row["purchase_id"]),
                )
                conn.execute(
                    """
                    INSERT INTO marketplace_purchase_events
                    (event_id, purchase_id, account_id, from_status, to_status, reason, device_id, created_at)
                    VALUES (?, ?, ?, ?, 'EXPIRED', ?, '', ?)
                    """,
                    (
                        f"mkt_ev_{uuid.uuid4().hex[:12]}",
                        row["purchase_id"],
                        account_id,
                        row["status"],
                        "Activation window elapsed before first use",
                        now_str,
                    ),
                )

    def _hydrate_purchase(self, row: sqlite3.Row) -> Dict[str, Any]:
        d = dict(row)
        d["app_scopes"] = json.loads(d.pop("app_scopes_json") or "[]")
        d["remaining_seconds_by_app"] = json.loads(d.pop("remaining_seconds_json") or "{}")
        d["consumed_seconds_by_app"] = json.loads(d.pop("consumed_seconds_json") or "{}")
        d["total_remaining_seconds"] = sum(int(v) for v in d["remaining_seconds_by_app"].values())
        d["total_consumed_seconds"] = sum(int(v) for v in d["consumed_seconds_by_app"].values())
        paid = int(d.get("price_coins_paid") or 0)
        d["coin_delta"] = -paid
        d["coins"] = -paid
        d["gym_hearts_granted"] = 1 if d.get("activation_mode") == "IMMEDIATE_INVENTORY" or d.get("product_id") == "mkt_gym_heart_1" else 0
        return d

    def get_gym_heart_inventory(self, account_id: str = "user_lok") -> Dict[str, Any]:
        from core.gym_mode_engine import GymModeEngine
        with self.db._connect() as conn:
            self.ensure_schema(conn)
            return GymModeEngine.read_heart_inventory(conn, account_id)

    def get_gym_heart_ledger(self, account_id: str = "user_lok", limit: int = 50) -> List[Dict[str, Any]]:
        from core.gym_mode_engine import GymModeEngine
        with self.db._connect() as conn:
            self.ensure_schema(conn)
            GymModeEngine.ensure_heart_schema(conn)
            rows = conn.execute(
                "SELECT * FROM gym_heart_ledger WHERE account_id = ? ORDER BY created_at DESC LIMIT ?",
                (account_id, max(1, min(500, int(limit)))),
            ).fetchall()
            return [dict(r) for r in rows]

    def _build_receipt(
        self,
        purchase: Dict[str, Any],
        tx_id: str,
        balance_after: Dict[str, Any],
    ) -> Dict[str, Any]:
        paid = int(purchase.get("price_coins_paid") or 0)
        return {
            "purchase_id": purchase["purchase_id"],
            "product_id": purchase["product_id"],
            "product_name": purchase["product_name"],
            "price_coins_paid": paid,
            "coin_delta": -paid,
            "coins": -paid,
            "tx_id": tx_id,
            "idempotency_key": purchase["idempotency_key"],
            "status": purchase["status"],
            "activation_mode": purchase["activation_mode"],
            "gym_hearts_granted": int(purchase.get("gym_hearts_granted") or 0),
            "purchased_at": purchase["purchased_at"],
            "balance_after": balance_after,
        }

    def list_purchases(self, account_id: str = "user_lok") -> List[Dict[str, Any]]:
        now_dt = _now_ist()
        with self.db._connect() as conn:
            self.ensure_schema(conn)
            self._expire_stale_activation_windows(conn, account_id, now_dt)
            rows = conn.execute(
                "SELECT * FROM marketplace_purchases WHERE account_id = ? ORDER BY purchased_at DESC",
                (account_id,),
            ).fetchall()
            return [self._hydrate_purchase(r) for r in rows]

    def get_marketplace_overview(self, account_id: str = "user_lok") -> Dict[str, Any]:
        wallet = self.get_coin_wallet(account_id)
        products = self.list_products(include_inactive=False)
        purchases = self.list_purchases(account_id)
        transactions = self.get_coin_transactions(account_id, limit=50)
        gym_hearts = self.get_gym_heart_inventory(account_id)
        gym_heart_ledger = self.get_gym_heart_ledger(account_id, limit=50)
        return {
            "success": True,
            "wallet": wallet,
            "products": products,
            "purchases": purchases,
            "transactions": transactions,
            "gym_hearts": gym_hearts,
            "gym_heart_ledger": gym_heart_ledger,
        }

    def purchase_product(
        self,
        *,
        product_id: str,
        idempotency_key: str,
        account_id: str = "user_lok",
        device_id: str = "windows_lok_pc",
        actor_id: str = "user_lok",
    ) -> Dict[str, Any]:
        if not idempotency_key or not str(idempotency_key).strip():
            return {"success": False, "error": "idempotency_key is required"}
        clean_idem = str(idempotency_key).strip()

        # Precompute current points balance outside IMMEDIATE write lock
        cfg = self.get_settings(account_id)
        threshold = cfg["conversion_threshold_points"]
        current_points = self.compute_current_eligible_points_balance(account_id)
        entitlement = math.floor(max(0, current_points) / threshold)

        now_dt = _now_ist()
        now_str = _iso(now_dt)
        activation_exp_str = _iso(now_dt + timedelta(days=cfg["activation_window_days"]))

        replayed_purchase = None
        replayed_tx_id = ""
        saved_row = None
        saved_tx_id = ""
        err_result = None
        with self.db._connect() as conn:
            self.ensure_schema(conn)
            if conn.in_transaction:
                conn.commit()
            conn.execute("BEGIN IMMEDIATE")
            existing = conn.execute(
                "SELECT * FROM marketplace_purchases WHERE account_id = ? AND idempotency_key = ?",
                (account_id, clean_idem),
            ).fetchone()
            if existing:
                replayed_purchase = self._hydrate_purchase(existing)
                tx_existing = conn.execute(
                    "SELECT tx_id FROM coin_transactions WHERE account_id = ? AND reference_purchase_id = ? AND tx_type = 'PURCHASE' LIMIT 1",
                    (account_id, replayed_purchase["purchase_id"]),
                ).fetchone()
                replayed_tx_id = str(tx_existing["tx_id"]) if tx_existing else ""
            else:
                prod_row = conn.execute(
                    "SELECT * FROM marketplace_products WHERE product_id = ? AND is_active = 1",
                    (product_id,),
                ).fetchone()
                if not prod_row:
                    err_result = {"success": False, "error": f"Marketplace product '{product_id}' is unavailable"}
                else:
                    price_coins = int(prod_row["price_coins"])
                    tx_rows = conn.execute(
                        "SELECT tx_type, coins_delta FROM coin_transactions WHERE account_id = ?",
                        (account_id,),
                    ).fetchall()
                    gross_spent = sum(abs(int(r["coins_delta"])) for r in tx_rows if r["tx_type"] == "PURCHASE")
                    refunded = sum(abs(int(r["coins_delta"])) for r in tx_rows if r["tx_type"] == "REFUND")
                    admin_delta = sum(int(r["coins_delta"]) for r in tx_rows if r["tx_type"] == "ADMIN_ADJUSTMENT")
                    lifetime_spent = max(0, gross_spent - refunded - admin_delta)
                    available_coins = max(0, entitlement - lifetime_spent)
                    coin_debt = max(0, lifetime_spent - entitlement)

                    if coin_debt > 0:
                        err_result = {
                            "success": False,
                            "code": "COIN_DEBT_ACTIVE",
                            "error": f"Coin debt ({coin_debt} Coin) must be cleared before purchasing.",
                            "coin_debt": coin_debt,
                            "available_coins": available_coins,
                        }
                    elif available_coins < price_coins:
                        err_result = {
                            "success": False,
                            "code": "INSUFFICIENT_COINS",
                            "error": f"Requires {price_coins} Coins; only {available_coins} Coins available.",
                            "available_coins": available_coins,
                            "required_coins": price_coins,
                        }
                    else:
                        app_scopes = json.loads(prod_row["app_scopes_json"] or "[]")
                        dur_per_app = int(prod_row["duration_seconds_per_app"])
                        act_mode = str(
                            prod_row["activation_mode"]
                            if "activation_mode" in prod_row.keys() and prod_row["activation_mode"]
                            else ("IMMEDIATE_INVENTORY" if product_id == "mkt_gym_heart_1" else "FIRST_USE")
                        )
                        qty_granted = max(
                            1,
                            int(prod_row["quantity_granted"] if "quantity_granted" in prod_row.keys() and prod_row["quantity_granted"] else 1),
                        )
                        is_immediate_heart = (act_mode == "IMMEDIATE_INVENTORY" or product_id == "mkt_gym_heart_1")
                        remaining_map = {} if is_immediate_heart else {str(app).upper(): dur_per_app for app in app_scopes}
                        consumed_map = {} if is_immediate_heart else {str(app).upper(): 0 for app in app_scopes}
                        purchase_status = "PURCHASED" if is_immediate_heart else "ACTIVATION_PENDING"
                        first_act_str = now_str if is_immediate_heart else ""

                        purchase_id = f"mkt_pur_{uuid.uuid4().hex[:12]}"
                        tx_id = f"coin_tx_{uuid.uuid4().hex[:12]}"
                        saved_tx_id = tx_id
                        new_spent = lifetime_spent + price_coins
                        debt_after = max(0, new_spent - entitlement)

                        conn.execute(
                            """
                            INSERT INTO coin_transactions
                            (tx_id, account_id, tx_type, coins_delta, idempotency_key, reference_purchase_id,
                             description, eligible_points_snapshot, conversion_threshold_snapshot, entitlement_snapshot,
                             coin_debt_after, device_id, actor_id, created_at)
                            VALUES (?, ?, 'PURCHASE', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """,
                            (
                                tx_id,
                                account_id,
                                -price_coins,
                                clean_idem,
                                purchase_id,
                                f"Purchased {prod_row['name']} ({price_coins} Coins)",
                                current_points,
                                threshold,
                                entitlement,
                                debt_after,
                                device_id,
                                actor_id,
                                now_str,
                            ),
                        )
                        conn.execute(
                            """
                            INSERT INTO marketplace_purchases
                            (purchase_id, account_id, product_id, product_name, price_coins_paid, activation_mode,
                             status, app_scopes_json, duration_seconds_per_app, remaining_seconds_json, consumed_seconds_json,
                             active_app, active_lease_device_id, active_lease_token, last_tick_at,
                             purchased_at, activation_expires_at, first_activated_at, expired_at, refunded_at,
                             idempotency_key, device_id, version, updated_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '', '', '', '',
                                    ?, ?, ?, '', '', ?, ?, 1, ?)
                            """,
                            (
                                purchase_id,
                                account_id,
                                product_id,
                                prod_row["name"],
                                price_coins,
                                act_mode,
                                purchase_status,
                                json.dumps(app_scopes),
                                dur_per_app,
                                json.dumps(remaining_map),
                                json.dumps(consumed_map),
                                now_str,
                                activation_exp_str,
                                first_act_str,
                                clean_idem,
                                device_id,
                                now_str,
                            ),
                        )
                        conn.execute(
                            """
                            INSERT INTO marketplace_purchase_events
                            (event_id, purchase_id, account_id, from_status, to_status, reason, device_id, created_at)
                            VALUES (?, ?, ?, '', 'PURCHASED', 'Atomic Coin purchase recorded', ?, ?)
                            """,
                            (f"mkt_ev_{uuid.uuid4().hex[:12]}", purchase_id, account_id, device_id, now_str),
                        )
                        if is_immediate_heart:
                            from core.gym_mode_engine import GymModeEngine, MAX_WEEKLY_HEARTS, get_iso_week_key
                            GymModeEngine.ensure_heart_schema(conn)
                            gms_row = conn.execute(
                                "SELECT * FROM gym_mode_state WHERE account_id = ?",
                                (account_id,),
                            ).fetchone()
                            if not gms_row:
                                week_key = get_iso_week_key(now_dt)
                                conn.execute(
                                    """
                                    INSERT INTO gym_mode_state (
                                        account_id, lives_balance, last_reset_week, last_reset_time_ms, updated_at,
                                        weekly_included_hearts, used_weekly_hearts, lifetime_purchased_hearts, lifetime_purchased_hearts_consumed
                                    ) VALUES (?, ?, ?, ?, ?, ?, 0, ?, 0)
                                    """,
                                    (
                                        account_id,
                                        MAX_WEEKLY_HEARTS + qty_granted,
                                        week_key,
                                        int(now_dt.timestamp() * 1000),
                                        now_str,
                                        MAX_WEEKLY_HEARTS,
                                        qty_granted,
                                    ),
                                )
                            else:
                                cur_inv = GymModeEngine.read_heart_inventory(conn, account_id)
                                new_lt_purch = cur_inv["lifetime_purchased_hearts"] + qty_granted
                                new_avail_purch = max(0, new_lt_purch - cur_inv["lifetime_purchased_hearts_consumed"])
                                new_total = cur_inv["remaining_weekly_hearts"] + new_avail_purch
                                conn.execute(
                                    """
                                    UPDATE gym_mode_state
                                    SET lifetime_purchased_hearts = ?,
                                        lives_balance = ?,
                                        updated_at = ?
                                    WHERE account_id = ?
                                    """,
                                    (new_lt_purch, new_total, now_str, account_id),
                                )
                            inv_after = GymModeEngine.read_heart_inventory(conn, account_id)
                            conn.execute(
                                """
                                INSERT INTO gym_heart_ledger (
                                    ledger_id, account_id, event_type, heart_source, hearts_delta,
                                    purchase_id, tx_id, reference_id,
                                    weekly_included_after, used_weekly_after, available_purchased_after, total_available_after,
                                    reason, device_id, created_at
                                ) VALUES (?, ?, 'PURCHASE_CREDIT', 'PURCHASED', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                """,
                                (
                                    f"ghl_{uuid.uuid4().hex[:14]}",
                                    account_id,
                                    qty_granted,
                                    purchase_id,
                                    tx_id,
                                    purchase_id,
                                    inv_after["weekly_included_hearts"],
                                    inv_after["used_weekly_hearts"],
                                    inv_after["available_purchased_hearts"],
                                    inv_after["total_available_hearts"],
                                    f"Purchased {prod_row['name']} ({price_coins} Coins)",
                                    device_id,
                                    now_str,
                                ),
                            )
                        else:
                            conn.execute(
                                """
                                INSERT INTO marketplace_purchase_events
                                (event_id, purchase_id, account_id, from_status, to_status, reason, device_id, created_at)
                                VALUES (?, ?, ?, 'PURCHASED', 'ACTIVATION_PENDING', 'First-use timer armed (7-day window)', ?, ?)
                                """,
                                (f"mkt_ev_{uuid.uuid4().hex[:12]}", purchase_id, account_id, device_id, now_str),
                            )
                        saved_row = self._hydrate_purchase(
                            conn.execute("SELECT * FROM marketplace_purchases WHERE purchase_id = ?", (purchase_id,)).fetchone()
                        )
                        saved_row["tx_id"] = tx_id

        if err_result is not None:
            return err_result
        gym_hearts = self.get_gym_heart_inventory(account_id)
        if replayed_purchase is not None:
            replayed_purchase["tx_id"] = replayed_tx_id
            return {
                "success": True,
                "idempotent_replay": True,
                "purchase": replayed_purchase,
                "receipt": self._build_receipt(replayed_purchase, replayed_tx_id, gym_hearts),
                "wallet": self.get_coin_wallet(account_id),
                "gym_hearts": gym_hearts,
            }
        return {
            "success": True,
            "purchase": saved_row,
            "receipt": self._build_receipt(saved_row, saved_tx_id, gym_hearts),
            "wallet": self.get_coin_wallet(account_id),
            "gym_hearts": gym_hearts,
        }

    def refund_purchase(
        self,
        *,
        purchase_id: str,
        idempotency_key: str,
        reason: str = "User requested unused package refund",
        account_id: str = "user_lok",
        device_id: str = "windows_lok_pc",
        actor_id: str = "user_lok",
    ) -> Dict[str, Any]:
        clean_idem = str(idempotency_key or "").strip()
        if not clean_idem:
            return {"success": False, "error": "idempotency_key is required"}

        cfg = self.get_settings(account_id)
        threshold = cfg["conversion_threshold_points"]
        current_points = self.compute_current_eligible_points_balance(account_id)
        entitlement = math.floor(max(0, current_points) / threshold)
        now_str = _iso()

        replayed_pkg = None
        updated_pkg = None
        err_result = None
        with self.db._connect() as conn:
            existing_tx = conn.execute(
                "SELECT * FROM coin_transactions WHERE account_id = ? AND idempotency_key = ?",
                (account_id, clean_idem),
            ).fetchone()
            row = conn.execute(
                "SELECT * FROM marketplace_purchases WHERE purchase_id = ? AND account_id = ?",
                (purchase_id, account_id),
            ).fetchone()
            if not row:
                err_result = {"success": False, "error": "Purchase not found"}
            elif existing_tx:
                replayed_pkg = self._hydrate_purchase(row)
            else:
                hydrated = self._hydrate_purchase(row)
                if hydrated.get("activation_mode") == "IMMEDIATE_INVENTORY" or hydrated.get("product_id") == "mkt_gym_heart_1":
                    err_result = {
                        "success": False,
                        "code": "REFUND_NOT_ELIGIBLE",
                        "error": "Immediate inventory Gym Mode Heart purchases are credited immediately and cannot be refunded.",
                    }
                elif hydrated["status"] not in ("PURCHASED", "ACTIVATION_PENDING") or hydrated["total_consumed_seconds"] > 0:
                    err_result = {
                        "success": False,
                        "code": "REFUND_NOT_ELIGIBLE",
                        "error": f"Cannot refund package in state {hydrated['status']} after usage started.",
                    }
                else:
                    refund_coins = int(hydrated["price_coins_paid"])
                    tx_id = f"coin_tx_{uuid.uuid4().hex[:12]}"
                    conn.execute(
                        """
                        UPDATE marketplace_purchases
                        SET status = 'REFUNDED', refunded_at = ?, updated_at = ?, version = version + 1
                        WHERE purchase_id = ?
                        """,
                        (now_str, now_str, purchase_id),
                    )
                    conn.execute(
                        """
                        INSERT INTO marketplace_purchase_events
                        (event_id, purchase_id, account_id, from_status, to_status, reason, device_id, created_at)
                        VALUES (?, ?, ?, ?, 'REFUND_PENDING', ?, ?, ?)
                        """,
                        (f"mkt_ev_{uuid.uuid4().hex[:12]}", purchase_id, account_id, hydrated["status"], reason, device_id, now_str),
                    )
                    conn.execute(
                        """
                        INSERT INTO marketplace_purchase_events
                        (event_id, purchase_id, account_id, from_status, to_status, reason, device_id, created_at)
                        VALUES (?, ?, ?, 'REFUND_PENDING', 'REFUNDED', ?, ?, ?)
                        """,
                        (f"mkt_ev_{uuid.uuid4().hex[:12]}", purchase_id, account_id, reason, device_id, now_str),
                    )
                    conn.execute(
                        """
                        INSERT INTO coin_transactions
                        (tx_id, account_id, tx_type, coins_delta, idempotency_key, reference_purchase_id,
                         description, eligible_points_snapshot, conversion_threshold_snapshot, entitlement_snapshot,
                         coin_debt_after, device_id, actor_id, created_at)
                        VALUES (?, ?, 'REFUND', ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?)
                        """,
                        (
                            tx_id,
                            account_id,
                            refund_coins,
                            clean_idem,
                            purchase_id,
                            f"Refunded {hydrated['product_name']} (+{refund_coins} Coins)",
                            current_points,
                            threshold,
                            entitlement,
                            device_id,
                            actor_id,
                            now_str,
                        ),
                    )
                    updated_pkg = self._hydrate_purchase(
                        conn.execute("SELECT * FROM marketplace_purchases WHERE purchase_id = ?", (purchase_id,)).fetchone()
                    )

        if err_result is not None:
            return err_result
        if replayed_pkg is not None:
            return {
                "success": True,
                "idempotent_replay": True,
                "purchase": replayed_pkg,
                "wallet": self.get_coin_wallet(account_id),
            }
        return {
            "success": True,
            "purchase": updated_pkg,
            "wallet": self.get_coin_wallet(account_id),
        }

    def cancel_purchase(self, purchase_id: str, reason: str = "User cancelled", account_id: str = "user_lok") -> Dict[str, Any]:
        return self.refund_purchase(
            purchase_id=purchase_id,
            idempotency_key=f"cancel_refund_{purchase_id}",
            reason=reason,
            account_id=account_id,
        )

    def _is_hard_restriction_active(self, account_id: str = "user_lok") -> Optional[str]:
        """Exam protection & Family Mode cannot be bypassed by Marketplace packages."""
        now_dt = _now_ist()
        now_ms = int(now_dt.timestamp() * 1000)
        today = now_dt.strftime("%Y-%m-%d")
        hhmm = now_dt.strftime("%H:%M")

        try:
            with self.db._connect() as conn:
                fam = conn.execute(
                    """
                    SELECT session_id FROM family_mode_sessions
                    WHERE account_id = ? AND status = 'ACTIVE' AND start_ms <= ? AND end_ms >= ?
                    LIMIT 1
                    """,
                    (account_id, now_ms, now_ms),
                ).fetchone()
                if fam:
                    return "FAMILY_MODE"
        except Exception:
            pass

        try:
            with self.db._connect() as conn:
                exam = conn.execute(
                    """
                    SELECT booking_id FROM exam_prebookings
                    WHERE exam_date = ? AND status IN ('EXAM_APPROVED', 'CONFIRMED', 'APPROVED', 'ACTIVE')
                      AND ((allocation_start_ms > 0 AND allocation_start_ms <= ? AND allocation_end_ms >= ?)
                           OR (official_start_time <= ? AND official_end_time >= ?))
                    LIMIT 1
                    """,
                    (today, now_ms, now_ms, hhmm, hhmm),
                ).fetchone()
                if exam:
                    return "EXAM_PROTECTION"
        except Exception:
            pass
        return None

    def _find_usable_purchase(
        self, conn: sqlite3.Connection, account_id: str, app_key: str
    ) -> Optional[Dict[str, Any]]:
        rows = conn.execute(
            """
            SELECT * FROM marketplace_purchases
            WHERE account_id = ?
              AND status IN ('ACTIVE', 'PAUSED', 'ACTIVATION_PENDING', 'PURCHASED')
              AND activation_mode != 'IMMEDIATE_INVENTORY'
            ORDER BY
              CASE status WHEN 'ACTIVE' THEN 0 WHEN 'PAUSED' THEN 1 ELSE 2 END,
              purchased_at ASC
            """,
            (account_id,),
        ).fetchall()
        for r in rows:
            h = self._hydrate_purchase(r)
            if app_key in h["app_scopes"] and int(h["remaining_seconds_by_app"].get(app_key, 0)) > 0:
                return h
        return None

    def evaluate_app_access(
        self,
        *,
        app_name: str,
        account_id: str = "user_lok",
        device_id: str = "windows_lok_pc",
        activate_on_use: bool = False,
        is_foreground: bool = False,
    ) -> Dict[str, Any]:
        """
        Checks whether an active or activation-pending Marketplace package grants access for app_name.
        Never activates timer unless activate_on_use=True AND is_foreground=True.
        Never bypasses active Exam Protection or Family Mode.
        """
        app_key = _normalize_app_key(app_name)
        if app_key not in ("YOUTUBE", "INSTAGRAM"):
            return {"allowed": False, "has_package": False, "reason": "Not a Marketplace-covered app"}

        blocker = self._is_hard_restriction_active(account_id)
        if blocker:
            return {
                "allowed": False,
                "has_package": False,
                "blocked_by": blocker,
                "reason": f"Marketplace packages cannot bypass active {blocker.replace('_', ' ').title()}.",
            }

        now_dt = _now_ist()
        now_str = _iso(now_dt)
        with self.db._connect() as conn:
            self.ensure_schema(conn)
            self._expire_stale_activation_windows(conn, account_id, now_dt)
            pkg = self._find_usable_purchase(conn, account_id, app_key)
            if not pkg:
                return {"allowed": False, "has_package": False, "reason": f"No active {app_key} Marketplace pass"}

            rem = int(pkg["remaining_seconds_by_app"].get(app_key, 0))
            lease_dev = pkg.get("active_lease_device_id") or ""
            last_tick_dt = _parse_iso(pkg.get("last_tick_at"))
            lease_fresh = bool(last_tick_dt and (now_dt - last_tick_dt).total_seconds() < 30.0)
            if pkg["status"] == "ACTIVE" and lease_dev and lease_dev != device_id and lease_fresh:
                return {
                    "allowed": False,
                    "has_package": True,
                    "purchase_id": pkg["purchase_id"],
                    "code": "DEVICE_LEASE_CONFLICT",
                    "reason": f"Marketplace pass is actively in use on device {lease_dev}.",
                }

            if activate_on_use and is_foreground and pkg["status"] != "ACTIVE":
                prev_status = pkg["status"]
                first_act = pkg.get("first_activated_at") or now_str
                lease_token = pkg.get("active_lease_token") or uuid.uuid4().hex[:16]
                conn.execute(
                    """
                    UPDATE marketplace_purchases
                    SET status = 'ACTIVE', active_app = ?, active_lease_device_id = ?,
                        active_lease_token = ?, last_tick_at = ?, first_activated_at = ?,
                        updated_at = ?, version = version + 1
                    WHERE purchase_id = ?
                    """,
                    (app_key, device_id, lease_token, now_str, first_act, now_str, pkg["purchase_id"]),
                )
                conn.execute(
                    """
                    INSERT INTO marketplace_purchase_events
                    (event_id, purchase_id, account_id, from_status, to_status, app_key, reason, device_id, created_at)
                    VALUES (?, ?, ?, ?, 'ACTIVE', ?, 'First-use / foreground activation', ?, ?)
                    """,
                    (f"mkt_ev_{uuid.uuid4().hex[:12]}", pkg["purchase_id"], account_id, prev_status, app_key, device_id, now_str),
                )
                row = conn.execute(
                    "SELECT * FROM marketplace_purchases WHERE purchase_id = ?", (pkg["purchase_id"],)
                ).fetchone()
                pkg = self._hydrate_purchase(row)

            return {
                "allowed": True,
                "has_package": True,
                "purchase": pkg,
                "purchase_id": pkg["purchase_id"],
                "product_name": pkg["product_name"],
                "status": pkg["status"],
                "app_key": app_key,
                "remaining_seconds": rem,
                "reason": f"Marketplace {pkg['product_name']} ({rem // 60}m {rem % 60}s left for {app_key})",
            }

    def tick_foreground_usage(
        self,
        *,
        app_name: Optional[str],
        elapsed_seconds: float,
        account_id: str = "user_lok",
        device_id: str = "windows_lok_pc",
        is_foreground: bool = True,
        idle_seconds: float = 0.0,
    ) -> Dict[str, Any]:
        """
        Called by Windows authoritative agent loop:
        - If app_name is foreground & user not idle (< 60s), activates/ticks the matching package.
        - Otherwise pauses any ACTIVE package for this device so timer never drains in background.
        """
        now_dt = _now_ist()
        now_str = _iso(now_dt)
        app_key = _normalize_app_key(app_name or "")
        is_valid_fg = is_foreground and idle_seconds < 60.0 and app_key in ("YOUTUBE", "INSTAGRAM")
        blocker = self._is_hard_restriction_active(account_id)

        if blocker or not is_valid_fg:
            paused = self.pause_active_packages(
                account_id=account_id,
                device_id=device_id,
                reason=f"Blocked by {blocker}" if blocker else "App closed / not foreground / idle",
            )
            return {"success": True, "action": "PAUSED", "paused_count": paused, "blocked_by": blocker}

        eval_res = self.evaluate_app_access(
            app_name=app_key,
            account_id=account_id,
            device_id=device_id,
            activate_on_use=True,
            is_foreground=True,
        )
        if not eval_res.get("allowed"):
            return {"success": True, "action": "BLOCKED", **eval_res}

        pkg = eval_res["purchase"]
        # Pause any OTHER active package on this device that does not match this purchase
        with self.db._connect() as conn:
            other_active = conn.execute(
                """
                SELECT purchase_id, status FROM marketplace_purchases
                WHERE account_id = ? AND status = 'ACTIVE' AND active_lease_device_id = ? AND purchase_id != ?
                """,
                (account_id, device_id, pkg["purchase_id"]),
            ).fetchall()
            for oa in other_active:
                conn.execute(
                    "UPDATE marketplace_purchases SET status = 'PAUSED', active_app = '', active_lease_device_id = '', updated_at = ?, version = version + 1 WHERE purchase_id = ?",
                    (now_str, oa["purchase_id"]),
                )

            delta_sec = max(0, int(round(elapsed_seconds)))
            rem_map = dict(pkg["remaining_seconds_by_app"])
            con_map = dict(pkg["consumed_seconds_by_app"])
            prev_rem = int(rem_map.get(app_key, 0))
            actual_used = min(prev_rem, delta_sec)
            new_rem = max(0, prev_rem - actual_used)
            rem_map[app_key] = new_rem
            con_map[app_key] = int(con_map.get(app_key, 0)) + actual_used

            all_zero = all(int(v) <= 0 for v in rem_map.values())
            new_status = "EXPIRED" if all_zero else ("PAUSED" if new_rem == 0 else "ACTIVE")
            exp_at = now_str if all_zero else ""

            conn.execute(
                """
                UPDATE marketplace_purchases
                SET status = ?, remaining_seconds_json = ?, consumed_seconds_json = ?,
                    active_app = ?, active_lease_device_id = ?, last_tick_at = ?,
                    expired_at = CASE WHEN ? <> '' THEN ? ELSE expired_at END,
                    updated_at = ?, version = version + 1
                WHERE purchase_id = ?
                """,
                (
                    new_status,
                    json.dumps(rem_map),
                    json.dumps(con_map),
                    "" if new_status != "ACTIVE" else app_key,
                    "" if new_status != "ACTIVE" else device_id,
                    now_str,
                    exp_at,
                    exp_at,
                    now_str,
                    pkg["purchase_id"],
                ),
            )
            if new_status != "ACTIVE":
                conn.execute(
                    """
                    INSERT INTO marketplace_purchase_events
                    (event_id, purchase_id, account_id, from_status, to_status, app_key, delta_seconds, reason, device_id, created_at)
                    VALUES (?, ?, ?, 'ACTIVE', ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        f"mkt_ev_{uuid.uuid4().hex[:12]}",
                        pkg["purchase_id"],
                        account_id,
                        new_status,
                        app_key,
                        actual_used,
                        f"{app_key} quota exhausted" if new_rem == 0 else "Usage ticked",
                        device_id,
                        now_str,
                    ),
                )
            updated_row = conn.execute(
                "SELECT * FROM marketplace_purchases WHERE purchase_id = ?", (pkg["purchase_id"],)
            ).fetchone()

        return {
            "success": True,
            "action": "TICKED",
            "app_key": app_key,
            "app_exhausted": (new_rem == 0),
            "remaining_seconds": new_rem,
            "purchase": self._hydrate_purchase(updated_row),
        }

    def pause_active_packages(
        self,
        *,
        account_id: str = "user_lok",
        device_id: Optional[str] = None,
        reason: str = "Paused when app closed or backgrounded",
    ) -> int:
        now_str = _iso()
        with self.db._connect() as conn:
            self.ensure_schema(conn)
            sql = "SELECT purchase_id, active_app, active_lease_device_id FROM marketplace_purchases WHERE account_id = ? AND status = 'ACTIVE'"
            params: List[Any] = [account_id]
            if device_id:
                sql += " AND active_lease_device_id = ?"
                params.append(device_id)
            rows = conn.execute(sql, tuple(params)).fetchall()
            for r in rows:
                conn.execute(
                    """
                    UPDATE marketplace_purchases
                    SET status = 'PAUSED', active_app = '', active_lease_device_id = '', updated_at = ?, version = version + 1
                    WHERE purchase_id = ?
                    """,
                    (now_str, r["purchase_id"]),
                )
                conn.execute(
                    """
                    INSERT INTO marketplace_purchase_events
                    (event_id, purchase_id, account_id, from_status, to_status, app_key, reason, device_id, created_at)
                    VALUES (?, ?, ?, 'ACTIVE', 'PAUSED', ?, ?, ?, ?)
                    """,
                    (
                        f"mkt_ev_{uuid.uuid4().hex[:12]}",
                        r["purchase_id"],
                        account_id,
                        r["active_app"] or "",
                        reason,
                        device_id or r["active_lease_device_id"] or "",
                        now_str,
                    ),
                )
            return len(rows)

    def reconcile_on_startup(self, account_id: str = "user_lok") -> int:
        """Restores consistent PAUSED state for any interrupted ACTIVE leases after crash/restart."""
        return self.pause_active_packages(
            account_id=account_id,
            device_id=None,
            reason="Recovered active package safely after Windows restart/crash",
        )
