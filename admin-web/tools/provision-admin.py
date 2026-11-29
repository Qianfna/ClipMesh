"""Server-side, idempotent provisioning. Never prints generated credentials."""
import json
import os
from pathlib import Path
import secrets

root = Path("/data/clipmesh-cloud")
private = root / "admin-secrets"
data = root / "admin-data"
for directory in (private, data):
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    os.chown(directory, 65532, 65532)

def create(name, value):
    path = private / name
    try:
        descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except FileExistsError:
        return
    with os.fdopen(descriptor, "w") as output:
        output.write(value)
    os.chown(path, 65532, 65532)

create("admin-signing.key", secrets.token_hex(32))
create("admin-secret.key", secrets.token_urlsafe(64))
create("admin-bootstrap.private", json.dumps({"username": "admin", "password": secrets.token_urlsafe(32)}, ensure_ascii=False))
print("Administrator secrets provisioned privately; no credentials printed.")
