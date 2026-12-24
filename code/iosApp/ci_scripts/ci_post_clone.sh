#!/bin/bash
#
# Xcode Cloud runs this after cloning, before xcodebuild. It supplies what the "Compile Kotlin
# Framework" build phase needs and a fresh cloud machine lacks: a JDK and local.properties. It also
# supplies the gitignored GoogleService-Info.plist.
# Xcode Cloud finds it by name and location (ci_scripts/ beside the .xcodeproj, executable bit set).
#
set -euo pipefail

# Same vendor and major version as gradle/gradle-daemon-jvm.properties, so Gradle reuses this JDK
# for its daemon instead of downloading a second one. Change both together.
JDK_VERSION="21.0.13.1.2"
case "$(uname -m)" in
  arm64) JDK_ARCH="aarch64"; JDK_SHA256="3e566c5b2760dc4f2199ac68b09a1b7c5381f228a336f3514a1aad4c113d474a" ;;
  *)     JDK_ARCH="x64";     JDK_SHA256="83095d9de2fe412151eede49e0373eeb5290bc0b82cc60cedb35e1da2d0a5ecc" ;;
esac

CODE_DIR="$(cd "$(dirname "$0")/../.." && pwd)"

# Without this file the archive fails minutes later, in the Crashlytics upload phase, with an error that
# does not name it. Checked before the JDK download so a bad setting stops the build at once. The
# messages never print the value.
PLIST="$CODE_DIR/iosApp/iosApp/GoogleService-Info.plist"
if [ ! -f "$PLIST" ]; then
  if [ -z "${GOOGLE_SERVICE_INFO_PLIST_BASE64:-}" ]; then
    echo "error: GOOGLE_SERVICE_INFO_PLIST_BASE64 is not set in the Xcode Cloud workflow (see iosApp/AGENTS.md)" >&2
    exit 1
  fi
  if ! printf '%s' "$GOOGLE_SERVICE_INFO_PLIST_BASE64" | base64 --decode > "$PLIST" 2>/dev/null \
    || [ "$(plutil -extract BUNDLE_ID raw "$PLIST" 2>/dev/null)" != "app.splitevenly" ] \
    || ! plutil -extract GOOGLE_APP_ID raw "$PLIST" >/dev/null 2>&1; then
    rm -f "$PLIST"
    echo "error: GOOGLE_SERVICE_INFO_PLIST_BASE64 is not Evenly's GoogleService-Info.plist in base64" >&2
    exit 1
  fi
fi

# Variables exported here do not reach the build phases, so JAVA_HOME would be lost. macOS's
# /usr/bin/java searches this folder by itself, which needs no variable and no sudo.
JVM_DIR="$HOME/Library/Java/JavaVirtualMachines"
JDK_DIR="$JVM_DIR/amazon-corretto-21.jdk"

if [ ! -d "$JDK_DIR" ]; then
  echo "Installing Amazon Corretto $JDK_VERSION ($JDK_ARCH)"
  TMP="$(mktemp -d)"
  trap 'rm -rf "$TMP"' EXIT
  curl --fail --silent --show-error --location --retry 3 --output "$TMP/jdk.tar.gz" \
    "https://corretto.aws/downloads/resources/$JDK_VERSION/amazon-corretto-$JDK_VERSION-macosx-$JDK_ARCH.tar.gz"
  echo "$JDK_SHA256  $TMP/jdk.tar.gz" | shasum -a 256 --check
  tar -xzf "$TMP/jdk.tar.gz" -C "$TMP"
  mkdir -p "$JVM_DIR"
  mv "$TMP/amazon-corretto-21.jdk" "$JDK_DIR"
fi
"$JDK_DIR/Contents/Home/bin/java" -version

# local.properties is gitignored, and :shared bakes the PostHog key from it into the app. An empty key
# still compiles, so warn loudly rather than ship a build that silently reports nothing.
if [ ! -f "$CODE_DIR/local.properties" ]; then
  if [ -n "${POSTHOG_API_KEY:-}" ]; then
    printf 'posthog.apiKey=%s\n' "$POSTHOG_API_KEY" > "$CODE_DIR/local.properties"
  else
    echo "warning: POSTHOG_API_KEY is not set in the Xcode Cloud workflow; this build has no analytics"
  fi
fi
