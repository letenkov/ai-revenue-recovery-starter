#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
actionlint .github/workflows/ci.yml
shellcheck -S error scripts/*.sh scripts/ci/*.sh infra/demo/*.sh
python3 -m compileall -q scripts/*.py scripts/ci/*.py
python3 scripts/ci/test_report.py
python3 scripts/test_load_baseline.py
python3 scripts/test_prepare_uat.py
node --test scripts/test_backup.mjs
npm ci --prefix scripts/ci --ignore-scripts --no-audit --no-fund
node scripts/ci/contracts.mjs
python3 scripts/verify_fixtures.py
# Never include a developer's ignored local credentials or print matched secrets.
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
git ls-files -z > "$work/files"
mkdir "$work/tracked"
tar -cf "$work/source.tar" --null -T "$work/files"
tar -xf "$work/source.tar" -C "$work/tracked"
trivy fs --scanners secret --disable-telemetry --skip-version-check --offline-scan \
  --format json --output "$work/scan.json" --exit-code 1 "$work/tracked" || {
    echo 'Secret scan failed. Inspect the tracked files locally.' >&2
    exit 1
  }
