#!/usr/bin/env bash
# Best-effort check of the Android sources WITHOUT an Android SDK: compiles them against :core only and
# prints errors, hiding the ones that are only "Android/Compose/Room symbol not found". What remains are
# syntax errors and broken references between our own files. It does NOT prove the app compiles.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GL="$(readlink -f "$(dirname "$(readlink -f "$(command -v gradle)")")/../lib")"
KJ="$(ls "$GL"/kotlin-compiler-embeddable-*.jar | head -1)"; KV="$(basename "$KJ" | sed -E 's/kotlin-compiler-embeddable-(.*)\.jar/\1/')"
CCP="$KJ:$GL/kotlin-stdlib-$KV.jar:$GL/kotlin-script-runtime-$KV.jar:$GL/kotlin-reflect-$KV.jar:$GL/kotlin-daemon-embeddable-$KV.jar:$(ls "$GL"/trove4j-*.jar | head -1):$(ls "$GL"/annotations-*.jar | head -1):$(ls "$GL"/kotlinx-coroutines-core-jvm-*.jar | head -1)"
LIBS="$GL/kotlin-stdlib-$KV.jar:$(ls "$GL"/kotlinx-coroutines-core-jvm-*.jar | head -1):$(ls "$GL"/kotlinx-serialization-core-jvm-*.jar | head -1):$(ls "$GL"/kotlinx-serialization-json-jvm-*.jar | head -1)"
CORE="${OUT:-$ROOT/build/core-local}/main"
[ -d "$CORE" ] || MAIN_ONLY=1 "$ROOT/tools/core-test.sh" >/dev/null
java -cp "$CCP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -Xsuppress-version-warnings -cp "$LIBS:$CORE" -d "$ROOT/build/android-syntax" "$ROOT/app/src/main/kotlin" 2>&1 | grep -v 'Picked up' > "$ROOT/build/android-syntax.log"
grep -c "error:" "$ROOT/build/android-syntax.log" | sed 's/^/total errors: /'
