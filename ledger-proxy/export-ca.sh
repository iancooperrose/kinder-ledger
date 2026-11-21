#!/bin/sh
# Prints the proxy's local root certificate (D-83). Each device trusts it once; it's valid for 10
# years and survives `down -v`.
#
#   docker compose exec proxy export-ca            # fingerprint, expiry and per-device steps
#   docker compose exec -T proxy export-ca --pem   # only the PEM
set -eu

src=/data/caddy/pki/authorities/local/root.crt
if [ ! -f "$src" ]; then
  echo "no root certificate yet at $src; start the proxy first (docker compose up -d --wait)" >&2
  exit 1
fi
if [ "${1:-}" = "--pem" ]; then
  cat "$src"
  exit 0
fi
fingerprint="$(openssl x509 -in "$src" -noout -fingerprint -sha256 | cut -d= -f2)"
expires="$(openssl x509 -in "$src" -noout -enddate | cut -d= -f2)"
host="${DEFAULT_SNI:-localhost}"
port="${HTTPS_PORT:-8050}"
cat <<EOT
SHA-256 fingerprint: $fingerprint
Valid until: $expires

Trust it once on each device (check the fingerprint matches):
  Phone    open https://$host:$port/kinder-ledger-ca.crt, accept the browser warning once, download
           the certificate, check the fingerprint, then install it:
           iPhone: Settings > Profile Downloaded > Install; then Settings > General > About >
                   Certificate Trust Settings > turn it on
           Android: Settings > Security > Encryption & credentials > Install a certificate > CA certificate
  Mac      docker compose exec -T proxy export-ca --pem > kinder-ledger-ca.crt
           then double-click the file > Keychain Access > open it > Trust > "Always Trust"
  Windows  save the same file > double-click > Install Certificate > Local Machine >
           "Trusted Root Certification Authorities"
EOT
