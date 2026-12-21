"""
Standalone official Spotify Web API client for StrictRecords Media Accounts Bridge.
All tokens are managed server-side; never embed client secrets in the Android APK.
"""
from __future__ import annotations

import json
import urllib.error
import urllib.request
from dataclasses import dataclass
from typing import Any, Dict, List, Optional

SPOTIFY_API_BASE = "https://api.spotify.com/v1"


@dataclass
class SpotifyCommandResult:
    ok: bool
    status_code: int
    error_code: Optional[str] = None
    message: str = ""
    data: Optional[Dict[str, Any]] = None


class SpotifyRemoteClient:
    def __init__(self, access_token: str, timeout_seconds: float = 10.0) -> None:
        self._access_token = access_token.strip()
        self._timeout = timeout_seconds

    def _request(
        self,
        method: str,
        path: str,
        payload: Optional[Dict[str, Any]] = None,
    ) -> SpotifyCommandResult:
        if not self._access_token:
            return SpotifyCommandResult(False, 401, "unauthorized", "Missing Spotify access token.")

        url = f"{SPOTIFY_API_BASE}{path}"
        body = json.dumps(payload).encode("utf-8") if payload is not None else None
        req = urllib.request.Request(
            url,
            data=body,
            method=method,
            headers={
                "Authorization": f"Bearer {self._access_token}",
                "Content-Type": "application/json",
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=self._timeout) as resp:
                raw = resp.read().decode("utf-8", errors="replace").strip()
                data = json.loads(raw) if raw else None
                return SpotifyCommandResult(True, resp.status, data=data, message="OK")
        except urllib.error.HTTPError as exc:
            raw = exc.read().decode("utf-8", errors="replace").strip()
            code = exc.code
            if code == 401:
                return SpotifyCommandResult(False, code, "token_expired", "Spotify token expired or revoked.")
            if code == 403:
                return SpotifyCommandResult(False, code, "premium_required", "Spotify Premium or permission required.")
            if code == 404:
                return SpotifyCommandResult(False, code, "no_active_device", "No active Spotify Connect device found.")
            if code == 429:
                return SpotifyCommandResult(False, code, "rate_limited", "Spotify API rate limit reached.")
            return SpotifyCommandResult(False, code, "http_error", raw or str(exc))
        except Exception as exc:  # pragma: no cover
            return SpotifyCommandResult(False, 0, "network_error", str(exc))

    def get_playback_state(self) -> SpotifyCommandResult:
        return self._request("GET", "/me/player")

    def get_devices(self) -> List[Dict[str, Any]]:
        res = self._request("GET", "/me/player/devices")
        if res.ok and isinstance(res.data, dict):
            return list(res.data.get("devices") or [])
        return []

    def pause(self, device_id: Optional[str] = None) -> SpotifyCommandResult:
        q = f"?device_id={device_id}" if device_id else ""
        return self._request("PUT", f"/me/player/pause{q}")

    def resume(self, device_id: Optional[str] = None) -> SpotifyCommandResult:
        q = f"?device_id={device_id}" if device_id else ""
        return self._request("PUT", f"/me/player/play{q}")

    def next_track(self, device_id: Optional[str] = None) -> SpotifyCommandResult:
        q = f"?device_id={device_id}" if device_id else ""
        return self._request("POST", f"/me/player/next{q}")

    def previous_track(self, device_id: Optional[str] = None) -> SpotifyCommandResult:
        q = f"?device_id={device_id}" if device_id else ""
        return self._request("POST", f"/me/player/previous{q}")

    def transfer_playback(self, device_id: str, play: bool = False) -> SpotifyCommandResult:
        return self._request("PUT", "/me/player", {"device_ids": [device_id], "play": play})
