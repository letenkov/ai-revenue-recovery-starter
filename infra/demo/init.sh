#!/bin/sh
# Private operator volume is the source of truth. Only copy each service's own credentials.
set -eu
umask 077
cd /private
if [ ! -d current ]; then
  tmp=$(mktemp -d ./init.XXXXXXXX)
  (
    cd "$tmp"
    for name in postgres migrator runtime tls-password; do
      openssl rand -hex 24 > "$name"
    done
    for role in ADMIN CONTROLLER ANALYST AUDITOR; do
      openssl rand -hex 32 > "$role"
    done
    keytool -genkeypair -alias local -keystore server.p12 -storetype PKCS12 \
      -storepass:file tls-password -keyalg RSA -dname CN=localhost -ext SAN=ip:127.0.0.1 -validity 365
  )
  mv "$tmp" current
fi
cd current
# The login form reads the role prefix. Upgrade legacy bare tokens once,
# keeping their random component and deriving the API hashes from the exact UI values.
printf '[' > identities.new
for role in ADMIN CONTROLLER ANALYST AUDITOR; do
  token=$(cat "$role")
  case "$token" in
    "$role"-*) secret=${token#*-} ;;
    *) secret=$token ;;
  esac
  case "$secret" in *[!0-9a-f]*) exit 1 ;; esac
  test "${#secret}" -eq 64
  if [ "$token" = "$secret" ]; then
    token="$role-$secret"
    printf '%s\n' "$token" > "$role.new"
    mv "$role.new" "$role"
  fi
  hash=$(printf '%s' "$token" | sha256sum | cut -d' ' -f1)
  actor=$(printf '%s' "$role" | tr '[:upper:]' '[:lower:]')
  [ "$role" = ADMIN ] || printf ',' >> identities.new
  printf '{"tenant":"DEMO","actor":"demo-%s","role":"%s","sha256":"%s"}' "$actor" "$role" "$hash" >> identities.new
done
printf ']\n' >> identities.new
mv identities.new identities
for name in postgres migrator runtime; do
  install -m 400 "$name" "/database/$name"
done
install -m 400 -o 10001 migrator /migration/password
install -m 400 -o 10001 runtime /runtime/password
install -m 400 -o 10001 identities tls-password server.p12 /runtime/
