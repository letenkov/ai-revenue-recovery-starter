#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
out=artifacts/ci
mkdir -p "$out"
work=$(mktemp -d "$out/build.XXXXXX")
image="rr-ci-postgres:$(openssl rand -hex 8)"
cleanup() {
  docker image rm "$image" >/dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT

# Keep Maven credentials, settings, source documents and application data out of this build.
docker run --rm -v "$PWD/backend/pom.xml:/work/pom.xml:ro" -w /work \
  maven:3.9.9-eclipse-temurin-21@sha256:3a4ab3276a087bf276f79cae96b1af04f53731bec53fb2e651aca79e4b10211e \
  sh -ec 'mvn -B -ntp org.cyclonedx:cyclonedx-maven-plugin:2.9.1:makeBom -DoutputFormat=json -DincludeTestScope=false >&2
          cat target/bom.json' > "$work/backend.cdx.json"
(cd frontend && npm sbom --package-lock-only --offline --sbom-type=application --sbom-format=cyclonedx) > "$work/frontend.cdx.json"
docker build --tag "$image" infra/postgres
docker image inspect --format '{{.Id}}' "$image" > "$work/postgres-id.txt"
docker run --rm --network none --entrypoint postgres "$image" --version > "$work/postgres-version.txt"
docker run --rm --network none --entrypoint gosu "$image" --version > "$work/gosu-version.txt"
trivy image --image-src docker --skip-version-check --disable-telemetry --format cyclonedx \
  --offline-scan --skip-java-db-update --skip-db-update --output "$work/postgres.cdx.json" "$image"
python3 scripts/ci/report.py prepare "$work"
for app in backend frontend postgres; do
  trivy sbom --disable-telemetry --skip-version-check --no-progress --severity HIGH,CRITICAL \
    --format json --output "$work/$app.scan.json" "$work/$app.cdx.json"
done
python3 scripts/ci/report.py summarize "$work"
mv "$work"/*.json "$out/"
