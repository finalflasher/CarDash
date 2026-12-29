#!/usr/bin/env bash
# Launches Topway TS9 (AJ002-0B) Android 9 Head Unit Emulator
# Default: -gpu host (hardware GPU, closer to real Mali-T820 smoothness)
# Pass --stress for -gpu swiftshader_indirect (CPU software render stress test)
set -euo pipefail

EMULATOR_BIN="${ANDROID_HOME:-$HOME/Android/Sdk}/emulator/emulator"
AVD_NAME="Topway_TS9_Android9"
GPU_MODE="host"

if [[ "${1:-}" == "--stress" ]]; then
  GPU_MODE="swiftshader_indirect"
fi

echo "Starting $AVD_NAME with -gpu $GPU_MODE (mouse clicks & drags act as touch input)..."
exec "$EMULATOR_BIN" \
  -avd "$AVD_NAME" \
  -memory 4096 \
  -cores 2 \
  -gpu "$GPU_MODE" \
  -netspeed hsdpa \
  -netdelay gprs \
  -no-boot-anim
