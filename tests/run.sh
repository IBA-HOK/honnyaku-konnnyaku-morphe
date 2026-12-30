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
  morphe/extensions/extension/src/main/java/jp/hkm/bridge/EditorDraft.java \
  tests/DraftPanelTest.java morphe/extensions/extension/src/main/java/jp/hkm/bridge/{DraftApply,DraftChunks}.java \
  tests/TranslationLaneStateTest.java \
  tests/ProtectedTextTest.java companion/src/main/java/jp/hkm/translator/ProtectedText.java \
  companion/src/main/java/jp/hkm/translator/TranslationLaneState.java \
  companion/src/main/java/jp/hkm/translator/Languages.java \
  companion/src/main/java/jp/hkm/translator/UiText.java
java -ea -cp "$out" jp.hkm.bridge.TranslationTest
java -ea -cp "$out" jp.hkm.bridge.DraftPanelTest
java -ea -cp "$out" jp.hkm.translator.EngineTest
java -ea -cp "$out" jp.hkm.translator.InferenceThreadsTest
java -ea -cp "$out" jp.hkm.translator.TranslationLaneStateTest
java -ea -cp "$out" jp.hkm.translator.ProtectedTextTest
java -ea -XX:ActiveProcessorCount=2 -cp "$out" jp.hkm.translator.EngineTest
bash tests/models.sh
bash tests/service/run.sh
if [[ -n ${ANDROID_HOME:-} ]]; then
  android="$ANDROID_HOME/platforms/android-35/android.jar"
  javac -encoding UTF-8 -cp "$android" -d "$out/ime" tests/TranslateBarImeTest.java \
    companion/src/main/java/{dev/plamo3nano,jp/hkm/translator}/*.java \
    morphe/extensions/extension/src/main/java/jp/hkm/bridge/*.java
  java -ea -cp "$out/ime:$android" jp.hkm.bridge.TranslateBarImeTest
fi
