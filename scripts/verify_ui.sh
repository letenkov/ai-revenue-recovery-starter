#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
RR_UI_PROJECT="rr-ui-test-$(openssl rand -hex 6)"
RR_UI_PORT=${RR_TEST_UI_PORT:-18443}
RR_UID=$(id -u)
RR_GID=$(id -g)
export RR_UI_PROJECT RR_UI_PORT RR_UID RR_GID
cleanup() {
  docker compose -p "$RR_UI_PROJECT" -f compose.yaml -f compose.ui.yaml --env-file .rr-local/demo.env down -v --rmi local
}
trap cleanup EXIT
./scripts/ui.sh up
python3 - .rr-local/demo.zip .rr-local/receipts.zip <<'PY'
import hashlib, json, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as src:
    manifest = json.loads(src.read("manifest.json"))
    files = {name: src.read(name) for name in manifest["files"]}
manifest["snapshot_id"] = "DEMO-2026-11-receipts"
files["invoices.csv"] = files["invoices.csv"].rstrip(b"\r\n") + b"\r\nI-extra,C-A,2026-11,100000.01,ACTIVE\r\n"
files["payments.csv"] = files["payments.csv"].rstrip(b"\r\n") + (
    b"\r\nextra-1,I-extra,60000.00,2026-12-15\r\nextra-2,I-extra,40000.01,2026-12-15\r\n")
manifest["files"] = {name: hashlib.sha256(data).hexdigest() for name, data in files.items()}
with zipfile.ZipFile(sys.argv[2], "w", zipfile.ZIP_DEFLATED) as dst:
    dst.writestr("manifest.json", json.dumps(manifest))
    for name, data in files.items():
        dst.writestr(name, data)
PY
(cd frontend && npm run test:browser)
python3 scripts/check_m2_restore.py
