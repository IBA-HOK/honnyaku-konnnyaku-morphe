#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
if [[ -n ${JAVA_HOME:-} ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT

# Compile the real service, lane bookkeeping, language catalog and protected
# text, but replace Android, preferences, model and native engine with the
# host-side stubs/mocks below. No Android SDK, APK, device or model is used.
javac -encoding UTF-8 -sourcepath tests/service -d "$out" \
  tests/service/android-stubs/android/app/Service.java \
  tests/service/android-stubs/android/content/Context.java \
  tests/service/android-stubs/android/content/Intent.java \
  tests/service/android-stubs/android/os/*.java \
  tests/service/mocks/Engine.java \
  tests/service/mocks/HkmPrefs.java \
  tests/service/mocks/LanguageSettings.java \
  tests/service/mocks/Models.java \
  tests/service/TranslationServiceTest.java \
  companion/src/main/java/jp/hkm/translator/TranslationService.java \
  companion/src/main/java/jp/hkm/translator/TranslationLaneState.java \
  companion/src/main/java/jp/hkm/translator/Languages.java \
  companion/src/main/java/jp/hkm/translator/ProtectedText.java
java -ea -cp "$out" jp.hkm.translator.TranslationServiceTest
