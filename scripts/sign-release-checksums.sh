#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RELEASE_DIR="${ROOT_DIR}/app/build/outputs/apk/release"
PUBKEY="${ROOT_DIR}/security/release-signing-pubkey.pem"
CERT_PEM="${ROOT_DIR}/security/release-signing-cert.pem"

APK_PATH="$(ls -1 "${RELEASE_DIR}"/TG-WS-Proxy-v*-release.apk 2>/dev/null | head -n 1 || true)"
if [[ -z "${APK_PATH}" || ! -f "${APK_PATH}" ]]; then
    echo "Release APK not found in ${RELEASE_DIR}" >&2
    exit 1
fi

APK_NAME="$(basename "${APK_PATH}")"
SUMS_PATH="${RELEASE_DIR}/SHA256SUMS"
SIG_PATH="${RELEASE_DIR}/SHA256SUMS.sig"

(
    cd "${RELEASE_DIR}"
    shasum -a 256 "${APK_NAME}" > "SHA256SUMS"
    shasum -a 256 -c "SHA256SUMS"
)

# Sign SHA256SUMS using the APK release keystore's RSA private key via temporary PKCS12 in 0700 tempdir
python3 - "${ROOT_DIR}" "${SUMS_PATH}" "${SIG_PATH}" <<'PY'
import os, pathlib, subprocess, sys, tempfile

root = pathlib.Path(sys.argv[1])
sums_path = pathlib.Path(sys.argv[2])
sig_path = pathlib.Path(sys.argv[3])

props = {}
for line in (root / "local.properties").read_text().splitlines():
    if "=" in line and not line.strip().startswith("#"):
        k, v = line.split("=", 1)
        props[k.strip()] = v.strip()

with tempfile.TemporaryDirectory() as tmp:
    os.chmod(tmp, 0o700)
    p12_path = pathlib.Path(tmp) / "tmp.p12"
    key_path = pathlib.Path(tmp) / "tmp.key"

    subprocess.run([
        "keytool", "-importkeystore",
        "-srckeystore", str(root / props["KEYSTORE_FILE"]),
        "-srcstoretype", "JKS",
        "-srcstorepass", props["KEYSTORE_PASSWORD"],
        "-srcalias", props["KEY_ALIAS"],
        "-srckeypass", props["KEY_PASSWORD"],
        "-destkeystore", str(p12_path),
        "-deststoretype", "PKCS12",
        "-deststorepass", "tmp-export-pass",
        "-noprompt",
    ], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    subprocess.run([
        "openssl", "pkcs12",
        "-in", str(p12_path),
        "-nocerts", "-nodes",
        "-passin", "pass:tmp-export-pass",
        "-out", str(key_path),
    ], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    subprocess.run([
        "openssl", "dgst", "-sha256",
        "-sign", str(key_path),
        "-out", str(sig_path),
        str(sums_path),
    ], check=True)
PY

# Verify detached signature against the pinned public key
openssl dgst -sha256 -verify "${PUBKEY}" -signature "${SIG_PATH}" "${SUMS_PATH}"

# Verify APK signature v2/v3 and certificate digest
APKSIGNER="$(ls -1 "${HOME}"/Library/Android/sdk/build-tools/*/apksigner 2>/dev/null | tail -n 1 || true)"
if [[ -n "${APKSIGNER}" ]]; then
    "${APKSIGNER}" verify --verbose --print-certs "${APK_PATH}"
fi

cp -f "${CERT_PEM}" "${RELEASE_DIR}/release-signing-cert.pem"
cp -f "${PUBKEY}" "${RELEASE_DIR}/release-signing-pubkey.pem"

echo "Generated:"
echo "  ${SUMS_PATH}"
echo "  ${SIG_PATH}"
