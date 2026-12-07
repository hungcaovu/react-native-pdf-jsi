#!/bin/bash
# Compiles and runs both edge-pull tests: the iOS decision (C header) and the Android one (Java).
# Exit status 0 only if both pass. Needs clang and a JDK (javac/java) on PATH.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT

clang -std=c11 -Wall -Wextra -Werror -o "$out/edge_pull_test" "$here/edge_pull_test.c" -lm
"$out/edge_pull_test"

javac -Xlint:all -Werror -d "$out/classes" \
  "$root/android/src/main/java/org/wonday/pdf/PagingEdgeFling.java" \
  "$here/PagingEdgeFlingTest.java"
java -cp "$out/classes" org.wonday.pdf.PagingEdgeFlingTest
