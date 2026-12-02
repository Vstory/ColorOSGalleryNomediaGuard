#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"

MODULE_NAME="ColorOSGalleryNomediaGuard"
GRADLE_APP="app/build.gradle"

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
  sed -i -E "s/^([[:space:]]*versionName = )\"[^\"]*\"/\1\"$new_ver\"/" "$GRADLE_APP"
  sed -i -E "s/^([[:space:]]*versionCode = )[0-9]+/\1$new_code/" "$GRADLE_APP"
  sed -i -E "s/^(project.module-app.versionName=).*/\1$new_ver/" gradle.properties
  sed -i -E "s/^(project.module-app.versionCode=).*/\1$new_code/" gradle.properties
  sed -i -E "s/^(versionName=).*/\1$new_ver/" version.properties
  sed -i -E "s/^(versionCode=).*/\1$new_code/" version.properties
  VER="$new_ver"; CODE="$new_code"
}

MODE="patch"; QUIET=""
for a in "$@"; do
  case "$a" in
    patch|minor|major) MODE="$a" ;;
    --no-bump|--skip-check) MODE="--no-bump" ;;
    -q) QUIET="-q" ;;
  esac
done
[ "$MODE" = "--no-bump" ] || bump "$MODE"

# 本机环境（gradle.properties 已不再钉本机路径，否则 Actions 上必挂）
if [ -z "${JAVA_HOME:-}" ] && [ -d /usr/lib/jvm/java-17-openjdk-arm64 ]; then
  export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
fi
GRADLE_ARGS=()
AAPT2=/workspace/tools/android-sdk/build-tools/37.0.0/aapt2
[ -x "$AAPT2" ] && GRADLE_ARGS+=("-Pandroid.aapt2FromMavenOverride=$AAPT2")

# 本地包与 CI 包同格式（+ci-release.<短号>），否则本地验不出装的是哪个提交的构建
SHORT="$(git rev-parse --short=8 HEAD 2>/dev/null || echo local000)"
echo "▶ gradlew :app:assembleRelease ${QUIET} (+ci-release.${SHORT}) ..."
./gradlew :app:assembleRelease --console=plain $QUIET -PciVersionSuffix="ci-release.${SHORT}" ${GRADLE_ARGS[@]+"${GRADLE_ARGS[@]}"}

APK="app/build/outputs/apk/release/app-release.apk"
[ -f "$APK" ] || { echo "❌ 构建产物缺失"; exit 1; }
mkdir -p dev-project/releases
OUT="dev-project/releases/${MODULE_NAME}_${VER}(${CODE})_release.apk"
cp -f "$APK" "$OUT"
echo "✅ 产物: $OUT"
echo "   大小: $(du -h "$OUT" | cut -f1)"
