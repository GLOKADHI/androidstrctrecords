import base64
import io
import math
from pathlib import Path

import pytest
from PIL import Image

from windows.page_capture import capture_clip,save_capture
from core.full_page_capture_ui import augment,CAPTURE_HTML


def test_complete_page_is_scaled_without_cropping():
    clip=capture_clip(1600,50000)
    assert clip['height']==50000 and clip['width']==1600
    assert 0<clip['scale']<=1 and 1600*50000*clip['scale']**2<=24_000_001
    assert 50000*clip['scale']<=30000


@pytest.mark.parametrize('w,h',[(0,1),(100,float('inf')),(100,float('nan')),(-1,100),(1600,260000)])
def test_invalid_dimensions_are_rejected(w,h):
    with pytest.raises(ValueError):capture_clip(w,h)


def test_png_export_preserves_full_dimensions_in_isolated_folder(tmp_path):
    image=Image.new('RGB',(100,400),'white');raw=io.BytesIO();image.save(raw,'PNG')
    encoded=base64.b64encode(raw.getvalue()).decode()
    path=Path(save_capture(encoded,tmp_path))
    assert path.parent==tmp_path and Image.open(path).size==(100,400)
    assert path.read_bytes()==raw.getvalue()
    assert Path(save_capture(encoded,tmp_path))!=path


def test_non_image_data_is_not_exported(tmp_path):
    with pytest.raises(Exception):save_capture(base64.b64encode(b'not an image').decode(),tmp_path)
    assert not list(tmp_path.iterdir())


def test_control_is_present_once_and_has_accessible_progress_and_cleanup():
    html=augment('<html><body>content</body></html>')
    assert augment(html)==html
    assert html.count('id="srCapturePage"')==1 and 'aria-live="polite"' in html
    assert 'finally{' in CAPTURE_HTML and 'restoreStyles' in CAPTURE_HTML
    assert 'capture_full_page(width,height)' in CAPTURE_HTML
    assert 'getDisplayMedia' not in CAPTURE_HTML and 'canvas-html' not in CAPTURE_HTML
