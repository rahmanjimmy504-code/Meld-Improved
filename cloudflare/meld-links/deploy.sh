#!/usr/bin/env bash
#
# Deploy the Meld link worker with curl — no wrangler, no Node, no workerd.
#
# wrangler cannot run on Termux: Cloudflare publishes no Android build of `workerd`, and it
# aborts with "Unsupported platform: android arm64 LE". The Workers REST API needs nothing
# but curl, which Termux has.
#
# If you would rather skip tokens entirely, create the worker in the Cloudflare dashboard
# and paste src/index.js into its editor — same result, no API credentials. See
# docs/meld-links.md.
#
# Usage:
#   export CLOUDFLARE_API_TOKEN=...      # one permission: Account > Workers Scripts > Edit
#   export CLOUDFLARE_ACCOUNT_ID=...
#   ./cloudflare/meld-links/deploy.sh [worker-name]
#
# The worker name determines the hostname: <name>.<account-subdomain>.workers.dev

set -euo pipefail

WORKER_NAME="${1:-meld-links}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SOURCE="$SCRIPT_DIR/src/index.js"

if [[ ! -f "$SOURCE" ]]; then
  echo "Missing $SOURCE" >&2
  exit 1
fi

: "${CLOUDFLARE_API_TOKEN:?Set CLOUDFLARE_API_TOKEN (see docs/meld-links.md)}"
: "${CLOUDFLARE_ACCOUNT_ID:?Set CLOUDFLARE_ACCOUNT_ID}"

# Refuse to deploy a placeholder fingerprint: that silently breaks app-link verification
# with no error anywhere, which is the worst possible failure mode.
if grep -q "REPLACE_WITH_RELEASE_CERT_SHA256" "$SOURCE"; then
  echo "src/index.js still has the placeholder fingerprint." >&2
  echo "Fill in FINGERPRINTS with the SHA-256 from 'apksigner verify --print-certs'," >&2
  echo "or Android will refuse to open your links and will not say why." >&2
  exit 1
fi

echo "Deploying '$WORKER_NAME' from $SOURCE"

# The body is a multipart upload: `metadata` (JSON) plus the module itself. `main_module`
# is required when the script is an ES module (export default { fetch }).
response=$(
  curl -sS -X PUT \
    "https://api.cloudflare.com/client/v4/accounts/${CLOUDFLARE_ACCOUNT_ID}/workers/scripts/${WORKER_NAME}" \
    -H "Authorization: Bearer ${CLOUDFLARE_API_TOKEN}" \
    -F "metadata={\"main_module\":\"index.js\",\"compatibility_date\":\"2026-01-01\"};type=application/json" \
    -F "index.js=@${SOURCE};type=application/javascript+module" \
    -w '\n%{http_code}'
)

http_code=$(printf '%s' "$response" | tail -n1)
body=$(printf '%s' "$response" | sed '$d')

if [[ "$http_code" != "200" ]]; then
  echo "Deploy failed (HTTP $http_code):" >&2
  echo "$body" >&2
  exit 1
fi

echo "Deployed."

# Enable the public *.workers.dev route. Without this the script exists but is unreachable.
curl -sS -X POST \
  "https://api.cloudflare.com/client/v4/accounts/${CLOUDFLARE_ACCOUNT_ID}/workers/scripts/${WORKER_NAME}/subdomain" \
  -H "Authorization: Bearer ${CLOUDFLARE_API_TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"enabled":true}' \
  -o /dev/null -w 'workers.dev route: %{http_code}\n'

echo
echo "Now check it before touching the app:"
echo "  curl -i https://${WORKER_NAME}.<your-subdomain>.workers.dev/.well-known/assetlinks.json"
echo
echo "You want: 200, content-type: application/json, and your fingerprint in the body."
