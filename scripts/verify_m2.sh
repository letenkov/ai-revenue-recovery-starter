#!/bin/sh
# Local technical acceptance, synthetic data only. No AI or external business systems.
set -eu
cd "$(dirname "$0")/.."
./scripts/test_postgres.sh
echo 'PASS: PostgreSQL persistence and runtime role'
./scripts/verify_m1.sh
./scripts/verify_ui.sh
echo 'PASS: M2 synthetic acceptance without AI'
