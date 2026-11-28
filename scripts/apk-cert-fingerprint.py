#!/usr/bin/env python3
"""Print an APK signing certificate's SHA-256 — the value assetlinks.json needs.

Run it on an APK you already have:

    python3 scripts/apk-cert-fingerprint.py /path/to/Meld-Improved.apk

Python 3 only. No Android SDK, no apksigner, no keystore, no secrets — which is what makes
it usable on a phone in Termux, where none of those are available.

How it works: the v1 signature is a PKCS#7 SignedData blob in META-INF/*.RSA. Inside it, the
`certificates` field is a `[0] IMPLICIT SET OF Certificate` — DER context tag 0xa0 — whose
first child is the signing certificate. That child is hashed whole, exactly as
`apksigner --print-certs` does.

A build signed v2-only has no such block; this says so rather than printing a wrong value.
A wrong fingerprint is the worst possible output here, because Android rejects verification
silently and the app simply never opens links, with no error anywhere.
"""

import hashlib
import sys
import zipfile

# Context tag [0], constructed: introduces the certificates SET in PKCS#7 SignedData.
CERTS_TAG = 0xA0


def der_length(data: bytes, pos: int):
    """Read a DER length at `pos`. Returns (length, next_position)."""
    first = data[pos]
    pos += 1
    if first < 0x80:
        return first, pos
    count = first & 0x7F
    if count == 0 or count > 4:
        raise ValueError("unsupported length encoding")
    return int.from_bytes(data[pos : pos + count], "big"), pos + count


# X.509 v3 opens its TBSCertificate with the explicit version field: [0] { INTEGER 2 }.
# Absent for v1 certificates, which is why the serial check below is the fallback.
V3_VERSION = b"\xa0\x03\x02\x01\x02"


def looks_like_certificate(der: bytes) -> bool:
    """A Certificate is SEQUENCE { TBSCertificate, algorithm, BIT STRING }.

    The version tag lives inside the TBSCertificate, one level down, so it appears in the
    first few bytes rather than at a fixed offset.
    """
    if not der.startswith(b"\x30"):
        return False
    head = der[:16]
    if V3_VERSION in head:
        return True
    # v1 fallback: no version field, so the TBS content starts with the serial INTEGER.
    try:
        _, pos = der_length(der, 1)
        _, inner = der_length(der, pos + 1)
        return der[inner] == 0x02
    except (IndexError, ValueError):
        return False


def find_certificate(blob: bytes):
    """Return the first certificate inside the PKCS#7 certificates field, or None."""
    start = 0
    while True:
        idx = blob.find(bytes([CERTS_TAG]), start)
        if idx < 0:
            return None
        start = idx + 1
        try:
            length, pos = der_length(blob, idx + 1)
        except (IndexError, ValueError):
            continue

        # The first element inside the SET is the certificate we want.
        if pos >= len(blob) or blob[pos] != 0x30:
            continue
        try:
            cert_len, cert_body = der_length(blob, pos + 1)
        except (IndexError, ValueError):
            continue

        total = (cert_body - pos) + cert_len
        if total <= 0 or pos + total > len(blob):
            continue

        candidate = blob[pos : pos + total]
        if looks_like_certificate(candidate):
            return candidate
    return None


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__)
        return 2

    path = sys.argv[1]

    try:
        with zipfile.ZipFile(path) as apk:
            blocks = [
                name
                for name in apk.namelist()
                if name.upper().startswith("META-INF/")
                and name.upper().endswith((".RSA", ".EC", ".DSA"))
            ]
            if not blocks:
                print("No v1 signature block in this APK, so the certificate is not in the file.")
                print("Use a v1-signed APK, or take the value from the keystore instead:")
                print("  keytool -list -v -keystore release.jks -alias meld")
                return 1
            blob = apk.read(blocks[0])
    except FileNotFoundError:
        print(f"No such file: {path}")
        return 2
    except zipfile.BadZipFile:
        print(f"Not an APK (not a zip archive): {path}")
        return 2

    cert = find_certificate(blob)
    if cert is None:
        print("Could not locate the certificate in the signature block.")
        return 1

    digest = hashlib.sha256(cert).hexdigest().upper()
    print(":".join(digest[i : i + 2] for i in range(0, len(digest), 2)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
