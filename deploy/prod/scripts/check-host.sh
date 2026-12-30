#!/usr/bin/env bash
set -Eeuo pipefail
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"; cd "$ROOT_DIR"
fail=0
check() { if "$@" >/dev/null 2>&1; then printf 'OK   %s\n' "$*"; else printf 'FAIL %s\n' "$*"; fail=1; fi; }
mem_mb=$(awk '/MemTotal/ {print int($2/1024)}' /proc/meminfo); swap_mb=$(awk '/SwapTotal/ {print int($2/1024)}' /proc/meminfo)
printf 'Memory: %s MiB, Swap: %s MiB\n' "$mem_mb" "$swap_mb"
(( mem_mb >= 1800 )) || { echo 'FAIL physical memory below 1800 MiB'; fail=1; }; (( swap_mb >= 1800 )) || { echo 'FAIL swap below 2 GiB'; fail=1; }
for port in 80 9443 11443; do if ss -ltn "sport = :$port" | grep -q LISTEN; then echo "INFO port $port is listening (preserved existing service)"; else echo "INFO port $port is not listening"; fi; done
if ss -ltn "sport = :9444" | grep -q LISTEN; then echo 'FAIL port 9444 is already occupied'; fail=1; else echo 'OK   port 9444 is available'; fi
check docker version; check docker compose version
if docker info >/dev/null 2>&1; then echo 'OK   Docker daemon reachable'; else echo 'FAIL Docker daemon unreachable'; fail=1; fi
exit "$fail"
