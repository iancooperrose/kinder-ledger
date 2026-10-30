#!/usr/bin/env bash
# Copies the HTTPS proxy's local root certificate to certs/kinder-ledger-ca.crt and prints its
# fingerprint (D-83). Each device trusts it once; it's valid for 10 years and survives `down -v`.
#
#   ops/export-ca.sh
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
caddy_dir="${CADDY_DIR:-$root/certs/caddy}"
[[ "$caddy_dir" = /* ]] || caddy_dir="$root/$caddy_dir"
src="$caddy_dir/caddy/pki/authorities/local/root.crt"
out="$root/certs/kinder-ledger-ca.crt"

if [[ ! -f "$src" ]]; then
  echo "no root certificate yet at $src; start the stack first (docker compose up -d --wait)" >&2
  exit 1
fi
mkdir -p "$(dirname "$out")"
cp "$src" "$out"
fingerprint="$(openssl x509 -in "$out" -noout -fingerprint -sha256 | cut -d= -f2)"
expires="$(openssl x509 -in "$out" -noout -enddate | cut -d= -f2)"
cat <<EOT
Root certificate: $out
SHA-256 fingerprint: $fingerprint
Valid until: $expires

Trust it once on each device (check the fingerprint matches):
  Mac      double-click the file > Keychain Access adds it > open it > Trust > "Always Trust";
           or: sudo security add-trusted-cert -d -r trustRoot -k /Library/Keychains/System.keychain "$out"
  iPhone   in Safari open http://<this Mac>:8080/kinder-ledger-ca.crt > Allow > Settings > Profile
           Downloaded > Install; then Settings > General > About > Certificate Trust Settings > turn it on
  Android  download the same URL > Settings > Security > Encryption & credentials > Install a
           certificate > CA certificate
  Windows  double-click the file > Install Certificate > Local Machine > "Trusted Root Certification Authorities"
EOT
