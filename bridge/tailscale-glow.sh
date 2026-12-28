#!/usr/bin/env bash
set -euo pipefail
exec /usr/bin/tailscale --socket="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/home-glow-tailscale/tailscaled.sock" "$@"
