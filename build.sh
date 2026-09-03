#!/bin/bash
# SCRIPT_VERSION=1.0.0
# ============================================================
# ColorOS Gallery Nomedia Guard —— Java/Gradle 工程构建封装
# 用法:
#   ./build.sh                     # patch: versionCode+1, versionName 不变
#   ./build.sh minor               # minor: 次版本+1, code+1
#   ./build.sh major               # major: 主版本+1, code+1
#   ./build.sh --no-bump           # 只构建不升版本
# 产物: dev-project/releases/<MODULE_NAME>_<版本>(<码>)_release.apk
# ============================================================
set -euo pipefail
cd "$(dirname "$0")"

MODULE_NAME="ColorOSGalleryNomediaGuard"
GRADLE_APP="app/build.gradle"

# ---------- 读取当前版本 ----------
get_ver() { grep -E "^[[:space:]]*versionName" "$GRADLE_APP" | head -1 | sed -E 's/.*"([^"]+)".*/\1/'; }
get_code() { grep -E "^[[:space:]]*versionCode" "$GRADLE_APP" | head -1 | sed -E 's/.*= ([0-9]+).*/\1/'; }
VER="$(get_ver)"; CODE="$(get_code)"

bump() {
  local mode="${1:-patch}"
  local old_ver="$VER" old_code="$CODE" new_ver="" new_code=$((CODE+1))
  case "$mode" in
    minor) new_ver="$(echo "$old_ver" | awk -F. '{printf "%d.%d.0", $1, $2+1}')" ;;
    major) new_ver="$(echo "$old_ver" | awk -F. '{printf "%d.0.0", $1+1}')" ;;
    patch) new_ver="$old_ver" ;;
    *) echo "❌ 未知模式: $mode (patch/minor/major)"; exit 1 ;;
  esac
  echo "版本: $old_ver($old_code) → $new_ver($new_code) [$mode]"
  # 同步三处: app/build.gradle / gradle.properties / version.properties
  sed -i -E "s/^([[:space:]]*versionName = )\"[^\"]*\"/\1\"$new_ver\"/" "$GRADLE_APP"
  sed -i -E "s/^([[:space:]]*versionCode = )[0-9]+/\1$new_code/" "$GRADLE_APP"
  sed -i -E "s/^(project.module-app.versionName=).*/\1$new_ver/" gradle.properties
  sed -i -E "s/^(project.module-app.versionCode=).*/\1$new_code/" gradle.properties
  sed -i -E "s/^(versionName=).*/\1$new_ver/" version.properties
  sed -i -E "s/^(versionCode=).*/\1$new_code/" version.properties
  VER="$new_ver"; CODE="$new_code"
}

# 参数: patch|minor|major(默认 patch) | --no-bump|--skip-check(不升版本) | -q(静默)
MODE="patch"; QUIET=""
for a in "$@"; do
  case "$a" in
    patch|minor|major) MODE="$a" ;;
    --no-bump|--skip-check) MODE="--no-bump" ;;
    -q) QUIET="-q" ;;
  esac
done
[ "$MODE" = "--no-bump" ] || bump "$MODE"

echo "▶ gradlew :app:assembleRelease ${QUIET} ..."
./gradlew :app:assembleRelease --console=plain $QUIET

APK="app/build/outputs/apk/release/app-release.apk"
[ -f "$APK" ] || { echo "❌ 构建产物缺失"; exit 1; }
mkdir -p dev-project/releases
OUT="dev-project/releases/${MODULE_NAME}_${VER}(${CODE})_release.apk"
cp -f "$APK" "$OUT"
echo "✅ 产物: $OUT"
echo "   大小: $(du -h "$OUT" | cut -f1)"
