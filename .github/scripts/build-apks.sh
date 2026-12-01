#!/usr/bin/env bash
# Builds the app and test APKs for the emulator jobs (ci.yml starts it in the background; the result
# goes to build/apk-build.status for wait-apk-build.sh). Maven Central rate-limits GitHub runners
# (HTTP 429, 1 Dec 2026), and Gradle then keeps the jars it could not fetch as missing: the job's
# Gradle cache, saved even when the job fails, brought "Could not find netty-*.jar" back on every
# re-run of the same commit. So when dependencies could not be fetched, it waits and tries once more
# with --refresh-dependencies, which asks the repositories again instead of trusting the cache.
set -uo pipefail
mkdir -p build
tasks=(:app:assembleDebug :app:assembleDebugAndroidTest --stacktrace)
./gradlew "${tasks[@]}" > build/apk-build.log 2>&1
code=$?
if [ "$code" != 0 ] && grep -qE 'Could not (find|download|GET|resolve) .*|status code 429' build/apk-build.log; then
  echo "Dependencies could not be fetched; trying again in 60 s with --refresh-dependencies." >> build/apk-build.log
  sleep 60
  mv build/apk-build.log build/apk-build.first.log
  ./gradlew "${tasks[@]}" --refresh-dependencies > build/apk-build.log 2>&1
  code=$?
fi
echo "$code" > build/apk-build.status
