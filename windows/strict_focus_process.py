"""Process ownership for native controls and this host's WebView2 renderer tree."""
import os


def owns_focus_process(pid, owner_pid=None):
    owner_pid = os.getpid() if owner_pid is None else owner_pid
    if not isinstance(pid, int) or not isinstance(owner_pid, int) or pid <= 0 or owner_pid <= 0:
        return False
    if pid == owner_pid:
        return True
    import psutil
    try:
        process = psutil.Process(pid)
        return (process.name().lower() == 'msedgewebview2.exe'
                and any(parent.pid == owner_pid for parent in process.parents()))
    except (psutil.Error, OSError):
        return False
