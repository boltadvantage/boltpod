#!/bin/bash
# Builds BoltPod. "./build.sh" makes a debug APK; "./build.sh release" makes the signed release APK.
# The release key lives outside the repo (~/.android/boltpod-release.jks) and its password in the
# macOS Keychain (service "boltpod-release-keystore"). Requires JDK 21.
set -euo pipefail
cd "$(dirname "$0")"
if [ -d /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ]; then
  export JAVA_HOME="${JAVA_HOME_21:-/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home}"
fi
mkdir -p out
if [ "${1:-debug}" = "release" ]; then
  export ORG_GRADLE_PROJECT_releaseStoreFile="${BOLTPOD_KEYSTORE:-$HOME/.android/boltpod-release.jks}"
  export ORG_GRADLE_PROJECT_releaseStorePassword="${BOLTPOD_KEYSTORE_PASSWORD:-$(security find-generic-password -s boltpod-release-keystore -w)}"
  export ORG_GRADLE_PROJECT_releaseKeyAlias="boltpod"
  export ORG_GRADLE_PROJECT_releaseKeyPassword="$ORG_GRADLE_PROJECT_releaseStorePassword"
  ./gradlew :app:assemblePlayRelease --console=plain -q
  cp app/build/outputs/apk/play/release/app-play-release.apk out/BoltPod.apk
else
  ./gradlew :app:assemblePlayDebug --console=plain -q
  cp app/build/outputs/apk/play/debug/app-play-debug.apk out/BoltPod-debug.apk
fi
ls -lh out
