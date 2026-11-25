/**
 * Meld link handler — a Cloudflare Worker.
 *
 * Serves two things on one hostname:
 *
 *   /.well-known/assetlinks.json   Android's Digital Asset Links file, which is how the app
 *                                  earns the right to open https:// links.
 *   /m?d=<payload>                 The landing page a shared playlist link lands on.
 *
 * **Why a landing page and not a redirect.** Chrome routinely ignores a 30x into an
 * `intent://` URL because no user gesture is attached to it. A page with a button always
 * works, and one page serves both short and long playlists — so there is no second code path
 * that only runs above some track count.
 *
 * **The payload is never decoded here.** It is produced by `MeldPlaylistCodec` on the device
 * and consumed by `MeldDeeplink.decode` there. Interpreting it in JavaScript would create a
 * second implementation of the format, which would drift from the Kotlin one — so this file
 * treats it as an opaque string, end to end.
 *
 * Deployed with the REST API (see docs/meld-links.md); `wrangler` cannot run on Termux
 * because Cloudflare publishes no Android build of `workerd`.
 */

/** Must match `applicationId` in app/build.gradle.kts. Debug builds append ".debug". */
const PACKAGE = "com.meld.app";

/**
 * SHA-256 of the signing certificate, uppercase hex with colons.
 * Not a secret: it is public information, and it is present in every APK's signature block.
 */
const FINGERPRINTS = [
  "REPLACE_WITH_RELEASE_CERT_SHA256",
];

const STORE_URL = `https://play.google.com/store/apps/details?id=${PACKAGE}`;

export default {
  async fetch(request) {
    const url = new URL(request.url);

    if (url.pathname === "/.well-known/assetlinks.json") {
      return assetLinks();
    }

    if (url.pathname === "/m" || url.pathname === "/m/") {
      return landing(url);
    }

    // A bare visit to the root should say what this host is, not 404 — people will
    // occasionally try it after seeing a link.
    if (url.pathname === "/") {
      return new Response("Meld playlist links.", {
        headers: { "content-type": "text/plain; charset=utf-8" },
      });
    }

    return new Response("Not found", { status: 404 });
  },
};

function assetLinks() {
  const body = JSON.stringify([
    {
      relation: ["delegate_permission/common.handle_all_urls"],
      target: {
        namespace: "android_app",
        package_name: PACKAGE,
        sha256_cert_fingerprints: FINGERPRINTS,
      },
    },
  ]);

  return new Response(body, {
    headers: {
      // Must be exactly application/json; anything else (text/plain included) makes the
      // verifier reject the file without any on-device hint.
      "content-type": "application/json",
      "cache-control": "public, max-age=3600",
    },
  });
}

function landing(url) {
  const payload = url.searchParams.get("d");
  if (!payload) {
    return new Response("That link has no playlist in it.", {
      status: 400,
      headers: { "content-type": "text/plain; charset=utf-8" },
    });
  }

  // base64url is [A-Za-z0-9_-] only, so it cannot contain '#', '&' or '/', which means it
  // survives being placed in an intent URI unescaped. Guarded anyway: a malformed link from
  // a mangling chat app should 400, not travel into the app as a broken payload.
  if (!/^[A-Za-z0-9_-]+$/.test(payload)) {
    return new Response("That link is damaged.", {
      status: 400,
      headers: { "content-type": "text/plain; charset=utf-8" },
    });
  }

  const intentUrl =
    `intent://import?data=${payload}` +
    `#Intent;scheme=meld;package=${PACKAGE};` +
    `S.browser_fallback_url=${encodeURIComponent(STORE_URL)};end`;

  const html = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex">
<title>Open in Meld</title>
<style>
  :root { color-scheme: dark }
  body{margin:0;min-height:100vh;display:grid;place-items:center;background:#101014;
       color:#eee;text-align:center;font:16px/1.5 system-ui,-apple-system,sans-serif}
  .card{padding:32px;max-width:22rem}
  h1{font-size:1.25rem;margin:0 0 8px;font-weight:600}
  p{color:#98a0a8;margin:0 0 24px;font-size:.9rem}
  a{display:inline-block;padding:14px 28px;border-radius:999px;background:#7c5cff;
    color:#fff;text-decoration:none;font-weight:600}
  a:active{transform:scale(.98)}
</style>
</head>
<body>
  <div class="card">
    <h1>Meld playlist</h1>
    <p>Open this playlist in Meld. You'll need the app installed.</p>
    <a id="open" href="${escapeAttribute(intentUrl)}">Open in Meld</a>
  </div>
<script>
  // Best effort: many browsers need the tap, so the button is the real path and this
  // only saves a step where it is allowed.
  setTimeout(function () {
    try { document.getElementById("open").click(); } catch (e) {}
  }, 80);
</script>
</body>
</html>`;

  return new Response(html, {
    headers: {
      "content-type": "text/html; charset=utf-8",
      // The playlist is in the URL. Without this, anything the page touched would receive
      // the whole payload in a Referer header.
      "referrer-policy": "no-referrer",
      "cache-control": "no-store",
      "x-content-type-options": "nosniff",
    },
  });
}

/** Escape for interpolation into an HTML attribute. */
function escapeAttribute(value) {
  return value
    .replace(/&/g, "&amp;")
    .replace(/"/g, "&quot;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;");
}
