# ══════════════════════════════════════════════════════════════════════════════
# release 走 R8（app/build.gradle: release { minifyEnabled = true }）
#
# 取舍依据：知识库 200_Knowledge/开发手册/开发经验/api102开发实战.md §28
#   「模块自己开 R8：keep 规则与两条产物门禁」；门禁在 CI 的 Verify APK ③/③b。
#
# 开 R8 后最典型的失败是**静默**的：模块装得上、LSPosed 里启用成功、功能不生效，
# 连日志都没有（回调压根没进来）。所以下面每条 keep 都是在消除一种「没有征兆」。
# ══════════════════════════════════════════════════════════════════════════════

# ── libxposed 模块：入口类 + 框架回调 ─────────────────────────────────────────
# api.jar 是 compileOnly（不进 APK，运行时由框架提供）。R8 按库桩解析父类，入口类的
# override 会被当成「内部实现」改名 ⇒ 框架反射加载失败、或加载成功但回调落空。
# 官方给模块的三条：
-dontwarn io.github.libxposed.**
-adaptresourcefilecontents META-INF/xposed/java_init.list
-keep,allowoptimization,allowobfuscation public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
}

# 入口类显式保名：java_init.list 里写的是字面量类名，框架按名字反射加载。
# 不只依赖上面那条 allowobfuscation + adaptresourcefilecontents —— 后者走 AGP 的资源处理链路，
# 是否生效随工具链版本变；显式 keep 让「入口类名 == list 里的字面量」成为恒定事实。
-keep class com.vstory.hook.coloros.gallery3d.MainHook { *; }

# 入口类的内部类 = Hooker 实现（intercept 由框架在 hook 点回调）。类合并会把它们并进入口类，
# 方法名一旦被改，hook 点仍会触发但走不到原实现 —— 与「回调没进来」同样不可见。
# 这些类很小，全保的代价远低于一次静默失效。
-keep class com.vstory.hook.coloros.gallery3d.MainHook$* { *; }

# interface.jar / service.jar 里是 AIDL 生成的 Stub/Proxy 与 XposedProvider（跨进程与框架服务
# 交互），合计 43KB。混淆它们没有收益，风险却落在「装了但模块不生效」这一类。
-keep class io.github.libxposed.** { *; }

# ── DexKit：本文件不要写规则 ─────────────────────────────────────────────────
# AAR 自带 consumer 规则（dexkit-2.3.1.aar!/proguard.txt）：
#   -keepclasseswithmembers,includedescriptorclasses class org.luckypray.dexkit.** {
#       native <methods>;
#   }
# libdexkit.so 的 JNI 绑定靠它保名。别额外写 `-keep class org.luckypray.dexkit.** { *; }` ——
# 那会把整个 query/result 层留下，白涨体积且没有任何绑定上的收益。
