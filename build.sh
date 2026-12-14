#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR"
# Prefer the pinned portable JDK (fetch-jdk.sh) when present, so the dev build
# matches the toolchain the release and AppImage use. Falls back to the system
# JDK if jdk/ is absent.
if [ -x "$DIR/jdk/bin/javac" ]; then
    export JAVA_HOME="$DIR/jdk"
    export PATH="$DIR/jdk/bin:$PATH"
fi
# Start from an empty build/ so nothing left by an earlier build or by the
# AppImage packaging (its runtime and staging directories live under build/)
# is packed into the jar.
rm -rf build && mkdir -p build dist
# The engine's gate add-on is built from engine-addon/ whenever an engine is here to build it against.
if ls engine/zap-*.jar >/dev/null 2>&1; then tools/build-gate.sh engine; fi
# Java's class path is joined with ";" on Windows (Git Bash there) and ":" elsewhere.
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) S=';' ;; *) S=':' ;; esac
echo "Compiling..."
SRCS=(); while IFS= read -r f; do SRCS+=("$f"); done < <(find src -name '*.java')
javac -d build -cp "lib/*${S}build" "${SRCS[@]}"
# The AI assistant (ai/) is compiled against the suite and packed inside it as a
# jar of its own, which the suite loads at every start like an extension.
echo "Building the AI assistant..."
AI_OUT="$(mktemp -d)"
AI_SRCS=(); while IFS= read -r f; do AI_SRCS+=("$f"); done < <(find ai/src -name '*.java')
javac -encoding UTF-8 -d "$AI_OUT" -cp "lib/*${S}build" "${AI_SRCS[@]}"
mkdir -p "$AI_OUT/META-INF/services" build/ggsuite/builtin
echo "aiassist.AiExtension" > "$AI_OUT/META-INF/services/ggsuite.core.ToolModule"
jar cf build/ggsuite/builtin/ggsuite-ai.jar -C "$AI_OUT" .
rm -rf "$AI_OUT"
echo "Copying resources..."
mkdir -p build/ggsuite/ui/icons
cp src/ggsuite/ui/icons/*.png build/ggsuite/ui/icons/ 2>/dev/null || true
mkdir -p build/ggsuite/intruder/sqli
cp src/ggsuite/intruder/sqli/*.txt build/ggsuite/intruder/sqli/
mkdir -p build/ggsuite/intruder/lists
cp src/ggsuite/intruder/lists/*.txt build/ggsuite/intruder/lists/
mkdir -p build/ggsuite/proxy/addons
cp -r src/ggsuite/proxy/addons/. build/ggsuite/proxy/addons/
echo "Unpacking BouncyCastle into the jar..."
cd build
for j in ../lib/*.jar; do jar xf "$j"; done
rm -rf META-INF/*.SF META-INF/*.DSA META-INF/*.RSA 2>/dev/null || true
cd ..
MANIFEST="$(mktemp)"
trap 'rm -f "$MANIFEST"' EXIT
echo "Main-Class: ggsuite.ui.Main" > "$MANIFEST"
jar cfm dist/ggsuite.jar "$MANIFEST" -C build .
echo "Built dist/ggsuite.jar ($(du -h dist/ggsuite.jar | cut -f1))"
