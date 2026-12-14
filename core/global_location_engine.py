"""StrictRecords Global Location & Verified Places Verification Engine.

Single authoritative backend module shared across:
- Home / Manage Places (/api/places/*)
- Gym Mode activation & proof evaluation
- Travel prebooking, travel slots, & proof evaluation
- College / Office attendance claims
- Hydration policy (Diet & Health consumer only)
- Cross-device sync (APK, Windows EXE, Web Dashboard, Firestore)
"""
from __future__ import annotations

import json
import math
import os
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timezone
from typing import Any, Dict, Iterable, List, Optional
from zoneinfo import ZoneInfo

TZ_KOLKATA = ZoneInfo("Asia/Kolkata")
TZ_UTC = timezone.utc

CANONICAL_PLACE_CATEGORIES = ("COLLEGE", "OFFICE", "GYM", "HOME", "TRAVEL", "CUSTOM")
SUGGESTED_COLLEGE_NAME = "Sathyabama Institute of Science and Technology"

def _configured_max_gps_accuracy_meters() -> float:
    try:
        value = float(os.environ.get("STRICTRECORDS_MAX_GPS_ACCURACY_METERS", "500"))
        if math.isfinite(value) and 1.0 <= value <= 5000.0:
            return value
    except (TypeError, ValueError):
        pass
    return 500.0


MAX_USABLE_GPS_ACCURACY_METERS = _configured_max_gps_accuracy_meters()

STATUS_VERIFIED = "VERIFIED"
STATUS_LOCATION_REQUIRED = "LOCATION_REQUIRED"
STATUS_SAVED_OFFLINE = "SAVED_OFFLINE"
STATUS_AWAITING_SYNC = "AWAITING_SYNC"
STATUS_GPS_UNAVAILABLE = "GPS_UNAVAILABLE"
STATUS_OUTSIDE_GEOFENCE = "OUTSIDE_REGISTERED_GEOFENCE"
STATUS_NEEDS_REVIEW = "NEEDS_REVIEW"
STATUS_PLACE_NAME_RESOLVED = "PLACE_NAME_RESOLVED"
STATUS_GPS_ACCURACY_INSUFFICIENT = "GPS_ACCURACY_INSUFFICIENT"
STATUS_GEOFENCE_BOUNDARY_UNCERTAIN = "GEOFENCE_BOUNDARY_UNCERTAIN"


def classify_geofence_confidence(distance_meters: float, accuracy_meters: Optional[float], radius_meters: float) -> str:
    """Classifies a point only when its entire reported accuracy circle is inside or outside."""
    if (
        not math.isfinite(distance_meters)
        or not math.isfinite(radius_meters)
        or radius_meters <= 0.0
        or accuracy_meters is None
        or not math.isfinite(accuracy_meters)
        or accuracy_meters < 0.0
    ):
        return "UNCERTAIN"
    if distance_meters + accuracy_meters <= radius_meters:
        return "INSIDE"
    if distance_meters - accuracy_meters > radius_meters:
        return "OUTSIDE"
    return "UNCERTAIN"


def search_places(
    query: str,
    *,
    db: Any = None,
    account_id: str = "user_lok",
    limit: int = 8,
    allow_remote: bool = True,
    lat_bias: Optional[float] = None,
    lon_bias: Optional[float] = None,
    viewbox: str = "",
) -> Dict[str, Any]:
    """Resolves a typed place/campus query or map-area search via cached places + OpenStreetMap Nominatim.

    Returned coordinates are strictly reference campus/pin metadata and NEVER substitute for live device GPS.
    """
    trimmed = str(query or "").strip()
    if len(trimmed) < 2 and (lat_bias is None or lon_bias is None):
        return {"success": True, "query": trimmed, "validation_state": "PLACE_NAME_RESOLVED", "candidates": []}

    candidates: List[Dict[str, Any]] = []
    seen = set()

    def _add(item: Dict[str, Any]) -> None:
        key = (str(item.get("place_name") or "").lower()[:32], round(float(item.get("latitude") or 0.0), 4), round(float(item.get("longitude") or 0.0), 4))
        if key not in seen:
            seen.add(key)
            candidates.append(item)

    if db is not None and hasattr(db, "list_verified_places") and trimmed:
        ql = trimmed.lower()
        for pl in (db.list_verified_places(account_id=account_id, active_only=True).get("places") or []):
            pname = str(pl.get("place_name") or "")
            paddr = str(pl.get("address") or "")
            if ql in pname.lower() or ql in paddr.lower():
                _add({
                    "place_id": pl.get("place_id", ""),
                    "external_place_id": pl.get("external_place_id", ""),
                    "place_name": pname,
                    "address": paddr,
                    "category": pl.get("category", "COLLEGE"),
                    "latitude": float(pl.get("latitude") or 0.0),
                    "longitude": float(pl.get("longitude") or 0.0),
                    "source": "cached",
                    "reference_only": True,
                })

    if allow_remote:
        try:
            eff_q = trimmed or (f"{lat_bias:.5f},{lon_bias:.5f}" if (lat_bias is not None and lon_bias is not None) else "")
            vb_param = ""
            if viewbox:
                vb_param = f"&viewbox={urllib.parse.quote(viewbox)}&bounded=0"
            elif lat_bias is not None and lon_bias is not None:
                d = 0.06
                vb_param = f"&viewbox={lon_bias - d:.5f},{lat_bias + d:.5f},{lon_bias + d:.5f},{lat_bias - d:.5f}&bounded=0"
            url = (
                "https://nominatim.openstreetmap.org/search?format=jsonv2&addressdetails=1"
                f"&limit={int(max(1, min(limit, 12)))}&q={urllib.parse.quote(eff_q)}{vb_param}"
            )
            req = urllib.request.Request(
                url,
                headers={"User-Agent": "StrictRecords-Backend/1.1", "Accept": "application/json"},
            )
            with urllib.request.urlopen(req, timeout=5.5) as resp:
                rows = json.loads(resp.read().decode("utf-8", errors="replace") or "[]")
            if isinstance(rows, list):
                for row in rows:
                    if not isinstance(row, dict):
                        continue
                    disp = str(row.get("display_name") or "").strip()
                    short = str(row.get("name") or "").strip() or disp.split(",")[0].strip()
                    if not short or row.get("lat") is None or row.get("lon") is None:
                        continue
                    ext_id = f"osm_{row.get('osm_type', 'node')}_{row.get('osm_id') or row.get('place_id') or ''}".strip("_")
                    low = disp.lower()
                    cat_guess = (
                        "COLLEGE" if any(k in low for k in ("university", "college", "institute", "school", "campus"))
                        else ("GYM" if any(k in low for k in ("gym", "fitness", "sports", "workout"))
                              else ("OFFICE" if any(k in low for k in ("office", "tech park", "it park", "corporate")) else "CUSTOM"))
                    )
                    _add({
                        "place_id": "",
                        "external_place_id": ext_id,
                        "place_name": short,
                        "address": disp,
                        "category": cat_guess,
                        "latitude": float(row["lat"]),
                        "longitude": float(row["lon"]),
                        "source": "nominatim",
                        "reference_only": True,
                    })
        except Exception:
            pass

    return {
        "success": True,
        "query": trimmed,
        "validation_state": STATUS_PLACE_NAME_RESOLVED if candidates else STATUS_SAVED_OFFLINE,
        "candidates": candidates,
        "gps_proof_required": True,
    }


def normalize_place_category(category: Optional[str]) -> str:
    raw = str(category or "").strip().upper()
    if raw in ("OTHER", "CUSTOM_LOCATION", "CUSTOM LOCATION"):
        return "CUSTOM"
    if raw in ("TRAVEL_DESTINATION", "TRAVEL DESTINATION"):
        return "TRAVEL"
    if raw in CANONICAL_PLACE_CATEGORIES:
        return raw
    return raw


def parse_timestamp_utc(raw: Optional[str]) -> Optional[datetime]:
    txt = str(raw or "").strip()
    if not txt:
        return None
    normalized = txt.replace("Z", "+00:00")
    try:
        dt = datetime.fromisoformat(normalized)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=TZ_KOLKATA)
        return dt.astimezone(TZ_UTC)
    except ValueError:
        pass
    for fmt in ("%Y-%m-%d %H:%M:%S", "%Y-%m-%d %H:%M"):
        try:
            dt = datetime.strptime(txt, fmt).replace(tzinfo=TZ_KOLKATA)
            return dt.astimezone(TZ_UTC)
        except ValueError:
            continue
    return None


def format_utc_and_ist(raw: Optional[str] = None) -> Dict[str, str]:
    dt_utc = parse_timestamp_utc(raw) or datetime.now(TZ_UTC)
    dt_ist = dt_utc.astimezone(TZ_KOLKATA)
    return {
        "utc_iso": dt_utc.isoformat(),
        "ist_iso": dt_ist.isoformat(),
        "ist_display": dt_ist.strftime("%d %b %Y, %I:%M %p IST").lstrip("0"),
    }


def haversine_meters(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    earth_radius = 6_371_000.0
    phi1 = math.radians(lat1)
    phi2 = math.radians(lat2)
    d_phi = math.radians(lat2 - lat1)
    d_lam = math.radians(lon2 - lon1)
    a = (
        math.sin(d_phi / 2.0) ** 2
        + math.cos(phi1) * math.cos(phi2) * (math.sin(d_lam / 2.0) ** 2)
    )
    return earth_radius * 2.0 * math.atan2(math.sqrt(a), math.sqrt(1.0 - a))


def enrich_place_record(row: Dict[str, Any]) -> Dict[str, Any]:
    out = dict(row)
    out["category"] = normalize_place_category(out.get("category"))
    out["address"] = str(out.get("address") or "")
    out["notes"] = str(out.get("notes") or "")
    out["confirmation_status"] = str(out.get("confirmation_status") or "CONFIRMED").upper()
    out["version"] = int(out.get("version") or 1)
    out["external_place_id"] = str(out.get("external_place_id") or "")
    conf_fmt = format_utc_and_ist(out.get("confirmed_at_utc") or out.get("confirmed_at"))
    out["confirmed_at_utc"] = str(out.get("confirmed_at_utc") or conf_fmt["utc_iso"])
    out["confirmed_at_ist"] = conf_fmt["ist_display"]
    last_raw = out.get("last_verified_at_utc") or out.get("last_verified_at")
    if last_raw:
        last_fmt = format_utc_and_ist(last_raw)
        out["last_verified_at_utc"] = str(out.get("last_verified_at_utc") or last_fmt["utc_iso"])
        out["last_verified_at_ist"] = last_fmt["ist_display"]
    else:
        out["last_verified_at_utc"] = ""
        out["last_verified_at_ist"] = "Not yet verified"
    return out


def extract_gps_from_payload(payload: Optional[Dict[str, Any]]) -> Dict[str, Any]:
    """Reads real GPS fix metadata from any activity payload without inventing coordinates."""
    p = payload if isinstance(payload, dict) else {}
    gps_sub = p.get("gps") if isinstance(p.get("gps"), dict) else {}
    loc_ctx = p.get("location_context") if isinstance(p.get("location_context"), dict) else {}
    loc_fix = p.get("location_fix") if isinstance(p.get("location_fix"), dict) else {}
    merged = {**gps_sub, **loc_ctx, **loc_fix}
    lat = merged.get("latitude", p.get("latitude"))
    lon = merged.get("longitude", p.get("longitude"))
    acc = merged.get("accuracy_meters", merged.get("accuracy", p.get("accuracy_meters", p.get("accuracy"))))
    provider = str(merged.get("provider") or p.get("provider") or p.get("location_provider") or "").strip()
    cap_ts = str(
        merged.get("captured_at_utc")
        or merged.get("captured_at")
        or merged.get("timestamp")
        or p.get("captured_at_utc")
        or p.get("captured_at")
        or p.get("location_captured_at")
        or p.get("timestamp")
        or ""
    ).strip()
    perm_denied = bool(merged.get("permission_denied", p.get("permission_denied", False)))
    place_id = str(
        merged.get("verified_place_id")
        or merged.get("place_id")
        or p.get("verified_place_id")
        or p.get("gym_place_id")
        or p.get("destination_place_id")
        or p.get("place_id")
        or ""
    ).strip()
    f_lat: Optional[float] = None
    f_lon: Optional[float] = None
    f_acc: Optional[float] = None
    try:
        if lat is not None and lon is not None:
            f_lat = float(lat)
            f_lon = float(lon)
            if not (-90.0 <= f_lat <= 90.0 and -180.0 <= f_lon <= 180.0):
                f_lat, f_lon = None, None
    except (TypeError, ValueError):
        f_lat, f_lon = None, None
    try:
        if acc is not None:
            f_acc = float(acc)
    except (TypeError, ValueError):
        f_acc = None
    is_mock = bool(
        merged.get("is_mock")
        or merged.get("is_mock_location")
        or merged.get("mocked")
        or merged.get("from_mock_provider")
        or p.get("is_mock")
        or p.get("is_mock_location")
    )
    return {
        "place_id": place_id,
        "latitude": f_lat,
        "longitude": f_lon,
        "accuracy_meters": f_acc,
        "provider": provider,
        "captured_at": cap_ts,
        "permission_denied": perm_denied,
        "is_mock": is_mock,
        "user_confirmed": bool(merged.get("location_confirmed", p.get("location_confirmed", False))),
        "gps_unavailable": bool(merged.get("gps_unavailable", False)) or (f_lat is None or f_lon is None),
    }


def evaluate_location_for_activity(
    db: Any,
    *,
    account_id: str = "user_lok",
    activity_type: str,
    selected_place_id: str = "",
    expected_categories: Optional[Iterable[str]] = None,
    gps_fix: Optional[Dict[str, Any]] = None,
    require_location: bool = True,
    device_id: str = "android_phone",
    activity_id: str = "",
    submission_id: str = "",
    record_event: bool = False,
    check_freshness: bool = False,
    max_fix_age_seconds: float = 180.0,
) -> Dict[str, Any]:
    """Validates coordinates & registered place confirmation against the global registry."""
    places_res = db.list_verified_places(account_id=account_id, active_only=True)
    all_places = [enrich_place_record(pl) for pl in (places_res.get("places") or [])]

    norm_expected = [normalize_place_category(c) for c in (expected_categories or []) if normalize_place_category(c)]
    fix = extract_gps_from_payload(gps_fix)
    target_pid = (selected_place_id or fix.get("place_id") or "").strip()

    selected_place: Optional[Dict[str, Any]] = None
    if target_pid:
        selected_place = next((pl for pl in all_places if pl.get("place_id") == target_pid), None)

    candidates = (
        [selected_place]
        if selected_place is not None
        else ([pl for pl in all_places if pl.get("category") in norm_expected] if norm_expected else all_places)
    )

    missing_reasons: List[str] = []
    if target_pid and selected_place is None:
        missing_reasons.append(f"Selected registered place '{target_pid}' was not found or is inactive.")
    elif not candidates:
        cat_label = "/".join(norm_expected) if norm_expected else "activity"
        missing_reasons.append(f"No confirmed {cat_label} place is registered in Manage Places.")

    if selected_place is not None and selected_place.get("confirmation_status") != "CONFIRMED":
        missing_reasons.append(
            f"Place '{selected_place.get('place_name')}' has not had its GPS coordinates confirmed yet."
        )

    lat = fix["latitude"]
    lon = fix["longitude"]
    acc = fix["accuracy_meters"]
    perm_denied = bool(fix["permission_denied"])

    if perm_denied:
        missing_reasons.append("Location permission was denied on device.")
    elif lat is None or lon is None:
        missing_reasons.append("Real GPS coordinates / fix are missing or unavailable.")

    if missing_reasons:
        status = STATUS_LOCATION_REQUIRED if require_location else STATUS_GPS_UNAVAILABLE
        gps_state = STATUS_GPS_UNAVAILABLE if (perm_denied or lat is None or lon is None) else STATUS_LOCATION_REQUIRED
        result = {
            "status": status,
            "gps_status": gps_state,
            "verified": False,
            "approved": False,
            "points_allowed": False,
            "requires_location_confirmation": True,
            "missing_reasons": missing_reasons,
            "explanation": " ".join(missing_reasons)
            + " Original evidence is preserved without awarding points until location verification completes.",
            "matched_place": selected_place,
            "place_id": selected_place.get("place_id", target_pid) if selected_place else target_pid,
            "place_name": selected_place.get("place_name", "") if selected_place else "",
            "place_category": selected_place.get("category", "") if selected_place else "",
            "distance_meters": None,
            "accuracy_meters": acc,
            "latitude": lat,
            "longitude": lon,
            "provider": fix["provider"],
            "captured_at": fix["captured_at"],
        }
        if record_event and hasattr(db, "record_location_verification_event"):
            db.record_location_verification_event(
                account_id=account_id,
                place_id=result["place_id"],
                activity_type=activity_type,
                activity_id=activity_id,
                submission_id=submission_id,
                device_id=device_id,
                status=result["status"],
                latitude=lat,
                longitude=lon,
                accuracy_meters=acc,
                provider=fix["provider"],
                distance_meters=None,
                details=result,
            )
        return result

    if fix.get("is_mock"):
        result = {
            "status": STATUS_NEEDS_REVIEW,
            "reason": "MOCK_LOCATION_REJECTED",
            "gps_status": "MOCK_LOCATION_REJECTED",
            "validation_state": "MOCK_LOCATION_REJECTED",
            "ui_status": "LOCATION MISMATCH",
            "verified": False,
            "approved": False,
            "points_allowed": False,
            "requires_location_confirmation": False,
            "is_mock": True,
            "missing_reasons": ["Mock or simulated location provider detected."],
            "explanation": "MOCK_LOCATION_REJECTED: Simulated/mocked GPS coordinates cannot be accepted as physical location evidence.",
            "matched_place": selected_place,
            "place_id": selected_place.get("place_id", "") if selected_place else "",
            "place_version": int(selected_place.get("version") or 1) if selected_place else 1,
            "place_name": selected_place.get("place_name", "") if selected_place else "",
            "place_category": selected_place.get("category", "") if selected_place else "",
            "distance_meters": None,
            "accuracy_meters": acc,
            "latitude": lat,
            "longitude": lon,
            "provider": fix["provider"],
            "captured_at": fix["captured_at"],
        }
        if record_event and hasattr(db, "record_location_verification_event"):
            db.record_location_verification_event(
                account_id=account_id,
                place_id=result["place_id"],
                activity_type=activity_type,
                activity_id=activity_id,
                submission_id=submission_id,
                device_id=device_id,
                status="MOCK_LOCATION_REJECTED",
                latitude=lat,
                longitude=lon,
                accuracy_meters=acc,
                provider=fix["provider"],
                distance_meters=None,
                details=result,
            )
        return result

    if check_freshness and fix["captured_at"]:
        cap_dt = parse_timestamp_utc(fix["captured_at"])
        if cap_dt is not None:
            age_s = (datetime.now(TZ_UTC) - cap_dt).total_seconds()
            if age_s > max_fix_age_seconds or age_s < -60.0:
                stale_msg = f"GPS timestamp is stale ({int(abs(age_s))}s old; max {int(max_fix_age_seconds)}s)."
                result = {
                    "status": STATUS_NEEDS_REVIEW,
                    "reason": "STALE_GPS_FIX",
                    "gps_status": "STALE_GPS_FIX",
                    "validation_state": STATUS_GPS_ACCURACY_INSUFFICIENT,
                    "ui_status": "ACCURACY INSUFFICIENT",
                    "verified": False,
                    "approved": False,
                    "points_allowed": False,
                    "requires_location_confirmation": False,
                    "missing_reasons": [stale_msg],
                    "explanation": f"STALE_GPS_FIX: {stale_msg} Request a fresh GPS fix.",
                    "matched_place": selected_place,
                    "place_id": selected_place.get("place_id", "") if selected_place else "",
                    "place_version": int(selected_place.get("version") or 1) if selected_place else 1,
                    "place_name": selected_place.get("place_name", "") if selected_place else "",
                    "place_category": selected_place.get("category", "") if selected_place else "",
                    "distance_meters": None,
                    "accuracy_meters": acc,
                    "latitude": lat,
                    "longitude": lon,
                    "provider": fix["provider"],
                    "captured_at": fix["captured_at"],
                }
                return result

    if acc is None or acc < 0 or acc > MAX_USABLE_GPS_ACCURACY_METERS:
        acc_msg = (
            "Reported GPS accuracy is missing."
            if acc is None or acc < 0
            else f"Reported GPS accuracy (±{acc:.0f}m) exceeds {int(MAX_USABLE_GPS_ACCURACY_METERS)}m verification limit."
        )
        result = {
            "status": STATUS_NEEDS_REVIEW,
            "gps_status": STATUS_GPS_ACCURACY_INSUFFICIENT,
            "validation_state": STATUS_GPS_ACCURACY_INSUFFICIENT,
            "ui_status": "ACCURACY INSUFFICIENT",
            "verified": False,
            "approved": False,
            "points_allowed": False,
            "requires_location_confirmation": False,
            "missing_reasons": [acc_msg],
            "explanation": f"GPS_ACCURACY_INSUFFICIENT: {acc_msg} Flagged NEEDS_REVIEW without rejecting original evidence.",
            "matched_place": selected_place,
            "place_id": selected_place.get("place_id", "") if selected_place else "",
            "place_name": selected_place.get("place_name", "") if selected_place else "",
            "place_category": selected_place.get("category", "") if selected_place else "",
            "distance_meters": None,
            "accuracy_meters": acc,
            "latitude": lat,
            "longitude": lon,
            "provider": fix["provider"],
            "captured_at": fix["captured_at"],
        }
        if record_event and hasattr(db, "record_location_verification_event"):
            db.record_location_verification_event(
                account_id=account_id,
                place_id=result["place_id"],
                activity_type=activity_type,
                activity_id=activity_id,
                submission_id=submission_id,
                device_id=device_id,
                status=result["status"],
                latitude=lat,
                longitude=lon,
                accuracy_meters=acc,
                provider=fix["provider"],
                distance_meters=None,
                details=result,
            )
        return result

    matched_place: Optional[Dict[str, Any]] = None
    matched_dist: Optional[float] = None
    nearest_place: Optional[Dict[str, Any]] = None
    nearest_dist: Optional[float] = None
    uncertain_place: Optional[Dict[str, Any]] = None
    uncertain_dist: Optional[float] = None

    for pl in candidates:
        if pl is None:
            continue
        dist = haversine_meters(float(lat), float(lon), float(pl["latitude"]), float(pl["longitude"]))
        if nearest_dist is None or dist < nearest_dist:
            nearest_dist = dist
            nearest_place = pl
        rad = float(pl.get("geofence_radius_meters") or 350.0)
        confidence = classify_geofence_confidence(dist, acc, rad)
        if confidence == "INSIDE" and (matched_dist is None or dist < matched_dist):
            matched_place = pl
            matched_dist = dist
        elif confidence == "UNCERTAIN" and (uncertain_dist is None or dist < uncertain_dist):
            uncertain_place = pl
            uncertain_dist = dist

    now_fmt = format_utc_and_ist()
    if matched_place is not None and matched_dist is not None:
        if hasattr(db, "touch_verified_place"):
            try:
                db.touch_verified_place(matched_place["place_id"], now_fmt["utc_iso"], acc)
            except Exception:
                pass
        result = {
            "status": STATUS_VERIFIED,
            "gps_status": STATUS_VERIFIED,
            "validation_state": "LOCATION_MATCHED",
            "ui_status": "LOCATION MATCHED",
            "verified": True,
            "approved": True,
            "points_allowed": True,
            "requires_location_confirmation": False,
            "missing_reasons": [],
            "explanation": (
                f"Verified at {matched_place['place_name']} ({matched_place['category']}, "
                f"{matched_dist:.0f}m within {int(matched_place.get('geofence_radius_meters') or 150)}m radius)."
            ),
            "matched_place": matched_place,
            "place_id": matched_place["place_id"],
            "place_version": int(matched_place.get("version") or 1),
            "place_name": matched_place["place_name"],
            "place_category": matched_place["category"],
            "distance_meters": round(matched_dist, 1),
            "distance_lower_bound_meters": round(max(0.0, matched_dist - float(acc or 0.0)), 1),
            "distance_upper_bound_meters": round(matched_dist + float(acc or 0.0), 1),
            "geofence_radius_meters": float(matched_place.get("geofence_radius_meters") or 150),
            "accuracy_meters": acc,
            "latitude": lat,
            "longitude": lon,
            "provider": fix["provider"],
            "captured_at": fix["captured_at"] or now_fmt["utc_iso"],
            "verified_at_utc": now_fmt["utc_iso"],
            "verified_at_ist": now_fmt["ist_display"],
        }
    elif uncertain_place is not None and uncertain_dist is not None:
        ref_pl = uncertain_place
        ref_rad = float(ref_pl.get("geofence_radius_meters") or 150)
        accuracy = float(acc or 0.0)
        lower = max(0.0, uncertain_dist - accuracy)
        upper = uncertain_dist + accuracy
        message = (
            f"GPS accuracy overlaps the {ref_pl.get('place_name', 'registered place')} geofence "
            f"({uncertain_dist:.0f}m ± {accuracy:.0f}m; radius {ref_rad:.0f}m). "
            "Evidence is retained, but location approval and points are withheld until a clearer fix is available."
        )
        result = {
            "status": STATUS_NEEDS_REVIEW,
            "gps_status": STATUS_GEOFENCE_BOUNDARY_UNCERTAIN,
            "validation_state": STATUS_GEOFENCE_BOUNDARY_UNCERTAIN,
            "ui_status": "GEOFENCE UNCERTAIN",
            "verified": False,
            "approved": False,
            "points_allowed": False,
            "requires_location_confirmation": True,
            "missing_reasons": [message],
            "explanation": message,
            "matched_place": ref_pl,
            "place_id": ref_pl.get("place_id", target_pid),
            "place_version": int(ref_pl.get("version") or 1),
            "place_name": ref_pl.get("place_name", ""),
            "place_category": ref_pl.get("category", ""),
            "distance_meters": round(uncertain_dist, 1),
            "distance_lower_bound_meters": round(lower, 1),
            "distance_upper_bound_meters": round(upper, 1),
            "geofence_radius_meters": ref_rad,
            "accuracy_meters": acc,
            "latitude": lat,
            "longitude": lon,
            "provider": fix["provider"],
            "captured_at": fix["captured_at"] or now_fmt["utc_iso"],
        }
    else:
        ref_pl = selected_place or nearest_place
        ref_name = ref_pl.get("place_name", "registered place") if ref_pl else "registered place"
        ref_rad = int(ref_pl.get("geofence_radius_meters") or 150) if ref_pl else 150
        dist_val = round(nearest_dist, 1) if nearest_dist is not None else None
        result = {
            "status": STATUS_OUTSIDE_GEOFENCE,
            "gps_status": STATUS_OUTSIDE_GEOFENCE,
            "validation_state": "LOCATION_OUTSIDE_GEOFENCE",
            "ui_status": "LOCATION MISMATCH",
            "verified": False,
            "approved": False,
            "points_allowed": False,
            "requires_location_confirmation": False,
            "missing_reasons": [
                f"Coordinates are ~{dist_val:.0f}m away from '{ref_name}' (allowed radius {ref_rad}m)."
                if dist_val is not None
                else f"Coordinates fall outside '{ref_name}' geofence."
            ],
            "explanation": (
                f"Outside registered geofence for {ref_name} ({dist_val:.0f}m > {ref_rad}m)."
                if dist_val is not None
                else f"Outside registered geofence for {ref_name}."
            ),
            "matched_place": ref_pl,
            "place_id": ref_pl.get("place_id", "") if ref_pl else "",
            "place_version": int(ref_pl.get("version") or 1) if ref_pl else 1,
            "place_name": ref_pl.get("place_name", "") if ref_pl else "",
            "place_category": ref_pl.get("category", "") if ref_pl else "",
            "distance_meters": dist_val,
            "accuracy_meters": acc,
            "latitude": lat,
            "longitude": lon,
            "provider": fix["provider"],
            "captured_at": fix["captured_at"] or now_fmt["utc_iso"],
        }

    if record_event and hasattr(db, "record_location_verification_event"):
        db.record_location_verification_event(
            account_id=account_id,
            place_id=result["place_id"],
            activity_type=activity_type,
            activity_id=activity_id,
            submission_id=submission_id,
            device_id=device_id,
            status=result["status"],
            latitude=lat,
            longitude=lon,
            accuracy_meters=acc,
            provider=fix["provider"],
            distance_meters=result["distance_meters"],
            details=result,
        )
    return result


def verify_location_evidence_with_gemma(
    db: Any,
    *,
    account_id: str = "user_lok",
    user_id: str = "user_lok",
    device_id: str = "android_phone",
    evidence_id: str = "",
    activity_type: str = "COLLEGE",
    activity_id: str = "",
    selected_place_id: str = "",
    gps_fix: Optional[Dict[str, Any]] = None,
    image_bytes: Optional[bytes] = None,
    image_sha256: str = "",
    user_note: str = "",
    offline_gemma_result: Optional[Dict[str, Any]] = None,
    place_snapshot_override: Optional[Dict[str, Any]] = None,
    check_freshness: bool = False,
) -> Dict[str, Any]:
    """Combines deterministic GPS/geofence verification with supplementary Gemma vision validation.

    Non-negotiable invariant:
    - Gemma NEVER claims a photo proves exact GPS coordinates and NEVER overrides a failed GPS check.
    - If Gemma is unavailable, preserves evidence as PENDING_MODEL without faking approval.
    - Immutable place_snapshot & place_version are stored so later place edits never rewrite history.
    """
    import hashlib

    ev_id = (evidence_id or "").strip() or f"loc_ev_{uuid.uuid4().hex[:14]}"
    act_cat = normalize_place_category(activity_type) if activity_type else "GENERAL"
    expected_cats = [act_cat] if act_cat in CANONICAL_PLACE_CATEGORIES else None

    if not image_bytes or len(image_bytes) < 64:
        return {
            "success": False,
            "error": "A freshly captured location photograph is required.",
            "code": "PHOTO_REQUIRED",
        }
    calc_sha = hashlib.sha256(image_bytes).hexdigest()
    if image_sha256 and image_sha256.strip().lower() != calc_sha.lower():
        return {
            "success": False,
            "error": "Image SHA-256 checksum mismatch during upload.",
            "code": "CHECKSUM_MISMATCH",
        }

    gps_eval = evaluate_location_for_activity(
        db,
        account_id=account_id,
        activity_type=activity_type or "GENERAL",
        selected_place_id=selected_place_id,
        expected_categories=expected_cats,
        gps_fix=gps_fix,
        require_location=True,
        device_id=device_id,
        activity_id=activity_id,
        submission_id=ev_id,
        record_event=True,
        check_freshness=check_freshness,
    )

    ref_place = place_snapshot_override if isinstance(place_snapshot_override, dict) and place_snapshot_override.get("place_id") else (gps_eval.get("matched_place") or {})
    place_ver = int(ref_place.get("version") or gps_eval.get("place_version") or 1)
    frozen_place_snapshot = {
        "place_id": str(ref_place.get("place_id") or gps_eval.get("place_id") or selected_place_id or ""),
        "place_name": str(ref_place.get("place_name") or gps_eval.get("place_name") or ""),
        "address": str(ref_place.get("address") or ""),
        "category": str(ref_place.get("category") or gps_eval.get("place_category") or act_cat),
        "latitude": ref_place.get("latitude"),
        "longitude": ref_place.get("longitude"),
        "geofence_radius_meters": ref_place.get("geofence_radius_meters"),
        "version": place_ver,
    }

    # Supplementary Gemma vision analysis
    gemma_out: Dict[str, Any] = {"verdict": "PENDING_MODEL", "model": "", "explanation": "Gemma model pending."}
    if isinstance(offline_gemma_result, dict) and str(offline_gemma_result.get("verdict") or "").upper() in (
        "APPROVED", "REJECTED", "NEEDS_RETRY", "NEEDS_REVIEW"
    ):
        gemma_out = dict(offline_gemma_result)
        gemma_out["verdict"] = str(offline_gemma_result["verdict"]).upper()
    else:
        try:
            from core.lmstudio_validator import LMStudioValidator
            from core.service_health_matrix import _model_supports_vision

            validator = LMStudioValidator()
            probe = validator.probe()
            model_name = str(probe.get("model_name") or "")
            if not probe.get("ok"):
                gemma_out = {
                    "verdict": "PENDING_MODEL",
                    "status": "VISION_MODEL_OFFLINE",
                    "model": model_name,
                    "explanation": "Local Gemma server is offline; original photo and GPS evidence preserved as PENDING_MODEL.",
                }
            elif not _model_supports_vision(model_name, probe):
                gemma_out = {
                    "verdict": "PENDING_MODEL",
                    "status": "MODEL_NO_VISION",
                    "model": model_name,
                    "explanation": f"Configured model ({model_name}) does not accept image input; evidence preserved as PENDING_MODEL.",
                }
            else:
                schema = {
                    "type": "object",
                    "additionalProperties": False,
                    "properties": {
                        "verdict": {"type": "string", "enum": ["APPROVED", "REJECTED", "NEEDS_RETRY", "NEEDS_REVIEW"]},
                        "activity_consistent": {"type": "boolean"},
                        "surroundings_contextual_support": {"type": "boolean"},
                        "metadata_time_consistent": {"type": "boolean"},
                        "confidence": {"type": "number"},
                        "explanation": {"type": "string"},
                    },
                    "required": [
                        "verdict",
                        "activity_consistent",
                        "surroundings_contextual_support",
                        "metadata_time_consistent",
                        "confidence",
                        "explanation",
                    ],
                }
                prompt = (
                    "You are StrictRecords Supplementary Location & Activity Evidence Validator. "
                    "Never claim a photograph proves exact GPS coordinates — deterministic GPS geofence is checked separately.\n"
                    f"Activity Type: {activity_type}\n"
                    f"Registered Place: {frozen_place_snapshot['place_name']} ({frozen_place_snapshot['address'] or 'no street address'})\n"
                    f"Registered Coords & Radius: ({frozen_place_snapshot['latitude']}, {frozen_place_snapshot['longitude']}), {frozen_place_snapshot['geofence_radius_meters']}m\n"
                    f"Actual Device GPS: ({gps_eval.get('latitude')}, {gps_eval.get('longitude')}), distance={gps_eval.get('distance_meters')}m, "
                    f"accuracy=±{gps_eval.get('accuracy_meters')}m, timestamp={gps_eval.get('captured_at')}\n"
                    f"Deterministic Geofence Match: {gps_eval.get('verified')} ({gps_eval.get('validation_state')})\n"
                    f"Evidence ID: {ev_id} · User Note: {user_note or 'None'}\n"
                    "Assess whether the visible surroundings and photo quality support the claimed activity/place context, "
                    "or if blurry/black/unrelated (NEEDS_RETRY / REJECTED) or ambiguous (NEEDS_REVIEW)."
                )
                parsed = validator.infer_json(
                    prompt=prompt,
                    images=[image_bytes],
                    schema=schema,
                    schema_name="location_evidence_validation",
                    timeout=45,
                )
                if isinstance(parsed, dict) and str(parsed.get("verdict") or "").upper() in (
                    "APPROVED", "REJECTED", "NEEDS_RETRY", "NEEDS_REVIEW"
                ):
                    gemma_out = {
                        "verdict": str(parsed["verdict"]).upper(),
                        "activity_consistent": bool(parsed.get("activity_consistent")),
                        "surroundings_contextual_support": bool(parsed.get("surroundings_contextual_support")),
                        "metadata_time_consistent": bool(parsed.get("metadata_time_consistent")),
                        "confidence": float(parsed.get("confidence") or 0.0),
                        "explanation": str(parsed.get("explanation") or ""),
                        "model": model_name,
                    }
        except Exception as exc:
            gemma_out = {
                "verdict": "PENDING_MODEL",
                "status": "INFERENCE_ERROR",
                "explanation": f"Gemma analysis deferred ({exc}); evidence preserved as PENDING_MODEL.",
            }

    gemma_verdict = str(gemma_out.get("verdict") or "PENDING_MODEL").upper()
    gps_passed = bool(gps_eval.get("verified"))
    val_state = str(gps_eval.get("validation_state") or gps_eval.get("gps_status") or "GPS_UNAVAILABLE")

    # Combine deterministically: failed GPS check can NEVER be overridden to APPROVED by Gemma
    if not gps_passed:
        if val_state in (STATUS_GPS_ACCURACY_INSUFFICIENT, "STALE_GPS_FIX"):
            final_verdict = "NEEDS_RETRY"
            ui_badge = "ACCURACY INSUFFICIENT"
        elif val_state in ("LOCATION_OUTSIDE_GEOFENCE", "MOCK_LOCATION_REJECTED"):
            final_verdict = "REJECTED"
            ui_badge = "LOCATION MISMATCH"
        else:
            final_verdict = "NEEDS_RETRY"
            ui_badge = "GPS SEARCHING"
    else:
        if gemma_verdict == "APPROVED":
            final_verdict = "APPROVED"
            ui_badge = "APPROVED"
        elif gemma_verdict == "PENDING_MODEL":
            final_verdict = "PENDING_MODEL"
            ui_badge = "LOCATION MATCHED"
        else:
            final_verdict = gemma_verdict
            ui_badge = gemma_verdict

    saved = db.save_location_evidence_submission(
        evidence_id=ev_id,
        account_id=account_id,
        user_id=user_id,
        device_id=device_id,
        activity_type=activity_type,
        activity_id=activity_id,
        place_id=frozen_place_snapshot["place_id"],
        place_version=place_ver,
        place_snapshot=frozen_place_snapshot,
        latitude=gps_eval.get("latitude"),
        longitude=gps_eval.get("longitude"),
        accuracy_meters=gps_eval.get("accuracy_meters"),
        distance_meters=gps_eval.get("distance_meters"),
        geofence_radius_meters=frozen_place_snapshot.get("geofence_radius_meters"),
        provider=str(gps_eval.get("provider") or ""),
        is_mock_location=bool(gps_eval.get("is_mock")),
        gps_status=val_state,
        gemma_verdict=gemma_verdict,
        gemma_result=gemma_out,
        final_status=final_verdict,
        image_bytes=image_bytes,
        image_sha256=calc_sha,
        captured_at=str(gps_eval.get("captured_at") or ""),
    )

    return {
        "success": True,
        "acknowledged": True,
        "idempotent_replay": bool(saved.get("idempotent_replay")),
        "evidence_id": ev_id,
        "image_sha256": calc_sha,
        "gps_verified": gps_passed,
        "gps_evaluation": gps_eval,
        "gemma_verdict": gemma_verdict,
        "gemma_analysis": gemma_out,
        "verdict": final_verdict,
        "ui_status": ui_badge,
        "place_snapshot": frozen_place_snapshot,
        "submission": saved.get("submission"),
        "record": saved.get("submission"),
    }
