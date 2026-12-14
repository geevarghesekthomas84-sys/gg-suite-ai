#!/usr/bin/env bash
# Builds the extension and runs its offline tests. Nothing reaches a real model.
# Finds Open Suite the same way build.sh does.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"
OPENSUITE="${OPENSUITE:-$ROOT/../open-suite}"
export OPENSUITE_JAR="${OPENSUITE_JAR:-$OPENSUITE/dist/opensuite.jar}"
if [ -x "$OPENSUITE/jdk/bin/javac" ]; then
    export JAVA_HOME="$OPENSUITE/jdk"
    export PATH="$OPENSUITE/jdk/bin:$PATH"
fi
bash ./build.sh
# Windows' java reads a joined class path itself, so it needs Windows paths there.
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) S=';'; JAR="$(cygpath -m "$OPENSUITE_JAR")" ;; *) S=':'; JAR="$OPENSUITE_JAR" ;; esac
OUT=build
mkdir -p "$OUT/tests"
javac -encoding UTF-8 -d "$OUT/tests" -cp "$JAR${S}$OUT/classes" tests/aiassist/AiAssistTest.java
# The last argument is the bridge's own class path: the extension's classes only.
java -cp "$JAR${S}$OUT/classes${S}$OUT/tests" aiassist.AiAssistTest "$OUT/classes"
