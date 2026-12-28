#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n ${JAVA_HOME:-} ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
out=$(mktemp -d)
javac -encoding UTF-8 -d "$out" tests/TranslationTest.java \
  morphe/extensions/extension/src/main/java/jp/hkm/bridge/Source.java \
  companion/src/main/java/jp/hkm/translator/Languages.java \
  companion/src/main/java/jp/hkm/translator/UiText.java
java -ea -cp "$out" jp.hkm.bridge.TranslationTest
