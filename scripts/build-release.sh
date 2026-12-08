#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
for cmd in node npm mvn java; do
  command -v "$cmd" >/dev/null 2>&1 || { echo "缺少命令: $cmd"; exit 1; }
done

echo "[1/4] 构建前端 ..."
cd "$ROOT/frontend"
if ! npm ci; then
  echo "npm ci 失败，改用 npm install ..."
  npm install --no-audit --no-fund --no-package-lock
fi
npm run build

echo "[2/4] 打包后端（前端页面会内置到 jar）..."
cd "$ROOT"
mvn -f backend/pom.xml -DskipTests package

echo "[3/4] 组装发布目录 ..."
JAR="$(ls -t backend/target/data-governance-*.jar | grep -v original | head -n 1)"
VERSION="$(basename "$JAR" .jar | sed 's/^data-governance-//')"
OUT="$ROOT/release/data-governance-$VERSION"
rm -rf "$OUT"
mkdir -p "$OUT/config" "$OUT/drivers" "$OUT/logs"
cp "$JAR" "$OUT/app.jar"
KEY="$(head -c 32 /dev/urandom | base64 | tr -d '\n')"
sed "s|__CREDENTIAL_KEY__|$KEY|" scripts/templates/application.properties > "$OUT/config/application.properties"
cp scripts/templates/start.sh scripts/templates/start.ps1 scripts/templates/部署说明.txt "$OUT/"
chmod +x "$OUT/start.sh"

echo "[4/4] 生成 zip ..."
cd "$ROOT/release"
zip -qr "data-governance-$VERSION.zip" "data-governance-$VERSION"
echo "完成目录: $OUT"
echo "发布压缩包: $ROOT/release/data-governance-$VERSION.zip"
