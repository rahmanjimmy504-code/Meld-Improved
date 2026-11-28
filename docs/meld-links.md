# Meld links: `https://` playlist links

Meld shares playlists as `meld://import?data=…`, which works when you paste it into Meld
itself. It does **not** work from a browser, a chat app, or a QR code — nothing on the system
resolves a custom scheme from those places.

An `https://` link fixes that. Android lets the app open one, but only after verifying that
the host and the app really belong together, via a file at
`/.well-known/assetlinks.json`. This directory holds the worker that serves it.

## Why `workers.dev` is enough

A Cloudflare `*.workers.dev` subdomain is a real host with real TLS, and the worker sets its
own content type and never redirects. That is everything Digital Asset Links checks. No
domain purchase is needed.

Use the **exact** subdomain in the manifest. A wildcard host cannot be verified.

## Setting it up

### 1. Get the signing certificate's SHA-256

It is printed by CI, in the `build` job, next to `Signing Certificate` / `certificate DN`.
Copy the `SHA256:` value (uppercase, colon-separated). It is public information — it is in
every APK's signature block — but it must be the certificate you actually ship with.

If you also want debug builds to open links, add the debug certificate as a second entry;
debug builds append `.debug` to the package name, so they also need their own block.

### 2. Deploy

**Fastest route: make the worker in the dashboard.** Workers & Pages → Create → Worker →
name it `meld-links` → Deploy. Then *Edit code*, paste in
`cloudflare/meld-links/src/index.js` (with your fingerprint filled in), and Deploy again.
Cloudflare gives you the `workers.dev` URL on that page. No token, no account ID, no CLI.

Use the script below instead if you would rather not paste code into a web page.

`wrangler` **does not work on Termux** — Cloudflare publishes no Android build of `workerd`,
and it fails with `Error: Unsupported platform: android arm64 LE`. Use the REST API instead:

**Pick the template, not individual permissions.** Dashboard → My Profile → API Tokens →
Create Token → **"Edit Cloudflare Workers"** → Continue → Create. That is the whole choice;
the template already contains the right scope, so there is nothing to tick by hand.

If you would rather do it manually, one permission is enough:

| Scope | Permission |
|---|---|
| Account → **Workers Scripts** | **Edit** |

Nothing else is required — the deploy script only uploads a script and turns on its
`workers.dev` route.

Then:

```bash
export CLOUDFLARE_ACCOUNT_ID=...   # Workers dashboard, right-hand column
export CLOUDFLARE_API_TOKEN=...
./cloudflare/meld-links/deploy.sh meld-links
```

### This deployment

Deployed and verified. Host: `meld-links.rahmanjimmy504.workers.dev`

Set that as `MELD_LINK_HOST` in `local.properties` to make the app emit https links:

```properties
MELD_LINK_HOST=meld-links.rahmanjimmy504.workers.dev
```

The script refuses to deploy while the fingerprint is still the placeholder, because that
failure is silent: the app simply never opens links and nothing reports why.

### 3. Verify before touching the app

```bash
curl -i https://meld-links.rahmanjimmy504.workers.dev/.well-known/assetlinks.json
```

You want all three:

- `HTTP/2 200` — not a 301, not a 404
- `content-type: application/json`
- your fingerprint in the body

Then the landing page:

```bash
curl -s "https://meld-links.rahmanjimmy504.workers.dev/m?d=abc" | head -5
```

### 4. After the app ships with the filter

```bash
adb shell pm get-app-links com.meld.app
```

You are looking for `verified`. `none` or `declined` means the JSON, the fingerprint, or a
redirect is wrong. To force a re-check after fixing something:

```bash
adb shell pm verify-app-links --re-verify com.meld.app
```

## Known ways this fails silently

| Cause | Symptom |
|---|---|
| Apex→`www` or "Always Use HTTPS" redirect in front of the file | verification fails, no error on device |
| `text/plain` content type | same |
| Fingerprint is the debug cert but the APK is release-signed | same |
| Package name mismatch (`com.meld.app` vs the `.debug` variant) | same |
| Stale cache after a fix | needs `--re-verify` |

Verification is per domain. Your existing `metrolist.cc` filter — a domain this fork does not
control — is expected to fail and does not prevent this one from succeeding.

## If you would rather not run a worker at all

Any static host will do the same job, and it is not a hosted product, just two files. Note
that the URL shape changes, so the manifest host and `MeldDeeplink` need matching edits.

Put at `/.well-known/assetlinks.json`:

```json
[{
  "relation": ["delegate_permission/common.handle_all_urls"],
  "target": {
    "namespace": "android_app",
    "package_name": "com.meld.app",
    "sha256_cert_fingerprints": ["YOUR:SHA:256:HERE"]
  }
}]
```

There is no way to make the landing page work without something server-side, so a static host
gives you app-links only, with no *Open in Meld* fallback for people who do not have the app.

## A third option: no `https` link at all

Sharing the `.meld` file directly (`ACTION_SEND`) already works, needs no host, and is the
most robust of the three. It is the right choice if links are only ever sent to people who
already have Meld.
