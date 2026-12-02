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
- 版权：Copyright © LuckyPray
- 许可证：**按目录分授权，不是任选其一** —— 除 `Core/` 外的 Java API 部分为 Apache-2.0；`Core/` 目录（C++ dex 解析核心）为 LGPL-3.0。上游 `README` 的 License 段与 Maven pom 里的两条 `<license>` 记录的都是这件事（根 `LICENSE` = Apache-2.0，`Core/LICENSE` = LGPL-3.0）
- 随包内容：`libdexkit.so`（arm64-v8a / armeabi-v7a）由 `Core/` 编译而来，**按 LGPL-3.0 分发**
- 用途：运行时解析宿主 dex，按方法形状定位被混淆的 hook 目标
- LGPL-3.0 义务的履行方式：该库以独立共享库形式随包，接收者可用同 ABI 的自建版本替换（无需改动本项目其余部分）；对应源码见上游仓库 `Core/` 目录，许可证全文见 https://www.gnu.org/licenses/lgpl-3.0.html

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

- **LGPL-3.0 与 GPL-3.0**：LGPL 的存在目的就是允许把库链接进 GPL-3.0 程序，故「项目整体按 GPL-3.0 发布、包内含 LGPL-3.0 的 `libdexkit.so`」是标准用法，不需要把本项目当作 LGPL 作品；随包保留 DexKit 的版权与许可证声明、并允许替换该共享库即可。
- **Apache-2.0 与 GPL-3.0**：两者兼容，组合作品整体按 GPL-3.0 分发。
- **EPL-1.0（JUnit）**：仅构建期使用、不进包，不触发分发义务。
