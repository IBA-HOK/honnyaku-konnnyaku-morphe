#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n ${JAVA_HOME:-} ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
out=$(mktemp -d)
javac -encoding UTF-8 -d "$out" tests/TranslationTest.java \
  tests/EngineTest.java tests/Plamo3Native.java \
  tests/InferenceThreadsTest.java companion/src/main/java/jp/hkm/translator/InferenceThreads.java \
  companion/src/main/java/jp/hkm/translator/Engine.java \
  morphe/extensions/extension/src/main/java/jp/hkm/bridge/Source.java \
  companion/src/main/java/jp/hkm/translator/Languages.java \
  companion/src/main/java/jp/hkm/translator/UiText.java
java -ea -cp "$out" jp.hkm.bridge.TranslationTest
java -ea -cp "$out" jp.hkm.translator.EngineTest
java -ea -cp "$out" jp.hkm.translator.InferenceThreadsTest
java -ea -XX:ActiveProcessorCount=2 -cp "$out" jp.hkm.translator.EngineTest
