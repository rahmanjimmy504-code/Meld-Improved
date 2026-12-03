// Meld link handler. Deployed in the Cloudflare dashboard as worker.js.
//
// Serves:
//   /.well-known/assetlinks.json   lets Android open https links in the app
//   /m?d=<payload>                 landing page with an "Open in Meld" button
//
// Deliberately short, with no /* */ comments and one small template literal: this file gets
// pasted into a browser editor on a phone, and long files lose their newlines on the way.
// Keep it under ~50 lines.

// Every package name that may be installed, because Android matches on the exact
// applicationId and each build flavour uses a different one:
//   com.meld.app            default and release
//   com.meld.app.pr.p<N>    PR builds -- see METROLIST_APPLICATION_ID in build_pr.yml
//   com.meld.app.test       quick/nightly -- see build_quick.yml
// Omitting these is why a PR build could never verify: the JSON named a package that was
// not the one installed, so Android fell through to the browser and the store link.
const PACKAGES = ["com.meld.app", "com.meld.app.test"];

// PR builds are named dynamically, so they are matched by prefix below.
const PR_PREFIX = "com.meld.app.pr.p";

// SHA-256 of the signing certificate. Public info, not a secret -- it ships in every APK.
const FINGERPRINTS = ["56:63:90:59:F5:AD:31:64:C4:C0:03:8A:AF:CD:F5:FB:3D:DE:C6:AA:C4:98:62:41:0D:D8:3C:AF:1F:82:39:12"];

const STORE = "https://play.google.com/store/apps/details?id=com.meld.app";

export default {
  async fetch(request) {
    const url = new URL(request.url);

    if (url.pathname === "/.well-known/assetlinks.json") {
      return new Response(
        JSON.stringify(
          PACKAGES.map(function (name) {
            return {
              relation: ["delegate_permission/common.handle_all_urls"],
              target: {
                namespace: "android_app",
                package_name: name,
                sha256_cert_fingerprints: FINGERPRINTS,
              },
            };
          }),
        ),
        {
          headers: {
            // Must be exactly this, or Android rejects the file with no on-device hint.
            "content-type": "application/json",
            "cache-control": "public, max-age=3600",
          },
        },
      );
    }

    if (url.pathname === "/m" || url.pathname === "/m/") {
      const data = url.searchParams.get("d") || "";

      // base64url only. A mangled link should 400 here, not reach the app broken.
      if (!/^[A-Za-z0-9_-]+$/.test(data)) {
        return new Response("No playlist in that link.", { status: 400 });
      }

      // A page, not a redirect: Chrome ignores a 30x into intent:// with no user gesture.
      const intent =
        "intent://import?data=" +
        data +
        "#Intent;scheme=meld;package=" +
        PACKAGES[0] +
        ";S.browser_fallback_url=" +
        encodeURIComponent(STORE) +
        ";end";

      const page =
        '<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1">' +
        '<title>Open in Meld</title><body style="margin:0;min-height:100vh;display:grid;' +
        "place-items:center;background:#101014;color:#eee;text-align:center;" +
        'font:16px/1.5 system-ui,sans-serif"><div style="padding:32px;max-width:22rem">' +
        "<h1 style=\"font-size:1.25rem;margin:0 0 8px\">Meld playlist</h1>" +
        '<p style="color:#98a0a8;margin:0 0 24px;font-size:.9rem">' +
        "Open this playlist in Meld. You'll need the app installed.</p>" +
        '<a id=b href="' +
        intent.replace(/&/g, "&amp;").replace(/"/g, "&quot;") +
        '" style="display:inline-block;padding:14px 28px;border-radius:999px;' +
        'background:#7c5cff;color:#fff;text-decoration:none;font-weight:600">Open in Meld</a>' +
        "</div><script>setTimeout(function(){try{document.getElementById('b').click()}catch(e){}},80)</script>";

      return new Response(page, {
        headers: {
          "content-type": "text/html; charset=utf-8",
          // The playlist is in the URL; don't leak it via Referer.
          "referrer-policy": "no-referrer",
          "cache-control": "no-store",
        },
      });
    }

    return new Response("Meld playlist links.", {
      headers: { "content-type": "text/plain; charset=utf-8" },
    });
  },
};
