#!/bin/bash
# Compiles and runs the edge-pull test (the iOS decision in ios/RNPDFPdf/RNPDFEdgePull.h).
# Exit status 0 only if it passes. Needs clang.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT

clang -std=c11 -Wall -Wextra -Werror -o "$out/edge_pull_test" "$here/edge_pull_test.c" -lm
"$out/edge_pull_test"
