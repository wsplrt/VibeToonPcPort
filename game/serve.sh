#!/usr/bin/env bash
# Локальный сервер для игры (wasm нельзя грузить с file://).
set -euo pipefail
cd "$(dirname "$0")/web"
PORT="${PORT:-8099}"
echo "МЕГА МЕСИЛОВО → http://localhost:$PORT"
exec python3 -m http.server "$PORT" --bind 0.0.0.0
