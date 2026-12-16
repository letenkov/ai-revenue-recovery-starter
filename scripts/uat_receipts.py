"""Create the second synthetic snapshot for manual and automated acceptance."""
import hashlib
import json
import zipfile


with zipfile.ZipFile('.rr-local/demo.zip') as src:
    manifest = json.loads(src.read("manifest.json"))
    files = {name: src.read(name) for name in manifest["files"]}
if (manifest.get("synthetic") is not True or manifest.get("tenant") != "DEMO"
        or manifest.get("snapshot_id") != "DEMO-2026-11"
        or any(hashlib.sha256(data).hexdigest() != manifest["files"][name] for name, data in files.items())):
    raise ValueError("Expected the verified synthetic DEMO snapshot")
manifest["snapshot_id"] = "DEMO-2026-11-receipts"
files["invoices.csv"] = files["invoices.csv"].rstrip(b"\r\n") + b"\r\nI-extra,C-A,2026-11,100000.01,ACTIVE\r\n"
files["payments.csv"] = files["payments.csv"].rstrip(b"\r\n") + (
    b"\r\nextra-1,I-extra,60000.00,2026-12-15\r\nextra-2,I-extra,40000.01,2026-12-15\r\n")
manifest["files"] = {name: hashlib.sha256(data).hexdigest() for name, data in files.items()}
with zipfile.ZipFile('.rr-local/receipts.zip', "w", zipfile.ZIP_DEFLATED) as dst:
    dst.writestr("manifest.json", json.dumps(manifest))
    for name, data in files.items():
        dst.writestr(name, data)
