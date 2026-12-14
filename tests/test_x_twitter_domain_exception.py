import json
import pytest
from core.database import StrictRecordsDB
from core.media_restriction_policy import (
    CentralizedMediaPolicyEngine,
    MEDIA_ALLOWED,
    is_xtwitter_target,
    get_media_policy_engine,
)
from core.restriction_targets import DEFAULT_TARGETS
from core.scoring_engine import ScoringEngine
from windows.restriction_manager import YouTubeRestrictionManager


def test_xtwitter_target_detection():
    """Verify is_xtwitter_target accurately recognizes X and Twitter domains/packages."""
    assert is_xtwitter_target("x.com") is True
    assert is_xtwitter_target("www.x.com") is True
    assert is_xtwitter_target("https://x.com/home") is True
    assert is_xtwitter_target("https://www.x.com/user/status/123") is True
    assert is_xtwitter_target("twitter.com") is True
    assert is_xtwitter_target("www.twitter.com") is True
    assert is_xtwitter_target("https://twitter.com/explore") is True
    assert is_xtwitter_target("t.co") is True
    assert is_xtwitter_target("https://t.co/xyz") is True
    assert is_xtwitter_target("com.twitter.android") is True
    assert is_xtwitter_target("com.twitter.android.lite") is True
    assert is_xtwitter_target("twitter") is True

    # Negative checks
    assert is_xtwitter_target("youtube.com") is False
    assert is_xtwitter_target("netflix.com") is False
    assert is_xtwitter_target("example.com") is False
    assert is_xtwitter_target("") is False
    assert is_xtwitter_target(None) is False


def test_media_restriction_policy_xtwitter_allowed():
    """CentralizedMediaPolicyEngine must unconditionally allow X/Twitter."""
    engine = CentralizedMediaPolicyEngine()
    
    # Test x.com
    res_x = engine.evaluate_playback(target="x.com", player_type="web_video")
    assert res_x["decision"] == MEDIA_ALLOWED
    assert res_x["is_permitted"] is True
    assert "X (Twitter)" in res_x["message"]

    # Test twitter.com
    res_tw = engine.evaluate_playback(target="https://twitter.com/i/flow/login", player_type="browser")
    assert res_tw["decision"] == MEDIA_ALLOWED
    assert res_tw["is_permitted"] is True


def test_restriction_targets_twitter_disabled():
    """Restriction targets must have twitter disabled so it's not restricted."""
    assert DEFAULT_TARGETS["twitter"]["enabled"] is False

    with open("browser_extension/targets.json", "r", encoding="utf-8") as f:
        targets = json.load(f)
    assert targets["twitter"]["enabled"] is False


def test_scoring_engine_xtwitter_evaluation(tmp_path):
    """ScoringEngine must evaluate entertainment access for Twitter/X as allowed with 0 required score."""
    db = StrictRecordsDB(db_path=str(tmp_path / "test.db"))
    scorer = ScoringEngine(db=db)

    for app in ["x.com", "twitter.com", "twitter", "X (Twitter)"]:
        res = scorer.evaluate_entertainment_access(
            date="2026-11-11",
            target_app=app,
            platform="WINDOWS",
            record_violation_if_blocked=False,
        )
        assert res["allowed"] is True
        assert res["required_score"] == 0
        assert res["action"] == "ALLOWED"


def test_windows_restriction_manager_xtwitter_tab(tmp_path):
    """YouTubeRestrictionManager must allow browser tabs on X/Twitter without restriction."""
    db = StrictRecordsDB(db_path=str(tmp_path / "test.db"))
    mgr = YouTubeRestrictionManager(db=db)

    # 1. Allowed websites list
    allowed_sites = mgr.get_allowed_websites()
    assert "x.com" in allowed_sites
    assert "twitter.com" in allowed_sites

    # 2. Database allowed websites
    db_sites = db.get_allowed_websites()
    assert "x.com" in db_sites
    assert "twitter.com" in db_sites

    # 3. In-browser tab restrictions check
    # By service name
    res1 = mgr.get_browser_tab_restriction(service="twitter", page_title="Home / X", actual_url="https://x.com/home")
    assert res1["restricted"] is False
    assert res1["allowed"] is True
    assert res1["appName"] == "X (Twitter)"

    # By url
    res2 = mgr.get_browser_tab_restriction(service="website", page_title="X", actual_url="https://x.com/explore")
    assert res2["restricted"] is False
    assert res2["allowed"] is True

    # By page title
    res3 = mgr.get_browser_tab_restriction(service="website", page_title="Post on X / Twitter", actual_url="https://some-aggregator.com/share")
    assert res3["restricted"] is False
    assert res3["allowed"] is True

    # 4. Window title check inside monitored browsers
    # Should return None (not blocked/locked)
    win_eval = mgr._evaluate_window_restriction(
        hwnd=12345,
        title="Post / X - Google Chrome",
        proc_name="chrome.exe",
        locks={"entertainment": True, "controlled_mode": True},
    )
    assert win_eval is None
