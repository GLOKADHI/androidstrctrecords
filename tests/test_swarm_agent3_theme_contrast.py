"""
Automated WCAG 2.1 relative-luminance contrast & theme integrity audit
for StrictRecords across:
  1. Windows EXE / Python Dashboard (`core/light_theme_tokens.py` + `DASHBOARD_HTML`)
  2. Android Everyday Tropical Design System (`EverydayTropicalTheme.kt` + UI builders)
  3. Stitch Web React Frontend (`strictfocus/imported-session-ui/src/tokens/designTokens.ts` + `index.css`)
"""

from __future__ import annotations

import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from core.light_theme_tokens import (  # noqa: E402
    DARK_TOKENS,
    LIGHT_TOKENS,
    augment_light_dark_theme,
    get_theme_css,
    get_theme_tokens,
)
from core.ui_dashboard import DASHBOARD_HTML  # noqa: E402


def _srgb_channel(byte_val: int) -> float:
    c = byte_val / 255.0
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def _relative_luminance(hex_color: str) -> float:
    h = hex_color.strip().lstrip("#")
    if len(h) == 8:
        h = h[2:]
    assert len(h) == 6, f"Expected 6-digit hex color, got {hex_color!r}"
    r = int(h[0:2], 16)
    g = int(h[2:4], 16)
    b = int(h[4:6], 16)
    return (
        0.2126 * _srgb_channel(r)
        + 0.7152 * _srgb_channel(g)
        + 0.0722 * _srgb_channel(b)
    )


def contrast_ratio(fg_hex: str, bg_hex: str) -> float:
    l1 = _relative_luminance(fg_hex)
    l2 = _relative_luminance(bg_hex)
    hi, lo = max(l1, l2), min(l1, l2)
    return (hi + 0.05) / (lo + 0.05)


def _assert_aa_text(name: str, fg: str, bg: str, min_ratio: float = 4.5) -> None:
    ratio = contrast_ratio(fg, bg)
    assert ratio >= min_ratio, (
        f"WCAG AA failure for {name}: fg={fg} on bg={bg} -> {ratio:.2f}:1 (< {min_ratio:.1f}:1)"
    )


def _extract_kotlin_palette(kt_text: str, val_name: str) -> dict[str, str]:
    pattern = rf"val\s+{re.escape(val_name)}\s*=\s*TropicalPalette\((.*?)\n\s*\)"
    m = re.search(pattern, kt_text, re.DOTALL)
    assert m, f"Could not find {val_name} in EverydayTropicalTheme.kt"
    body = m.group(1)
    pairs = dict(re.findall(r'(\w+)\s*=\s*"(#[0-9A-Fa-f]{6,8})"', body))
    assert pairs, f"No color tokens parsed for {val_name}"
    return pairs


def _extract_ts_palette(ts_text: str, const_name: str) -> dict[str, str]:
    pattern = rf"export const {re.escape(const_name)}[^=]*=\s*\{{(.*?)\}};"
    m = re.search(pattern, ts_text, re.DOTALL)
    assert m, f"Could not find {const_name} in designTokens.ts"
    body = m.group(1)
    pairs = dict(re.findall(r"(\w+)\s*:\s*'(#[0-9A-Fa-f]{6})'", body))
    assert pairs, f"No hex tokens parsed for {const_name}"
    return pairs


def test_python_dashboard_light_and_dark_tokens_wcag_aa():
    both = get_theme_tokens()
    assert set(both.keys()) == {"dark", "light"}

    for mode_name, tokens in [("light", LIGHT_TOKENS), ("dark", DARK_TOKENS)]:
        surfaces = [
            tokens["--bg"],
            tokens["--surface"],
            tokens["--surface-raised"],
            tokens["--surface-alt"],
            tokens["--surface-input"],
            tokens["--surface-modal"],
        ]
        for s_idx, bg in enumerate(surfaces):
            _assert_aa_text(f"{mode_name} --text on surface[{s_idx}]", tokens["--text"], bg)
            _assert_aa_text(
                f"{mode_name} --text-secondary on surface[{s_idx}]",
                tokens["--text-secondary"],
                bg,
            )
            _assert_aa_text(
                f"{mode_name} --text-muted on surface[{s_idx}]",
                tokens["--text-muted"],
                bg,
            )

        for accent_key in ("--primary", "--green", "--amber", "--gold", "--danger", "--crimson", "--cyan"):
            _assert_aa_text(f"{mode_name} {accent_key} on --surface", tokens[accent_key], tokens["--surface"])
            _assert_aa_text(f"{mode_name} {accent_key} on --bg", tokens[accent_key], tokens["--bg"])

        _assert_aa_text(f"{mode_name} --on-primary on --primary", tokens["--on-primary"], tokens["--primary"])
        _assert_aa_text(f"{mode_name} --on-danger on --danger", tokens["--on-danger"], tokens["--danger"])
        _assert_aa_text(f"{mode_name} --error-text on --error-bg", tokens["--error-text"], tokens["--error-bg"])
        _assert_aa_text(
            f"{mode_name} --border-input on --surface-input",
            tokens["--border-input"],
            tokens["--surface-input"],
            min_ratio=3.0,
        )
        _assert_aa_text(
            f"{mode_name} --chart-axis on --surface",
            tokens["--chart-axis"],
            tokens["--surface"],
        )


def test_augment_light_dark_theme_wraps_dashboard_html_cleanly():
    augmented = augment_light_dark_theme(DASHBOARD_HTML)
    assert 'id="sr-light-dark-theme-tokens"' in augmented
    assert 'id="sr-theme-sync-script"' in augmented
    assert 'meta name="color-scheme"' in augmented
    assert '[data-theme="light"]' in augmented
    assert '[data-theme="dark"]' in augmented
    assert "@media (forced-colors: active)" in augmented
    assert ":root[data-theme=\"light\"] .btn-primary" in augmented
    assert ":root[data-theme=\"light\"] select option" in augmented
    # Idempotency guard
    assert augment_light_dark_theme(augmented) == augmented
    assert "<style" in get_theme_css()


def test_android_tropical_light_and_dark_palettes_wcag_aa():
    theme_kt = (
        ROOT / "android/app/src/main/java/com/strictrecords/app/EverydayTropicalTheme.kt"
    ).read_text(encoding="utf-8")

    light = _extract_kotlin_palette(theme_kt, "LIGHT_PALETTE")
    dark = _extract_kotlin_palette(theme_kt, "DARK_PALETTE")

    # Preserve exact anchor values tested by FrontendOverhaulUiTest.kt
    assert dark["bg"] == "#071B13"
    assert dark["surfaceLow"] == "#102B20"
    assert dark["surfaceForest"] == "#244735"
    assert dark["green"] == "#A6D69A"
    assert dark["accentGold"] == "#D4B56B"
    assert dark["textPrimary"] == "#F1F0E7"

    assert light["bg"] == "#F5EFE3"
    assert light["surfaceLow"] == "#E7E1D1"
    assert light["greenSoft"] == "#DCE8D9"
    assert light["green"] == "#244735"
    assert light["accentGold"] == "#B08A43"
    assert light["textPrimary"] == "#343B32"

    for name, pal in [("LIGHT_PALETTE", light), ("DARK_PALETTE", dark)]:
        for bg_key in ("bg", "surface", "surfaceLow", "surfaceAlt", "modal"):
            bg = pal[bg_key]
            _assert_aa_text(f"{name}.textPrimary on {bg_key}", pal["textPrimary"], bg)
            _assert_aa_text(f"{name}.textSecondary on {bg_key}", pal["textSecondary"], bg)
            _assert_aa_text(f"{name}.textDim on {bg_key}", pal["textDim"], bg)

        _assert_aa_text(f"{name}.onForest on surfaceForest", pal["onForest"], pal["surfaceForest"])
        _assert_aa_text(f"{name}.onAccent on accentGold", pal["onAccent"], pal["accentGold"])
        _assert_aa_text(f"{name}.green on surface", pal["green"], pal["surface"])
        _assert_aa_text(f"{name}.green on greenSoft", pal["green"], pal["greenSoft"])
        _assert_aa_text(f"{name}.accentGoldText on surface", pal["accentGoldText"], pal["surface"])
        _assert_aa_text(f"{name}.accentGoldText on accentGoldSoft", pal["accentGoldText"], pal["accentGoldSoft"])
        _assert_aa_text(f"{name}.amber on surface", pal["amber"], pal["surface"])
        _assert_aa_text(f"{name}.amber on amberSoft", pal["amber"], pal["amberSoft"])
        _assert_aa_text(f"{name}.error on surface", pal["error"], pal["surface"])
        _assert_aa_text(f"{name}.error on errorSoft", pal["error"], pal["errorSoft"])
        _assert_aa_text(f"{name}.borderInput on surfaceAlt", pal["borderInput"], pal["surfaceAlt"], min_ratio=3.0)


def test_android_feature_files_removed_light_mode_blockers():
    app_dir = ROOT / "android/app/src/main/java/com/strictrecords/app"
    daily = (app_dir / "DailySummaryDashboardUi.kt").read_text(encoding="utf-8")
    assert "EverydayTropicalTheme.palette(activity)" in daily
    assert "val p = EverydayTropicalTheme.DARK_PALETTE" not in daily

    hourly = (app_dir / "HourlyCheckInUi.kt").read_text(encoding="utf-8")
    assert "private fun themeColors(context: Context)" in hourly
    assert "HourlyCheckInState.Colors.BG" in hourly  # Dark branch only
    # Ensure root / scroll / inputs read from themeColors rather than hardcoded dark colors
    assert "Color.parseColor(c.bg)" in hourly
    assert "c.borderInput" in hourly

    home = (app_dir / "HomeDashboardUi.kt").read_text(encoding="utf-8")
    assert "TropicalDesignComponents.cardDrawable(context, p.greenSoft, p.green, 12f)" in home

    theme_kt = (app_dir / "EverydayTropicalTheme.kt").read_text(encoding="utf-8")
    assert "fun applyThemeToViewHierarchy(" in theme_kt
    assert "fun styleThemeDialog(" in theme_kt


def test_web_react_design_tokens_and_css_contrast():
    web_root = ROOT / "strictfocus/imported-session-ui/src"
    tokens_ts = (web_root / "tokens/designTokens.ts").read_text(encoding="utf-8")
    light = _extract_ts_palette(tokens_ts, "LIGHT_THEME_TOKENS")
    dark = _extract_ts_palette(tokens_ts, "DARK_THEME_TOKENS")

    for name, pal in [("LIGHT_THEME_TOKENS", light), ("DARK_THEME_TOKENS", dark)]:
        for bg_key in ("canvasBase", "surface", "surfaceCard", "surfaceElevated", "surfaceInput"):
            bg = pal[bg_key]
            _assert_aa_text(f"{name}.textPrimary on {bg_key}", pal["textPrimary"], bg)
            _assert_aa_text(f"{name}.textSecondary on {bg_key}", pal["textSecondary"], bg)
            _assert_aa_text(f"{name}.textMuted on {bg_key}", pal["textMuted"], bg)

        _assert_aa_text(f"{name}.onPrimary on primary", pal["onPrimary"], pal["primary"])
        _assert_aa_text(f"{name}.accentEmerald on surfaceCard", pal["accentEmerald"], pal["surfaceCard"])
        _assert_aa_text(f"{name}.accentCyan on surfaceCard", pal["accentCyan"], pal["surfaceCard"])
        _assert_aa_text(f"{name}.warningAmber on surfaceCard", pal["warningAmber"], pal["surfaceCard"])
        _assert_aa_text(f"{name}.criticalRose on surfaceCard", pal["criticalRose"], pal["surfaceCard"])
        _assert_aa_text(f"{name}.borderInput on surfaceInput", pal["borderInput"], pal["surfaceInput"], min_ratio=3.0)

    index_css = (web_root / "index.css").read_text(encoding="utf-8")
    assert '[data-theme="light"]' in index_css
    assert "color-scheme: light;" in index_css
    assert "select option" in index_css
    assert "@media (forced-colors: active)" in index_css
