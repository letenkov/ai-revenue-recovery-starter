#!/bin/sh
set -eu
DB_PASSWORD=$(cat /credentials/password)
export DB_PASSWORD
if [ "$1" = serve-container ]; then
  RR_API_IDENTITIES=$(cat /credentials/identities)
  SERVER_SSL_KEY_STORE_PASSWORD=$(cat /credentials/tls-password)
  export RR_API_IDENTITIES SERVER_SSL_KEY_STORE_PASSWORD
fi
exec java -jar /app.jar "$@"
