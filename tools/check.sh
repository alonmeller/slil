#!/usr/bin/env bash
# Checks the code without Gradle or an Android SDK:
#   1. compiles everything against an Android API jar,
#   2. runs the JUnit tests on the plain JVM,
#   3. lists calls that do not exist on the oldest supported Android (API 26).
#
# Needs: ANDROID_JAR (compile API level), JUNIT_JARS (junit + hamcrest, colon separated).
# Optional: ANDROID_JAR_MIN (android.jar of API 26) for step 3; TESTS to run only some test classes.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
: "${ANDROID_JAR:?set ANDROID_JAR to an android.jar}"
: "${JUNIT_JARS:?set JUNIT_JARS}"
OUT=${OUT:-/tmp/slil-check}
rm -rf "$OUT"; mkdir -p "$OUT/main" "$OUT/test" "$OUT/gen/com/alonmeller/slil"

# A stand-in for the generated R class, built from the resource file names.
{
  echo "package com.alonmeller.slil;"
  echo "public final class R {"
  for kind in drawable mipmap; do
    echo "  public static final class $kind {"
    find "$ROOT/app/src/main/res" -path "*/$kind*/*" -type f | sed 's|.*/||; s|\..*$||' | sort -u | awk '{printf "    public static final int %s = %d;\n", $1, NR}'
    echo "  }"
  done
  echo "  public static final class string {"
  grep -ho '<string name="[^"]*"' "$ROOT"/app/src/main/res/values*/*.xml | sed 's/.*name="//; s/"$//' | sort -u | awk '{printf "    public static final int %s = %d;\n", $1, NR}'
  echo "  }"
  echo "}"
} > "$OUT/gen/com/alonmeller/slil/R.java"

javac --release 17 -encoding UTF-8 -Xlint:all,-options,-serial,-this-escape -cp "$ANDROID_JAR" -d "$OUT/main" \
  "$OUT/gen/com/alonmeller/slil/R.java" $(find "$ROOT/app/src/main/java" -name '*.java')
echo "main: compiled"
javac --release 17 -encoding UTF-8 -cp "$OUT/main:$JUNIT_JARS" -d "$OUT/test" $(find "$ROOT/app/src/test/java" -name '*.java')
echo "test: compiled"

if [ -n "${TESTS:-}" ]; then CLASSES=$TESTS
else CLASSES=$(cd "$ROOT/app/src/test/java" && find . -name '*Test.java' | sed 's|^\./||; s|\.java$||; s|/|.|g' | sort | tr '\n' ' ')
fi
if [ "${SKIP_TESTS:-0}" != "1" ]; then
  java -Xmx1g -Djava.awt.headless=true -Dslil.out="$OUT/previews" -cp "$OUT/main:$OUT/test:$JUNIT_JARS" org.junit.runner.JUnitCore $CLASSES
fi

if [ -n "${ANDROID_JAR_MIN:-}" ]; then
  python3 "$ROOT/tools/api_check.py" "$OUT/main" "$ANDROID_JAR_MIN"
fi

# Pictures of the screens. Desktop-only (java.awt), so it lives outside the app's sources.
if [ "${SKIP_PREVIEWS:-0}" != "1" ]; then
  mkdir -p "$OUT/preview"
  javac -encoding UTF-8 -cp "$OUT/main" -d "$OUT/preview" $(find "$ROOT/tools/preview" -name '*.java')
  java -Djava.awt.headless=true -cp "$OUT/main:$OUT/preview" com.alonmeller.slil.preview.Preview "${PREVIEW_OUT:-$OUT/previews}"
fi
