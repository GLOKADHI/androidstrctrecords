"""Capture only the EXE's own WebView2 document; never the Windows desktop."""
import base64
import io
import json
import math
import threading
from datetime import datetime
from pathlib import Path


def capture_clip(width, height):
    width=float(width);height=float(height)
    if not all(math.isfinite(n) and n>0 for n in (width,height)) or width>10000 or height>250000:
        raise ValueError("Invalid page dimensions")
    scale=min(1.,math.sqrt(24_000_000/(width*height)),30000/height)
    return {"x":0,"y":0,"width":width,"height":height,"scale":scale}


def save_capture(data, folder=None):
    if not isinstance(data,str) or len(data)>70_000_000:raise ValueError("Capture exceeds export limit")
    raw=base64.b64decode(data,validate=True)
    from PIL import Image
    with Image.open(io.BytesIO(raw)) as image:
        if image.format!='PNG' or image.width*image.height>25_000_000:raise ValueError("Invalid screenshot")
        image.verify()
    directory=Path(folder) if folder else Path.home()/'Pictures'/'StrictRecords'
    directory.mkdir(parents=True,exist_ok=True)
    path=directory/('StrictRecords-full-page-'+datetime.now().strftime('%Y%m%d-%H%M%S-%f')+'.png')
    with path.open('xb') as output:output.write(raw)
    return str(path.resolve())


def capture_native(window, width, height, folder=None):
    """Marshal WebView access to its owning thread; never block that thread on a Task.Result."""
    from System import Action
    clip=capture_clip(width,height)
    started=threading.Event();state={}
    native=window.native
    def begin():
        try:
            view=getattr(getattr(native,'browser',None),'webview',None)
            if view is None:
                for n in range(native.Controls.Count):
                    candidate=native.Controls[n]
                    if 'WebView2' in candidate.GetType().FullName:view=candidate;break
            if view is None or view.CoreWebView2 is None:raise RuntimeError('Desktop page is not ready')
            state['task']=view.CoreWebView2.CallDevToolsProtocolMethodAsync('Page.captureScreenshot',json.dumps({
                'format':'png','captureBeyondViewport':True,'fromSurface':True,'clip':clip}))
        except Exception as error:state['error']=str(error)
        finally:started.set()
    native.BeginInvoke(Action(begin))
    if not started.wait(10):raise TimeoutError('Desktop renderer did not respond')
    if 'error' in state:raise RuntimeError(state['error'])
    task=state['task']
    # The bridge runs on a background thread; the UI thread remains free to finish capture.
    if not task.Wait(30000):raise TimeoutError('Page capture timed out')
    return {'success':True,'path':save_capture(json.loads(str(task.Result))['data'],folder),'scale':clip['scale']}
