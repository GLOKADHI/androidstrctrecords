"""Wall-clock window state stays separate from submission eligibility and credit."""
WAKEUP_WINDOW_START = "07:00"
WAKEUP_WINDOW_END_HOLIDAY = "09:00"
WAKEUP_WINDOW_END_COLLEGE = "11:00"
WAKEUP_WINDOW_END = WAKEUP_WINDOW_END_HOLIDAY
PRESERVED = {"SUBMITTED", "VALIDATING", "AI_PROVISIONAL", "VERIFIED", "COMPLETED", "REJECTED", "REJECTED_LATE", "MISSED", "CLOSED", "EXPIRED", "PENDING_SYNC", "SKIPPED", "EXCUSED", "CANCELLED"}


def wakeup_window_end_for_college(attends_college) -> str:
    """Return '11:00' for a college day, or '09:00' for a holiday / non-college day."""
    return WAKEUP_WINDOW_END_COLLEGE if bool(attends_college) else WAKEUP_WINDOW_END_HOLIDAY


def wakeup_window_end_display(window_end_hm: str) -> str:
    return "11:00 AM" if str(window_end_hm or "").startswith("11:") else "09:00 AM"


def _resolve_college_decision_from_conn(conn, date_str: str, account_id: str = "user_lok"):
    try:
        dec = conn.execute(
            "SELECT attends_college FROM daily_college_decisions WHERE date = ? AND account_id = ? LIMIT 1",
            (date_str, account_id),
        ).fetchone()
        if dec is not None:
            val = dec["attends_college"] if hasattr(dec, "keys") else dec[0]
            if val is not None:
                return bool(int(val))
    except Exception:
        pass
    try:
        dr = conn.execute(
            "SELECT attends_college FROM daily_records WHERE date = ? LIMIT 1",
            (date_str,),
        ).fetchone()
        if dr is not None:
            val = dr["attends_college"] if hasattr(dr, "keys") else dr[0]
            if val is not None and int(val) == 1:
                return True
    except Exception:
        pass
    return None


def resolve_wakeup_window_end(db, date_str: str, account_id: str = "user_lok", conn=None, default_attends_college=None) -> str:
    """Resolve wake-up verification cutoff ('11:00' when going to college, '09:00' when holiday)."""
    decision = None
    if date_str:
        if conn is not None:
            decision = _resolve_college_decision_from_conn(conn, date_str, account_id)
        elif db is not None:
            try:
                with db._connect() as c:
                    decision = _resolve_college_decision_from_conn(c, date_str, account_id)
            except Exception:
                decision = None
    if decision is not None:
        return wakeup_window_end_for_college(decision)
    if default_attends_college is not None:
        return wakeup_window_end_for_college(default_attends_college)
    return WAKEUP_WINDOW_END_HOLIDAY


def window_state(saved, now, opening, closing, eligible=True):
    if saved in PRESERVED:
        return saved
    if closing <= opening:
        return "INVALID_WINDOW"
    if now >= closing:
        return "MISSED" if eligible else "EXPIRED"
    return "OPEN" if now >= opening else "UPCOMING"
