#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

echo "============================================"
echo "  OneScreen USB Second Display (macOS)"
echo "============================================"
echo ""
python3 onescreen_host.py --list-displays || true
echo ""
read -rp "Enter display number to stream (default 1, or 2 for virtual/extended monitor): " DISP
DISP="${DISP:-1}"

echo "Starting stream for Display ${DISP} to OnePlus 3T over USB..."
python3 onescreen_host.py --display "${DISP}" --fps 60 --bitrate 12M
