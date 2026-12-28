#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

work=$(mktemp -d "${TMPDIR:-/tmp}/agentguard.XXXXXXXX")
printf 'Test directory: %s\n' "$work"
javac -version
java -version
# Include all packages and keep source paths with spaces intact.
shopt -s globstar nullglob
sources=(src/main/java/**/*.java src/test/java/**/*.java)
javac --release 21 -encoding UTF-8 -Xlint:all -Werror -d "$work/classes" \
    "${sources[@]}"
java -cp "$work/classes" agentguard.runtime.TaskExecutionTest
java -cp "$work/classes" agentguard.runtime.FileTaskIT create "$work/heading.txt"
java -cp "$work/classes" agentguard.runtime.FileTaskIT restart "$work/heading.txt"
