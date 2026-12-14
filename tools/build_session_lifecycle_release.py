"""Rebuild the installed source-backed Windows launcher and verify its real runtime.

The desktop shortcut currently targets installer_dist/StrictRoutines.exe, which
starts desktop_app.py with Python 3.14. It does not load a PyInstaller archive.
No live application database, strict session, or service is started by this check.
"""
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import time
import argparse


ROOT = Path(__file__).resolve().parents[1]
WORK = ROOT / '.codex-work/session-lifecycle-20261110'
REPORT = ROOT / 'reports/session_lifecycle_runtime.json'
MANIFEST = ROOT / 'reports/session_lifecycle_build.json'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    global REPORT, MANIFEST
    parser = argparse.ArgumentParser()
    parser.add_argument('--report-dir', type=Path)
    args = parser.parse_args()
    if args.report_dir:
        args.report_dir.mkdir(parents=True, exist_ok=True)
        REPORT = args.report_dir.resolve() / 'runtime-verification.json'
        MANIFEST = args.report_dir.resolve() / 'build-manifest.json'
    WORK.mkdir(parents=True, exist_ok=True)
    compiler = Path('C:/Windows/Microsoft.NET/Framework64/v4.0.30319/csc.exe')
    staged = WORK / 'StrictRoutines.exe'
    destination = ROOT / 'installer_dist/StrictRoutines.exe'
    sources = ('launcher/StrictRoutinesLauncher.cs', 'desktop_app.py',
               'core/strict_session_lifecycle.py', 'windows/strict_session_manager.py',
               'core/strict_ios_camera_client.py', 'windows/strict_ios_receiver.py',
               'core/server.py', 'core/strict_session_views.py',
               'windows/strict_ipad_camera_monitor.py', 'windows/strict_focus_process.py',
               'windows/strict_focus_bridge.py', 'windows/embedded_strict_focus.py',
               'windows/strict_display_monitor.py',
               'windows/strict_ios_camera_gateway.py', 'windows/strict_ios_media_health.py',
               'windows/strict_zip_state.py', 'windows/strict_zip_frontend.py',
               'windows/strict_predemo_verifier.py', 'windows/strict_media_stability.py',
               'windows/strict_ipad_screen_monitor.py', 'windows/strict_headphone_detector.py',
               'strictfocus/imported-session-ui/dist/index.html')
    sources = tuple(sources) + tuple(path.relative_to(ROOT).as_posix() for path in
        (ROOT/'strictfocus/imported-session-ui/dist/assets').glob('*') if path.suffix in ('.js', '.css'))
    hashes = {name: digest(ROOT / name) for name in sources}
    compiled = subprocess.run([
        str(compiler), '/nologo', '/target:winexe', '/reference:System.Windows.Forms.dll',
        '/win32icon:' + str(ROOT / 'app_icon.ico'), '/out:' + str(staged),
        str(ROOT / sources[0]),
    ], cwd=ROOT, capture_output=True, text=True, check=True)
    print('Launcher compilation succeeded.', compiled.stdout, flush=True)
    if REPORT.exists():
        REPORT.unlink()
    # The launcher detaches pythonw; its exit code alone does not prove success.
    subprocess.run([str(staged), '--verify-build-report', str(REPORT)], cwd=ROOT,
                   check=True, timeout=15)
    deadline = time.monotonic() + 120
    while not REPORT.exists() and time.monotonic() < deadline:
        time.sleep(.25)
    if not REPORT.exists():
        raise RuntimeError('Launched runtime did not produce its verification report')
    verification = json.loads(REPORT.read_text(encoding='utf-8'))
    if not verification.get('success') or not verification.get('strict_session_lifecycle_canonical'):
        raise RuntimeError('Runtime verification failed: ' + json.dumps(verification))
    expected = dict(IDLE='IDLE', SESSION_STARTING='SESSION_STARTING',
                    SESSION_ACTIVE='SESSION_ACTIVE', SESSION_STOPPING='SESSION_ENDING',
                    SESSION_STOPPED='SESSION_COMPLETED', SESSION_ERROR='SESSION_FAILED')
    assert verification['strict_session_lifecycle_members'] == expected
    assert hashes == {name: digest(ROOT / name) for name in sources}, 'Sources changed during build'
    previous = digest(destination) if destination.exists() else None
    shutil.copy2(staged, destination)
    assert digest(destination) == digest(staged)
    manifest = dict(success=True, executable=str(destination), sha256=digest(destination),
                    previous_executable_sha256=previous, source_sha256=hashes,
                    distribution='Existing C# launcher + workspace Python 3.14 runtime',
                    runtime_report=str(REPORT), frozen=verification['frozen'],
                    live_session_started=False, user_database_opened=False)
    MANIFEST.write_text(json.dumps(manifest, indent=2), encoding='utf-8')
    print(json.dumps(manifest, indent=2))


if __name__ == '__main__':
    main()
