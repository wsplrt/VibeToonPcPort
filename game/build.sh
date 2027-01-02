#!/usr/bin/env bash
# Сборка МЕГА МЕСИЛОВО: Rust-ядро → wasm → web/ + одиночный HTML в dist/.
#
# Требуется только rustc + cargo с таргетом wasm32-unknown-unknown.
# Внешних крейтов нет вообще, поэтому crates.io/сеть не нужны.
set -euo pipefail
cd "$(dirname "$0")"

if ! command -v cargo >/dev/null 2>&1; then
  echo "cargo не найден в PATH." >&2
  echo "Поставь тулчейн Rust (rustup toolchain install stable && rustup target add wasm32-unknown-unknown)" >&2
  exit 1
fi

echo "== сборка ядра (release, wasm32-unknown-unknown)"
# важно: собираем ИЗ rust/, иначе cargo не увидит rust/.cargo/config.toml
(cd rust && cargo build --release --target wasm32-unknown-unknown)

WASM=rust/target/wasm32-unknown-unknown/release/megamesivo.wasm
cp "$WASM" web/megamesivo.wasm

echo "== одиночный HTML (dist/MEGAMESIVO.html)"
python3 tools/bundle.py

SIZE=$(stat -c%s web/megamesivo.wasm 2>/dev/null || stat -f%z web/megamesivo.wasm)
echo "== готово: web/megamesivo.wasm (${SIZE} байт), dist/MEGAMESIVO.html"
echo "   запуск: ./serve.sh  →  http://localhost:8099"
