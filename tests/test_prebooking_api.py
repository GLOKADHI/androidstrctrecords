import io
import json
from types import SimpleNamespace

import pytest

from core.prebooking_api import _account,read_body


def handler(address='127.0.0.1',headers=None):
    return SimpleNamespace(client_address=(address,1234),headers=headers or {})


def test_cross_origin_localhost_post_is_denied():
    h=handler(headers={'Origin':'https://malicious.example','Host':'127.0.0.1:8765'})
    with pytest.raises(PermissionError):_account(h,{}, {})


def test_remote_account_is_resolved_from_paired_credential():
    h=handler('192.168.29.182',{'Authorization':'Bearer temporary-test-token','X-Device-Id':'a55'})
    def authenticate(body):
        assert body['device_id']=='a55' and body['device_token']=='temporary-test-token'
        return 'a55','authoritative-account'
    h._get_authenticated_request_device=authenticate
    assert _account(h,{'account_id':'spoofed-account'}, {})==('authoritative-account','a55')


def test_json_body_size_type_and_shape_are_checked():
    h=handler(headers={'Content-Length':'2','Content-Type':'application/json'})
    h.rfile=io.BytesIO(b'{}');assert read_body(h)=={}
    h.headers['Content-Type']='text/plain'
    with pytest.raises(ValueError):read_body(h)
    h.headers={'Content-Length':str(100*1024*1024),'Content-Type':'application/json'}
    with pytest.raises(ValueError):read_body(h)
