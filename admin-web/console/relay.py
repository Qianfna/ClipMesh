import hashlib
import hmac
import json
import secrets
import time
import urllib.error
import urllib.request
from pathlib import Path
from django.conf import settings

class RelayError(Exception):
    pass

def call(path, payload=None):
    method = "GET" if payload is None else "POST"
    raw = b"" if payload is None else json.dumps(payload, separators=(",", ":"), ensure_ascii=False).encode()
    route = "/internal/admin/" + path
    timestamp, nonce = str(int(time.time())), secrets.token_hex(16)
    key = Path(settings.ADMIN_SIGNING_FILE).read_bytes()
    signature = hmac.new(key, f"{method}\n{route}\n{timestamp}\n{nonce}\n{hashlib.sha256(raw).hexdigest()}".encode(), hashlib.sha256).hexdigest()
    request = urllib.request.Request(settings.RELAY_URL + route, data=raw if payload is not None else None, method=method, headers={"Content-Type": "application/json", "X-Admin-Time": timestamp, "X-Admin-Nonce": nonce, "X-Admin-Signature": signature})
    try:
        with urllib.request.urlopen(request, timeout=15) as response:
            return json.load(response)
    except (urllib.error.URLError, ValueError, OSError) as error:
        raise RelayError("暂时无法完成操作，请稍后重试。") from error
