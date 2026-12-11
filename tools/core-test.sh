#!/usr/bin/env bash
# Compiles and tests the :core module WITHOUT Gradle downloads and without an Android SDK.
# It uses the Kotlin compiler, coroutines, kotlinx-serialization and JUnit that ship inside a local
# Gradle installation (no network needed). Usage:  tools/core-test.sh [TestClassSimpleName ...]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GRADLE_BIN="$(readlink -f "$(command -v gradle)")"
GL="$(readlink -f "$(dirname "$GRADLE_BIN")/../lib")"
OUT="${OUT:-$ROOT/build/core-local}"
mkdir -p "$OUT/main" "$OUT/test"

KOTLIN_JAR="$(ls "$GL"/kotlin-compiler-embeddable-*.jar | head -1)"
KV="$(basename "$KOTLIN_JAR" | sed -E 's/kotlin-compiler-embeddable-(.*)\.jar/\1/')"
COMPILER_CP="$KOTLIN_JAR:$GL/kotlin-stdlib-$KV.jar:$GL/kotlin-script-runtime-$KV.jar:$GL/kotlin-reflect-$KV.jar:$GL/kotlin-daemon-embeddable-$KV.jar:$(ls "$GL"/trove4j-*.jar | head -1):$(ls "$GL"/annotations-*.jar | head -1):$(ls "$GL"/kotlinx-coroutines-core-jvm-*.jar | head -1)"
LIBS="$GL/kotlin-stdlib-$KV.jar:$(ls "$GL"/kotlinx-coroutines-core-jvm-*.jar | head -1):$(ls "$GL"/kotlinx-serialization-core-jvm-*.jar | head -1):$(ls "$GL"/kotlinx-serialization-json-jvm-*.jar | head -1)"
TEST_LIBS="$GL/junit-4.13.2.jar:$GL/hamcrest-core-1.3.jar"

kc() { java -cp "$COMPILER_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -Xsuppress-version-warnings "$@" 2> >(grep -v 'Picked up' >&2); }

echo "== compiling core/main (Kotlin $KV)"
rm -rf "$OUT/main" "$OUT/test"; mkdir -p "$OUT/main" "$OUT/test"
kc -cp "$LIBS" -d "$OUT/main" "$ROOT/core/src/main/kotlin"
if [ "${MAIN_ONLY:-0}" = "1" ] || [ ! -d "$ROOT/core/src/test/kotlin" ]; then echo "== main compiled OK (tests skipped)"; exit 0; fi
echo "== compiling core/test"
kc -cp "$LIBS:$TEST_LIBS:$OUT/main" -d "$OUT/test" "$ROOT/core/src/test/kotlin"

# Test classes: every top-level `class X` in a file that contains @Test, as package.X
all_classes() {
  (cd "$ROOT/core/src/test/kotlin" && grep -rl '@Test' . | while read -r f; do
    pkg="$(grep -m1 '^package ' "$f" | sed 's/package //')"
    grep -oE '^class [A-Za-z0-9_]*Tests?\b' "$f" | sed "s/class /$pkg./"
  done | sort)
}
if [ "$#" -gt 0 ]; then
  CLASSES=""; for n in "$@"; do CLASSES="$CLASSES $(all_classes | grep "\.$n\$" | head -1)"; done
else
  CLASSES="$(all_classes | tr '\n' ' ')"
fi
echo "== running:$CLASSES"
cd "$ROOT"
java -cp "$LIBS:$TEST_LIBS:$OUT/main:$OUT/test" org.junit.runner.JUnitCore $CLASSES 2>&1 | grep -v 'Picked up' | sed -E '/^\s+at (org\.junit|java\.base|jdk\.internal|kotlinx\.coroutines|kotlin\.coroutines)/d'
