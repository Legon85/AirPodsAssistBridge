#!/usr/bin/env bash
set -Eeuo pipefail

# Native Linux build for AirPods Assist Bridge.
# Signing credentials are stored with systemd-creds, bound to this VM's host key.
# Plaintext is piped directly to keytool/apksigner and is never written to disk.

fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

EXP_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd -- "$EXP_DIR/../.." && pwd)"
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
BUILD_TOOLS_VERSION="${ANDROID_BUILD_TOOLS_VERSION:-35.0.0}"
BUILD_TOOLS="$SDK_ROOT/build-tools/$BUILD_TOOLS_VERSION"
ANDROID_JAR="$SDK_ROOT/platforms/android-36/android.jar"
JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
export JAVA_HOME ANDROID_HOME="$SDK_ROOT" ANDROID_SDK_ROOT="$SDK_ROOT"
export PATH="$JAVA_HOME/bin:$BUILD_TOOLS:$SDK_ROOT/platform-tools:$PATH"

JAVAC="$JAVA_HOME/bin/javac"
KEYTOOL="$JAVA_HOME/bin/keytool"
AAPT="$BUILD_TOOLS/aapt"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"
SYSTEMD_CREDS="$(command -v systemd-creds || true)"

CLASSES_DIR="$EXP_DIR/classes"
DEX_DIR="$EXP_DIR/dex"
OUT_DIR="$EXP_DIR/build"
MANIFEST="$EXP_DIR/AndroidManifest.xml"
KEYSTORE="${AIRPODS_SIGNING_KEYSTORE:-$HOME/.config/airpodsassistbridge/experiment-signing.jks}"
KEYSTORE_ALIAS="bridge-experiment"
CREDENTIAL_NAME="airpodsassistbridge-signing-password"
CREDENTIAL_FILE="/etc/credstore.encrypted/$CREDENTIAL_NAME"
APK_UNSIGNED="$OUT_DIR/unsigned.apk"
APK_ALIGNED="$OUT_DIR/aligned.apk"
APK_FINAL="$OUT_DIR/AirPodsAssistBridge.apk"
EXPECTED_CERT_SHA256="a8d9ca2d2d06b38a6cc67c9d4b7c51c84029ba6e96b8cc61323ae31791dc93f9"
EXPECTED_PACKAGE="com.homelab.airpodsassistbridge"

for required in "$JAVAC" "$KEYTOOL" "$ANDROID_JAR" "$AAPT" "$D8" "$ZIPALIGN" "$APKSIGNER" "$MANIFEST"; do
    [[ -f "$required" || -x "$required" ]] || fail "Required build input missing: $required"
done
command -v zip >/dev/null 2>&1 || fail 'zip is required (install with: sudo apt install zip)'
command -v sudo >/dev/null 2>&1 || fail 'sudo is required to access the encrypted system credential.'
[[ -n "$SYSTEMD_CREDS" ]] || fail 'systemd-creds is required.'
[[ -d "$EXP_DIR/src" ]] || fail "Java source directory missing: $EXP_DIR/src"
[[ -f "$KEYSTORE" ]] || fail "Original signing keystore missing: $KEYSTORE"
sudo -n true || fail 'Non-interactive sudo is required for systemd-creds.'
sudo -n test -s "$CREDENTIAL_FILE" || fail "Encrypted signing credential is missing: $CREDENTIAL_FILE. Run scripts/provision-linux-signing-credential.ps1 once from Windows."

KEYSTORE_MODE="$(stat -c '%a' "$KEYSTORE")"
[[ "$KEYSTORE_MODE" == '600' ]] || fail "Keystore permissions must be 600; current mode is $KEYSTORE_MODE"

decrypt_signing_credential() {
    sudo -n "$SYSTEMD_CREDS" --name="$CREDENTIAL_NAME" decrypt "$CREDENTIAL_FILE" -
}

# Validate the original alias and certificate before compiling anything.
# The encrypted credential is decrypted only into the keytool stdin pipe.
if ! KEY_INFO="$(decrypt_signing_credential | "$KEYTOOL" -list -v -keystore "$KEYSTORE" -alias "$KEYSTORE_ALIAS" 2>&1)"; then
    printf '%s\n' "$KEY_INFO" | tail -n 8 >&2
    fail 'Could not open the signing keystore or alias using the encrypted system credential.'
fi
KEY_CERT_SHA256="$(printf '%s\n' "$KEY_INFO" | sed -nE 's/^[[:space:]]*SHA256: ([0-9A-Fa-f:]+)$/\1/p' | tr -d ':' | tr '[:upper:]' '[:lower:]' | head -n 1)"
unset KEY_INFO
[[ "$KEY_CERT_SHA256" == "$EXPECTED_CERT_SHA256" ]] || fail 'Keystore certificate does not match the published application identity.'
printf 'Signing identity verified: %s\n' "$KEY_CERT_SHA256"

# Clean only generated outputs belonging to this experiment.
rm -rf -- "$CLASSES_DIR" "$DEX_DIR"
mkdir -p -- "$CLASSES_DIR" "$DEX_DIR" "$OUT_DIR"
rm -f -- "$APK_UNSIGNED" "$APK_ALIGNED" "$APK_FINAL" "$APK_FINAL.idsig"

mapfile -d '' -t JAVA_SOURCES < <(find "$EXP_DIR/src" -type f -name '*.java' -print0 | sort -z)
[[ "${#JAVA_SOURCES[@]}" -ge 4 ]] || fail "Expected at least 4 Java source files; found ${#JAVA_SOURCES[@]}"

printf '%s\n' '=== JAVAC ==='
"$JAVAC" -encoding UTF-8 --release 8 -classpath "$ANDROID_JAR" -d "$CLASSES_DIR" "${JAVA_SOURCES[@]}"

mapfile -d '' -t CLASS_FILES < <(find "$CLASSES_DIR" -type f -name '*.class' -print0 | sort -z)
[[ "${#CLASS_FILES[@]}" -gt 0 ]] || fail 'javac produced no class files.'

printf '%s\n' '=== D8 ==='
"$D8" --lib "$ANDROID_JAR" --output "$DEX_DIR" "${CLASS_FILES[@]}"
[[ -s "$DEX_DIR/classes.dex" ]] || fail 'D8 did not produce classes.dex.'

printf '%s\n' '=== AAPT PACKAGE ==='
"$AAPT" package -f -M "$MANIFEST" -I "$ANDROID_JAR" -F "$APK_UNSIGNED"
[[ -s "$APK_UNSIGNED" ]] || fail 'aapt did not produce an APK.'

printf '%s\n' '=== ADD DEX ==='
(cd "$DEX_DIR" && zip -q "$APK_UNSIGNED" classes.dex)

printf '%s\n' '=== ZIPALIGN ==='
"$ZIPALIGN" -f 4 "$APK_UNSIGNED" "$APK_ALIGNED"

printf '%s\n' '=== SIGN APK ==='
# The encrypted credential is decrypted directly into the signer pipe.
# apksigner reads the keystore password first and key password second.
if ! SIGN_INFO="$(decrypt_signing_credential | sed -n 'p;p' | "$APKSIGNER" sign \
    --ks "$KEYSTORE" --ks-key-alias "$KEYSTORE_ALIAS" \
    --ks-pass stdin --key-pass stdin --out "$APK_FINAL" "$APK_ALIGNED" 2>&1)"; then
    printf '%s\n' "$SIGN_INFO" >&2
    rm -f -- "$APK_FINAL" "$APK_FINAL.idsig"
    fail 'apksigner failed; no signed APK was retained.'
fi
unset SIGN_INFO

printf '%s\n' '=== VERIFY SIGNATURE ==='
SIGNATURE_INFO="$("$APKSIGNER" verify --verbose --print-certs "$APK_FINAL" 2>&1)" || {
    rm -f -- "$APK_FINAL" "$APK_FINAL.idsig"
    printf '%s\n' "$SIGNATURE_INFO" >&2
    fail 'APK signature verification failed.'
}
printf '%s\n' "$SIGNATURE_INFO"
APK_CERT_SHA256="$(printf '%s\n' "$SIGNATURE_INFO" | sed -nE 's/.*SHA-256 digest: ([0-9A-Fa-f]+).*/\1/p' | tr '[:upper:]' '[:lower:]' | head -n 1)"
[[ "$APK_CERT_SHA256" == "$EXPECTED_CERT_SHA256" ]] || {
    rm -f -- "$APK_FINAL" "$APK_FINAL.idsig"
    fail 'Built APK certificate does not match the published application identity.'
}

printf '%s\n' '=== VERIFY PACKAGE ==='
BADGING="$("$AAPT" dump badging "$APK_FINAL")"
PACKAGE_LINE="$(printf '%s\n' "$BADGING" | grep -m 1 '^package:')"
printf '%s\n' "$PACKAGE_LINE"
[[ "$PACKAGE_LINE" == *"name='$EXPECTED_PACKAGE'"* ]] || fail 'Unexpected Android package ID.'

printf '%s\n' '=== BUILD ARTIFACT ==='
printf 'File: %s\nSize: %s bytes\nMode: %s\n' "$APK_FINAL" "$(stat -c %s "$APK_FINAL")" "$(stat -c %a "$APK_FINAL")"
sha256sum "$APK_FINAL"
printf 'Certificate SHA-256: %s\n' "$APK_CERT_SHA256"
printf '%s\n' 'BUILD SUCCESS'
