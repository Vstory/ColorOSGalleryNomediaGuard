# ColorOS Gallery Nomedia Guard

让 ColorOS 相册（com.coloros.gallery3d）遵循 Android .nomedia 标准设计的 LSPosed / Xposed 模块（libxposed api102，纯 Java）。

## 背景

Android 标准设计：在文件夹放一个空文件 `.nomedia` → 系统 MediaStore（媒体存储）扫描/查询时就排除该目录下的媒体文件，任何相册都不应显示。

但 **ColorOS 相册内置了"防 .nomedia 屏蔽"机制 NomediaScanner**：它会维护一份"保护名单"目录（DCIM/Camera、Download、Pictures、微信/QQ/微博/Tencent/WhatsApp 等 39 项 + 祖先链），并定期把名单目录下的 `.nomedia` **自动改名 `nomedia_auto_rename_N`（或删除）**，随后调用 `MediaScannerConnection.scanFile` 强制系统重扫 → 文件重新进入 MediaStore → 相册照常显示该目录。

## 功能

模块阻断相册的 NomediaScanner 链路，使 `.nomedia` 不被相册破坏：

| Hook 目标（com.coloros.gallery3d 进程内） | 动作 | 作用 |
|---|---|---|
| `MediaDBSyncDM#j()`（startNomediaCheckTask） | 短路 | 主入口：不启动 NomediaScanner |
| `com.oplus.aiunit.vision.gyq#run()` | 短路 | 兜底：扫描任务体空转 |
| `com.oplus.aiunit.vision.iyq#a(String,String,HashMap,HashMap)` | 恒返 false | 兜底：判定"无 .nomedia 需处理" |

模块**不修改**系统媒体存储（MediaProvider 本来就是标准行为），只作用于相册进程，干净、卸载即恢复。

> ⚠️ 使用提示：若文件在加 `.nomedia` 之前已入库（存量记录），Android 需重扫才会清理旧记录——装模块并放置 `.nomedia` 后建议**重启一次手机**（或清一次"媒体存储"缓存），之后持续生效。

## 版本

- 当前版本：`v1.0.0`（versionCode 1）
- Xposed API：api102（libxposed）
- minSdk：26（Android 8.0）
- targetSdk：37

## 安装

1. 安装 [LSPosed](https://github.com/LSPosed/LSPosed)
2. 安装本模块 APK（构建产物见 `dev-project/releases/`）
3. 在 LSPosed 管理器中启用模块，勾选作用域 `com.coloros.gallery3d`
4. 重启 ColorOS 相册（或重启手机）

## 构建（Java/Gradle）

> ⚠️ 规则：**功能开发/调试/优化默认只构建 Debug 版**（带日志，`BuildConfig.DEBUG=true`），
> 只有明确要「正式版/发布」才构建 release 版。产物归档在 `dev-project/releases/`。

```bash
./gradlew :app:assembleDebug   # 开发调试（推荐；产物 app/build/outputs/apk/debug/app-debug.apk）
./build.sh                     # patch/minor/major 升版 + 构建正式版（仅用户明说才用）
```

## 目录结构

```
app/src/main/java/com/vstory/hook/coloros/gallery3d/   # 源码（MainHook 入口 + Debug/HookLogger）
app/src/main/resources/META-INF/xposed/                 # module.prop / java_init.list / scope.list
app/src/main/AndroidManifest.xml                        # libxposed provider 声明
app/libs/libxposed/                                     # libxposed api102 jar（本地）
dev-project/                                            # 项目细节沉淀 + 脚本
```
