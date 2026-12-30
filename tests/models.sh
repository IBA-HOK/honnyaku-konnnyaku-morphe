#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
javac -encoding UTF-8 -d "$out" \
  tests/ModelsCandidateSelectorTest.java \
  tests/ModelsQueryTest.java \
  tests/models-stubs/android/app/DownloadManager.java \
  tests/models-stubs/android/content/Context.java \
  tests/models-stubs/android/content/SharedPreferences.java \
  tests/models-stubs/android/database/Cursor.java \
  tests/models-stubs/android/net/Uri.java \
  tests/models-stubs/android/os/Environment.java \
  tests/models-stubs/android/os/UserManager.java \
  tests/models-stubs/org/json/JSONArray.java \
  tests/models-stubs/org/json/JSONObject.java \
  tests/models-stubs/jp/hkm/translator/HkmPrefs.java \
  tests/models-stubs/jp/hkm/translator/ModelInstallJobService.java \
  companion/src/main/java/jp/hkm/translator/ModelCandidateSelector.java \
  companion/src/main/java/jp/hkm/translator/Models.java
java -ea -cp "$out" jp.hkm.translator.ModelsCandidateSelectorTest
java -ea -cp "$out" jp.hkm.translator.ModelsQueryTest
