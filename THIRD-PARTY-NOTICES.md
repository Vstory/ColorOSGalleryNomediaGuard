# 第三方组件声明

本项目自身以 [GPL-3.0](LICENSE) 发布。以下第三方组件的版权归各自作者所有，遵循各自许可证。

## 随 APK 分发

### libxposed interface / service

- 来源：https://github.com/libxposed/service
- 版本：API 102（`app/libs/libxposed/{interface,service}.jar`）
- 许可证：Apache License 2.0
- 用途：框架服务通信接口、远程首选项与文件读写

### DexKit

- 来源：https://github.com/LuckyPray/DexKit
- 版本：2.3.1（`org.luckypray:dexkit`）
- 许可证：LGPL-3.0 或 Apache-2.0（双许可，本项目按 Apache-2.0 使用）
- 用途：运行时解析宿主 dex，按方法形状定位被混淆的 hook 目标；`libdexkit.so` 随包分发（arm64-v8a / armeabi-v7a）

### libxposed api

- 来源：https://github.com/libxposed/api
- 版本：API 102（`app/libs/libxposed/api.jar`）
- 许可证：Apache License 2.0
- 用途：Xposed 模块 API。以 `compileOnly` 引用，**不进入 APK** —— 运行时由框架提供

## 仅构建期使用（不随 APK 分发）

### JUnit 4

- 来源：https://github.com/junit-team/junit4
- 版本：4.13.2（`junit:junit`）
- 许可证：Eclipse Public License 1.0
- 用途：单元测试（`testImplementation`）

## 许可证兼容性

Apache-2.0 与 GPL-3.0 兼容（可组合作品整体按 GPL-3.0 分发）；LGPL-3.0 明确允许改用 GPL-3.0 条款再分发。本项目对 DexKit 按 Apache-2.0 条款使用。
