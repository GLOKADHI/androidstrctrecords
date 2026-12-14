import time
import os
import sys
from playwright.sync_api import sync_playwright

ARTIFACT_DIR = r"C:\Users\lokad\.gemini\antigravity\brain\af48f844-ed35-4eae-aaa8-2deae05f4e1a"
URL = "http://127.0.0.1:5174/"

VIEWPORTS = [
    {"name": "desktop_1920x1080", "width": 1920, "height": 1080, "is_mobile": False},
    {"name": "desktop_1366x768", "width": 1366, "height": 768, "is_mobile": False},
    {"name": "ipad_landscape_1180x820", "width": 1180, "height": 820, "is_mobile": False},
    {"name": "ipad_portrait_820x1180", "width": 820, "height": 1180, "is_mobile": False},
    {"name": "iphone_safari_390x844", "width": 390, "height": 844, "is_mobile": True},
]

NAV_PATHS = [
    ("overview", "Overview"),
    ("live-proctoring", "Live Console"),
    ("session-manager", "Session Manager"),
    ("candidate-room", "Candidate Room"),
    ("device-pairing", "Device Pairing"),
    ("device-health", "Device Health"),
    ("incident-forensics", "Incident Forensics"),
    ("evidence-events", "Evidence & Events"),
    ("reports-analytics", "Reports & Analytics"),
    ("settings", "Settings"),
]

def run_live_test():
    start_time = time.time()
    print(f"=== STRICTRECORDS STITCH REDESIGN LIVE TESTING SESSION ===")
    print(f"Start time: {time.strftime('%Y-%m-%d %H:%M:%S')}")
    print(f"Target URL: {URL}")
    print(f"Artifact output: {ARTIFACT_DIR}")

    console_logs = []
    page_errors = []

    with sync_playwright() as p:
        browser = p.chromium.launch(channel="msedge", headless=True)

        for vp in VIEWPORTS:
            vp_name = vp["name"]
            w = vp["width"]
            h = vp["height"]
            is_mobile = vp["is_mobile"]
            print(f"\n--- Testing Viewport: {vp_name} ({w}x{h}, mobile={is_mobile}) ---")

            context = browser.new_context(
                viewport={"width": w, "height": h},
                is_mobile=is_mobile,
                device_scale_factor=2 if is_mobile else 1,
            )
            page = context.new_page()

            page.on("console", lambda msg: console_logs.append(f"[{vp_name}][{msg.type}] {msg.text}"))
            page.on("pageerror", lambda err: page_errors.append(f"[{vp_name}] ERROR: {err}"))

            # 1. Load initial page
            page.goto(URL, wait_until="networkidle")
            time.sleep(1)

            # Capture initial screenshot
            initial_ss = os.path.join(ARTIFACT_DIR, f"stitch_{vp_name}_live_console.png")
            page.screenshot(path=initial_ss, full_page=False)
            print(f"Captured: {initial_ss}")

            # 2. Test interactive elements on Desktop / iPad
            if not is_mobile:
                # Test Camera panel minimization
                print("Testing camera panel minimization...")
                min_buttons = page.locator("button[title='Minimize panel']").all()
                if min_buttons:
                    min_buttons[0].click()
                    time.sleep(0.5)
                    # Check restore button
                    restore_button = page.locator("button[title='Restore']").first
                    if restore_button.is_visible():
                        print("Panel successfully minimized. Restoring...")
                        restore_button.click()
                        time.sleep(0.5)

                # Test navigation to each page
                for nav_id, nav_label in NAV_PATHS:
                    print(f"Navigating to {nav_label}...")
                    btn = page.locator(f"button:has-text('{nav_label}')").first
                    if btn.is_visible():
                        btn.click()
                        time.sleep(0.8)
                        ss_path = os.path.join(ARTIFACT_DIR, f"stitch_{vp_name}_{nav_id}.png")
                        page.screenshot(path=ss_path, full_page=False)
                        print(f"Captured: {ss_path}")

            else:
                # Mobile testing with bottom navigation
                print("Testing iPhone 5-section mobile navigation bar...")
                mobile_tabs = [
                    ("Home", "home"),
                    ("Session", "session"),
                    ("Camera", "camera"),
                    ("Alerts", "alerts"),
                    ("Settings", "settings"),
                ]
                for tab_label, slug in mobile_tabs:
                    btn = page.locator(f"nav[aria-label='Mobile Navigation'] button:has-text('{tab_label}')").first
                    if btn.is_visible():
                        btn.click()
                        time.sleep(0.8)
                        ss_path = os.path.join(ARTIFACT_DIR, f"stitch_{vp_name}_{slug}.png")
                        page.screenshot(path=ss_path, full_page=False)
                        print(f"Captured mobile tab {tab_label}: {ss_path}")

            context.close()

        # Endurance live testing loop (runs active background cycles to verify stability)
        print("\n--- Running Endurance / Stability Monitoring Cycles ---")
        endurance_context = browser.new_context(viewport={"width": 1920, "height": 1080})
        endurance_page = endurance_context.new_page()
        endurance_page.on("console", lambda msg: console_logs.append(f"[endurance][{msg.type}] {msg.text}"))
        endurance_page.on("pageerror", lambda err: page_errors.append(f"[endurance] ERROR: {err}"))
        endurance_page.goto(URL, wait_until="networkidle")

        # Walk through pages in loop for 5 minutes (300 seconds)
        target_duration = 310 # 5 minutes + buffer
        cycle = 0
        while (time.time() - start_time) < target_duration:
            cycle += 1
            elapsed = int(time.time() - start_time)
            remaining = target_duration - elapsed
            nav_target = NAV_PATHS[cycle % len(NAV_PATHS)]
            btn = endurance_page.locator(f"button:has-text('{nav_target[1]}')").first
            if btn.is_visible():
                btn.click()
            time.sleep(5)
            if cycle % 6 == 0:
                print(f"Endurance Cycle {cycle}: Elapsed {elapsed}s, Remaining {remaining}s | Active View: {nav_target[1]} | Errors: {len(page_errors)}")

        endurance_context.close()
        browser.close()

    total_time = int(time.time() - start_time)
    print(f"\n=== TEST SESSION COMPLETED ===")
    print(f"Total Duration: {total_time}s ({total_time // 60}m {total_time % 60}s)")
    print(f"Page Errors: {len(page_errors)}")
    print(f"Console Logs Count: {len(console_logs)}")
    if page_errors:
        print("Encountered Errors:")
        for err in page_errors[:10]:
            print(f"  - {err}")
    else:
        print("Zero JavaScript / Runtime errors encountered throughout test session!")

if __name__ == "__main__":
    run_live_test()
