#!/usr/bin/env bash
# Builds and runs the PC-side native checks. Needs only g++. Run from anywhere.
set -euo pipefail
cd "$(dirname "$0")"
OUT=$(mktemp -d)
g++ -O2 -std=c++17 -Wall -I.. denoise_test.cpp ../denoise.cpp -o "$OUT/denoise"
g++ -O2 -std=c++17 -Wall -I.. fx_audit_test.cpp ../fx.cpp -o "$OUT/fx_audit"
echo "== denoise (synthetic voice): expect ~20 dB gap reduction, no non-finite samples"
"$OUT/denoise"
echo "== effect audit: every effect stable, block-size invariant, presets distinct"
"$OUT/fx_audit"
