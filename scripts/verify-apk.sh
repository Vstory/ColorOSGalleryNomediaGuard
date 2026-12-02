#!/bin/bash
# ══════════════════════════════════════════════════════════════════════════════
# 产物门禁（两条渠道共用一份）
#   build-ci-both.yml（push 出测试包）与 build-release.yml（手动发正式版）都调这里。
#   门禁是「构建绿、装了不生效」的唯一拦截点 —— 抄两份不会各自变红，只会各自漂移。
# 用法：verify-apk.sh --channel {ci|release} [dist 目录，默认 dist]
# 环境变量：
#   ANDROID_SDK_ROOT / MODULE_KIND / EXPECT_TARGET_API / EXPECTED_CERT_SHA256
#   VER / CODE           两条渠道都要
#   SHORT                两条渠道都要（ci 拼 +ci-<变体>.<短号>，release 拼 +ci-release.<短号>）
# 产出（写 $GITHUB_ENV，供页脚与正文用）：SCOPE / CERT_SHA256 / SIGN_SCHEMES
# ══════════════════════════════════════════════════════════════════════════════
set -euo pipefail

CHANNEL=""
DIST="dist"
while [ $# -gt 0 ]; do
  case "$1" in
    --channel)   CHANNEL="${2:-}"; shift 2 ;;
    --channel=*) CHANNEL="${1#*=}"; shift ;;
    -h|--help)   sed -n '2,14p' "$0"; exit 0 ;;
    *)           DIST="$1"; shift ;;
  esac
done
case "$CHANNEL" in
  ci|release) ;;
  *) echo "::error::用法：verify-apk.sh --channel {ci|release} [dist 目录]"; exit 1 ;;
esac

: "${ANDROID_SDK_ROOT:?未设置 ANDROID_SDK_ROOT}"
: "${EXPECTED_CERT_SHA256:?未设置 EXPECTED_CERT_SHA256}"
: "${VER:?未设置 VER}"
: "${CODE:?未设置 CODE}"
if [ "$CHANNEL" = ci ]; then : "${SHORT:?channel=ci 需要 SHORT}"; else : "${SHORT:?channel=release 需要 SHORT}"; fi
if [ "${MODULE_KIND:-xposed}" = xposed ]; then : "${EXPECT_TARGET_API:?未设置 EXPECT_TARGET_API}"; fi

SCRIPT_DIR="$(cd -- "$(dirname -- "$0")" && pwd)"

APKSIGNER="$(command -v apksigner || true)"
[ -n "$APKSIGNER" ] || APKSIGNER="$(ls -d "$ANDROID_SDK_ROOT"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1 || true)"
[ -n "$APKSIGNER" ] || { echo "::error::找不到 apksigner，无法断言签名 —— 拒绝发布"; exit 1; }
AAPT2="$(ls -d "$ANDROID_SDK_ROOT"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1 || true)"
[ -n "$AAPT2" ] || { echo "::error::找不到 aapt2（用于读版本与 debuggable 标志）"; exit 1; }

shopt -s nullglob
APKS=("$DIST"/*.apk)
shopt -u nullglob
[ "${#APKS[@]}" -ge 1 ] || { echo "::error::$DIST 下没有 .apk —— 门禁无从校验"; exit 1; }

# 每个产物独立跑全套断言。变体从**文件名**反推（命名规则保证含 `_ci-<变体>_` 或 `.release.apk`），
#   不依赖构建期变量 ⇒「名字里写的变体」与「包里实际的变体」必须自洽，否则当场红。
for APK in "${APKS[@]}"; do
  NAME="$(basename "$APK")"
  case "$NAME" in
    *_ci-debug_*.apk)   VAR=debug ;;
    *_ci-release_*.apk) VAR=release ;;
    *.release.apk)      VAR=release ;;   # 正式版：<前缀>.<版本>.<码>.release.apk
    *) echo "::error::$NAME 无法从文件名判定变体"; exit 1 ;;
  esac
  echo "════ 校验 $NAME（$VAR）"

  # 模块专属断言（libxposed 三件套 / scope / 入口类）：应用形态没有这些文件，
  #   跑下去必然红 ⇒ 按 MODULE_KIND 整段跳过
  if [ "${MODULE_KIND:-xposed}" = "xposed" ]; then
    # ① libxposed 三件套 —— 缺任何一个，LSPosed 都不会把 APK 认成模块
    MISSING=""
    for e in META-INF/xposed/java_init.list META-INF/xposed/module.prop META-INF/xposed/scope.list; do
      unzip -l "$APK" | grep -q "$e" || MISSING="$MISSING $e"
    done
    [ -z "$MISSING" ] || { echo "::error::$NAME 缺 libxposed 三件套:$MISSING（LSPosed 不会识别为模块）"; exit 1; }
    echo "  ✅ META-INF/xposed 三件套齐全"

    # ② 作用域静态声明有效：作用域写在 scope.list；module.prop 的 targetApiVersion 必须匹配
    SCOPE="$(unzip -p "$APK" META-INF/xposed/scope.list | grep -vE '^[[:space:]]*#' | tr -d '[:space:]')"
    [ -n "$SCOPE" ] || { echo "::error::$NAME 的 scope.list 为空（作用域失效）"; exit 1; }
    unzip -p "$APK" META-INF/xposed/module.prop | grep -q "^targetApiVersion=${EXPECT_TARGET_API}$" \
      || { echo "::error::$NAME 的 module.prop 缺 targetApiVersion=${EXPECT_TARGET_API}"; exit 1; }
    echo "  ✅ 作用域静态声明有效（scope=$SCOPE）"
    if [ -n "${GITHUB_ENV:-}" ]; then echo "SCOPE=$SCOPE" >> "$GITHUB_ENV"; fi

    # ③ 入口类必须真在 dex 里，且与 java_init.list 写的名字一致。
    #    LSPosed 按 java_init.list 的名字反射加载 ⇒ 名字对不上（或裁剪/改名）时模块**静默
    #    不生效**。release 走 R8（minifyEnabled=true）⇒ 这条拦的是「入口类被改名/裁掉」，
    #    「override 的回调方法被改名」由紧随其后的 ③b 拦 —— 两者互不覆盖。
    ENTRY="$(unzip -p "$APK" META-INF/xposed/java_init.list | grep -vE '^[[:space:]]*#' | grep -vE '^[[:space:]]*$' | head -1 | tr -d '[:space:]')"
    [ -n "$ENTRY" ] || { echo "::error::$NAME 的 java_init.list 里没有入口类"; exit 1; }
    ENTRY_DESC="L$(printf '%s' "$ENTRY" | tr '.' '/');"
    FOUND=0
    for d in $(unzip -l "$APK" | awk '$4 ~ /^classes[0-9]*\.dex$/ {print $4}'); do
      if unzip -p "$APK" "$d" | grep -qaF "$ENTRY_DESC"; then FOUND=1; break; fi
    done
    [ "$FOUND" -eq 1 ] || { echo "::error::$NAME 的入口类 $ENTRY（$ENTRY_DESC）不在任何 dex 里 —— 被裁剪或改名，模块不会加载"; exit 1; }
    echo "  ✅ 入口类在 dex 中：$ENTRY"

    # ③b 入口类 override 的框架回调方法名必须留在 dex 里，与 ③ 是**两条独立的门禁**：
    #    保了类名不等于保了方法名。api.jar 是 compileOnly（不进 APK），R8 按库桩解析父类时
    #    会把 override 当「内部实现」改名 ⇒ 模块加载成功、框架回调全部落空，日志里一点征兆都没有。
    #    名单按 MainHook 实际 override 的四个回调固定（本项目无 onSystemServerStarting）。
    for CB in onModuleLoaded onPackageReady onHotReloading onHotReloaded; do
      HIT=0
      for d in $(unzip -l "$APK" | awk '$4 ~ /^classes[0-9]*\.dex$/ {print $4}'); do
        if unzip -p "$APK" "$d" | grep -qaF "$CB"; then HIT=1; break; fi
      done
      [ "$HIT" -eq 1 ] || { echo "::error::$NAME 的 $CB 不在任何 dex 里 —— 框架回调被 R8 改名/裁掉，模块会静默不生效"; exit 1; }
    done
    echo "  ✅ 四个框架回调方法名在 dex 中：onModuleLoaded / onPackageReady / onHotReloading / onHotReloaded"

    # ③c 结构断言：③/③b 都是 grep 字符串（只证明「这串字符出现在 dex 里」），这一层按
    #    类归属核对「父类对不对 / 回调的完整签名（含 Z|V）/ 每个 Hooker 的 intercept 有没有
    #    方法体」。intercept 才是真正改返回值的那一段，③b 完全没覆盖它。
    DEX_ASSERT="$SCRIPT_DIR/dex-assert.py"
    [ -f "$DEX_ASSERT" ] || { echo "::error::缺 $DEX_ASSERT —— 结构断言无从执行"; exit 1; }
    python3 "$DEX_ASSERT" "$APK"
  fi

  BADGING="$("$AAPT2" dump badging "$APK" 2>/dev/null || true)"

  # ⚠️ 本步骤每个 `VAR="$(... | grep ...)"` 都带 `|| true`：grep 无匹配时返回 1，在
  #    `bash -e` 下会让赋值语句整体失败 ⇒ 脚本**静默**退出（日志里只剩 "Process
  #    completed with exit code 1."，看不出是哪条断言挂了）。故一律「先抓、再显式判空报错」。
  # ④ 版本号必须与源码一致：两条渠道都带构建元数据段 —— ci 是 `+ci-<变体>.<短号>`，
  #    正式版是 `+ci-release.<短号>`。后缀缺失或不符 ⇒ 构建没注入 -PciVersionSuffix，
  #    装的包追溯不到是哪个提交构建的。
  if [ "$CHANNEL" = ci ]; then
    EXPECT_VN="${VER}+ci-${VAR}.${SHORT}"
  else
    EXPECT_VN="${VER}+ci-release.${SHORT}"
  fi
  PKG_LINE="$(printf '%s' "$BADGING" | grep -m1 "^package:" || true)"
  [ -n "$PKG_LINE" ] || { echo "::error::$NAME 读不到 badging 的 package 行"; exit 1; }
  printf '%s' "$PKG_LINE" | grep -q "versionCode='${CODE}'" \
    || { echo "::error::$NAME 的 versionCode 与源码不符（期望 ${CODE}）：$PKG_LINE"; exit 1; }
  # 用 -F：期望串含 `+` 与 `.`，走正则会被当元字符
  printf '%s' "$PKG_LINE" | grep -Fq "versionName='${EXPECT_VN}'" \
    || { echo "::error::$NAME 的 versionName 与源码不符（期望 ${EXPECT_VN}）：$PKG_LINE"; exit 1; }
  echo "  ✅ 版本号与源码一致：${EXPECT_VN}(${CODE})"

  # ⑤ debuggable 标志必须与文件名里的变体一致 —— 两个方向都要查：
  #    release 带它 = 日志没裁（非最终形态）；debug 没它 = 排障日志全丢。都是实际错。
  DBG="$(printf '%s' "$BADGING" | grep -c "^application-debuggable$" || true)"
  if [ "$VAR" = debug ]; then
    [ "$DBG" -ge 1 ] || { echo "::error::$NAME 名为 debug 但 badging 无 application-debuggable —— 确认构建用的是 assembleDebug"; exit 1; }
    echo "  ✅ debug 变体（application-debuggable）"
  else
    [ "$DBG" -eq 0 ] || { echo "::error::$NAME 名为 release 但 badging 含 application-debuggable —— 确认构建用的是 assembleRelease"; exit 1; }
    echo "  ✅ release 变体（非 debuggable）"
  fi

  # ⑥ 签名有效 + 指纹等于固定密钥
  OUT="$("$APKSIGNER" verify --print-certs "$APK" 2>&1 || true)"
  if printf '%s' "$OUT" | grep -qi 'DOES NOT VERIFY\|Missing.*signature\|no signature'; then
    echo "::error::$NAME 未通过签名校验 —— 拒绝发布"
    printf '%s\n' "$OUT"
    exit 1
  fi
  # 指纹行格式随 build-tools 版本变化（V2 Signer / V3.0 Signer / Signer #1 …），三种都认；
  #   上面各行的证书是同一把，故取哪一行都对。
  DIGEST="$(printf '%s' "$OUT" | sed -nE 's/^.*certificate SHA-256 digest: ([0-9a-fA-F]+).*$/\1/p' | head -1)"
  [ -n "$DIGEST" ] || { echo "::error::$NAME 读不到签名证书指纹（apksigner 未能解析产物）"; printf '%s\n' "$OUT"; exit 1; }
  ACTUAL="$(printf '%s' "$DIGEST" | tr -d ':' | tr 'a-f' 'A-F')"
  if [ "$ACTUAL" != "$EXPECTED_CERT_SHA256" ]; then
    echo "::error::$NAME 签名指纹与固定密钥不符 —— 拒绝发布（多半是 secrets 没配好，产物用了 debug 签名）"
    echo "  期望: $EXPECTED_CERT_SHA256"
    echo "  实际: $ACTUAL"
    exit 1
  fi
  echo "  ✅ 签名有效，指纹与固定密钥一致：$ACTUAL"

  # ⑦ 签名方案：v2 与 v3 都必须在（各渠道共用同一签名配置）。
  #    ⚠️ 必须带 --min-sdk-version 24：verify 默认按 manifest 的 minSdk 判定，而
  #       minSdk ≥ 28 时 apksig 视 v2 为冗余、**跳过其验证与上报** ⇒ 报 "v2: false"。
  #       那是上报语义而非块缺失（实测产物 Signing Block 内 v2 块确实存在，只是没被
  #       列出来）。钉到 24（v2 起效的最低 API）后两个布尔值才如实反映块的存在。
  #    不断言 v1：它只服务 Android ≤6.0，minSdk 26 且配置里已显式关闭 ⇒ 断言必误报。
  VERBOSE="$("$APKSIGNER" verify --verbose --min-sdk-version 24 "$APK" 2>&1 || true)"
  SCHEMES="v2 v3"
  for scheme in $SCHEMES; do
    printf '%s' "$VERBOSE" | grep -qE "Verified using ${scheme} scheme.*: true" \
      || { echo "::error::$NAME 未启用 ${scheme} 签名方案 —— 拒绝发布"; printf '%s\n' "$VERBOSE"; exit 1; }
  done
  echo "  ✅ 签名方案含 v2+v3"

  if [ -n "${GITHUB_ENV:-}" ]; then
    echo "CERT_SHA256=$ACTUAL" >> "$GITHUB_ENV"
    echo "SIGN_SCHEMES=${SCHEMES// /+}" >> "$GITHUB_ENV"
  fi
done

echo "✅ 门禁全部通过（$CHANNEL）"
