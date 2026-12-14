"""Authenticated attachment import/review endpoints shared by EXE and paired APK."""
import base64
import binascii
import json
import re
from urllib.parse import urlsplit

from core.prebooking_schedule import PrebookingSchedule

MAX_BODY = 82 * 1024 * 1024
LOOPBACK={"127.0.0.1","::1","::ffff:127.0.0.1"}


def read_body(handler):
    size=int(handler.headers.get("Content-Length","0"))
    if not 0<size<=MAX_BODY:raise ValueError("Attachment request exceeds the size limit")
    if handler.headers.get("Content-Type","").split(";",1)[0].strip()!="application/json":
        raise ValueError("Expected a JSON attachment request")
    body=json.loads(handler.rfile.read(size))
    if not isinstance(body,dict):raise ValueError("Expected a request object")
    return body


def _account(handler,body,query):
    origin=handler.headers.get("Origin","")
    if origin:
        parsed=urlsplit(origin)
        host=handler.headers.get("Host","")
        if parsed.scheme not in ("http","https") or parsed.netloc!=host:
            raise PermissionError("Cross-origin prebooking requests are not permitted")
    if handler.client_address[0] in LOOPBACK:
        # Local application account selection never authorizes a remote device.
        return str(body.get("account_id") or query.get("account_id",["user_lok"])[0]),"windows_pc"
    auth=handler.headers.get("Authorization","")
    payload=dict(body)
    payload["device_id"]=handler.headers.get("X-Device-Id","") or body.get("device_id","") or query.get("device_id",[""])[0]
    payload["device_token"]=auth[7:] if auth.lower().startswith("bearer ") else body.get("device_token","")
    device,account=handler._get_authenticated_request_device(payload)
    if not device or not account:raise PermissionError("A paired device credential is required")
    return account,device


def dispatch(handler,method,path,query,body=None):
    if path.startswith("/api/prebooking/college/"):
        from core import college_attendance_api
        return college_attendance_api.dispatch(handler, method, path, query, body)
    if not path.startswith("/api/prebooking/"):return False
    body=body or {}
    try:
        account,device=_account(handler,body,query)
        store=PrebookingSchedule(handler.db)
        if method=="POST" and path=="/api/prebooking/import":
            files=body.get("files",[])
            if not isinstance(files,list) or not 1<=len(files)<=10:raise ValueError("Select 1–10 attachments")
            decoded=[]
            for item in files:
                if not isinstance(item,dict):raise ValueError("Invalid attachment")
                value=item.get("data_base64","")
                if not isinstance(value,str) or len(value)>35*1024*1024:raise ValueError("Attachment exceeds 25 MiB")
                decoded.append((str(item.get("filename") or "attachment"),base64.b64decode(value,validate=True)))
            result=store.import_files(account,str(body.get("kind","")).upper(),decoded,str(body.get("timezone") or "Asia/Kolkata"))
        elif method=="POST" and path=="/api/prebooking/confirm":
            result=store.confirm(account,str(body.get("import_id", "")),body.get("selections",[]),str(body.get("request_id","")),body.get("opted_in") is True)
        elif method=="POST" and path=="/api/prebooking/cancel":
            result={"success":True,"record":store.cancel(account,str(body.get("booking_id","")),body.get("expected_version"))}
        elif method=="POST" and path=="/api/prebooking/end_exam":
            result=store.end_exam(account,str(body.get("booking_id","")),body.get("actual_end_time"))
        elif method=="POST" and path=="/api/prebooking/ack":
            state=body.get("state",{})
            if not isinstance(state,dict) or len(json.dumps(state))>32768:raise ValueError("Invalid device acknowledgment")
            store.device_ack(account,device,state);result={"success":True}
        elif method=="GET" and path=="/api/prebooking/state":
            result={"success":True,**store.state(account)}
        elif method=="GET" and path=="/api/prebooking/import":
            result=store.get_import(account,query.get("import_id",[""])[0])
        elif method=="GET" and path=="/api/prebooking/page":
            imported=store.get_import(account,query.get("import_id",[""])[0])
            doc_id=query.get("document_id",[""])[0];page=int(query.get("page",["0"])[0])
            def all_docs(items):
                return [d for item in items for d in [item]+all_docs(item.get("children",[]))]
            doc=next((d for d in all_docs(imported["documents"]) if d["document_id"]==doc_id),None)
            if doc is None or not re.fullmatch(r"doc_[0-9a-f]{64}",doc_id):raise ValueError("Source document not found")
            source=next((p for p in doc["pages"] if p["page"]==page),None)
            if not source:raise ValueError("Source page not found")
            if source["has_image"]:
                from core.prebooking_documents import detect_type
                data=(store.root/doc_id[4:]/f"page-{page}.image").read_bytes()
                handler.send_response(200);handler.send_header("Content-Type",detect_type(data,"page.png"))
                handler.send_header("Content-Length",str(len(data)));handler.send_header("Cache-Control","no-store")
                handler.send_header("X-Content-Type-Options","nosniff");handler.end_headers();handler.wfile.write(data)
                return True
            result={"success":True,"text":source["text"],"filename":doc["filename"],"page":page}
        else:
            handler._send_json({"success":False,"error":"Unknown prebooking endpoint"},status=404);return True
        handler._send_json(result)
    except PermissionError as error:
        handler._send_json({"success":False,"error":str(error)},status=403)
    except (ValueError,TypeError,KeyError,binascii.Error) as error:
        handler._send_json({"success":False,"error":str(error)},status=400)
    except Exception:
        # Never expose original file paths, token values or document text in an error response.
        handler._send_json({"success":False,"error":"Prebooking import or scheduling failed; originals remain available for review."},status=500)
    return True
