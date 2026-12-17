#!/bin/sh
# One private workspace per manual UAT session, using only committed build inputs.
set -eu
cd "$(dirname "$0")/.."
mkdir -p .rr-local
work=$(mktemp -d "$PWD/.rr-local/rr-uat-XXXXXXXX")
revision=$(git rev-parse HEAD)
git archive --output="$work/source.tar" "$revision" compose.yaml compose.ui.yaml infra/postgres \
  backend/src backend/.mvn backend/mvnw backend/pom.xml frontend/src frontend/test \
  frontend/index.html frontend/package.json frontend/package-lock.json frontend/tsconfig.json \
  fixtures contracts scripts/ui.sh scripts/uat_receipts.py docs/07-quality/09-uat-record.md
tar -xf "$work/source.tar" -C "$work"
rm "$work/source.tar"
mv "$work/docs/07-quality/09-uat-record.md" "$work/UAT.md"
printf '%s\n' "$revision" > "$work/BUILD"
cat > "$work/uat" <<'SH'
#!/bin/sh
set -eu
cd "$(dirname "$0")"
umask 077
RR_UI_PROJECT=$(basename "$PWD" | tr '[:upper:]' '[:lower:]')
case "$RR_UI_PROJECT" in rr-uat-????????) ;; *) exit 2 ;; esac
export RR_UI_PROJECT RR_UI_PORT="${RR_UI_PORT:-18450}"
case "${1:-}" in
  up) ./scripts/ui.sh up && python3 scripts/uat_receipts.py ;;
  down|inspect|extract|draft|tools) ./scripts/ui.sh "$@" ;;
  *) echo 'Usage: ./uat up|down|inspect|extract|draft|tools' >&2; exit 2 ;;
esac
SH
chmod +x "$work/uat"
printf '%s\n' "$work"
